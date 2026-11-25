package com.dbboys.dialect.gbase8s;

import com.dbboys.core.SqlErrorPosition;
import com.dbboys.core.SqlErrorPositionCapability;
import com.dbboys.core.SqlModeCapability;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.common.ErrorPositionSupport;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class Gbase8sSqlexeRepository implements SqlexeRepository, SqlModeCapability, SqlErrorPositionCapability {
    public static final String SQL_SYS_DUAL = "select  * from sysmaster:sysdual";
    public static final String SQLMODE_GBASE = "set environment sqlmode 'gbase'";
    public static final String SQLMODE_MYSQL = "set environment sqlmode 'mysql'";
    public static final String SQLMODE_ORACLE = "set environment sqlmode 'oracle'";
    public static final String SQL_TABNAMES_GROUP = "select tabid,tabname from systables group by 1";
    public static final String SQL_EXPLAIN = "execute function ifx_explain(?)";

    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        conn.createStatement().executeUpdate("database " + databaseName);
    }


    public List<String> getSqlModes(Connection conn) throws SQLException {
        // 探测前先只读判定当前模式（GROUP BY 序号在 oracle 模式下不可用，沿用 -201 分支判别经验）；
        // 探测过程会切换会话模式，结束后恢复，避免污染连接
        String currentMode = probeCurrentMode(conn);
        List<String> sqlmodes = new ArrayList<>();
        ResultSet rs = null;
        java.sql.Statement stmt = null;
        try {
            rs = conn.createStatement().executeQuery(SQL_SYS_DUAL);
            stmt = conn.createStatement();
            stmt.execute(SQLMODE_GBASE);
            sqlmodes.add("sqlmode=gbase");
            try {
                conn.createStatement().executeUpdate(SQLMODE_MYSQL);
                rs = conn.createStatement().executeQuery(SQL_TABNAMES_GROUP);
                conn.createStatement().executeUpdate(SQLMODE_GBASE);
                sqlmodes.add("sqlmode=oracle");
                sqlmodes.add("sqlmode=mysql");
            } catch (SQLException e1) {
                sqlmodes.add("sqlmode=oracle");
            }
        } catch (SQLException e) {
            if (e.getErrorCode() == -201) {
                // 服务器不支持 gbase 模式：GROUP BY 序号可用即 mysql，不可用即 oracle
                if (currentMode == null) {
                    currentMode = "mysql";
                }
                try {
                    rs = conn.createStatement().executeQuery(SQL_TABNAMES_GROUP);
                    sqlmodes.add("sqlmode=mysql");
                    sqlmodes.add("sqlmode=oracle");
                    sqlmodes.add("sqlmode=mysql");
                } catch (SQLException e1) {
                    sqlmodes.add("sqlmode=oracle");
                    sqlmodes.add("sqlmode=oracle");
                    try {
                        conn.createStatement().executeUpdate(SQLMODE_MYSQL);
                        rs = conn.createStatement().executeQuery(SQL_TABNAMES_GROUP);
                        sqlmodes.add("sqlmode=mysql");
                        conn.createStatement().executeUpdate(SQLMODE_ORACLE);
                    } catch (SQLException e2) {
                        // ignore
                    }
                }
            } else if (e.getErrorCode() == -19840) {
                sqlmodes.add("sqlmode=none");
            } else {
                throw e;
            }
        } finally {
            if (rs != null) {
                try {
                    rs.close();
                } catch (SQLException e1) {
                    // ignore
                }
            }
            if (stmt != null) {
                try {
                    stmt.close();
                } catch (SQLException e1) {
                    // ignore
                }
            }
            restoreCurrentMode(conn, currentMode);
        }
        if (!sqlmodes.isEmpty()
                && !"sqlmode=none".equals(sqlmodes.get(0))
                && !sqlmodes.contains("sqlmode=gbase")) {
            sqlmodes.add("sqlmode=gbase");
        }
        // 当前模式放首位（只读判定成功时）；否则维持原顺序
        if (currentMode != null) {
            String first = "sqlmode=" + currentMode;
            sqlmodes.remove(first);
            sqlmodes.add(0, first);
        }
        return sqlmodes;
    }

    /** 只读判定当前会话模式：oracle 模式返回 "oracle"；gbase/mysql 无法只读区分返回 null（由调用方按默认处理）。 */
    private String probeCurrentMode(Connection conn) {
        try {
            ResultSet probe = conn.createStatement().executeQuery(SQL_TABNAMES_GROUP);
            try {
                return null; // GROUP BY 序号可用：gbase 或 mysql
            } finally {
                probe.close();
            }
        } catch (SQLException e) {
            return "oracle";
        }
    }

    /** 探测结束后把会话模式恢复到进入时的模式。 */
    private void restoreCurrentMode(Connection conn, String currentMode) {
        if (currentMode == null) {
            return;
        }
        String sql = switch (currentMode) {
            case "oracle" -> SQLMODE_ORACLE;
            case "mysql" -> SQLMODE_MYSQL;
            default -> SQLMODE_GBASE;
        };
        try {
            conn.createStatement().execute(sql);
        } catch (SQLException e) {
            // ignore
        }
    }

    @Override
    public void changeSqlMode(Connection conn, String sqlMode) throws SQLException {
        String sql = switch (sqlMode) {
            case "sqlmode=gbase" -> SQLMODE_GBASE;
            case "sqlmode=oracle" -> SQLMODE_ORACLE;
            case "sqlmode=mysql" -> SQLMODE_MYSQL;
            default -> throw new IllegalArgumentException("Unsupported sql mode: " + sqlMode);
        };
        conn.createStatement().executeUpdate(sql);
    }

    @Override
    public String detectSqlMode(String sql) {
        if (sql == null) {
            return null;
        }
        String normalized = sql.toLowerCase(Locale.ROOT).replaceAll("[ \\t\\r\\n]+", "");
        if (normalized.startsWith("setenvironmentsqlmode'gbase'")) {
            return "sqlmode=gbase";
        }
        if (normalized.startsWith("setenvironmentsqlmode'oracle'")) {
            return "sqlmode=oracle";
        }
        if (normalized.startsWith("setenvironmentsqlmode'mysql'")) {
            return "sqlmode=mysql";
        }
        return null;
    }

    @Override
    public boolean autoCommitsDdl(String sqlMode) {
        return "sqlmode=oracle".equals(sqlMode) || "sqlmode=mysql".equals(sqlMode);
    }

    @Override
    public String explain(Connection conn, String sql) throws SQLException {
        try (java.sql.PreparedStatement stmt = conn.prepareStatement(SQL_EXPLAIN)) {
            stmt.setObject(1, sql);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return rs.getString(1);
            }
        }
    }

    @Override
    public SqlErrorPosition locateErrorPosition(Connection conn, SQLException error, String sentSql, String errorMessage) {
        return ErrorPositionSupport.locateInformixFamily(conn, error, sentSql, errorMessage);
    }

    @Override
    public boolean requiresSessionRecovery(SQLException e) {
        if (e == null) {
            return false;
        }
        int code = e.getErrorCode();
        return code == -329 || code == -23197 || code == -349;
    }

    @Override
    public void recoverSession(Connection conn, String databaseName) throws SQLException {
        if (databaseName == null || databaseName.isBlank()) {
            return;
        }
        setDatabase(conn, databaseName);
    }
}
