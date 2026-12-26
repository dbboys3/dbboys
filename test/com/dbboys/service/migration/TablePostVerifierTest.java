package com.dbboys.service.migration;

import com.dbboys.model.MigrationObjectRef;
import com.dbboys.service.migration.type.TypeMapper.GenericType;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.ResultSet;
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

    private static ResultSet rs(List<Object[]> rows) {
        int[] idx = {-1};
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "next":
                    return ++idx[0] < rows.size();
                case "close":
                    return null;
                default:
                    break;
            }
            int col = ((Number) args[0]).intValue() - 1;
            Object v = rows.get(idx[0])[col];
            return switch (method.getName()) {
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
}
