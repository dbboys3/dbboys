package com.dbboys.ui.dialog;

import com.dbboys.app.AppState;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.DataMaskRule;
import com.dbboys.service.export.DataMaskRuleDetector;
import com.dbboys.service.export.DataMaskSpec;
import com.dbboys.service.export.ExportPreferences;
import com.dbboys.service.export.MaskColumnInfo;
import com.dbboys.service.export.MaskColumnCategory;
import com.dbboys.service.export.DataMasker;
import com.dbboys.ui.component.CustomTableView;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.util.ArrayList;
import java.util.LinkedHashMap;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class DataMaskSettingsDialog {
    private static final class MaskRow {
        final String columnName;
        final String dataType;
        final boolean lob;
        final MaskColumnCategory category;
        final ComboBox<DataMaskRule> ruleBox;
        final TextField paramField = new TextField();
        final StringProperty preview = new SimpleStringProperty("");

        MaskRow(MaskColumnInfo column, DataMaskRule initialRule) {
            this.columnName = column.name();
            this.dataType = column.dataType();
            this.lob = column.lob();
            this.category = column.category();
            this.ruleBox = new ComboBox<>(FXCollections.observableArrayList(rulesForColumn(column)));
            ruleBox.setPrefWidth(175);
            paramField.setPrefWidth(195);
            paramField.setMaxWidth(Double.MAX_VALUE);
            DataMaskRule selected = initialRule != null ? initialRule : DataMaskRule.NONE;
            ruleBox.getSelectionModel().select(selected);
            applyRuleParameter(selected);
        }

        void applyRuleParameter(DataMaskRule rule) {
            paramField.setDisable(rule == null || !rule.takesParameter());
            paramField.setPromptText(paramPrompt(rule));
            paramField.setText(rule.takesParameter() ? DataMasker.defaultParameter(rule) : "");
        }
    }

    private static List<DataMaskRule> rulesForColumn(MaskColumnInfo column) {
        MaskColumnCategory category = column == null ? MaskColumnCategory.OTHER : column.category();
        List<DataMaskRule> rules = new ArrayList<>(ExportPreferences.allowedRules(category));
        if (rules.size() <= 1 && category == MaskColumnCategory.OTHER) {
            for (DataMaskRule rule : DataMaskRule.values()) {
                if (DataMasker.isRuleApplicable(rule, category) && !rules.contains(rule)) rules.add(rule);
            }
        }
        return rules;
    }

    private DataMaskSettingsDialog() {
    }

    public static DataMaskConfig showDialog(List<MaskColumnInfo> rawColumns) {
        return showDialog(rawColumns, null);
    }

    /**
     * @return 确认返回脱敏配置（可能为空配置）；取消/关闭返回 null
     */
    public static DataMaskConfig showDialog(List<MaskColumnInfo> rawColumns,
                                            Map<String, List<String>> sampleValuesByColumn) {
        return showDialog(rawColumns, sampleValuesByColumn, java.util.Set.of());
    }

    public static DataMaskConfig showDialog(List<MaskColumnInfo> rawColumns,
                                            Map<String, List<String>> sampleValuesByColumn,
                                            java.util.Set<String> pkColumnNames) {
        Map<String, MaskColumnInfo> merged = new LinkedHashMap<>();
        for (MaskColumnInfo column : rawColumns == null ? List.<MaskColumnInfo>of() : rawColumns) {
            if (column == null || column.name().isBlank()) continue;
            merged.merge(column.name(), column, MaskColumnInfo::mergeWith);
        }
        Map<String, List<String>> samplesByColumn = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (sampleValuesByColumn != null) {
            samplesByColumn.putAll(sampleValuesByColumn);
        }
        List<MaskRow> rows = new ArrayList<>();
        for (MaskColumnInfo column : merged.values()) {
            rows.add(new MaskRow(column,
                    ExportPreferences.initialDialogRule(column.category(), samplesByColumn.get(column.name()), column.name())));
        }

        Label hintLabel = new Label();
        hintLabel.textProperty().bind(I18n.bind("export.mask.hint",
                "提示：各列初始规则按“首选项”的默认脱敏规则预选（字符规则为“自动识别脱敏”时按采样数据识别）；字符掩码仅适用于字符串列，随机数适用于数字列，随机日期适用于日期时间列，置空将非 NULL 值写为 NULL；大对象列可选不脱敏或置空；点“按数据特征自动识别”可按采样数据自动选规则；数据库 NULL 保持为空。"));
        hintLabel.setWrapText(true);
        hintLabel.setMaxWidth(Double.MAX_VALUE);
        hintLabel.setStyle("-fx-font-size: 12px;");

        Label batchLabel = new Label(I18n.t("export.mask.batch.label", "统一规则"));
        ComboBox<DataMaskRule> batchRuleBox = new ComboBox<>(FXCollections.observableArrayList(DataMaskRule.values()));
        batchRuleBox.getSelectionModel().select(DataMaskRule.NONE);
        batchRuleBox.setPrefWidth(180);

        Button applyAllButton = new Button(I18n.t("export.mask.apply_all", "应用到全部列"));
        applyAllButton.textProperty().bind(I18n.bind("export.mask.apply_all", "应用到全部列"));
        applyAllButton.setOnAction(e -> {
            DataMaskRule selected = batchRuleBox.getSelectionModel().getSelectedItem();
            if (selected == null) return;
            for (MaskRow row : rows) {
                if (DataMasker.isRuleApplicable(selected, row.category)) {
                    row.ruleBox.getSelectionModel().select(selected);
                }
            }
        });

        Button resetNoneButton = new Button();
        resetNoneButton.textProperty().bind(I18n.bind("export.mask.reset_none", "全部设为不脱敏"));
        resetNoneButton.setOnAction(e -> {
            for (MaskRow row : rows) {
                row.ruleBox.getSelectionModel().select(DataMaskRule.NONE);
            }
        });

        Button autoDetectButton = new Button();
        autoDetectButton.textProperty().bind(I18n.bind("export.mask.auto_detect", "按数据特征自动识别"));
        javafx.scene.control.Tooltip autoTooltip = new javafx.scene.control.Tooltip(
                I18n.t("export.mask.auto_detect_tooltip",
                        "根据各列采样数据特征自动选择脱敏规则，未识别出的列保持不脱敏，数字、日期时间和大对象列不处理"));
        autoTooltip.setWrapText(true);
        autoDetectButton.setTooltip(autoTooltip);
        autoDetectButton.setOnAction(e -> {
            for (MaskRow row : rows) {
                if (row.category == MaskColumnCategory.NUMERIC
                        || row.category == MaskColumnCategory.TEMPORAL
                        || row.category == MaskColumnCategory.LOB) {
                    continue;
                }
                DataMaskRule detected = DataMaskRuleDetector.detect(row.columnName, samplesByColumn.get(row.columnName));
                DataMaskRule selected = DataMasker.autoRuleForColumn(row.category, detected);
                row.ruleBox.getSelectionModel().select(selected);
            }
        });

        HBox topBar = new HBox(8, batchLabel, batchRuleBox, applyAllButton, autoDetectButton, resetNoneButton);
        topBar.setAlignment(Pos.CENTER_LEFT);

        CustomTableView<MaskRow> tableView = new CustomTableView<>();
        tableView.setContextMenu(null);
        tableView.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        tableView.setSortPolicy(p -> false);
        tableView.setPlaceholder(new Label(""));
        buildColumns(tableView);
        for (MaskRow row : rows) {
            bindRow(row);
        }
        tableView.setItems(FXCollections.observableArrayList(rows));
        VBox.setVgrow(tableView, Priority.ALWAYS);

        VBox content = new VBox(8, topBar, hintLabel, tableView);
        content.setPadding(new Insets(4));
        content.setFillWidth(true);
        hintLabel.prefWidthProperty().bind(content.widthProperty().subtract(8));
        hintLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);

        ButtonType okType = new ButtonType(I18n.t("common.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        Window owner = AppState.getWindow();
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("export.mask.settings.title", "脱敏设置"), content, 860, 560, owner, okType, cancelType);
        dialog.getStage().titleProperty().bind(I18n.bind("export.mask.settings.title", "脱敏设置"));
        Button okButton = dialog.getButton(okType);
        okButton.textProperty().bind(I18n.bind("common.confirm", "确认"));
        Button cancelButton = dialog.getButton(cancelType);
        cancelButton.textProperty().bind(I18n.bind("common.cancel", "取消"));
        okButton.setDefaultButton(true);

        DataMaskConfig[] resultHolder = new DataMaskConfig[1];
        okButton.addEventFilter(ActionEvent.ACTION, e -> {
            e.consume();
            Map<String, DataMaskSpec> specs = new LinkedHashMap<>();
            List<String> riskyPkColumns = new ArrayList<>();
            for (MaskRow row : rows) {
                DataMaskRule rule = row.ruleBox.getSelectionModel().getSelectedItem();
                if (rule == null || rule == DataMaskRule.NONE
                        || !DataMasker.isRuleApplicable(rule, row.category)) {
                    continue;
                }
                String paramError = DataMasker.validateParameter(rule, row.paramField.getText());
                if (paramError != null) {
                    int index = rows.indexOf(row);
                    tableView.getSelectionModel().clearAndSelect(index);
                    tableView.scrollTo(index);
                    row.paramField.requestFocus();
                    AlertUtil.showAlert(I18n.t("export.mask.settings.title", "脱敏设置"),
                            I18n.t("metadata.datagen.error.invalid_param", "列\"%s\"的参数无效：%s")
                                    .formatted(row.columnName, paramError),
                            dialog.getStage());
                    return;
                }
                specs.put(row.columnName, new DataMaskSpec(rule, row.paramField.getText()));
                if (pkColumnNames != null && pkColumnNames.contains(row.columnName)
                        && (rule == DataMaskRule.NAME || rule == DataMaskRule.PARTIAL
                        || rule == DataMaskRule.ADDRESS || rule == DataMaskRule.CARD)) {
                    riskyPkColumns.add(row.columnName);
                }
            }
            if (!riskyPkColumns.isEmpty() && !AlertUtil.CustomAlertConfirm(
                    I18n.t("common.hint", "提示"),
                    I18n.t("export.mask.pk_collision_warning",
                            "主键列 %s 使用了易产生重复值的掩码规则，可能导致主键冲突，是否继续？").formatted(String.join(", ", riskyPkColumns)),
                    dialog.getStage())) {
                return;
            }
            resultHolder[0] = specs.isEmpty() ? DataMaskConfig.none() : new DataMaskConfig(specs);
            dialog.getStage().close();
        });

        dialog.showAndWait();
        return resultHolder[0];
    }

    private static void buildColumns(CustomTableView<MaskRow> tableView) {
        TableColumn<MaskRow, String> nameCol = new TableColumn<>();
        nameCol.textProperty().bind(I18n.bind("export.mask.column.name", "列名"));
        nameCol.setCellValueFactory(cd -> new SimpleStringProperty(cd.getValue().columnName));
        nameCol.setPrefWidth(140);

        TableColumn<MaskRow, String> typeCol = new TableColumn<>();
        typeCol.textProperty().bind(I18n.bind("export.mask.column.type", "数据类型"));
        typeCol.setCellValueFactory(cd -> new SimpleStringProperty(cd.getValue().dataType));
        typeCol.setPrefWidth(125);

        TableColumn<MaskRow, Node> ruleCol = new TableColumn<>();
        ruleCol.textProperty().bind(I18n.bind("export.mask.column.rule", "脱敏方式"));
        ruleCol.setCellValueFactory(cd -> new SimpleObjectProperty<>(cd.getValue().ruleBox));
        ruleCol.setCellFactory(col -> graphicCell());
        ruleCol.setPrefWidth(175);

        TableColumn<MaskRow, Node> paramCol = new TableColumn<>();
        paramCol.textProperty().bind(I18n.bind("export.mask.column.param", "参数"));
        paramCol.setCellValueFactory(cd -> new SimpleObjectProperty<>(cd.getValue().paramField));
        paramCol.setCellFactory(col -> graphicCell());
        paramCol.setPrefWidth(190);

        TableColumn<MaskRow, String> previewCol = new TableColumn<>();
        previewCol.textProperty().bind(I18n.bind("export.mask.column.preview", "脱敏示例"));
        previewCol.setCellValueFactory(cd -> cd.getValue().preview);
        previewCol.setPrefWidth(205);

        tableView.getColumns().addAll(nameCol, typeCol, ruleCol, paramCol, previewCol);
        tableView.getColumns().forEach(c -> {
            c.setReorderable(false);
            c.setSortable(false);
        });
    }

    private static TableCell<MaskRow, Node> graphicCell() {
        return new TableCell<>() {
            @Override
            protected void updateItem(Node item, boolean empty) {
                super.updateItem(item, empty);
                setText(null);
                setGraphic(empty || item == null ? null : item);
            }
        };
    }

    private static void bindRow(MaskRow row) {
        row.ruleBox.getSelectionModel().selectedItemProperty().addListener((obs, oldRule, newRule) -> {
            if (newRule != null) {
                row.applyRuleParameter(newRule);
                updatePreview(row);
            }
        });
        row.paramField.textProperty().addListener((obs, oldText, newText) -> updatePreview(row));
        updatePreview(row);
    }

    private static void updatePreview(MaskRow row) {
        DataMaskRule rule = row.ruleBox.getSelectionModel().getSelectedItem();
        if (rule == null || rule == DataMaskRule.NONE) {
            row.preview.set("—");
            return;
        }
        String error = DataMasker.validateParameter(rule, row.paramField.getText());
        if (error != null) {
            row.preview.set(I18n.t("metadata.datagen.preview.invalid", "参数无效"));
            return;
        }
        String sample = DataMasker.sampleInputForRule(rule);
        String masked = DataMasker.applyMask(sample, new DataMaskSpec(rule, row.paramField.getText()));
        row.preview.set(masked == null ? "NULL" : masked);
    }

    private static String paramPrompt(DataMaskRule rule) {
        return switch (rule.paramKind()) {
            case PARTIAL -> I18n.t("export.mask.param.partial", "保留首,尾位数（如 3,4）");
            case NUMBER_RANGE -> I18n.t("export.mask.param.range", "最小值,最大值");
            case DATE_RANGE -> I18n.t("export.mask.param.date_range", "yyyy-MM-dd,yyyy-MM-dd");
            default -> I18n.t("export.mask.param.unused", "当前规则无需参数");
        };
    }
}
