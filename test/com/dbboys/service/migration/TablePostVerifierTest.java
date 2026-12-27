package com.dbboys.service.migration;

import com.dbboys.model.MigrationObjectRef;
import com.dbboys.service.migration.type.TypeMapper.GenericType;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Timestamp;
import java.util.List;

public class TablePostVerifierTest {

    @Test
    public void multisetDigestIgnoresRowOrder() throws Exception {
        GenericType[] types = {GenericType.INTEGER, GenericType.VARCHAR};
        List<Object[]> a = List.<Object[]>of(new Object[]{1, "a"}, new Object[]{2, "b"}, new Object[]{3, "c"});
        List<Object[]> b = List.<Object[]>of(new Object[]{3, "c"}, new Object[]{1, "a"}, new Object[]{2, "b"});

        var da = TablePostVerifier.digestResultSet(rs(a), types);
        var db = TablePostVerifier.digestResultSet(rs(b), types);
        Assert.assertTrue(da.sameAs(db), "same rows in different order share multiset digest");
        Assert.assertEquals(3L, da.count(), "row count counted");
    }

    @Test
    public void multisetDigestDetectsValueAndRowChanges() throws Exception {
        GenericType[] types = {GenericType.INTEGER};
        var base = TablePostVerifier.digestResultSet(rs(List.<Object[]>of(new Object[]{1}, new Object[]{2})), types);
        var missing = TablePostVerifier.digestResultSet(rs(List.<Object[]>of(new Object[]{1})), types);
        var changed = TablePostVerifier.digestResultSet(rs(List.<Object[]>of(new Object[]{1}, new Object[]{3})), types);
        var duplicated = TablePostVerifier.digestResultSet(
                rs(List.<Object[]>of(new Object[]{1}, new Object[]{1})), types);
        Assert.assertFalse(base.sameAs(missing), "missing row changes digest");
        Assert.assertFalse(base.sameAs(changed), "changed value changes digest");
        Assert.assertFalse(base.sameAs(duplicated), "duplicate replacing row changes digest");
    }

    @Test
    public void canonicalValuesAlignAcrossSourceAndTargetRepresentations() throws Exception {
        GenericType[] types = {GenericType.CHAR, GenericType.DECIMAL, GenericType.TIMESTAMP};
        Timestamp t1 = Timestamp.valueOf("2026-01-02 03:04:05.1");
        Timestamp t2 = Timestamp.valueOf("2026-01-02 03:04:05.100000");
        t1.setNanos(100000000);
        t2.setNanos(100000000);
        List<Object[]> source = List.<Object[]>of(new Object[]{ "abc", new BigDecimal("100.00"), t1 });
        List<Object[]> target = List.<Object[]>of(new Object[]{ "abc       ", new BigDecimal("100"), t2 });
        Assert.assertTrue(TablePostVerifier.digestResultSet(rs(source), types)
                        .sameAs(TablePostVerifier.digestResultSet(rs(target), types)),
                "CHAR padding, DECIMAL scale and timestamp fractional zeros align");

        GenericType[] vc = {GenericType.VARCHAR};
        Assert.assertFalse(TablePostVerifier.digestResultSet(rs(List.<Object[]>of(new Object[]{"abc"})), vc)
                        .sameAs(TablePostVerifier.digestResultSet(rs(List.<Object[]>of(new Object[]{"abc "})), vc)),
                "VARCHAR trailing space is preserved and compared");
    }

    @Test
    public void resolveColumnIndexesMapsByNameIgnoringCaseOrderAndExtraColumns() throws Exception {
        java.sql.ResultSetMetaData md = (java.sql.ResultSetMetaData) Proxy.newProxyInstance(
                TablePostVerifierTest.class.getClassLoader(),
                new Class<?>[]{java.sql.ResultSetMetaData.class},
                (proxy, method, args) -> {
                    if ("getColumnCount".equals(method.getName())) return 3;
                    if ("getColumnName".equals(method.getName())) {
                        return new String[]{"EXTRA_COL", "LOG_NR_", "TYPE_"}[((Integer) args[0]) - 1];
                    }
                    return null;
                });
        int[] idx = TablePostVerifier.resolveColumnIndexes(md,
                new String[]{"log_nr_", "type_"});
        Assert.assertEquals(1, idx[0], "log_nr_ maps to second physical column (index 1)");
        Assert.assertEquals(2, idx[1], "type_ maps to third physical column (index 2)");
        try {
            TablePostVerifier.resolveColumnIndexes(md, new String[]{"missing_col"});
            Assert.fail("missing column must throw SQLException instead of reading a constant");
        } catch (java.sql.SQLException expected) {
            Assert.assertTrue(expected.getMessage().contains("missing_col"),
                    "error names the missing column");
        }
    }

