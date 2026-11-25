package com.dbboys.core;

import com.dbboys.model.Connect;
import org.json.JSONArray;
import org.json.JSONObject;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;

/**
 * 可选的 SQLMODE 能力。
 * 仅在数据库提供兼容模式切换时实现，其他数据库无需实现。
 */
public interface SqlModeCapability {

    /**
     * 读取连接属性中显式配置的 sqlmode（JDBC URL 属性 SQLMODE，值为 gbase/oracle/mysql）。
     * 返回 "sqlmode=xxx" 形式；未配置/值为空/不识别时返回 null。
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
                    if (value.equals("gbase") || value.equals("oracle") || value.equals("mysql")) {
                        return "sqlmode=" + value;
                    }
                }
            }
        } catch (Exception e) {
            // 属性 JSON 异常时按未配置处理
        }
        return null;
    }

    List<String> getSqlModes(Connection conn) throws SQLException;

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
