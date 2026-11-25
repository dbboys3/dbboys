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
    public static final String SQL_LIMIT_PROBE = "select tabid from systables limit 1";
    public static final String SQL_EXPLAIN = "execute function ifx_explain(?)";

    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        conn.createStatement().executeUpdate("database " + databaseName);
    }


    public List<String> getSqlModes(Connection conn) throws SQLException {
        // 能力探测会切换会话模式，先记录只读特征（GROUP BY 序号在 oracle 模式不可用；
        // LIMIT 是 mysql 模式特有的兼容语法），探测完成后按服务器支持情况解释
        boolean groupByOrdinalOk = tryQuery(conn, SQL_TABNAMES_GROUP);
        boolean limitOk = groupByOrdinalOk && tryQuery(conn, SQL_LIMIT_PROBE);
        List<String> sqlmodes = new ArrayList<>();
        boolean gbaseSupported = false;
        ResultSet rs = null;
        java.sql.Statement stmt = null;
        try {
            rs = conn.createStatement().executeQuery(SQL_SYS_DUAL);
            stmt = conn.createStatement();
            stmt.execute(SQLMODE_GBASE);
            gbaseSupported = true;
            sqlmodes.add("sqlmode=gbase");
            try {
                conn.createStatement().executeUpdate(SQLMODE_MYSQL);
                conn.createStatement().executeUpdate(SQLMODE_GBASE);
                sqlmodes.add("sqlmode=oracle");
                sqlmodes.add("sqlmode=mysql");
            } catch (SQLException e1) {
                sqlmodes.add("sqlmode=oracle");
            }
        } catch (SQLException e) {
            if (e.getErrorCode() == -201) {
                // gbase 语法不支持：再探测 mysql；mysql 同样 -201 说明该版本无 sqlmode 能力
                try {
                    conn.createStatement().executeUpdate(SQLMODE_MYSQL);
                    sqlmodes.add("sqlmode=mysql");
                    sqlmodes.add("sqlmode=oracle");
                } catch (SQLException eMysql) {
                    if (eMysql.getErrorCode() == -201) {
                        sqlmodes.add("sqlmode=none");
                    } else {
                        throw eMysql;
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
        }
        // 无 sqlmode 能力的版本：直接返回 none（界面隐藏选择框），不恢复、不重排
        if (sqlmodes.size() == 1 && "sqlmode=none".equals(sqlmodes.get(0))) {
            return sqlmodes;
        }
        // 解释当前模式：oracle 模式 GROUP BY 序号不可用；gbase 模式 LIMIT 不可用；其余为 mysql
        String currentMode = !groupByOrdinalOk ? "oracle"
                : (gbaseSupported && !limitOk) ? "gbase" : "mysql";
        // 恢复会话到进入时的模式（能力探测过程切到了 gbase/mysql）
        restoreCurrentMode(conn, currentMode);
        if (gbaseSupported && !sqlmodes.contains("sqlmode=gbase")) {
            sqlmodes.add("sqlmode=gbase");
        }
        // 当前模式放首位
        String first = "sqlmode=" + currentMode;
        sqlmodes.remove(first);
        sqlmodes.add(0, first);
        return sqlmodes;
    }

    /** 只读执行探测查询，成功返回 true（不区分报错原因，仅用于模式特征判别）。 */
    private boolean tryQuery(Connection conn, String sql) {
        try {
            conn.createStatement().executeQuery(sql).close();
            return true;
        } catch (SQLException e) {
            return false;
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
