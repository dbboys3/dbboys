package com.dbboys.dialect.sqlserver;

import com.dbboys.model.Schema;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class SqlserverMetadataListTest {

    @Test
    public void schemaListSeparatesNamesFromSizes() throws Exception {
        AtomicInteger sizeQueries = new AtomicInteger();
        Connection conn = fakeConnection(sizeQueries);
        SqlserverMetadataRepository repo = new SqlserverMetadataRepository();

        List<Schema> namesOnly = repo.getSchemas(conn, false);
        Assert.assertEquals(2, namesOnly.size(), "two schemas loaded");
        Assert.assertEquals("audit", namesOnly.get(0).getName(), "first schema name");
        Assert.assertTrue(namesOnly.stream().allMatch(s -> s.getDbSize().isEmpty()),
                "includeSizes=false leaves sizes empty");
        Assert.assertEquals(0, sizeQueries.get(), "includeSizes=false does not query schema sizes");

        List<String> names = repo.getSchemaNames(conn);
        Assert.assertEquals(List.of("audit", "dbo"), names, "getSchemaNames returns ordered names");
        Assert.assertEquals(0, sizeQueries.get(), "getSchemaNames does not query schema sizes");

        List<Schema> sized = repo.getSchemas(conn, true);
        Assert.assertEquals(2, sized.size(), "sized list has both schemas");
        Assert.assertTrue(sized.stream().allMatch(s -> !s.getDbSize().isEmpty()),
                "includeSizes=true populates sizes");
        Assert.assertEquals(1, sizeQueries.get(), "sizes loaded via single grouped query");
    }

    private static Connection fakeConnection(AtomicInteger sizeQueries) {
        return (Connection) Proxy.newProxyInstance(
                SqlserverMetadataListTest.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getCatalog" -> "testdb";
                    case "prepareStatement" -> fakeStatement((String) args[0], sizeQueries);
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static PreparedStatement fakeStatement(String sql, AtomicInteger sizeQueries) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (sql.contains("size_kb")) {
            sizeQueries.incrementAndGet();
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("name", "audit");
            a.put("size_kb", 2048L);
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("name", "dbo");
            b.put("size_kb", 1024L);
            rows.add(a);
            rows.add(b);
        } else {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("name", "audit");
            a.put("owner", "dbo");
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("name", "dbo");
            b.put("owner", "dbo");
            rows.add(a);
            rows.add(b);
        }
        int[] cursor = {-1};
        java.lang.reflect.InvocationHandler rsHandler = (proxy, method, methodArgs) -> switch (method.getName()) {
            case "next" -> ++cursor[0] < rows.size();
            case "getString" -> {
                Object v = rows.get(cursor[0]).get((String) methodArgs[0]);
                yield v == null ? null : String.valueOf(v);
            }
            case "getLong" -> {
                Object v = rows.get(cursor[0]).get((String) methodArgs[0]);
                yield v instanceof Number n ? n.longValue() : 0L;
            }
            default -> defaultValue(method.getReturnType());
        };
        ResultSet rs = (ResultSet) Proxy.newProxyInstance(
                SqlserverMetadataListTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                rsHandler);
        return (PreparedStatement) Proxy.newProxyInstance(
                SqlserverMetadataListTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "executeQuery" -> rs;
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class || type == long.class || type == short.class || type == byte.class) return 0;
        if (type == double.class || type == float.class) return 0d;
        return null;
    }
}
