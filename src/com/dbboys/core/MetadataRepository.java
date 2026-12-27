package com.dbboys.core;
import com.dbboys.model.Queue;

import com.dbboys.model.*;

import java.sql.DatabaseMetaData;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public interface MetadataRepository {
    Logger log = LogManager.getLogger(MetadataRepository.class);

    /**
     * Groups metadata dictionary reads that share dialect-specific session state,
     * such as GBase 8s SQLMODE. Default dialects need no outer scope.
     */
    default <T> T withMetadataReadScope(Connection conn, MetadataReadWork<T> work)
            throws SQLException {
        return work.run();
    }

    @FunctionalInterface
    interface MetadataReadWork<T> {
        T run() throws SQLException;
    }

    List<User> getUsers(Connection conn) throws SQLException;

    default boolean supportsUsers(Connect connect) {
        return false;
    }

    List<Database> getDatabases(Connection conn) throws SQLException;

    default List<CatalogNode> getMetadataDatabases(Connection conn) throws SQLException {
        return new ArrayList<>(getDatabases(conn));
    }

    /**
     * 三层目录模型下某个库（当前连接所在库）的模式列表。
     * 仅 {@link DatabasePlatform#usesCatalogSchemaLevel()} 为 true 的方言需要实现。
     */
    default List<Schema> getSchemas(Connection conn) throws SQLException {
        return List.of();
    }

    /** Schema list with optional size aggregation for callers that only need names first. */
    default List<Schema> getSchemas(Connection conn, boolean includeSizes) throws SQLException {
        return getSchemas(conn);
    }

    /** Lightweight schema names with the same filtering as getSchemas, without size aggregation. */
    default List<String> getSchemaNames(Connection conn) throws SQLException {
        List<String> names = new ArrayList<>();
        for (Schema schema : getSchemas(conn)) {
            if (schema != null && schema.getName() != null && !schema.getName().isBlank()) {
                names.add(schema.getName());
            }
        }
        return names;
    }

    CatalogNode getDatabaseInfo(Connection conn, String databaseName) throws SQLException;

    int getUserTablesCount(Connection conn) throws SQLException;

    /** 带目录（模式）上下文的计数；默认退回无上下文版本。 */
    default int getUserTablesCount(Connection conn, String databaseName) throws SQLException {
        return getUserTablesCount(conn);
    }

    String getUserTablesSize(Connection conn, String databaseName) throws SQLException;

    /**
     * Folder-level total sizes for user tables and system tables. Dialects that
     * can obtain both values in one dictionary scan override this method.
     */
    default TableFolderSizes getTableFolderSizes(Connection conn, String databaseName)
            throws SQLException {
        return new TableFolderSizes(
                getUserTablesSize(conn, databaseName),
                getSystemTablesSize(conn, databaseName));
    }

    int getSystemTablesCount(Connection conn) throws SQLException;

    /** 带目录（模式）上下文的系统表计数；默认退回无上下文版本。 */
    default int getSystemTablesCount(Connection conn, String databaseName) throws SQLException {
        return getSystemTablesCount(conn);
    }

    String getSystemTablesSize(Connection conn, String databaseName) throws SQLException;

    List<SysTable> getSystemTables(Connection conn, String databaseName) throws SQLException;

    List<Table> getUserTables(Connection conn, String databaseName) throws SQLException;

    /**
     * 异步对象详情阶段使用的表列表。默认沿用方言完整列表；
     * Oracle 列表本身已是零值轻量投影，因此会单独覆盖为批量统计查询。
     */
    default List<Table> getUserTableDetails(Connection conn, String databaseName) throws SQLException {
        return getUserTables(conn, databaseName);
    }

    Table getTable(Connection conn, String databaseName, String tableName) throws SQLException;

    String getTableComment(Connection conn, String tableName) throws SQLException;

    ArrayList<ColumnsInfo> getColumns(Connection conn, String tableName) throws SQLException;

    /**
     * 大对象检查专用批量列查询：要求 colName/colType/colLength 准确；
     * 方言支持生成列时还需带 generationExpression（导出据此排除生成列）。
     * 默认逐表委托 getColumns；方言可覆盖为一次轻量 SQL 批量返回，避免默认值/注释/主键等无关开销。
     * 返回的 Map 以传入 tableNames 的相同字符串元素为 key。
     */
    default Map<String, List<ColumnsInfo>> getColumnsForLobCheck(
            Connection conn, String databaseName, List<String> tableNames) throws SQLException {
        Map<String, List<ColumnsInfo>> result = new LinkedHashMap<>();
        if (tableNames == null) {
            return result;
        }
        for (String tableName : tableNames) {
            if (tableName != null && !result.containsKey(tableName)) {
                result.put(tableName, getColumns(conn, tableName));
            }
        }
        return result;
    }

    /** 去掉表名的 schema 前缀与包围引号，供目录表按裸表名过滤。 */
    static String unqualifiedTableName(String tableName) {
        if (tableName == null) {
            return "";
        }
        String value = tableName.trim();
        int dot = value.lastIndexOf('.');
        if (dot >= 0) {
            value = value.substring(dot + 1).trim();
        }
        if (value.length() >= 2) {
            if ((value.startsWith("\"") && value.endsWith("\""))
                    || (value.startsWith("`") && value.endsWith("`"))
                    || (value.startsWith("[") && value.endsWith("]"))) {
                value = value.substring(1, value.length() - 1).trim();
            }
        }
        return value;
    }

    List<Index> getIndexes(Connection conn, String databaseName) throws SQLException;

    /**
     * 单表索引清单（表复制粘贴等只需要一张表索引的场景）；
     * 默认取库/模式级列表后按宿主表过滤，方言可覆盖为按表查询提速。
     */
    default List<Index> getTableIndexes(Connection conn, String databaseName, String tableName)
            throws SQLException {
        if (tableName == null || tableName.isBlank()) {
            return List.of();
        }
        String bare = tableName.contains(".")
                ? tableName.substring(tableName.lastIndexOf('.') + 1)
                : tableName;
        List<Index> matches = new ArrayList<>();
        for (Index index : getIndexes(conn, databaseName)) {
            if (index == null) {
                continue;
            }
            String idxTable = index.getTableName() != null && !index.getTableName().isBlank()
                    ? index.getTableName()
                    : index.getTabname();
            if (idxTable != null && idxTable.equalsIgnoreCase(bare)) {
                matches.add(index);
            }
        }
        return matches;
    }

    int getIndexCount(Connection conn) throws SQLException;

    /** 带目录（模式）上下文的计数；默认退回无上下文版本。 */
    default int getIndexCount(Connection conn, String databaseName) throws SQLException {
        return getIndexCount(conn);
    }

    String getIndexSize(Connection conn) throws SQLException;

    /** 带目录（模式）上下文的大小；默认退回无上下文版本。 */
    default String getIndexSize(Connection conn, String databaseName) throws SQLException {
        return getIndexSize(conn);
    }

    Index getIndex(Connection conn, String databaseName, String indexName) throws SQLException;

    /** 迁移索引 DDL 生成专用的轻量元数据：只取名称、宿主表、列清单和唯一性，默认复用 getIndex。 */
    default Index getIndexForMigration(Connection conn, String databaseName, String indexName) throws SQLException {
        return getIndex(conn, databaseName, indexName);
    }

    int getSequenceCount(Connection conn) throws SQLException;

    /** 带目录（模式）上下文的计数；默认退回无上下文版本。 */
    default int getSequenceCount(Connection conn, String databaseName) throws SQLException {
        return getSequenceCount(conn);
    }

    List<Sequence> getSequences(Connection conn, String databaseName) throws SQLException;

    int getSynonymCount(Connection conn) throws SQLException;

    /** 带目录（模式）上下文的计数；默认退回无上下文版本。 */
    default int getSynonymCount(Connection conn, String databaseName) throws SQLException {
        return getSynonymCount(conn);
    }

    List<Synonym> getSynonyms(Connection conn, String databaseName) throws SQLException;

    int getTriggerCount(Connection conn) throws SQLException;

    /** 带目录（模式）上下文的计数；默认退回无上下文版本。 */
    default int getTriggerCount(Connection conn, String databaseName) throws SQLException {
        return getTriggerCount(conn);
    }

    List<Trigger> getTriggers(Connection conn, String databaseName) throws SQLException;

    /** 单表触发器查询：方言支持时按表名直查，默认回退全量过滤。 */
    default List<Trigger> getTableTriggers(Connection conn, String databaseName, String tableName) throws SQLException {
        List<Trigger> result = new ArrayList<>();
        String bareTarget = tableName == null ? "" : tableName.trim();
        int dot = bareTarget.lastIndexOf('.');
        if (dot >= 0) bareTarget = bareTarget.substring(dot + 1);
        for (Trigger t : getTriggers(conn, databaseName)) {
            if (t == null || t.getName() == null || t.getName().isBlank()) continue;
            String tt = t.getTableName();
            if (tt == null || tt.isBlank()) {
                result.add(t);
                continue;
            }
            int td = tt.lastIndexOf('.');
            String tb = (td >= 0 ? tt.substring(td + 1) : tt).trim();
            if (tb.equalsIgnoreCase(bareTarget)) result.add(t);
        }
        return result;
    }

    Trigger getTrigger(Connection conn, String databaseName, String triggerName) throws SQLException;

    int getViewCount(Connection conn) throws SQLException;

    /** 带目录（模式）上下文的计数；默认退回无上下文版本。 */
    default int getViewCount(Connection conn, String databaseName) throws SQLException {
        return getViewCount(conn);
    }

    List<View> getViews(Connection conn, String databaseName) throws SQLException;

    int getSystemDualTabId(Connection conn) throws SQLException;

    boolean hasSysProcTypeColumn(Connection conn) throws SQLException;

    int getFunctionCount(Connection conn, boolean filterType) throws SQLException;

    /** 带目录（模式）上下文的计数；默认退回无上下文版本。 */
    default int getFunctionCount(Connection conn, boolean filterType, String databaseName) throws SQLException {
        return getFunctionCount(conn, filterType);
    }

    List<Function> getFunctions(Connection conn, String databaseName, boolean filterType) throws SQLException;

    int getProcedureCount(Connection conn, boolean filterType) throws SQLException;

    /** 带目录（模式）上下文的计数；默认退回无上下文版本。 */
    default int getProcedureCount(Connection conn, boolean filterType, String databaseName) throws SQLException {
        return getProcedureCount(conn, filterType);
    }

    List<Procedure> getProcedures(Connection conn, String databaseName, boolean filterType) throws SQLException;

    int getPackageCount(Connection conn) throws SQLException;

    /** Package count for the selected catalog/schema; defaults to the legacy session-scoped form. */
    default int getPackageCount(Connection conn, String databaseName) throws SQLException {
        return getPackageCount(conn);
    }

    List<DBPackage> getPackages(Connection conn, String databaseName) throws SQLException;

    default int getObjectTypeCount(Connection conn, String databaseName) throws SQLException {
        return 0;
    }

    default List<Type> getObjectTypes(Connection conn, String databaseName) throws SQLException {
        return List.of();
    }

    default int getQueueCount(Connection conn, String databaseName) throws SQLException {
        return 0;
    }

    default List<Queue> getQueues(Connection conn, String databaseName) throws SQLException {
        return List.of();
    }

    default int getSchedulerJobCount(Connection conn, String databaseName) throws SQLException {
        return 0;
    }

    default List<String> getSchedulerJobNames(Connection conn, String databaseName) throws SQLException {
        return List.of();
    }

    default int getRecycleBinCount(Connection conn) throws SQLException {
        return 0;
    }

    default List<String> getRecycleBinDisplayNames(Connection conn) throws SQLException {
        return List.of();
    }

    /**
     * 列表加载的统一入口：只保留对象名和定位所需的父对象名。
     * 方言可以覆盖本方法并把投影下推到系统目录查询；默认适配器
     * 保证所有方言都不会把描述、大小和提示字段带入 UI 列表模型。
     */
    default List<MetadataObjectRef> getObjectReferences(Connection conn,
                                                        String databaseName,
                                                        MetadataObjectKind kind) throws SQLException {
        if (kind == null) {
            return List.of();
        }
        if (kind == MetadataObjectKind.SYSTEM_TABLE) {
            return references(getSystemTables(conn, databaseName),
                    object -> new MetadataObjectRef(object.getName(), object.getTableTypeCode()));
        }
        if (kind == MetadataObjectKind.TABLE) {
            List<MetadataObjectRef> jdbcTables = jdbcTableReferences(conn, databaseName, "TABLE");
            if (!jdbcTables.isEmpty()) {
                return jdbcTables;
            }
            return references(getUserTables(conn, databaseName),
                    object -> new MetadataObjectRef(object.getName()));
        }
        if (kind == MetadataObjectKind.VIEW) {
            List<MetadataObjectRef> jdbcViews = jdbcTableReferences(conn, databaseName, "VIEW");
            if (!jdbcViews.isEmpty()) {
                return jdbcViews;
            }
            return references(getViews(conn, databaseName),
                    object -> new MetadataObjectRef(object.getName()));
        }
        if (kind == MetadataObjectKind.SEQUENCE) {
            return references(getSequences(conn, databaseName), object -> new MetadataObjectRef(object.getName()));
        }
        if (kind == MetadataObjectKind.SYNONYM) {
            return references(getSynonyms(conn, databaseName), object -> new MetadataObjectRef(object.getName()));
        }
        if (kind == MetadataObjectKind.TRIGGER) {
            return references(getTriggers(conn, databaseName),
                    object -> new MetadataObjectRef(object.getName(), object.getTableName()));
        }
        if (kind == MetadataObjectKind.FUNCTION) {
            return references(getFunctions(conn, databaseName, hasSysProcTypeColumn(conn)),
                    object -> new MetadataObjectRef(object.getName()));
        }
        if (kind == MetadataObjectKind.PROCEDURE) {
            return references(getProcedures(conn, databaseName, hasSysProcTypeColumn(conn)),
                    object -> new MetadataObjectRef(object.getName()));
        }
        if (kind == MetadataObjectKind.PACKAGE) {
            return references(getPackages(conn, databaseName), object -> new MetadataObjectRef(object.getName()));
        }
        if (kind == MetadataObjectKind.TYPE) {
            return references(getObjectTypes(conn, databaseName), object -> new MetadataObjectRef(object.getName()));
        }
        if (kind == MetadataObjectKind.INDEX) {
            return references(getIndexes(conn, databaseName),
                    object -> new MetadataObjectRef(object.getName(), indexParent(object)));
        }
        if (kind == MetadataObjectKind.FOREIGN_KEY) {
            return getForeignKeyReferences(conn, databaseName);
        }
        if (kind == MetadataObjectKind.QUEUE) {
            return references(getQueues(conn, databaseName), object -> new MetadataObjectRef(object.getName()));
        }
        if (kind == MetadataObjectKind.JOB) {
            return toReferences(getSchedulerJobNames(conn, databaseName));
        }
        if (kind == MetadataObjectKind.RECYCLE_BIN) {
            return toReferences(getRecycleBinDisplayNames(conn));
        }
        return List.of();
    }

    /**
     * 迁移外键选择列表。默认实现仅用于没有系统目录适配器的通用 JDBC 方言；
     * 内置方言应覆盖为一条目录查询，禁止按表逐个调用 getImportedKeys。
     */
    default List<MetadataObjectRef> getForeignKeyReferences(Connection conn, String databaseName)
            throws SQLException {
        List<MetadataObjectRef> result = new ArrayList<>();
        for (MetadataObjectRef table : getObjectReferences(
                conn, databaseName, MetadataObjectKind.TABLE)) {
            for (ForeignKey foreignKey : getTableForeignKeys(conn, table.name())) {
                if (foreignKey != null && foreignKey.getName() != null
                        && !foreignKey.getName().isBlank()) {
                    result.add(new MetadataObjectRef(
                            foreignKey.getName(), foreignKey.getTableName()));
                }
            }
        }
        return result;
    }

    List<String> getStorageSpacesForCreateDatabase(Connection conn) throws SQLException;

    void changeDatabase(Connection conn, String databaseName) throws SQLException;

    void setDatabase(Connection conn, String databaseName) throws SQLException;

    List<String> getIndexColumnsForTable(Connection conn, String tableName) throws SQLException;

    default List<String> getPrimaryKeyColumns(Connection conn, String tableName) throws SQLException {
        if (conn == null || tableName == null || tableName.isBlank()) {
            return List.of();
        }
        DatabaseMetaData metaData = conn.getMetaData();
        QualifiedName qualifiedName = parseQualifiedName(tableName);
        return lookupPrimaryKeyColumns(metaData, conn, qualifiedName);
    }

    /** 表级 UNIQUE/CHECK 约束；跨方言重建表 DDL 时用于保留非主键约束。 */
    default List<TableConstraint> getTableConstraints(Connection conn, String tableName)
            throws SQLException {
        return List.of();
    }

    /** 表级 sqlmode（Informix 族按表取 flags 得 "Oracle"/"MySQL"/"GBase"；
     *  openGauss 系（openGauss、GBase 8c）取建库时固定的 DBCOMPATIBILITY，A→"Oracle"、B/M→"MySQL"；其余平台返回 null）。
     *  迁移的类型映射以它优先，再看连接的数据库类型。 */
    default String getTableSqlMode(Connection conn, String tableName) throws SQLException {
        return null;
    }

    // ---- 外键（数据迁移用：通用 JDBC 元数据实现，方言可覆盖提速） ----

    /** 单表自身的外键清单：列按 KEY_SEQ 有序；库/模式按当前会话候选值探测。无名外键跳过。 */
    default List<ForeignKey> getTableForeignKeys(Connection conn, String tableName) throws SQLException {
        if (conn == null || tableName == null || tableName.isBlank()) {
            return List.of();
        }
        DatabaseMetaData metaData = conn.getMetaData();
        QualifiedName qualifiedName = parseQualifiedName(tableName);
        for (String catalog : candidateValues(conn.getCatalog())) {
            for (String schema : candidateValues(qualifiedName.schema(), conn.getSchema())) {
                List<ForeignKey> foreignKeys = readForeignKeys(metaData, catalog, schema, qualifiedName.table());
                if (!foreignKeys.isEmpty()) {
                    return foreignKeys;
                }
            }
        }
        return List.of();
    }

    /** 指定库/模式下全部表的外键（逐表读 JDBC 元数据，表多时偏慢——仅迁移展开/挑选用）。 */
    default List<ForeignKey> getForeignKeys(Connection conn, String databaseName) throws SQLException {
        List<Table> tables = getUserTables(conn, databaseName);
        if (tables == null || tables.isEmpty()) {
            return List.of();
        }
        List<ForeignKey> result = new ArrayList<>();
        for (Table table : tables) {
            if (table != null && table.getName() != null && !table.getName().isBlank()) {
                result.addAll(getTableForeignKeys(conn, table.getName()));
            }
        }
        return result;
    }

    private static List<ForeignKey> readForeignKeys(DatabaseMetaData metaData,
                                                    String catalog,
                                                    String schema,
                                                    String tableName) throws SQLException {
        Map<String, ForeignKey> byName = new LinkedHashMap<>();
        Map<String, TreeMap<Short, String>> fkColumnsByName = new LinkedHashMap<>();
        Map<String, TreeMap<Short, String>> pkColumnsByName = new LinkedHashMap<>();
        try (ResultSet rs = metaData.getImportedKeys(catalog, schema, tableName)) {
            while (rs.next()) {
                String fkName = rs.getString("FK_NAME");
                String fkTable = rs.getString("FKTABLE_NAME");
                String pkTable = rs.getString("PKTABLE_NAME");
                String fkColumn = rs.getString("FKCOLUMN_NAME");
                String pkColumn = rs.getString("PKCOLUMN_NAME");
                if (fkName == null || fkName.isBlank() || fkTable == null || fkTable.isBlank()
                        || pkTable == null || pkTable.isBlank() || fkColumn == null || pkColumn == null) {
                    continue;
                }
                ForeignKey fk = byName.computeIfAbsent(fkName, n -> {
                    ForeignKey created = new ForeignKey(n);
                    created.setTableName(fkTable);
                    created.setRefTableName(pkTable);
                    created.setDeleteRule(ruleName(rsGetShortQuiet(rs, "DELETE_RULE")));
                    created.setUpdateRule(ruleName(rsGetShortQuiet(rs, "UPDATE_RULE")));
                    return created;
                });
                short keySeq = rs.getShort("KEY_SEQ");
                fkColumnsByName.computeIfAbsent(fkName, n -> new TreeMap<>()).putIfAbsent(keySeq, fkColumn);
                pkColumnsByName.computeIfAbsent(fkName, n -> new TreeMap<>()).putIfAbsent(keySeq, pkColumn);
            }
        }
        for (Map.Entry<String, ForeignKey> entry : byName.entrySet()) {
            entry.getValue().setColumns(String.join(", ", fkColumnsByName.get(entry.getKey()).values()));
            entry.getValue().setRefColumns(String.join(", ", pkColumnsByName.get(entry.getKey()).values()));
        }
        return new ArrayList<>(byName.values());
    }

    private static short rsGetShortQuiet(ResultSet rs, String column) {
        try {
            return rs.getShort(column);
        } catch (Exception e) {
            return -1;
        }
    }

    /** JDBC 规则码（importedKeyXxx）→ SQL 字面值；未知/NO ACTION 返回 null（生成 DDL 时不附加）。 */
    private static String ruleName(short rule) {
        return switch (rule) {
            case DatabaseMetaData.importedKeyCascade -> "CASCADE";
            case DatabaseMetaData.importedKeyRestrict -> "RESTRICT";
            case DatabaseMetaData.importedKeySetNull -> "SET NULL";
            case DatabaseMetaData.importedKeySetDefault -> "SET DEFAULT";
            default -> null;
        };
    }

    default List<String> getTableColumnNames(Connection conn, String tableName) throws SQLException {
        if (conn == null || tableName == null || tableName.isBlank()) {
            return List.of();
        }

        QualifiedName qualifiedName = parseQualifiedName(tableName);
        try {
            ArrayList<ColumnsInfo> columns = getColumns(conn, qualifiedName.table());
            if (columns != null && !columns.isEmpty()) {
                List<String> names = new ArrayList<>();
                for (ColumnsInfo column : columns) {
                    String normalized = normalizeIdentifier(column.getColName());
                    if (!normalized.isEmpty()) {
                        names.add(normalized);
                    }
                }
                if (!names.isEmpty()) {
                    return names;
                }
            }
        } catch (UnsupportedOperationException ignored) {
            // fall back to JDBC metadata
        }

        DatabaseMetaData metaData = conn.getMetaData();
        return lookupTableColumnNames(metaData, conn, qualifiedName);
    }

    private static List<String> lookupPrimaryKeyColumns(DatabaseMetaData metaData,
                                                        Connection conn,
                                                        QualifiedName qualifiedName) throws SQLException {
        // null/空表名在 JDBC 元数据里表示"匹配所有表"：整库扫描且结果错误，必须排除
        List<String> tables = candidateValues(qualifiedName.table());
        tables.removeIf(t -> t == null || t.isBlank());
        if (tables.isEmpty()) {
            return List.of();
        }
        for (String catalog : candidateValues(conn.getCatalog())) {
            for (String schema : candidateValues(qualifiedName.schema(), conn.getSchema())) {
                for (String table : tables) {
                    List<String> columns = readPrimaryKeys(metaData, catalog, schema, table);
                    if (!columns.isEmpty()) {
                        return columns;
                    }
                }
            }
        }
        return List.of();
    }

    private static List<String> lookupTableColumnNames(DatabaseMetaData metaData,
                                                       Connection conn,
                                                       QualifiedName qualifiedName) throws SQLException {
        // null/空表名在 JDBC 元数据里表示"匹配所有表"：整库扫描且结果错误，必须排除
        List<String> tables = candidateValues(qualifiedName.table());
        tables.removeIf(t -> t == null || t.isBlank());
        if (tables.isEmpty()) {
            return List.of();
        }
        for (String catalog : candidateValues(conn.getCatalog())) {
            for (String schema : candidateValues(qualifiedName.schema(), conn.getSchema())) {
                for (String table : tables) {
                    List<String> columns = readColumnNames(metaData, catalog, schema, table);
                    if (!columns.isEmpty()) {
                        return columns;
                    }
                }
            }
        }
        return List.of();
    }

    private static List<String> readPrimaryKeys(DatabaseMetaData metaData,
                                                String catalog,
                                                String schema,
                                                String tableName) throws SQLException {
        TreeMap<Short, String> ordered = new TreeMap<>();
        List<String> unordered = new ArrayList<>();
        try (ResultSet rs = metaData.getPrimaryKeys(catalog, schema, tableName)) {
            while (rs.next()) {
                String columnName = normalizeIdentifier(rs.getString("COLUMN_NAME"));
                if (columnName.isEmpty()) {
                    continue;
                }
                short keySeq = rs.getShort("KEY_SEQ");
                if (keySeq > 0) {
                    ordered.putIfAbsent(keySeq, columnName);
                } else if (!unordered.contains(columnName)) {
                    unordered.add(columnName);
                }
            }
        }
        List<String> result = new ArrayList<>(ordered.values());
        for (String column : unordered) {
            if (!result.contains(column)) {
                result.add(column);
            }
        }
        return result;
    }

    private static List<String> readColumnNames(DatabaseMetaData metaData,
                                                String catalog,
                                                String schema,
                                                String tableName) throws SQLException {
        List<String> result = new ArrayList<>();
        try (ResultSet rs = metaData.getColumns(catalog, schema, tableName, null)) {
            while (rs.next()) {
                String columnName = normalizeIdentifier(rs.getString("COLUMN_NAME"));
                if (!columnName.isEmpty()) {
                    result.add(columnName);
                }
            }
        }
        return result;
    }

    private static List<String> candidateValues(String... values) {
        // 精确值优先（含大小写变体），null（= 不限制，匹配任意）作为最后兜底
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        if (values != null) {
            for (String value : values) {
                if (value == null || value.isBlank()) {
                    continue;
                }
                candidates.add(value);
                candidates.add(value.toUpperCase(Locale.ROOT));
                candidates.add(value.toLowerCase(Locale.ROOT));
            }
        }
        candidates.add(null);
        return new ArrayList<>(candidates);
    }

    private static String indexParent(Index index) {
        if (index == null) {
            return "";
        }
        String parent = index.getTableName();
        return parent == null || parent.isBlank() ? index.getTabname() : parent;
    }

    /**
     * JDBC 标准目录只返回名称，不加载大小、注释或行数。优先尝试当前
     * catalog+目标 schema；MySQL 这类两层模型由 schema=null 的候选命中。
     */
    private static List<MetadataObjectRef> jdbcTableReferences(Connection conn,
                                                               String databaseName,
                                                               String... types) {
        if (conn == null) {
            return List.of();
        }
        try {
            DatabaseMetaData metadata = conn.getMetaData();
            String currentCatalog = conn.getCatalog();
            String currentSchema = conn.getSchema();
            List<String> catalogs = distinctNonBlank(currentCatalog, databaseName);
            List<String> schemas = distinctNonBlank(databaseName, currentSchema);
            List<String[]> candidates = new ArrayList<>();
            for (String catalog : catalogs) {
                for (String schema : schemas) {
                    candidates.add(new String[]{catalog, schema});
                }
            }
            if (currentCatalog != null && !currentCatalog.isBlank()) {
                candidates.add(new String[]{currentCatalog, null});
            }
            if (databaseName != null && !databaseName.isBlank()) {
                candidates.add(new String[]{databaseName, null});
            }

            for (String[] candidate : candidates) {
                LinkedHashMap<String, MetadataObjectRef> result = new LinkedHashMap<>();
                try (ResultSet rs = metadata.getTables(
                        candidate[0], candidate[1], "%", types)) {
                    while (rs.next()) {
                        String name = blankToEmpty(rs.getString("TABLE_NAME"));
                        if (!name.isBlank()) {
                            result.putIfAbsent(name, new MetadataObjectRef(name));
                        }
                    }
                }
                if (!result.isEmpty()) {
                    return new ArrayList<>(result.values());
                }
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // 驱动不支持或需要方言级过滤时回退到仓库原有列表查询。
        }
        return List.of();
    }

    private static List<String> distinctNonBlank(String... values) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (values != null) {
            for (String value : values) {
                if (value != null && !value.isBlank()) {
                    result.add(value.trim());
                }
            }
        }
        return new ArrayList<>(result);
    }

    private static String blankToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static <T extends TreeData> List<MetadataObjectRef> references(
            List<T> objects,
            java.util.function.Function<T, MetadataObjectRef> mapper) {
        List<MetadataObjectRef> result = new ArrayList<>();
        if (objects == null) {
            return result;
        }
        for (T object : objects) {
            if (object == null || object.getName() == null || object.getName().isBlank()) {
                continue;
            }
            result.add(mapper.apply(object));
        }
        return result;
    }

    private static List<MetadataObjectRef> toReferences(List<String> names) {
        List<MetadataObjectRef> result = new ArrayList<>();
        if (names == null) {
            return result;
        }
        for (String name : names) {
            if (name != null && !name.isBlank()) {
                result.add(new MetadataObjectRef(name));
            }
        }
        return result;
    }

    private static QualifiedName parseQualifiedName(String tableName) {
        List<String> parts = new ArrayList<>();
        StringBuilder part = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < tableName.length(); i++) {
            char ch = tableName.charAt(i);
            if (ch == '"') {
                inQuotes = !inQuotes;
                part.append(ch);
            } else if (ch == '.' && !inQuotes) {
                parts.add(part.toString());
                part.setLength(0);
            } else {
                part.append(ch);
            }
        }
        if (part.length() > 0) {
            parts.add(part.toString());
        }

        String table = parts.isEmpty() ? tableName : parts.get(parts.size() - 1);
        String schema = parts.size() >= 2 ? parts.get(parts.size() - 2) : null;
        return new QualifiedName(normalizeIdentifier(schema), normalizeIdentifier(table));
    }

    private static String normalizeIdentifier(String identifier) {
        if (identifier == null) {
            return "";
        }
        String normalized = identifier.trim();
        if (normalized.startsWith("\"") && normalized.endsWith("\"") && normalized.length() >= 2) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        if (normalized.startsWith("`") && normalized.endsWith("`") && normalized.length() >= 2) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized.trim().toLowerCase(Locale.ROOT);
    }

    record QualifiedName(String schema, String table) {
    }

    record TableFolderSizes(String userTablesSize, String systemTablesSize) {
    }
}