    @Test
    public void whereOrMaskedPlansAreMarkedSkipDefaultPass() {
        MigrationObjectRef whereTable = new MigrationObjectRef(
                null, null, MigrationObjectRef.Kind.TABLE, "t_where", "id > 1", null);
        MigrationObjectRef maskTable = new MigrationObjectRef(
                null, null, MigrationObjectRef.Kind.TABLE, "t_mask", null, null);
        MigrationObjectRef plainTable = new MigrationObjectRef(
                null, null, MigrationObjectRef.Kind.TABLE, "t_plain", null, null);

        Assert.assertTrue(TablePostVerifier.isVerifySkipped(whereTable, java.util.Set.of()),
                "table with WHERE is skipped for verification");
        Assert.assertTrue(TablePostVerifier.isVerifySkipped(maskTable, java.util.Set.of("t_mask")),
                "masked table is skipped for verification");
        Assert.assertFalse(TablePostVerifier.isVerifySkipped(plainTable, java.util.Set.of("t_mask")),
                "plain unmasked table without WHERE is verified");
        Assert.assertFalse(TablePostVerifier.isVerifySkipped(plainTable, java.util.Set.of()),
                "plain table is not skipped");
    }

    @Test
    public void digestAlignsFloatRepresentationWithoutHidingRealDifferences() throws Exception {
        GenericType[] types = {GenericType.FLOAT, GenericType.DOUBLE};
        List<Object[]> srcRows = List.<Object[]>of(new Object[]{3.14d, 2.71828d});
        List<Object[]> tgtRows = List.<Object[]>of(new Object[]{(double) 3.14f, 2.718280000000000029d});
        List<Object[]> wrongRows = List.<Object[]>of(new Object[]{3.16d, 2.71828d});
        Assert.assertTrue(TablePairComparator.digestResultSet(rs(srcRows), types).sameAs(
                        TablePairComparator.digestResultSet(rs(tgtRows), types)),
                "float32/decimal text tail differences align for FLOAT/DOUBLE digest");
        Assert.assertFalse(TablePairComparator.digestResultSet(rs(srcRows), types).sameAs(
                        TablePairComparator.digestResultSet(rs(wrongRows), types)),
                "real float value difference still detected");
    }

    @Test
    public void digestTruncatesTemporalBeyondFiveDecimalsButDetectsEarlierDiff() throws Exception {
        GenericType[] types = {GenericType.TIMESTAMP};
        List<Object[]> srcRows = List.<Object[]>of(new Object[]{Timestamp.valueOf("2024-05-20 10:20:30.123456")});
        List<Object[]> tgtRows = List.<Object[]>of(new Object[]{Timestamp.valueOf("2024-05-20 10:20:30.12345")});
        Assert.assertTrue(TablePairComparator.digestResultSet(rs(srcRows), types).sameAs(
                        TablePairComparator.digestResultSet(rs(tgtRows), types)),
                "6th and later fractional digits are truncated (.123456 vs .12345 align)");
        List<Object[]> diffWithin5 = List.<Object[]>of(new Object[]{Timestamp.valueOf("2024-05-20 10:20:30.12346")});
        Assert.assertFalse(TablePairComparator.digestResultSet(rs(diffWithin5), types).sameAs(
                        TablePairComparator.digestResultSet(rs(tgtRows), types)),
                "difference within first 5 fractional digits still reports mismatch");
    }

