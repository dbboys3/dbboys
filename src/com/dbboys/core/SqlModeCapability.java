package com.dbboys.core;

import com.dbboys.model.Connect;
import org.json.JSONArray;
import org.json.JSONObject;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * 可选的 SQLMODE 能力。
 * 仅在数据库提供兼容模式切换时实现，其他数据库无需实现。
 */
public interface SqlModeCapability {
    Logger log = LogManager.getLogger(SqlModeCapability.class);

    /**
     * 读取连接属性中显式配置的 SQLMODE（JDBC URL 属性 SQLMODE）。
     * 返回 "sqlmode=xxx" 形式；未配置、值为空或 none 时返回 null。
     * 显式配置的优先级高于会话探测结果。
     */
    static String sqlModeFromProps(Connect connect) {
        if (connect == null || connect.getProps() == null || connect.getProps().isBlank()) {
            return null;
        }
        try {
            JSONArray jsonArray = new JSONArray(connect.getProps());
            for (int i = 0; i < jsonArray.length(); i++) {
                JSONObject jsonObject = jsonArray.getJSONObject(i);
                if ("SQLMODE".equalsIgnoreCase(jsonObject.optString("propName"))) {
                    String value = jsonObject.optString("propValue", "")
                            .trim().toLowerCase(Locale.ROOT);
                    if (!value.isEmpty() && !"none".equals(value)) {
                        return "sqlmode=" + value;
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
            // 属性 JSON 异常时按未配置处理
        }
        return null;
    }

    List<String> getSqlModes(Connection conn) throws SQLException;

    /**
     * Read the current mode without intentionally switching the session to
     * discover other supported modes. Default implementations may fall back
     * to {@link #getSqlModes(Connection)}; switching dialects should override.
     */
    default String currentSqlMode(Connection conn) throws SQLException {
        List<String> modes = getSqlModes(conn);
        if (modes == null || modes.isEmpty()) {
            return null;
        }
        String current = modes.get(0);
        return current == null || current.isBlank() || "sqlmode=none".equals(current)
                ? null : current;
    }

    /**
     * sqlmode 是否为库级属性（如 openGauss 的 DBCOMPATIBILITY：建库时固定、随库不同而不同）。
     * 为 true 时迁移/粘贴按所选库名直读库属性（{@link #sqlModeOfDatabase}），不做会话级探测。
     */
    default boolean isDatabaseLevelSqlMode() {
        return false;
    }

    /**
     * 按库名读取库级 sqlmode，返回 "sqlmode=xxx" 形式；库不存在或读取失败返回 null。
     * 仅 {@link #isDatabaseLevelSqlMode()} 为 true 的平台需要实现；
     * 连接可落在任意库（如 openGauss 的 pg_database 是集群级视图）。
     */
    default String sqlModeOfDatabase(Connection conn, String databaseName) throws SQLException {
        return null;
    }

    void changeSqlMode(Connection conn, String sqlMode) throws SQLException;

    /**
     * 当前模式是否允许切换。
     * 默认 true（如 GBase 8S 的 SET ENVIRONMENT SQLMODE）；
     * 兼容模式在建库时固定、不可修改的平台（如 openGauss 的 DBCOMPATIBILITY）返回 false，
     * 此时 {@link #changeSqlMode} 不会被调用，界面将模式展示框置为禁用。
     */
    default boolean supportsSqlModeChange() {
        return true;
    }

    String detectSqlMode(String sql);

    boolean autoCommitsDdl(String sqlMode);
}
