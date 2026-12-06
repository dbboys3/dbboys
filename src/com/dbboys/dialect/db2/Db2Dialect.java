package com.dbboys.dialect.db2;

import com.dbboys.infra.util.SqlIdentifierUtil;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionAddressType;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.model.Connect;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.Locale;

/**
 * IBM Db2 (LUW) platform adapter. Connection + metadata + SQL execution only;
 * instance management (install/start/stop) is intentionally not implemented.
 */
public final class Db2Dialect implements DatabasePlatform, ConnectionSupport {
    private static final String DB_TYPE = "DB2";
    private static final String DRIVER_CLASS = "com.ibm.db2.jcc.DB2Driver";
    private static final String DEFAULT_DRIVER = "jcc-11.5.9.0.jar";

    private final Db2MetadataRepository metadataRepository = new Db2MetadataRepository();
    private final SqlexeRepository sqlexeRepository = new Db2SqlexeRepository(metadataRepository);
    private final DdlRepository ddlRepository = new Db2DdlRepository();
    private final InstanceAdminRepository instanceAdminRepository = new Db2InstanceAdminRepository();

    @Override
    public String getDbType() { return DB_TYPE; }

    @Override
    public IconInfo iconInfo() {
        return new IconInfo(IconPaths.DB2_LOGO, IconPaths.DB2_LOGO_SCALE,
                IconPaths.DB2_LOGO_SCALE, "#0F62FE");
    }

    @Override
    public ConnectionSupport connection() { return this; }

    @Override
    public ConnectionParams getConnectionParams(Connect connect) throws Exception {
        // 与 Oracle/Dameng 一致：默认会话模式 = 用户名（DB2 目录中模式名为大写）。
        // SQL 页签选中连接后靠 sessionCatalog 在模式下拉框中自动选中默认项。
        if (connect.getSessionCatalog() == null || connect.getSessionCatalog().isBlank()) {
            String username = connect.getUsername();
            if (username != null && !username.isBlank()) {
                connect.setSessionCatalog(username.trim().toUpperCase(Locale.ROOT));
            }
        }
        String database = connect.getCatalog();
        if (database == null || database.isBlank()) {
            database = defaultDatabase();
        }
        String host = connect.getIp() == null || connect.getIp().isBlank() ? "127.0.0.1" : connect.getIp().trim();
        String port = connect.getPort() == null || connect.getPort().isBlank() ? defaultPort() : connect.getPort().trim();
        String url = "jdbc:db2://" + host + ":" + port + "/" + database;
        String driver = connect.getDriver() == null || connect.getDriver().isBlank()
                ? DEFAULT_DRIVER : connect.getDriver().trim();
        String jarFilePath = "file:extlib/" + DB_TYPE + "/" + driver;
        return new ConnectionParams(url, DRIVER_CLASS, jarFilePath);
    }

    @Override
    public void sessionInit(Connection conn, Connect connect) throws Exception {
        String sessionCatalog = getSessionCatalog(connect);
        if (sessionCatalog != null && !sessionCatalog.isBlank()) {
            metadataRepository.setDatabase(conn, sessionCatalog);
            connect.setSessionCatalog(sessionCatalog);
        }
    }

    /** 会话目标是模式（默认与用户名相同）；绝不写 catalog——catalog 是 JDBC URL 里的库名。 */
    @Override
    public String getSessionCatalog(Connect connect) {
        if (connect == null) {
            return "";
        }
        String sessionCatalog = connect.getSessionCatalog();
        if (sessionCatalog != null && !sessionCatalog.isBlank()) {
            return sessionCatalog;
        }
        String username = connect.getUsername();
        return username == null ? "" : username;
    }

    /** 只写 sessionCatalog（模式）；默认实现会连 catalog 一起改，导致把模式名当库名拼连接地址。 */
    @Override
    public void setSessionCatalog(Connect connect, String catalogName) {
        if (connect == null) {
            return;
        }
        connect.setSessionCatalog(catalogName);
    }