    @Test
    public void digestCanonicalizesIntervalTextFormats() throws Exception {
        GenericType[] types = {GenericType.OTHER};
        List<Object[]> ymA = List.<Object[]>of(new Object[]{"2-6"});
        List<Object[]> ymB = List.<Object[]>of(new Object[]{"2-06"});
        Assert.assertTrue(TablePairComparator.digestResultSet(
                        rsWithTypeNames(ymA, new String[]{"INTERVAL YEAR TO MONTH"}), types)
                .sameAs(TablePairComparator.digestResultSet(
                        rsWithTypeNames(ymB, new String[]{"INTERVAL YEAR TO MONTH"}), types)),
                "2-6 and 2-06 represent the same interval");
        List<Object[]> dsA = List.<Object[]>of(new Object[]{"-3 4:5:6.5"});
        List<Object[]> dsB = List.<Object[]>of(new Object[]{"-3 04:05:06.50000"});
        Assert.assertTrue(TablePairComparator.digestResultSet(
                        rsWithTypeNames(dsA, new String[]{"INTERVAL DAY(4) TO SECOND(5)"}), types)
                .sameAs(TablePairComparator.digestResultSet(
                        rsWithTypeNames(dsB, new String[]{"INTERVAL DAY(4) TO FRACTION(5)"}), types)),
                "interval day-to-second zero padding and trailing zeros normalize equally");
        Assert.assertFalse(TablePairComparator.canonInterval("2-6").equals(TablePairComparator.canonInterval("2-7")),
                "different month interval canonical values differ");
    }

    private static ResultSet rsWithTypeNames(List<Object[]> rows, String[] typeNames) {
        int[] idx = {-1};
        ResultSetMetaData md = (ResultSetMetaData) Proxy.newProxyInstance(
                TablePostVerifierTest.class.getClassLoader(), new Class<?>[]{ResultSetMetaData.class},
                (p, m, a) -> {
                    switch (m.getName()) {
                        case "getColumnCount": return rows.isEmpty() ? 0 : rows.get(0).length;
                        case "getColumnTypeName": return typeNames[(int) a[0] - 1];
                        default: return defaultValueFor(m.getReturnType());
                    }
                });
        return (ResultSet) Proxy.newProxyInstance(
                TablePostVerifierTest.class.getClassLoader(), new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> {
                    String n = method.getName();
                    if ("next".equals(n)) return ++idx[0] < rows.size();
                    if ("close".equals(n)) return null;
                    if ("getMetaData".equals(n)) return md;
                    if ("wasNull".equals(n)) return false;
                    Object v = rows.get(idx[0])[(int) args[0] - 1];
                    if ("getString".equals(n)) return v == null ? null : v.toString();
                    return v;
                });
    }

    private static Object defaultValueFor(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return 0;
    }

