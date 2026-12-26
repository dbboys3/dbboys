package com.dbboys.dialect.gbase8c;

import com.dbboys.core.PlatformCapability;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.common.OpenGaussCompatModes;
import com.dbboys.dialect.common.PostgreSqlFamilyDialect;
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
public final class Gbase8cDialect extends PostgreSqlFamilyDialect {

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

    private static final java.util.Set<PlatformCapability> CAPABILITIES = java.util.Set.of(
            PlatformCapability.CAN_CREATE_DATABASE,
            PlatformCapability.CAN_DROP_DATABASE,
            PlatformCapability.PREFERS_TABLE_COUNT_FROM_TABLE_LIST_QUERY,
            PlatformCapability.SHOW_METADATA_DESCRIPTIONS,
            PlatformCapability.SHOW_METADATA_TOOLTIPS,
            PlatformCapability.SHOW_METADATA_WARNINGS,
            PlatformCapability.SUPPORTS_CREATE_DATABASE_COMPAT_MODE,
            PlatformCapability.SUPPORTS_DATABASE_EXPORT,
            PlatformCapability.SUPPORTS_DATABASE_IMPORT,
            PlatformCapability.SUPPORTS_DATABASE_IMPORT_SCRIPT,
            PlatformCapability.SUPPORTS_EDITABLE_AUTO_INCREMENT,
            PlatformCapability.SUPPORTS_FUNCTIONS_FOLDER,
            PlatformCapability.SUPPORTS_PROCEDURES_FOLDER,
            PlatformCapability.SUPPORTS_RENAME_DATABASE_NODE,
            PlatformCapability.SUPPORTS_SCHEMA_EXPORT,
            PlatformCapability.SUPPORTS_SCHEMA_IMPORT_SCRIPT,
            PlatformCapability.SUPPORTS_SEQUENCES_FOLDER,
            PlatformCapability.SUPPORTS_SET_DEFAULT_DATABASE,
            PlatformCapability.SUPPORTS_SQL_MODE,
            PlatformCapability.SUPPORTS_SYSTEM_TABLES_FOLDER);

    @Override
    public java.util.Set<PlatformCapability> capabilities() {
        return CAPABILITIES;
    }

    @Override
    public String getDbType() {
        return DB_TYPE;
    }

    @Override
    public IconInfo iconInfo() {
        return new IconInfo(IconPaths.GBASE_8C_LOGO,
                IconPaths.GBASE_8_LOGO_SCALE, IconPaths.GBASE_8_LOGO_SCALE, "#E60012");
    }

    @Override
    public List<TooltipFieldDef> tooltipFields(MetadataObjectType type) {
        if (type == MetadataObjectType.SEQUENCE) {
            return List.of(
                    new TooltipFieldDef("SCHEMA", "database"),
                    new TooltipFieldDef("SEQNAME", "name"),
                    new TooltipFieldDef("MINVALUE", "minValue"),
                    new TooltipFieldDef("MAXVALUE", "maxValue"),
                    new TooltipFieldDef("INCVALUE", "incValue"));
        }
        return super.tooltipFields(type);
    }

    @Override
    public List<TooltipFieldDef> databaseTooltipFields() {
        List<TooltipFieldDef> fields = new java.util.ArrayList<>(super.databaseTooltipFields());
        fields.add(new TooltipFieldDef("SQLMODE", "dbSqlmode"));
        return fields;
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

    // ==================================================================
    // DatabasePlatform overrides
    // ==================================================================



    /** GBase 8c 的 DROP PROCEDURE/FUNCTION/TRIGGER 不支持 CASCADE 关键字。 */
    @Override
    public String dropObjectSql(String objectType, String objectName) {
        String type = objectType == null ? "" : objectType.toUpperCase();
        if ("PROCEDURE".equals(type) || "FUNCTION".equals(type)) {
            return PostgreSqlFamilyDialectSql.dropRoutineSql(type, objectName);
        }
        return super.dropObjectSql(objectType, objectName);
    }

    @Override
    public String dropTriggerSql(String triggerName, String tableName) {
        return PostgreSqlFamilyDialectSql.dropTriggerSqlNoCascade(triggerName, tableName);
    }



    /** DBCOMPATIBILITY 建库选项与 openGauss 一致，统一定义在 {@link OpenGaussCompatModes}。 */
    @Override
    public List<String> createDatabaseCompatModeOptions() {
        return OpenGaussCompatModes.createDatabaseOptions();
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
