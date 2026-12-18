package com.dbboys.ui.controller;

import com.dbboys.infra.db.LobValueReader;
import com.dbboys.infra.i18n.I18n;
import javafx.collections.ObservableList;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * LOB 单元格全量内容回查：结果集行内只存预览（{@link LobValueReader}），
 * 点击弹窗时按主键/ROWID 用新连接重新查询该单元格。
 * 仅当结果集可编辑（单表、主键在 SELECT 列表中或含 ROWID 列）时可定位行。
 */
final class LobCellLoader {

    private LobCellLoader() {
    }

    /** 当前结果集是否支持按行回查（复用可编辑判定：单表 + 主键/ROWID）。 */
    static boolean canReload(ResultSetTabController ctrl) {
        return ctrl != null
                && ctrl.getResultSetEditAllowed()
                && ctrl.resultFromTable != null && !ctrl.resultFromTable.isBlank()
                && ctrl.resultTablePriNum != null && !ctrl.resultTablePriNum.isEmpty();
    }

    /** 回查字符型大对象的完整内容（上限 {@link LobValueReader#POPUP_CONTENT_MAX}）。 */
    static String loadText(ResultSetTabController ctrl, ObservableList<String> row, int columnIndex) throws Exception {
        try (Connection conn = freshConnection(ctrl);
             PreparedStatement ps = conn.prepareStatement(buildSelectSql(ctrl, columnIndex))) {
            bindKeys(ctrl, row, ps);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException(I18n.t("resultset.lob.reload_missing", "该行数据已不存在，请刷新结果集"));
                }
                return LobValueReader.readCharContent(rs, 1, LobValueReader.POPUP_CONTENT_MAX);
            }
        }
    }

    /** 回查字节型大对象的完整内容（上限 {@link LobValueReader#POPUP_CONTENT_MAX}）。 */
    static byte[] loadBytes(ResultSetTabController ctrl, ObservableList<String> row, int columnIndex) throws Exception {
        try (Connection conn = freshConnection(ctrl);
             PreparedStatement ps = conn.prepareStatement(buildSelectSql(ctrl, columnIndex))) {
            bindKeys(ctrl, row, ps);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException(I18n.t("resultset.lob.reload_missing", "该行数据已不存在，请刷新结果集"));
                }
                return LobValueReader.capBytes(
                        LobValueReader.readCappedBytes(rs, 1, LobValueReader.POPUP_CONTENT_MAX),
                        LobValueReader.POPUP_CONTENT_MAX);
            }
        }
    }

    private static Connection freshConnection(ResultSetTabController ctrl) throws Exception {
        // 新连接做会话初始化，与结果集所在页签的 catalog/模式上下文一致；
        // 拷贝 Connect 避免影响页签连接的保活状态
        return com.dbboys.app.AppContext.get(com.dbboys.core.ConnectionService.class)
                .getConnectionWithSessionInit(new com.dbboys.model.Connect(ctrl.sqlConnect));
    }

    /** 与编辑 UPDATE 相同的键列构造：主键/ROWID 列，Oracle 去别名。 */
    private static String buildSelectSql(ResultSetTabController ctrl, int columnIndex) throws SQLException {
        String rawCol = String.valueOf(ctrl.resultTableCols.get(columnIndex - 1));
        String col = ctrl.editHelper.oracleBareColumnNameForUpdate(rawCol);
        ResultSetEditHelper.ensureNotWildcardResultColumn(col);
        StringBuilder sql = new StringBuilder("select ").append(col)
                .append(" from ").append(ctrl.resultFromTable).append(" where 1=1 ");
        for (Integer colnum : ctrl.resultTablePriNum) {
            String rawKey = String.valueOf(ctrl.resultTableCols.get(colnum));
            String key = ctrl.editHelper.oracleBareColumnNameForUpdate(rawKey);
            ResultSetEditHelper.ensureNotWildcardResultColumn(key);
            sql.append(" and ").append(key).append("=?");
        }
        return sql.toString();
    }

    private static void bindKeys(ResultSetTabController ctrl, ObservableList<String> row,
                                 PreparedStatement ps) throws SQLException {
        int param = 1;
        for (Integer colnum : ctrl.resultTablePriNum) {
            ps.setObject(param++, ResultSetEditHelper.resultCellValueForSql(row.get(colnum + 1)));
        }
    }
}
