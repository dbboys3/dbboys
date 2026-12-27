package com.dbboys.dialect.common;

import com.dbboys.core.MetadataRepository;
import com.dbboys.infra.db.SqlRunner;
import com.dbboys.model.*;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * Shared metadata implementation for the PostgreSQL family of dialects.
 * Uses {@code information_schema} and {@code pg_catalog} for all metadata queries.
 * Dialect differences are isolated behind the hook methods below.
 */
public abstract class PostgreSqlFamilyMetadataRepository implements MetadataRepository {
    private static final Logger log = LogManager.getLogger(PostgreSqlFamilyMetadataRepository.class);
    protected static final int DEFAULT_QUERY_TIMEOUT_SECONDS = 300;

    private static final String SQL_TABLE_UNIQUE_CHECK_CONSTRAINTS = """
            SELECT con.conname,
                   pg_catalog.pg_get_constraintdef(con.oid, true) AS definition,
                   COALESCE((
                       SELECT string_agg(att.attname, ',' ORDER BY k.ord)
                       FROM unnest(con.conkey) WITH ORDINALITY AS k(attnum, ord)
                       JOIN pg_catalog.pg_attribute att
                         ON att.attrelid = con.conrelid
                        AND att.attnum = k.attnum
                   ), '') AS constrained_columns
            FROM pg_catalog.pg_constraint con
            JOIN pg_catalog.pg_class rel ON rel.oid = con.conrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = rel.relnamespace
            WHERE n.nspname = ?
              AND rel.relname = ?
              AND con.contype IN ('u', 'c')
            ORDER BY con.conname
            """;

    // ------------------------------------------------------------------
    // Databases (real PG databases, tree level 1)
    // ------------------------------------------------------------------

    private static final String SQL_DATABASES = """
            SELECT
                d.datname,
                pg_catalog.pg_get_userbyid(d.datdba) AS owner,
                COALESCE(pg_catalog.obj_description(d.oid), '') AS comment,
                COALESCE(pg_catalog.pg_encoding_to_char(d.encoding), '') AS encoding,
                pg_catalog.pg_size_pretty(pg_catalog.pg_database_size(d.datname)) AS total_size
            FROM pg_catalog.pg_database d
            WHERE NOT d.datistemplate
              AND d.datallowconn
            ORDER BY d.datname
            """;

    // ------------------------------------------------------------------
    // Schemas of the current database (tree level 2)
    // ------------------------------------------------------------------

    private static final String SQL_SCHEMAS = """
            SELECT
                s.schema_name,
                pg_catalog.pg_get_userbyid(n.nspowner) AS owner
            FROM information_schema.schemata s
            JOIN pg_catalog.pg_namespace n ON n.nspname = s.schema_name
            ORDER BY s.schema_name
            """;

    private static final String SQL_SCHEMA_SIZE_SELECT = """
            SELECT
                n.nspname AS schema_name,
                pg_catalog.pg_size_pretty(
                    COALESCE(SUM(pg_catalog.pg_table_size(c.oid)), 0)
                ) AS total_size
            FROM pg_catalog.pg_namespace n
            LEFT JOIN pg_catalog.pg_class c ON c.relnamespace = n.oid
                AND c.relkind IN ('r', 'p')
            WHERE n.nspname IN (
            """;

    private static final String SQL_SCHEMA_INFO = """
            SELECT
                s.schema_name,
                pg_catalog.pg_get_userbyid(nspowner) AS owner,
                COALESCE(pg_catalog.obj_description(n.oid), '') AS comment,
                pg_catalog.pg_size_pretty(
                    COALESCE(SUM(pg_catalog.pg_table_size(c.oid)), 0)
                ) AS total_size
            FROM information_schema.schemata s
            JOIN pg_catalog.pg_namespace n ON n.nspname = s.schema_name
            LEFT JOIN pg_catalog.pg_class c ON c.relnamespace = n.oid
                AND c.relkind IN ('r', 'p')
            WHERE s.schema_name = ?
            GROUP BY s.schema_name, nspowner, n.oid
            """;

    // ------------------------------------------------------------------
    // Users
    // ------------------------------------------------------------------

    private static final String SQL_USERS = """
            SELECT usename AS username
            FROM pg_catalog.pg_user
            ORDER BY usename
            """;

    // ------------------------------------------------------------------
    // Tables
    // ------------------------------------------------------------------

    private static final String SQL_USER_TABLES = """
            SELECT
                t.table_schema,
                t.table_name,
                COALESCE(pg_catalog.obj_description(c.oid), '') AS table_comment,
                COALESCE(s.n_live_tup, 0) AS num_rows,
                pg_catalog.pg_size_pretty(pg_catalog.pg_total_relation_size(c.oid)) AS total_size,
                c.reltuples::bigint AS reltuples,
                c.relpages::bigint AS relpages
            FROM information_schema.tables t
            JOIN pg_catalog.pg_class c ON c.relname = t.table_name
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace AND n.nspname = t.table_schema
            LEFT JOIN pg_catalog.pg_stat_user_tables s ON s.relid = c.oid
            WHERE t.table_schema = ?
              AND t.table_type = 'BASE TABLE'
            ORDER BY t.table_name
            """;

    private static final String SQL_USER_TABLE_DETAIL = """
            SELECT
                t.table_schema,
                t.table_name,
                COALESCE(pg_catalog.obj_description(c.oid), '') AS table_comment,
                COALESCE(s.n_live_tup, 0) AS num_rows,
                pg_catalog.pg_size_pretty(pg_catalog.pg_total_relation_size(c.oid)) AS total_size
            FROM information_schema.tables t
            JOIN pg_catalog.pg_class c ON c.relname = t.table_name
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace AND n.nspname = t.table_schema
            LEFT JOIN pg_catalog.pg_stat_user_tables s ON s.relid = c.oid
            WHERE t.table_schema = ?
              AND t.table_name = ?
              AND t.table_type = 'BASE TABLE'
            """;

    private static final String SQL_USER_TABLES_COUNT = """
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = ?
              AND table_type = 'BASE TABLE'
            """;

    private static final String SQL_USER_TABLES_SIZE = """
            SELECT pg_catalog.pg_size_pretty(
                COALESCE(SUM(pg_catalog.pg_total_relation_size(c.oid)), 0)
            )
            FROM information_schema.tables t
            JOIN pg_catalog.pg_class c ON c.relname = t.table_name
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace AND n.nspname = t.table_schema
            WHERE t.table_schema = ?
              AND t.table_type = 'BASE TABLE'
            """;

    private static final String SQL_SYSTEM_TABLES = """
            SELECT
                t.schemaname AS table_schema,
                t.relname AS table_name,
                COALESCE(pg_catalog.obj_description(c.oid), '') AS table_comment,
                COALESCE(t.n_live_tup, 0) AS num_rows,
                pg_catalog.pg_size_pretty(pg_catalog.pg_total_relation_size(c.oid)) AS total_size
            FROM pg_catalog.pg_stat_all_tables t
            JOIN pg_catalog.pg_class c ON c.oid = t.relid
            WHERE t.schemaname = 'pg_catalog'
            ORDER BY t.relname
            """;

