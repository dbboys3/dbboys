package com.dbboys.dialect.gbase8s;

import com.dbboys.core.PlatformCapability;
import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.model.CatalogNode;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceManagerCapability;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.core.InstanceTabCapability;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.NamedServerConnectionCapability;
import com.dbboys.core.ReconnectFallbackCapability;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.dialect.common.InstanceHealthCheckUtil;
import com.dbboys.dialect.common.InstanceMutationUtil;
import com.dbboys.dialect.common.InstanceRuntimeUtil;
import com.dbboys.model.Connect;
import com.dbboys.model.HealthCheck;

import java.util.Set;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * GBase 8S 鏂硅█锛氬缓杩?URL/椹卞姩銆佷細璇?sqlmode 鍒濆鍖栥€?
 */
public final class Gbase8sDialect implements DatabasePlatform, ConnectionSupport,
        NamedServerConnectionCapability, ReconnectFallbackCapability, InstanceManagerCapability, InstanceTabCapability,
        com.dbboys.core.ConnectionServiceAware {

    private static final String DB_TYPE = "GBASE 8S";
    private static final String DRIVER_CLASS = "com.gbasedbt.jdbc.Driver";
    private static final String NAMED_SERVER_PROP = "GBASEDBTSERVER";
    private static final String DEFAULT_CONNECTION_PROPS =
            "[{\"propName\":\"APPENDISAM\",\"propValue\":\"\"},{\"propName\":\"CLIENT_LOCALE\",\"propValue\":\"\"},{\"propName\":\"CSM\",\"propValue\":\"\"},{\"propName\":\"DBANSIWARN\",\"propValue\":\"\"},{\"propName\":\"DBDATE\",\"propValue\":\"Y4MD-\"},{\"propName\":\"DBSPACETEMP\",\"propValue\":\"\"},{\"propName\":\"DBTEMP\",\"propValue\":\"\"},{\"propName\":\"DBUPSPACE\",\"propValue\":\"\"},{\"propName\":\"DB_LOCALE\",\"propValue\":\"\"},{\"propName\":\"DELIMIDENT\",\"propValue\":\"\"},{\"propName\":\"ENABLE_TYPE_CACHE\",\"propValue\":\"\"},{\"propName\":\"ENABLE_HDRSWITCH\",\"propValue\":\"\"},{\"propName\":\"FET_BUF_SIZE\",\"propValue\":\"\"},{\"propName\":\"GBASEDBTCONRETRY\",\"propValue\":\"\"},{\"propName\":\"GBASEDBTCONTIME\",\"propValue\":\"\"},{\"propName\":\"GBASEDBTOPCACHE\",\"propValue\":\"\"},{\"propName\":\"GBASEDBTSERVER\",\"propValue\":\"\"},{\"propName\":\"GBASEDBTSERVER_SECONDARY\",\"propValue\":\"\"},{\"propName\":\"GBASEDBTSTACKSIZE\",\"propValue\":\"\"},{\"propName\":\"IFX_AUTOFREE\",\"propValue\":\"\"},{\"propName\":\"IFX_BATCHUPDATE_PER_SPEC\",\"propValue\":\"\"},{\"propName\":\"IFX_CODESETLOB\",\"propValue\":\"\"},{\"propName\":\"IFX_DIRECTIVES\",\"propValue\":\"\"},{\"propName\":\"IFX_EXTDIRECTIVES\",\"propValue\":\"\"},{\"propName\":\"IFX_GET_SMFLOAT_AS_FLOAT\",\"propValue\":\"\"},{\"propName\":\"IFX_ISOLATION_LEVEL\",\"propValue\":\"\"},{\"propName\":\"IFX_FLAT_UCSQ\",\"propValue\":\"\"},{\"propName\":\"IFX_LOCK_MODE_WAIT\",\"propValue\":\"10\"},{\"propName\":\"IFX_PAD_VARCHAR\",\"propValue\":\"\"},{\"propName\":\"IFX_SET_FLOAT_AS_SMFLOAT\",\"propValue\":\"\"},{\"propName\":\"IFX_SOC_TIMEOUT\",\"propValue\":\"\"},{\"propName\":\"IFX_TRIMTRAILINGSPACES\",\"propValue\":\"1\"},{\"propName\":\"IFX_USEPUT\",\"propValue\":\"\"},{\"propName\":\"IFX_USE_STRENC\",\"propValue\":\"\"},{\"propName\":\"IFX_XASPEC\",\"propValue\":\"\"},{\"propName\":\"IFX_XASTDCOMPLIANCE_XAEND\",\"propValue\":\"\"},{\"propName\":\"IFXHOST\",\"propValue\":\"\"},{\"propName\":\"IFXHOST_SECONDARY\",\"propValue\":\"\"},{\"propName\":\"JDBCTEMP\",\"propValue\":\"\"},{\"propName\":\"LOBCACHE\",\"propValue\":\"\"},{\"propName\":\"LOGINTIMEOUT\",\"propValue\":\"1000\"},{\"propName\":\"NEWCODESET\",\"propValue\":\"\"},{\"propName\":\"NEWNLSMAP\",\"propValue\":\"\"},{\"propName\":\"NODEFDAC\",\"propValue\":\"\"},{\"propName\":\"OPT_GOAL\",\"propValue\":\"\"},{\"propName\":\"OPTCOMPIND\",\"propValue\":\"\"},{\"propName\":\"OPTOFC\",\"propValue\":\"\"},{\"propName\":\"PATH\",\"propValue\":\"\"},{\"propName\":\"PDQPRIORITY\",\"propValue\":\"\"},{\"propName\":\"PORTNO_SECONDARY\",\"propValue\":\"\"},{\"propName\":\"PROXY\",\"propValue\":\"\"},{\"propName\":\"PSORT_DBTEMP\",\"propValue\":\"\"},{\"propName\":\"PSORT_NPROCS\",\"propValue\":\"\"},{\"propName\":\"SECURITY\",\"propValue\":\"\"},{\"propName\":\"SQLIDEBUG\",\"propValue\":\"\"},{\"propName\":\"SQLMODE\",\"propValue\":\"\"},{\"propName\":\"SRV_FET_BUF_SIZE\",\"propValue\":\"\"},{\"propName\":\"STMT_CACHE\",\"propValue\":\"\"},{\"propName\":\"TRUSTED_CONTEXT\",\"propValue\":\"\"},{\"propName\":\"METADATA_UPPERCASE\",\"propValue\":\"\"}]";
    private static final Map<String, String> CHECK_ENTRY_I18N_KEYS = Map.ofEntries(
            Map.entry("系统架构", "instance.check.item.system_arch"),
            Map.entry("CPU数量", "instance.check.item.cpu_count"),
            Map.entry("内存大小", "instance.check.item.memory_size"),
            Map.entry("数据库版本", "instance.check.item.db_version"),
            Map.entry("软件授权有效期", "instance.check.item.license_expiry"),
            Map.entry("实例状态", "instance.check.item.instance_status"),
            Map.entry("实例是否BLOCKED", "instance.check.item.instance_blocked"),
            Map.entry("实例运行天数", "instance.check.item.instance_uptime_days"),
            Map.entry("实例内存总量", "instance.check.item.instance_memory_total"),
            Map.entry("实例内存段数量", "instance.check.item.instance_memory_segments"),
            Map.entry("实例集群状态", "instance.check.item.instance_cluster_status"),
            Map.entry("实例物理日志", "instance.check.item.instance_physical_log"),
            Map.entry("实例逻辑日志", "instance.check.item.instance_logical_log"),
            Map.entry("实例空间状态", "instance.check.item.instance_space_status"),
            Map.entry("实例空间使用率", "instance.check.item.instance_space_usage"),
            Map.entry("实例空间备份", "instance.check.item.instance_space_backup"),
            Map.entry("实例运行日志", "instance.check.item.instance_runtime_log"),
            Map.entry("实例总连接数", "instance.check.item.instance_total_connections"),
            Map.entry("实例活动连接数", "instance.check.item.instance_active_connections"),
            Map.entry("实例队列数量", "instance.check.item.instance_queue_count"),
            Map.entry("实例逻辑日志等待logio cond", "instance.check.item.instance_wait_logio"),
            Map.entry("实例锁等待yield lockwait", "instance.check.item.instance_wait_lock"),
            Map.entry("实例buf等待yield bufwait", "instance.check.item.instance_wait_buf"),
            Map.entry("实例IO等待IO Wait", "instance.check.item.instance_wait_io"),
            Map.entry("实例打开未提交事务数", "instance.check.item.instance_open_txn"),
            Map.entry("实例已提交事务数", "instance.check.item.instance_committed_txn"),
            Map.entry("实例回滚事务数", "instance.check.item.instance_rollback_txn"),
            Map.entry("实例插入数量", "instance.check.item.instance_insert_count"),
            Map.entry("实例更新数量", "instance.check.item.instance_update_count"),
            Map.entry("实例删除数量", "instance.check.item.instance_delete_count"),
            Map.entry("实例死锁数量", "instance.check.item.instance_deadlock_count")
    );
    private static final Map<String, String> CHECK_EXPECTED_I18N_KEYS = Map.ofEntries(
            Map.entry("1核心以上", "instance.check.expected.cpu_above_1"),
            Map.entry("2GB以上", "instance.check.expected.memory_above_2g"),
            Map.entry("永久", "instance.check.expected.license_permanent"),
            Map.entry("主节点或单机On-Line，集群备机Read-Only", "instance.check.expected.instance_online_or_readonly"),
            Map.entry("正常无Blocked:显示", "instance.check.expected.no_blocked"),
            Map.entry("仅作记录", "instance.check.expected.record_only"),
            Map.entry("无集群或Connected", "instance.check.expected.cluster_connected"),
            Map.entry("physize不小于1G", "instance.check.expected.physize_ge_1g"),
            Map.entry("U------状态日志为0", "instance.check.expected.logical_log_zero"),
            Map.entry("无PD状态", "instance.check.expected.no_pd"),
            Map.entry("使用率小于80%", "instance.check.expected.usage_lt_80"),
            Map.entry("最后一次备份时间在24小时内", "instance.check.expected.backup_within_24h"),
            Map.entry("err、failed关键字数量为0", "instance.check.expected.log_error_zero"),
            Map.entry("0或少量", "instance.check.expected.zero_or_few"),
            Map.entry("少量", "instance.check.expected.few"),
            Map.entry("业务繁忙度决定", "instance.check.expected.depends_on_business_load"),
            Map.entry("业务逻辑决定", "instance.check.expected.depends_on_business_logic")
    );
    private static final Map<String, String> CHECK_CURRENT_I18N_KEYS = Map.of(
            "实例状态异常", "instance.check.current.instance_abnormal",
            "未知", "instance.check.current.unknown"
    );

    private final MetadataRepository metadataRepository = new Gbase8sMetadataRepository();
    private final SqlexeRepository sqlexeRepository = new Gbase8sSqlexeRepository();
    private final DdlRepository ddlRepository = new Gbase8sDdlRepository();
    private final InstanceAdminRepository instanceAdminRepository = new Gbase8sInstanceAdminRepository();
    private volatile com.dbboys.core.ConnectionService connectionService;

    @Override
    public void setConnectionService(com.dbboys.core.ConnectionService connectionService) {
        this.connectionService = connectionService;
    }

    private static final java.util.Set<PlatformCapability> CAPABILITIES = java.util.Set.of(
            PlatformCapability.CAN_CREATE_DATABASE,
            PlatformCapability.CAN_DROP_DATABASE,
            PlatformCapability.CREATE_SCHEMA_WITH_PASSWORD,
            PlatformCapability.SHOW_METADATA_DESCRIPTIONS,
            PlatformCapability.SHOW_METADATA_TOOLTIPS,
            PlatformCapability.SHOW_METADATA_WARNINGS,
            PlatformCapability.SUPPORTS_CREATE_DATABASE_CHARSET,
            PlatformCapability.SUPPORTS_CREATE_DATABASE_STORAGE_SPACE,
            PlatformCapability.SUPPORTS_DATABASE_EXPORT,
            PlatformCapability.SUPPORTS_DATABASE_IMPORT,
            PlatformCapability.SUPPORTS_FUNCTIONS_FOLDER,
            PlatformCapability.SUPPORTS_OBJECT_TYPES_FOLDER,
            PlatformCapability.SUPPORTS_PACKAGES,
            PlatformCapability.SUPPORTS_PROCEDURES_FOLDER,
            PlatformCapability.SUPPORTS_RENAME_DATABASE_NODE,
            PlatformCapability.SUPPORTS_SCHEMA_EXPORT,
            PlatformCapability.SUPPORTS_SCHEMA_IMPORT_SCRIPT,
            PlatformCapability.SUPPORTS_SEQUENCES_FOLDER,
            PlatformCapability.SUPPORTS_SET_DEFAULT_DATABASE,
            PlatformCapability.SUPPORTS_SQL_MODE,
            PlatformCapability.SUPPORTS_SYNONYMS_FOLDER,
            PlatformCapability.SUPPORTS_SYSTEM_TABLES_FOLDER,
            PlatformCapability.SUPPORTS_TABLE_TYPE_MODIFICATION);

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
        return new IconInfo(IconPaths.GBASE_8S_LOGO,
                IconPaths.GBASE_8_LOGO_SCALE, IconPaths.GBASE_8_LOGO_SCALE, "#E60012");
    }

    @Override
    public ConnectionSupport connection() {
        return this;
    }

    @Override
    public ConnectionParams getConnectionParams(Connect connect) throws Exception {
        String sessionCatalog = getSessionCatalog(connect);
        if (sessionCatalog == null || sessionCatalog.isBlank()) {
            sessionCatalog = connect.getCatalog();
        }
        if (sessionCatalog == null || sessionCatalog.isBlank()) {
            sessionCatalog = defaultDatabase();
        }
        connect.setSessionCatalog(sessionCatalog);
        String url;
        if (connect.getPropByName(NAMED_SERVER_PROP).isEmpty()) {
            url = "jdbc:gbasedbt-sqli://" + connect.getIp() + ":" + connect.getPort() + "/" + sessionCatalog;
        } else {
            url = "jdbc:gbasedbt-sqli:/" + sessionCatalog + ":SQLH_TYPE=FILE;SQLH_FILE=extlib/" + connect.getDbtype() + "/sqlhosts;";
        }
        String jarFilePath = "file:extlib/" + connect.getDbtype() + "/" + connect.getDriver();
        return new ConnectionParams(url, DRIVER_CLASS, jarFilePath);
    }

    @Override
    public void sessionInit(Connection conn, Connect connect) throws Exception {
        // Database selection is carried by the JDBC URL/sessionCatalog.
        // SQLMODE is statement-level context and is switched explicitly by
        // scoped metadata/DDL operations instead of being forced here.
    }

    @Override
    public boolean supportsSessionInit() {
        return true;
    }

    @Override
    public String defaultPort() {
        return "9088";
    }

    @Override
    public String defaultDatabase() {
        return "sysmaster";
    }

    @Override
    public String defaultUsername() {
        return "gbasedbt";
    }

    @Override
    public String defaultConnectionProps() {
        return DEFAULT_CONNECTION_PROPS.replace(
                "\"propName\":\"LOBCACHE\",\"propValue\":\"\"",
                "\"propName\":\"LOBCACHE\",\"propValue\":\"-1\"");
    }

    @Override
    public void setSessionCatalog(Connect connect, String catalogName) {
        if (connect == null) {
            return;
        }
        connect.setSessionCatalog(catalogName);
    }

    @Override
    public boolean supportsInstanceManager(Connect connect) {
        return connect != null && "gbasedbt".equalsIgnoreCase(connect.getUsername());
    }

    @Override
    public String installDirEnvName() {
        return "GBASEDBTDIR";
    }

    @Override
    public String adminOsUser(Connect connect) {
        return "gbasedbt";
    }

    @Override
    public String versionExpectation() {
        return "GBase8sV8.x";
    }

    @Override
    public boolean supportsHealthCheckTab(Connect connect) {
        return supportsInstanceManager(connect);
    }

    @Override
    public boolean supportsLogTab(Connect connect) {
        return supportsInstanceManager(connect);
    }

    @Override
    public boolean supportsConfigTab(Connect connect) {
        return supportsInstanceManager(connect);
    }

    @Override
    public boolean supportsStartStopTab(Connect connect) {
        return supportsInstanceManager(connect);
    }

    @Override
    public String instanceName(Connect connect) {
        if (connect == null) {
            return "";
        }
        String instanceName = InstanceTabCapability.extractInfoValue(connect.getInfo(), NAMED_SERVER_PROP);
        if (!instanceName.isEmpty()) {
            return instanceName;
        }
        String prop = connect.getPropByName(NAMED_SERVER_PROP);
        return prop == null ? "" : prop.trim();
    }

    @Override
    public String runtimeLogCommand(Connect connect) {
        return "onstat -m";
    }

    @Override
    public String installDirEnvName(Connect connect) {
        return installDirEnvName();
    }

    @Override
    public String versionExpectation(Connect connect) {
        return versionExpectation();
    }

    @Override
    public CheckTableModel buildCheckTable(Connect connect) throws Exception {
        List<CheckColumn> columns = List.of(
                new CheckColumn("entry", "instance.check.column.item", "巡检项", CheckColumnKind.TEXT, 200),
                new CheckColumn("cmd", "instance.check.column.cmd", "巡检命令", CheckColumnKind.TEXT, 100),
                new CheckColumn("healthValue", "instance.check.column.expected", "正常值", CheckColumnKind.TEXT, 300),
                new CheckColumn("currentValue", "instance.check.column.current", "当前值", CheckColumnKind.TEXT, 300),
                new CheckColumn("status", "instance.check.column.result", "巡检结论", CheckColumnKind.STATUS, 100)
        );
        String logCommand = runtimeLogCommand(connect);
        List<CheckRow> rows = loadHealthChecks(connect).stream().map(check -> {
            java.util.Map<String, String> values = new java.util.LinkedHashMap<>();
            java.util.Map<String, String> valueI18nKeys = new java.util.LinkedHashMap<>();
            values.put("entry", check.getEntry());
            values.put("cmd", check.getCmd());
            values.put("healthValue", check.getHealthValue());
            values.put("currentValue", check.getCurrentValue());
            values.put("status", check.getStatus());
            valueI18nKeys.put("entry", CHECK_ENTRY_I18N_KEYS.getOrDefault(check.getEntry(), ""));
            valueI18nKeys.put("healthValue", CHECK_EXPECTED_I18N_KEYS.getOrDefault(check.getHealthValue(), ""));
            valueI18nKeys.put("currentValue", CHECK_CURRENT_I18N_KEYS.getOrDefault(check.getCurrentValue(), ""));
            return new CheckRow(
                    values,
                    valueI18nKeys,
                    check.getCmd(),
                    check.getCmdOutput(),
                    logCommand != null && !logCommand.isBlank() && logCommand.equals(check.getCmd())
            );
        }).toList();
        return new CheckTableModel(columns, rows);
    }

    @Override
    public List<HealthCheck> loadHealthChecks(Connect connect) throws Exception {
        return InstanceHealthCheckUtil.loadInformixStyleHealthChecks(
                connect,
                connectionService,
                instanceAdminRepository,
                versionExpectation(connect),
                runtimeLogCommand(connect),
                -1,
                "onpsc -q"
        );
    }

    @Override
    public List<ConfigEntry> loadConfigEntries(Connect connect) throws Exception {
        return InstanceRuntimeUtil.loadInformixStyleConfigEntries(connect);
    }

    @Override
    public String loadRuntimeLog(Connect connect) throws Exception {
        return InstanceRuntimeUtil.loadInformixStyleRuntimeLog(connect);
    }

    @Override
    public boolean isInstanceOnline(Connect connect) throws Exception {
        return InstanceRuntimeUtil.isInformixStyleInstanceOnline(connect);
    }

    @Override
    public ConfigUpdateResult updateConfig(Connect connect, String paramName, String newValue) throws Exception {
        return InstanceMutationUtil.updateInformixStyleConfig(connect, installDirEnvName(connect), paramName, newValue);
    }

    @Override
    public void startInstance(Connect connect) throws Exception {
        InstanceMutationUtil.startInformixStyleInstance(connect);
    }

    @Override
    public void stopInstance(Connect connect) throws Exception {
        InstanceMutationUtil.stopInformixStyleInstance(connect);
    }

    @Override
    public void createOrAddSpace(Connect connect, SpaceMutationRequest request) throws Exception {
        InstanceMutationUtil.createOrAddInformixStyleSpace(connect, request);
    }

    @Override
    public void abortCreateOrAddSpace(Connect connect) throws Exception {
        InstanceMutationUtil.abortCreateOrAddInformixStyleSpace(connect);
    }

    @Override
    public void dropSpace(Connect connect, String spaceName, List<String> datafilePaths) throws Exception {
        InstanceMutationUtil.dropInformixStyleSpace(connect, spaceName, datafilePaths);
    }

    @Override
    public void dropDatafile(Connect connect, String spaceName, String datafilePath) throws Exception {
        InstanceMutationUtil.dropInformixStyleDatafile(connect, spaceName, datafilePath);
    }

    @Override
    public String namedServerPropertyName() {
        return NAMED_SERVER_PROP;
    }

    @Override
    public String testConnectionSql() {
        return "select first 1 tabid from systables";
    }

    @Override
    public String metadataTreeDragTableSelectSql(String qualifiedTable) {
        return "select rowid,* from " + stripOwnerForDragSql(qualifiedTable) + ";";
    }

    @Override
    public String metadataTreeDragTableSelectSql(Connect connect, String qualifiedTable) {
        String quoted = quoteMetadata(connect, qualifiedTable);
        return "select rowid,* from " + stripOwnerForDragSql(quoted) + ";";
    }

    @Override
    public String metadataTreeDragFragmentTableSelectSql(String qualifiedTable) {
        return "select ifx_row_id,* from " + stripOwnerForDragSql(qualifiedTable) + ";";
    }

    @Override
    public String metadataTreeDragFragmentTableSelectSql(Connect connect, String qualifiedTable) {
        String quoted = quoteMetadata(connect, qualifiedTable);
        return "select ifx_row_id,* from " + stripOwnerForDragSql(quoted) + ";";
    }

    @Override
    public String metadataTreeDragViewSelectSql(Connect connect, String qualifiedView) {
        return "select * from " + quoteMetadata(connect, qualifiedView) + ";";
    }

    @Override
    public String truncateTableSql(Connect connect, String tableName) {
        return "truncate table " + quoteMetadata(connect, tableName);
    }

    @Override
    public String gatherTableSql(Connect connect, String schemaName, String tableName) {
        return "update statistics for table "
                + quoteStatisticsIdentifier(connect, tableName);
    }

    @Override
    public String gatherTableHighSql(Connect connect, String schemaName, String tableName,
                                     String indexColumns) {
        return "update statistics high for table "
                + quoteStatisticsIdentifier(connect, tableName)
                + "(" + quoteStatisticsColumns(connect, indexColumns) + ")";
    }

    @Override
    public String gatherTableHighSql(Connect connect, String schemaName, String tableName,
                                     List<String> indexColumns) {
        StringBuilder quoted = new StringBuilder();
        if (indexColumns != null && isMysqlStatisticsMode(connect)) {
            for (String column : indexColumns) {
                if (column == null || column.isBlank()) {
                    continue;
                }
                if (quoted.length() > 0) {
                    quoted.append(',');
                }
                quoted.append(Gbase8sSqlModeDdlSupport.quoteIdentifier(
                        column.trim(), Gbase8sSqlModeDdlSupport.MODE_MYSQL));
            }
        } else if (indexColumns != null) {
            quoted.append(String.join(",", indexColumns));
        }
        return "update statistics high for table "
                + quoteStatisticsIdentifier(connect, tableName)
                + "(" + quoted + ")";
    }

    @Override
    public boolean statisticsNeedsIndexColumns(Connect connect) {
        return true;
    }

    private static String quoteStatisticsIdentifier(Connect connect, String identifier) {
        if (!isMysqlStatisticsMode(connect)
                || identifier == null || identifier.isBlank()) {
            return identifier;
        }
        return Gbase8sSqlModeDdlSupport.quoteQualifiedIdentifier(
                identifier, Gbase8sSqlModeDdlSupport.MODE_MYSQL);
    }

    private static String quoteStatisticsColumns(Connect connect, String indexColumns) {
        if (!isMysqlStatisticsMode(connect)
                || indexColumns == null || indexColumns.isBlank()) {
            return indexColumns;
        }
        StringBuilder quoted = new StringBuilder();
        for (String column : indexColumns.split(",")) {
            String trimmed = column.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (quoted.length() > 0) {
                quoted.append(',');
            }
            quoted.append(Gbase8sSqlModeDdlSupport.quoteIdentifier(
                    trimmed, Gbase8sSqlModeDdlSupport.MODE_MYSQL));
        }
        return quoted.toString();
    }

    private static boolean isMysqlStatisticsMode(Connect connect) {
        return connect != null
                && Gbase8sSqlModeDdlSupport.MODE_MYSQL.equalsIgnoreCase(
                        Gbase8sSqlModeDdlSupport.normalizeSqlMode(connect.getSqlmode()));
    }

    @Override
    public String dropObjectSql(Connect connect, String objectType, String objectName) {
        return "drop " + objectType + " " + quoteMetadata(connect, objectName);
    }

    @Override
    public List<String> dropObjectStatements(Connect connect, String objectType,
                                             String objectName) {
        String sql = dropObjectSql(connect, objectType, objectName);
        if ("package".equalsIgnoreCase(objectType) || "type".equalsIgnoreCase(objectType)) {
            return List.of(Gbase8sSqlexeRepository.SQLMODE_ORACLE, sql);
        }
        return sql == null || sql.isBlank() ? List.of() : List.of(sql);
    }

    @Override
    public String dropIndexSql(Connect connect, String indexName, String tableName) {
        return "drop index " + quoteMetadata(connect, indexName);
    }

    @Override
    public String dropTriggerSql(Connect connect, String triggerName, String tableName) {
        return "drop trigger " + quoteMetadata(connect, triggerName);
    }

    @Override
    public String renameObjectSql(Connect connect, String objectType,
                                  String oldName, String newName) {
        return "rename " + objectType + " " + quoteMetadata(connect, oldName) + " to " + newName;
    }

    @Override
    public String renameIndexSql(Connect connect, String indexName,
                                 String tableName, String newName) {
        return "rename index " + quoteMetadata(connect, indexName) + " to " + newName;
    }

    @Override
    public String alterTableLoggingSql(Connect connect, String tableName, boolean logging) {
        if (tableName == null || tableName.isBlank()) {
            return null;
        }
        return "alter table " + quoteMetadata(connect, tableName)
                + (logging ? " logging" : " nologging");
    }

    @Override
    public String toggleIndexSql(Connect connect, String indexName, boolean enabled) {
        return "set indexes " + quoteMetadata(connect, indexName)
                + (enabled ? " enabled" : " disabled");
    }

    @Override
    public String toggleTriggerSql(Connect connect, String triggerName, boolean enabled) {
        return "set triggers " + quoteMetadata(connect, triggerName)
                + (enabled ? " enabled" : " disabled");
    }

    private static String quoteMetadata(Connect connect, String name) {
        return SqlIdentifierUtil.quotePath(
                name, "GBASE 8S", connect == null ? "" : connect.getSqlmode());
    }

    @Override
    public ChangeDatabaseFailureKind classifyChangeDatabaseFailure(SQLException e) {
        int code = e.getErrorCode();
        if (code == -79716 || code == -79730) {
            return ChangeDatabaseFailureKind.DISCONNECTED;
        }
        if (code == -23197 || code == -349) {
            return ChangeDatabaseFailureKind.RETRY_WITH_NEW_CONNECTION;
        }
        return ChangeDatabaseFailureKind.OTHER;
    }

    @Override
    public String reconnectFallbackDatabaseName() {
        return "sysmaster";
    }

    private String stripOwnerForDragSql(String qualifiedTable) {
        if (qualifiedTable == null || qualifiedTable.isBlank()) {
            return qualifiedTable;
        }
        int dotIndex = qualifiedTable.indexOf('.');
        if (dotIndex < 0 || dotIndex >= qualifiedTable.length() - 1) {
            return qualifiedTable;
        }
        return qualifiedTable.substring(dotIndex + 1).trim();
    }

    private static final Set<String> SYS_DBS = Set.of(
            "sysmaster", "sysadmin", "sysutils", "syscdcv1", "sys",
            "gbasedbt", "sysuser", "syscdr", "sysha"
    );

    @Override
    public Set<String> systemDatabaseNames() {
        return SYS_DBS;
    }

    @Override
    public String buildBootstrapSql(CatalogNode database) {
        if (database == null || database.getName() == null || database.getName().isBlank()) {
            return "";
        }
        String name = database.getName().trim();
        String dbspace = database.getDbSpace() == null ? "" : database.getDbSpace().trim();
        String dbLog = database.getDbLog() == null ? "" : database.getDbLog().trim().toLowerCase(java.util.Locale.ROOT);
        String dbLocale = database.getDbLocale() == null ? "" : database.getDbLocale().trim();
        String dateStr = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date());
        StringBuilder sb = new StringBuilder();
        sb.append("-- ############################################################\n");
        sb.append("-- ### GBase Database DDL Export\n");
        sb.append("-- ### Database : ").append(name).append("\n");
        sb.append("-- ### Datetime : ").append(dateStr).append("\n");
        sb.append("-- ############################################################\n\n");
        if (!dbLocale.isEmpty()) {
            sb.append("-- DB_LOCALE=").append(dbLocale).append("\n");
        }
        sb.append("create database ").append(name);
        if (!dbspace.isEmpty()) {
            sb.append(" in ").append(dbspace);
        }
        if ("buffered".equals(dbLog)) {
            sb.append(" with buffered log");
        } else if ("unbuffered".equals(dbLog)) {
            sb.append(" with log");
        }
        sb.append(";\n\n");
        return sb.toString();
    }

    @Override
    public boolean isSystemDatabase(String databaseName) {
        if (databaseName == null) {
            return false;
        }
        switch (databaseName) {
            case "sysmaster":
            case "sysadmin":
            case "sysutils":
            case "syscdcv1":
            case "sys":
            case "gbasedbt":
            case "sysuser":
            case "syscdr":
            case "sysha":
                return true;
            default:
                return false;
        }
    }

    @Override
    public String populateConnectInfo(Connection connection, Connect connect) throws Exception {
        return Gbase8sSqlexeRepository.executeInGbaseModeEx(
                connection, () -> readConnectInfo(connection, connect));
    }

    private String readConnectInfo(Connection connection, Connect connect) throws Exception {
        String primaryInstance = "";
        ResultSet rs = null;
        String dbversion;
        if (connect.getUsername().equals("gbasedbt")) {
            rs = connection.createStatement().executeQuery("EXECUTE FUNCTION sysadmin:task('onstat','-V');");
            rs.next();
            dbversion = rs.getString(1).replace("GBase Database Server Version 12.10.FC4G1", "")
                    .replace(" Software Serial Number AAA#B000000", "")
                    .replace("\n", "");
            if (!dbversion.contains("GBase8s")) {
                DatabaseMetaData metaData = connection.getMetaData();
                String databaseProductVersion = metaData.getDatabaseProductVersion();
                dbversion = "GBase8sV" + databaseProductVersion + "_" + dbversion;
            }
            rs.close();
            rs = null;
        } else {
            dbversion = I18n.t("metadata.dbversion.no_permission",
                    "褰撳墠鐢ㄦ埛鏃犳潈闄愯幏鍙栫増鏈俊鎭紝璇蜂娇鐢╣basedbt鐢ㄦ埛杩炴帴鑾峰彇\n");
        }
        connect.setDbversion(dbversion);
        String info = "##########################################################################################\n";
        info += "Instance Boot Information\n";
        info += "##########################################################################################\n";
        rs = connection.createStatement().executeQuery("select trim(env_name),trim(env_value) from sysmaster:sysenv");

        while (rs.next()) {
            info += String.format("%-30s", rs.getString(1)) + rs.getString(2) + "\n";
            if (rs.getString(1).equals("DB_LOCALE")) {
                String configuredLocale = connect.getPropByName("DB_LOCALE");
                if (configuredLocale == null || configuredLocale.isBlank()) {
                    connect.setProps(modifyProps(connect, "DB_LOCALE",
                            rs.getString(2).toUpperCase(Locale.ROOT).trim()));
                }
            }
        }
        rs.close();
        info += "\n##########################################################################################\n";
        info += "System Information\n";
        info += "##########################################################################################\n";
        rs = connection.createStatement().executeQuery("SELECT * from sysmaster:sysmachineinfo ");
        rs.next();
        for (int i = 1; i <= 24; i++) {
            info += String.format("%-30s", rs.getMetaData().getColumnName(i).trim());
            info += (rs.getString(i)==null?"":rs.getString(i).trim()) + "\n";
        }
        rs.close();
        rs = null;

        if (!connect.getPropByName("GBASEDBTSERVER").isEmpty()) {
            rs = connection.createStatement().executeQuery("select dbservername from dual");
            if (rs.next()) {
                primaryInstance = rs.getString(1);
            }
        }
        if (rs != null) {
            rs.close();
        }
        connect.setInfo(info);
        return primaryInstance;
    }

    /**
     * GBase锛氬 DB_LOCALE 鍋氱紪鐮佹槧灏勶紝鍏跺畠灞炴€ц蛋閫氱敤閿€兼洿鏂般€?
     */
    @Override
    public String modifyProps(Connect connect, String propName, String propValue) {
        if (connect == null) {
            return null;
        }
        if (!"DB_LOCALE".equalsIgnoreCase(propName)) {
            return ConnectionSupport.super.modifyProps(connect, propName, propValue);
        }
        if (propValue == null || propValue.trim().isEmpty()) {
            return connect.getProps();
        }
        String normalized = normalizeConnectionPropertyValue(propName, propValue);
        String current = connect.getPropByName("DB_LOCALE");
        if (current != null && normalizeConnectionPropertyValue(
                propName, current).equalsIgnoreCase(normalized)) {
            return connect.getProps();
        }
        return ConnectionSupport.super.modifyProps(connect, propName, normalized);
    }

    @Override
    public String normalizeConnectionPropertyValue(String propName, String propValue) {
        if (!"DB_LOCALE".equalsIgnoreCase(propName) || propValue == null) {
            return ConnectionSupport.super.normalizeConnectionPropertyValue(propName, propValue);
        }
        return propValue.trim()
                .replaceAll("(?i)UTF-?8", "57372")
                .replaceAll("(?i)GB18030(?:-2000)?", "5488");
    }

    @Override
    public boolean reconnectWhenConnectionPropertyChanges(String propName) {
        return "DB_LOCALE".equalsIgnoreCase(propName);
    }

    @Override
    public List<TooltipFieldDef> tooltipFields(MetadataObjectType type) {
        if (type == MetadataObjectType.TABLE) {
            List<TooltipFieldDef> fields = new java.util.ArrayList<>(DatabasePlatform.super.tooltipFields(type));
            fields.add(new TooltipFieldDef("COMMENT", "tableComm"));
            return fields;
        }
        return DatabasePlatform.super.tooltipFields(type);
    }

    public MetadataRepository metadata() {
        return metadataRepository;
    }

    @Override
    public List<String> getColumnTypes() {
        return List.of(
                "TINYINT", "SMALLINT", "MEDIUMINT", "INTEGER", "BIGINT", "BIGINT UNSIGNED", "INT8", "SERIAL", "SERIAL8", "BIGSERIAL",
                "DECIMAL", "NUMERIC", "SMALLFLOAT", "FLOAT", "MONEY",
                "CHAR", "VARCHAR", "VARCHAR2", "LVARCHAR", "NCHAR", "NVARCHAR", "NVARCHAR2",
                "DATE", "DATETIME", "TIME", "DATETIME YEAR TO SECOND", "DATETIME YEAR TO FRACTION(5)", "TIMESTAMP", "INTERVAL",
                "RAW", "TEXT", "BYTE", "BLOB", "CLOB", "CLOB2",
                "BOOLEAN", "JSON", "BSON", "BIT", "LONGTEXT"
        );
    }




    @Override
    public List<String> dropObjectStatements(String objectType, String objectName) {
        if ("package".equalsIgnoreCase(objectType) || "type".equalsIgnoreCase(objectType)) {
            return List.of(Gbase8sSqlexeRepository.SQLMODE_ORACLE,
                    dropObjectSql(objectType, objectName));
        }
        return DatabasePlatform.super.dropObjectStatements(objectType, objectName);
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
        return new Gbase8sSqlParser();
    }
}

