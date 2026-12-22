package com.dbboys.dialect.common;

import com.dbboys.core.DdlRepository;
import com.dbboys.core.DdlSink;
import com.dbboys.dialect.db2.Db2DdlRepository;
import com.dbboys.dialect.oracle.OracleDdlRepository;
import com.dbboys.dialect.postgresql.PostgresqlDdlRepository;
import com.dbboys.dialect.sqlserver.SqlserverDdlRepository;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class DatabaseDdlStreamBaselineTest {

    private static final String SQLSERVER_PRE_B64 = "Q1JFQVRFIFRBQkxFIFtJVEVNXSAoCiAgW0lEXSBpbnQgREVGQVVMVCAwIE5PVCBOVUxMCik7CgpDUkVBVEUgVEFCTEUgW1BBUkVOVF0gKAogIFtJRF0gaW50IE5PVCBOVUxMCik7";
    private static final String SQLSERVER_POST_B64 = "Q1JFQVRFIE5PTkNMVVNURVJFRCBJTkRFWCBbSVhfSVRFTV9OQU1FXSBPTiBbSVRFTV0gKFtJRF0pOwoKQUxURVIgVEFCTEUgW0lURU1dIEFERCBDT05TVFJBSU5UIFtGS19JVEVNX1BJRF0gRk9SRUlHTiBLRVkgKFtQSURdKSBSRUZFUkVOQ0VTIFtQQVJFTlRdIChbSURdKSBPTiBERUxFVEUgQ0FTQ0FERTsKCkNSRUFURSBUUklHR0VSIFtUUkdfSVRFTV0gT04gW0lURU1dIEFGVEVSIElOU0VSVCBBUyBCRUdJTiBTRVQgTk9DT1VOVCBPTjsgSU5TRVJUIElOVE8gYXVkaXRfbG9nIFZBTFVFUyAoMSk7IEVORDs=";
    private static final String PG_PRE_B64 = "LS0gPT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09Ci0tIFBvc3RncmVTUUwgU2NoZW1hIERETCBFeHBvcnQ6IHB1YmxpYwotLSA9PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT09PT0KCgpDUkVBVEUgVEFCTEUgIml0ZW0iICgKICAgICJpZCIgaW50ZWdlciBOT1QgTlVMTCwKICAgICJwaWQiIGludGVnZXIsCiAgICBDT05TVFJBSU5UICJpdGVtX3BrZXkiIFBSSU1BUlkgS0VZICgiaWQiKSwKICAgIENPTlNUUkFJTlQgInVxX2l0ZW1faWQiIFVOSVFVRSAoaWQpCik7CgoKCgo=";
    private static final String PG_POST_B64 = "CkNSRUFURSBJTkRFWCBpZHhfaXRlbV9waWQgT04gaXRlbSBVU0lORyBidHJlZSAocGlkKTsKCgoKCkFMVEVSIFRBQkxFICJpdGVtIiBBREQgQ09OU1RSQUlOVCAiZmtfaXRlbV9waWQiIEZPUkVJR04gS0VZIChwaWQpIFJFRkVSRU5DRVMgcGFyZW50KGlkKTsKCgoKCkNSRUFURSBUUklHR0VSIHRyZ19pdGVtIEFGVEVSIElOU0VSVCBPTiBpdGVtIEZPUiBFQUNIIFJPVyBFWEVDVVRFIEZVTkNUSU9OIHRyZ19mbigpOwoKCgo=";
    private static final String DB2_PRE_B64 = "Q1JFQVRFIFNDSEVNQSAiREIyVVNSIjsKClNFVCBDVVJSRU5UIFNDSEVNQSAiREIyVVNSIjsKCkNSRUFURSBUQUJMRSAiSVRFTSIgKAogICJJRCIgSU5URUdFUiBOT1QgTlVMTAopOwoK";
    private static final String DB2_POST_B64 = "CgpDUkVBVEUgSU5ERVggIklEWF9JVEVNIiBPTiAiSVRFTSIgKCJJRCIpOwoKCgoKCkFMVEVSIFRBQkxFICJJVEVNIiBBREQgQ09OU1RSQUlOVCAiRktfSVRFTV9QSUQiIEZPUkVJR04gS0VZICgiSUQiKSBSRUZFUkVOQ0VTICJQQVJFTlQiICgiSUQiKTsKCgoKQ1JFQVRFIFRSSUdHRVIgIlRSR19JVEVNIiBBRlRFUiBJTlNFUlQgT04gIklURU0iIEZPUiBFQUNIIFJPVyBCRUdJTiBBVE9NSUMgSU5TRVJUIElOVE8gQVVESVRfTE9HIFZBTFVFUyAoMSk7IEVORDsKCg==";
    private static final String ORACLE_PRE_B64 = "CkNSRUFURSBUQUJMRSAiSVRFTSIgKAogICJJRCIgTlVNQkVSKDEwLDApIE5PVCBOVUxMIEVOQUJMRSwKICAiUElEIiBOVU1CRVIoMTAsMCksCiAgQ09OU1RSQUlOVCAiUEtfSVRFTSIgUFJJTUFSWSBLRVkgKCJJRCIpIEVOQUJMRQopOwoKCgoKCkNPTU1FTlQgT04gVEFCTEUgIklURU0iIElTICdpdGVtIGNvbW1lbnQnOwoKCgpDT01NRU5UIE9OIENPTFVNTiAiSVRFTSIuIklEIiBJUyAnaWQgY29tbWVudCc7Cgo=";
    private static final String ORACLE_POST_B64 = "CkNSRUFURSBJTkRFWCAiSVhfSVRFTV9QSUQiIE9OICJJVEVNIiAoIlBJRCIpOwoKCgoKQUxURVIgVEFCTEUgIklURU0iIEFERCBDT05TVFJBSU5UICJGS19JVEVNX1BJRCIgRk9SRUlHTiBLRVkgKCJQSUQiKSBSRUZFUkVOQ0VTICJQQVJFTlQiICgiSUQiKSBFTkFCTEU7CgoKCgpDUkVBVEUgT1IgUkVQTEFDRSBUUklHR0VSICJUUkdfSVRFTSIgQUZURVIgSU5TRVJUIE9OICJJVEVNIiBGT1IgRUFDSCBST1cgQkVHSU4gTlVMTDsgRU5EOwovCgoKCg==";

    @Test
    public void sectionHelpersDoNotGenerateObjectComments() {
        Assert.assertEquals("", DdlRepository.sectionStart(DdlRepository.SECTION_TABLE),
                "section start generates no object comment");
        Assert.assertEquals("\n\n", DdlRepository.sectionEnd(DdlRepository.SECTION_TABLE),
                "section end keeps only spacing");
        Assert.assertNotContains(DdlRepository.sectionStart(DdlRepository.SECTION_VIEW), "--",
                "section helper emits no comment marker");
    }

    static FakeJdbc sqlServerLikeJdbc() {
        return new FakeJdbc("TESTDB", "dbo", (sql, params) -> {
            if (sql.contains("SELECT t.name") && sql.contains("FROM sys.tables t")) {
                return List.of(row("name", "ITEM"), row("name", "PARENT"));
            }
            if (sql.contains("dc.definition AS column_default")) {
                String table = String.valueOf(params.get(1));
                return List.of(row("name", "ID", "type_name", "int", "max_length", 4,
                        "precision", 10, "scale", 0, "is_nullable", false, "is_identity", false,
                        "column_default", "PARENT".equals(table) ? null : 0));
            }
            if (sql.contains("ic.is_descending_key")) {
                return List.of(row("name", "ID", "is_descending_key", false));
            }
            if (sql.contains("SELECT i.name, i.type_desc, i.is_unique")) {
                return List.of(row("name", "IX_ITEM_NAME",
                        "type_desc", "NONCLUSTERED", "is_unique", false));
            }
            if (sql.contains("FROM sys.indexes i") && sql.contains("t.name AS table_name")) {
                return List.of(row("table_name", "ITEM", "name", "IX_ITEM_NAME",
                        "type_desc", "NONCLUSTERED", "is_unique", false));
            }
            if (sql.contains("FROM sys.foreign_keys fk")) {
                return List.of(row("fk_name", "FK_ITEM_PID", "table_name", "ITEM",
                        "ref_schema_name", "dbo", "ref_table_name", "PARENT",
                        "delete_referential_action", (short) 1, "update_referential_action", (short) 0,
                        "columns_csv", "[PID]", "ref_columns_csv", "[ID]"));
            }
            if (sql.contains("SELECT tr.name")) {
                return List.of(row("trname", "TRG_ITEM"));
            }
            if (sql.contains("SELECT m.definition")) {
                return List.of(row("definition", "CREATE TRIGGER [dbo].[TRG_ITEM] ON [dbo].[ITEM] "
                        + "AFTER INSERT AS BEGIN SET NOCOUNT ON; INSERT INTO audit_log VALUES (1); END"));
            }
            return List.of();
        });
    }

    @Test
    public void sqlServerStreamBaselineAndQueryCounts() throws Exception {
        FakeJdbc jdbc = sqlServerLikeJdbc();
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        new SqlserverDdlRepository().streamDatabaseDdlParts(
                jdbc.connection(), "dbo", DdlSink.of(pre), DdlSink.of(post), null);

        assertGolden("SQLSERVER_PRE", SQLSERVER_PRE_B64, pre.toString());
        assertGolden("SQLSERVER_POST", SQLSERVER_POST_B64, post.toString());
        Assert.assertEquals(1L, jdbc.countCalls("FROM sys.foreign_keys fk"),
                "SQL Server stream still fetches schema foreign keys in one query");
        Assert.assertEquals(1L, jdbc.countCalls("SELECT t.name AS table_name, i.name"),
                "SQL Server stream still fetches schema index rows in one query");
    }

    static FakeJdbc postgresLikeJdbc() {
        return new FakeJdbc("postgres", "public", (sql, params) -> {
            if (sql.contains("FROM information_schema.tables")) {
                if (params.size() >= 2 && "BASE TABLE".equals(params.get(1))) {
                    return List.of(row("table_name", "item"));
                }
                return List.of();
            }
            if (sql.contains("pg_catalog.format_type")) {
                return List.of(
                        row("column_name", "id", "data_type", "integer", "not_null", true),
                        row("column_name", "pid", "data_type", "integer", "not_null", false));
            }
            if (sql.contains("con.contype = 'p'")) {
                return List.of(row("conname", "item_pkey", "column_name", "id"));
            }
            if (sql.contains("c.contype IN ('u','c','x')")) {
                return List.of(row("conname", "uq_item_id", "def", "UNIQUE (id)"));
            }
            if (sql.contains("pg_catalog.pg_index x")) {
                return List.of(row("relname", "idx_item_pid"));
            }
            if (sql.contains("pg_catalog.pg_get_indexdef")) {
                return List.of(row("indexdef",
                        "CREATE INDEX idx_item_pid ON public.item USING btree (pid)"));
            }
            if (sql.contains("c.contype = 'f'")) {
                return List.of(row("conname", "fk_item_pid",
                        "def", "FOREIGN KEY (pid) REFERENCES public.parent(id)"));
            }
            if (sql.contains("SELECT DISTINCT trigger_name")) {
                return List.of(row("trigger_name", "trg_item"));
            }
            if (sql.contains("SELECT t.tgname")) {
                return List.of(row("tgname", "trg_item"));
            }
            if (sql.contains("pg_catalog.pg_get_triggerdef")) {
                return List.of(row("def",
                        "CREATE TRIGGER trg_item AFTER INSERT ON public.item FOR EACH ROW EXECUTE FUNCTION trg_fn()"));
            }
            return List.of();
        });
    }

    @Test
    public void postgresStreamBaselineAndQueryCounts() throws Exception {
        FakeJdbc jdbc = postgresLikeJdbc();
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        new PostgresqlDdlRepository().streamDatabaseDdlParts(
                jdbc.connection(), "public", DdlSink.of(pre), DdlSink.of(post), null);

        assertGolden("PG_PRE", PG_PRE_B64, pre.toString());
        assertGolden("PG_POST", PG_POST_B64, post.toString());
        Assert.assertEquals(1L, jdbc.countCalls("pg_catalog.pg_index x"),
                "PG stream still fetches index names once per table");
        Assert.assertEquals(1L, jdbc.countCalls("c.contype = 'f'"),
                "PG stream still fetches foreign keys once per table");
    }

    static FakeJdbc db2LikeJdbc() {
        FakeJdbc jdbc = new FakeJdbc("TESTDB", "DB2USR", (sql, params) -> {
            if (sql.contains("SYSIBM.SYSDUMMY1")) {
                return List.of(row("C1", "DB2USR"));
            }
            if (sql.contains("TYPE IN ('T', 'S', 'N', 'H', 'U')")) {
                return List.of(row("TABNAME", "ITEM"));
            }
            if (sql.contains("COALESCE(REMARKS, '')") || sql.contains("REMARKS IS NOT NULL")) {
                return List.of();
            }
            if (sql.contains("FROM SYSCAT.COLUMNS")) {
                return List.of(row("COLNAME", "ID", "TYPENAME", "INTEGER", "LENGTH", 4,
                        "SCALE", 0, "NULLS", "N", "DEFAULT", null, "IDENTITY", "N", "HIDDEN", "N"));
            }
            if (sql.contains("FROM SYSCAT.INDEXES i")) {
                return List.of(row("INDSCHEMA", "DB2USR", "INDNAME", "IDX_ITEM", "UNIQUERULE", "D"));
            }
            if (sql.contains("FROM SYSCAT.INDEXCOLUSE")) {
                return List.of(row("COLNAME", "ID", "COLORDER", "A"));
            }
            if (sql.contains("SELECT TRIGNAME")) {
                return List.of(row("TRIGNAME", "TRG_ITEM"));
            }
            if (sql.contains("SELECT TRIGSCHEMA, TRIGNAME")) {
                return List.of(row("TRIGSCHEMA", "DB2USR", "TRIGNAME", "TRG_ITEM"));
            }
            if (sql.strip().startsWith("SELECT TEXT")) {
                return List.of(row("TEXT", "CREATE TRIGGER \"DB2USR\".\"TRG_ITEM\" AFTER INSERT ON "
                        + "\"DB2USR\".\"ITEM\" FOR EACH ROW BEGIN ATOMIC INSERT INTO AUDIT_LOG VALUES (1); END"));
            }
            return List.of();
        });
        jdbc.importedKeysByTable.put("ITEM", List.of(row(
                "FK_NAME", "FK_ITEM_PID", "KEY_SEQ", (short) 1,
                "FKCOLUMN_NAME", "ID", "PKCOLUMN_NAME", "ID",
                "PKTABLE_SCHEM", "DB2USR", "PKTABLE_NAME", "PARENT",
                "DELETE_RULE", (short) 3, "UPDATE_RULE", (short) 3)));
        return jdbc;
    }

    @Test
    public void db2StreamBaselineAndQueryCounts() throws Exception {
        FakeJdbc jdbc = db2LikeJdbc();
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        new Db2DdlRepository().streamDatabaseDdlParts(
                jdbc.connection(), "DB2USR", DdlSink.of(pre), DdlSink.of(post), null);

        assertGolden("DB2_PRE", DB2_PRE_B64, pre.toString());
        assertGolden("DB2_POST", DB2_POST_B64, post.toString());
        Assert.assertEquals(1L, jdbc.countCalls("FROM SYSCAT.INDEXES i"),
                "DB2 stream still queries index list once per table");
    }

    @Test
    public void oracleStreamBaselineAndQueryCounts() throws Exception {
        FakeJdbc jdbc = oracleLikeJdbc("APP", false);
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        new OracleDdlRepository().streamDatabaseDdlParts(
                jdbc.connection(), "APP", DdlSink.of(pre), DdlSink.of(post), null);

        assertGolden("ORACLE_PRE", ORACLE_PRE_B64, pre.toString());
        assertGolden("ORACLE_POST", ORACLE_POST_B64, post.toString());
        Assert.assertEquals(1L, jdbc.countCalls("constraint_type = 'R'"),
                "Oracle stream still queries schema foreign key names in one query");
        Assert.assertEquals(1L, jdbc.countCalls("all_tab_comments") ,
                "Oracle stream still queries schema table comments in one query");
    }

    @Test
    public void oracleExportReliesOnEmitSchemaFalseAndCreatesSharedQueueTableOnce() throws Exception {
        FakeJdbc jdbc = new FakeJdbc("ORCL", "APP", (sql, params) -> {
            if (sql.contains("from all_queues")) {
                return List.of(
                        row("name", "TEST_QUEUE1", "owner", "APP", "queue_table", "TEST_QTAB"),
                        row("name", "TEST_QUEUE2", "owner", "APP", "queue_table", "TEST_QTAB"));
            }
            if (sql.contains("DBMS_METADATA.GET_DDL") && params.size() >= 3) {
                String objectType = String.valueOf(params.get(0));
                String objectName = String.valueOf(params.get(1));
                if ("AQ_QUEUE_TABLE".equals(objectType)) {
                    return List.of(row("ddl", "BEGIN DBMS_AQADM.CREATE_QUEUE_TABLE("
                            + "QUEUE_TABLE => '\"" + objectName + "\"', "
                            + "QUEUE_PAYLOAD_TYPE => 'RAW'); END;"));
                }
                if ("AQ_QUEUE".equals(objectType)) {
                    return List.of(row("ddl", "BEGIN DBMS_AQADM.CREATE_QUEUE("
                            + "QUEUE_NAME => '\"" + objectName + "\"', "
                            + "QUEUE_TABLE => '\"TEST_QTAB\"'); END;"));
                }
            }
            return List.of();
        });
        OracleFamilyDdlRepository repository = new OracleDdlRepository();
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();

        repository.streamDatabaseDdlParts(jdbc.connection(), "APP",
                DdlSink.of(pre), DdlSink.of(post), null);

        String ddl = pre.toString();
        int tableIndex = ddl.indexOf("CREATE_QUEUE_TABLE");
        int queue1Index = ddl.indexOf("CREATE_QUEUE(", tableIndex + 1);
        int queue2Index = ddl.indexOf("CREATE_QUEUE(", queue1Index + 1);
        Assert.assertTrue(tableIndex >= 0, "queue table DDL is exported");
        Assert.assertTrue(queue1Index > tableIndex, "queue table is created before its queues");
        Assert.assertTrue(queue2Index > queue1Index, "both queues are exported");
        Assert.assertContains(ddl, "\"TEST_QTAB\"", "queue table is unqualified");
        Assert.assertContains(ddl, "\"TEST_QUEUE1\"", "queue is unqualified");
        Assert.assertContains(ddl, "\"TEST_QUEUE2\"", "second queue is unqualified");
        Assert.assertNotContains(ddl, "\"APP\".", "schema is omitted by metadata transform");
        Assert.assertEquals(3, countOccurrences(ddl, "\n/"),
                "queue table and both queues each end with a slash terminator");

        long queueTableCalls = jdbc.calls.stream()
                .filter(call -> call.sql().contains("DBMS_METADATA.GET_DDL"))
                .filter(call -> "AQ_QUEUE_TABLE".equals(String.valueOf(call.params().get(0))))
                .count();
        long queueCalls = jdbc.calls.stream()
                .filter(call -> call.sql().contains("DBMS_METADATA.GET_DDL"))
                .filter(call -> "AQ_QUEUE".equals(String.valueOf(call.params().get(0))))
                .count();
        Assert.assertEquals(1L, queueTableCalls, "shared queue table DDL is emitted once");
        Assert.assertEquals(2L, queueCalls, "each queue gets its own DDL");

        String singleQueueDdl = repository.printQueue(jdbc.connection(), "TEST_QUEUE1");
        int singleTableIndex = singleQueueDdl.indexOf("CREATE_QUEUE_TABLE");
        int singleQueueIndex = singleQueueDdl.indexOf("CREATE_QUEUE(");
        Assert.assertTrue(singleTableIndex >= 0, "single queue DDL includes its queue table creation");
        Assert.assertTrue(singleQueueIndex > singleTableIndex,
                "single queue DDL creates the queue table before the queue");
        Assert.assertContains(singleQueueDdl, "\"TEST_QUEUE1\"",
                "single queue DDL does not add the owning schema");
        Assert.assertNotContains(singleQueueDdl, "\"APP\".",
                "single queue DDL relies on EMIT_SCHEMA=FALSE");
        Assert.assertEquals(2, countOccurrences(singleQueueDdl, "\n/"),
                "single queue DDL shares slash termination with schema export");
        Assert.assertTrue(jdbc.executedStatements.stream()
                        .anyMatch(sql -> sql.contains("'EMIT_SCHEMA',FALSE")),
                "metadata transform requests unqualified DDL");
        Assert.assertFalse(jdbc.executedStatements.stream()
                        .anyMatch(sql -> sql.contains("'EMIT_SCHEMA',TRUE")),
                "Oracle export never re-enables schema emission");
    }

    @Test
    public void oracleDoesNotApplyPostExportSchemaStripping() throws Exception {
        FakeJdbc jdbc = new FakeJdbc("ORCL", "APP", (sql, params) -> {
            if (sql.contains("DBMS_METADATA.GET_DDL")) {
                return List.of(row("ddl", "CREATE TABLE \"APP\".\"ITEM\" (ID NUMBER)"));
            }
            return List.of();
        });
        OracleFamilyDdlRepository repository = new OracleDdlRepository();
        Connection connection = jdbc.connection();

        repository.configureMetadataTransform(connection);
        String ddl = repository.getDdl(connection, "TABLE", "ITEM", "APP");

        Assert.assertContains(ddl, "\"APP\".\"ITEM\"",
                "Oracle uses EMIT_SCHEMA instead of stripping metadata DDL afterward");
        Assert.assertTrue(jdbc.executedStatements.stream()
                        .anyMatch(sql -> sql.contains("'EMIT_SCHEMA',FALSE")),
                "metadata transform is configured to omit the schema");
    }

    @Test
    public void oracleSingleTableDdlFiltersIndexesWithTableScopedQueries() throws Exception {
        FakeJdbc jdbc = new FakeJdbc("ORCL", "APP", (sql, params) -> {
            if (sql.contains("DBMS_METADATA.GET_DDL") && params.size() >= 3) {
                String type = String.valueOf(params.get(0));
                String name = String.valueOf(params.get(1));
                if ("TABLE".equals(type)) {
                    return List.of(row("ddl", "CREATE TABLE \"ITEM\" (ID NUMBER)"));
                }
                if ("INDEX".equals(type)) {
                    return List.of(row("ddl", "CREATE INDEX \"" + name + "\" ON \"ITEM\" (ID)"));
                }
            }
            if (sql.contains("FROM all_indexes ai")) {
                return List.of(row("index_name", "IX_STANDALONE"), row("index_name", "PK_INDEX"));
            }
            if (sql.contains("FROM all_constraints c")
                    && sql.contains("constraint_type IN ('P', 'U')")) {
                return List.of(row("index_name", "PK_INDEX"));
            }
            return List.of();
        });
        OracleDdlRepository repository = new OracleDdlRepository();

        String ddl = repository.printTableWithDependencies(jdbc.connection(), "ITEM");

        Assert.assertContains(ddl, "CREATE INDEX \"IX_STANDALONE\"",
                "standalone user index is exported");
        Assert.assertNotContains(ddl, "PK_INDEX",
                "primary-key backing index is filtered by the table-scoped constraint query");
        Assert.assertEquals(1L, jdbc.calls.stream()
                        .filter(call -> call.sql().contains("DBMS_METADATA.GET_DDL"))
                        .filter(call -> "INDEX".equals(String.valueOf(call.params().get(0))))
                        .count(),
                "constraint-backed index is not passed to DBMS_METADATA");
        Assert.assertEquals(0L, jdbc.countCalls("NOT IN"),
                "single-table DDL no longer scans constraints with a schema-wide NOT IN subquery");
        Assert.assertEquals(1L, jdbc.countCalls("FROM all_constraints c"),
                "constraint-backed indexes are fetched once for the current table");
    }

    @Test
    public void oracleSchemaRemovalPreservesLiteralsCommentsAndOtherOwners() {
        String ddl = "CREATE OR REPLACE PACKAGE \"APP\".\"DEMO\" AS\n"
                + "  c CONSTANT VARCHAR2(30) := 'APP.keep';\n"
                + "  -- APP.keep and \"APP\".\"KEEP\"\n"
                + "  /* APP.keep */\n"
                + "  PROCEDURE run;\n"
                + "END;";
        String actual = OracleFamilyDdlRepository.stripSchemaQualifier(ddl, "APP");
        Assert.assertContains(actual, "PACKAGE \"DEMO\"", "quoted schema removed from PL/SQL header");
        Assert.assertContains(actual, "'APP.keep'", "string literal left unchanged");
        Assert.assertContains(actual, "-- APP.keep and \"APP\".\"KEEP\"", "line comment left unchanged");
        Assert.assertContains(actual, "/* APP.keep */", "block comment left unchanged");
        Assert.assertEquals("SELECT * FROM DEMO JOIN \"OTHER\".\"APP\".\"DEMO\" ON 1 = 1",
                OracleFamilyDdlRepository.stripSchemaQualifier(
                        "SELECT * FROM app.DEMO JOIN \"OTHER\".\"APP\".\"DEMO\" ON 1 = 1", "APP"),
                "unquoted current schema removed without altering another owner path");
    }

    @Test
    public void oracleTypeExportKeepsBodyTerminatorWithoutExtraQuery() throws Exception {
        FakeJdbc jdbc = new FakeJdbc("ORCL", "APP", (sql, params) -> {
            if (sql.contains("from all_types t") && sql.contains("join all_objects o")) {
                return List.of(row("type_name", "TEST_TYPE", "owner", "APP", "typecode", "OBJECT"));
            }
            if (sql.contains("DBMS_METADATA.GET_DDL")) {
                String objectType = String.valueOf(params.get(0));
                if ("TYPE".equals(objectType)) {
                    return List.of(row("ddl", "CREATE OR REPLACE TYPE \"TEST_TYPE\" AS OBJECT (\n"
                            + "  CODE VARCHAR2(32)\n);\n"
                            + "CREATE OR REPLACE TYPE BODY \"TEST_TYPE\" IS\n"
                            + "BEGIN NULL;\nEND;"));
                }
                if ("TYPE_BODY".equals(objectType)) {
                    return List.of(row("ddl", "CREATE OR REPLACE TYPE BODY \"TEST_TYPE\" IS\n"
                            + "BEGIN NULL;\nEND;"));
                }
            }
            if (sql.contains("select object_name") && sql.contains("all_objects")
                    && params.size() >= 2 && "TYPE".equals(params.get(1))) {
                return List.of(row("object_name", "TEST_TYPE"));
            }
            return List.of();
        });
        OracleFamilyDdlRepository repo = new OracleDdlRepository();
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();

        repo.streamDatabaseDdlParts(jdbc.connection(), "APP", DdlSink.of(pre), DdlSink.of(post), null);
        String ddl = pre.toString();

        String bodyHeader = "CREATE OR REPLACE TYPE BODY";
        int firstBody = ddl.indexOf(bodyHeader);
        Assert.assertTrue(firstBody >= 0, "TYPE result keeps its embedded body");
        Assert.assertEquals(firstBody, ddl.lastIndexOf(bodyHeader),
                "embedded TYPE BODY is exported exactly once");
        Assert.assertContains(ddl, ");\n/\n" + bodyHeader,
                "type specification and embedded body have separate SQL*Plus terminators");
        Assert.assertContains(ddl, "END;\n/",
                "final stream output retains the TYPE BODY terminator");
        Assert.assertEquals(0L, jdbc.calls.stream()
                        .filter(call -> call.sql().contains("DBMS_METADATA.GET_DDL")
                                && !call.params().isEmpty()
                                && "TYPE_BODY".equals(String.valueOf(call.params().get(0))))
                        .count(),
                "no separate GET_DDL(TYPE_BODY) query is issued");
    }

    static FakeJdbc oracleLikeJdbc(String schema, boolean singleTableShape) {
        FakeJdbc jdbc = new FakeJdbc("ORCL", schema, (sql, params) -> {
            if (sql.contains("from all_tables t") && sql.contains("join all_objects o")) {
                return List.of(row(
                        "owner", schema,
                        "table_name", "ITEM",
                        "created_time", null,
                        "table_comment", null,
                        "num_rows", 0,
                        "blocks", 0,
                        "logging", "YES",
                        "size_bytes", 0));
            }
            if (sql.contains("DBMS_METADATA.GET_DDL")) {
                String objectType = String.valueOf(params.get(0));
                String name = String.valueOf(params.get(1));
                String ddl = switch (objectType) {
                    case "TABLE" -> "CREATE TABLE \"" + name
                            + "\" (\n  \"ID\" NUMBER(10,0) NOT NULL ENABLE,\n"
                            + "  \"PID\" NUMBER(10,0),\n"
                            + "  CONSTRAINT \"PK_" + name + "\" PRIMARY KEY (\"ID\") ENABLE"
                            + (singleTableShape ? ",\n  CONSTRAINT \"FK_" + name
                            + "_PID\" FOREIGN KEY (\"PID\") REFERENCES \"PARENT\" (\"ID\") ENABLE" : "") + "\n)";
                    case "INDEX" -> "CREATE INDEX \"" + name
                            + "\" ON \"ITEM\" (\"PID\")";
                    case "REF_CONSTRAINT" -> "ALTER TABLE \"ITEM\" ADD CONSTRAINT \""
                            + name + "\" FOREIGN KEY (\"PID\") REFERENCES \"PARENT\" (\"ID\") ENABLE";
                    case "TRIGGER" -> "CREATE OR REPLACE TRIGGER \"" + name
                            + "\" AFTER INSERT ON \"ITEM\" FOR EACH ROW BEGIN NULL; END;";
                    default -> "";
                };
                return ddl.isEmpty() ? List.of() : List.of(row("ddl", ddl));
            }
            if (sql.contains("select object_name") && sql.contains("all_objects")) {
                if (params.size() >= 2 && "TABLE".equals(params.get(1))) {
                    return List.of(row("object_name", "ITEM"));
                }
                return List.of();
            }
            if (sql.contains("FROM all_indexes ai") && sql.contains("ai.generated = 'N'")) {
                return List.of(row(
                        "index_name", "IX_ITEM_PID",
                        "table_name", "ITEM",
                        "index_type", "NORMAL",
                        "uniqueness", "NONUNIQUE",
                        "status", "VALID"));
            }
            if (sql.contains("FROM all_constraints c")
                    && sql.contains("constraint_type IN ('P', 'U')")) {
                return List.of(row("index_name", "PK_ITEM"));
            }
            if (sql.contains("all_indexes")) {
                return List.of(row("index_name", "IX_ITEM_PID", "table_name", "ITEM"));
            }
            if (sql.contains("constraint_type = 'R'")) {
                if (params.size() >= 2) {
                    return List.of(row("constraint_name", "FK_ITEM_PID"));
                }
                return List.of(row("constraint_name", "FK_ITEM_PID"));
            }
            if (sql.contains("all_triggers") || sql.contains("user_triggers")) {
                return List.of(row("trigger_name", "TRG_ITEM", "table_name", "ITEM"));
            }
            if (sql.contains("all_col_comments")) {
                if (params.size() >= 2) {
                    return List.of(row("column_name", "ID", "comments", "id comment"));
                }
                return List.of(row("table_name", "ITEM", "column_name", "ID", "comments", "id comment"));
            }
            if (sql.contains("all_tab_comments")) {
                if (params.size() >= 2) {
                    return List.of(row("comments", "item comment"));
                }
                return List.of(row("table_name", "ITEM", "comments", "item comment"));
            }
            return List.of();
        });
        return jdbc;
    }

    private static void assertGolden(String label, String expectedB64, String actual) {
        String actualB64 = Base64.getEncoder().encodeToString(actual.getBytes(StandardCharsets.UTF_8));
        Assert.assertFalse(expectedB64.isEmpty(), label + " golden constant must be populated");
        String expected = new String(Base64.getDecoder().decode(expectedB64), StandardCharsets.UTF_8);
        Assert.assertEquals(expected, actual, label + " byte-for-byte baseline");
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int index = text.indexOf(needle); index >= 0; index = text.indexOf(needle, index + needle.length())) {
            count++;
        }
        return count;
    }

    static LinkedHashMap<String, Object> row(Object... keyValues) {
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    record Call(String sql, List<Object> params) {
    }

    @FunctionalInterface
    interface Responder {
        List<LinkedHashMap<String, Object>> rows(String sql, List<Object> params) throws Exception;
    }

    static final class FakeJdbc {
        private final String catalog;
        private final String schema;
        private final Responder responder;
        final List<Call> calls = new ArrayList<>();
        final List<String> executedStatements = new ArrayList<>();
        final Map<String, List<LinkedHashMap<String, Object>>> importedKeysByTable = new LinkedHashMap<>();

        FakeJdbc(String catalog, String schema, Responder responder) {
            this.catalog = catalog;
            this.schema = schema;
            this.responder = responder;
        }

        long countCalls(String fragment) {
            return calls.stream().filter(c -> c.sql().contains(fragment)).count();
        }

        Connection connection() {
            return proxy(Connection.class, (p, method, args) -> switch (method.getName()) {
                case "getCatalog" -> catalog;
                case "getSchema" -> schema;
                case "getMetaData" -> metaData();
                case "createStatement" -> statement();
                case "prepareStatement" -> preparedStatement((String) args[0]);
                case "isClosed" -> false;
                case "getAutoCommit" -> true;
                default -> defaultValue(method.getReturnType());
            });
        }

        private DatabaseMetaData metaData() {
            return proxy(DatabaseMetaData.class, (p, method, args) -> {
                if ("getImportedKeys".equals(method.getName())) {
                    String table = args != null && args.length > 2 && args[2] != null
                            ? String.valueOf(args[2]) : "";
                    List<LinkedHashMap<String, Object>> rows = importedKeysByTable.get(table);
                    if (rows == null) {
                        for (Map.Entry<String, List<LinkedHashMap<String, Object>>> e
                                : importedKeysByTable.entrySet()) {
                            if (e.getKey().equalsIgnoreCase(table)) {
                                rows = e.getValue();
                                break;
                            }
                        }
                    }
                    return resultSet(rows == null ? List.of() : rows);
                }
                if (method.getReturnType() == ResultSet.class) {
                    return resultSet(List.of());
                }
                return defaultValue(method.getReturnType());
            });
        }

        private Statement statement() {
            return proxy(Statement.class, (p, method, args) -> switch (method.getName()) {
                case "executeQuery" -> {
                    String sql = (String) args[0];
                    List<LinkedHashMap<String, Object>> rows = responder.rows(sql, List.of());
                    calls.add(new Call(sql, List.of()));
                    yield resultSet(rows);
                }
                case "execute" -> {
                    executedStatements.add((String) args[0]);
                    yield false;
                }
                case "executeUpdate" -> 0;
                default -> defaultValue(method.getReturnType());
            });
        }

        private PreparedStatement preparedStatement(String sql) {
            Map<Integer, Object> bound = new TreeMap<>();
            return proxy(PreparedStatement.class, (p, method, args) -> switch (method.getName()) {
                case "setObject", "setString", "setInt", "setLong", "setShort", "setBoolean" -> {
                    bound.put((Integer) args[0], args[1]);
                    yield null;
                }
                case "executeQuery" -> {
                    List<Object> params = new ArrayList<>(bound.values());
                    List<LinkedHashMap<String, Object>> rows = responder.rows(sql, params);
                    calls.add(new Call(sql, params));
                    yield resultSet(rows);
                }
                case "execute" -> false;
                case "executeUpdate" -> 0;
                default -> defaultValue(method.getReturnType());
            });
        }

        private ResultSet resultSet(List<LinkedHashMap<String, Object>> rows) {
            int[] cursor = {-1};
            return proxy(ResultSet.class, (p, method, args) -> {
                String name = method.getName();
                switch (name) {
                    case "next": return ++cursor[0] < rows.size();
                    case "wasNull": return false;
                    case "getClob": return null;
                    case "getString":
                    case "getObject": {
                        Object value = valueAt(rows.get(cursor[0]), args[0]);
                        if ("getString".equals(name) && value != null) return String.valueOf(value);
                        return value;
                    }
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
