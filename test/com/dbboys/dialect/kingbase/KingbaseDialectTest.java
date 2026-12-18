package com.dbboys.dialect.kingbase;

import com.dbboys.core.PlatformCapability;
import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatforms;
import com.dbboys.core.InstanceTabCapability;
import com.dbboys.core.ReconnectFallbackCapability;
import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import org.json.JSONArray;
import org.json.JSONObject;

import java.sql.SQLException;
import java.util.List;

/**
 * KingbaseES dialect: connection parameters (JDBC URL/driver/jar path), defaults,
 * session catalog handling, failure classification, reconnect fallback, platform
 * registration, and the dialect-owned DDL/DDL-helper SQL builders.
 */
public class KingbaseDialectTest {

    private KingbaseDialect dialect;

    public void setUp() {
        dialect = new KingbaseDialect();
    }

    private static Connect connect(String ip, String port, String catalog, String sessionCatalog) {
        Connect connect = new Connect();
        connect.setDbtype("KINGBASE");
        connect.setIp(ip);
        connect.setPort(port);
        connect.setCatalog(catalog);
        connect.setSessionCatalog(sessionCatalog);
        connect.setDriver("kingbase8-9.0.0.jar");
        return connect;
    }

    // ------------------------------------------------------------------
    // Identity & registration
    // ------------------------------------------------------------------

    @Test
    public void dbTypeAndCatalogModel() {
        Assert.assertEquals("KINGBASE", dialect.getDbType(), "db type");
        Assert.assertEquals(DatabasePlatform.CatalogModel.DATABASE_SCHEMA, dialect.catalogModel(),
                "kingbase uses database-schema-table tree");
        Assert.assertEquals("public", dialect.defaultSchemaName(), "default schema");
        Assert.assertEquals(dialect, dialect.connection(), "dialect is its own connection support");
    }

    @Test
    public void registersAndResolvesInDatabasePlatforms() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        platforms.register(dialect);

        Assert.assertEquals(dialect, platforms.getPlatform("kingbase"), "case-insensitive lookup");
        Assert.assertEquals(dialect, platforms.requirePlatform("KINGBASE"), "require by db type");

        Connect connect = connect(null, null, null, null);
        Assert.assertEquals(dialect, platforms.requirePlatform(connect), "require by connect");

