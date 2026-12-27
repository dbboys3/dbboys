package com.dbboys.service.migration;

import com.dbboys.service.migration.type.TypeMapper.GenericType;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

public class TablePairComparatorTest {

    @Test
    public void sideRunnerReusesOneStatementAcrossCountAndDigestAndClosesOnce() throws Exception {
        AtomicInteger createStmtCalls = new AtomicInteger();
        AtomicInteger closeStmtCalls = new AtomicInteger();
        AtomicInteger openHookCalls = new AtomicInteger();
        AtomicInteger closeHookCalls = new AtomicInteger();

        Statement stmt = (Statement) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{Statement.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "executeQuery":
                            String sql = (String) args[0];
                            boolean isCount = sql.contains("COUNT(*)");
                            return resultSet(isCount ? new Object[][]{{5L}} : new Object[][]{{BigDecimal.ONE}});
                        case "close":
                            closeStmtCalls.incrementAndGet();
                            return null;
                        case "setFetchSize":
                        case "cancel":
                            return null;
                        default:
                            return defaultValue(method.getReturnType());
                    }
                });
        Connection conn = (Connection) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("createStatement".equals(method.getName())) {
                        createStmtCalls.incrementAndGet();
                        return stmt;
                    }
                    return defaultValue(method.getReturnType());
                });

        TablePairComparator.SideRunner side = new TablePairComparator.SideRunner(conn,
                s -> openHookCalls.incrementAndGet(),
                s -> closeHookCalls.incrementAndGet(),
                () -> false);

        long counted = side.count("T_TEST");
        TablePairComparator.Digest digest = side.digest("T_TEST",
                new String[]{"c1"}, new GenericType[]{GenericType.INTEGER});

        Assert.assertEquals(5L, counted, "count value read from Statement");
        Assert.assertEquals(1L, digest.count(), "digest read one row from same Statement");
        Assert.assertEquals(1, createStmtCalls.get(),
                "count and digest must share the single cached Statement on the side");
        Assert.assertEquals(0, closeStmtCalls.get(), "Statement stays open between queries for reuse");
        Assert.assertEquals(1, openHookCalls.get(), "onStmtOpen fired exactly once");

        side.close();
        side.close();
        Assert.assertEquals(1, closeStmtCalls.get(), "side.close is idempotent and closes Statement once");
        Assert.assertEquals(1, closeHookCalls.get(), "onStmtClose fired exactly once");
    }

    private static ResultSet resultSet(Object[][] rows) {
        int[] idx = {-1};
        ResultSetMetaData md = (ResultSetMetaData) Proxy.newProxyInstance(
                TablePairComparatorTest.class.getClassLoader(),
                new Class<?>[]{ResultSetMetaData.class},
                (p, m, a) -> {
                    if ("getColumnCount".equals(m.getName())) return 1;
                    if ("getColumnName".equals(m.getName())) return "c1";
                    return defaultValue(m.getReturnType());
                });
        return (ResultSet) Proxy.newProxyInstance(
                TablePairComparatorTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "next": return ++idx[0] < rows.length;
                        case "getMetaData": return md;
                        case "getLong": return ((Number) rows[idx[0]][0]).longValue();
                        case "getBigDecimal": return (BigDecimal) rows[idx[0]][0];
                        case "getString": return String.valueOf(rows[idx[0]][0]);
                        case "getObject": return rows[idx[0]][0];
                        case "close": return null;
                        default: return defaultValue(method.getReturnType());
                    }
                });
    }

    @Test
    public void streamLongColumnsAreMaterializedFirstWhileKeepingLogicalDigestOrder() throws Exception {
        // 物理列序：1 NAME(VARCHAR), 2 LONG_C(LONGVARCHAR), 3 AMT(NUMERIC), 4 LONG_B(LONGVARCHAR)
        // 逻辑顺序故意打乱为：AMT, NAME, LONG_B, LONG_C
        java.sql.ResultSetMetaData md = (java.sql.ResultSetMetaData) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSetMetaData.class},
                (p, m, a) -> {
                    switch (m.getName()) {
                        case "getColumnCount": return 4;
                        case "getColumnName": return new String[]{"NAME", "LONG_C", "AMT", "LONG_B"}[((Integer) a[0]) - 1];
                        case "getColumnType":
                            return new int[]{java.sql.Types.VARCHAR, java.sql.Types.LONGVARCHAR,
                                    java.sql.Types.NUMERIC, java.sql.Types.LONGVARCHAR}[((Integer) a[0]) - 1];
                        default: return defaultValue(m.getReturnType());
                    }
                });
        boolean[] longCRead = {false};
        boolean[] longBRead = {false};
        int[] nextCount = {0};
        ResultSet rs = (ResultSet) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSet.class},
                (proxy, method, a) -> {
                    switch (method.getName()) {
                        case "next": return ++nextCount[0] == 1;
                        case "close": return null;
                        case "getMetaData": return md;
                        default: break;
                    }
                    int col = ((Number) a[0]).intValue();
                    if (col == 2) { longCRead[0] = true; return "text-c"; }
                    if (col == 4) {
                        if (!longCRead[0]) throw new java.sql.SQLException("ORA-17027: wrong LONG order");
                        longBRead[0] = true;
                        return "text-b";
                    }
                    if (col == 1 || col == 3) {
                        if (!longCRead[0] || !longBRead[0]) {
                            throw new java.sql.SQLException("ORA-17027: 流已被关闭");
                        }
                        return col == 1 ? "v1" : BigDecimal.TEN;
                    }
                    return null;
                });

        int[] colIndexes = {2, 0, 3, 1}; // AMT->物理3, NAME->物理1, LONG_B->物理4, LONG_C->物理2
        GenericType[] types = {GenericType.DECIMAL, GenericType.VARCHAR, GenericType.CLOB, GenericType.CLOB};
        TablePairComparator.Digest digest = TablePairComparator.digestResultSet(rs, colIndexes, types);
        Assert.assertEquals(1L, digest.count(), "row counted after materializing streams first");

        // 参照摘要：同样四个字段值按逻辑顺序直接写入，应完全一致
        int[] identity = {0, 1, 2, 3};
        GenericType[] logicalTypes = {GenericType.DECIMAL, GenericType.VARCHAR, GenericType.CLOB, GenericType.CLOB};
        // 用参照 ResultSet：物理列即逻辑顺序（AMT=1, NAME=2, LONG_B=3, LONG_C=4）
        ResultSetMetaData refMd = (ResultSetMetaData) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSetMetaData.class},
                (p, mm, a) -> {
                    if ("getColumnCount".equals(mm.getName())) return 4;
                    if ("getColumnName".equals(mm.getName())) return new String[]{"AMT", "NAME", "LONG_B", "LONG_C"}[((Integer) a[0]) - 1];
                    if ("getColumnType".equals(mm.getName())) return java.sql.Types.VARCHAR;
                    return defaultValue(mm.getReturnType());
                });
        int[] refNext = {0};
        ResultSet refRs = (ResultSet) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSet.class},
                (proxy, method, a) -> {
                    switch (method.getName()) {
                        case "next": return ++refNext[0] == 1;
                        case "close": return null;
                        case "getMetaData": return refMd;
                        default: break;
                    }
                    int col = ((Number) a[0]).intValue();
                    return switch (col) {
                        case 1 -> BigDecimal.TEN;
                        case 2 -> "v1";
                        case 3 -> "text-b";
                        case 4 -> "text-c";
                        default -> null;
                    };
                });
        TablePairComparator.Digest expected = TablePairComparator.digestResultSet(refRs, identity, logicalTypes);
        Assert.assertTrue(digest.sameAs(expected), "digest hash field order unchanged after stream-first read");
    }

    @Test
    public void sharedFieldHintsMergeScalesAndIntervalFlags() throws Exception {
        var src = new TablePairComparator.SideColumnProfile(
                new int[]{-1, 9, 6}, new boolean[]{false, false, true});
        var tgt = new TablePairComparator.SideColumnProfile(
                new int[]{5, 6, -1}, new boolean[]{false, false, false});

        TablePairComparator.FieldHints hints = TablePairComparator.mergeFieldHints(src, tgt);
        Assert.assertEquals(5, hints.timestampScales()[0], "unknown source scale uses known target scale");
        Assert.assertEquals(6, hints.timestampScales()[1], "common timestamp scale takes min");
        Assert.assertTrue(hints.intervalFlags()[2], "interval flag merged from source to shared hints");

        var srcIv = new TablePairComparator.SideColumnProfile(new int[]{-1}, new boolean[]{true});
        var tgtIv = new TablePairComparator.SideColumnProfile(new int[]{-1}, new boolean[]{false});
        TablePairComparator.FieldHints ivHints = TablePairComparator.mergeFieldHints(srcIv, tgtIv);
        int[] idx = {0};
        GenericType[] types = {GenericType.OTHER};
        Assert.assertTrue(TablePairComparator.digestResultSet(textRs("+02-06"), idx, types, ivHints)
                        .sameAs(TablePairComparator.digestResultSet(textRs("2-6"), idx, types, ivHints)),
                "unified interval flag canonicalizes both INTERVAL source and VARCHAR target");
    }

    private static java.sql.ResultSet textRs(String value) {
        int[] cursor = {-1};
        return (java.sql.ResultSet) Proxy.newProxyInstance(
                TablePairComparatorTest.class.getClassLoader(), new Class<?>[]{java.sql.ResultSet.class},
                (p, m, a) -> {
                    if ("next".equals(m.getName())) return ++cursor[0] < 1;
                    if ("close".equals(m.getName())) return null;
                    if ("wasNull".equals(m.getName())) return false;
                    if (m.getName().startsWith("getString")) return value;
                    return defaultValue(m.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == void.class) return null;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == char.class) return '\0';
        return null;
    }
}
