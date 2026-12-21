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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public class Gbase8sSqlexeRepository implements SqlexeRepository, SqlModeCapability, SqlErrorPositionCapability {
    private static final Logger log = LogManager.getLogger(Gbase8sSqlexeRepository.class);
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
        // 能力探测会切换会话模式，先记录只读特征（GROUP BY 序号在 gbase/oracle 模式均不可用
        // ——这两种模式要求所选列全部出现在 GROUP BY 中；DISTINCTROW 是 mysql 模式特有的兼容语法），
        // 用于判定进入时的模式
        boolean groupByOrdinalOk = tryQuery(conn, SQL_TABNAMES_GROUP);
        boolean distinctRowOk = groupByOrdinalOk && tryQuery(conn, SQL_DISTINCTROW_PROBE);
        boolean sysmasterDualOk = tryQuery(conn, SQL_SYS_DUAL);
        // 三个模式逐个独立探测，互不因某个探测失败而漏判
        boolean gbaseSupported = trySetMode(conn, SQLMODE_GBASE);
        boolean oracleSupported = trySetMode(conn, SQLMODE_ORACLE);
        boolean mysqlSupported = trySetMode(conn, SQLMODE_MYSQL);
        if (!gbaseSupported && !oracleSupported && !mysqlSupported) {
            // 旧版本不支持 sqlmode(-201)或模式被锁定(-19840)：界面隐藏选择框
            return List.of("sqlmode=none");
        }
        // 解释进入时的模式：DISTINCTROW 仅 mysql 识别；sysmaster: 远程库表语法仅 gbase 原生模式识别；
        // 两者皆不可用为 oracle（GROUP BY 序号在 gbase/oracle 均不可用，不能用来区分二者）
        String currentMode = distinctRowOk ? "mysql" : sysmasterDualOk ? "gbase" : "oracle";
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

    @Override
    public String currentSqlMode(Connection conn) throws SQLException {
        return "sqlmode=" + detectSessionMode(conn);
    }

    // ---------- 元数据查询的会话模式保障 ----------

    /** 本线程内 gbase 作用域的嵌套深度：防止嵌套调用时内层提前把会话恢复原模式。 */
    private static final ThreadLocal<Map<Connection, Integer>> GBASE_SCOPE_DEPTH =
            new ThreadLocal<>() {
                @Override
                protected Map<Connection, Integer> initialValue() {
                    return new HashMap<>();
                }
            };

    /** 可抛 {@link SQLException} 的执行体。 */
    @FunctionalInterface
    public interface SqlAction<T> {
        T run() throws SQLException;
    }

    /** 可抛任意受检异常的执行体（如 DDL 导出还会抛 {@link ClassNotFoundException}）。 */
    @FunctionalInterface
    public interface SqlActionEx<T> {
        T run() throws Exception;
    }

    /**
     * 确保在 gbase 模式下执行：会话当前为 oracle/mysql 模式时先切到 gbase，执行完恢复原模式。
     * 元数据查询含 gbase 原生语法（:: 转换、sysdefaults.default 列名、|| 拼接等），
     * mysql 模式会话（sysdbopen 默认库或显式 SET ENVIRONMENT）会报 -201 语法错误。
     * 老版本不支持 sqlmode（-201/-19840）说明引擎本就只有 gbase 语法，直接执行。
     */
    public static <T> T executeInGbaseMode(Connection conn, SqlAction<T> action) throws SQLException {
        try {
            return executeInGbaseModeEx(conn, action::run);
        } catch (SQLException e) {
            throw e;
        } catch (Exception e) {
            // SqlAction 只会抛 SQLException，不会走到这里
            throw new SQLException(e);
        }
    }

    /** 同 {@link #executeInGbaseMode}，执行体可抛任意受检异常。 */
    public static <T> T executeInGbaseModeEx(Connection conn, SqlActionEx<T> action) throws Exception {
        Map<Connection, Integer> depthMap = GBASE_SCOPE_DEPTH.get();
        int depth = depthMap.getOrDefault(conn, 0);
        if (depth > 0) {
            // 嵌套调用：外层已完成切换并负责恢复，直接执行
            depthMap.put(conn, depth + 1);
            try {
                return action.run();
            } finally {
                depthMap.put(conn, depth);
            }
        }
        // Detect before every outer scope. A shared connection may have had
        // its mode changed by user SQL or sysdbopen, so a per-connection cache
        // would restore a stale mode.
        String mode = detectSessionMode(conn);
        if ("gbase".equals(mode)) {
            return action.run();
        }
        try {
            setSessionMode(conn, SQLMODE_GBASE);
        } catch (SQLException e) {
            if (e.getErrorCode() == -201 || e.getErrorCode() == -19840) {
                log.debug("GBase sqlmode switch unsupported, run in current session mode");
                return action.run();
            }
            throw e;
        }
        depthMap.put(conn, 1);
        try {
            return action.run();
        } finally {
            depthMap.remove(conn);
            try {
                setSessionMode(conn, "oracle".equals(mode) ? SQLMODE_ORACLE : SQLMODE_MYSQL);
            } catch (SQLException ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                // 恢复失败多为连接已断开，交给上层错误处理
            }
        }
    }

    /** 只读特征探测当前会话模式：DISTINCTROW 仅 mysql 识别；sysmaster: 语法仅 gbase 原生模式识别。 */
    private static String detectSessionMode(Connection conn) {
        boolean groupByOrdinalOk = tryQuery(conn, SQL_TABNAMES_GROUP);
        boolean distinctRowOk = groupByOrdinalOk && tryQuery(conn, SQL_DISTINCTROW_PROBE);
        boolean sysmasterDualOk = tryQuery(conn, SQL_SYS_DUAL);
        return distinctRowOk ? "mysql" : sysmasterDualOk ? "gbase" : "oracle";
    }

    private static void setSessionMode(Connection conn, String sql) throws SQLException {
        try (java.sql.Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        }
    }

    /** 只读执行探测查询，成功返回 true（探针失败是模式判别的正常分支，降级 debug 日志，不打 ERROR）。 */
    private static boolean tryQuery(Connection conn, String sql) {
        try (java.sql.Statement stmt = conn.createStatement();
             java.sql.ResultSet ignored = stmt.executeQuery(sql)) {
            return true;
        } catch (SQLException e) {
            log.debug("SQL mode probe query not applicable: {}", sql, e);
            return false;
        }
    }

    /** 试探切换模式：-201 语法不支持 / -19840 被禁用返回 false；其他异常向上抛。 */
    private static boolean trySetMode(Connection conn, String sql) throws SQLException {
        try (java.sql.Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
            return true;
        } catch (SQLException e) {
            if (e.getErrorCode() == -201 || e.getErrorCode() == -19840) {
                log.debug("SQL mode switch probe not supported, sql={}", sql);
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
            setSessionMode(conn, sql);
        } catch (SQLException e) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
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
