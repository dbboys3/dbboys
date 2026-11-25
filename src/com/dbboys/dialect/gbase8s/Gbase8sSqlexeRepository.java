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
    /** mysql 模式特有语法探测：DISTINCTROW（gbase/oracle 模式均不识别）。 */
    public static final String SQL_DISTINCTROW_PROBE = "select DISTINCTROW dummy from dual";
    public static final String SQL_EXPLAIN = "execute function ifx_explain(?)";

    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        conn.createStatement().executeUpdate("database " + databaseName);
    }


    public List<String> getSqlModes(Connection conn) throws SQLException {
        // 能力探测会切换会话模式，先记录只读特征（GROUP BY 序号在 oracle 模式不可用；
        // DISTINCTROW 是 mysql 模式特有的兼容语法），用于判定进入时的模式
        boolean groupByOrdinalOk = tryQuery(conn, SQL_TABNAMES_GROUP);
        boolean distinctRowOk = groupByOrdinalOk && tryQuery(conn, SQL_DISTINCTROW_PROBE);
        // 三个模式逐个独立探测，互不因某个探测失败而漏判
        boolean gbaseSupported = trySetMode(conn, SQLMODE_GBASE);
        boolean oracleSupported = trySetMode(conn, SQLMODE_ORACLE);
        boolean mysqlSupported = trySetMode(conn, SQLMODE_MYSQL);
        if (!gbaseSupported && !oracleSupported && !mysqlSupported) {
            // 旧版本不支持 sqlmode(-201)或模式被锁定(-19840)：界面隐藏选择框
            return List.of("sqlmode=none");
        }
        // 解释进入时的模式：oracle 模式 GROUP BY 序号不可用；mysql 模式 DISTINCTROW 可用
        String currentMode = !groupByOrdinalOk ? "oracle" : distinctRowOk ? "mysql" : "gbase";
        // 判定结果不受支持时兜底为受支持的模式（只读特征与实际能力不一致的异常情况）
        if (!("gbase".equals(currentMode) && gbaseSupported)
                && !("oracle".equals(currentMode) && oracleSupported)
                && !("mysql".equals(currentMode) && mysqlSupported)) {
            currentMode = gbaseSupported ? "gbase" : oracleSupported ? "oracle" : "mysql";
        }
        // 恢复会话到进入时的模式（能力探测过程切到了其他模式）
        restoreCurrentMode(conn, currentMode);
        // 当前模式放首位，其余按 gbase/oracle/mysql 顺序
        List<String> sqlmodes = new ArrayList<>();
        sqlmodes.add("sqlmode=" + currentMode);
        if (gbaseSupported && !"gbase".equals(currentMode)) {
            sqlmodes.add("sqlmode=gbase");
        }
        if (oracleSupported && !"oracle".equals(currentMode)) {
            sqlmodes.add("sqlmode=oracle");
        }
        if (mysqlSupported && !"mysql".equals(currentMode)) {
            sqlmodes.add("sqlmode=mysql");
        }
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

    /** 试探切换模式：-201 语法不支持 / -19840 被禁用返回 false；其他异常向上抛。 */
    private boolean trySetMode(Connection conn, String sql) throws SQLException {
        try (java.sql.Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
            return true;
        } catch (SQLException e) {
            if (e.getErrorCode() == -201 || e.getErrorCode() == -19840) {
                return false;
            }
            throw e;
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
