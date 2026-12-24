package com.dbboys.ui.controller;

import com.dbboys.ui.component.CustomResultsetTableCell;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.UpdateResult;
import javafx.collections.FXCollections;
import javafx.collections.transformation.FilteredList;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.Tooltip;
import javafx.scene.control.cell.PropertyValueFactory;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.StackPane;

public class SqlResultHandler {
    private final SqlTabController ctrl;

    public SqlResultHandler(SqlTabController ctrl) {
        this.ctrl = ctrl;
    }

    public void setupResultsetTotalTable() {
        Label tableviewEmptyLabel = new Label();
        tableviewEmptyLabel.textProperty().bind(I18n.bind("resultset.placeholder.empty"));
        StackPane runningPlaceholder = new StackPane();
        runningPlaceholder.setMinSize(0, 0);
        runningPlaceholder.setPrefSize(0, 0);
        ctrl.resultsetTotalTableView.setPlaceholder(ctrl.sqlExecuteProcessStackPane.isVisible() ? runningPlaceholder : tableviewEmptyLabel);
        ctrl.sqlExecuteProcessStackPane.visibleProperty().addListener((obs, oldVal, running) ->
                ctrl.resultsetTotalTableView.setPlaceholder(running ? runningPlaceholder : tableviewEmptyLabel)
        );

        TableColumn<UpdateResult, Object> resultcol = createColumn("sql.table.result", "result", 160);
        TableColumn<UpdateResult, Object> databasecol = createColumn("sql.table.database", "database", 110);
        TableColumn<UpdateResult, Object> sqlcol = createColumn("sql.table.sql", "updateSql", 360);
        TableColumn<UpdateResult, Object> affect = createColumn("sql.table.affected", "affectedRows", 100);
        TableColumn<UpdateResult, Object> drution = createColumn("sql.table.elapsed", "elapsedTime", 100);
        TableColumn<UpdateResult, Object> begin = createColumn("sql.table.start_time", "startTime", 180);
        TableColumn<UpdateResult, Object> stop = createColumn("sql.table.end_time", "endTime", 180);
        TableColumn<UpdateResult, Object> markcol = createColumn("sql.table.note", "mark", 140);

        ctrl.resultsetTotalTableView.setRowFactory(tv -> new TableRow<UpdateResult>() {
            private final Tooltip errorTooltip = CustomResultsetTableCell.createErrorTooltip();

            @Override
            protected void updateItem(UpdateResult item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null || ctrl.isSuccessResult(item)) {
                    setTooltip(null);
                } else {
                    errorTooltip.setText(item.getResult() == null ? "" : item.getResult());
                    setTooltip(errorTooltip);
                }
            }
        });
        ctrl.resultsetTotalTableView.getColumns().addAll(resultcol, databasecol, sqlcol, affect, drution, begin, stop, markcol);
        ctrl.updateResults = FXCollections.observableArrayList();
        ctrl.filteredUpdateResults = new FilteredList<>(ctrl.updateResults, item -> true);
        ctrl.resultsetTotalTableView.setItems(ctrl.filteredUpdateResults);
        ctrl.applyUpdateResultFilter();
        ctrl.refreshResultFilterButtons();

        ctrl.resultsetTotalTableView.addEventFilter(MouseEvent.MOUSE_CLICKED, event -> {
            if (event.getButton() != javafx.scene.input.MouseButton.PRIMARY || event.getClickCount() != 2) {
                return;
            }
            Object selected = ctrl.resultsetTotalTableView.getSelectionModel().getSelectedItem();
            if (selected instanceof UpdateResult updateResult) {
                ctrl.openSummaryResult(updateResult);
            }
        });
    }

    private TableColumn<UpdateResult, Object> createColumn(String labelKey, String propertyName, double prefWidth) {
        TableColumn<UpdateResult, Object> column = new TableColumn<>();
        ctrl.i18nHelper.bindColumnText(column, labelKey);
        column.setCellFactory(col -> new CustomResultsetTableCell<>());
        column.setCellValueFactory(new PropertyValueFactory<>(propertyName));
        column.setPrefWidth(prefWidth);
        column.setReorderable(false);
        column.setSortable(false);
        return column;
    }
}
