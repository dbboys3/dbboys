package com.dbboys.dialect.gbase8c;

import com.dbboys.core.PlatformCapability;
import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatforms;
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
 * GBase 8c dialect: connection parameters (gsjdbc4 / jdbc:postgresql:// URL),
 * defaults (15400/postgres/dbadmin), session catalog handling, failure
 * classification, reconnect fallback, platform registration, and the shared
 * PostgreSqlFamily DDL helper SQL builders.
 */
public class Gbase8cDialectTest {

    private Gbase8cDialect dialect;

    public void setUp() {
        dialect = new Gbase8cDialect();
    }

    private static Connect connect(String ip, String port, String catalog, String sessionCatalog) {
        Connect connect = new Connect();
        connect.setDbtype("GBASE 8C");
        connect.setIp(ip);
        connect.setPort(port);
        connect.setCatalog(catalog);
        connect.setSessionCatalog(sessionCatalog);
        connect.setDriver("gsjdbc4.jar");
        connect.setProps("[]");
        return connect;
    }

    // ------------------------------------------------------------------
    // Identity & registration
    // ------------------------------------------------------------------

    @Test
    public void dbTypeAndCatalogModel() {
        Assert.assertEquals("GBASE 8C", dialect.getDbType(), "db type");
        Assert.assertEquals(DatabasePlatform.CatalogModel.DATABASE_SCHEMA, dialect.catalogModel(),
                "gbase 8c uses database-schema-table tree");
        Assert.assertEquals("public", dialect.defaultSchemaName(), "default schema");
        Assert.assertEquals(dialect, dialect.connection(), "dialect is its own connection support");
    }

    @Test
    public void registersAndResolvesInDatabasePlatforms() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        platforms.register(dialect);

        Assert.assertEquals(dialect, platforms.getPlatform("gbase 8c"), "case-insensitive lookup");
        Assert.assertEquals(dialect, platforms.requirePlatform("GBASE 8C"), "require by db type");

        Connect connect = connect(null, null, null, null);
        Assert.assertEquals(dialect, platforms.requirePlatform(connect), "require by connect");

        Assert.assertTrue(platforms.capability("GBASE 8C", ConnectionSupport.class).isPresent(),
                "ConnectionSupport capability");
        Assert.assertTrue(platforms.capability("GBASE 8C", ReconnectFallbackCapability.class).isPresent(),
                "ReconnectFallbackCapability capability");
    }

    @Test
    public void repositoryAccessorsAreWired() {
        Assert.assertNotNull(dialect.metadata(), "metadata repository");
        Assert.assertNotNull(dialect.sql(), "sqlexe repository");
        Assert.assertNotNull(dialect.ddl(), "ddl repository");
        Assert.assertNotNull(dialect.admin(), "instance admin repository");
        Assert.assertTrue(dialect.parser() instanceof Gbase8cSqlParser, "parser type");
        Assert.assertTrue(dialect.metadata() instanceof Gbase8cMetadataRepository, "metadata type");
        Assert.assertTrue(dialect.sql() instanceof Gbase8cSqlexeRepository, "sqlexe type");
        Assert.assertTrue(dialect.ddl() instanceof Gbase8cDdlRepository, "ddl type");
        Assert.assertTrue(dialect.admin() instanceof Gbase8cInstanceAdminRepository, "admin type");
    }

    // ------------------------------------------------------------------
    // ConnectionSupport
    // ------------------------------------------------------------------

    @Test
    public void connectionParamsBuildJdbcUrl() throws Exception {
        // 驱动 jar 不存在时按官方 V6 驱动兜底：com.gbase8c.Driver + jdbc:gbase8c://
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("192.168.1.10", "15401", "sales", null));
        Assert.assertEquals("jdbc:gbase8c://192.168.1.10:15401/sales", params.getUrl(), "jdbc url");
        Assert.assertEquals("com.gbase8c.Driver", params.getDriverClassName(),
                "official V6 driver class as fallback");
        Assert.assertEquals("file:extlib/GBASE 8C/gsjdbc4.jar", params.getJarFilePath(),
                "driver jar path");
    }

    @Test
    public void driverClassResolvedFromJarServiceEntry() throws Exception {
        String stubName = "dbboys-test-stub-driver.jar";
        java.nio.file.Path jarPath = java.nio.file.Path.of("extlib", "GBASE 8C", stubName);
        java.nio.file.Files.createDirectories(jarPath.getParent());
        try (java.util.jar.JarOutputStream jar = new java.util.jar.JarOutputStream(
                java.nio.file.Files.newOutputStream(jarPath))) {
            jar.putNextEntry(new java.util.jar.JarEntry("META-INF/services/java.sql.Driver"));
            jar.write("org.postgresql.Driver\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        try {
            // gsjdbc4 风格的 jar：services 声明 org.postgresql.Driver → jdbc:postgresql://
            Assert.assertEquals("org.postgresql.Driver",
                    Gbase8cDialect.resolveDriverClassName(stubName), "services entry wins");
            ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                    connectWithDriver("h", "15400", "postgres", stubName));
            Assert.assertEquals("jdbc:postgresql://h:15400/postgres", params.getUrl(),
                    "postgresql url prefix for org.postgresql.Driver");
            Assert.assertEquals("org.postgresql.Driver", params.getDriverClassName(), "driver class");
        } finally {
            java.nio.file.Files.deleteIfExists(jarPath);
        }
    }

    @Test
    public void missingJarFallsBackToOfficialDriverClass() {
        Assert.assertEquals("com.gbase8c.Driver",
                Gbase8cDialect.resolveDriverClassName("not-exists.jar"), "missing jar fallback");
        Assert.assertEquals("com.gbase8c.Driver",
                Gbase8cDialect.resolveDriverClassName(null), "null jar fallback");
        Assert.assertEquals("com.gbase8c.Driver",
                Gbase8cDialect.resolveDriverClassName("  "), "blank jar fallback");
    }

    private static Connect connectWithDriver(String ip, String port, String catalog, String driver) {
        Connect connect = connect(ip, port, catalog, null);
        connect.setDriver(driver);
        return connect;
    }

    @Test
    public void connectionParamsApplyDefaults() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("  ", "", "  ", null));
        Assert.assertEquals("jdbc:gbase8c://127.0.0.1:15400/postgres", params.getUrl(),
                "blank ip/port/catalog fall back to defaults");

        params = dialect.getConnectionParams(connect("dbhost", "15400", "  ", "hr"));
        Assert.assertEquals("jdbc:gbase8c://dbhost:15400/hr", params.getUrl(),
                "blank catalog uses session catalog as database");
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("15400", dialect.defaultPort(), "default port");
        Assert.assertEquals("postgres", dialect.defaultDatabase(), "default database");
        Assert.assertEquals("dbadmin", dialect.defaultUsername(), "default username");
        Assert.assertEquals("SELECT 1", dialect.testConnectionSql(), "test connection sql");
        Assert.assertTrue(dialect.supportsSessionInit(), "session init supported");
    }

    @Test
    public void defaultConnectionPropsAreValidJson() {
        JSONArray array = new JSONArray(dialect.defaultConnectionProps());
        Assert.assertTrue(array.length() > 0, "non-empty default props");
        java.util.Set<String> names = new java.util.HashSet<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject entry = array.getJSONObject(i);
            names.add(entry.getString("propName"));
            Assert.assertTrue(entry.has("propValue"), "propValue present");
        }
        Assert.assertTrue(names.contains("connectTimeout"), "connectTimeout prop");
        Assert.assertTrue(names.contains("currentSchema"), "currentSchema prop");
        Assert.assertTrue(dialect.supportsConnectionProperties(), "supports connection properties");
    }

    @Test
    public void setSessionCatalogSyncsCatalog() {
        Connect connect = connect("h", "15400", "olddb", null);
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
        Assert.assertEquals(ChangeDatabaseFailureKind.RETRY_WITH_NEW_CONNECTION,
                dialect.classifyChangeDatabaseFailure(new SQLException("no tx", "25P01")),
                "25P01 retries with a new connection");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(new SQLException("syntax", "42601")),
                "other states are OTHER");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(null), "null exception is OTHER");
    }

    @Test
    public void reconnectFallbackDatabase() {
        Assert.assertEquals("postgres", dialect.reconnectFallbackDatabaseName(), "fallback database");
        Assert.assertEquals("sales",
                dialect.reconnectFallbackDatabaseName(connect("h", "1", "sales", null)),
                "fallback uses current catalog");
        Assert.assertEquals("postgres",
                dialect.reconnectFallbackDatabaseName(connect("h", "1", "  ", null)),
                "blank catalog falls back");
        Assert.assertEquals("postgres", dialect.reconnectFallbackDatabaseName(null),
                "null connect falls back");
    }

    // ------------------------------------------------------------------
    // System databases
    // ------------------------------------------------------------------

    @Test
    public void systemDatabaseDetection() {
        Assert.assertTrue(dialect.isSystemDatabase("template0"), "template0");
        Assert.assertTrue(dialect.isSystemDatabase("TEMPLATE1"), "template1 case-insensitive");
        Assert.assertTrue(dialect.isSystemDatabase("postgres"), "postgres maintenance db");
        Assert.assertTrue(dialect.isSystemDatabase("pg_catalog"), "pg_ prefix");
        Assert.assertTrue(dialect.isSystemDatabase("information_schema"), "information_schema");
        Assert.assertFalse(dialect.isSystemDatabase("sales"), "user database");
        Assert.assertFalse(dialect.isSystemDatabase(null), "null");
        Assert.assertTrue(dialect.systemDatabaseNames().contains("postgres"), "system names set");
        for (String schema : List.of(
                "blockchain", "compat_tools", "coverage", "cstore", "db4ai",
                "dbe_perf", "dbe_pldebugger", "dbe_pldeveloper", "dbe_sql_util",
                "dbms_alert", "dbms_application_info", "dbms_assert", "dbms_debug",
                "dbms_job", "dbms_lob", "dbms_lock", "dbms_metadata",
                "dbms_obfuscation_toolkit", "dbms_output", "dbms_pipe", "dbms_random",
                "dbms_rls", "dbms_rowid", "dbms_snapshot", "dbms_sql", "dbms_stats",
                "dbms_utility", "dbms_xmldom", "dbms_xmlparser", "information_schema",
                "oracle", "pg_catalog", "pg_toast", "pkg_service", "plunit",
                "plvchr", "plvdate", "plvlex", "plvstr", "plvsubst", "snapshot",
                "sqladvisor", "sys", "utl_encode", "utl_file", "utl_i18n",
                "utl_match", "utl_raw", "utl_smtp", "utl_tcp", "utl_url", "wmsys")) {
            Assert.assertTrue(dialect.isSystemDatabase(schema),
                    schema + " is a GBase 8c system schema");
        }
    }

    @Test
    public void schemaListFiltersExcludedOpenGaussFamilySchemas() {
        List<String> excluded = List.of(
                "blockchain", "coverage", "cstore", "db4ai", "dbe_perf",
                "dbe_pldebugger", "dbe_pldeveloper", "dbe_sql_util", "pkg_service",
                "snapshot", "sqladvisor", "xmltype");
        List<com.dbboys.model.Schema> input = new java.util.ArrayList<>();
        for (String name : excluded) {
            input.add(new com.dbboys.model.Schema(name));
        }
        input.add(new com.dbboys.model.Schema("information_schema"));
        input.add(new com.dbboys.model.Schema("pg_catalog"));
        input.add(new com.dbboys.model.Schema("pg_toast"));
        input.add(new com.dbboys.model.Schema("public"));
        input.add(new com.dbboys.model.Schema("user_schema"));

        List<com.dbboys.model.Schema> result =
                Gbase8cMetadataRepository.filterSystemSchemas(input);

        Assert.assertEquals(5, result.size(), "only explicitly excluded GBase 8c schemas removed");
        Assert.assertEquals("information_schema", result.get(0).getName(), "information_schema retained");
        Assert.assertEquals("pg_catalog", result.get(1).getName(), "pg_catalog retained");
        Assert.assertEquals("pg_toast", result.get(2).getName(), "pg_toast retained");
        Assert.assertEquals("public", result.get(3).getName(), "public retained");
        Assert.assertEquals("user_schema", result.get(4).getName(), "user schema retained");
    }

    // ------------------------------------------------------------------
    // DDL helper SQL builders (shared PostgreSqlFamilyDialectSql)
    // ------------------------------------------------------------------

    @Test
    public void addAndModifyColumnSql() {
        Assert.assertEquals("ALTER TABLE t ADD COLUMN a INT, ADD COLUMN b TEXT",
                dialect.addColumnsSql("t", List.of("a INT", "b TEXT")), "add columns");
        Assert.assertEquals("ALTER TABLE t DROP COLUMN a", dialect.dropColumnSql("t", "a"),
                "drop single column");
        Assert.assertEquals("ALTER TABLE t RENAME COLUMN a TO b",
                dialect.renameColumnSql("t", "a", "b"), "rename column");

        String sql = dialect.modifyColumnsSql("t", List.of("c SERIAL"));
        Assert.assertContains(sql, "ALTER COLUMN c TYPE INTEGER", "SERIAL -> INTEGER");
        Assert.assertContains(sql, "ALTER COLUMN c DROP IDENTITY IF EXISTS", "drop identity");

        String identity = dialect.modifyColumnsSql("t",
                List.of("id BIGINT NOT NULL GENERATED BY DEFAULT AS IDENTITY"));
        Assert.assertContains(identity, "ALTER COLUMN id ADD GENERATED BY DEFAULT AS IDENTITY",
                "add identity");
    }

    @Test
    public void createDatabaseAndSchemaSql() {
        Assert.assertEquals("CREATE DATABASE \"sales\"", dialect.createDatabaseSql("sales", null, null),
                "create database");
        Assert.assertEquals("CREATE DATABASE \"sales\" WITH ENCODING 'UTF8'",
                dialect.createDatabaseSql("sales", "UTF8", null), "create database with encoding");
        Assert.assertEquals("CREATE SCHEMA \"hr\"", dialect.createSchemaSql("hr"), "create schema");
        Assert.assertTrue(dialect.has(PlatformCapability.CAN_CREATE_DATABASE), "can create database");
        Assert.assertTrue(dialect.has(PlatformCapability.CAN_DROP_DATABASE), "can drop database");
    }

    @Test
    public void createDatabaseCompatModeSql() {
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_CREATE_DATABASE_COMPAT_MODE), "GBase 8c exposes compat mode options");
        List<String> options = dialect.createDatabaseCompatModeOptions();
        Assert.assertEquals("A(兼容Oracle)", options.get(0), "first option matches server default A");
        Assert.assertTrue(options.contains("PG(兼容POSTGRES)"), "PG option present");
        Assert.assertTrue(options.contains("B(兼容MySQL)"), "B option present");
        Assert.assertTrue(options.contains("C(兼容Teradata)"), "C option present");

        Assert.assertEquals("CREATE DATABASE \"sales\" DBCOMPATIBILITY = 'A'",
                dialect.createDatabaseSql("sales", null, null, "A(兼容Oracle)"), "compat mode A");
        Assert.assertEquals("CREATE DATABASE \"sales\" DBCOMPATIBILITY = 'PG'",
                dialect.createDatabaseSql("sales", null, null, "PG(兼容POSTGRES)"), "compat mode PG");
        Assert.assertEquals("CREATE DATABASE \"sales\" DBCOMPATIBILITY = 'B'",
                dialect.createDatabaseSql("sales", null, null, "B(兼容MySQL)"), "compat mode B");
        Assert.assertEquals("CREATE DATABASE \"sales\"",
                dialect.createDatabaseSql("sales", null, null, null), "null compat mode omitted");
        Assert.assertEquals("CREATE DATABASE \"sales\"",
                dialect.createDatabaseSql("sales", null, null, ""), "blank compat mode omitted");

        Database database = new Database("sales");
        database.setDbSqlmode("oracle");
        Assert.assertEquals("CREATE DATABASE \"sales\" DBCOMPATIBILITY = 'A';\n\n",
                dialect.buildBootstrapSql(database), "export bootstrap preserves compat mode");
    }

    @Test
    public void renameDropAndTriggerSql() {
        Assert.assertEquals("ALTER TABLE \"a\" RENAME TO b", dialect.renameObjectSql("TABLE", "a", "b"),
                "rename table");
        Assert.assertEquals("ALTER SCHEMA \"a\" RENAME TO b", dialect.renameObjectSql("SCHEMA", "a", "b"),
                "schema node renames via ALTER SCHEMA");
        Assert.assertEquals("DROP DATABASE IF EXISTS \"sales\"", dialect.dropObjectSql("DATABASE", "sales"),
                "drop database has no cascade");
        Assert.assertEquals("DROP SCHEMA IF EXISTS \"hr\" CASCADE", dialect.dropObjectSql("SCHEMA", "hr"),
                "drop schema cascades");
        Assert.assertEquals("DROP TRIGGER IF EXISTS \"trg\" ON \"t\"",
                dialect.dropTriggerSql("trg", "t"), "drop trigger on table");
        Assert.assertEquals("TRUNCATE TABLE \"t\" CASCADE", dialect.truncateTableSql("t"), "truncate");

        String toggle = dialect.toggleTriggerSql("trg_audit", false);
        Assert.assertContains(toggle, "DO $$", "toggle trigger uses a DO block");
        Assert.assertContains(toggle, "DISABLE TRIGGER", "disable action");
    }

    @Test
    public void columnTypesAndCapabilityFlags() {
        Assert.assertEquals("GENERATED BY DEFAULT AS IDENTITY", dialect.autoIncrementClause(),
                "auto increment clause");
        List<String> types = dialect.getColumnTypes();
        Assert.assertTrue(types.contains("SERIAL"), "serial type");
        Assert.assertTrue(types.contains("NVARCHAR2"), "opengauss nvarchar2 type");
        Assert.assertFalse(types.contains("INT4RANGE"), "no range types in opengauss list");

        Assert.assertFalse(dialect.has(PlatformCapability.SUPPORTS_PACKAGES), "no packages");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_FUNCTIONS_FOLDER), "functions folder");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_PROCEDURES_FOLDER), "procedures folder");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_SEQUENCES_FOLDER), "sequences folder");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_DATABASE_EXPORT), "database export");
        Assert.assertTrue(dialect.has(PlatformCapability.SUPPORTS_DATABASE_IMPORT_SCRIPT), "database import script");
        Assert.assertEquals("SCHEMA", dialect.metadataTooltipCatalogLabel(), "tooltip catalog label");
        Assert.assertEquals("select * from \"hr\".\"t\";",
                dialect.metadataTreeDragTableSelectSql("hr.t"),
                "drag select sql");
    }

    @Test
    public void gbase8cSystemFunctionsAreFiltered() {
        for (String function : List.of(
                "bitand", "chartorowid", "cosh", "decode",
                "domnodelist_in", "domnodelist_out", "dump", "nanvl",
                "nls_lower", "nls_upper", "nvarchar2_transform", "nvarchar2send",
                "nvarchar2typmodin", "nvarchar2typmodout", "nvl2",
                "raise_application_error", "rowid_cmp", "rowid_sortsupport",
                "rowideq", "rowidge", "rowidgt", "rowidin", "rowidle", "rowidlt",
                "rowidne", "rowidout", "rowidrecv", "rowidsend", "rowidtochar",
                "sinh", "tanh", "to_multi_byte", "to_single_byte",
                "varchar2_transform", "varchar2in", "varchar2out", "varchar2recv",
                "varchar2send", "varchar2typmodin", "varchar2typmodout")) {
            Assert.assertTrue(Gbase8cMetadataRepository.isSystemFunction(function),
                    function + " is a GBase 8c system function");
        }
        Assert.assertFalse(Gbase8cMetadataRepository.isSystemFunction("user_decode_report"),
                "ordinary user function is retained");
    }

    @Test
    public void gbase8cSystemTypesAreFiltered() {
        Assert.assertTrue(Gbase8cMetadataRepository.isSystemObjectType("objecttab"),
                "objecttab is created by GBase 8c");
        Assert.assertFalse(Gbase8cMetadataRepository.isSystemObjectType("user_address_type"),
                "user-defined composite types remain exportable");
        Assert.assertTrue(Gbase8cMetadataRepository.isSystemTable("all_db_links"),
                "all_db_links is created by GBase 8c");
        Assert.assertTrue(Gbase8cMetadataRepository.isSystemView("dual"),
                "dual is created by GBase 8c");
        Assert.assertFalse(Gbase8cMetadataRepository.isSystemTable("employees"),
                "ordinary user tables remain exportable");
        Assert.assertFalse(Gbase8cMetadataRepository.isSystemView("employee_view"),
                "ordinary user views remain exportable");
    }

    @Test
    public void gbase8cDdlUsesMetadataSystemFunctionFilter() {
        Gbase8cDdlRepository ddl = new Gbase8cDdlRepository();
        Assert.assertFalse(ddl.includeRoutineInExport("decode", "f"),
                "system functions are not exported");
        Assert.assertFalse(ddl.includeRoutineInExport("dblink_exec", "f"),
                "dblink functions are not exported");
        Assert.assertTrue(ddl.includeRoutineInExport("user_report", "f"),
                "ordinary functions remain exportable");
        Assert.assertTrue(ddl.includeRoutineInExport("decode", "p"),
                "procedures follow the procedure metadata list");
    }

}
