package com.dbboys.dialect.common;

import com.dbboys.core.SqlModeCapability;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Shared SQL execution repository for the openGauss family (openGauss, GBase 8c).
 * Handles schema switching via {@code SET search_path} and {@code EXPLAIN}.
 * <p>
 * 实现 {@link SqlModeCapability}：把建库时的 DBCOMPATIBILITY 兼容模式作为 sqlmode 展示
 * （具体兼容库名 oracle/mysql/postgres/teradata）；该属性是建库属性，不可修改，故为只读。
 */
public abstract class OpenGaussFamilySqlexeRepository extends PostgreSqlFamilySqlexeRepository
        implements SqlModeCapability {

    private static final String SQL_CURRENT_DBCOMPATIBILITY =
            "SELECT datcompatibility FROM pg_database WHERE datname = current_database()";

    @Override
    public List<String> getSqlModes(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(SQL_CURRENT_DBCOMPATIBILITY)) {
            if (!rs.next()) {
                return List.of();
            }
            String mode = rs.getString(1);
            if (mode == null || mode.isBlank()) {
                return List.of();
            }
            return List.of("sqlmode=" + OpenGaussCompatModes.displayName(mode));
        }
    }

    @Override
    public boolean supportsSqlModeChange() {
        return false;
    }

    @Override
    public void changeSqlMode(Connection conn, String sqlMode) throws SQLException {
        throw new UnsupportedOperationException("openGauss family DBCOMPATIBILITY is fixed at CREATE DATABASE");
    }

    @Override
    public String detectSqlMode(String sql) {
        return null;
    }

    @Override
    public boolean autoCommitsDdl(String sqlMode) {
        return autoCommitsDdl();
    }

}
