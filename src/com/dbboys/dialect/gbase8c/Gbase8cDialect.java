package com.dbboys.dialect.gbase8c;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.ReconnectFallbackCapability;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.common.OpenGaussCompatModes;
import com.dbboys.dialect.common.PostgreSqlFamilyDialectSql;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.Connect;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;

/**
 * GBase 8c database platform dialect.
 * GBase 8c is based on openGauss (PostgreSQL-compatible), so metadata/DDL/
 * instance-admin/parser/sqlexe all inherit the OpenGaussFamily base classes
 * (which in turn extend the PostgreSqlFamily base classes); this class carries
 * the GBase 8c-specific connection parameters. The JDBC driver class is read
 * from the jar's META-INF/services declaration (official V6 driver:
 * com.gbase8c.Driver with the jdbc:gbase8c:// URL prefix).
 */
public final class Gbase8cDialect implements DatabasePlatform, ConnectionSupport,
        ReconnectFallbackCapability {

    private static final String DB_TYPE = "GBASE 8C";
    /** 官方 V6 驱动（gbase8c-jdbc）的驱动类；兜底默认值，实际以 jar 内声明为准。 */
    private static final String DEFAULT_DRIVER_CLASS = "com.gbase8c.Driver";

    private static final String DEFAULT_CONNECTION_PROPS = """
            [
                {"propName":"ApplicationName","propValue":""},
                {"propName":"connectTimeout","propValue":""},
                {"propName":"socketTimeout","propValue":""},
                {"propName":"sslmode","propValue":""},
                {"propName":"ssl","propValue":""},
                {"propName":"sslcert","propValue":""},
                {"propName":"sslkey","propValue":""},
                {"propName":"sslrootcert","propValue":""},
                {"propName":"currentSchema","propValue":""},
                {"propName":"prepareThreshold","propValue":""},
                {"propName":"loginTimeout","propValue":""}
            ]""";

    private static final Set<String> SYS_DBS = Set.of("template0", "template1", "postgres");
    private static final Set<String> SYSTEM_SCHEMA_NAMES = Set.of(
            "blockchain", "compat_tools", "coverage", "cstore", "db4ai",
            "dbe_perf", "dbe_pldebugger", "dbe_pldeveloper", "dbe_sql_util",
            "dbms_alert", "dbms_application_info", "dbms_assert", "dbms_debug",
            "dbms_job", "dbms_lob", "dbms_lock", "dbms_metadata",
            "dbms_obfuscation_toolkit", "dbms_output", "dbms_pipe", "dbms_random",
            "dbms_rls", "dbms_rowid", "dbms_snapshot", "dbms_sql", "dbms_stats",
            "dbms_utility", "dbms_xmldom", "dbms_xmlparser", "information_schema",
            "dolphin_catalog", "performance_schema", "oracle", "pg_catalog",
            "pg_toast", "pkg_service", "plunit",
            "plvchr", "plvdate", "plvlex", "plvstr", "plvsubst", "snapshot",
            "sqladvisor", "sys", "utl_encode", "utl_file", "utl_i18n",
            "utl_match", "utl_raw", "utl_smtp", "utl_tcp", "utl_url", "wmsys");

    private final MetadataRepository metadataRepository = new Gbase8cMetadataRepository();
    private final SqlexeRepository sqlexeRepository = new Gbase8cSqlexeRepository();
    private final DdlRepository ddlRepository = new Gbase8cDdlRepository();
    private final InstanceAdminRepository instanceAdminRepository = new Gbase8cInstanceAdminRepository();

    @Override
    public String getDbType() {
        return DB_TYPE;
    }

    @Override
    public IconInfo iconInfo() {
        return new IconInfo(IconPaths.GBASE_8C_LOGO,
                IconPaths.GBASE_8_LOGO_SCALE, IconPaths.GBASE_8_LOGO_SCALE);
    }

    @Override
    public List<TooltipFieldDef> databaseTooltipFields() {
        List<TooltipFieldDef> fields = new java.util.ArrayList<>(DatabasePlatform.super.databaseTooltipFields());
        fields.add(new TooltipFieldDef("SQLMODE", "dbSqlmode"));
        return fields;
    }

    @Override
    public ConnectionSupport connection() {
        return this;
    }

    // ==================================================================
    // ConnectionSupport
    // ==================================================================

    @Override
    public ConnectionParams getConnectionParams(Connect connect) throws Exception {
        // catalog = 数据库（决定 JDBC URL），sessionCatalog = 模式（连接后 SET search_path）
        String database = connect.getCatalog();
        if (database == null || database.isBlank()) {
            database = getSessionCatalog(connect);
        }
        if (database == null || database.isBlank()) {
            database = defaultDatabase();
        }
        String host = connect.getIp() == null || connect.getIp().isBlank() ? "127.0.0.1" : connect.getIp();
        String port = connect.getPort() == null || connect.getPort().isBlank() ? defaultPort() : connect.getPort();
        // 官方 V6 驱动（gbase8c-jdbc）：com.gbase8c.Driver + jdbc:gbase8c://；
        // openGauss 系驱动（gsjdbc4）：org.postgresql.Driver + jdbc:postgresql://。
        // 以 jar 内 META-INF/services/java.sql.Driver 的声明为准。
        String driverClass = resolveDriverClassName(connect.getDriver());
        String urlPrefix = driverClass.startsWith("com.gbase8c.") ? "jdbc:gbase8c://" : "jdbc:postgresql://";
        String url = urlPrefix + host + ":" + port + "/" + database;
        String jarFilePath = "file:extlib/" + DB_TYPE + "/" + connect.getDriver();
        return new ConnectionParams(url, driverClass, jarFilePath);
    }

    /** 从驱动 jar 的 services 声明解析驱动类；jar 缺失/不可读时按官方 V6 驱动兜底。 */
    static String resolveDriverClassName(String driverJarName) {
        return com.dbboys.dialect.common.OpenGaussFamilyDriverResolver.resolveDriverClassName(
                DB_TYPE, DEFAULT_DRIVER_CLASS, driverJarName, "org.postgresql.Driver");
    }

    @Override
    public void sessionInit(Connection conn, Connect connect) throws Exception {
        String sessionCatalog = getSessionCatalog(connect);
        if (sessionCatalog != null && !sessionCatalog.isBlank()) {
            metadataRepository.setDatabase(conn, sessionCatalog);
        }
    }

    @Override
    public boolean supportsSessionInit() {
        return true;
    }

    @Override
    public String defaultPort() {
        return "15400";
    }

    @Override
    public String defaultDatabase() {
        return "postgres";
    }

    @Override
    public String defaultUsername() {
        // 初始用户 gbase 禁止远程连接（Forbid remote connection with initial user），
        // 默认用安装流程创建的远程 SYSADMIN 用户 dbadmin
        return "dbadmin";
    }

    @Override
    public String defaultConnectionProps() {
        return DEFAULT_CONNECTION_PROPS;
    }

    @Override
    public void setSessionCatalog(Connect connect, String catalogName) {
        if (connect == null) {
            return;
        }
        connect.setSessionCatalog(catalogName);
        connect.setCatalog(catalogName);
    }

    @Override
    public String testConnectionSql() {
        return "SELECT 1";
    }

    @Override
    public ChangeDatabaseFailureKind classifyChangeDatabaseFailure(SQLException e) {
        if (e == null) {
            return ChangeDatabaseFailureKind.OTHER;
        }
        String state = e.getSQLState();
        if (state != null && state.startsWith("08")) {
            return ChangeDatabaseFailureKind.DISCONNECTED;
        }
        if ("25P01".equals(state)) {
            return ChangeDatabaseFailureKind.RETRY_WITH_NEW_CONNECTION;
        }
        return ChangeDatabaseFailureKind.OTHER;
    }

    // ==================================================================
    // ReconnectFallbackCapability
    // ==================================================================

    @Override
    public String reconnectFallbackDatabaseName() {
        return defaultDatabase();
    }

    @Override
    public String reconnectFallbackDatabaseName(Connect connect) {
        String catalog = connect == null ? null : connect.getCatalog();
        return catalog == null || catalog.isBlank() ? reconnectFallbackDatabaseName() : catalog;
    }

    // ==================================================================
    // DatabasePlatform overrides
    // ==================================================================

    @Override
    public CatalogModel catalogModel() {
        return CatalogModel.DATABASE_SCHEMA; // 库-模式-表：实例有多个库，库下再挂模式
    }

    @Override
    public boolean supportsPackages() {
        return false;
    }

    @Override
    public boolean supportsObjectTypesFolder() {
        return false;
    }

    @Override
    public boolean supportsObjectQueuesFolder() {
        return false;
    }

    @Override
    public boolean supportsSchedulerJobsFolder() {
        return false;
    }

    @Override
    public boolean supportsRecycleBinFolder() {
        return false;
    }

    @Override
    public boolean supportsSynonymsFolder() {
        return false;
    }

    @Override
    public boolean supportsFunctionsFolder() {
        return true;
    }

    @Override
    public boolean supportsProceduresFolder() {
        return true;
    }

    @Override
    public boolean supportsSequencesFolder() {
        return true;
    }

    @Override
    public boolean supportsSystemTablesFolder() {
        return true;
    }

    @Override
    public boolean supportsEditableAutoIncrement() {
        return true;
    }

    @Override
    public String autoIncrementClause() {
        return "GENERATED BY DEFAULT AS IDENTITY";
    }

    @Override
    public String addColumnsSql(String tableName, List<String> columnDefs) {
        return PostgreSqlFamilyDialectSql.addColumnsSql(tableName, columnDefs);
    }

    @Override
    public String dropColumnsSql(String tableName, List<String> columnNames) {
        return PostgreSqlFamilyDialectSql.dropColumnsSql(tableName, columnNames);
    }

    @Override
    public String dropColumnSql(String tableName, String columnName) {
        return PostgreSqlFamilyDialectSql.dropColumnSql(tableName, columnName);
    }

    @Override
    public String renameColumnSql(String tableName, String oldName, String newName) {
        return PostgreSqlFamilyDialectSql.renameColumnSql(tableName, oldName, newName);
    }

    @Override
    public String renameTableSql(String oldName, String newName) {
        return PostgreSqlFamilyDialectSql.renameTableSql(oldName, newName);
    }

    @Override
    public String modifyColumnsSql(String tableName, List<String> columnDefs) {
        return PostgreSqlFamilyDialectSql.modifyColumnsSql(tableName, columnDefs);
    }

    @Override
    public boolean canCreateDatabase() {
        return true;
    }

    @Override
    public boolean canDropDatabase() {
        return true;
    }

    @Override
    public boolean supportsCreateDatabaseStorageSpace() {
        return false;
    }

    @Override
    public boolean supportsCreateDatabaseCharset() {
        return false;
    }

    @Override
    public List<String> createDatabaseCharsetOptions() {
        return List.of();
    }

    @Override
    public String createDatabaseSql(String databaseName, String charsetOption, String storageSpace) {
        return PostgreSqlFamilyDialectSql.createDatabaseSql(databaseName, charsetOption);
    }

    @Override
    public boolean supportsCreateDatabaseCompatMode() {
        return true;
    }

    /** DBCOMPATIBILITY 建库选项与 openGauss 一致，统一定义在 {@link OpenGaussCompatModes}。 */
    @Override
    public List<String> createDatabaseCompatModeOptions() {
        return OpenGaussCompatModes.createDatabaseOptions();
    }

    @Override
    public String createDatabaseSql(String databaseName, String charsetOption, String storageSpace, String compatMode) {
        return OpenGaussCompatModes.appendCompatMode(
                createDatabaseSql(databaseName, charsetOption, storageSpace), compatMode);
    }

    @Override
    public String buildBootstrapSql(CatalogNode database) {
        if (database == null || database.getName() == null || database.getName().isBlank()
                || database instanceof com.dbboys.model.Schema) {
            return "";
        }
        return createDatabaseSql(database.getName(), "", "", database.getDbSqlmode()) + ";\n\n";
    }

    @Override
    public boolean createSchemaWithPassword() {
        return false; // CREATE SCHEMA 没有密码概念
    }

    @Override
    public String createSchemaSql(String schemaName) {
        return PostgreSqlFamilyDialectSql.createSchemaSql(schemaName);
    }

    @Override
    public boolean supportsDatabaseExport() {
        return true;
    }

    @Override
    public boolean supportsDatabaseImport() {
        return true;
    }

    @Override
    public boolean supportsDatabaseImportScript() {
        return true;
    }

    @Override
    public boolean supportsTableTypeModification() {
        return false;
    }

    @Override
    public boolean prefersTableCountFromTableListQuery() {
        return true;
    }

    @Override
    public Set<String> systemDatabaseNames() {
        return SYS_DBS;
    }

    @Override
    public boolean isSystemDatabase(String databaseName) {
        if (databaseName == null) {
            return false;
        }
        String lower = databaseName.toLowerCase();
        return SYS_DBS.contains(lower)
                || lower.startsWith("pg_")
                || lower.startsWith("sys_")
                || SYSTEM_SCHEMA_NAMES.contains(lower);
    }

    @Override
    public String getImportDdlDataMenuI18nKey() {
        return "metadata.menu.import_ddl_schema";
    }

    @Override
    public String getImportDdlDataMenuDefaultText() {
        return "导入模式";
    }

    @Override
    public String getExportDdlDataMenuI18nKey() {
        return "metadata.menu.export_ddl_schema";
    }

    @Override
    public String getExportDdlDataMenuDefaultText() {
        return "导出模式";
    }

    @Override
    public String getExportNoticeI18nKey() {
        return "metadata.export.ddl_schema.notice.completed";
    }

    @Override
    public String getExportNoticeDefaultText() {
        return "模式已导出到：%s";
    }

    @Override
    public String getExportTaskNameI18nKey() {
        return "metadata.export.ddl_schema.task_name";
    }

    @Override
    public String getExportTaskNameDefaultText() {
        return "导出模式\"%s\"";
    }

    @Override
    public String metadataTooltipCatalogLabel() {
        return "SCHEMA";
    }

    @Override
    public String metadataTreeDragTableSelectSql(String qualifiedTable) {
        return "select * from " + qualifiedTable + ";";
    }

    @Override
    public String renameObjectSql(String objectType, String oldName, String newName) {
        return PostgreSqlFamilyDialectSql.renameObjectSql(objectType, oldName, newName);
    }

    @Override
    public String dropObjectSql(String objectType, String objectName) {
        return PostgreSqlFamilyDialectSql.dropObjectSql(objectType, objectName);
    }

    @Override
    public String dropTriggerSql(String triggerName, String tableName) {
        return PostgreSqlFamilyDialectSql.dropTriggerSql(triggerName, tableName);
    }

    @Override
    public String gatherSchemaSql(String schemaName) {
        return "ANALYZE";
    }

    @Override
    public String gatherTableFolderSql(String schemaName) {
        return "ANALYZE";
    }

    @Override
    public String gatherTableSql(String schemaName, String tableName) {
        return "ANALYZE " + tableName;
    }

    @Override
    public String gatherTableHighSql(String schemaName, String tableName, String indexColumns) {
        return "ANALYZE " + tableName;
    }

    @Override
    public String gatherProcedureFolderSql(String schemaName) {
        return null; // no procedure statistics
    }

    @Override
    public String gatherProcedureSql(String schemaName, String procedureName) {
        return null; // no procedure statistics
    }

    @Override
    public String truncateTableSql(String tableName) {
        return PostgreSqlFamilyDialectSql.truncateTableSql(tableName);
    }

    @Override
    public String toggleIndexSql(String indexName, boolean enabled) {
        return null; // enable/disable index is not supported
    }

    @Override
    public String toggleTriggerSql(String triggerName, boolean enabled) {
        return PostgreSqlFamilyDialectSql.toggleTriggerSql(triggerName, enabled);
    }

    @Override
    public List<String> getColumnTypes() {
        // openGauss 类型集：与 PostgreSQL 基本一致，无 RANGE 系列类型
        return List.of(
                "SMALLINT", "INTEGER", "BIGINT", "SMALLSERIAL", "SERIAL", "BIGSERIAL",
                "DECIMAL", "NUMERIC", "REAL", "DOUBLE PRECISION", "MONEY",
                "CHARACTER", "CHARACTER VARYING", "VARCHAR", "CHAR", "TEXT", "NVARCHAR2",
                "BYTEA", "BOOLEAN",
                "DATE", "TIME", "TIME WITH TIME ZONE",
                "TIMESTAMP", "TIMESTAMP WITH TIME ZONE", "INTERVAL",
                "JSON", "JSONB", "XML",
                "UUID", "CIDR", "INET", "MACADDR",
                "POINT", "LINE", "LSEG", "BOX", "PATH", "POLYGON", "CIRCLE",
                "BIT", "BIT VARYING", "TSVECTOR", "TSQUERY"
        );
    }

    @Override
    public MetadataRepository metadata() {
        return metadataRepository;
    }

    @Override
    public SqlexeRepository sql() {
        return sqlexeRepository;
    }

    @Override
    public DdlRepository ddl() {
        return ddlRepository;
    }

    @Override
    public InstanceAdminRepository admin() {
        return instanceAdminRepository;
    }

    @Override
    public SqlParser parser() {
        return new Gbase8cSqlParser();
    }
}
