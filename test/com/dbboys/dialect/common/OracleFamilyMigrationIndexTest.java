package com.dbboys.dialect.common;

import com.dbboys.model.Index;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class OracleFamilyMigrationIndexTest {

    @Test
    public void migrationIndexSkipsSegmentAndListaggQueries() throws Exception {
        List<String> sqls = new ArrayList<>();
        List<Map<String, Object>> idxRows = List.of(row(
                "owner", "TESTOWNER", "index_name", "IDX_COMP", "table_name", "T1",
                "index_type", "NORMAL", "uniqueness", "UNIQUE", "status", "VALID"));
        List<Map<String, Object>> colRows = List.of(row("column_name", "COL_B"), row("column_name", "COL_A"));
        Connection conn = proxyConnection(sqls, idxRows, colRows);

        OracleFamilyMetadataRepository repo = new com.dbboys.dialect.dameng.DamengMetadataRepository();
        Index index = repo.getIndexForMigration(conn, "TESTDB", "TESTOWNER.IDX_COMP");

        Assert.assertTrue(index != null, "index returned");
        Assert.assertEquals("IDX_COMP", index.getName(), "index name");
        Assert.assertEquals("T1", index.getTableName(), "table name");
        Assert.assertEquals("COL_B,COL_A", index.getCols(), "ordered columns joined");
        Assert.assertTrue(index.isUnique(), "unique flag");
        Assert.assertEquals(2, sqls.size(), "two simple queries executed");
        for (String sql : sqls) {
            String lower = sql.toLowerCase(Locale.ROOT);
            Assert.assertFalse(lower.contains("segments"), "no segment tables queried: " + sql);
            Assert.assertFalse(lower.contains("listagg"), "no listagg used: " + sql);
        }
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]).toLowerCase(Locale.ROOT), kv[i + 1]);
        }
        return m;
    }

    private static Connection proxyConnection(List<String> sqls,
                                              List<Map<String, Object>> idxRows,
                                              List<Map<String, Object>> colRows) {
        return (Connection) Proxy.newProxyInstance(
                OracleFamilyMigrationIndexTest.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (p, method, args) -> {
                    if ("prepareStatement".equals(method.getName())) {
                        String sql = (String) args[0];
                        sqls.add(sql);
                        boolean cols = sql.toLowerCase(Locale.ROOT).contains("all_ind_columns");
                        return proxyStatement(cols ? colRows : idxRows);
                    }
                    return defaultValue(method);
                });
    }

    private static PreparedStatement proxyStatement(List<Map<String, Object>> rows) {
        return (PreparedStatement) Proxy.newProxyInstance(
                OracleFamilyMigrationIndexTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                (p, method, args) -> {
                    if ("executeQuery".equals(method.getName())) return proxyResultSet(rows);
                    return defaultValue(method);
                });
    }

    private static ResultSet proxyResultSet(List<Map<String, Object>> rows) {
        int[] cursor = {-1};
        return (ResultSet) Proxy.newProxyInstance(
                OracleFamilyMigrationIndexTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (p, method, args) -> {
                    switch (method.getName()) {
                        case "next" -> { return ++cursor[0] < rows.size(); }
                        case "getString" -> { return (String) rows.get(cursor[0]).get(String.valueOf(args[0]).toLowerCase(Locale.ROOT)); }
                        default -> { return defaultValue(method); }
                    }
                });
    }

    private static Object defaultValue(Method method) {
        Class<?> rt = method.getReturnType();
        if (rt == boolean.class) return false;
        if (rt == int.class || rt == long.class || rt == short.class) return 0;
        return null;
    }

}