        Assert.assertTrue(platforms.capability("KINGBASE", ConnectionSupport.class).isPresent(),
                "ConnectionSupport capability");
        Assert.assertTrue(platforms.capability("KINGBASE", InstanceTabCapability.class).isPresent(),
                "InstanceTabCapability capability");
        Assert.assertTrue(platforms.capability("KINGBASE", ReconnectFallbackCapability.class).isPresent(),
                "ReconnectFallbackCapability capability");
    }

    @Test
    public void repositoryAccessorsAreWired() {
        Assert.assertNotNull(dialect.metadata(), "metadata repository");
        Assert.assertNotNull(dialect.sql(), "sqlexe repository");
        Assert.assertNotNull(dialect.ddl(), "ddl repository");
        Assert.assertNotNull(dialect.admin(), "instance admin repository");
        Assert.assertTrue(dialect.parser() instanceof KingbaseSqlParser, "parser type");
        Assert.assertTrue(dialect.metadata() instanceof KingbaseMetadataRepository, "metadata type");
        Assert.assertTrue(dialect.sql() instanceof KingbaseSqlexeRepository, "sqlexe type");
        Assert.assertTrue(dialect.ddl() instanceof KingbaseDdlRepository, "ddl type");
        Assert.assertTrue(dialect.admin() instanceof KingbaseInstanceAdminRepository, "admin type");
    }

    // ------------------------------------------------------------------
    // ConnectionSupport: connection params & defaults
    // ------------------------------------------------------------------

    @Test
    public void connectionParamsBuildJdbcUrl() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("192.168.1.10", "54322", "sales", null));
        Assert.assertEquals("jdbc:kingbase8://192.168.1.10:54322/sales", params.getUrl(), "jdbc url");
        Assert.assertEquals("com.kingbase8.Driver", params.getDriverClassName(), "driver class");
        Assert.assertEquals("file:extlib/KINGBASE/kingbase8-9.0.0.jar", params.getJarFilePath(),
                "driver jar path");
        Assert.assertTrue(params.getExtraJarPaths().isEmpty(), "no extra jars");
    }

    @Test
    public void connectionParamsApplyDefaults() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("  ", "", "  ", null));
        Assert.assertEquals("jdbc:kingbase8://127.0.0.1:54321/test", params.getUrl(),
                "blank ip/port/catalog fall back to defaults");

        params = dialect.getConnectionParams(connect(null, null, null, null));
        Assert.assertEquals("jdbc:kingbase8://127.0.0.1:54321/test", params.getUrl(),
                "null ip/port/catalog fall back to defaults");
    }

    @Test
    public void connectionParamsCatalogFallsBackToSessionCatalog() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("dbhost", "54321", "  ", "hr"));
        Assert.assertEquals("jdbc:kingbase8://dbhost:54321/hr", params.getUrl(),
                "blank catalog uses session catalog as database");
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("54321", dialect.defaultPort(), "default port");
        Assert.assertEquals("test", dialect.defaultDatabase(), "default database");
        Assert.assertEquals("system", dialect.defaultUsername(), "default username");
        Assert.assertEquals("SELECT 1", dialect.testConnectionSql(), "test connection sql");
        Assert.assertTrue(dialect.supportsSessionInit(), "session init supported");
    }

    @Test
    public void defaultConnectionPropsAreValidJson() {
        String props = dialect.defaultConnectionProps();
        JSONArray array = new JSONArray(props);
        Assert.assertEquals(14, array.length(), "14 default connection properties");

        java.util.Set<String> names = new java.util.HashSet<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject entry = array.getJSONObject(i);
            names.add(entry.getString("propName"));
            Assert.assertTrue(entry.has("propValue"), "propValue present for " + names);
        }
        for (String expected : List.of("ApplicationName", "connectTimeout", "socketTimeout",
                "sslmode", "ssl", "sslcert", "sslkey", "sslrootcert", "currentSchema",
                "prepareThreshold", "preparedStatementCacheSizeMiB", "cancelSignalTimeout",
                "loginTimeout", "reWriteBatchedInserts")) {
            Assert.assertTrue(names.contains(expected), "missing connection property " + expected);
        }
        Assert.assertTrue(dialect.supportsConnectionProperties(), "supports connection properties");
    }

    @Test
    public void setSessionCatalogSyncsCatalog() {
        Connect connect = connect("h", "1", "olddb", null);
        dialect.setSessionCatalog(connect, "newschema");
        Assert.assertEquals("newschema", connect.getSessionCatalog(), "session catalog set");
        Assert.assertEquals("newschema", connect.getCatalog(), "catalog synced");

        dialect.setSessionCatalog(null, "x");
        // no exception expected
    }

    // ------------------------------------------------------------------
    // Failure classification & reconnect fallback
    // ------------------------------------------------------------------

    @Test
    public void changeDatabaseFailureClassification() {
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("conn reset", "08006")),
                "08xxx is disconnection");
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("broken", "08000")),
                "08000 is disconnection");
        Assert.assertEquals(ChangeDatabaseFailureKind.RETRY_WITH_NEW_CONNECTION,
                dialect.classifyChangeDatabaseFailure(new SQLException("no tx", "25P01")),
                "25P01 retries with a new connection");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(new SQLException("syntax", "42601")),
                "other states are OTHER");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(new SQLException("no state")),
                "null SQLState is OTHER");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(null),
                "null exception is OTHER");
    }

    @Test
    public void reconnectFallbackDatabase() {
        Assert.assertEquals("test", dialect.reconnectFallbackDatabaseName(), "fallback database");

        Connect withCatalog = connect("h", "1", "sales", null);
        Assert.assertEquals("sales", dialect.reconnectFallbackDatabaseName(withCatalog),
                "fallback uses current catalog");

        Connect blankCatalog = connect("h", "1", "  ", null);
        Assert.assertEquals("test", dialect.reconnectFallbackDatabaseName(blankCatalog),
                "blank catalog falls back to default database");
        Assert.assertEquals("test", dialect.reconnectFallbackDatabaseName(null),
                "null connect falls back to default database");
    }

    // ------------------------------------------------------------------
    // Instance tab capability (no live database needed)
    // ------------------------------------------------------------------

    @Test
    public void instanceTabSupportFlags() {
        Connect connect = connect("h", "1", "db", null);
        Assert.assertTrue(dialect.supportsHealthCheckTab(connect), "health check tab");
        Assert.assertFalse(dialect.supportsHealthCheckTab(null), "health check needs a connect");
        Assert.assertTrue(dialect.supportsLogTab(connect), "log tab");
        Assert.assertTrue(dialect.supportsConfigTab(connect), "config tab");

        Assert.assertTrue(dialect.canEditConfig(connect), "config editable by default");
        connect.setReadonly(Boolean.TRUE);
        Assert.assertFalse(dialect.canEditConfig(connect), "readonly connect cannot edit config");
        Assert.assertFalse(dialect.canEditConfig(null), "null connect cannot edit config");
    }

    @Test
    public void instanceNameFormat() {
        Assert.assertEquals("dbhost:54321/sales",
                dialect.instanceName(connect("dbhost", "54321", "sales", null)), "instance name");
        Assert.assertEquals("", dialect.instanceName(null), "null connect");
    }

    @Test
    public void updateConfigRejectsInvalidParameterNames() throws Exception {
        Connect connect = connect("h", "1", "db", null);

        InstanceTabCapability.ConfigUpdateResult empty = dialect.updateConfig(connect, "  ", "x");
        Assert.assertEquals(InstanceTabCapability.ConfigUpdateStatus.FILE_ONLY, empty.status(),
                "empty parameter name rejected");

        InstanceTabCapability.ConfigUpdateResult invalid =
                dialect.updateConfig(connect, "work_mem; DROP TABLE t", "64MB");
        Assert.assertEquals(InstanceTabCapability.ConfigUpdateStatus.FILE_ONLY, invalid.status(),
                "parameter name with injection characters rejected");

        InstanceTabCapability.ConfigUpdateResult nullName = dialect.updateConfig(connect, null, "x");
        Assert.assertEquals(InstanceTabCapability.ConfigUpdateStatus.FILE_ONLY, nullName.status(),
                "null parameter name rejected");
    }

    // ------------------------------------------------------------------
    // System databases
    // ------------------------------------------------------------------

    @Test
    public void systemDatabaseDetection() {
        Assert.assertTrue(dialect.isSystemDatabase("template0"), "template0");
        Assert.assertTrue(dialect.isSystemDatabase("TEMPLATE1"), "template1 case-insensitive");
        Assert.assertTrue(dialect.isSystemDatabase("test"), "test");
        Assert.assertTrue(dialect.isSystemDatabase("security"), "security");
        Assert.assertTrue(dialect.isSystemDatabase("pg_catalog"), "pg_ prefix");
        Assert.assertTrue(dialect.isSystemDatabase("sys_stat"), "sys_ prefix");
        Assert.assertTrue(dialect.isSystemDatabase("information_schema"), "information_schema");
        Assert.assertFalse(dialect.isSystemDatabase("sales"), "user database");
        Assert.assertFalse(dialect.isSystemDatabase(null), "null");
        Assert.assertTrue(dialect.systemDatabaseNames().contains("template0"), "system names set");
    }

    // ------------------------------------------------------------------
    // DDL helper SQL builders
    // ------------------------------------------------------------------

    @Test
    public void addAndDropColumnSql() {
        Assert.assertEquals("ALTER TABLE t ADD COLUMN a INT, ADD COLUMN b TEXT",
                dialect.addColumnsSql("t", List.of("a INT", "b TEXT")), "add columns");
        Assert.assertEquals("", dialect.addColumnsSql("t", List.of()), "empty add");
        Assert.assertEquals("", dialect.addColumnsSql("t", null), "null add");

        Assert.assertEquals("ALTER TABLE t DROP COLUMN a, DROP COLUMN b",
                dialect.dropColumnsSql("t", List.of("a", "b")), "drop columns");
        Assert.assertEquals("", dialect.dropColumnsSql("t", List.of()), "empty drop");
        Assert.assertEquals("ALTER TABLE t DROP COLUMN a",
                dialect.dropColumnSql("t", "a"), "drop single column");
    }

    @Test
    public void renameColumnAndTableSql() {
        Assert.assertEquals("ALTER TABLE t RENAME COLUMN a TO b",
                dialect.renameColumnSql("t", "a", "b"), "rename column");
        Assert.assertEquals("ALTER TABLE old RENAME TO new",
                dialect.renameTableSql("old", "new"), "rename table");
    }

    @Test
    public void modifyColumnsSqlHandlesNullDefaultIdentity() {
        String sql = dialect.modifyColumnsSql("t",
                List.of("name VARCHAR(10) NOT NULL DEFAULT 'x'"));
        Assert.assertContains(sql, "ALTER TABLE t", "alter table prefix");
        Assert.assertContains(sql, "ALTER COLUMN name TYPE VARCHAR(10)", "type change");
        Assert.assertContains(sql, "ALTER COLUMN name SET NOT NULL", "set not null");
        Assert.assertContains(sql, "ALTER COLUMN name SET DEFAULT 'x'", "set default");
        Assert.assertContains(sql, "ALTER COLUMN name DROP IDENTITY IF EXISTS", "drop identity");
    }

    @Test
    public void modifyColumnsSqlNormalizesSerialTypes() {
        Assert.assertContains(dialect.modifyColumnsSql("t", List.of("c SERIAL")),
                "ALTER COLUMN c TYPE INTEGER", "SERIAL -> INTEGER");
        Assert.assertContains(dialect.modifyColumnsSql("t", List.of("c BIGSERIAL")),
                "ALTER COLUMN c TYPE BIGINT", "BIGSERIAL -> BIGINT");
        Assert.assertContains(dialect.modifyColumnsSql("t", List.of("c SMALLSERIAL")),
                "ALTER COLUMN c TYPE SMALLINT", "SMALLSERIAL -> SMALLINT");
    }

    @Test
    public void modifyColumnsSqlHandlesIdentityAndNullable() {
        String identity = dialect.modifyColumnsSql("t",
                List.of("id BIGINT NOT NULL GENERATED BY DEFAULT AS IDENTITY"));
        Assert.assertContains(identity, "ALTER COLUMN id TYPE BIGINT", "identity type");
        Assert.assertContains(identity, "ALTER COLUMN id ADD GENERATED BY DEFAULT AS IDENTITY",
                "add identity");
        Assert.assertNotContains(identity, "SET DEFAULT", "identity column has no default clause");

        String nullable = dialect.modifyColumnsSql("t", List.of("c TEXT"));
        Assert.assertContains(nullable, "ALTER COLUMN c DROP NOT NULL", "nullable drops not null");
        Assert.assertContains(nullable, "ALTER COLUMN c DROP DEFAULT", "no default drops default");

        Assert.assertEquals("", dialect.modifyColumnsSql("t", List.of()), "empty modify");
        Assert.assertEquals("", dialect.modifyColumnsSql("t", null), "null modify");
        Assert.assertEquals("", dialect.modifyColumnsSql("t", List.of("nospace", "  ")),
                "unparseable definitions are skipped");
    }

    @Test
    public void createDatabaseAndSchemaSql() {
        Assert.assertEquals("CREATE DATABASE \"sales\"", dialect.createDatabaseSql("sales", null, null),
                "create database");
        Assert.assertEquals("CREATE DATABASE \"sales\" WITH ENCODING 'UTF8'",
                dialect.createDatabaseSql("sales", "UTF8", null), "create database with encoding");
        Assert.assertEquals("CREATE DATABASE \"we\"\"ird\" WITH ENCODING 'SQL''ASCII'",
                dialect.createDatabaseSql("we\"ird", "SQL'ASCII", null), "quotes escaped");

        Assert.assertEquals("CREATE SCHEMA \"hr\"", dialect.createSchemaSql("hr"), "create schema");
        Assert.assertEquals("CREATE SCHEMA \"a\"\"b\"", dialect.createSchemaSql("a\"b"),
                "schema quotes escaped");
        Assert.assertTrue(dialect.has(PlatformCapability.CAN_CREATE_DATABASE), "can create database");
        Assert.assertTrue(dialect.has(PlatformCapability.CAN_DROP_DATABASE), "can drop database");
        Assert.assertFalse(dialect.has(PlatformCapability.CREATE_SCHEMA_WITH_PASSWORD), "schema has no password");

        Database database = new Database("sales");
        Assert.assertEquals("CREATE DATABASE \"sales\";\n\n",
                dialect.buildBootstrapSql(database), "export bootstrap follows PostgreSQL");
    }

    @Test
    public void ddlExportUsesMetadataSystemFilters() {
        KingbaseDdlRepository ddl = new KingbaseDdlRepository();
        Assert.assertFalse(ddl.includeRoutineInExport("sys_stat_statements", "f", List.of()),
                "system functions are not exported");
        Assert.assertFalse(ddl.includeRoutineInExport("trg_audit_1", "f", List.of("trg_audit")),
                "trigger-generated functions are not exported");
        Assert.assertTrue(ddl.includeRoutineInExport("user_report", "f", List.of()),
                "ordinary functions remain exportable");
        Assert.assertTrue(ddl.includeRoutineInExport("sys_stat_statements", "p", List.of()),
                "procedures follow the procedure metadata list");
    }

    @Test
    public void renameAndDropObjectSql() {
        Assert.assertEquals("ALTER TABLE \"a\" RENAME TO b", dialect.renameObjectSql("TABLE", "a", "b"),
                "rename table");
        Assert.assertEquals("ALTER INDEX \"a\" RENAME TO b", dialect.renameObjectSql("INDEX", "a", "b"),
                "rename index");
        Assert.assertEquals("ALTER VIEW \"a\" RENAME TO b", dialect.renameObjectSql("VIEW", "a", "b"),
                "rename view");
        Assert.assertEquals("ALTER SEQUENCE \"a\" RENAME TO b", dialect.renameObjectSql("SEQUENCE", "a", "b"),
                "rename sequence");
        Assert.assertEquals("ALTER SCHEMA \"a\" RENAME TO b", dialect.renameObjectSql("SCHEMA", "a", "b"),
                "schema node renames via ALTER SCHEMA");
        Assert.assertEquals("ALTER SCHEMA \"a\" RENAME TO b", dialect.renameObjectSql("USER", "a", "b"),
                "user node is a schema in kingbase");

        Assert.assertEquals("DROP DATABASE IF EXISTS \"sales\"", dialect.dropObjectSql("DATABASE", "sales"),
                "drop database has no cascade");
        Assert.assertEquals("DROP SCHEMA IF EXISTS \"hr\" CASCADE", dialect.dropObjectSql("SCHEMA", "hr"),
                "drop schema cascades");
        Assert.assertEquals("DROP SCHEMA IF EXISTS \"hr\" CASCADE", dialect.dropObjectSql("USER", "hr"),
                "drop user node drops schema");
        Assert.assertEquals("DROP TABLE IF EXISTS \"t\" CASCADE", dialect.dropObjectSql("TABLE", "t"),
                "drop table cascades");
    }

    @Test
    public void triggerAndTableMaintenanceSql() {
        Assert.assertEquals("DROP TRIGGER IF EXISTS \"trg\" ON \"t\" CASCADE",
                dialect.dropTriggerSql("trg", "t"), "drop trigger on table");
        Assert.assertEquals("DROP TRIGGER IF EXISTS \"trg\" CASCADE",
                dialect.dropTriggerSql("trg", "  "), "drop trigger without table");
        Assert.assertEquals("TRUNCATE TABLE \"t\" CASCADE", dialect.truncateTableSql("t"), "truncate");

        Assert.assertEquals("ANALYZE", dialect.gatherSchemaSql("hr"), "gather schema");
        Assert.assertEquals("ANALYZE", dialect.gatherTableFolderSql("hr"), "gather table folder");
        Assert.assertEquals("ANALYZE t", dialect.gatherTableSql("hr", "t"), "gather table");
        Assert.assertEquals("ANALYZE t", dialect.gatherTableHighSql("hr", "t", "a,b"), "gather high");
        Assert.assertNull(dialect.gatherProcedureFolderSql("hr"), "no procedure stats");
        Assert.assertNull(dialect.gatherProcedureSql("hr", "p"), "no procedure stats");
        Assert.assertNull(dialect.toggleIndexSql("idx", true), "index toggle unsupported");
    }

    @Test
    public void toggleTriggerBuildsDoBlock() {
        String sql = dialect.toggleTriggerSql("trg_audit", false);
        Assert.assertContains(sql, "DO $$", "toggle trigger uses a DO block");
        Assert.assertContains(sql, "DISABLE TRIGGER", "disable action");
        Assert.assertContains(sql, "'trg_audit'", "trigger name literal");

        String enable = dialect.toggleTriggerSql("trg_audit", true);
        Assert.assertContains(enable, "ENABLE TRIGGER", "enable action");

        String escaped = dialect.toggleTriggerSql("it's", true);
        Assert.assertContains(escaped, "'it''s'", "single quotes escaped");

        Assert.assertEquals("", dialect.toggleTriggerSql("  ", true), "blank trigger name");
        Assert.assertEquals("", dialect.toggleTriggerSql(null, true), "null trigger name");
    }

    @Test
    public void columnTypesAndAutoIncrement() {
        Assert.assertEquals("GENERATED BY DEFAULT AS IDENTITY", dialect.autoIncrementClause(),
                "auto increment clause");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_EDITABLE_AUTO_INCREMENT), "editable auto increment");

        List<String> types = dialect.getColumnTypes();
        Assert.assertFalse(types.isEmpty(), "column types listed");
        Assert.assertTrue(types.contains("SERIAL"), "serial type");
        Assert.assertTrue(types.contains("JSONB"), "jsonb type");
        Assert.assertTrue(types.contains("UUID"), "uuid type");
        Assert.assertTrue(types.contains("TIMESTAMP WITH TIME ZONE"), "timestamptz type");
    }

    @Test
    public void capabilityFlagsMatchPostgresqlFamily() {
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_PACKAGES), "packages supported");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_OBJECT_TYPES_FOLDER), "object types folder supported");
        Assert.assertFalse(dialect.has(PlatformCapability.SUPPORTS_OBJECT_QUEUES_FOLDER), "no object queues folder");
        Assert.assertFalse(dialect.has(PlatformCapability.SUPPORTS_SCHEDULER_JOBS_FOLDER), "no scheduler jobs folder");
        Assert.assertFalse(dialect.has(PlatformCapability.SUPPORTS_RECYCLE_BIN_FOLDER), "no recycle bin folder");
        Assert.assertFalse(dialect.has(PlatformCapability.SUPPORTS_SYNONYMS_FOLDER), "no synonyms folder");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_FUNCTIONS_FOLDER), "functions folder");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_PROCEDURES_FOLDER), "procedures folder");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_SEQUENCES_FOLDER), "sequences folder");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_SYSTEM_TABLES_FOLDER), "system tables folder");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_DATABASE_EXPORT), "database export");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_DATABASE_IMPORT), "database import");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_DATABASE_IMPORT_SCRIPT), "database import script");
        Assert.assertFalse(dialect.has(PlatformCapability.SUPPORTS_TABLE_TYPE_MODIFICATION), "no table type modification");
        Assert.assertTrue(dialect.has(PlatformCapability.PREFERS_TABLE_COUNT_FROM_TABLE_LIST_QUERY), "table count from list query");
        Assert.assertEquals("SCHEMA", dialect.metadataTooltipCatalogLabel(), "tooltip catalog label");
        Assert.assertEquals("select * from \"hr\".\"t\";",
                dialect.metadataTreeDragTableSelectSql("hr.t"),
                "drag select sql");
    }
}