    @Override
    public boolean supportsSessionInit() { return true; }

    @Override
    public String defaultPort() { return "50000"; }

    @Override
    public String defaultDatabase() { return "sample"; }

    @Override
    public boolean requiresDatabaseName() { return true; }

    @Override
    public String defaultUsername() { return "db2inst1"; }

    @Override
    public String defaultConnectionProps() { return "[]"; }

    @Override
    public String testConnectionSql() { return "SELECT 1 FROM SYSIBM.SYSDUMMY1"; }

    @Override
    public ChangeDatabaseFailureKind classifyChangeDatabaseFailure(SQLException e) {
        if (e == null) {
            return ChangeDatabaseFailureKind.OTHER;
        }
        String state = e.getSQLState();
        if (state != null && state.startsWith("08")) {
            return ChangeDatabaseFailureKind.DISCONNECTED;
        }
        if (Db2MetadataRepository.RECONNECT_REQUIRED_STATE.equals(state)) {
            return ChangeDatabaseFailureKind.RETRY_WITH_NEW_CONNECTION;
        }
        return ChangeDatabaseFailureKind.OTHER;
    }

    // ==================================================================
    // DatabasePlatform
    // ==================================================================

    /** Db2 connections bind to one database; the tree's first level lists schemas. */
    @Override
    public CatalogModel catalogModel() { return CatalogModel.SCHEMA; }

    @Override
    public String getDatabaseFolderI18nKey() {
        return "metadata.folder.schemas";
    }