    private static final String SQL_SYSTEM_TABLES_COUNT = """
            SELECT COUNT(*)
            FROM pg_catalog.pg_stat_all_tables
            WHERE schemaname = 'pg_catalog'
            """;

    private static final String SQL_SYSTEM_TABLES_SIZE = """
            SELECT pg_catalog.pg_size_pretty(
                COALESCE(SUM(pg_catalog.pg_total_relation_size(relid)), 0)
            )
            FROM pg_catalog.pg_stat_all_tables
            WHERE schemaname = 'pg_catalog'
            """;

    // ------------------------------------------------------------------
    // Views
    // ------------------------------------------------------------------

    private static final String SQL_VIEWS = """
            SELECT
                t.table_schema,
                t.table_name
            FROM information_schema.tables t
            WHERE t.table_schema = ?
              AND t.table_type = 'VIEW'
            ORDER BY t.table_name
            """;

    private static final String SQL_VIEW_COUNT = """
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = ?
              AND table_type = 'VIEW'
            """;

    // ------------------------------------------------------------------
    // Columns (pg_attribute + format_type: exact type text incl. arrays/domains)
    // ------------------------------------------------------------------

    private static final String SQL_COLUMNS = """
            SELECT
                a.attname AS column_name,
                pg_catalog.format_type(a.atttypid, a.atttypmod) AS data_type,
                a.attnotnull AS not_null,
                COALESCE(pg_catalog.pg_get_expr(d.adbin, d.adrelid), '') AS column_default,
                a.attnum::int AS colno,
                COALESCE(pg_catalog.col_description(a.attrelid, a.attnum), '') AS col_comment,
                %s
            FROM pg_catalog.pg_attribute a
            JOIN pg_catalog.pg_class c ON c.oid = a.attrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            LEFT JOIN pg_catalog.pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum
            WHERE n.nspname = ?
              AND c.relname = ?
              AND c.relkind IN ('r', 'v', 'm', 'f', 'p')
              AND a.attnum > 0
              AND NOT a.attisdropped
            ORDER BY a.attnum
            """;

    private static final Pattern TYPE_PRECISION_SCALE_PATTERN =
            Pattern.compile("^(.*?)\\(\\s*(\\d+)(?:\\s+char)?(?:\\s*,\\s*(\\d+))?\\s*\\)(.*)$",
                    Pattern.CASE_INSENSITIVE);

    private static final String SQL_PRIMARY_KEY_COLUMNS = """
            SELECT a.attname
            FROM pg_catalog.pg_constraint con
            JOIN pg_catalog.pg_class c ON c.oid = con.conrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_catalog.pg_attribute a
              ON a.attrelid = c.oid
             AND a.attnum = ANY(con.conkey)
            WHERE con.contype = 'p'
              AND n.nspname = ?
              AND c.relname = ?
            ORDER BY array_position(con.conkey, a.attnum)
            """;

    // ------------------------------------------------------------------
    // Indexes
    // ------------------------------------------------------------------

    private static final String SQL_INDEXES = """
            SELECT
                n.nspname AS schemaname,
                c.relname AS tablename,
                ic.relname AS indexname,
                pg_catalog.pg_get_indexdef(i.indexrelid) AS indexdef,
                i.indisunique AS is_unique,
                i.indisprimary AS is_primary,
                i.indisclustered AS is_clustered,
                pg_catalog.pg_size_pretty(pg_catalog.pg_relation_size(i.indexrelid)) AS index_size
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class c ON c.oid = i.indrelid
            JOIN pg_catalog.pg_class ic ON ic.oid = i.indexrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ?
              AND NOT EXISTS (
                  SELECT 1
                  FROM pg_catalog.pg_constraint con
                  WHERE con.conindid = i.indexrelid
                    AND con.contype IN ('p', 'u')
              )
            ORDER BY ic.relname
            """;

    private static final String SQL_INDEX_REFERENCES = """
            SELECT ic.relname AS indexname,
                   c.relname AS tablename
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class c ON c.oid = i.indrelid
            JOIN pg_catalog.pg_class ic ON ic.oid = i.indexrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ?
              AND NOT EXISTS (
                  SELECT 1
                  FROM pg_catalog.pg_constraint con
                  WHERE con.conindid = i.indexrelid
                    AND con.contype IN ('p', 'u')
              )
            ORDER BY ic.relname
            """;

    private static final String SQL_INDEX_COUNT = """
            SELECT COUNT(*)
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class c ON c.oid = i.indrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ?
              AND NOT EXISTS (
                  SELECT 1
                  FROM pg_catalog.pg_constraint con
                  WHERE con.conindid = i.indexrelid
                    AND con.contype IN ('p', 'u')
              )
            """;

    private static final String SQL_INDEX_SIZE = """
            SELECT pg_catalog.pg_size_pretty(
                COALESCE(SUM(pg_catalog.pg_relation_size(i.indexrelid)), 0)
            )
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class c ON c.oid = i.indrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ?
              AND NOT EXISTS (
                  SELECT 1
                  FROM pg_catalog.pg_constraint con
                  WHERE con.conindid = i.indexrelid
                    AND con.contype IN ('p', 'u')
              )
            """;

    private static final String SQL_INDEX_DETAIL = """
            SELECT
                n.nspname AS schemaname,
                c.relname AS tablename,
                ic.relname AS indexname,
                pg_catalog.pg_get_indexdef(i.indexrelid) AS indexdef,
                i.indisunique AS is_unique,
                i.indisprimary AS is_primary,
                i.indisclustered AS is_clustered,
                pg_catalog.pg_size_pretty(pg_catalog.pg_relation_size(i.indexrelid)) AS index_size
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class c ON c.oid = i.indrelid
            JOIN pg_catalog.pg_class ic ON ic.oid = i.indexrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ?
              AND ic.relname = ?
              AND NOT EXISTS (
                  SELECT 1
                  FROM pg_catalog.pg_constraint con
                  WHERE con.conindid = i.indexrelid
                    AND con.contype IN ('p', 'u')
              )
            """;

    // ------------------------------------------------------------------
    // Sequences (cache value lives in pg_sequence, not information_schema)
    // ------------------------------------------------------------------

    private static final String SQL_SEQUENCES = """
            SELECT
                s.sequence_schema,
                s.sequence_name,
                s.data_type,
                s.minimum_value::text AS min_value,
                s.maximum_value::text AS max_value,
                s.increment::text AS increment,
                COALESCE(s.start_value::text, '') AS start_value,
                COALESCE(ps.seqcache::text, '1') AS cache_size,
                s.cycle_option
            FROM information_schema.sequences s
            LEFT JOIN pg_catalog.pg_class c ON c.relname = s.sequence_name AND c.relkind = 'S'
            LEFT JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace AND n.nspname = s.sequence_schema
            LEFT JOIN pg_catalog.pg_sequence ps ON ps.seqrelid = c.oid
            WHERE s.sequence_schema = ?
            ORDER BY s.sequence_name
            """;

