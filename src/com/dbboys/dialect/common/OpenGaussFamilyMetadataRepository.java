package com.dbboys.dialect.common;

import com.dbboys.infra.db.SqlRunner;
import com.dbboys.model.Database;
import com.dbboys.model.Schema;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Shared metadata implementation for the openGauss family (openGauss, GBase 8c).
 * All metadata queries are PostgreSQL-compatible; this layer is the extension
 * point for openGauss-specific catalog differences.
 * <p>
 * 兼容模式（DBCOMPATIBILITY，建库属性、不可修改）：
 * 列库时随库带出（树节点提示信息 SQLMODE 字段）；
 * 迁移的类型映射以它为准（A→"Oracle"、B/M→"MySQL"，PG/C 返回 null 按 PG 系）。
 */
public abstract class OpenGaussFamilyMetadataRepository extends PostgreSqlFamilyMetadataRepository {

    private static final Set<String> EXCLUDED_SCHEMA_NAMES = Set.of(
            "blockchain", "coverage", "cstore", "db4ai", "dbe_perf",
            "dbe_pldebugger", "dbe_pldeveloper", "dbe_sql_util", "pkg_service",
            "snapshot", "sqladvisor", "xmltype");

    public static List<Schema> filterExcludedSchemas(Collection<Schema> schemas) {
        if (schemas == null || schemas.isEmpty()) {
            return List.of();
        }
        List<Schema> result = new ArrayList<>();
        for (Schema schema : schemas) {
            if (schema != null && (schema.getName() == null
                    || !EXCLUDED_SCHEMA_NAMES.contains(schema.getName().trim().toLowerCase(Locale.ROOT)))) {
                result.add(schema);
            }
        }
        return result;
    }

    private static final String SQL_SEQUENCES = """
            SELECT
                s.sequence_schema,
                s.sequence_name,
                s.data_type,
                s.minimum_value::text AS min_value,
                s.maximum_value::text AS max_value,
                s.increment::text AS increment,
                COALESCE(s.start_value::text, '') AS start_value,
                '1' AS cache_size,
                s.cycle_option
            FROM information_schema.sequences s
            WHERE s.sequence_schema = ?
            ORDER BY s.sequence_name
            """;

    private static final String SQL_DATABASES_WITH_COMPAT = """
            SELECT
                d.datname,
                pg_catalog.pg_get_userbyid(d.datdba) AS owner,
                COALESCE(pg_catalog.pg_encoding_to_char(d.encoding), '') AS encoding,
                pg_catalog.pg_size_pretty(pg_catalog.pg_database_size(d.datname)) AS total_size,
                d.datcompatibility
            FROM pg_catalog.pg_database d
            WHERE NOT d.datistemplate
              AND d.datallowconn
            ORDER BY d.datname
            """;

    private static final String SQL_CURRENT_DBCOMPATIBILITY =
            "SELECT datcompatibility FROM pg_database WHERE datname = current_database()";

    @Override
    protected String sequenceListSql() {
        return SQL_SEQUENCES;
    }

    @Override
    public List<Database> getDatabases(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_DATABASES_WITH_COMPAT, null, rs -> {
            Database catalog = new Database(rs.getString("datname"));
            catalog.setDbOwner(blankToEmpty(rs.getString("owner")));
            catalog.setDbLog("");
            catalog.setDbUseGLU("");
            catalog.setDbLocale(blankToEmpty(rs.getString("encoding")));
            catalog.setDbSpace("");
            catalog.setDbSize(blankToEmpty(rs.getString("total_size")));
            catalog.setDbCreated("");
            catalog.setDbSqlmode(OpenGaussCompatModes.displayName(rs.getString("datcompatibility")));
            return catalog;
        });
    }

    /** 兼容模式是库级属性（不随表变化），tableName 仅用于接口一致性。 */
    @Override
    public String getTableSqlMode(Connection conn, String tableName) throws SQLException {
        if (conn == null) {
            return null;
        }
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String mode = runner.queryOne(SQL_CURRENT_DBCOMPATIBILITY, List.of(), rs -> rs.getString(1));
        return OpenGaussCompatModes.mappingSqlMode(mode);
    }
}
