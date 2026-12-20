package com.dbboys.dialect.dameng;

import com.dbboys.core.SqlErrorPosition;
import com.dbboys.core.SqlErrorPositionCapability;
import com.dbboys.core.SqlModeCapability;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.common.ErrorPositionSupport;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * 实现 {@link SqlModeCapability}：把 dminit 时 COMPATIBLE_MODE 固定的兼容模式
 * 作为 sqlmode 展示；该参数初始化后不可修改，故为只读。
 */
public final class DamengSqlexeRepository implements SqlexeRepository, SqlErrorPositionCapability, SqlModeCapability {
    private static final Logger log = LogManager.getLogger(DamengSqlexeRepository.class);

    private static final String SQL_COMPATIBLE_MODE =
            "SELECT PARA_VALUE FROM V$DM_INI WHERE PARA_NAME = 'COMPATIBLE_MODE'";
    /** V$DM_INI 对非 SYSDBA 可能无权限时的回退：系统函数读取 dm.ini 静态参数。 */
    private static final String SQL_COMPATIBLE_MODE_FALLBACK =
            "SELECT SF_GET_PARA_VALUE(1, 'COMPATIBLE_MODE') FROM DUAL";

    @Override
    public SqlErrorPosition locateErrorPosition(Connection conn, SQLException error, String sentSql, String errorMessage) {
        return ErrorPositionSupport.locateByMessage(sentSql, errorMessage);
    }


    @Override
    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        if (conn == null || databaseName == null || databaseName.isBlank()) {
            return;
        }
        String quotedSchema = "\"" + databaseName.trim().replace("\"", "\"\"") + "\"";
        try (var stmt = conn.createStatement()) {
            try {
                stmt.execute("alter session set current_schema = " + quotedSchema);
            } catch (SQLException first) {
                log.error("Exception caught and handled by fallback (no rethrow)", first);
                stmt.execute("set schema " + quotedSchema);
            }
        }
    }

    @Override
    public boolean autoCommitsDdl() {
        return true;
    }

    @Override
    public List<String> getSqlModes(Connection conn) {
        String value = queryCompatibleMode(conn);
        if (value == null) {
            return List.of();
        }
        // DM8 官方映射：0=不兼容 1=SQL92 2=ORACLE 3=MS SQL SERVER 4=MYSQL 5=DM6 6=OCEANBASE 7=POSTGRESQL
        String mode = switch (value) {
            case "1" -> "sql92";
            case "2" -> "oracle";
            case "3" -> "mssql";
            case "4" -> "mysql";
            case "5" -> "dm6";
            case "6" -> "oceanbase";
            case "7" -> "postgresql";
            default -> "dm"; // 0=不兼容：达梦原生模式
        };
        return List.of("sqlmode=" + mode);
    }

    private static String queryCompatibleMode(Connection conn) {
        for (String sql : new String[]{SQL_COMPATIBLE_MODE, SQL_COMPATIBLE_MODE_FALLBACK}) {
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(sql)) {
                if (rs.next()) {
                    String value = rs.getString(1);
                    if (value != null && !value.isBlank()) {
                        return value.trim();
                    }
                }
            } catch (SQLException ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        }
        return null;
    }

    @Override
    public boolean supportsSqlModeChange() {
        return false;
    }

    @Override
    public void changeSqlMode(Connection conn, String sqlMode) throws SQLException {
        throw new UnsupportedOperationException("Dameng COMPATIBLE_MODE is fixed at dminit");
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
            return null;
        }
        String normalizedSql = normalizeExplainSql(sql);
        if (normalizedSql.isBlank()) {
            return null;
        }

        List<String> lines = new ArrayList<>();
        try (var stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("explain " + normalizedSql)) {
            int columnCount = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                StringBuilder row = new StringBuilder();
                for (int i = 1; i <= columnCount; i++) {
                    if (i > 1) {
                        row.append('\t');
                    }
                    String value = rs.getString(i);
                    row.append(value == null ? "" : value);
                }
                lines.add(row.toString());
            }
        }
        return lines.isEmpty() ? null : String.join(System.lineSeparator(), lines);
    }

    private static String normalizeExplainSql(String sql) {
        String normalized = sql == null ? "" : sql.trim();
        while (normalized.endsWith(";") || normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        return normalized;
    }
}
