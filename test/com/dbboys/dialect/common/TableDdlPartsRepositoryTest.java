package com.dbboys.dialect.common;

import com.dbboys.core.DdlRepository;
import com.dbboys.dialect.db2.Db2DdlRepository;
import com.dbboys.dialect.genericjdbc.GeneralJdbcDdlRepository;
import com.dbboys.dialect.mysql.MysqlDdlRepository;
import com.dbboys.dialect.postgresql.PostgresqlDdlRepository;
import com.dbboys.dialect.sqlserver.SqlserverDdlRepository;
import com.dbboys.service.ddl.TableDataDdlSplitter;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class TableDdlPartsRepositoryTest {

    @Test
    public void defaultPartsPutEverythingInPre() throws Exception {
        DdlRepository repo = new GeneralJdbcDdlRepository();
        DdlRepository.TableDdlParts parts = repo.printTableDdlParts(null, "t");
        Assert.assertEquals(repo.printTableWithDependencies(null, "t"), parts.preDataSql(),
                "default pre DDL equals existing table DDL");
        Assert.assertEquals("", parts.postDataSql(), "default post DDL is empty");
    }

    @Test
    public void mysqlPartsDeferTriggersAfterInlineIndexesAndResetDelimiter() throws Exception {
        FakeJdbc jdbc = new FakeJdbc("testdb", "testdb", (sql, params) -> {
            if (sql.startsWith("SHOW CREATE TABLE")) {
                return List.of(row("Table", "t", "Create Table",
                        "CREATE TABLE `t` (\n  `id` int NOT NULL,\n  PRIMARY KEY (`id`),\n  KEY `idx_t` (`id`)\n) ENGINE=InnoDB"));
            }
            if (sql.contains("from information_schema.triggers")) {
                return List.of(row("trigger_name", "trg_a"), row("trigger_name", "trg_b"));
            }
            if (sql.startsWith("SHOW CREATE TRIGGER")) {
                String name = sql.contains("`trg_a`") ? "trg_a" : "trg_b";
                return List.of(row("SQL Original Statement",
                        "CREATE TRIGGER `" + name + "` AFTER INSERT ON `t` FOR EACH ROW INSERT INTO audit VALUES (1);"));
            }
            return List.of();
        });
        MysqlDdlRepository repo = new MysqlDdlRepository();
        Connection conn = jdbc.connection();

        DdlRepository.TableDdlParts parts = repo.printTableDdlParts(conn, "t");

        Assert.assertContains(parts.preDataSql(), "CREATE TABLE `t`", "pre contains table DDL");
        Assert.assertContains(parts.preDataSql(), "KEY `idx_t`", "secondary index stays inline in pre DDL");
        Assert.assertNotContains(parts.preDataSql(), "CREATE TRIGGER", "trigger not in pre DDL");
        Assert.assertTrue(parts.preDataSql().endsWith(";"), "pre table DDL ends with semicolon");

        String post = parts.postDataSql();
        Assert.assertContains(post, "CREATE TRIGGER `trg_a`", "post has first trigger");
        Assert.assertContains(post, "CREATE TRIGGER `trg_b`", "post has second trigger");
        Assert.assertTrue(post.indexOf("trg_a") < post.indexOf("trg_b"), "triggers ordered");
        Assert.assertTrue(post.trim().endsWith("DELIMITER ;"), "post resets delimiter to semicolon");
        Assert.assertEquals(3, post.split("DELIMITER \\$\\$", -1).length,
                "each trigger is wrapped in its own DELIMITER $$ block");

        Call triggerListCall = jdbc.findCall("from information_schema.triggers");
        Assert.assertEquals(List.of("testdb", "t"), triggerListCall.params(),
                "trigger lookup bound to schema and table");
    }

    @Test
    public void mysqlPartsWithoutTriggersHaveEmptyPost() throws Exception {
        FakeJdbc jdbc = new FakeJdbc("testdb", "testdb", (sql, params) -> {
            if (sql.startsWith("SHOW CREATE TABLE")) {
                return List.of(row("Table", "t", "Create Table", "CREATE TABLE `t` (`id` int NOT NULL) ENGINE=InnoDB"));
            }
            return List.of();
        });
        DdlRepository.TableDdlParts parts =
                new MysqlDdlRepository().printTableDdlParts(jdbc.connection(), "t");
        Assert.assertEquals("", parts.postDataSql(), "no triggers means empty post section");
        Assert.assertNotContains(parts.preDataSql(), "DELIMITER", "pre section has no delimiter directives");
    }

    @Test
    public void postgresPartsPutTableBodyInPreAndIndexFkTriggerInPost() throws Exception {
        FakeJdbc jdbc = new FakeJdbc("postgres", "public", (sql, params) -> {
            if (sql.contains("pg_get_indexdef(i.indexrelid)")) {
                return List.of(row("indexdef", "CREATE INDEX idx_item_name ON public.item USING btree (name)"));
            }
            if (sql.contains("SELECT i.relname")) {
                return List.of(row("relname", "idx_item_name"));
            }
            if (sql.contains("pg_get_triggerdef(t.oid)")) {
                return List.of(row("def",
                        "CREATE TRIGGER trg_item AFTER INSERT ON public.item FOR EACH ROW EXECUTE FUNCTION trg_fn()"));
            }
            if (sql.contains("SELECT t.tgname")) {
                return List.of(row("tgname", "trg_item"));
            }
            if (sql.contains("c.contype = 'f'")) {
                return List.of(row("conname", "fk_item_pid", "def",
                        "FOREIGN KEY (pid) REFERENCES parent(id)"));
            }
            if (sql.contains("c.contype IN ('u','c','x')")) {
                return List.of(row("conname", "uq_item_id", "def", "UNIQUE (id)"));
            }
            if (sql.contains("con.contype = 'p'")) {
                return List.of(row("conname", "item_pkey", "column_name", "id"));
            }
            if (sql.contains("pg_catalog.format_type")) {
                return List.of(row("column_name", "id", "data_type", "integer", "not_null", true));
            }
            return List.of();
        });
        PostgresqlDdlRepository repo = new PostgresqlDdlRepository();
        Connection conn = jdbc.connection();

        DdlRepository.TableDdlParts parts = repo.printTableDdlParts(conn, "public.item");

        Assert.assertContains(parts.preDataSql(), "CREATE TABLE", "pre has CREATE TABLE");
        Assert.assertContains(parts.preDataSql(), "UNIQUE (id)", "unique constraint stays inline in pre");
        Assert.assertNotContains(parts.preDataSql(), "FOREIGN KEY", "foreign key moved out of pre DDL");
        Assert.assertNotContains(parts.preDataSql(), "CREATE INDEX", "index moved out of pre DDL");
        Assert.assertNotContains(parts.preDataSql(), "CREATE TRIGGER", "trigger not in pre DDL");

        String post = parts.postDataSql();
        Assert.assertContains(post, "CREATE INDEX idx_item_name", "index in post DDL");
        Assert.assertContains(post, "FOREIGN KEY (pid) REFERENCES parent(id)", "foreign key in post DDL");
        Assert.assertContains(post, "CREATE TRIGGER trg_item", "trigger in post DDL");
        Assert.assertTrue(post.indexOf("CREATE INDEX") < post.indexOf("FOREIGN KEY")
                        && post.indexOf("FOREIGN KEY") < post.indexOf("CREATE TRIGGER"),
                "post order is index -> foreign key -> trigger");
        Assert.assertTrue(post.trim().endsWith(";"), "post trigger ends with semicolon");
        Assert.assertNotContains(post, "-- ### START", "single-table post has no injected section marker");

        TableDataDdlSplitter.Parts exportParts = TableDataDdlSplitter.splitForExport(
                "POSTGRESQL", parts.preDataSql(), parts.postDataSql());
        Assert.assertContains(exportParts.preDataSql(), "UNIQUE (id)", "splitter keeps inline unique constraint");
        Assert.assertNotContains(exportParts.preDataSql(), "FOREIGN KEY", "splitter keeps FK out of pre");
        Assert.assertNotContains(exportParts.preDataSql(), "CREATE INDEX", "splitter keeps index out of pre");
        Assert.assertEquals(parts.postDataSql(), exportParts.postDataSql(), "post unchanged by splitter");
        Assert.assertContains(repo.printTableWithDependencies(conn, "public.item"), "CREATE TRIGGER trg_item",
                "view-DDL output unchanged");

        Call triggerCall = jdbc.findCall("SELECT t.tgname");
        Assert.assertEquals(List.of("public", "item"), triggerCall.params(),
                "PG trigger lookup bound to schema and table");
    }

    @Test
    public void sqlserverPartsDeferIndexForeignKeyAndTriggerInOrder() throws Exception {
        FakeJdbc jdbc = new FakeJdbc("TESTDB", "dbo", (sql, params) -> {
            if (sql.contains("dc.definition AS column_default")) {
                return List.of(row("name", "id", "type_name", "int", "max_length", 4,
                        "precision", 10, "scale", 0, "is_nullable", false, "is_identity", false,
                        "column_default", null));
            }
            if (sql.contains("SELECT i.name, i.type_desc, i.is_unique")) {
                return List.of(row("name", "IX_ITEM_NAME", "type_desc", "NONCLUSTERED", "is_unique", false));
            }
            if (sql.contains("ic.is_descending_key")) {
                return List.of(row("name", "id", "is_descending_key", false));
            }
            if (sql.contains("FROM sys.foreign_keys fk")) {
                return List.of(row("fk_name", "FK_ITEM_PID", "table_name", "ITEM",
                        "ref_schema_name", "dbo", "ref_table_name", "PARENT",
                        "delete_referential_action", (short) 1, "update_referential_action", (short) 0,
                        "columns_csv", "[id]", "ref_columns_csv", "[id]"));
            }
            if (sql.contains("SELECT tr.name")) {
                return List.of(row("trname", "TRG_1"), row("trname", "TRG_2"));
            }
            if (sql.contains("SELECT m.definition")) {
                String trigName = String.valueOf(params.get(1));
                return List.of(row("definition", "CREATE TRIGGER [dbo].[" + trigName
                        + "] ON [dbo].[ITEM] AFTER INSERT AS BEGIN INSERT INTO audit_log VALUES (1); END"));
            }
            return List.of();
        });
        SqlserverDdlRepository repo = new SqlserverDdlRepository();
        Connection conn = jdbc.connection();

        DdlRepository.TableDdlParts parts = repo.printTableDdlParts(conn, "ITEM");

        Assert.assertContains(parts.preDataSql(), "CREATE TABLE [dbo].[ITEM]", "pre has CREATE TABLE");
        Assert.assertNotContains(parts.preDataSql(), "IX_ITEM_NAME", "index moved out of pre DDL");
        Assert.assertNotContains(parts.preDataSql(), "FOREIGN KEY", "foreign key moved out of pre DDL");
        Assert.assertNotContains(parts.preDataSql(), "TRG_", "triggers absent from pre DDL");

        String post = parts.postDataSql();
        int indexPos = post.indexOf("IX_ITEM_NAME");
        int fkPos = post.indexOf("FK_ITEM_PID");
        int trg1Pos = post.indexOf("TRG_1");
        int trg2Pos = post.indexOf("TRG_2");
        Assert.assertTrue(indexPos >= 0 && fkPos > indexPos && trg1Pos > fkPos && trg2Pos > trg1Pos,
                "post order is index -> foreign key -> triggers in order: " + post);
        Assert.assertContains(post, "FOREIGN KEY ([id]) REFERENCES [dbo].[PARENT] ([id])",
                "SQL Server single-table FK DDL generated");
        Assert.assertTrue(post.trim().endsWith("END;"), "trigger terminator semicolon appended");
        Assert.assertNotContains(post, "-- ### START", "post has no database section markers");

        TableDataDdlSplitter.Parts exportParts = TableDataDdlSplitter.splitForExport(
                "SQLSERVER", parts.preDataSql(), parts.postDataSql());
        Assert.assertEquals(parts.preDataSql(), exportParts.preDataSql(), "pre unchanged by splitter");
        Assert.assertEquals(parts.postDataSql(), exportParts.postDataSql(), "post unchanged by splitter");
        Assert.assertContains(repo.printTableWithDependencies(conn, "ITEM"), "IX_ITEM_NAME",
                "view-DDL still includes indexes");

        Call triggerCall = jdbc.findCall("SELECT tr.name");
        Assert.assertEquals(List.of("dbo", "ITEM"), triggerCall.params(),
                "SQL Server trigger lookup bound to schema and table name");
    }

    @Test
    public void db2PartsDeferIndexForeignKeyAndTriggerInOrder() throws Exception {
        FakeJdbc jdbc = new FakeJdbc("TESTDB", "DB2USR", (sql, params) -> {
            if (sql.contains("SYSIBM.SYSDUMMY1")) {
                return List.of(row("C1", "DB2USR"));
            }
            if (sql.contains("COALESCE(REMARKS, '')") || sql.contains("REMARKS IS NOT NULL")) {
                return List.of();
            }
            if (sql.contains("FROM SYSCAT.COLUMNS")) {
                return List.of(row("COLNAME", "ID", "TYPENAME", "INTEGER", "LENGTH", 4,
                        "SCALE", 0, "NULLS", "N", "DEFAULT", null, "IDENTITY", "N", "HIDDEN", "N"));
            }
            if (sql.contains("FROM SYSCAT.INDEXCOLUSE")) {
                return List.of(row("COLNAME", "NAME", "COLORDER", "A"));
            }
            if (sql.contains("FROM SYSCAT.INDEXES i")) {
                return List.of(row("INDSCHEMA", "DB2USR", "INDNAME", "IDX_ITEM", "UNIQUERULE", "D"));
            }
            if (sql.contains("SELECT TRIGSCHEMA, TRIGNAME")) {
                return List.of(
                        row("TRIGSCHEMA", "DB2USR", "TRIGNAME", "TRG_A"),
                        row("TRIGSCHEMA", "DB2USR", "TRIGNAME", "TRG_B"));
            }
            if (sql.strip().startsWith("SELECT TEXT")) {
                String trigName = String.valueOf(params.get(1));
                return List.of(row("TEXT", "CREATE TRIGGER \"DB2USR\".\"" + trigName
                        + "\" AFTER INSERT ON \"DB2USR\".\"ITEM\" FOR EACH ROW BEGIN ATOMIC "
                        + "INSERT INTO AUDIT_LOG VALUES (1); END"));
            }
            return List.of();
        });
        jdbc.importedKeys = List.of(row(
                "FK_NAME", "FK_ITEM_PID",
                "KEY_SEQ", (short) 1,
                "FKCOLUMN_NAME", "PID",
                "PKCOLUMN_NAME", "ID",
                "PKTABLE_SCHEM", "DB2USR",
                "PKTABLE_NAME", "PARENT",
                "DELETE_RULE", (short) 3,
                "UPDATE_RULE", (short) 3));
        Db2DdlRepository repo = new Db2DdlRepository();
        Connection conn = jdbc.connection();

        DdlRepository.TableDdlParts parts = repo.printTableDdlParts(conn, "ITEM");

        Assert.assertContains(parts.preDataSql(), "CREATE TABLE \"DB2USR\".\"ITEM\"", "pre has CREATE TABLE");
        Assert.assertNotContains(parts.preDataSql(), "FOREIGN KEY (", "foreign key moved out of pre DDL");
        Assert.assertNotContains(parts.preDataSql(), "IDX_ITEM", "index moved out of pre DDL");
        Assert.assertNotContains(parts.preDataSql(), "TRG_A", "trigger absent from pre DDL");

        String post = parts.postDataSql();
        int indexPos = post.indexOf("IDX_ITEM");
        int fkPos = post.indexOf("FOREIGN KEY");
        int trg1Pos = post.indexOf("TRG_A");
        int trg2Pos = post.indexOf("TRG_B");
        Assert.assertTrue(indexPos >= 0 && fkPos > indexPos && trg1Pos > fkPos && trg2Pos > trg1Pos,
                "post order is index -> foreign key -> triggers in order");
        Assert.assertTrue(post.trim().endsWith("END;"), "DB2 trigger terminator semicolon appended");
        Assert.assertNotContains(post, "-- ### START", "post has no database section markers");

        TableDataDdlSplitter.Parts exportParts = TableDataDdlSplitter.splitForExport(
                "DB2", parts.preDataSql(), parts.postDataSql());
        Assert.assertEquals(parts.preDataSql(), exportParts.preDataSql(), "pre unchanged by splitter");
        Assert.assertEquals(parts.postDataSql(), exportParts.postDataSql(), "post unchanged by splitter");
        Assert.assertContains(repo.printTableWithDependencies(conn, "ITEM"), "IDX_ITEM",
                "view-DDL still includes index");

        Call triggerCall = jdbc.findCall("SELECT TRIGSCHEMA, TRIGNAME");
        Assert.assertEquals(List.of("DB2USR", "ITEM"), triggerCall.params(),
                "DB2 trigger lookup bound to table schema and table name");
    }

    private static LinkedHashMap<String, Object> row(Object... keyValues) {
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private record Call(String sql, List<Object> params) {
    }

    @FunctionalInterface
    private interface Responder {
        List<LinkedHashMap<String, Object>> rows(String sql, List<Object> params) throws Exception;
    }

    private static final class FakeJdbc {
        private final String catalog;
        private final String schema;
        private final Responder responder;
        private final List<Call> calls = new ArrayList<>();
        private List<LinkedHashMap<String, Object>> importedKeys = List.of();

        FakeJdbc(String catalog, String schema, Responder responder) {
            this.catalog = catalog;
            this.schema = schema;
            this.responder = responder;
        }

        Call findCall(String fragment) {
            for (Call call : calls) {
                if (call.sql().contains(fragment)) {
                    return call;
                }
            }
            throw new AssertionError("no executed query containing <" + fragment + ">");
        }

        Connection connection() {
            return proxy(Connection.class, (p, method, args) -> {
                switch (method.getName()) {
                    case "getCatalog": return catalog;
                    case "getSchema": return schema;
                    case "getMetaData": return metaData();
                    case "createStatement": return statement();
                    case "prepareStatement": return preparedStatement((String) args[0]);
                    case "isClosed": return false;
                    default: return defaultValue(method.getReturnType());
                }
            });
        }

        private DatabaseMetaData metaData() {
            return proxy(DatabaseMetaData.class, (p, method, args) -> {
                if ("getImportedKeys".equals(method.getName())) {
                    return resultSet(importedKeys);
                }
                if (method.getReturnType() == ResultSet.class) {
                    return resultSet(List.of());
                }
                return defaultValue(method.getReturnType());
            });
        }

        private Statement statement() {
            return proxy(Statement.class, (p, method, args) -> {
                switch (method.getName()) {
                    case "executeQuery":
                        String sql = (String) args[0];
                        List<LinkedHashMap<String, Object>> rows = responder.rows(sql, List.of());
                        calls.add(new Call(sql, List.of()));
                        return resultSet(rows);
                    case "execute": return false;
                    default: return defaultValue(method.getReturnType());
                }
            });
        }

        private PreparedStatement preparedStatement(String sql) {
            Map<Integer, Object> bound = new TreeMap<>();
            return proxy(PreparedStatement.class, (p, method, args) -> {
                switch (method.getName()) {
                    case "setObject":
                    case "setString":
                    case "setInt":
                        bound.put((Integer) args[0], args[1]);
                        return null;
                    case "executeQuery":
                        List<Object> params = new ArrayList<>(bound.values());
                        List<LinkedHashMap<String, Object>> rows = responder.rows(sql, params);
                        calls.add(new Call(sql, params));
                        return resultSet(rows);
                    default: return defaultValue(method.getReturnType());
                }
            });
        }

        private ResultSet resultSet(List<LinkedHashMap<String, Object>> rows) {
            int[] cursor = {-1};
            return proxy(ResultSet.class, (p, method, args) -> {
                String name = method.getName();
                switch (name) {
                    case "next": return ++cursor[0] < rows.size();
                    case "wasNull": return false;
                    case "getString":
                    case "getObject":
                        Object value = valueAt(rows.get(cursor[0]), args[0]);
                        if ("getString".equals(name) && value != null) return String.valueOf(value);
                        return value;
                    case "getBoolean": return toBoolean(valueAt(rows.get(cursor[0]), args[0]));
                    case "getInt": return toLong(valueAt(rows.get(cursor[0]), args[0])).intValue();
                    case "getLong": return toLong(valueAt(rows.get(cursor[0]), args[0]));
                    case "getShort": return toLong(valueAt(rows.get(cursor[0]), args[0])).shortValue();
                    default: return defaultValue(method.getReturnType());
                }
            });
        }

        private static Object valueAt(LinkedHashMap<String, Object> row, Object keyOrIndex) {
            if (keyOrIndex instanceof Integer index) {
                List<Object> values = new ArrayList<>(row.values());
                return values.get(index - 1);
            }
            String key = String.valueOf(keyOrIndex);
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(key)) {
                    return entry.getValue();
                }
            }
            return row.size() == 1 ? row.values().iterator().next() : null;
        }

        private static Boolean toBoolean(Object value) {
            if (value instanceof Boolean b) return b;
            if (value instanceof Number n) return n.intValue() != 0;
            return value != null && ("true".equalsIgnoreCase(value.toString()) || "1".equals(value.toString()));
        }

        private static Long toLong(Object value) {
            if (value instanceof Number n) return n.longValue();
            return value == null ? 0L : Long.parseLong(value.toString());
        }

        private static Object defaultValue(Class<?> type) {
            if (!type.isPrimitive()) return null;
            if (type == boolean.class) return false;
            if (type == byte.class) return (byte) 0;
            if (type == short.class) return (short) 0;
            if (type == int.class) return 0;
            if (type == long.class) return 0L;
            if (type == float.class) return 0f;
            if (type == double.class) return 0d;
            if (type == char.class) return '\0';
            return null;
        }

        @SuppressWarnings("unchecked")
        private static <T> T proxy(Class<T> type, InvocationHandler handler) {
            return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
        }
    }
}