    private static ResultSet rs(List<Object[]> rows) {
        int[] idx = {-1};
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "next":
                    return ++idx[0] < rows.size();
                case "close":
                    return null;
                case "wasNull":
                    return false;
                default:
                    break;
            }
            int col = ((Number) args[0]).intValue() - 1;
            Object v = rows.get(idx[0])[col];
            return switch (method.getName()) {
                case "getDouble" -> v == null ? 0d : v instanceof Number n ? n.doubleValue() : Double.parseDouble(v.toString());
                case "getBigDecimal" -> v instanceof BigDecimal b ? b : v == null ? null : new BigDecimal(v.toString());
                case "getTimestamp" -> v instanceof Timestamp t ? t : null;
                case "getTime" -> v instanceof java.sql.Time t ? t : null;
                case "getBytes" -> v instanceof byte[] b ? b : null;
                default -> v;
            };
        };
        return (ResultSet) Proxy.newProxyInstance(
                TablePostVerifierTest.class.getClassLoader(), new Class<?>[]{ResultSet.class}, handler);
    }

    @Test
    public void nullBinaryMatchesAcrossDriversReturningNullOrEmptyArray() throws Exception {
        GenericType[] types = {GenericType.BINARY, GenericType.BLOB};
        ResultSet driverEmptyOnNull = nullBinaryRs(true);
        ResultSet driverNullOnNull = nullBinaryRs(false);
        Assert.assertTrue(TablePostVerifier.digestResultSet(driverEmptyOnNull, types)
                        .sameAs(TablePostVerifier.digestResultSet(driverNullOnNull, types)),
                "SQL NULL binary hashes identically whether getBytes returns empty array or null");

        ResultSet nonNullEmpty = rs(List.<Object[]>of(new Object[]{new byte[0], new byte[0]}));
        Assert.assertFalse(TablePostVerifier.digestResultSet(nonNullEmpty, types)
                        .sameAs(TablePostVerifier.digestResultSet(nullBinaryRs(false), types)),
                "real empty bytea value remains distinct from SQL NULL");
    }

    @Test
    public void timestampCommonScaleAlignsHigherSourcePrecisionWithLowerTarget() throws Exception {
        GenericType[] types = {GenericType.TIMESTAMP};
        Timestamp srcTs = Timestamp.valueOf("2024-02-29 12:34:56.123456789");
        Timestamp tgtTs = Timestamp.valueOf("2024-02-29 12:34:56.12345");
        ResultSet a = rs(List.<Object[]>of(new Object[]{srcTs}));
        ResultSet b = rs(List.<Object[]>of(new Object[]{tgtTs}));
        int[] idx = {0};
        var cap6 = new TablePairComparator.FieldHints(new int[]{6}, null);
        Assert.assertTrue(TablePostVerifier.digestResultSet(a, idx, types, cap6)
                        .sameAs(TablePostVerifier.digestResultSet(b, idx, types, cap6)),
                "fractional seconds truncate to first 5 digits (.123456789 -> .12345)");
        Assert.assertTrue(TablePostVerifier.digestResultSet(rs(List.<Object[]>of(new Object[]{srcTs})), idx, types)
                        .sameAs(TablePostVerifier.digestResultSet(rs(List.<Object[]>of(new Object[]{tgtTs})), idx, types)),
                "without metadata hints values are still truncated to first 5 digits");
        Timestamp wouldRound = Timestamp.valueOf("2024-02-29 12:34:56.123459");
        Assert.assertTrue(TablePostVerifier.digestResultSet(rs(List.<Object[]>of(new Object[]{wouldRound})), idx, types)
                        .sameAs(TablePostVerifier.digestResultSet(rs(List.<Object[]>of(new Object[]{tgtTs})), idx, types)),
                ".123459 takes first 5 digits (.12345) by truncation, not rounding to .12346");
        Timestamp differAt5th = Timestamp.valueOf("2024-02-29 12:34:56.12346");
        Assert.assertFalse(TablePostVerifier.digestResultSet(rs(List.<Object[]>of(new Object[]{differAt5th})), idx, types)
                        .sameAs(TablePostVerifier.digestResultSet(rs(List.<Object[]>of(new Object[]{tgtTs})), idx, types)),
                "difference within first 5 digits is still detected");
    }

    @Test
    public void sharedIntervalFlagCanonicalizesTextStoredTarget() throws Exception {
        GenericType[] types = {GenericType.OTHER};
        var hints = new TablePairComparator.FieldHints(null, new boolean[]{true});
        int[] idx = {0};
        ResultSet src = rs(List.<Object[]>of(new Object[]{"+02-06"}));
        ResultSet tgt = rs(List.<Object[]>of(new Object[]{"2-6"}));
        Assert.assertTrue(TablePostVerifier.digestResultSet(src, idx, types, hints)
                        .sameAs(TablePostVerifier.digestResultSet(tgt, idx, types, hints)),
                "TEXT target interval text canonicalizes identically when shared interval flag is set");
    }

    private static ResultSet nullBinaryRs(boolean emptyArrayOnNull) {
        int[] idx = {-1};
        boolean[] lastNull = {true};
        Object[][] rows = {{null, null}};
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "next" -> { idx[0]++; return idx[0] < rows.length; }
                case "close" -> { return null; }
                case "wasNull" -> { return lastNull[0]; }
                case "getBytes" -> {
                    lastNull[0] = true;
                    return emptyArrayOnNull ? new byte[0] : null;
                }
                default -> { return defaultValueFor(method.getReturnType()); }
            }
        };
        return (ResultSet) Proxy.newProxyInstance(
                TablePostVerifierTest.class.getClassLoader(), new Class<?>[]{ResultSet.class}, handler);
    }
}