    @Override
    public String getDatabaseFolderDefaultText() {
        return "模式";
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
    public boolean supportsPackages() { return false; }

    @Override
    public boolean supportsSynonymsFolder() { return true; }

    @Override
    public boolean supportsSequencesFolder() { return true; }

    @Override
    public boolean supportsFunctionsFolder() { return true; }

    @Override
    public boolean supportsProceduresFolder() { return true; }

    @Override
    public boolean supportsSystemTablesFolder() { return false; }

    /** 同 Oracle/Dameng：两层模型的节点是会话级模式，不能持久化为连接的"默认数据库"。 */
    @Override
    public boolean supportsSetDefaultDatabase() { return false; }

    @Override
    public boolean supportsEditableAutoIncrement() { return true; }

    @Override
    public String autoIncrementClause() { return "GENERATED BY DEFAULT AS IDENTITY"; }

    @Override
    public boolean createSchemaWithPassword() { return false; }

    @Override
    public boolean canCreateDatabase() { return false; }

    /** DB2 两层树的一级节点是模式，删除时由 {@link #dropObjectSql} 生成 DROP SCHEMA。 */
    @Override
    public boolean canDropDatabase() { return true; }

    private static final Set<String> INTERNAL_SCHEMA_NAMES = Set.of("NULLID", "SQLJ");

    @Override
    public boolean isSystemDatabase(String databaseName) {
        if (databaseName == null || databaseName.isBlank()) {
            return false;
        }
        String schema = databaseName.trim().toUpperCase(Locale.ROOT);
        return schema.startsWith("SYS") || INTERNAL_SCHEMA_NAMES.contains(schema);
    }

    @Override
    public boolean supportsCreateDatabaseStorageSpace() { return false; }

    @Override
    public boolean supportsCreateDatabaseCharset() { return false; }

    @Override
    public String createDatabaseSql(String databaseName, String charsetOption, String storageSpace) {
        return null;
    }

    @Override
    public boolean supportsTableTypeModification() { return false; }

    @Override
    public String metadataTooltipCatalogLabel() { return "SCHEMA"; }

    @Override
    public List<TooltipFieldDef> tooltipFields(MetadataObjectType type) {
        if (type == null) {
            return List.of();
        }
        return switch (type) {
            case DATABASE -> List.of(
                    new TooltipFieldDef("DATABASE", "name"),
                    new TooltipFieldDef("OWNER", "dbOwner"),
                    new TooltipFieldDef("SIZE", "dbSize"),
                    new TooltipFieldDef("CREATED", "dbCreated")
            );
            case SYS_TABLE, TABLE -> List.of(
                    new TooltipFieldDef("SCHEMA", "tableCatalog"),
                    new TooltipFieldDef("TABLENAME", "name"),
                    new TooltipFieldDef("CREATED", "createTime"),
                    new TooltipFieldDef("NROWS", "nrows"),
                    new TooltipFieldDef("TOTALSIZE", "totalsize"),
                    new TooltipFieldDef("COMMENT", "tableComm")
            );
            case VIEW -> List.of(
                    new TooltipFieldDef("SCHEMA", "dbname"),
                    new TooltipFieldDef("VIEWNAME", "name"),
                    new TooltipFieldDef("OWNER", "owner"),
                    new TooltipFieldDef("CREATED", "createTime")
            );
            case INDEX -> List.of(
                    new TooltipFieldDef("SCHEMA", "database"),
                    new TooltipFieldDef("INDEXNAME", "name"),
                    new TooltipFieldDef("TABLENAME", "tabname"),
                    new TooltipFieldDef("COLS", "cols"),
                    new TooltipFieldDef("IDXTYPE", "idxtype")
            );
            case SEQUENCE -> List.of(
                    new TooltipFieldDef("SCHEMA", "database"),
                    new TooltipFieldDef("SEQNAME", "name"),
                    new TooltipFieldDef("MINVALUE", "minValue"),
                    new TooltipFieldDef("MAXVALUE", "maxValue"),
                    new TooltipFieldDef("INCVALUE", "incValue"),
                    new TooltipFieldDef("CACHE", "cache"),
                    new TooltipFieldDef("NEXTVAL", "nextVal")
            );
            case SYNONYM -> List.of(
                    new TooltipFieldDef("SCHEMA", "database"),
                    new TooltipFieldDef("SYNNAME", "name"),
                    new TooltipFieldDef("BASEOBJECT", "synonymType"),
                    new TooltipFieldDef("CREATED", "created")
            );
            case TRIGGER -> List.of(
                    new TooltipFieldDef("SCHEMA", "database"),
                    new TooltipFieldDef("TABNAME", "tableName"),
                    new TooltipFieldDef("TRINAME", "name"),
                    new TooltipFieldDef("TRITYPE", "triggerType")
            );
            case FUNCTION -> List.of(
                    new TooltipFieldDef("SCHEMA", "database"),
                    new TooltipFieldDef("OWNER", "owner"),
                    new TooltipFieldDef("FUNCNAME", "name")
            );
            case PROCEDURE -> List.of(
                    new TooltipFieldDef("SCHEMA", "database"),
                    new TooltipFieldDef("OWNER", "owner"),
                    new TooltipFieldDef("PROCNAME", "name")
            );
            default -> DatabasePlatform.super.tooltipFields(type);
        };
    }

    @Override
    public String metadataTreeDragTableSelectSql(String qualifiedTable) {
        return DatabasePlatform.defaultMetadataTreeDragStarFromSql(
                SqlIdentifierUtil.quotePath(qualifiedTable, getDbType(), ""));
    }

    @Override
    public String metadataTreeDragFragmentTableSelectSql(String qualifiedTable) {
        return metadataTreeDragTableSelectSql(qualifiedTable);
    }

    @Override
    public String metadataTreeDragViewSelectSql(String qualifiedView) {
        return metadataTreeDragTableSelectSql(qualifiedView);
    }

    /** DB2 模式是独立对象（非用户=模式模型）；不支持重命名模式。 */
    @Override
    public String schemaNodeObjectType() { return "schema"; }

    @Override
    public boolean supportsRenameDatabaseNode() { return false; }

    @Override
    public boolean deleteSchemaWithObjects() { return true; }

    @Override
    public String schemaDeletionSessionCatalog(Connect connect, String schemaName) {
        String sessionUser = connect == null ? "" : connect.getUsername();
        if (sessionUser != null && !sessionUser.isBlank()
                && (schemaName == null || !sessionUser.equalsIgnoreCase(schemaName.trim()))) {
            return sessionUser;
        }
        return "SYSIBM";
    }

    /** DB2 不支持重命名模式。 */
    @Override
    public String renameObjectSql(String objectType, String oldName, String newName) {
        if ("schema".equalsIgnoreCase(objectType)) {
            return null;
        }
        return "RENAME " + objectType.toUpperCase(Locale.ROOT) + " "
                + SqlIdentifierUtil.quotePath(oldName, getDbType(), "")
                + " TO " + newName;
    }

    @Override
    public String dropObjectSql(String objectType, String objectName) {
        if ("schema".equalsIgnoreCase(objectType)) {
            // DB2 原生 DROP SCHEMA ... RESTRICT 要求模式为空；ADMIN_DROP_SCHEMA 可删除模式内的全部对象。
            String schemaName = objectName == null ? "" : objectName.trim().replace("'", "''");
            String errorTable = "DBBOYS_DROP_" + Long.toUnsignedString(System.nanoTime(), 36)
                    .toUpperCase(Locale.ROOT);
            return "BEGIN\n"
                    + "DECLARE v_err_schema VARCHAR(128);\n"
                    + "DECLARE v_err_table VARCHAR(128);\n"
                    + "SET v_err_schema = SESSION_USER;\n"
                    + "SET v_err_table = '" + errorTable + "';\n"
                    + "CALL SYSPROC.ADMIN_DROP_SCHEMA('" + schemaName + "', NULL, v_err_schema, v_err_table);\n"
                    + "IF v_err_schema IS NOT NULL OR v_err_table IS NOT NULL THEN\n"
                    + "  SIGNAL SQLSTATE '75000' SET MESSAGE_TEXT = 'ADMIN_DROP_SCHEMA failed; check the generated error table';\n"
                    + "END IF;\n"
                    + "END";
        }
        return "DROP " + objectType.toUpperCase(Locale.ROOT) + " "
                + SqlIdentifierUtil.quotePath(objectName, getDbType(), "");
    }

    @Override
    public String truncateTableSql(String tableName) {
        return "TRUNCATE TABLE "
                + SqlIdentifierUtil.quotePath(tableName, getDbType(), "") + " IMMEDIATE";
    }

    @Override
    public String renameTableSql(String oldName, String newName) {
        return "RENAME TABLE " + SqlIdentifierUtil.quotePath(oldName, getDbType(), "")
                + " TO " + newName;
    }

    @Override
    public String renameColumnSql(String tableName, String oldName, String newName) {
        return "ALTER TABLE " + tableName + " RENAME COLUMN " + oldName + " TO " + newName;
    }

    @Override
    public String dropColumnSql(String tableName, String columnName) {
        return "ALTER TABLE " + tableName + " DROP COLUMN " + columnName;
    }

    @Override
    public String addColumnsSql(String tableName, List<String> columnDefs) {
        if (columnDefs == null || columnDefs.isEmpty()) {
            return "";
        }
        StringBuilder sql = new StringBuilder("ALTER TABLE ").append(tableName);
        for (String def : columnDefs) {
            sql.append(" ADD COLUMN ").append(def);
        }
        return sql.toString();
    }

    @Override
    public String dropColumnsSql(String tableName, List<String> columnNames) {
        if (columnNames == null || columnNames.isEmpty()) {
            return "";
        }
        StringBuilder sql = new StringBuilder("ALTER TABLE ").append(tableName);
        for (String col : columnNames) {
            sql.append(" DROP COLUMN ").append(col);
        }
        return sql.toString();
    }

    @Override
    public String modifyColumnsSql(String tableName, List<String> columnDefs) {
        if (columnDefs == null || columnDefs.isEmpty()) {
            return "";
        }
        StringBuilder sql = new StringBuilder("ALTER TABLE ").append(tableName);
        for (String def : columnDefs) {
            sql.append(" ALTER COLUMN ").append(def);
        }
        return sql.toString();
    }

    @Override
    public String toggleIndexSql(String indexName, boolean enabled) { return null; }

    @Override
    public String toggleTriggerSql(String triggerName, boolean enabled) { return null; }

    @Override
    public String gatherSchemaSql(String schemaName) {
        if (schemaName == null || schemaName.isBlank()) {
            return "CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE SYSIBM.SYSTABLES')";
        }
        // RUNSTATS 没有 ON SCHEMA 语法，且 JDBC 下必须经 ADMIN_CMD 调用：
        // 用复合块遍历模式下所有表，逐表收集统计信息
        String schema = schemaName.replace("'", "''");
        return "BEGIN\n"
                + "FOR t AS SELECT TABNAME FROM SYSCAT.TABLES WHERE TABSCHEMA = '" + schema + "' AND TYPE IN ('T','S','N','H','U')\n"
                + "DO\n"
                + "  CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE \"" + schema + "\".\"' || t.TABNAME || '\" AND INDEXES ALL');\n"
                + "END FOR;\n"
                + "END";
    }

    @Override
    public String gatherTableFolderSql(String schemaName) {
        return gatherSchemaSql(schemaName);
    }

    @Override
    public String gatherTableSql(String schemaName, String tableName) {
        return "CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE " + quoteQualified(schemaName, tableName) + "')";
    }

    @Override
    public String gatherTableHighSql(String schemaName, String tableName, String indexColumns) {
        return "CALL SYSPROC.ADMIN_CMD('RUNSTATS ON TABLE " + quoteQualified(schemaName, tableName) + " WITH DISTRIBUTION AND INDEXES ALL')";
    }

    private static String quoteQualified(String schemaName, String tableName) {
        String object = tableName == null ? "" : tableName.trim();
        String qualified = object.contains(".") || schemaName == null || schemaName.isBlank()
                ? object
                : schemaName.trim() + "." + object;
        // 限定名按段加双引号："S"."T"，不能整体加（"S.T" 会被当成单个标识符）
        StringBuilder sb = new StringBuilder();
        for (String part : qualified.split("\\.")) {
            if (sb.length() > 0) {
                sb.append('.');
            }
            sb.append(quoteDouble(part));
        }
        return sb.toString();
    }

    private static String quoteDouble(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    @Override
    public String gatherProcedureFolderSql(String schemaName) {
        return "SELECT 1 FROM SYSIBM.SYSDUMMY1";
    }

    @Override
    public String gatherProcedureSql(String schemaName, String procedureName) {
        return "SELECT 1 FROM SYSIBM.SYSDUMMY1";
    }

    @Override
    public List<String> getColumnTypes() {
        return List.of(
                "SMALLINT", "INTEGER", "BIGINT",
                "DECIMAL", "NUMERIC", "REAL", "DOUBLE", "DECFLOAT",
                "CHAR", "VARCHAR", "LONG VARCHAR", "CLOB",
                "GRAPHIC", "VARGRAPHIC", "DBCLOB",
                "BINARY", "VARBINARY", "BLOB",
                "DATE", "TIME", "TIMESTAMP",
                "BOOLEAN", "XML"
        );
    }

    @Override
    public MetadataRepository metadata() { return metadataRepository; }

    @Override
    public SqlexeRepository sql() { return sqlexeRepository; }

    @Override
    public DdlRepository ddl() { return ddlRepository; }

    @Override
    public InstanceAdminRepository admin() { return instanceAdminRepository; }

    @Override
    public SqlParser parser() { return new Db2SqlParser(); }
}
