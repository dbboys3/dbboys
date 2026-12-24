package com.dbboys.ui.component;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.UpdateResult;
import javafx.scene.control.Tooltip;
import javafx.util.Duration;

//只有执行批量sql或者非查询的sql使用此类，以标记不同结果行的颜色，表的查询结果集使用CustomTableCell
public class CustomResultsetTableCell<S, T> extends CustomTableCell<S, T> {
    private static final Logger log = LogManager.getLogger(CustomResultsetTableCell.class);
    private Tooltip errorTooltip;

    @Override
    protected void updateItem(T item, boolean empty) {
        super.updateItem(item, empty);
        getStyleClass().removeAll("execute_result_error", "execute_result_ignore");
        try {
            UpdateResult rowItem = getTableRow() != null && getTableRow().getItem() instanceof UpdateResult ur
                    ? ur : null;
            if (empty || rowItem == null || isSuccessRow(rowItem)) {
                setTooltip(null);
            } else {
                getStyleClass().add("execute_result_error");
                if (errorTooltip == null) {
                    errorTooltip = createErrorTooltip();
                }
                errorTooltip.setText(rowItem.getResult() == null ? "" : rowItem.getResult());
                setTooltip(errorTooltip);
            }
        } catch (Exception e) {
            setTooltip(null);
            log.error("Operation failed", e);
        }
    }

    private static boolean isSuccessRow(UpdateResult row) {
        return row.isSuccess()
                || (row.getResult() != null && row.getResult().startsWith(I18n.t("sql.exec.success")));
    }

    public static Tooltip createErrorTooltip() {
        Tooltip tooltip = new Tooltip();
        tooltip.setWrapText(true);
        tooltip.setMaxWidth(650);
        tooltip.setShowDelay(Duration.millis(150));
        tooltip.setHideDelay(Duration.millis(100));
        return tooltip;
    }
}
