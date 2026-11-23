package com.dbboys.core;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * 可选的 SQLMODE 能力。
 * 仅在数据库提供兼容模式切换时实现，其他数据库无需实现。
 */
public interface SqlModeCapability {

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