    private static final String SQL_SEQUENCE_COUNT = """
            SELECT COUNT(*)
            FROM information_schema.sequences
            WHERE sequence_schema = ?
            """;

    protected String sequenceListSql() {
        return SQL_SEQUENCES;
    }

    // ------------------------------------------------------------------
    // Synonyms — PostgreSQL does not support synonyms
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // Functions & Procedures (pg_proc: one row per overload, no cross join)
    // ------------------------------------------------------------------

    private static final String SQL_ROUTINES = """
            SELECT
                n.nspname AS routine_schema,
                p.proname AS routine_name,
                pg_catalog.pg_get_userbyid(p.proowner) AS owner
            FROM pg_catalog.pg_proc p
            JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
            WHERE n.nspname = ?
              AND p.prokind = ?
            ORDER BY p.proname, p.oid
            """;

    private static final String SQL_ROUTINE_COUNT = """
            SELECT COUNT(DISTINCT p.proname)
            FROM pg_catalog.pg_proc p
            JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
            WHERE n.nspname = ?
              AND p.prokind = ?
            """;

    private static final String SQL_OBJECT_TYPES = """
            SELECT
                t.typname,
                pg_catalog.pg_get_userbyid(t.typowner) AS owner,
                t.typtype
            FROM pg_catalog.pg_type t
            JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
            WHERE n.nspname = ?
              AND t.typtype IN ('e', 'c', 'd')
              AND NOT EXISTS (
                  SELECT 1
                  FROM pg_catalog.pg_class c
                  WHERE c.oid = t.typrelid
                    AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S', 'z')
              )
            ORDER BY t.typname
            """;

    private static final String SQL_OBJECT_TYPE_COUNT = """
            SELECT COUNT(*)
            FROM pg_catalog.pg_type t
            JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
            WHERE n.nspname = ?
              AND t.typtype IN ('e', 'c', 'd')
              AND NOT EXISTS (
                  SELECT 1
                  FROM pg_catalog.pg_class c
                  WHERE c.oid = t.typrelid
                    AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S', 'z')
              )
            """;

    private static final String SQL_TABLE_FOLDER_SIZES = """
            SELECT
                pg_catalog.pg_size_pretty(
                    COALESCE(SUM(CASE WHEN n.nspname = ? THEN pg_catalog.pg_total_relation_size(c.oid) ELSE 0 END), 0)
                ) AS user_size,
                pg_catalog.pg_size_pretty(
                    COALESCE(SUM(CASE WHEN n.nspname = 'pg_catalog' THEN pg_catalog.pg_total_relation_size(c.oid) ELSE 0 END), 0)
                ) AS system_size
            FROM pg_catalog.pg_class c
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname IN (?, 'pg_catalog')
              AND c.relkind IN ('r', 'p')
            """;

    // ------------------------------------------------------------------
    // Triggers (grouped: information_schema has one row per event)
    // ------------------------------------------------------------------

    private static final String SQL_TRIGGERS = """
            SELECT
                t.trigger_schema,
                t.trigger_name,
                MAX(t.event_object_schema) AS table_schema,
                MAX(t.event_object_table) AS table_name,
                MAX(t.action_timing) || ' ' || string_agg(DISTINCT t.event_manipulation, ' OR ') AS trigger_type,
                MAX(t.action_statement) AS action_statement
            FROM information_schema.triggers t
            WHERE t.trigger_schema = ?
            GROUP BY t.trigger_schema, t.trigger_name
            ORDER BY t.trigger_name
            """;

    private static final String SQL_TRIGGER_COUNT = """
            SELECT COUNT(DISTINCT trigger_name)
            FROM information_schema.triggers
            WHERE trigger_schema = ?
            """;

    private static final String SQL_TRIGGER_DETAIL = """
            SELECT
                t.trigger_schema,
                t.trigger_name,
                MAX(t.event_object_table) AS table_name,
                MAX(t.action_timing) || ' ' || string_agg(DISTINCT t.event_manipulation, ' OR ') AS trigger_type,
                MAX(t.action_statement) AS action_statement
            FROM information_schema.triggers t
            WHERE UPPER(t.trigger_schema) = UPPER(?)
              AND UPPER(t.trigger_name) = UPPER(?)
            GROUP BY t.trigger_schema, t.trigger_name
            """;

    // ------------------------------------------------------------------
    // Table Comment
    // ------------------------------------------------------------------

    private static final String SQL_TABLE_COMMENT = """
            SELECT COALESCE(pg_catalog.obj_description(c.oid), '')
            FROM pg_catalog.pg_class c
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE c.relname = ?
              AND c.relkind IN ('r', 'v', 'm', 'f', 'p')
              AND n.nspname = current_schema()
            """;

    // ------------------------------------------------------------------
    // Index columns for table
    // ------------------------------------------------------------------

    private static final String SQL_INDEX_COLUMNS = """
            SELECT array_to_string(
                ARRAY(
                    SELECT pg_catalog.pg_get_indexdef(i.indexrelid, k.i::int, true)
                    FROM generate_series(1, i.indnatts) k(i)
                ), ','
            )
            FROM pg_catalog.pg_index i
            JOIN pg_catalog.pg_class c ON c.oid = i.indrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE c.relname = ?
              AND n.nspname = current_schema()
            LIMIT 1
            """;

    // ==================================================================
    // Implementations
    // ==================================================================

