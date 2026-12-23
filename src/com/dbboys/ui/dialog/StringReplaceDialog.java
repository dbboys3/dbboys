package com.dbboys.ui.dialog;

import com.dbboys.app.AppState;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.service.export.StringReplacer;
import com.dbboys.ui.component.CustomTableView;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.util.ArrayList;
import java.util.List;

/** 自定义字符串替换前后字符串编辑列表。 */
public final class StringReplaceDialog {
    private static final class Row {
        final StringProperty from = new SimpleStringProperty("");
        final StringProperty to = new SimpleStringProperty("");

        Row(String from, String to) {
            this.from.set(from == null ? "" : from);
            this.to.set(to == null ? "" : to);
        }
    }

    private StringReplaceDialog() {
    }

    public static List<StringReplacer.Rule> showAndWait(Window owner, List<StringReplacer.Rule> initial) {
        ObservableList<Row> items = FXCollections.observableArrayList();
        if (initial != null) {
            for (StringReplacer.Rule rule : initial) {
                if (rule != null) items.add(new Row(rule.from(), rule.to()));
            }
        }

        CustomTableView<Row> table = new CustomTableView<>();
        table.setItems(items);
        table.setContextMenu(null);
        table.setEditable(false);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.setSortPolicy(t -> false);
        table.setPlaceholder(new Label(""));
        VBox.setVgrow(table, Priority.ALWAYS);

        TableColumn<Row, StringProperty> fromCol = new TableColumn<>();
        fromCol.textProperty().bind(I18n.bind("preferences.custom_replace.col_from", "替换前字符串"));
        fromCol.setCellValueFactory(cd -> new SimpleObjectProperty<>(cd.getValue().from));
        fromCol.setCellFactory(col -> textCell());

        TableColumn<Row, StringProperty> toCol = new TableColumn<>();
        toCol.textProperty().bind(I18n.bind("preferences.custom_replace.col_to", "替换后字符串"));
        toCol.setCellValueFactory(cd -> new SimpleObjectProperty<>(cd.getValue().to));
        toCol.setCellFactory(col -> textCell());

        fromCol.setPrefWidth(210);
        toCol.setPrefWidth(210);
        table.getColumns().addAll(fromCol, toCol);
        if (!table.getColumns().isEmpty()) {
            TableColumn<Row, ?> rowNumCol = table.getColumns().get(0);
            rowNumCol.setMinWidth(30);
            rowNumCol.setPrefWidth(30);
            rowNumCol.setMaxWidth(30);
        }
        table.getColumns().forEach(c -> {
            c.setSortable(false);
            c.setReorderable(false);
        });

        Button addButton = new Button();
        addButton.textProperty().bind(I18n.bind("preferences.custom_replace.add", "新增一行"));
        addButton.getStyleClass().add("small");
        addButton.setOnAction(e -> {
            Row row = new Row("", "");
            items.add(row);
            table.getSelectionModel().clearAndSelect(items.size() - 1);
            table.scrollTo(row);
        });

        Button removeButton = new Button();
        removeButton.textProperty().bind(I18n.bind("preferences.custom_replace.remove", "删除选中行"));
        removeButton.getStyleClass().add("small");
        removeButton.setOnAction(e -> {
            List<Row> selected = new ArrayList<>(table.getSelectionModel().getSelectedItems());
            if (!selected.isEmpty()) {
                items.removeAll(selected);
            }
        });

        Button clearTargetButton = new Button();
        clearTargetButton.textProperty().bind(I18n.bind("preferences.custom_replace.clear_to_empty", "置空"));
        clearTargetButton.getStyleClass().add("small");
        clearTargetButton.setTooltip(new Tooltip(I18n.t("preferences.custom_replace.clear_to_empty.tooltip",
                "将选中行（未选中行时对全部行）的替换后置为空，匹配内容将被删除")));
        clearTargetButton.setOnAction(e -> {
            List<Row> selected = new ArrayList<>(table.getSelectionModel().getSelectedItems());
            if (selected.isEmpty()) {
                for (Row row : items) row.to.set("");
            } else {
                for (Row row : selected) row.to.set("");
            }
        });

        HBox bottomBar = new HBox(8, addButton, removeButton, clearTargetButton);
        bottomBar.setAlignment(javafx.geometry.Pos.CENTER_LEFT);



        Label hint = new Label();
        hint.textProperty().bind(I18n.bind("preferences.custom_replace.hint",
                "按列表从上到下依次做普通字符串替换（非正则）。替换前为空的行忽略，替换后可为空表示删除；先执行全部替换，再执行所选脱敏规则。"));
        hint.setWrapText(true);
        hint.setMaxWidth(Double.MAX_VALUE);
        hint.setMinHeight(Region.USE_PREF_SIZE);
        hint.setStyle("-fx-font-size: 12px; -fx-opacity: 0.85;");

        VBox content = new VBox(8, hint, table, bottomBar);
        content.setPadding(new Insets(4));
        content.setFillWidth(true);
        hint.prefWidthProperty().bind(content.widthProperty().subtract(16));

        ButtonType okType = new ButtonType(I18n.t("common.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("preferences.custom_replace.dialog_title", "自定义字符串替换"),
                content, 540, 450, owner != null ? owner : AppState.getWindow(), okType, cancelType);
        dialog.getStage().titleProperty().bind(I18n.bind("preferences.custom_replace.dialog_title", "自定义字符串替换"));
        Button okButton = dialog.getButton(okType);
        okButton.textProperty().bind(I18n.bind("common.confirm", "确认"));
        okButton.getStyleClass().add("accent");
        okButton.setDefaultButton(true);
        Button cancelButton = dialog.getButton(cancelType);
        cancelButton.textProperty().bind(I18n.bind("common.cancel", "取消"));

        List<StringReplacer.Rule>[] resultHolder = new List[1];
        okButton.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            e.consume();
            List<StringReplacer.Rule> result = new ArrayList<>();
            for (Row row : items) {
                String from = row.from.get();
                if (from != null && !from.isEmpty()) {
                    result.add(new StringReplacer.Rule(from, row.to.get()));
                }
            }
            resultHolder[0] = List.copyOf(result);
            dialog.getStage().close();
        });
        cancelButton.setOnAction(e -> dialog.getStage().close());
        dialog.getFrame().scene.setOnKeyPressed(null);

        dialog.showAndWait();
        return resultHolder[0];
    }

    private static TableCell<Row, StringProperty> textCell() {
        return new TableCell<>() {
            private final TextField field = new TextField();
            private StringProperty boundProp;
            {
                field.setMaxWidth(Double.MAX_VALUE);
                field.setPrefWidth(170);
            }

            @Override
            protected void updateItem(StringProperty item, boolean empty) {
                super.updateItem(item, empty);
                setText(null);
                if (boundProp != null) {
                    field.textProperty().unbindBidirectional(boundProp);
                    boundProp = null;
                }
                if (empty || item == null) {
                    setGraphic(null);
                    return;
                }
                boundProp = item;
                field.textProperty().bindBidirectional(boundProp);
                setGraphic(field);
            }
        };
    }
}
