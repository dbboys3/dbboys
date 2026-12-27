package com.dbboys.dialect.mysql;

import com.dbboys.core.MetadataRepository;
import com.dbboys.infra.db.SqlRunner;
import com.dbboys.model.*;

import java.sql.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class MysqlMetadataRepository implements MetadataRepository {
    private static final Logger log = LogManager.getLogger(MysqlMetadataRepository.class);

    private static final Set<String> SYSTEM_DATABASES =
            Set.of("information_schema", "mysql", "performance_schema", "sys");

    private static final String SQL_TABLE_UNIQUE_CONSTRAINTS = """
            SELECT tc.constraint_name, kcu.column_name
            FROM information_schema.table_constraints tc
            JOIN information_schema.key_column_usage kcu
              ON kcu.constraint_schema = tc.constraint_schema
             AND kcu.constraint_name = tc.constraint_name
             AND kcu.table_schema = tc.table_schema
             AND kcu.table_name = tc.table_name
            WHERE tc.table_schema = ?
              AND tc.table_name = ?
              AND tc.constraint_type = 'UNIQUE'
            ORDER BY tc.constraint_name, kcu.ordinal_position
            """;

    private static final String SQL_TABLE_CHECK_CONSTRAINTS = """
            SELECT tc.constraint_name, cc.check_clause
            FROM information_schema.table_constraints tc
            JOIN information_schema.check_constraints cc
              ON cc.constraint_schema = tc.constraint_schema
             AND cc.constraint_name = tc.constraint_name
            WHERE tc.table_schema = ?
              AND tc.table_name = ?
              AND tc.constraint_type = 'CHECK'
            ORDER BY tc.constraint_name
            """;
    /** MySQL 索引列表：排除主键，以及 MySQL 为外键自动创建的同名支撑索引。 */
    private static final String INDEX_ROWS_SQL = """
            select idx.table_schema, idx.table_name, idx.index_name, idx.non_unique, idx.columns
            from (
                select table_schema, table_name, index_name, non_unique,
                       group_concat(column_name order by seq_in_index separator ', ') as columns
                from information_schema.statistics
                where table_schema = ? and index_name <> 'PRIMARY'
                group by table_schema, table_name, index_name, non_unique
            ) idx
            where not exists (
                select 1 from information_schema.table_constraints tc
                where tc.constraint_schema = idx.table_schema
                  and tc.table_name = idx.table_name
                  and tc.constraint_name = idx.index_name
                  and tc.constraint_type = 'FOREIGN KEY'
            )
            """;

    private static final String INDEX_REFS_SQL = """
            SELECT s.table_name, s.index_name
            FROM information_schema.statistics s
            WHERE s.table_schema = ?
              AND s.index_name <> 'PRIMARY'
              AND NOT EXISTS (
                  SELECT 1 FROM information_schema.table_constraints tc
                  WHERE tc.constraint_schema = s.table_schema
                    AND tc.table_name = s.table_name
                    AND tc.constraint_name = s.index_name
                    AND tc.constraint_type = 'FOREIGN KEY'
              )
            GROUP BY s.table_name, s.index_name
            ORDER BY s.table_name, s.index_name
            """;

    private static final String INDEX_COUNT_SQL = """
            SELECT COUNT(*) FROM (
                SELECT s.table_name, s.index_name
                FROM information_schema.statistics s
                WHERE s.table_schema = ?
                  AND s.index_name <> 'PRIMARY'
                  AND NOT EXISTS (
                      SELECT 1 FROM information_schema.table_constraints tc
                      WHERE tc.constraint_schema = s.table_schema
                        AND tc.table_name = s.table_name
                        AND tc.constraint_name = s.index_name
                        AND tc.constraint_type = 'FOREIGN KEY'
                  )
                GROUP BY s.table_name, s.index_name
            ) idx_refs
            """;

    @Override
    public List<User> getUsers(Connection conn) throws SQLException {
        String sql = """
                select user, host
                from mysql.user
                order by case when user in ('root', 'mysql.sys', 'mysql.session', 'mysql.infoschema') then 0 else 1 end,
                         user,
                         host
                """;
        List<User> users = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                users.add(new User(toAccountName(rs.getString("user"), rs.getString("host"))));
            }
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            users.addAll(getUsersFromPrivileges(conn));
        }
        return users;
    }

    @Override
    public boolean supportsUsers(Connect connect) {
        return true;
    }

    @Override
    public List<Database> getDatabases(Connection conn) throws SQLException {
        List<Database> databases = new ArrayList<>();
        String sql = """
                select s.schema_name,
                       s.default_character_set_name,
                       s.default_collation_name,
                       coalesce(sum(coalesce(t.data_length, 0) + coalesce(t.index_length, 0)), 0) as bytes
                from information_schema.schemata s
                left join information_schema.tables t on t.table_schema = s.schema_name
                group by s.schema_name, s.default_character_set_name, s.default_collation_name
                order by case when lower(s.schema_name) in ('information_schema', 'mysql', 'performance_schema', 'sys') then 0 else 1 end,
                         s.schema_name
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Database catalog = new Database(rs.getString("schema_name"));
                catalog.setDbOwner("");
                catalog.setDbLog("");
                catalog.setDbUseGLU("");
                catalog.setDbLocale(blankToEmpty(rs.getString("default_character_set_name"))
                        + "/" + blankToEmpty(rs.getString("default_collation_name")));
                catalog.setDbSpace("");
                catalog.setDbSize(formatBytes(rs.getLong("bytes")));
                catalog.setDbCreated("");
                databases.add(catalog);
            }
        }
        return databases;
    }

    @Override
    public CatalogNode getDatabaseInfo(Connection conn, String databaseName) throws SQLException {
        String db = currentDatabase(conn, databaseName);
        Database catalog = new Database(db);
        String sql = """
                select s.schema_name,
                       s.default_character_set_name,
                       s.default_collation_name,
                       coalesce(sum(coalesce(t.data_length, 0) + coalesce(t.index_length, 0)), 0) as bytes
                from information_schema.schemata s
                left join information_schema.tables t on t.table_schema = s.schema_name
                where s.schema_name = ?
                group by s.schema_name, s.default_character_set_name, s.default_collation_name
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    catalog.setDbLocale(blankToEmpty(rs.getString("default_character_set_name"))
                            + "/" + blankToEmpty(rs.getString("default_collation_name")));
                    catalog.setDbSize(formatBytes(rs.getLong("bytes")));
                }
            }
        }
        catalog.setDbOwner("");
        catalog.setDbLog("");
        catalog.setDbSpace("");
        catalog.setDbCreated("");
        catalog.setDbUseGLU("");
        return catalog;
    }

    @Override
    public int getUserTablesCount(Connection conn) throws SQLException {
        return getUserTablesCount(conn, null);
    }

    @Override
    public int getUserTablesCount(Connection conn, String databaseName) throws SQLException {
        return countObjects(conn, currentDatabase(conn, databaseName), "BASE TABLE");
    }

    @Override
    public String getUserTablesSize(Connection conn, String databaseName) throws SQLException {
        return tableSize(conn, currentDatabase(conn, databaseName), "BASE TABLE");
    }

    @Override
    public int getSystemTablesCount(Connection conn) throws SQLException {
        return 0;
    }

    @Override
    public String getSystemTablesSize(Connection conn, String databaseName) {
        return "";
    }

    @Override
    public List<SysTable> getSystemTables(Connection conn, String databaseName) {
        return List.of();
    }

    @Override
    public List<Table> getUserTables(Connection conn, String databaseName) throws SQLException {
        List<Table> tables = new ArrayList<>();
        String db = currentDatabase(conn, databaseName);
        String sql = """
                select table_name, table_type, engine, table_rows, create_time, table_comment,
                       data_length, index_length
                from information_schema.tables
                where table_schema = ? and table_type = 'BASE TABLE'
                order by table_name
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    tables.add(readTable(db, rs));
                }
            }
        }
        return tables;
    }

    @Override
    public List<MetadataObjectRef> getForeignKeyReferences(Connection conn, String databaseName)
            throws SQLException {
        String db = currentDatabase(conn, databaseName);
        String sql = """
                SELECT constraint_name, table_name
                FROM information_schema.table_constraints
                WHERE constraint_schema = ?
                  AND constraint_type = 'FOREIGN KEY'
                ORDER BY table_name, constraint_name
                """;
        return new SqlRunner(conn, 30).query(sql, List.of(db),
                rs -> new MetadataObjectRef(
                        rs.getString("constraint_name"),
                        rs.getString("table_name")));
    }

    @Override
    public Table getTable(Connection conn, String databaseName, String tableName) throws SQLException {
        String db = currentDatabase(conn, databaseName);
        String sql = """
                select table_name, table_type, engine, table_rows, create_time, table_comment,
                       data_length, index_length
                from information_schema.tables
                where table_schema = ? and table_name = ?
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            ps.setString(2, objectName(tableName));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return readTable(db, rs);
                }
            }
        }
        return new Table(objectName(tableName));
    }

    @Override
    public String getTableComment(Connection conn, String tableName) throws SQLException {
        QualifiedName qn = qualify(conn, tableName);
        String sql = "select table_comment from information_schema.tables where table_schema = ? and table_name = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, qn.database());
            ps.setString(2, qn.object());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? blankToEmpty(rs.getString(1)) : "";
            }
        }
    }

    @Override
    public Map<String, List<ColumnsInfo>> getColumnsForLobCheck(
            Connection conn, String databaseName, List<String> tableNames) throws SQLException {
        Map<String, List<ColumnsInfo>> columnsByLowerTable = new HashMap<>();
        List<String> bareNames = new ArrayList<>();
        Set<String> seenBares = new HashSet<>();
        for (String tableName : tableNames == null ? List.<String>of() : tableNames) {
            String bare = MetadataRepository.unqualifiedTableName(tableName);
            String lower = bare.toLowerCase(Locale.ROOT);
            columnsByLowerTable.computeIfAbsent(lower, k -> new ArrayList<>());
            if (!bare.isEmpty() && seenBares.add(lower)) {
                bareNames.add(bare);
            }
        }
        String db = currentDatabase(conn, databaseName);
        final int chunkSize = 200;
        for (int start = 0; start < bareNames.size(); start += chunkSize) {
            List<String> chunk = bareNames.subList(start, Math.min(start + chunkSize, bareNames.size()));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            String sql = "select table_name, column_name, data_type, column_type, character_maximum_length, "
                    + "numeric_precision, numeric_scale, extra, generation_expression, ordinal_position from information_schema.columns "
                    + "where table_schema = ? and table_name in (" + placeholders + ") order by table_name, ordinal_position";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, db);
                for (int i = 0; i < chunk.size(); i++) {
                    ps.setString(i + 2, chunk.get(i));
                }
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        List<ColumnsInfo> list = columnsByLowerTable.get(
                                rs.getString("table_name").trim().toLowerCase(Locale.ROOT));
                        if (list == null) {
                            continue;
                        }
                        ColumnsInfo ci = new ColumnsInfo();
                        ci.setColName(rs.getString("column_name"));
                        ci.setGenerationExpression(blankToEmpty(rs.getString("generation_expression")));
                        ci.setColNo(rs.getInt("ordinal_position"));
                        String extra = blankToEmpty(rs.getString("extra")).toUpperCase(Locale.ROOT);
                        if (extra.contains("STORED GENERATED")) {
                            ci.setGenerationStorage("STORED");
                        } else if (extra.contains("VIRTUAL GENERATED")) {
                            ci.setGenerationStorage("VIRTUAL");
                        }
                        if (isGeneratedColumnExtra(extra, ci.getGenerationExpression())) {
                            ci.setGeneratedColumn(true);
                        }
                        String columnType = blankToEmpty(rs.getString("column_type"));
                        if (!columnType.isEmpty()) {
                            applyMysqlColumnTypeFromDefinition(ci, columnType);
                        } else {
                            ci.setColType(blankToEmpty(rs.getString("data_type")).toUpperCase(Locale.ROOT));
                            int length = firstPositive(rs.getLong("character_maximum_length"),
                                    rs.getLong("numeric_precision"));
                            ci.setColLength(length);
                            ci.setTypeP(length);
                            ci.setTypeS(Math.max(rs.getInt("numeric_scale"), 0));
                        }
                        list.add(ci);
                    }
                }
            }
        }
        Map<String, List<ColumnsInfo>> result = new LinkedHashMap<>();
        for (String tableName : tableNames == null ? List.<String>of() : tableNames) {
            String key = MetadataRepository.unqualifiedTableName(tableName)
                    .toLowerCase(Locale.ROOT);
            result.put(tableName, columnsByLowerTable.getOrDefault(key, List.of()));
        }
        return result;
    }

    /** MySQL EXTRA 中 DEFAULT_GENERATED 仅表示列默认值（如 DEFAULT CURRENT_TIMESTAMP），不是生成列。 */
    static boolean isGeneratedColumnExtra(String extraUpper, String generationExpression) {
        return extraUpper != null
                && (extraUpper.contains("STORED GENERATED") || extraUpper.contains("VIRTUAL GENERATED"))
                || generationExpression != null && !generationExpression.isBlank();
    }

    @Override
    public ArrayList<ColumnsInfo> getColumns(Connection conn, String tableName) throws SQLException {
        QualifiedName qn = qualify(conn, tableName);
        Set<String> pks = new LinkedHashSet<>(getPrimaryKeyColumns(conn, tableName));
        ArrayList<ColumnsInfo> columns = new ArrayList<>();
        String sql = """
                select ordinal_position, column_name, data_type, column_type, character_maximum_length,
                       numeric_precision, numeric_scale, is_nullable, column_default, column_comment,
                       extra, generation_expression
                from information_schema.columns
                where table_schema = ? and table_name = ?
                order by ordinal_position
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, qn.database());
            ps.setString(2, qn.object());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ColumnsInfo column = new ColumnsInfo();
                    String name = rs.getString("column_name");
                    column.setColNo(rs.getInt("ordinal_position"));
                    column.setColName(name);
                    String columnType = blankToEmpty(rs.getString("column_type"));
                    if (!columnType.isEmpty()) {
                        applyMysqlColumnTypeFromDefinition(column, columnType);
                    } else {
                        column.setColType(blankToEmpty(rs.getString("data_type")).toUpperCase(Locale.ROOT));
                        int length = firstPositive(rs.getLong("character_maximum_length"), rs.getLong("numeric_precision"));
                        column.setColLength(length);
                        column.setTypeP(length);
                        column.setTypeS(Math.max(rs.getInt("numeric_scale"), 0));
                    }
                    column.setIsNullable("YES".equalsIgnoreCase(rs.getString("is_nullable")));
                    column.setIsPK(pks.contains(name.toLowerCase(Locale.ROOT)));
                    column.setColDef(rs.getString("column_default"));
                    column.setColComm(blankToEmpty(rs.getString("column_comment")));
                    column.setGenerationExpression(
                            blankToEmpty(rs.getString("generation_expression")));
                    String extra = blankToEmpty(rs.getString("extra")).toUpperCase(Locale.ROOT);
                    if (extra.contains("STORED GENERATED")) {
                        column.setGenerationStorage("STORED");
                    } else if (extra.contains("VIRTUAL GENERATED")) {
                        column.setGenerationStorage("VIRTUAL");
                    }
                    column.setGeneratedColumn(isGeneratedColumnExtra(extra, column.getGenerationExpression()));
                    boolean autoIncrement = blankToEmpty(rs.getString("extra")).toLowerCase(Locale.ROOT).contains("auto_increment")
                            || blankToEmpty(rs.getString("column_type")).toLowerCase(Locale.ROOT).contains("auto_increment")
                            || isAutoIncrementColumn(conn, qn.database(), qn.object(), name);
                    column.setIsAutoincrement(autoIncrement);
                    columns.add(column);
                }
            }
        }
        return columns;
    }

    private static boolean isAutoIncrementColumn(Connection conn, String database, String table, String column) {
        if (conn == null || table == null || column == null) {
            return false;
        }
        try (ResultSet rs = conn.getMetaData().getColumns(database, null, table, column)) {
            while (rs.next()) {
                String value = rs.getString("IS_AUTOINCREMENT");
                if ("YES".equalsIgnoreCase(value)) {
                    return true;
                }
            }
        } catch (SQLException ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        return false;
    }

    @Override
    public List<Index> getIndexes(Connection conn, String databaseName) throws SQLException {
        String db = currentDatabase(conn, databaseName);
        String sql = INDEX_ROWS_SQL + " order by table_name, index_name";
        List<Index> indexes = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Index index = new Index(rs.getString("index_name"));
                    index.setDatabase(rs.getString("table_schema"));
                    index.setTabname(rs.getString("table_name"));
                    index.setTableName(rs.getString("table_name"));
                    index.setIndexOwner(rs.getString("table_schema"));
                    index.setCols(blankToEmpty(rs.getString("columns")));
                    index.setIdxtype(rs.getInt("non_unique") == 0 ? "UNIQUE" : "NONUNIQUE");
                    index.setIsdisabled(false);
                    indexes.add(index);
                }
            }
        }
        return indexes;
    }

    @Override
    public List<MetadataObjectRef> getObjectReferences(Connection conn, String databaseName,
                                                        MetadataObjectKind kind) throws SQLException {
        String db = currentDatabase(conn, databaseName);
        SqlRunner runner = new SqlRunner(conn, 30);
        return switch (kind) {
            case TABLE -> runner.query("""
                    SELECT table_name
                    FROM information_schema.tables
                    WHERE table_schema = ?
                      AND table_type = 'BASE TABLE'
                    ORDER BY table_name
                    """, List.of(db), rs -> new MetadataObjectRef(rs.getString(1)));
            case VIEW -> runner.query("""
                    SELECT table_name
                    FROM information_schema.tables
                    WHERE table_schema = ?
                      AND table_type = 'VIEW'
                    ORDER BY table_name
                    """, List.of(db), rs -> new MetadataObjectRef(rs.getString(1)));
            case TRIGGER -> runner.query("""
                    SELECT trigger_name,
                           event_object_table AS table_name
                    FROM information_schema.triggers
                    WHERE trigger_schema = ?
                    ORDER BY event_object_table, trigger_name
                    """, List.of(db),
                    rs -> new MetadataObjectRef(
                            rs.getString("trigger_name"), rs.getString("table_name")));
            case FUNCTION -> routineReferences(runner, db, "FUNCTION");
            case PROCEDURE -> routineReferences(runner, db, "PROCEDURE");
            case INDEX -> runner.query(INDEX_REFS_SQL, List.of(db),
                    rs -> new MetadataObjectRef(
                            rs.getString("index_name"), rs.getString("table_name")));
            case FOREIGN_KEY -> getForeignKeyReferences(conn, db);
            case SYSTEM_TABLE, SEQUENCE, SYNONYM, PACKAGE,
                    TYPE, QUEUE, JOB, RECYCLE_BIN -> List.of();
            default -> MetadataRepository.super.getObjectReferences(conn, databaseName, kind);
        };
    }

    private List<MetadataObjectRef> routineReferences(SqlRunner runner, String database,
                                                       String routineType)
            throws SQLException {
        return runner.query("""
                SELECT routine_name
                FROM information_schema.routines
                WHERE routine_schema = ?
                  AND routine_type = ?
                ORDER BY routine_name
                """, List.of(database, routineType),
                rs -> new MetadataObjectRef(rs.getString(1)));
    }

    @Override
    public int getIndexCount(Connection conn) throws SQLException {
        return getIndexCount(conn, null);
    }

    @Override
    public int getIndexCount(Connection conn, String databaseName) throws SQLException {
        String db = currentDatabase(conn, databaseName);
        try (PreparedStatement ps = conn.prepareStatement(INDEX_COUNT_SQL)) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    @Override
    public String getIndexSize(Connection conn) throws SQLException {
        return getIndexSize(conn, null);
    }

    @Override
    public String getIndexSize(Connection conn, String databaseName) throws SQLException {
        String sql = "select coalesce(sum(index_length), 0) from information_schema.tables where table_schema = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, currentDatabase(conn, databaseName));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? formatBytes(rs.getLong(1)) : "";
            }
        }
    }

    @Override
    public Index getIndex(Connection conn, String databaseName, String indexName) throws SQLException {
        for (Index index : getIndexes(conn, databaseName)) {
            if (index.getName().equalsIgnoreCase(objectName(indexName))) {
                return index;
            }
        }
        return new Index(objectName(indexName));
    }

    @Override public int getSequenceCount(Connection conn) { return 0; }
    @Override public List<Sequence> getSequences(Connection conn, String databaseName) { return List.of(); }
    @Override public int getSynonymCount(Connection conn) { return 0; }
    @Override public List<Synonym> getSynonyms(Connection conn, String databaseName) { return List.of(); }

    @Override
    public int getTriggerCount(Connection conn) throws SQLException {
        return getTriggerCount(conn, null);
    }

    @Override
    public int getTriggerCount(Connection conn, String databaseName) throws SQLException {
        String sql = "select count(*) from information_schema.triggers where trigger_schema = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, currentDatabase(conn, databaseName));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    @Override
    public List<Trigger> getTriggers(Connection conn, String databaseName) throws SQLException {
        return queryTriggers(conn, databaseName, null);
    }

    @Override
    public List<Trigger> getTableTriggers(Connection conn, String databaseName, String tableName) throws SQLException {
        return queryTriggers(conn, databaseName, tableName);
    }

    private List<Trigger> queryTriggers(Connection conn, String databaseName, String tableName) throws SQLException {
        String db = currentDatabase(conn, databaseName);
        String sql = """
                select trigger_name, event_object_table, action_timing, event_manipulation
                from information_schema.triggers
                where trigger_schema = ?
                order by trigger_name
                """;
        boolean filterTable = tableName != null && !tableName.isBlank();
        if (filterTable) {
            sql = sql.replace("where trigger_schema = ?", "where trigger_schema = ? and lower(event_object_table) = lower(?)");
        }
        List<Trigger> triggers = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            if (filterTable) ps.setString(2, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Trigger trigger = new Trigger(rs.getString("trigger_name"));
                    trigger.setDatabase(db);
                    trigger.setTableName(rs.getString("event_object_table"));
                    trigger.setTriggerType(rs.getString("action_timing") + " " + rs.getString("event_manipulation"));
                    trigger.setIsdisabled(false);
                    triggers.add(trigger);
                }
            }
        }
        return triggers;
    }

    @Override
    public Trigger getTrigger(Connection conn, String databaseName, String triggerName) throws SQLException {
        for (Trigger trigger : getTriggers(conn, databaseName)) {
            if (trigger.getName().equalsIgnoreCase(objectName(triggerName))) {
                return trigger;
            }
        }
        return new Trigger(objectName(triggerName));
    }

    @Override
    public int getViewCount(Connection conn) throws SQLException {
        return getViewCount(conn, null);
    }

    @Override
    public int getViewCount(Connection conn, String databaseName) throws SQLException {
        return countObjects(conn, currentDatabase(conn, databaseName), "VIEW");
    }

    @Override
    public List<View> getViews(Connection conn, String databaseName) throws SQLException {
        String db = currentDatabase(conn, databaseName);
        String sql = """
                select table_name, create_time
                from information_schema.tables
                where table_schema = ? and table_type = 'VIEW'
                order by table_name
                """;
        List<View> views = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    View view = new View(rs.getString("table_name"));
                    view.setDbname(db);
                    view.setOwner(db);
                    view.setCreateTime(blankToEmpty(rs.getString("create_time")));
                    views.add(view);
                }
            }
        }
        return views;
    }

    @Override public int getSystemDualTabId(Connection conn) { return 0; }
    @Override public boolean hasSysProcTypeColumn(Connection conn) { return false; }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType) throws SQLException {
        return getFunctionCount(conn, filterType, null);
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType, String databaseName) throws SQLException {
        String sql = "select count(*) from information_schema.routines where routine_schema = ? and routine_type = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, currentDatabase(conn, databaseName));
            ps.setString(2, "FUNCTION");
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    @Override
    public List<Function> getFunctions(Connection conn, String databaseName, boolean filterType) throws SQLException {
        String db = currentDatabase(conn, databaseName);
        String sql = """
                select routine_name
                from information_schema.routines
                where routine_schema = ? and routine_type = 'FUNCTION'
                order by routine_name
                """;
        List<Function> functions = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Function function = new Function(rs.getString("routine_name"));
                    function.setDatabase(db);
                    function.setOwner(db);
                    functions.add(function);
                }
            }
        }
        return functions;
    }

    @Override
    public int getProcedureCount(Connection conn, boolean filterType) throws SQLException {
        return getProcedureCount(conn, filterType, null);
    }

    @Override
    public int getProcedureCount(Connection conn, boolean filterType, String databaseName) throws SQLException {
        String sql = "select count(*) from information_schema.routines where routine_schema = ? and routine_type = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, currentDatabase(conn, databaseName));
            ps.setString(2, "PROCEDURE");
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    @Override
    public List<Procedure> getProcedures(Connection conn, String databaseName, boolean filterType) throws SQLException {
        String db = currentDatabase(conn, databaseName);
        String sql = """
                select routine_name
                from information_schema.routines
                where routine_schema = ? and routine_type = 'PROCEDURE'
                order by routine_name
                """;
        List<Procedure> procedures = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Procedure procedure = new Procedure(rs.getString("routine_name"));
                    procedure.setDatabase(db);
                    procedure.setOwner(db);
                    procedures.add(procedure);
                }
            }
        }
        return procedures;
    }

    @Override public int getPackageCount(Connection conn) { return 0; }
    @Override public List<DBPackage> getPackages(Connection conn, String databaseName) { return List.of(); }
    @Override public List<String> getStorageSpacesForCreateDatabase(Connection conn) { return List.of(); }

    @Override
    public void changeDatabase(Connection conn, String databaseName) throws SQLException {
        setDatabase(conn, databaseName);
    }

    @Override
    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        if (conn != null && databaseName != null && !databaseName.isBlank()) {
            conn.setCatalog(databaseName.trim());
        }
    }

    @Override
    public List<String> getIndexColumnsForTable(Connection conn, String tableName) throws SQLException {
        QualifiedName qn = qualify(conn, tableName);
        String sql = """
                select distinct column_name
                from information_schema.statistics
                where table_schema = ? and table_name = ?
                order by column_name
                """;
        List<String> columns = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, qn.database());
            ps.setString(2, qn.object());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    columns.add(rs.getString(1));
                }
            }
        }
        return columns;
    }

    @Override
    public List<String> getPrimaryKeyColumns(Connection conn, String tableName) throws SQLException {
        QualifiedName qn = qualify(conn, tableName);
        TreeMap<Integer, String> columns = new TreeMap<>();
        String sql = """
                select column_name, seq_in_index
                from information_schema.statistics
                where table_schema = ? and table_name = ? and index_name = 'PRIMARY'
                order by seq_in_index
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, qn.database());
            ps.setString(2, qn.object());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    columns.put(rs.getInt("seq_in_index"), rs.getString("column_name").toLowerCase(Locale.ROOT));
                }
            }
        }
        return new ArrayList<>(columns.values());
    }

    @Override
    public List<TableConstraint> getTableConstraints(Connection conn, String tableName)
            throws SQLException {
        QualifiedName qn = qualify(conn, tableName);
        Map<String, List<String>> uniqueColumns = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(SQL_TABLE_UNIQUE_CONSTRAINTS)) {
            ps.setString(1, qn.database());
            ps.setString(2, qn.object());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    uniqueColumns.computeIfAbsent(rs.getString(1), ignored -> new ArrayList<>())
                            .add(rs.getString(2));
                }
            }
        }
        List<TableConstraint> result = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : uniqueColumns.entrySet()) {
            result.add(new TableConstraint(entry.getKey(), entry.getValue(),
                    "UNIQUE (" + String.join(", ", entry.getValue()) + ")"));
        }
        try (PreparedStatement ps = conn.prepareStatement(SQL_TABLE_CHECK_CONSTRAINTS)) {
            ps.setString(1, qn.database());
            ps.setString(2, qn.object());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String clause = rs.getString(2);
                    if (clause != null && !clause.isBlank()) {
                        clause = normalizeCheckClause(clause);
                        String definition = clause.trim().startsWith("(")
                                ? "CHECK " + clause.trim() : "CHECK (" + clause.trim() + ")";
                        result.add(new TableConstraint(rs.getString(1), List.of(), definition));
                    }
                }
            }
        } catch (SQLException ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // MySQL 5.7 没有 information_schema.check_constraints，唯一约束仍可迁移。
        }
        return result;
    }

    /**
     * MySQL 8 returns charset introducers and escaped quotes in
     * information_schema.check_constraints.check_clause. They are not valid in
     * GBase 8s MySQL-mode DDL, so normalize them to portable SQL literals.
     */
    private static String normalizeCheckClause(String clause) {
        String normalized = clause.replace("\\'", "'");
        return normalized.replaceAll(
                "(?i)_(?:utf8mb4|utf8mb3|utf8|binary)(?=\\s*')", "");
    }

    private Table readTable(String db, ResultSet rs) throws SQLException {
        Table table = new Table(rs.getString("table_name"));
        table.setTableCatalog(db);
        table.setTableOwner(db);
        table.setTableTypeCode("BASE TABLE");
        table.setLockType(blankToEmpty(rs.getString("engine")));
        table.setCreateTime(blankToEmpty(rs.getString("create_time")));
        table.setTableComm(blankToEmpty(rs.getString("table_comment")));
        table.setNrows(Math.max(rs.getInt("table_rows"), 0));
        table.setTotalsize(formatBytes(rs.getLong("data_length") + rs.getLong("index_length")));
        table.setUsedsize(formatBytes(rs.getLong("data_length")));
        return table;
    }

    private int countObjects(Connection conn, String db, String tableType) throws SQLException {
        String sql = "select count(*) from information_schema.tables where table_schema = ? and table_type = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            ps.setString(2, tableType);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private String tableSize(Connection conn, String db, String tableType) throws SQLException {
        String sql = "select coalesce(sum(data_length + index_length), 0) from information_schema.tables where table_schema = ? and table_type = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, db);
            ps.setString(2, tableType);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? formatBytes(rs.getLong(1)) : "";
            }
        }
    }

    private QualifiedName qualify(Connection conn, String rawName) throws SQLException {
        String db = currentDatabase(conn, null);
        String name = objectName(rawName);
        if (rawName != null) {
            List<String> parts = splitName(rawName);
            if (parts.size() >= 2) {
                db = normalizeIdentifier(parts.get(parts.size() - 2));
                name = normalizeIdentifier(parts.get(parts.size() - 1));
            }
        }
        return new QualifiedName(db, name);
    }

    private String currentDatabase(Connection conn, String fallback) throws SQLException {
        if (fallback != null && !fallback.isBlank()) {
            return fallback.trim();
        }
        String catalog = conn == null ? "" : conn.getCatalog();
        return catalog == null || catalog.isBlank() ? "" : catalog.trim();
    }

    private static String objectName(String rawName) {
        if (rawName == null) {
            return "";
        }
        List<String> parts = splitName(rawName);
        return parts.isEmpty() ? "" : normalizeIdentifier(parts.get(parts.size() - 1));
    }

    private static List<String> splitName(String rawName) {
        List<String> parts = new ArrayList<>();
        if (rawName == null) {
            return parts;
        }
        StringBuilder current = new StringBuilder();
        boolean inBacktick = false;
        for (int i = 0; i < rawName.length(); i++) {
            char ch = rawName.charAt(i);
            if (ch == '`') {
                inBacktick = !inBacktick;
                current.append(ch);
            } else if (ch == '.' && !inBacktick) {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        if (!current.isEmpty()) {
            parts.add(current.toString());
        }
        return parts;
    }

    private static String normalizeIdentifier(String identifier) {
        String value = identifier == null ? "" : identifier.trim();
        if (value.startsWith("`") && value.endsWith("`") && value.length() >= 2) {
            value = value.substring(1, value.length() - 1).replace("``", "`");
        }
        return value;
    }

    private static String blankToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static List<User> getUsersFromPrivileges(Connection conn) throws SQLException {
        String sql = """
                select distinct grantee
                from information_schema.user_privileges
                order by grantee
                """;
        List<User> users = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                users.add(new User(normalizeAccountName(rs.getString("grantee"))));
            }
        }
        return users;
    }

    private static String toAccountName(String user, String host) {
        String userPart = user == null ? "" : user.trim();
        String hostPart = host == null || host.isBlank() ? "%" : host.trim();
        return userPart + "@" + hostPart;
    }

    private static String normalizeAccountName(String account) {
        String value = account == null ? "" : account.trim();
        if (value.isEmpty()) {
            return value;
        }
        int at = findAccountSeparator(value);
        if (at < 0) {
            return unquoteAccountPart(value) + "@%";
        }
        return unquoteAccountPart(value.substring(0, at)) + "@" + unquoteAccountPart(value.substring(at + 1));
    }

    private static int findAccountSeparator(String value) {
        boolean inQuote = false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\'') {
                boolean escaped = i + 1 < value.length() && value.charAt(i + 1) == '\'';
                if (escaped) {
                    i++;
                } else {
                    inQuote = !inQuote;
                }
            } else if (ch == '@' && !inQuote) {
                return i;
            }
        }
        return -1;
    }

    private static String unquoteAccountPart(String part) {
        String value = part == null ? "" : part.trim();
        if (value.startsWith("'") && value.endsWith("'") && value.length() >= 2) {
            return value.substring(1, value.length() - 1).replace("''", "'");
        }
        return value;
    }

    private static void applyMysqlColumnTypeFromDefinition(ColumnsInfo column, String columnType) {
        String normalized = columnType.trim();
        int open = normalized.indexOf('(');
        String basePart = open >= 0 ? normalized.substring(0, open).trim() : normalized;
        String baseWord = basePart.isEmpty() ? "" : basePart.split("\\s+")[0];
        String colType = baseWord.toUpperCase(Locale.ROOT);
        if (normalized.toUpperCase(Locale.ROOT).matches("(?s).*\\bUNSIGNED\\b.*")) {
            colType += " UNSIGNED";
        }
        column.setColType(colType);
        column.setColLength(0);
        column.setTypeP(0);
        column.setTypeS(0);
        if (open < 0) {
            return;
        }
        int close = normalized.indexOf(')', open);
        if (close <= open) {
            return;
        }
        String inside = normalized.substring(open + 1, close).trim();
        if (inside.isEmpty()) {
            return;
        }
        String[] parts = inside.split(",");
        int precision = parseUnsignedInt(parts[0].trim());
        boolean temporalFraction = switch (baseWord.toLowerCase(Locale.ROOT)) {
            case "datetime", "time", "timestamp" -> true;
            default -> false;
        };
        if (temporalFraction) {
            column.setTypeS(Math.max(precision, 0));
            return;
        }
        if (precision > 0) {
            column.setTypeP(precision);
            column.setColLength(precision);
        }
        if (parts.length > 1) {
            column.setTypeS(Math.max(parseUnsignedInt(parts[1].trim()), 0));
        }
    }

    private static int parseUnsignedInt(String value) {
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int firstPositive(long left, long right) {
        long result = left > 0 ? left : right;
        if (result <= 0) {
            return 0;
        }
        return result > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) result;
    }

    private static String formatBytes(long bytes) {
        if (bytes <= 0) {
            return "0 MB";
        }
        double mb = bytes / 1024d / 1024d;
        if (mb < 1024) {
            return String.format(Locale.ROOT, "%.2f MB", mb);
        }
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024d);
    }

    private record QualifiedName(String database, String object) {
    }
}