    @Override
    public List<User> getUsers(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_USERS, null, rs -> new User(rs.getString("username")));
    }

    @Override
    public boolean supportsUsers(Connect connect) {
        return true;
    }

    @Override
    public List<Database> getDatabases(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_DATABASES, null, rs -> {
            Database catalog = new Database(rs.getString("datname"));
            catalog.setDbOwner(blankToEmpty(rs.getString("owner")));
            catalog.setDbLog("");
            catalog.setDbUseGLU("");
            catalog.setDbLocale(blankToEmpty(rs.getString("encoding")));
            catalog.setDbSpace("");
            catalog.setDbSize(blankToEmpty(rs.getString("total_size")));
            catalog.setDbCreated("");
            return catalog;
        });
    }

    @Override
    public List<Schema> getSchemas(Connection conn) throws SQLException {
        return getSchemas(conn, true);
    }

    @Override
    public List<Schema> getSchemas(Connection conn, boolean includeSizes) throws SQLException {
        List<Schema> schemas = queryFilteredSchemas(conn);
        if (includeSizes) {
            populateSchemaSizes(conn, schemas);
        }
        return schemas;
    }

    @Override
    public List<String> getSchemaNames(Connection conn) throws SQLException {
        List<Schema> schemas = queryFilteredSchemas(conn);
        List<String> names = new java.util.ArrayList<>(schemas.size());
        for (Schema schema : schemas) {
            if (schema != null && schema.getName() != null && !schema.getName().isBlank()) {
                names.add(schema.getName());
            }
        }
        return names;
    }

    private List<Schema> queryFilteredSchemas(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return filterSchemaList(runner.query(SQL_SCHEMAS, null, rs -> {
            Schema schema = new Schema(rs.getString("schema_name"));
            schema.setDbOwner(blankToEmpty(rs.getString("owner")));
            schema.setDbLog("");
            schema.setDbUseGLU("");
            schema.setDbLocale("");
            schema.setDbSpace("");
            schema.setDbSize("");
            schema.setDbCreated("");
            return schema;
        }));
    }

    protected List<Schema> filterSchemaList(List<Schema> schemas) {
        return schemas;
    }

    private void populateSchemaSizes(Connection conn, List<Schema> schemas) throws SQLException {
        if (schemas == null || schemas.isEmpty()) {
            return;
        }
        StringBuilder placeholders = new StringBuilder();
        List<Object> params = new java.util.ArrayList<>(schemas.size());
        for (int i = 0; i < schemas.size(); i++) {
            if (i > 0) {
                placeholders.append(", ");
            }
            placeholders.append('?');
            params.add(schemas.get(i).getName());
        }
        String sql = SQL_SCHEMA_SIZE_SELECT + placeholders + ") GROUP BY n.nspname";
        java.util.Map<String, String> sizes = new java.util.HashMap<>();
        for (Schema row : new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS).query(sql, params,
                rs -> {
                    Schema s = new Schema(rs.getString("schema_name"));
                    s.setDbSize(blankToEmpty(rs.getString("total_size")));
                    return s;
                })) {
            sizes.put(row.getName(), row.getDbSize());
        }
        for (Schema schema : schemas) {
            schema.setDbSize(sizes.getOrDefault(schema.getName(), ""));
        }
    }

    @Override
    public CatalogNode getDatabaseInfo(Connection conn, String databaseName) throws SQLException {
        if (databaseName == null || databaseName.isBlank()) {
            return new Database("");
        }
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        // 三层模型下本方法查询的是模式信息（SQL_SCHEMA_INFO），必须返回 Schema：
        // 树节点刷新后要靠 instanceof Schema + parentDb 保持“模式节点”身份，
        // 否则再次展开会被当成库节点而错误地去加载模式列表。
        return runner.queryOne(SQL_SCHEMA_INFO, List.of(databaseName), rs -> {
            Schema schema = new Schema(rs.getString("schema_name"));
            schema.setDbOwner(blankToEmpty(rs.getString("owner")));
            schema.setDbLog("");
            schema.setDbUseGLU("");
            schema.setDbLocale("");
            schema.setDbSpace("");
            schema.setDbSize(blankToEmpty(rs.getString("total_size")));
            schema.setDbCreated("");
            return schema;
        });
    }

    @Override
    public int getUserTablesCount(Connection conn) throws SQLException {
        return getUserTablesCount(conn, null);
    }

    @Override
    public int getUserTablesCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String schema = resolveSchemaName(conn, databaseName);
        Integer count = runner.queryOne(SQL_USER_TABLES_COUNT, List.of(schema), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public TableFolderSizes getTableFolderSizes(Connection conn, String databaseName) throws SQLException {
        String schema = resolveSchemaName(conn, databaseName);
        TableFolderSizes sizes = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS).queryOne(
                SQL_TABLE_FOLDER_SIZES, List.of(schema, schema),
                rs -> new TableFolderSizes(
                        blankToEmpty(rs.getString("user_size")),
                        blankToEmpty(rs.getString("system_size"))));
        return sizes == null ? new TableFolderSizes("0 bytes", "0 bytes") : sizes;
    }

    @Override
    public String getUserTablesSize(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String schema = databaseName != null && !databaseName.isBlank() ? databaseName : currentSchema(conn);
        String size = runner.queryOne(SQL_USER_TABLES_SIZE, List.of(schema), rs -> rs.getString(1));
        return size == null ? "0B" : size;
    }

    @Override
    public int getSystemTablesCount(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer count = runner.queryOne(SQL_SYSTEM_TABLES_COUNT, null, rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public String getSystemTablesSize(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String size = runner.queryOne(SQL_SYSTEM_TABLES_SIZE, null, rs -> rs.getString(1));
        return size == null ? "0B" : size;
    }

    @Override
    public List<SysTable> getSystemTables(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_SYSTEM_TABLES, null, rs -> {
            SysTable table = new SysTable(rs.getString("table_name"));
            table.setTableCatalog(rs.getString("table_schema"));
            table.setTableOwner("");
            table.setTableComm(blankToEmpty(rs.getString("table_comment")));
            table.setNrows(rs.getInt("num_rows"));
            table.setTotalsize(rs.getString("total_size"));
            return table;
        });
    }

    @Override
    public List<Table> getUserTables(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_USER_TABLES, List.of(databaseName), rs -> {
            Table table = new Table(rs.getString("table_name"));
            table.setTableCatalog(rs.getString("table_schema"));
            table.setTableOwner("");
            table.setTableComm(blankToEmpty(rs.getString("table_comment")));
            table.setNrows(rs.getInt("num_rows"));
            table.setTotalsize(rs.getString("total_size"));
            return table;
        });
    }

    @Override
    public List<MetadataObjectRef> getForeignKeyReferences(Connection conn, String databaseName)
            throws SQLException {
        String sql = """
                SELECT con.conname,
                       rel.relname
                FROM pg_catalog.pg_constraint con
                JOIN pg_catalog.pg_class rel
                  ON rel.oid = con.conrelid
                JOIN pg_catalog.pg_namespace ns
                  ON ns.oid = rel.relnamespace
                WHERE con.contype = 'f'
                  AND ns.nspname = ?
                ORDER BY rel.relname, con.conname
                """;
        return new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS)
                .query(sql, List.of(resolveSchemaName(conn, databaseName)),
                        rs -> new MetadataObjectRef(
                                rs.getString("conname"),
                                rs.getString("relname")))
                .stream()
                .filter(ref -> ref.name() != null && !ref.name().isBlank())
                .toList();
    }

    @Override
    public Table getTable(Connection conn, String databaseName, String tableName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.queryOne(SQL_USER_TABLE_DETAIL, List.of(databaseName, tableName), rs -> {
            Table table = new Table(rs.getString("table_name"));
            table.setTableCatalog(rs.getString("table_schema"));
            table.setTableOwner("");
            table.setTableComm(blankToEmpty(rs.getString("table_comment")));
            table.setNrows(rs.getInt("num_rows"));
            table.setTotalsize(rs.getString("total_size"));
            return table;
        });
    }

    @Override
    public String getTableComment(Connection conn, String tableName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String comment = runner.queryOne(SQL_TABLE_COMMENT, List.of(tableName), rs -> rs.getString(1));
        return comment == null ? "" : comment;
    }

    @Override
    public ArrayList<ColumnsInfo> getColumns(Connection conn, String tableName) throws SQLException {
        String schema = currentSchema(conn);
        // Parse schema.table if qualified
        String lookupSchema = schema;
        String lookupTable = tableName;
        if (tableName != null && tableName.contains(".")) {
            int dot = tableName.lastIndexOf('.');
            lookupSchema = tableName.substring(0, dot);
            lookupTable = tableName.substring(dot + 1);
        }
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        boolean attGeneratedSupported = hasPgAttributeColumn(conn, "attgenerated");
        ArrayList<ColumnsInfo> result = new ArrayList<>(runner.query(SQL_COLUMNS.formatted(generationColumnsFragment(conn)), List.of(lookupSchema, lookupTable), rs -> {
            ColumnsInfo col = new ColumnsInfo();
            col.setColName(rs.getString("column_name"));
            String[] typeParts = splitTypePrecisionScale(rs.getString("data_type"));
            col.setColType(typeParts[0]);
            col.setTypeP(Integer.parseInt(typeParts[1]));
            col.setTypeS(Integer.parseInt(typeParts[2]));
            col.setColNo(rs.getInt("colno"));
            col.setIsNullable(!rs.getBoolean("not_null"));
            col.setColComm(blankToEmpty(rs.getString("col_comment")));
            col.setColDef(blankToEmpty(rs.getString("column_default")));
            String identityFlag = rs.getString("identity_flag");
            String colDefLower = col.getColDef() == null ? "" : col.getColDef().trim().toLowerCase(java.util.Locale.ROOT);
            col.setIsAutoincrement((identityFlag != null && !identityFlag.isBlank()) || colDefLower.startsWith("nextval("));
            applyGenerationInfo(col, rs);
            return col;
        }));
        if (!attGeneratedSupported) {
            applyInformationSchemaGeneratedColumns(conn, lookupSchema, lookupTable, result);
        }
        return result;
    }

    private void applyInformationSchemaGeneratedColumns(
            Connection conn, String schema, String table, List<ColumnsInfo> columns) {
        if (columns == null || columns.isEmpty()) return;
        String sql = """
                SELECT column_name, generation_expression
                FROM information_schema.columns
                WHERE table_schema = ? AND table_name = ? AND is_generated = 'ALWAYS'
                """;
        try {
            Map<String, String> exprByName = new HashMap<>();
            List<String[]> rows = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS).query(sql, List.of(schema, table),
                    rs -> new String[]{rs.getString("column_name"), rs.getString("generation_expression")});
            for (String[] row : rows) {
                if (row[0] != null) exprByName.put(row[0], row[1]);
            }
            for (ColumnsInfo col : columns) {
                String expr = exprByName.get(col.getColName());
                if (expr != null && !expr.isBlank()) {
                    col.setGenerationExpression(expr);
                    col.setGeneratedColumn(true);
                    col.setGenerationStorage("STORED");
                }
            }
        } catch (SQLException e) {
            log.debug("information_schema generated column lookup skipped: {}", e.getMessage());
        }
    }

    private static final int LOB_CHECK_IN_CHUNK = 200;
    private static final Map<Connection, Map<String, Boolean>> PG_ATTR_COLUMN_CACHE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static boolean hasPgAttributeColumn(Connection conn, String columnName) {
        Map<String, Boolean> perConn = PG_ATTR_COLUMN_CACHE.computeIfAbsent(conn, k -> new HashMap<>());
        synchronized (perConn) {
            Boolean cached = perConn.get(columnName);
            if (cached != null) return cached;
            boolean found = false;
            try (ResultSet rs = conn.getMetaData().getColumns(null, "pg_catalog", "pg_attribute", columnName)) {
                found = rs.next();
            } catch (Exception ignored) {}
            if (!found) {
                try (ResultSet rs = conn.getMetaData().getColumns(null, null, "pg_attribute", columnName)) {
                    found = rs.next();
                } catch (Exception ignored) {}
            }
            perConn.put(columnName, found);
            return found;
        }
    }

    private static String generationColumnsFragment(Connection conn) {
        String genPart = hasPgAttributeColumn(conn, "attgenerated")
                ? "a.attgenerated AS gen_flag, "
                    + "CASE WHEN a.attgenerated IS NOT NULL AND length(a.attgenerated) > 0 THEN pg_catalog.pg_get_expr(d.adbin, d.adrelid) ELSE NULL END AS gen_expr"
                : "NULL AS gen_flag, NULL AS gen_expr";
        String identityPart = hasPgAttributeColumn(conn, "attidentity")
                ? "a.attidentity AS identity_flag"
                : "'' AS identity_flag";
        return genPart + ", " + identityPart;
    }

    private static void applyGenerationInfo(ColumnsInfo col, java.sql.ResultSet rs) throws SQLException {
        String genExpr = rs.getString("gen_expr");
        String genFlag = rs.getString("gen_flag");
        if (genExpr != null && !genExpr.isBlank()) {
            col.setGenerationExpression(genExpr);
            col.setGeneratedColumn(true);
            if ("s".equalsIgnoreCase(genFlag)) {
                col.setGenerationStorage("STORED");
            } else if ("v".equalsIgnoreCase(genFlag)) {
                col.setGenerationStorage("VIRTUAL");
            }
        } else if (genFlag != null && !genFlag.isBlank()) {
            col.setGeneratedColumn(true);
            if (col.getColDef() != null && !col.getColDef().isBlank()) {
                col.setGenerationExpression(col.getColDef());
            }
            if (col.getGenerationStorage() == null || col.getGenerationStorage().isBlank()) {
                col.setGenerationStorage("STORED");
            }
        }
    }

    private static final String SQL_COLUMNS_FOR_LOB_CHECK = """
            SELECT c.relname AS table_name,
                   a.attname AS column_name,
                   pg_catalog.format_type(a.atttypid, a.atttypmod) AS data_type,
                   a.attnum::int AS colno,
                   %s
            FROM pg_catalog.pg_attribute a
            JOIN pg_catalog.pg_class c ON c.oid = a.attrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ?
              AND c.relname IN (%s)
              AND c.relkind IN ('r', 'v', 'm', 'f', 'p')
              AND a.attnum > 0
              AND NOT a.attisdropped
            ORDER BY c.relname, a.attnum
            """;

    @Override
    public Map<String, List<ColumnsInfo>> getColumnsForLobCheck(
            Connection conn, String databaseName, List<String> tableNames) throws SQLException {
        if (tableNames == null || tableNames.isEmpty()) {
            return Map.of();
        }
        try {
            String defaultSchema = currentSchema(conn);
            Map<String, List<ColumnsInfo>> columnsByQualifiedName = new LinkedHashMap<>();
            Map<String, List<String>> tablesBySchema = new LinkedHashMap<>();
            Map<String, String> keyByInputName = new LinkedHashMap<>();
            for (String tableName : tableNames) {
                if (tableName == null || tableName.isBlank()) {
                    continue;
                }
                String schema = defaultSchema;
                String table = tableName;
                int dot = tableName.lastIndexOf('.');
                if (dot >= 0) {
                    schema = tableName.substring(0, dot);
                    table = tableName.substring(dot + 1);
                }
                table = MetadataRepository.unqualifiedTableName(table);
                String key = schema + "." + table;
                keyByInputName.put(tableName, key);
                columnsByQualifiedName.computeIfAbsent(key, k -> new ArrayList<>());
                tablesBySchema.computeIfAbsent(schema, k -> new ArrayList<>()).add(table);
            }
            SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
            for (Map.Entry<String, List<String>> entry : tablesBySchema.entrySet()) {
                List<String> tables = entry.getValue();
                for (int start = 0; start < tables.size(); start += LOB_CHECK_IN_CHUNK) {
                    List<String> chunk = tables.subList(start, Math.min(start + LOB_CHECK_IN_CHUNK, tables.size()));
                    String placeholders = String.join(",", java.util.Collections.nCopies(chunk.size(), "?"));
                    List<Object> params = new ArrayList<>(chunk.size() + 1);
                    params.add(entry.getKey());
                    params.addAll(chunk);
                    runner.query(SQL_COLUMNS_FOR_LOB_CHECK.formatted(generationColumnsFragment(conn), placeholders), params, rs -> {
                        ColumnsInfo col = new ColumnsInfo();
                        col.setColName(rs.getString("column_name"));
                        String[] typeParts = splitTypePrecisionScale(rs.getString("data_type"));
                        col.setColType(typeParts[0]);
                        col.setTypeP(Integer.parseInt(typeParts[1]));
                        col.setTypeS(Integer.parseInt(typeParts[2]));
                        col.setColNo(rs.getInt("colno"));
                        applyGenerationInfo(col, rs);
                        List<ColumnsInfo> list = columnsByQualifiedName.get(
                                entry.getKey() + "." + rs.getString("table_name").trim());
                        if (list != null) {
                            list.add(col);
                        }
                        return col;
                    });
                }
            }
            Map<String, List<ColumnsInfo>> result = new LinkedHashMap<>();
            for (String tableName : tableNames) {
                if (tableName == null) {
                    continue;
                }
                result.put(tableName,
                        columnsByQualifiedName.getOrDefault(keyByInputName.get(tableName), List.of()));
            }
            return result;
        } catch (SQLException e) {
            log.warn("Batch LOB column query failed, fallback to per-table getColumns", e);
            return MetadataRepository.super.getColumnsForLobCheck(conn, databaseName, tableNames);
        }
    }

    /**
     * Splits a pg_catalog.format_type value like {@code character varying(50)}
     * or {@code numeric(10,2)} into {base type, precision, scale}. Types without
     * modifiers are returned unchanged with precision/scale 0.
     */
    private static String[] splitTypePrecisionScale(String formattedType) {
        if (formattedType == null) {
            return new String[]{"", "0", "0"};
        }
        Matcher matcher = TYPE_PRECISION_SCALE_PATTERN.matcher(formattedType.trim());
        if (matcher.matches()) {
            String baseType = (matcher.group(1) + matcher.group(4)).trim();
            String precision = matcher.group(2);
            String scale = matcher.group(3) == null ? "0" : matcher.group(3);
            return new String[]{baseType, precision, scale};
        }
        return new String[]{formattedType.trim(), "0", "0"};
    }

    @Override
    public List<String> getPrimaryKeyColumns(Connection conn, String tableName) throws SQLException {
        String[] parts = splitTableName(tableName, currentSchema(conn));
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_PRIMARY_KEY_COLUMNS, List.of(parts[0], parts[1]),
                rs -> rs.getString(1));
    }

    @Override
    public List<TableConstraint> getTableConstraints(Connection conn, String tableName)
            throws SQLException {
        String[] parts = splitTableName(tableName, currentSchema(conn));
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_TABLE_UNIQUE_CHECK_CONSTRAINTS, List.of(parts[0], parts[1]), rs -> {
            String columnsText = rs.getString("constrained_columns");
            List<String> columns = columnsText == null || columnsText.isBlank()
                    ? List.of()
                    : java.util.Arrays.stream(columnsText.split(","))
                    .map(String::trim).filter(value -> !value.isEmpty()).toList();
            return new TableConstraint(rs.getString("conname"), columns,
                    rs.getString("definition"));
        });
    }

    @Override
    public List<Index> getIndexes(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_INDEXES, List.of(databaseName), rs -> {
            Index index = new Index(rs.getString("indexname"));
            index.setDatabase(rs.getString("schemaname"));
            index.setTabname(rs.getString("tablename"));
            index.setIdxtype(rs.getBoolean("is_primary") ? "PRIMARY"
                    : rs.getBoolean("is_unique") ? "UNIQUE" : "NONUNIQUE");
            index.setUnique(rs.getBoolean("is_unique"));
            index.setIndexCluster(rs.getBoolean("is_clustered") ? "CLUSTERED" : "");
            index.setCols(indexColumnsFromDdl(rs.getString("indexdef")));
            index.setIsdisabled(false);
            index.setTotalsize(rs.getString("index_size"));
            return index;
        });
    }

    @Override
    public List<MetadataObjectRef> getObjectReferences(Connection conn, String databaseName,
                                                        MetadataObjectKind kind) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String schema = resolveSchemaName(conn, databaseName);
        return switch (kind) {
            case SYSTEM_TABLE -> runner.query("""
                    SELECT relname
                    FROM pg_catalog.pg_stat_all_tables
                    WHERE schemaname = 'pg_catalog'
                    ORDER BY relname
                    """, null, rs -> new MetadataObjectRef(rs.getString(1)));
            case TABLE -> runner.query("""
                    SELECT table_name
                    FROM information_schema.tables
                    WHERE table_schema = ?
                      AND table_type = 'BASE TABLE'
                    ORDER BY table_name
                    """, List.of(schema),
                    rs -> new MetadataObjectRef(rs.getString(1)));
            case VIEW -> runner.query("""
                    SELECT table_name
                    FROM information_schema.tables
                    WHERE table_schema = ?
                      AND table_type = 'VIEW'
                    ORDER BY table_name
                    """, List.of(schema),
                    rs -> new MetadataObjectRef(rs.getString(1)));
            case SEQUENCE -> runner.query("""
                    SELECT s.sequence_name
                    FROM information_schema.sequences s
                    WHERE s.sequence_schema = ?
                      AND NOT EXISTS (
                          SELECT 1
                          FROM pg_catalog.pg_class c
                          JOIN pg_catalog.pg_depend d ON d.objid = c.oid
                          WHERE c.relname = s.sequence_name
                            AND c.relkind = 'S'
                            AND d.deptype IN ('a', 'i')
                            AND d.refobjsubid > 0
                      )
                    ORDER BY s.sequence_name
                    """, List.of(schema),
                    rs -> new MetadataObjectRef(rs.getString("sequence_name")));
            case TRIGGER -> runner.query("""
                    SELECT trigger_name,
                           MAX(event_object_table) AS table_name
                    FROM information_schema.triggers
                    WHERE trigger_schema = ?
                    GROUP BY trigger_schema, trigger_name
                    ORDER BY trigger_name
                    """, List.of(schema),
                    rs -> new MetadataObjectRef(
                            rs.getString("trigger_name"), rs.getString("table_name")));
            case FUNCTION -> routineReferences(runner, schema, "f");
            case PROCEDURE -> routineReferences(runner, schema, "p");
            case TYPE -> runner.query("""
                    SELECT DISTINCT t.typname
                    FROM pg_catalog.pg_type t
                    JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
                    WHERE n.nspname = ?
                      AND t.typtype IN ('e', 'c', 'd')
                      AND NOT EXISTS (
                          SELECT 1
                          FROM pg_catalog.pg_class c
                          WHERE c.oid = t.typrelid
                            AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S', 'z')
                      )
                    ORDER BY t.typname
                    """, List.of(schema),
                    rs -> new MetadataObjectRef(rs.getString(1)));
            case INDEX -> runner.query(SQL_INDEX_REFERENCES, List.of(schema),
                    rs -> new MetadataObjectRef(
                            rs.getString("indexname"), rs.getString("tablename")));
            case FOREIGN_KEY -> getForeignKeyReferences(conn, schema);
            case PACKAGE -> getPackageReferences(conn, schema);
            case SYNONYM, QUEUE, JOB, RECYCLE_BIN -> List.of();
            default -> MetadataRepository.super.getObjectReferences(conn, databaseName, kind);
        };
    }

    private List<MetadataObjectRef> routineReferences(SqlRunner runner, String schema,
                                                       String routineKind) throws SQLException {
        return runner.query("""
                SELECT DISTINCT p.proname
                FROM pg_catalog.pg_proc p
                JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
                WHERE n.nspname = ?
                  AND p.prokind = ?
                ORDER BY p.proname
                """, List.of(schema, routineKind),
                rs -> new MetadataObjectRef(rs.getString(1)));
    }

    /** PostgreSQL has no packages; Kingbase overrides this hook with its catalog query. */
    protected List<MetadataObjectRef> getPackageReferences(Connection conn, String schema)
            throws SQLException {
        return List.of();
    }

    @Override
    public int getIndexCount(Connection conn) throws SQLException {
        return getIndexCount(conn, null);
    }

    @Override
    public int getIndexCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String schema = resolveSchemaName(conn, databaseName);
        Integer count = runner.queryOne(SQL_INDEX_COUNT, List.of(schema), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public String getIndexSize(Connection conn) throws SQLException {
        return getIndexSize(conn, null);
    }

    @Override
    public String getIndexSize(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String schema = resolveSchemaName(conn, databaseName);
        String size = runner.queryOne(SQL_INDEX_SIZE, List.of(schema), rs -> rs.getString(1));
        return size == null ? "0B" : size;
    }

    @Override
    public Index getIndex(Connection conn, String databaseName, String indexName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.queryOne(SQL_INDEX_DETAIL, List.of(databaseName, indexName), rs -> {
            Index index = new Index(rs.getString("indexname"));
            index.setDatabase(rs.getString("schemaname"));
            index.setTabname(rs.getString("tablename"));
            index.setIdxtype(rs.getBoolean("is_primary") ? "PRIMARY"
                    : rs.getBoolean("is_unique") ? "UNIQUE" : "NONUNIQUE");
            index.setUnique(rs.getBoolean("is_unique"));
            index.setIndexCluster(rs.getBoolean("is_clustered") ? "CLUSTERED" : "");
            index.setCols(indexColumnsFromDdl(rs.getString("indexdef")));
            index.setTotalsize(rs.getString("index_size"));
            return index;
        });
    }

    /**
     * 从 pg_get_indexdef 提取键列并去掉源 schema 和 USING btree。
     * 仅用于元数据字段填充；目标 DDL 仍统一由 IndexDdlConverter 生成。
     */
    private static String indexColumnsFromDdl(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return "";
        }
        java.util.regex.Matcher using = java.util.regex.Pattern
                .compile("(?i)\\bUSING\\s+[A-Za-z0-9_]+\\s*\\(").matcher(ddl);
        int open = using.find() ? using.end() - 1 : ddl.indexOf('(');
        if (open < 0) {
            return "";
        }
        int depth = 0;
        char quote = 0;
        for (int i = open; i < ddl.length(); i++) {
            char ch = ddl.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    if (i + 1 < ddl.length() && ddl.charAt(i + 1) == quote) {
                        i++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }
            if (ch == '\'' || ch == '"') {
                quote = ch;
            } else if (ch == '(') {
                depth++;
            } else if (ch == ')' && --depth == 0) {
                return ddl.substring(open + 1, i).trim();
            }
        }
        return "";
    }

    @Override
    public int getSequenceCount(Connection conn) throws SQLException {
        return getSequenceCount(conn, null);
    }

    @Override
    public int getSequenceCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String schema = resolveSchemaName(conn, databaseName);
        Integer count = runner.queryOne(SQL_SEQUENCE_COUNT, List.of(schema), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<Sequence> getSequences(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(sequenceListSql(), List.of(databaseName), rs -> {
            Sequence seq = new Sequence(rs.getString("sequence_name"));
            seq.setDatabase(rs.getString("sequence_schema"));
            seq.setMinValue(new BigInteger(rs.getString("min_value") != null
                    ? rs.getString("min_value") : "1"));
            seq.setMaxValue(new BigInteger(rs.getString("max_value") != null
                    ? rs.getString("max_value") : "9223372036854775807"));
            seq.setIncValue(new BigInteger(rs.getString("increment") != null
                    ? rs.getString("increment") : "1"));
            seq.setCache(rs.getString("cache_size") != null && !rs.getString("cache_size").isBlank()
                    ? Long.parseLong(rs.getString("cache_size")) : 1);
            return seq;
        });
    }

    @Override
    public int getSynonymCount(Connection conn) throws SQLException {
        return 0;
    }

    @Override
    public List<Synonym> getSynonyms(Connection conn, String databaseName) throws SQLException {
        return List.of();
    }

    @Override
    public int getTriggerCount(Connection conn) throws SQLException {
        return getTriggerCount(conn, null);
    }

    @Override
    public int getTriggerCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer count = runner.queryOne(SQL_TRIGGER_COUNT,
                List.of(resolveSchemaName(conn, databaseName)), rs -> rs.getInt(1));
        return count == null ? 0 : count;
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
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        boolean filterTable = tableName != null && !tableName.isBlank();
        String sql = filterTable
                ? SQL_TRIGGERS.replace("WHERE t.trigger_schema = ?", "WHERE t.trigger_schema = ? AND LOWER(t.event_object_table) = LOWER(?)")
                : SQL_TRIGGERS;
        return runner.query(sql, filterTable ? List.of(databaseName, tableName) : List.of(databaseName), rs -> {
            Trigger trigger = new Trigger(rs.getString("trigger_name"));
            trigger.setDatabase(rs.getString("trigger_schema"));
            trigger.setTableName(rs.getString("table_name"));
            trigger.setTriggerType(rs.getString("trigger_type"));
            return trigger;
        });
    }

    @Override
    public Trigger getTrigger(Connection conn, String databaseName, String triggerName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.queryOne(SQL_TRIGGER_DETAIL, List.of(databaseName, triggerName), rs -> {
            Trigger trigger = new Trigger(rs.getString("trigger_name"));
            trigger.setDatabase(rs.getString("trigger_schema"));
            trigger.setTableName(rs.getString("table_name"));
            trigger.setTriggerType(rs.getString("trigger_type"));
            return trigger;
        });
    }

    @Override
    public int getViewCount(Connection conn) throws SQLException {
        return getViewCount(conn, null);
    }

    @Override
    public int getViewCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer count = runner.queryOne(SQL_VIEW_COUNT,
                List.of(resolveSchemaName(conn, databaseName)), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<View> getViews(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_VIEWS, List.of(databaseName), rs -> {
            View view = new View(rs.getString("table_name"));
            view.setDbname(rs.getString("table_schema"));
            view.setOwner("");
            return view;
        });
    }

    @Override
    public int getSystemDualTabId(Connection conn) throws SQLException {
        return 0;
    }

    @Override
    public boolean hasSysProcTypeColumn(Connection conn) throws SQLException {
        return false;
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType) throws SQLException {
        return getFunctionCount(conn, filterType, null);
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer count = runner.queryOne(SQL_ROUTINE_COUNT,
                List.of(resolveSchemaName(conn, databaseName), "f"), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<Function> getFunctions(Connection conn, String databaseName, boolean filterType) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_ROUTINES, List.of(databaseName, "f"), rs -> {
            Function func = new Function(rs.getString("routine_name"));
            func.setDatabase(rs.getString("routine_schema"));
            func.setOwner(blankToEmpty(rs.getString("owner")));
            return func;
        });
    }

    @Override
    public int getObjectTypeCount(Connection conn, String databaseName) throws SQLException {
        Integer count = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS).queryOne(
                SQL_OBJECT_TYPE_COUNT, List.of(resolveSchemaName(conn, databaseName)), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<Type> getObjectTypes(Connection conn, String databaseName) throws SQLException {
        String schema = databaseName == null || databaseName.isBlank()
                ? currentSchema(conn) : databaseName;
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_OBJECT_TYPES, List.of(schema), rs -> {
            Type type = new Type(rs.getString("typname"));
            type.setDatabase(schema);
            type.setOwner(blankToEmpty(rs.getString("owner")));
            type.setTypeKind(typeKind(rs.getString("typtype")));
            return type;
        });
    }

    private static String typeKind(String typtype) {
        return switch (blankToEmpty(typtype)) {
            case "d" -> "DOMAIN";
            case "e" -> "ENUM";
            case "c" -> "COMPOSITE";
            default -> "";
        };
    }

    @Override
    public int getProcedureCount(Connection conn, boolean filterType) throws SQLException {
        return getProcedureCount(conn, filterType, null);
    }

    @Override
    public int getProcedureCount(Connection conn, boolean filterType, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer count = runner.queryOne(SQL_ROUTINE_COUNT,
                List.of(resolveSchemaName(conn, databaseName), "p"), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<Procedure> getProcedures(Connection conn, String databaseName, boolean filterType) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_ROUTINES, List.of(databaseName, "p"), rs -> {
            Procedure proc = new Procedure(rs.getString("routine_name"));
            proc.setDatabase(rs.getString("routine_schema"));
            proc.setOwner(blankToEmpty(rs.getString("owner")));
            return proc;
        });
    }

    @Override
    public int getPackageCount(Connection conn) throws SQLException {
        return 0;
    }

    @Override
    public List<DBPackage> getPackages(Connection conn, String databaseName) throws SQLException {
        return List.of();
    }

    @Override
    public List<String> getStorageSpacesForCreateDatabase(Connection conn) throws SQLException {
        return List.of();
    }

    @Override
    public void changeDatabase(Connection conn, String databaseName) throws SQLException {
        setDatabase(conn, databaseName);
    }

    @Override
    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        if (conn == null || databaseName == null || databaseName.isBlank()) {
            return;
        }
        // 库-模式-表模型：名称若是真实数据库，只能靠重连切换——
        // 抛出 25P01（方言归类为 RETRY_WITH_NEW_CONNECTION），
        // 由 ConnectionServiceImpl 的租约逻辑重连到目标库。
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String jdbcCatalog = null;
        try {
            jdbcCatalog = conn.getCatalog();
        } catch (Exception ignored) {
        }
        if (databaseName.equals(jdbcCatalog)) {
            return; // 已在目标库，避免重复查询 pg_database / current_database
        }
        Boolean isDatabase = runner.queryOne(
                "SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_database WHERE datname = ?)",
                List.of(databaseName), rs -> rs.getBoolean(1));
        if (Boolean.TRUE.equals(isDatabase)) {
            String current = jdbcCatalog != null && !jdbcCatalog.isBlank()
                    ? jdbcCatalog
                    : runner.queryOne("SELECT current_database()", null, rs -> rs.getString(1));
            if (databaseName.equals(current)) {
                return; // 已在目标库
            }
            throw new SQLException("cross-database switch requires reconnect: " + databaseName, "25P01");
        }
        // 否则按模式处理：search_path 切换
        String schema = databaseName.replace("\"", "\"\"");
        try (java.sql.Statement stmt = conn.createStatement()) {
            stmt.execute("SET search_path TO \"" + schema + "\"");
        }
    }

    @Override
    public List<String> getIndexColumnsForTable(Connection conn, String tableName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String result = runner.queryOne(SQL_INDEX_COLUMNS, List.of(tableName), rs -> rs.getString(1));
        if (result == null || result.isBlank()) {
            return List.of();
        }
        return List.of(result.split(","));
    }

    // ==================================================================
    // Helpers
    // ==================================================================

    protected String resolveSchemaName(Connection conn, String databaseName) throws SQLException {
        return databaseName != null && !databaseName.isBlank()
                ? databaseName.trim() : currentSchema(conn);
    }

    protected String currentSchema(Connection conn) throws SQLException {
        try {
            String schema = conn.getSchema();
            if (schema != null && !schema.isBlank()) {
                return schema;
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String schema = runner.queryOne("SELECT current_schema()", null, rs -> rs.getString(1));
        return schema != null && !schema.isBlank() ? schema : "public";
    }

    protected static String blankToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static String[] splitTableName(String tableName, String defaultSchema) {
        String raw = blankToEmpty(tableName);
        int split = -1;
        boolean quoted = false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '"') {
                quoted = !quoted;
            } else if (ch == '.' && !quoted) {
                split = i;
            }
        }
        String schema = split >= 0 ? unquoteIdentifier(raw.substring(0, split)) : defaultSchema;
        String table = unquoteIdentifier(split >= 0 ? raw.substring(split + 1) : raw);
        return new String[]{schema, table};
    }

    private static String unquoteIdentifier(String identifier) {
        String value = blankToEmpty(identifier);
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1).replace("\"\"", "\"");
        }
        return value;
    }
}
