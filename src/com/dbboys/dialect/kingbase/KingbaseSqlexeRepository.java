package com.dbboys.dialect.kingbase;

import com.dbboys.core.SqlModeCapability;
import com.dbboys.dialect.common.PostgreSqlFamilySqlexeRepository;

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
public final class KingbaseSqlexeRepository extends PostgreSqlFamilySqlexeRepository
        implements SqlModeCapability {

    private static final String SQL_DATABASE_MODE = "SHOW database_mode";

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

}
