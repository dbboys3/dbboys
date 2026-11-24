package com.dbboys.dialect.kingbase;

import com.dbboys.core.SqlErrorPosition;
import com.dbboys.core.SqlErrorPositionCapability;
import com.dbboys.core.SqlModeCapability;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.common.ErrorPositionSupport;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * KingbaseES SQL execution repository.
 * Handles schema switching via {@code SET search_path} and {@code EXPLAIN}.
 * <p>
 * 实现 {@link SqlModeCapability}：把 initdb 时通过 --dbmode 固定的兼容模式
 * （database_mode：oracle/mysql/pg）作为 sqlmode 展示；该属性初始化实例后不可修改，故为只读。
 */
public final class KingbaseSqlexeRepository implements SqlexeRepository, SqlErrorPositionCapability, SqlModeCapability {

    private static final String SQL_DATABASE_MODE = "SHOW database_mode";

    @Override
    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        if (conn == null || databaseName == null || databaseName.isBlank()) {
            return;
        }
        String schema = databaseName.replace("\"", "\"\"");
        try (java.sql.Statement stmt = conn.createStatement()) {
            stmt.execute("SET search_path TO \"" + schema + "\"");
        }
    }

    @Override
    public boolean autoCommitsDdl() {
        return true;
    }

    @Override
    public List<String> getSqlModes(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(SQL_DATABASE_MODE)) {
            if (!rs.next()) {
                return List.of();
            }
            String mode = rs.getString(1);
            if (mode == null || mode.isBlank()) {
                return List.of();
            }
            return List.of("sqlmode=" + mode.trim().toLowerCase(java.util.Locale.ROOT));
        }
    }

    @Override
    public boolean supportsSqlModeChange() {
        return false;
    }

    @Override
    public void changeSqlMode(Connection conn, String sqlMode) throws SQLException {
        throw new UnsupportedOperationException("KingbaseES database_mode is fixed at initdb");
    }

    @Override
    public String detectSqlMode(String sql) {
        return null;
    }

    @Override
    public boolean autoCommitsDdl(String sqlMode) {
        return autoCommitsDdl();
    }

    @Override
    public String explain(Connection conn, String sql) throws SQLException {
        if (conn == null || sql == null || sql.isBlank()) {
            return "";
        }
        String normalized = sql.trim();
        if (normalized.endsWith(";")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        // Plain EXPLAIN only: EXPLAIN ANALYZE would actually execute DML
        try (var stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("EXPLAIN (FORMAT TEXT) " + normalized)) {
            StringBuilder sb = new StringBuilder();
            while (rs.next()) {
                sb.append(rs.getString(1)).append("\n");
            }
            return sb.toString();
        }
    }

    @Override
    public SqlErrorPosition locateErrorPosition(Connection conn, SQLException error, String sentSql, String errorMessage) {
        return ErrorPositionSupport.locatePostgresql(error, sentSql, errorMessage);
    }

    @Override
    public boolean requiresSessionRecovery(SQLException e) {
        if (e == null) {
            return false;
        }
        String state = e.getSQLState();
        return state != null && (state.startsWith("08") || "25P01".equals(state));
    }

    @Override
    public void recoverSession(Connection conn, String databaseName) throws SQLException {
        setDatabase(conn, databaseName);
    }
}
