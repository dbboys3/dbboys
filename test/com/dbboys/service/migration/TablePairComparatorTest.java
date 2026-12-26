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
