package com.dbboys.core;

import com.dbboys.model.CatalogNode;
import com.dbboys.model.Connect;
import com.dbboys.infra.util.SqlIdentifierUtil;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 一种数据库类型的完整平台适配器：与 {@link com.dbboys.model.Connect#getDbtype()} 一一对应，
 * 内含建连、会话初始化、元数据访问、SQL 执行、DDL 导出、实例管理等能力。
 */
public interface DatabasePlatform {

    /** 各能力的通用默认值集合；方言通过覆写 {@link #capabilities()} 声明自己的全集。 */
    java.util.Set<PlatformCapability> DEFAULT_CAPABILITIES = java.util.Set.of(
            PlatformCapability.SUPPORTS_SYSTEM_TABLES_FOLDER,
            PlatformCapability.SUPPORTS_SEQUENCES_FOLDER,
            PlatformCapability.SUPPORTS_SYNONYMS_FOLDER,
            PlatformCapability.SUPPORTS_FUNCTIONS_FOLDER,
            PlatformCapability.SUPPORTS_PROCEDURES_FOLDER,
            PlatformCapability.SUPPORTS_DATABASE_IMPORT,
            PlatformCapability.SUPPORTS_DATABASE_EXPORT,
            PlatformCapability.CREATE_SCHEMA_WITH_PASSWORD,
            PlatformCapability.CAN_CREATE_DATABASE,
            PlatformCapability.SUPPORTS_CREATE_DATABASE_STORAGE_SPACE,
            PlatformCapability.SUPPORTS_CREATE_DATABASE_CHARSET,
            PlatformCapability.SUPPORTS_TABLE_TYPE_MODIFICATION,
            PlatformCapability.SUPPORTS_SET_DEFAULT_DATABASE,
            PlatformCapability.SUPPORTS_RENAME_DATABASE_NODE,
            PlatformCapability.SUPPORTS_SCHEMA_IMPORT_SCRIPT,
            PlatformCapability.SUPPORTS_SCHEMA_EXPORT,
            PlatformCapability.CAN_DROP_DATABASE,
            PlatformCapability.SHOW_METADATA_DESCRIPTIONS,
            PlatformCapability.SHOW_METADATA_WARNINGS,
            PlatformCapability.SHOW_METADATA_TOOLTIPS);

    /** 平台声明的能力全集。 */
    default java.util.Set<PlatformCapability> capabilities() {
        return DEFAULT_CAPABILITIES;
    }

    /** 能力判断：对象树渲染、菜单构建等按此方法读取。 */
    default boolean has(PlatformCapability capability) {
        return capabilities().contains(capability);
    }

    String getDbType();

    ConnectionSupport connection();

    default String populateConnectInfo(Connection connection, Connect connect) throws Exception {
        if (connection == null || connect == null) {
            return "";
        }
        DatabaseMetaData metaData = connection.getMetaData();
        String product = metaData.getDatabaseProductName();
        String version = metaData.getDatabaseProductVersion();
        connect.setDbversion((product != null ? product : "") + " " + (version != null ? version : ""));
        connect.setInfo("");
        return "";
    }

    default boolean isSystemDatabase(String databaseName) {
        if (databaseName == null || databaseName.isBlank()) {
            return false;
        }
        return systemDatabaseNames().contains(databaseName.trim().toLowerCase(java.util.Locale.ROOT));
    }

    default boolean isSystemSchema(String schemaName) {
        return isSystemDatabase(schemaName);
    }
















    /** SQL fragment appended to a column when auto-increment is toggled on. */
    default String autoIncrementClause() {
        return "AUTO_INCREMENT";
    }

    default List<String> getColumnTypes() {
        return List.of();
    }

    default String getDatabaseFolderI18nKey() {
        return "metadata.folder.databases";
    }

    default String getDatabaseFolderDefaultText() {
        return "数据库";
    }

    record IconInfo(String path, double scaleX, double scaleY, String color, boolean raster) {
        public IconInfo(String path, double scaleX, double scaleY) {
            this(path, scaleX, scaleY, "#64748B", false);
        }

        public IconInfo(String path, double scaleX, double scaleY, String color) {
            this(path, scaleX, scaleY, color, false);
        }
    }

    default IconInfo iconInfo() {
        return null;
    }

    /**
     * 目录模型：一层节点的语义。
     * DATABASE        —— 多库、无模式（gbase8s/informix/mysql）：一层是库，两层树
     * SCHEMA          —— 单库、多模式（oracle/dameng）：一层是模式，两层树
     * DATABASE_SCHEMA —— 多库+多模式（postgresql）：一层是库，库下挂模式，三层树
     */
    enum CatalogModel {
        DATABASE,
        SCHEMA,
        DATABASE_SCHEMA
    }

    default CatalogModel catalogModel() {
        return CatalogModel.DATABASE;
    }

    /**
     * Platform-owned default schema used when a feature needs an initial schema
     * choice. Null means the platform has no static default and should rely on
     * the current user/session.
     */
    default String defaultSchemaName() {
        return null;
    }

    /**
     * 三层目录模型：库-模式-表（如 PostgreSQL 实例有多个库，库下再挂模式）。
     * 为 true 时，树在库节点下先加载一层模式节点（Schema.parentDb 记录所属库），
     * 模式节点下才挂对象文件夹。由 {@link #catalogModel()} 派生。
     */
    default boolean usesCatalogSchemaLevel() {
        return catalogModel() == CatalogModel.DATABASE_SCHEMA;
    }



    /** 无密码建模式的 SQL（{ PlatformCapability#CREATE_SCHEMA_WITH_PASSWORD} 为 false 的方言使用）。 */
    default String createSchemaSql(String schemaName) {
        return "CREATE SCHEMA " + schemaName;
    }

    /** 模式文件夹是否提供新建模式入口；与能否新建数据库相互独立。 */
    default boolean canCreateSchema() {
        return catalogModel() != CatalogModel.DATABASE;
    }


    default String getCreateDatabaseMenuI18nKey() {
        return "metadata.menu.create_database";
    }

    default String getCreateDatabaseMenuDefaultText() {
        return "新建数据库";
    }

    default String getImportDdlDataMenuI18nKey() {
        return "metadata.menu.import_ddl_data";
    }

    default String getImportDdlDataMenuDefaultText() {
        return "导入数据库";
    }

    default String getExportDdlDataMenuI18nKey() {
        return "metadata.menu.export_ddl_data";
    }

    default String getExportDdlDataMenuDefaultText() {
        return "导出数据库";
    }

    default String getExportNoticeI18nKey() {
        return "metadata.export.ddl_data.notice.completed";
    }

    default String getExportNoticeDefaultText() {
        return "数据库已导出到：%s";
    }

    default String getExportTaskNameI18nKey() {
        return "metadata.export.ddl_data.task_name";
    }

    default String getExportTaskNameDefaultText() {
        return "导出数据库\"%s\"";
    }

    default String buildBootstrapSql(CatalogNode database) {
        return "";
    }

    /** SQL required at the start of an exported DDL file to select the target schema. */
    default String buildExportSchemaSessionSql(CatalogNode database) {
        return "";
    }

    default List<String> createDatabaseCharsetOptions() {
        return List.of(
                "ZH_CN.UTF8(推荐)",
                "ZH_CN.GB18030-2000(兼容GBK)",
                "EN_US.819(ISO8859-1)"
        );
    }

    default String defaultCreateDatabaseCharsetOption() {
        List<String> options = createDatabaseCharsetOptions();
        return options.isEmpty() ? "" : options.get(0);
    }




    /** 建库兼容模式选项（仅 { PlatformCapability#SUPPORTS_CREATE_DATABASE_COMPAT_MODE} 为 true 时有意义）。 */
    default List<String> createDatabaseCompatModeOptions() {
        return List.of();
    }

    default String defaultCreateDatabaseCompatModeOption() {
        List<String> options = createDatabaseCompatModeOptions();
        return options.isEmpty() ? "" : options.get(0);
    }

    default String createDatabaseSql(String databaseName, String charsetOption, String storageSpace) {
        String name = databaseName == null ? "" : databaseName.trim();
        String dbspace = storageSpace == null ? "" : storageSpace.replaceAll("\\([^()]*\\)", "").trim();
        StringBuilder sql = new StringBuilder("create database ").append(name);
        if (!dbspace.isEmpty()) {
            sql.append(" in ").append(dbspace);
        }
        sql.append(" with log");
        return sql.toString();
    }

    /** 带兼容模式的建库 SQL；默认忽略兼容模式，委托三参版本（不支持兼容模式的平台行为不变）。 */
    default String createDatabaseSql(String databaseName, String charsetOption, String storageSpace, String compatMode) {
        return createDatabaseSql(databaseName, charsetOption, storageSpace);
    }

    default String getSystemTableFolderI18nKey() {
        return "metadata.folder.system_table_view";
    }

    default String getSystemTableFolderDefaultText() {
        return "系统表/视图";
    }

    default String getUserMetadataDatabaseName(Connect connect) {
        return "sysuser";
    }






    /**
     * @param tableName table identifier for DDL (often schema-qualified)
     * @param logging   {@code true} → {@code LOGGING}, {@code false} → {@code NOLOGGING}
     */
    default String alterTableLoggingSql(String tableName, boolean logging) {
        return null;
    }

    default String alterTableLoggingSql(Connect connect, String tableName, boolean logging) {
        return alterTableLoggingSql(tableName, logging);
    }

    /** Quotes an identifier originating from metadata using this platform's rules. */
    default String metadataIdentifier(String identifier) {
        return SqlIdentifierUtil.quotePath(identifier, getDbType(), "");
    }

    default String renameObjectSql(String objectType, String oldName, String newName) {
        return "rename " + objectType + " " + metadataIdentifier(oldName) + " to " + newName;
    }

    default String renameObjectSql(Connect connect, String objectType,
                                   String oldName, String newName) {
        return renameObjectSql(objectType, oldName, newName);
    }

    /**
     * 重命名/删除模式节点时使用的对象类型。
     * Oracle/Dameng 的用户=模式模型用 {@code "user"}；模式是独立对象的方言
     * （PostgreSQL/SQL Server/DB2）返回 {@code "schema"}。
     */
    default String schemaNodeObjectType() {
        return "user";
    }





    /** 删除模式时用于建立连接的会话模式，避免删除任务自身依赖目标模式。 */
    default String schemaDeletionSessionCatalog(Connect connect, String schemaName) {
        return connect == null ? "" : connect.getSessionCatalog();
    }

    default String renameIndexSql(String indexName, String tableName, String newName) {
        return renameObjectSql("index", indexName, newName);
    }

    default String renameIndexSql(Connect connect, String indexName,
                                  String tableName, String newName) {
        return renameIndexSql(indexName, tableName, newName);
    }

    default String dropObjectSql(String objectType, String objectName) {
        return "drop " + objectType + " " + metadataIdentifier(objectName);
    }

    default String dropObjectSql(Connect connect, String objectType, String objectName) {
        return dropObjectSql(objectType, objectName);
    }

    /**
     * 删除对象时需要顺序执行的完整语句。多数方言只有一条 DROP；
     * GBase 8S 的包/类型还需要先切换会话 SQLMODE。
     */
    default List<String> dropObjectStatements(String objectType, String objectName) {
        String sql = dropObjectSql(objectType, objectName);
        return sql == null || sql.isBlank() ? List.of() : List.of(sql);
    }

    default List<String> dropObjectStatements(Connect connect, String objectType, String objectName) {
        return dropObjectStatements(objectType, objectName);
    }

    default String createUserSql(String userName, String password) {
        return "create user " + userName + " with password '" + escapeSqlString(password) + "'";
    }

    default String resetUserPasswordSql(String userName, String password) {
        return "alter user " + userName + " modify password '" + escapeSqlString(password) + "'";
    }

    default String dropIndexSql(String indexName, String tableName) {
        return dropObjectSql("index", indexName);
    }

    default String dropIndexSql(Connect connect, String indexName, String tableName) {
        return dropIndexSql(indexName, tableName);
    }

    default String truncateTableSql(String tableName) {
        return "truncate table " + metadataIdentifier(tableName);
    }

    default String truncateTableSql(Connect connect, String tableName) {
        return truncateTableSql(tableName);
    }

    /**
     * SQL inserted when dragging a non-fragment table from the metadata tree into the SQL editor.
     *
     * @param qualifiedTable identifier as used in FROM (e.g. {@code owner.table} or {@code table})
     */
    default String metadataTreeDragTableSelectSql(String qualifiedTable) {
        return defaultMetadataTreeDragTableSelectSql(metadataIdentifier(qualifiedTable));
    }

    default String metadataTreeDragTableSelectSql(Connect connect, String qualifiedTable) {
        return metadataTreeDragTableSelectSql(qualifiedTable);
    }

    static String defaultMetadataTreeDragTableSelectSql(String qualifiedTable) {
        return "select rowid,* from " + qualifiedTable + ";";
    }

    /**
     * SQL inserted when dragging a fragment table from the metadata tree into the SQL editor.
     */
    default String metadataTreeDragFragmentTableSelectSql(String qualifiedTable) {
        return defaultMetadataTreeDragStarFromSql(metadataIdentifier(qualifiedTable));
    }

    default String metadataTreeDragFragmentTableSelectSql(Connect connect, String qualifiedTable) {
        return metadataTreeDragFragmentTableSelectSql(qualifiedTable);
    }

    /**
     * SQL inserted when dragging a view from the metadata tree into the SQL editor.
     */
    default String metadataTreeDragViewSelectSql(String qualifiedView) {
        return defaultMetadataTreeDragStarFromSql(metadataIdentifier(qualifiedView));
    }

    default String metadataTreeDragViewSelectSql(Connect connect, String qualifiedView) {
        return metadataTreeDragViewSelectSql(qualifiedView);
    }

    static String defaultMetadataTreeDragStarFromSql(String qualified) {
        return "select * from " + qualified + ";";
    }

    default String toggleIndexSql(String indexName, boolean enabled) {
        return "set indexes " + metadataIdentifier(indexName) + (enabled ? " enabled" : " disabled");
    }

    default String toggleIndexSql(Connect connect, String indexName, boolean enabled) {
        return toggleIndexSql(indexName, enabled);
    }

    default boolean supportsToggleIndex() {
        return toggleIndexSql(null, true) != null;
    }

    default String toggleTriggerSql(String triggerName, boolean enabled) {
        return "set triggers " + metadataIdentifier(triggerName) + (enabled ? " enabled" : " disabled");
    }

    default String toggleTriggerSql(Connect connect, String triggerName, boolean enabled) {
        return toggleTriggerSql(triggerName, enabled);
    }

    /** 启停语法需要宿主表名的触发器（如 SQL Server 的 ALTER TABLE ... DISABLE TRIGGER）。 */
    default String toggleTriggerSql(String triggerName, String tableName, boolean enabled) {
        return toggleTriggerSql(triggerName, enabled);
    }

    default String toggleTriggerSql(Connect connect, String triggerName,
                                    String tableName, boolean enabled) {
        return toggleTriggerSql(triggerName, tableName, enabled);
    }

    default boolean supportsToggleTrigger() {
        return toggleTriggerSql(null, true) != null;
    }

    /** Drops a trigger. PostgreSQL requires ON <table>, other dialects do not. */
    default String dropTriggerSql(String triggerName, String tableName) {
        return dropObjectSql("trigger", triggerName);
    }

    default String dropTriggerSql(Connect connect, String triggerName, String tableName) {
        return dropTriggerSql(triggerName, tableName);
    }

    default String gatherSchemaSql(String schemaName) {
        return "update statistics";
    }

    default String gatherTableFolderSql(String schemaName) {
        return "update statistics high for table force";
    }

    default String gatherTableSql(String schemaName, String tableName) {
        return "update statistics for table " + tableName;
    }

    /** Connection-aware variant for dialects whose identifier quoting depends on SQLMODE. */
    default String gatherTableSql(Connect connect, String schemaName, String tableName) {
        return gatherTableSql(schemaName, tableName);
    }

    default String gatherTableHighSql(String schemaName, String tableName, String indexColumns) {
        return "update statistics high for table " + tableName + "(" + indexColumns + ")";
    }

    /** Connection-aware variant for dialects whose identifier quoting depends on SQLMODE. */
    default String gatherTableHighSql(Connect connect, String schemaName, String tableName,
                                      String indexColumns) {
        return gatherTableHighSql(schemaName, tableName, indexColumns);
    }

    /** Whether this platform's statistics statement needs indexed column names. */
    default boolean statisticsNeedsIndexColumns(Connect connect) {
        return false;
    }

    /** List-based variant so dialects can quote each column without CSV parsing. */
    default String gatherTableHighSql(Connect connect, String schemaName, String tableName,
                                      List<String> indexColumns) {
        return gatherTableHighSql(connect, schemaName, tableName,
                indexColumns == null ? "" : String.join(",", indexColumns));
    }

    default String gatherProcedureFolderSql(String schemaName) {
        return "update statistics for procedure";
    }

    default String gatherProcedureSql(String schemaName, String procedureName) {
        return "update statistics for procedure " + procedureName;
    }


    default Set<String> systemDatabaseNames() {
        return Set.of();
    }

    default String supportedVersionLabel() {
        return "";
    }

    enum MetadataObjectType {
        DATABASE,
        SYS_TABLE,
        TABLE,
        VIEW,
        INDEX,
        SEQUENCE,
        TYPE,
        QUEUE,
        SYNONYM,
        TRIGGER,
        FUNCTION,
        PROCEDURE,
        PACKAGE
    }

    record TooltipFieldDef(String label, String propertyName) {}

    List<TooltipFieldDef> DEFAULT_DATABASE_TOOLTIP_FIELDS = List.of(
            new TooltipFieldDef("DATABASE", "name"),
            new TooltipFieldDef("OWNER",    "dbOwner"),
            new TooltipFieldDef("LOG TYPE", "dbLog"),
            new TooltipFieldDef("DBSPACE",  "dbSpace"),
            new TooltipFieldDef("DBSIZE",   "dbSize"),
            new TooltipFieldDef("CREATED",  "dbCreated"),
            new TooltipFieldDef("CHARSET",  "dbLocale"),
            new TooltipFieldDef("USEGLU",   "dbUseGLU")
    );

    default List<TooltipFieldDef> databaseTooltipFields() {
        return DEFAULT_DATABASE_TOOLTIP_FIELDS;
    }

    default List<TooltipFieldDef> tooltipFields(MetadataObjectType type) {
        if (type == null) {
            return List.of();
        }
        return switch (type) {
            case DATABASE -> databaseTooltipFields();
            case SYS_TABLE, TABLE -> List.of(
                    new TooltipFieldDef(metadataTooltipCatalogLabel(), "tableCatalog"),
                    new TooltipFieldDef("TABLENAME", "name"),
                    new TooltipFieldDef("OWNER", "tableOwner"),
                    new TooltipFieldDef("CREATED", "createTime"),
                    new TooltipFieldDef("TYPE", "tableTypeCode"),
                    new TooltipFieldDef("LOCKMODE", "lockType"),
                    new TooltipFieldDef("FRAGMENTED", "isfragment"),
                    new TooltipFieldDef("EXTENTS", "extents"),
                    new TooltipFieldDef("NROWS", "nrows"),
                    new TooltipFieldDef("PAGESIZE", "pagesize"),
                    new TooltipFieldDef("TOTALPAGES", "nptotal"),
                    new TooltipFieldDef("TOTALSIZE", "totalsize"),
                    new TooltipFieldDef("DATAPAGES", "npdata"),
                    new TooltipFieldDef("DATASIZE", "usedsize")
            );
            case VIEW -> List.of(
                    new TooltipFieldDef(metadataTooltipCatalogLabel(), "dbname"),
                    new TooltipFieldDef("VIEWNAME", "name"),
                    new TooltipFieldDef("OWNER", "owner"),
                    new TooltipFieldDef("CREATED", "createTime")
            );
            case INDEX -> List.of(
                    new TooltipFieldDef(metadataTooltipCatalogLabel(), "database"),
                    new TooltipFieldDef("INDEXNAME", "name"),
                    new TooltipFieldDef("TABLENAME", "tabname"),
                    new TooltipFieldDef("COLS", "cols"),
                    new TooltipFieldDef("IDXTYPE", "idxtype"),
                    new TooltipFieldDef("LEVELS", "levels"),
                    new TooltipFieldDef("UNIQVALUES", "uniqvalues"),
                    new TooltipFieldDef("PAGESIZE", "pagesize"),
                    new TooltipFieldDef("TOTALPAGES", "totalpages"),
                    new TooltipFieldDef("TOTALSIZE", "totalsize"),
                    new TooltipFieldDef("DISABLED", "isdisabled")
            );
            case SEQUENCE -> List.of(
                    new TooltipFieldDef(metadataTooltipCatalogLabel(), "database"),
                    new TooltipFieldDef("SEQNAME", "name"),
                    new TooltipFieldDef("MINVALUE", "minValue"),
                    new TooltipFieldDef("MAXVALUE", "maxValue"),
                    new TooltipFieldDef("INCVALUE", "incValue"),
                    new TooltipFieldDef("CACHE", "cache"),
                    new TooltipFieldDef("NEXTCACHE", "nextVal"),
                    new TooltipFieldDef("CREATED", "created")
            );
            case TYPE -> List.of(
                    new TooltipFieldDef(metadataTooltipCatalogLabel(), "database"),
                    new TooltipFieldDef("TYPE", "name"),
                    new TooltipFieldDef("OWNER", "owner"),
                    new TooltipFieldDef("KIND", "typeKind")
            );
            case QUEUE -> List.of(
                    new TooltipFieldDef(metadataTooltipCatalogLabel(), "database"),
                    new TooltipFieldDef("QUEUE", "name"),
                    new TooltipFieldDef("OWNER", "owner")
            );
            case SYNONYM -> List.of(
                    new TooltipFieldDef(metadataTooltipCatalogLabel(), "database"),
                    new TooltipFieldDef("SYNNAME", "name"),
                    new TooltipFieldDef("SYNTYPE", "synonymType"),
                    new TooltipFieldDef("CREATED", "created")
            );
            case TRIGGER -> List.of(
                    new TooltipFieldDef(metadataTooltipCatalogLabel(), "database"),
                    new TooltipFieldDef("TABNAME", "tableName"),
                    new TooltipFieldDef("TRINAME", "name"),
                    new TooltipFieldDef("TRITYPE", "triggerType"),
                    new TooltipFieldDef("DISABLED", "isdisabled")
            );
            case FUNCTION -> List.of(
                    new TooltipFieldDef(metadataTooltipCatalogLabel(), "database"),
                    new TooltipFieldDef("OWNER", "owner"),
                    new TooltipFieldDef("FUNCNAME", "name")
            );
            case PROCEDURE -> List.of(
                    new TooltipFieldDef(metadataTooltipCatalogLabel(), "database"),
                    new TooltipFieldDef("OWNER", "owner"),
                    new TooltipFieldDef("PROCNAME", "name")
            );
            case PACKAGE -> List.of(
                    new TooltipFieldDef(metadataTooltipCatalogLabel(), "database"),
                    new TooltipFieldDef("OWNER", "owner"),
                    new TooltipFieldDef("PKGNAME", "name")
            );
        };
    }

    /**
     * English label for schema/catalog in metadata tree object tooltips (table, index, …).
     * Oracle overrides to {@code SCHEMA}; Informix-style platforms keep {@code DATABASE}.
     */
    default String metadataTooltipCatalogLabel() {
        return "DATABASE";
    }




    static String escapeSqlString(String value) {
        return value == null ? "" : value.replace("'", "''");
    }

    default <T> Optional<T> capability(Class<T> type) {
        if (type == null || !type.isInstance(this)) {
            return Optional.empty();
        }
        return Optional.of(type.cast(this));
    }

    MetadataRepository metadata();

    SqlexeRepository sql();

    DdlRepository ddl();

    InstanceAdminRepository admin();

    /**
     * Returns the dialect-aware SQL parser for this platform.
     * Defaults to {@code DefaultSqlParser} (plain single-statement, no multi-line support).
     * Dialect implementations should override to return their specific parser.
     */
    default SqlParser parser() {
        return new DefaultSqlParser();
    }
}
