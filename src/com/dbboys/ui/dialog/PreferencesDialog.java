package com.dbboys.ui.dialog;

import com.dbboys.infra.ai.AiAuthClient;
import com.dbboys.infra.config.ConfigManager;
import com.dbboys.infra.config.SystemMetadataFilter;
import com.dbboys.infra.config.UpgradeUtil;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.service.export.DataMaskRule;
import com.dbboys.service.export.DataMaskSpec;
import com.dbboys.service.export.DataMasker;
import com.dbboys.service.export.ExportPreferences;
import com.dbboys.service.export.MaskColumnCategory;
import com.dbboys.service.export.StringReplacer;
import com.dbboys.ui.component.CustomPasswordField;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.ui.controller.AiController;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class PreferencesDialog {
    private record RuleChoice(String key, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private static final class DialogState {
        private final AlertUtil.ContentDialog dialog;
        private boolean restartNeeded;

        private DialogState(AlertUtil.ContentDialog dialog) {
            this.dialog = dialog;
        }
    }

    private PreferencesDialog() {
    }

    public static void showAndWait() {
        DialogState state = buildDialog();
        state.dialog.showAndWait();
        if (state.restartNeeded) {
            showRestartConfirm();
        }
    }

    private static DialogState buildDialog() {
        Map<String, String> defaults = ConfigManager.getDefaults();

        String initialAiModel = normalizeAiModel(ConfigManager.getProperty("AI_MODEL", defaults.get("AI_MODEL")));
        ComboBox<String> aiModelBox = new ComboBox<>();
        List<String> modelItems = new ArrayList<>(AiController.getAvailableModels());
        if (!modelItems.contains(initialAiModel)) {
            modelItems.add(0, initialAiModel);
        }
        aiModelBox.setItems(FXCollections.observableArrayList(modelItems));
        aiModelBox.getSelectionModel().select(initialAiModel);
        aiModelBox.setMaxWidth(Double.MAX_VALUE);

        CustomPasswordField aiApiKeyField = new CustomPasswordField();
        aiApiKeyField.setText(AiAuthClient.getApiToken(initialAiModel));
        aiApiKeyField.setMaxWidth(Double.MAX_VALUE);
        aiModelBox.valueProperty().addListener((obs, oldModel, newModel) -> {
            if (newModel != null && !newModel.isBlank()) {
                aiApiKeyField.setText(AiAuthClient.getApiToken(newModel));
            }
        });
        aiModelBox.setCellFactory(lv -> new javafx.scene.control.ListCell<String>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : AiController.modelDisplayLabel(item));
            }
        });
        aiModelBox.setButtonCell(new javafx.scene.control.ListCell<String>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : AiController.modelDisplayLabel(item));
            }
        });

        TextField aiLocalModelField = new TextField(AiAuthClient.getLocalModelName());
        aiLocalModelField.setMaxWidth(Double.MAX_VALUE);
        TextField aiLocalBaseUrlField = new TextField(AiAuthClient.getLocalBaseUrl());
        aiLocalBaseUrlField.setMaxWidth(Double.MAX_VALUE);
        Label aiLocalModelLabel = new Label();
        aiLocalModelLabel.textProperty().bind(I18n.bind("preferences.local_model_name", "本地模型名："));
        Label aiLocalBaseUrlLabel = new Label();
        aiLocalBaseUrlLabel.textProperty().bind(I18n.bind("preferences.local_base_url", "本地接口地址："));
        Runnable updateLocalFieldsState = () -> {
            boolean localSelected = AiAuthClient.LOCAL_MODEL_ID.equals(aiModelBox.getValue());
            aiLocalModelField.setDisable(!localSelected);
            aiLocalBaseUrlField.setDisable(!localSelected);
            aiLocalModelLabel.setDisable(!localSelected);
            aiLocalBaseUrlLabel.setDisable(!localSelected);
        };
        aiModelBox.valueProperty().addListener((obs, oldModel, newModel) -> updateLocalFieldsState.run());

        TextField keepAliveField = new TextField(normalizeKeepAliveSeconds(
                ConfigManager.getProperty("CONNECT_KEEPALIVE_SECONDS", "180")));
        keepAliveField.setTextFormatter(new TextFormatter<>(change ->
                change.getControlNewText().matches("\\d*") ? change : null));
        keepAliveField.setMaxWidth(180);
        keepAliveField.setTooltip(new Tooltip(I18n.t("preferences.keepalive_tooltip", "单位：秒；0 表示关闭长连接超时检测")));

        CheckBox exportSqlCheckLobBox = new CheckBox();
        exportSqlCheckLobBox.textProperty().bind(I18n.bind("preferences.export_sql_check_lob", "导出 SQL 脚本时检查大对象"));
        exportSqlCheckLobBox.setSelected(Boolean.parseBoolean(ConfigManager.getProperty(
                ExportPreferences.KEY_EXPORT_SQL_CHECK_LOB, "true")));

        CheckBox exportDataPromptMaskBox = new CheckBox();
        exportDataPromptMaskBox.textProperty().bind(I18n.bind("preferences.export_data_prompt_mask", "导出数据时提示脱敏"));
        exportDataPromptMaskBox.setSelected(ExportPreferences.isExportDataPromptMask());

        ComboBox<RuleChoice> stringRuleBox = ruleBox(MaskColumnCategory.STRING, true);
        stringRuleBox.getSelectionModel().select(ruleChoice(stringRuleBox.getItems(), ExportPreferences.configuredStringRuleValue()));

        ComboBox<RuleChoice> numericRuleBox = ruleBox(MaskColumnCategory.NUMERIC, false);
        numericRuleBox.getSelectionModel().select(ruleChoice(numericRuleBox.getItems(), ExportPreferences.configuredNumericRule().name()));

        ComboBox<RuleChoice> dateRuleBox = ruleBox(MaskColumnCategory.TEMPORAL, false);
        dateRuleBox.getSelectionModel().select(ruleChoice(dateRuleBox.getItems(), ExportPreferences.configuredTemporalRule().name()));

        ComboBox<RuleChoice> lobRuleBox = ruleBox(MaskColumnCategory.LOB, false);
        lobRuleBox.getSelectionModel().select(ruleChoice(lobRuleBox.getItems(), ExportPreferences.configuredLobRule().name()));

        List<StringReplacer.Rule> customRules = new ArrayList<>(StringReplacer.fromJson(
                ConfigManager.getProperty(ExportPreferences.KEY_MASK_STRING_REPLACEMENTS, "[]")));
        Button customReplaceButton = new Button();
        customReplaceButton.setGraphic(IconFactory.group(IconPaths.RESULTSET_EDITABLE, 0.63));
        customReplaceButton.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
        customReplaceButton.getStyleClass().add("small");
        customReplaceButton.setTooltip(new Tooltip(I18n.t("preferences.custom_replace.tooltip", "自定义字符串替换")));

        Label customStatusLabel = new Label();
        customStatusLabel.setStyle("-fx-font-size: 11px; -fx-opacity: 0.8;");
        Runnable updateCustomStatus = () -> customStatusLabel.setText(customRules.isEmpty()
                ? I18n.t("preferences.custom_replace.empty", "未配置替换")
                : I18n.t("preferences.custom_replace.count", "已配置 %d 条").formatted(customRules.size()));
        updateCustomStatus.run();

        HBox customReplaceBox = new HBox(6, customReplaceButton, customStatusLabel);
        customReplaceBox.setAlignment(Pos.CENTER_LEFT);

        Label aiModelLabel = new Label();
        aiModelLabel.textProperty().bind(I18n.bind("preferences.ai_model", "默认 AI 模型："));
        Label aiApiKeyLabel = new Label();
        aiApiKeyLabel.textProperty().bind(I18n.bind("preferences.api_key", "模型 API KEY："));
        Label keepAliveLabel = new Label();
        keepAliveLabel.textProperty().bind(I18n.bind("preferences.keepalive_seconds", "长连接超时检测（秒）："));
        Label customReplaceLabel = new Label();
        customReplaceLabel.textProperty().bind(I18n.bind("preferences.custom_replace.label", "自定义字符串替换："));
        Label stringLabel = new Label();
        stringLabel.textProperty().bind(I18n.bind("preferences.mask_default.string", "字符列默认规则："));
        Label numericLabel = new Label();
        numericLabel.textProperty().bind(I18n.bind("preferences.mask_default.numeric", "数字列默认规则："));
        Label dateLabel = new Label();
        dateLabel.textProperty().bind(I18n.bind("preferences.mask_default.date", "日期列默认规则："));
        Label lobLabel = new Label();
        lobLabel.textProperty().bind(I18n.bind("preferences.mask_default.lob", "大对象列默认规则："));

        Label stringPreview = previewLabel(stringRuleBox);
        Label numericPreview = previewLabel(numericRuleBox);
        Label datePreview = previewLabel(dateRuleBox);
        Label lobPreview = previewLabel(lobRuleBox);

        GridPane aiGrid = newFormGrid(false);
        aiGrid.add(aiModelLabel, 0, 0);
        aiGrid.add(aiModelBox, 1, 0);
        aiGrid.add(aiApiKeyLabel, 0, 1);
        aiGrid.add(aiApiKeyField, 1, 1);
        updateLocalFieldsState.run();
        aiGrid.add(aiLocalModelLabel, 0, 2);
        aiGrid.add(aiLocalModelField, 1, 2);
        aiGrid.add(aiLocalBaseUrlLabel, 0, 3);
        aiGrid.add(aiLocalBaseUrlField, 1, 3);
        Tab aiTab = newFormTab("preferences.tab.ai", "AI", aiGrid, restartHintLabel());

        GridPane connGrid = newFormGrid(false);
        connGrid.add(keepAliveLabel, 0, 0);
        connGrid.add(keepAliveField, 1, 0);
        Label keepAliveHintLabel = hintLabel("preferences.keepalive_tooltip", "单位：秒；0 表示关闭长连接超时检测");
        Tab connectionTab = newFormTab("preferences.tab.connection", "连接",
                connGrid, keepAliveHintLabel, restartHintLabel());

        GridPane exportGrid = newFormGrid(true);
        exportGrid.add(exportSqlCheckLobBox, 0, 0, 3, 1);
        exportGrid.add(exportDataPromptMaskBox, 0, 1, 3, 1);
        exportGrid.add(customReplaceLabel, 0, 2);
        exportGrid.add(customReplaceBox, 1, 2);
        exportGrid.add(stringLabel, 0, 3);
        exportGrid.add(stringRuleBox, 1, 3);
        exportGrid.add(stringPreview, 2, 3);
        exportGrid.add(numericLabel, 0, 4);
        exportGrid.add(numericRuleBox, 1, 4);
        exportGrid.add(numericPreview, 2, 4);
        exportGrid.add(dateLabel, 0, 5);
        exportGrid.add(dateRuleBox, 1, 5);
        exportGrid.add(datePreview, 2, 5);
        exportGrid.add(lobLabel, 0, 6);
        exportGrid.add(lobRuleBox, 1, 6);
        exportGrid.add(lobPreview, 2, 6);

        Label maskHintLabel = hintLabel("preferences.mask_default.hint",
                "勾选导出数据时提示脱敏，按默认配置的规则脱敏数据，不勾选，直接导出数据不脱敏。如果置空但列有非空约束，该列不脱敏。");
        Tab exportTab = newFormTab("preferences.tab.export", "导出与脱敏", exportGrid, maskHintLabel);

        CheckBox showSystemMetadataBox = new CheckBox();
        showSystemMetadataBox.textProperty().bind(I18n.bind("preferences.metadata.show_system",
                "显示非关键系统库/模式"));
        showSystemMetadataBox.setSelected(Boolean.parseBoolean(ConfigManager.getProperty(
                SystemMetadataFilter.KEY_SHOW_SYSTEM_METADATA, "false")));
        Label metadataHintLabel = hintLabel("preferences.metadata.show_system.hint",
                "勾选后加载显示下列系统库/模式；不勾选则排除。保存后重新展开或刷新左侧树节点生效，无需重启。");
        Label excludedLabel = new Label();
        excludedLabel.textProperty().bind(I18n.bind("preferences.metadata.excluded_list_label",
                "各数据库默认排除的对象（未勾选上方选项时排除）："));
        excludedLabel.setWrapText(true);

        TableView<SystemMetadataFilter.ExclusionRule> excludedTable =
                new TableView<>(FXCollections.observableArrayList(SystemMetadataFilter.exclusionRules()));
        excludedTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        TableColumn<SystemMetadataFilter.ExclusionRule, String> dbTypeCol = new TableColumn<>();
        dbTypeCol.textProperty().bind(I18n.bind("preferences.metadata.col.dbtype", "数据库类型"));
        dbTypeCol.setPrefWidth(110);
        dbTypeCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().dbType()));
        TableColumn<SystemMetadataFilter.ExclusionRule, String> kindCol = new TableColumn<>();
        kindCol.textProperty().bind(I18n.bind("preferences.metadata.col.kind", "对象类别"));
        kindCol.setPrefWidth(80);
        kindCol.setCellValueFactory(c -> Bindings.createStringBinding(
                () -> SystemMetadataFilter.KIND_DATABASE.equals(c.getValue().kind())
                        ? I18n.t("preferences.metadata.kind.database", "数据库")
                        : I18n.t("preferences.metadata.kind.schema", "模式"),
                I18n.localeProperty()));
        TableColumn<SystemMetadataFilter.ExclusionRule, String> patternCol = new TableColumn<>();
        patternCol.textProperty().bind(I18n.bind("preferences.metadata.col.objects", "默认排除对象/规则"));
        patternCol.setPrefWidth(380);
        patternCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().pattern()));
        excludedTable.getColumns().addAll(dbTypeCol, kindCol, patternCol);
        excludedTable.setPlaceholder(new Label());

        VBox metadataContent = new VBox(10, showSystemMetadataBox, metadataHintLabel, excludedLabel, excludedTable);
        metadataContent.setPadding(new Insets(12));
        metadataContent.setFillWidth(true);
        VBox.setVgrow(excludedTable, Priority.ALWAYS);
        Tab metadataTab = new Tab();
        metadataTab.textProperty().bind(I18n.bind("preferences.tab.metadata", "元数据"));
        metadataTab.setClosable(false);
        metadataTab.setContent(metadataContent);

        TabPane tabPane = new TabPane(aiTab, connectionTab, exportTab, metadataTab);

        ButtonType resetType = new ButtonType(I18n.t("preferences.reset", "重置"), ButtonBar.ButtonData.LEFT);
        ButtonType okType = new ButtonType(I18n.t("common.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("preferences.title", "首选项"),
                tabPane,
                800,
                560,
                resetType,
                okType,
                cancelType);
        DialogState state = new DialogState(dialog);
        Stage stage = dialog.getStage();

        customReplaceButton.setOnAction(event -> {
            List<StringReplacer.Rule> picked = StringReplaceDialog.showAndWait(stage, List.copyOf(customRules));
            if (picked != null) {
                customRules.clear();
                customRules.addAll(picked);
                updateCustomStatus.run();
            }
        });

        Button resetButton = dialog.getButton(resetType);
        resetButton.setDefaultButton(false);
        resetButton.setCancelButton(false);
        resetButton.setTooltip(new Tooltip(I18n.t("preferences.reset.tooltip", "恢复默认值（点击确认后保存）")));
        resetButton.setOnAction(event -> {
            aiModelBox.getSelectionModel().select(normalizeAiModel(defaults.get("AI_MODEL")));
            aiLocalModelField.setText(AiAuthClient.DEFAULT_LOCAL_MODEL_NAME);
            aiLocalBaseUrlField.setText(AiAuthClient.DEFAULT_LOCAL_BASE_URL);
            updateLocalFieldsState.run();
            keepAliveField.setText(normalizeKeepAliveSeconds(defaults.get("CONNECT_KEEPALIVE_SECONDS")));
            exportSqlCheckLobBox.setSelected(Boolean.parseBoolean(defaults.get(ExportPreferences.KEY_EXPORT_SQL_CHECK_LOB)));
            exportDataPromptMaskBox.setSelected(Boolean.parseBoolean(defaults.get(ExportPreferences.KEY_EXPORT_DATA_PROMPT_MASK)));
            stringRuleBox.getSelectionModel().select(ruleChoice(stringRuleBox.getItems(), defaults.get(ExportPreferences.KEY_MASK_DEFAULT_STRING)));
            numericRuleBox.getSelectionModel().select(ruleChoice(numericRuleBox.getItems(), defaults.get(ExportPreferences.KEY_MASK_DEFAULT_NUMERIC)));
            dateRuleBox.getSelectionModel().select(ruleChoice(dateRuleBox.getItems(), defaults.get(ExportPreferences.KEY_MASK_DEFAULT_DATE)));
            lobRuleBox.getSelectionModel().select(ruleChoice(lobRuleBox.getItems(), defaults.get(ExportPreferences.KEY_MASK_DEFAULT_LOB)));
            customRules.clear();
            customRules.addAll(StringReplacer.fromJson(defaults.get(ExportPreferences.KEY_MASK_STRING_REPLACEMENTS)));
            showSystemMetadataBox.setSelected(Boolean.parseBoolean(
                    defaults.get(SystemMetadataFilter.KEY_SHOW_SYSTEM_METADATA)));
            updateCustomStatus.run();
        });

        Button okButton = dialog.getButton(okType);
        okButton.getStyleClass().add("accent");
        okButton.setOnAction(event -> {
            String newAiModel = aiModelBox.getValue() == null ? "" : aiModelBox.getValue().trim();
            if (newAiModel.isEmpty()) {
                showNotice(stage,
                        I18n.t("preferences.title", "首选项"),
                        I18n.t("preferences.error.ai_model_empty", "默认 AI 模型不能为空"));
                tabPane.getSelectionModel().select(aiTab);
                aiModelBox.requestFocus();
                return;
            }
            String keepAliveText = keepAliveField.getText() == null ? "" : keepAliveField.getText().trim();
            long keepAliveSeconds;
            try {
                keepAliveSeconds = Long.parseLong(keepAliveText);
                if (keepAliveSeconds < 0 || keepAliveSeconds > Integer.MAX_VALUE) {
                    throw new NumberFormatException("out of range");
                }
            } catch (NumberFormatException e) {
                showNotice(stage,
                        I18n.t("preferences.title", "首选项"),
                        I18n.t("preferences.error.keepalive_invalid", "长连接超时检测必须是不小于 0 的整数（秒）"));
                tabPane.getSelectionModel().select(connectionTab);
                keepAliveField.requestFocus();
                return;
            }

            boolean localSelected = AiAuthClient.LOCAL_MODEL_ID.equals(newAiModel);
            String localModelName = aiLocalModelField.getText() == null ? "" : aiLocalModelField.getText().trim();
            String localBaseUrl = aiLocalBaseUrlField.getText() == null ? "" : aiLocalBaseUrlField.getText().trim();
            if (localSelected && localModelName.isEmpty()) {
                showNotice(stage,
                        I18n.t("preferences.title", "首选项"),
                        I18n.t("preferences.error.local_model_empty", "本地模型名不能为空"));
                tabPane.getSelectionModel().select(aiTab);
                aiLocalModelField.requestFocus();
                return;
            }

            try {
                String apiKey = aiApiKeyField.getText() == null ? "" : aiApiKeyField.getText().trim();
                AiAuthClient.setApiToken(newAiModel, apiKey);
            } catch (Exception e) {
                String errorMessage = e.getMessage();
                if (errorMessage == null || errorMessage.isBlank()) {
                    errorMessage = I18n.t("common.error", "错误");
                }
                showNotice(stage, I18n.t("common.error", "错误"), errorMessage);
                tabPane.getSelectionModel().select(aiTab);
                aiApiKeyField.requestFocus();
                return;
            }

            String newKeepAlive = Long.toString(keepAliveSeconds);
            String oldKeepAlive = normalizeKeepAliveSeconds(ConfigManager.getProperty("CONNECT_KEEPALIVE_SECONDS", "180"));
            boolean restartNeeded = !newAiModel.equals(initialAiModel) || !newKeepAlive.equals(oldKeepAlive);

            Map<String, String> updates = new LinkedHashMap<>();
            updates.put("AI_MODEL", newAiModel);
            updates.put("AI_LOCAL_MODEL_NAME",
                    localModelName.isEmpty() ? AiAuthClient.DEFAULT_LOCAL_MODEL_NAME : localModelName);
            updates.put("AI_LOCAL_BASE_URL", localBaseUrl);
            updates.put("CONNECT_KEEPALIVE_SECONDS", newKeepAlive);
            updates.put(ExportPreferences.KEY_EXPORT_SQL_CHECK_LOB,
                    Boolean.toString(exportSqlCheckLobBox.isSelected()));
            updates.put(ExportPreferences.KEY_EXPORT_DATA_PROMPT_MASK,
                    Boolean.toString(exportDataPromptMaskBox.isSelected()));
            updates.put(ExportPreferences.KEY_MASK_DEFAULT_STRING, selectedKey(stringRuleBox));
            updates.put(ExportPreferences.KEY_MASK_DEFAULT_NUMERIC, selectedKey(numericRuleBox));
            updates.put(ExportPreferences.KEY_MASK_DEFAULT_DATE, selectedKey(dateRuleBox));
            updates.put(ExportPreferences.KEY_MASK_DEFAULT_LOB, selectedKey(lobRuleBox));
            updates.put(ExportPreferences.KEY_MASK_STRING_REPLACEMENTS, StringReplacer.toJson(customRules));
            updates.put(SystemMetadataFilter.KEY_SHOW_SYSTEM_METADATA,
                    Boolean.toString(showSystemMetadataBox.isSelected()));
            ConfigManager.setProperties(updates);
            state.restartNeeded = restartNeeded;
            stage.close();
        });

        Button cancelButton = dialog.getButton(cancelType);
        cancelButton.setOnAction(event -> stage.close());
        dialog.getFrame().scene.setOnKeyPressed(null);
        return state;
    }

    private static void showRestartConfirm() {
        ButtonType nowType = new ButtonType(I18n.t("preferences.restart.now", "立即重启"), ButtonBar.ButtonData.OK_DONE);
        ButtonType laterType = new ButtonType(I18n.t("preferences.restart.later", "稍后重启"), ButtonBar.ButtonData.CANCEL_CLOSE);
        Label message = new Label(I18n.t("preferences.restart.content",
                "参数已保存到 config.properties。默认 AI 模型或长连接超时检测已修改，重启软件后生效。是否立即重启软件？"));
        message.getStyleClass().add("alert-message-label");
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("preferences.restart.title", "需要重启"),
                message,
                440,
                Region.USE_COMPUTED_SIZE,
                nowType,
                laterType);
        dialog.getButton(nowType).getStyleClass().add("accent");
        if (dialog.showAndWait() == nowType) {
            UpgradeUtil.restartExecutable();
        }
    }

    private static void showNotice(Stage ownerStage, String title, String noticeText) {
        Label message = new Label(noticeText);
        message.getStyleClass().add("alert-message-label");
        ButtonType okType = new ButtonType(I18n.t("common.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                title,
                message,
                400,
                Region.USE_COMPUTED_SIZE,
                ownerStage,
                okType);
        dialog.getButton(okType).getStyleClass().add("accent");
        dialog.showAndWait();
    }

    private static GridPane newFormGrid(boolean withPreview) {
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        ColumnConstraints labelCol = new ColumnConstraints();
        labelCol.setMinWidth(Region.USE_PREF_SIZE);
        ColumnConstraints fieldCol = new ColumnConstraints();
        fieldCol.setHgrow(Priority.ALWAYS);
        fieldCol.setFillWidth(true);
        grid.getColumnConstraints().addAll(labelCol, fieldCol);
        if (withPreview) {
            ColumnConstraints previewCol = new ColumnConstraints();
            previewCol.setMinWidth(115);
            previewCol.setPrefWidth(130);
            grid.getColumnConstraints().add(previewCol);
        }
        return grid;
    }

    private static Label restartHintLabel() {
        return hintLabel("preferences.restart.hint", "默认 AI 模型、长连接超时检测修改后需重启软件生效。");
    }

    private static Label hintLabel(String key, String fallback) {
        Label label = new Label();
        label.textProperty().bind(I18n.bind(key, fallback));
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        label.setStyle("-fx-font-size: 12px; -fx-opacity: 0.85;");
        return label;
    }

    private static Tab newFormTab(String key, String fallback, GridPane grid, Label... hints) {
        List<javafx.scene.Node> children = new ArrayList<>();
        children.add(grid);
        children.addAll(List.of(hints));
        VBox content = new VBox(12, children.toArray(javafx.scene.Node[]::new));
        content.setPadding(new Insets(12, 10, 10, 10));
        content.setFillWidth(true);
        Tab tab = new Tab();
        tab.textProperty().bind(I18n.bind(key, fallback));
        tab.setClosable(false);
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        tab.setContent(scroll);
        return tab;
    }

    private static Label previewLabel(ComboBox<RuleChoice> box) {
        Label label = new Label();
        label.setWrapText(true);
        label.setStyle("-fx-font-size: 11px; -fx-opacity: 0.8;");
        label.setTooltip(new Tooltip(I18n.t("preferences.mask_preview.tooltip", "当前规则脱敏示例")));
        Runnable update = () -> label.setText(previewText(box.getSelectionModel().getSelectedItem()));
        box.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> update.run());
        update.run();
        return label;
    }

    private static String previewText(RuleChoice choice) {
        if (choice == null) return "";
        if (ExportPreferences.STRING_AUTO_RULE.equals(choice.key())) {
            return I18n.t("preferences.mask_preview.auto", "按列数据特征识别");
        }
        try {
            DataMaskRule rule = DataMaskRule.valueOf(choice.key());
            if (rule == DataMaskRule.NONE) {
                return I18n.t("export.mask.rule.none", "不脱敏");
            }
            String masked = DataMasker.applyMask(DataMasker.sampleInputForRule(rule),
                    new DataMaskSpec(rule, DataMasker.defaultParameter(rule)));
            return masked == null ? "NULL" : masked;
        } catch (Exception ignored) {
            return "";
        }
    }

    private static ComboBox<RuleChoice> ruleBox(MaskColumnCategory category, boolean includeAuto) {
        List<RuleChoice> items = new ArrayList<>();
        if (includeAuto) {
            items.add(new RuleChoice(ExportPreferences.STRING_AUTO_RULE,
                    I18n.t("preferences.mask_rule.auto", "自动识别脱敏")));
        }
        for (DataMaskRule rule : ExportPreferences.allowedRules(category)) {
            items.add(new RuleChoice(rule.name(), rule.label()));
        }
        ComboBox<RuleChoice> box = new ComboBox<>(FXCollections.observableArrayList(items));
        box.setMaxWidth(Double.MAX_VALUE);
        return box;
    }

    private static RuleChoice ruleChoice(List<RuleChoice> items, String key) {
        for (RuleChoice item : items) {
            if (item.key.equalsIgnoreCase(key)) {
                return item;
            }
        }
        return items.isEmpty() ? null : items.get(0);
    }

    private static String selectedKey(ComboBox<RuleChoice> box) {
        RuleChoice selected = box.getSelectionModel().getSelectedItem();
        return selected == null ? DataMaskRule.NONE.name() : selected.key();
    }

    private static String normalizeAiModel(String model) {
        String fallback = ConfigManager.getDefaults().get("AI_MODEL");
        return model == null || model.isBlank() ? fallback : model.trim();
    }

    private static String normalizeKeepAliveSeconds(String raw) {
        try {
            long v = Long.parseLong(raw == null ? "" : raw.trim());
            if (v >= 0 && v <= Integer.MAX_VALUE) {
                return Long.toString(v);
            }
        } catch (NumberFormatException ignored) {
        }
        return ConfigManager.getDefaults().get("CONNECT_KEEPALIVE_SECONDS");
    }
}
