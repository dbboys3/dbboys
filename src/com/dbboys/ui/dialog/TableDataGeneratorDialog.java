package com.dbboys.ui.dialog;

import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.Schema;
import com.dbboys.model.Table;
import com.dbboys.model.TreeData;
import com.dbboys.model.UpdateResult;
import com.dbboys.service.BackgroundSqlService;
import com.dbboys.service.datagen.ColumnGenerationSpec;
import com.dbboys.service.datagen.DataGenRule;
import com.dbboys.service.TableService;
import com.dbboys.service.datagen.DataGenerationLoadResult;
import com.dbboys.service.datagen.RandomDataGenerator;
import com.dbboys.ui.component.CustomTableView;
import com.dbboys.ui.component.CustomUserTextField;
import com.dbboys.ui.controller.tree.TreeNavigator;
import com.dbboys.ui.controller.tree.TreeObjectCrudHandler;
import com.dbboys.ui.controller.tree.TreeViewUtil;
import com.dbboys.ui.icon.DatabaseConnectionIcons;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.util.ReadOnlyGuard;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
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
import javafx.scene.control.TextFormatter;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.control.TreeItem;
import javafx.stage.Window;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CancellationException;

public class TableDataGeneratorDialog {
    private static final Logger log = LogManager.getLogger(TableDataGeneratorDialog.class);
    private static final double DIALOG_WIDTH = 980;
    private static final double DIALOG_HEIGHT = 680;
    private static final DateTimeFormatter TASK_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private final Table table;
    private final Connect connect;
    private final CatalogNode database;
    private final String tableName;
    private final String targetCatalog;
    private final String targetSchema;
    private final String qualifiedTableName;
    private final List<RowConfig> rows = new ArrayList<>();

    private final CustomTableView<RowConfig> tableView = new CustomTableView<>() {
        @Override
        public void copySelectionToClipboard() {
            Node focusOwner = getScene() == null ? null : getScene().getFocusOwner();
            if (focusOwner instanceof TextField textField) {
                textField.copy();
                return;
            }
            super.copySelectionToClipboard();
        }
    };
    private final CustomUserTextField rowCountField = new CustomUserTextField();
    private final CustomUserTextField threadCountField = new CustomUserTextField();
    private final Label statusLabel = new Label();
    private final Label paramHintLabel = new Label();
    private final Label constraintHintLabel = new Label();
    private final Label rowCountLabel = new Label();
    private final Label threadCountLabel = new Label();
    private final Button resetButton = new Button();
    private final Button refreshPreviewButton = new Button();

    private AlertUtil.ContentDialog dialog;
    private Button generateButton;
    private Task<DataGenerationLoadResult> loadTask;
    private long previewSeed = System.nanoTime();

    private static final class RowConfig {
        final ColumnsInfo column;
        final ComboBox<DataGenRule> ruleBox;
        final TextField paramField;
        final StringProperty preview = new SimpleStringProperty("");
        final int sampleIndex;

        RowConfig(ColumnsInfo column, int sampleIndex, List<DataGenRule> rules, DataGenRule defaultRule) {
            this.column = column;
            this.sampleIndex = sampleIndex;
            this.ruleBox = new ComboBox<>(FXCollections.observableArrayList(rules));
            DataGenRule initial = rules.contains(defaultRule) ? defaultRule : rules.get(0);
            this.ruleBox.getSelectionModel().select(initial);
            this.paramField = new TextField();
            this.paramField.setPrefWidth(165);
            this.paramField.setMaxWidth(Double.MAX_VALUE);
            this.ruleBox.setPrefWidth(175);
            this.ruleBox.setMaxWidth(Double.MAX_VALUE);
        }
    }

    private TableDataGeneratorDialog(TreeItem<TreeData> item) {
        this.table = (Table) item.getValue();
        this.tableName = table.getName();
        this.connect = TreeObjectCrudHandler.buildObjectConnect(item, false);
        this.database = TreeNavigator.getCurrentDatabase(item);
        String[] catalogSchema = resolveCatalogSchema(item, database);
        this.targetCatalog = catalogSchema[0];
        this.targetSchema = catalogSchema[1];
        this.qualifiedTableName = TreeNavigator.qualifyObjectNameForDdl(item, tableName);
    }

    public static void show(TreeItem<TreeData> item) {
        if (item == null || !(item.getValue() instanceof Table)) {
            return;
        }
        new TableDataGeneratorDialog(item).open();
    }

    private void open() {
        if (connect == null || database == null) {
            AlertUtil.CustomAlert(
                    I18n.t("common.error", "错误"),
                    I18n.t("metadata.notice.database_not_found", "未找到当前数据库，数据库已被删除！"));
            return;
        }
        if (ReadOnlyGuard.showBlockedAlertIfReadOnly(connect)) {
            return;
        }

        paramHintLabel.textProperty().bind(I18n.bind("metadata.datagen.hint.param",
                "参数说明：范围填“最小值,最大值”，长度/起始值/字节数填整数，日期范围可留空（默认近5年）；固定值直接填内容（二进制可用 base64: 前缀）。"));
        paramHintLabel.setWrapText(true);
        paramHintLabel.setStyle("-fx-font-size: 12px;");
        constraintHintLabel.textProperty().bind(I18n.bind("metadata.datagen.hint.constraint",
                "提示：外键、唯一或特殊约束列可按需改为固定值、NULL 或“跳过此列”；自增/计算列默认由数据库生成。"));
        constraintHintLabel.setWrapText(true);
        constraintHintLabel.setStyle("-fx-font-size: 12px;");

        Label targetConnectionLabel = new Label();
        HBox targetConnectionRow = new HBox(6, targetConnectionLabel,
                DatabaseConnectionIcons.createDatabaseTypeGraphic(connect.getDbtype()));
        targetConnectionRow.setAlignment(Pos.CENTER_LEFT);

        Label targetTableLabel = new Label();
        targetTableLabel.setStyle("-fx-font-weight: bold;");
        targetTableLabel.setMinWidth(0);
        targetTableLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(targetTableLabel, Priority.ALWAYS);
        updateTargetInfoLabels(targetConnectionLabel, targetTableLabel, "");
        rowCountLabel.textProperty().bind(I18n.bind("metadata.datagen.row_count", "生成行数"));
        rowCountField.setText("100");
        rowCountField.setPrefWidth(80);
        rowCountField.setTextFormatter(new TextFormatter<>(change ->
                change.getControlNewText().matches("\\d{0,7}") ? change : null));

        threadCountLabel.textProperty().bind(I18n.bind(
                "tablecopy.dialog.write_threads_brief", "写入线程数(1-32)"));
        threadCountField.setText(String.valueOf(TableService.MIN_WRITE_THREADS));
        threadCountField.setPrefWidth(65);
        threadCountField.setTextFormatter(new TextFormatter<>(change ->
                change.getControlNewText().matches("\\d{0,2}") ? change : null));

        resetButton.textProperty().bind(I18n.bind("metadata.datagen.reset_rules", "重置默认规则"));
        resetButton.setOnAction(e -> resetDefaultRules());
        refreshPreviewButton.textProperty().bind(I18n.bind("metadata.datagen.refresh_preview", "刷新预览"));
        refreshPreviewButton.setOnAction(e -> {
            previewSeed = System.nanoTime();
            for (RowConfig row : rows) {
                updatePreview(row);
            }
        });

        HBox topBar = new HBox(8, targetTableLabel, rowCountLabel, rowCountField,
                threadCountLabel, threadCountField, resetButton, refreshPreviewButton);
        topBar.setAlignment(Pos.CENTER_LEFT);

        statusLabel.setWrapText(true);
        statusLabel.setText(I18n.t("metadata.datagen.loading_columns", "正在加载表列信息..."));
        statusLabel.managedProperty().bind(statusLabel.visibleProperty());

        buildTableColumns();
        VBox.setVgrow(tableView, Priority.ALWAYS);

        VBox content = new VBox(8, targetConnectionRow, topBar, paramHintLabel, constraintHintLabel,
                statusLabel, tableView);
        content.setPadding(new Insets(4));
        content.setFillWidth(true);

        ButtonType generateType = new ButtonType(
                I18n.t("metadata.datagen.generate", "生成"), ButtonBar.ButtonData.OK_DONE);
        ButtonType closeType = new ButtonType(
                I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        Window owner = AppState.getWindow();
        dialog = AlertUtil.createContentDialog(
                I18n.t("metadata.datagen.title", "生成数据"), content, DIALOG_WIDTH, DIALOG_HEIGHT, owner,
                generateType, closeType);
        dialog.getStage().titleProperty().bind(I18n.bind("metadata.datagen.title", "生成数据"));
        generateButton = dialog.getButton(generateType);
        Button closeButton = dialog.getButton(closeType);
        generateButton.textProperty().bind(I18n.bind("metadata.datagen.generate", "生成"));
        closeButton.textProperty().bind(I18n.bind("common.close", "关闭"));
        generateButton.setDefaultButton(true);
        generateButton.setDisable(true);
        closeButton.setCancelButton(false);

        generateButton.addEventFilter(ActionEvent.ACTION, e -> {
            e.consume();
            startGeneration();
        });
        dialog.getStage().getScene().addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ENTER) {
                e.consume();
            }
        });
        dialog.getStage().showingProperty().addListener((obs, wasShowing, isShowing) -> {
            if (!isShowing) {
                onStageHidden();
            }
        });

        startLoadColumns(targetConnectionLabel, targetTableLabel);
        dialog.showAndWait();
    }

    private String targetConnectionName() {
        if (connect == null) {
            return "";
        }
        String connectionName = connect.getName() == null ? "" : connect.getName().trim();
        if (connectionName.isEmpty()) {
            String ip = connect.getIp() == null ? "" : connect.getIp().trim();
            String port = connect.getPort() == null ? "" : connect.getPort().trim();
            if (!ip.isEmpty()) {
                connectionName = port.isEmpty() ? ip : ip + ":" + port;
            } else {
                connectionName = connect.getDbtype() == null ? "" : connect.getDbtype();
            }
        }
        return connectionName;
    }

    private String targetTableDisplay() {
        StringBuilder path = new StringBuilder();
        if (targetCatalog != null && !targetCatalog.isBlank()) {
            path.append(targetCatalog);
        }
        if (targetSchema != null && !targetSchema.isBlank()
                && (qualifiedTableName == null || !qualifiedTableName.contains("."))) {
            if (path.length() > 0) {
                path.append('.');
            }
            path.append(targetSchema);
        }
        if (path.length() > 0) {
            path.append('.');
        }
        path.append(qualifiedTableName == null || qualifiedTableName.isBlank()
                ? tableName : qualifiedTableName);
        return path.toString();
    }

    private String targetConnectionDisplay(String sqlMode) {
        String connectionName = targetConnectionName();
        String dbType = connect == null || connect.getDbtype() == null ? "" : connect.getDbtype().trim();
        String typeInfo = dbType;
        if (!dbType.isEmpty() && sqlMode != null && !sqlMode.isBlank()) {
            typeInfo += "（" + sqlMode.trim() + "）";
        }
        String value;
        if (connectionName.isBlank()) {
            value = typeInfo;
        } else if (dbType.isBlank() || connectionName.equalsIgnoreCase(dbType)) {
            value = typeInfo.isBlank() ? connectionName : typeInfo;
        } else {
            value = connectionName + " · " + typeInfo;
        }
        return I18n.t("metadata.datagen.target_connection", "目标连接：%s").formatted(value);
    }

    private static String[] resolveCatalogSchema(TreeItem<TreeData> item, CatalogNode node) {
        String name = node == null ? null : node.getName();
        if (node == null) {
            return new String[]{null, null};
        }
        DatabasePlatform platform = TreeNavigator.resolvePlatform(item);
        if (platform == null) {
            return new String[]{name, null};
        }
        String parentDb = node instanceof Schema schema ? schema.getParentDb() : null;
        return switch (platform.catalogModel()) {
            case DATABASE, SCHEMA -> new String[]{name, null};
            case DATABASE_SCHEMA -> parentDb != null && !parentDb.isBlank()
                    ? new String[]{parentDb, name}
                    : new String[]{name, null};
        };
    }

    private void updateTargetInfoLabels(Label connectionLabel, Label tableLabel, String sqlMode) {
        connectionLabel.setText(targetConnectionDisplay(sqlMode));
        tableLabel.setText(I18n.t("metadata.datagen.target_table", "目标表：%s")
                .formatted(targetTableDisplay()));
    }

    private void buildTableColumns() {
        tableView.setContextMenu(null);
        tableView.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        tableView.setSortPolicy(param -> false);
        tableView.setPlaceholder(new Label(""));

        TableColumn<RowConfig, String> nameCol = new TableColumn<>();
        nameCol.textProperty().bind(I18n.bind("metadata.datagen.column.name", "列名"));
        nameCol.setCellValueFactory(cd -> new SimpleStringProperty(cd.getValue().column.getColName()));
        nameCol.setPrefWidth(130);

        TableColumn<RowConfig, String> typeCol = new TableColumn<>();
        typeCol.textProperty().bind(I18n.bind("metadata.datagen.column.type", "类型"));
        typeCol.setCellValueFactory(cd -> new SimpleStringProperty(
                RandomDataGenerator.formatColumnType(cd.getValue().column)));
        typeCol.setPrefWidth(115);

        TableColumn<RowConfig, Node> ruleCol = new TableColumn<>();
        ruleCol.textProperty().bind(I18n.bind("metadata.datagen.column.rule", "生成规则"));
        ruleCol.setCellValueFactory(cd -> new SimpleObjectProperty<>(cd.getValue().ruleBox));
        ruleCol.setCellFactory(col -> graphicCell());
        ruleCol.setPrefWidth(180);

        TableColumn<RowConfig, Node> paramCol = new TableColumn<>();
        paramCol.textProperty().bind(I18n.bind("metadata.datagen.column.param", "参数"));
        paramCol.setCellValueFactory(cd -> new SimpleObjectProperty<>(cd.getValue().paramField));
        paramCol.setCellFactory(col -> graphicCell());
        paramCol.setPrefWidth(170);

        TableColumn<RowConfig, String> previewCol = new TableColumn<>();
        previewCol.textProperty().bind(I18n.bind("metadata.datagen.column.preview", "示例"));
        previewCol.setCellValueFactory(cd -> cd.getValue().preview);
        previewCol.setPrefWidth(250);

        tableView.getColumns().addAll(nameCol, typeCol, ruleCol, paramCol, previewCol);
        tableView.getColumns().forEach(column -> {
            column.setReorderable(false);
            column.setSortable(false);
        });
    }

    private static TableCell<RowConfig, Node> graphicCell() {
        return new TableCell<>() {
            @Override
            protected void updateItem(Node item, boolean empty) {
                super.updateItem(item, empty);
                setText(null);
                setGraphic(empty || item == null ? null : item);
            }
        };
    }

    private void startLoadColumns(Label targetConnectionLabel, Label targetTableLabel) {
        loadTask = new Task<>() {
            @Override
            protected DataGenerationLoadResult call() throws Exception {
                return TreeViewUtil.tableService.getColumnsForDataGeneration(connect, database, tableName);
            }
        };
        loadTask.setOnSucceeded(e -> {
            if (!dialog.getStage().isShowing()) {
                return;
            }
            DataGenerationLoadResult loadResult = loadTask.getValue();
            List<ColumnsInfo> columns = loadResult == null ? List.of() : loadResult.columns();
            updateTargetInfoLabels(targetConnectionLabel, targetTableLabel,
                    loadResult == null ? "" : loadResult.sqlMode());
            buildRows(columns);
            statusLabel.setVisible(columns.isEmpty());
            if (columns.isEmpty()) {
                statusLabel.textProperty().unbind();
                statusLabel.setText(I18n.t("metadata.datagen.no_columns", "未获取到可生成的列信息")
                        + " (" + targetTableDisplay() + ")");
            }
            generateButton.setDisable(rows.isEmpty());
            tableView.setItems(FXCollections.observableArrayList(rows));
        });
        loadTask.setOnFailed(e -> {
            if (!dialog.getStage().isShowing()) {
                return;
            }
            Throwable ex = loadTask.getException();
            log.error("Failed to load columns for data generation: {}", tableName, ex);
            updateTargetInfoLabels(targetConnectionLabel, targetTableLabel, "");
            statusLabel.setVisible(true);
            statusLabel.textProperty().unbind();
            statusLabel.setText(ex != null && ex.getMessage() != null
                    ? ex.getMessage()
                    : I18n.t("metadata.datagen.no_columns", "未获取到可生成的列信息"));
            generateButton.setDisable(true);
        });
        AppExecutor.runTask(loadTask);
    }

    private void buildRows(List<ColumnsInfo> columns) {
        rows.clear();
        Random defaultRandom = new Random();
        int index = 0;
        for (ColumnsInfo column : columns) {
            if (column == null || column.getColName() == null || column.getColName().isBlank()) {
                continue;
            }
            List<DataGenRule> rules = RandomDataGenerator.rulesForColumn(column);
            if (rules.isEmpty()) {
                continue;
            }
            index++;
            RowConfig row = new RowConfig(column, index, rules, RandomDataGenerator.suggestRule(column));
            DataGenRule initialRule = row.ruleBox.getSelectionModel().getSelectedItem();
            row.paramField.setDisable(!initialRule.takesParameter());
            row.paramField.setPromptText(initialRule.paramKind().prompt());
            if (initialRule.takesParameter()) {
                row.paramField.setText(RandomDataGenerator.defaultParameter(initialRule, column, defaultRandom));
            }
            boolean lockedRule = rules.size() == 1 && rules.get(0) == DataGenRule.SKIP
                    && RandomDataGenerator.isDatabaseGenerated(column);
            row.ruleBox.setDisable(lockedRule);

            row.ruleBox.getSelectionModel().selectedItemProperty().addListener((obs, oldRule, newRule) -> {
                if (newRule == null) {
                    return;
                }
                row.paramField.setDisable(!newRule.takesParameter());
                row.paramField.setPromptText(newRule.paramKind().prompt());
                row.paramField.setText(newRule.takesParameter()
                        ? RandomDataGenerator.defaultParameter(newRule, column, new Random()) : "");
                updatePreview(row);
            });
            row.paramField.textProperty().addListener((obs, oldText, newText) -> updatePreview(row));
            rows.add(row);
            updatePreview(row);
        }
    }

    private void resetDefaultRules() {
        for (RowConfig row : rows) {
            DataGenRule suggested = RandomDataGenerator.suggestRule(row.column);
            if (row.ruleBox.getItems().contains(suggested)) {
                row.ruleBox.getSelectionModel().select(suggested);
            }
        }
        previewSeed = System.nanoTime();
        for (RowConfig row : rows) {
            updatePreview(row);
        }
    }

    private void updatePreview(RowConfig row) {
        DataGenRule rule = row.ruleBox.getSelectionModel().getSelectedItem();
        if (rule == null || rule == DataGenRule.SKIP) {
            row.preview.set("—");
            return;
        }
        if (rule == DataGenRule.NULL) {
            row.preview.set("NULL");
            return;
        }
        String error = RandomDataGenerator.validateParameter(rule, row.paramField.getText(), row.column);
        if (error != null) {
            row.preview.set(I18n.t("metadata.datagen.preview.invalid", "参数无效"));
            return;
        }
        try {
            Object value = RandomDataGenerator.generate(
                    rule, row.column, row.sampleIndex, row.paramField.getText(),
                    new Random(previewSeed + row.sampleIndex * 31L));
            row.preview.set(RandomDataGenerator.previewText(value));
        } catch (Exception ex) {
            log.error("Exception caught and handled by fallback (no rethrow)", ex);
            row.preview.set(I18n.t("metadata.datagen.preview.invalid", "参数无效"));
        }
    }

    private void startGeneration() {
        if (loadTask != null && loadTask.isRunning()) {
            return;
        }
        int rowCount;
        try {
            rowCount = Integer.parseInt(rowCountField.getText().trim());
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            rowCount = -1;
        }
        String dialogTitle = I18n.t("metadata.datagen.title", "生成数据");
        if (rowCount < 1 || rowCount > RandomDataGenerator.MAX_ROWS) {
            AlertUtil.showAlert(dialogTitle, I18n.t("metadata.datagen.error.invalid_row_count",
                    "生成行数须为 1 ~ %d 之间的整数").formatted(RandomDataGenerator.MAX_ROWS), dialog.getStage());
            rowCountField.requestFocus();
            return;
        }
        int writeThreads;
        try {
            String threadText = threadCountField.getText();
            writeThreads = threadText == null ? -1 : Integer.parseInt(threadText.trim());
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            writeThreads = -1;
        }
        if (writeThreads < TableService.MIN_WRITE_THREADS || writeThreads > TableService.MAX_WRITE_THREADS) {
            AlertUtil.showAlert(dialogTitle, I18n.t("metadata.datagen.error.invalid_thread_count",
                    "写入线程数须为 1 ~ %d 之间的整数").formatted(TableService.MAX_WRITE_THREADS), dialog.getStage());
            threadCountField.requestFocus();
            return;
        }

        List<ColumnGenerationSpec> specs = new ArrayList<>();
        for (RowConfig row : rows) {
            DataGenRule rule = row.ruleBox.getSelectionModel().getSelectedItem();
            if (rule == null || rule == DataGenRule.SKIP) {
                continue;
            }
            String param = row.paramField.getText();
            String error = RandomDataGenerator.validateParameter(rule, param, row.column);
            if (error != null) {
                int index = rows.indexOf(row);
                tableView.getSelectionModel().select(index);
                tableView.scrollTo(index);
                row.paramField.requestFocus();
                AlertUtil.showAlert(dialogTitle, I18n.t("metadata.datagen.error.invalid_param",
                        "列\"%s\"的参数无效：%s").formatted(row.column.getColName(), error), dialog.getStage());
                return;
            }
            specs.add(new ColumnGenerationSpec(row.column.getColName(), rule, param));
        }
        if (specs.isEmpty()) {
            AlertUtil.showAlert(dialogTitle,
                    I18n.t("metadata.datagen.error.no_columns", "请至少为一列配置生成规则"), dialog.getStage());
            return;
        }

        final int totalRows = rowCount;
        final int selectedWriteThreads = writeThreads;
        String taskSummary = I18n.t("metadata.datagen.task.summary", "生成表数据：%s（%d 行，%d 线程）")
                .formatted(targetTableDisplay(), totalRows, selectedWriteThreads);
        long beginMillis = System.currentTimeMillis();
        String beginTime = LocalDateTime.now().format(TASK_TIME_FORMAT);
        BackgroundSqlTask backgroundTask = new BackgroundSqlTask();
        backgroundTask.setConnect(connect);
        backgroundTask.setBeginTime(beginTime);
        backgroundTask.setConnectName(targetConnectionName());
        backgroundTask.setDatabaseName(targetDatabaseName());
        backgroundTask.setSql(taskSummary);
        backgroundTask.setProgress(formatGenerationProgress(0, totalRows));
        BackgroundSqlService.backSqlTaskList.add(backgroundTask);
        BackgroundSqlService.updateBackSqlUIOnStart();

        Task<Integer> generationTask = new Task<>() {
            @Override
            protected Integer call() throws Exception {
                int inserted = TreeViewUtil.tableService.generateTableDataSync(
                        connect, database, tableName, specs, totalRows, selectedWriteThreads, backgroundTask,
                        done -> BackgroundSqlService.updateTaskProgress(
                                backgroundTask, formatGenerationProgress(done, totalRows)));
                recordGenerationHistory(backgroundTask, beginMillis, beginTime, inserted);
                return inserted;
            }
        };
        generationTask.setOnSucceeded(e -> {
            removeBackgroundTask(backgroundTask);
            int inserted = generationTask.getValue() == null ? 0 : generationTask.getValue();
            NotificationUtil.showMainNotification(
                    I18n.t("metadata.datagen.notice.success", "已为表\"%s\"生成 %d 行数据")
                            .formatted(tableName, inserted));
        });
        generationTask.setOnCancelled(e -> {
            removeBackgroundTask(backgroundTask);
            NotificationUtil.showMainNotification(
                    I18n.t("metadata.datagen.notice.cancelled", "已取消生成数据"));
        });
        generationTask.setOnFailed(e -> {
            removeBackgroundTask(backgroundTask);
            Throwable ex = generationTask.getException();
            boolean cancelled = ex instanceof CancellationException
                    || backgroundTask.isCancelled() || generationTask.isCancelled();
            if (cancelled) {
                NotificationUtil.showMainNotification(
                        I18n.t("metadata.datagen.notice.cancelled", "已取消生成数据"));
                return;
            }
            log.error("Data generation failed. table={}, sql=\n{}\n",
                    tableName, backgroundTask.getFailedSql(), ex);
            String message = deepestMessage(ex);
            AlertUtil.showAlert(I18n.t("metadata.datagen.error.title", "生成数据失败"),
                    message.isEmpty() ? I18n.t("metadata.datagen.error.title", "生成数据失败") : message,
                    AppState.getWindow());
        });
        backgroundTask.setCancelAction(() -> generationTask.cancel(true));
        generateButton.setDisable(true);
        dialog.getStage().close();
        NotificationUtil.showMainNotification(
                I18n.t("metadata.datagen.notice.queued", "表\"%s\"的数据生成任务已提交后台执行")
                        .formatted(tableName));
        backgroundTask.setFuture(BackgroundSqlService.backSqlExecutor.submit(generationTask));
    }

    private void onStageHidden() {
        if (loadTask != null && loadTask.isRunning()) {
            loadTask.cancel(true);
        }
    }

    private String targetDatabaseName() {
        if (targetCatalog != null && !targetCatalog.isBlank()) {
            return targetCatalog;
        }
        if (database != null && database.getName() != null && !database.getName().isBlank()) {
            return database.getName();
        }
        return connect == null || connect.getEffectiveCatalog() == null
                ? "" : connect.getEffectiveCatalog();
    }

    private static String formatGenerationProgress(int done, int totalRows) {
        return I18n.t("metadata.datagen.progress", "已生成 %d / %d 行").formatted(done, totalRows);
    }

    private void recordGenerationHistory(BackgroundSqlTask backgroundTask,
                                         long beginMillis,
                                         String beginTime,
                                         int insertedRows) {
        long endMillis = System.currentTimeMillis();
        UpdateResult history = new UpdateResult();
        history.setConnectId(connect.getId());
        history.setDatabase(targetDatabaseName());
        history.setUpdateSql(backgroundTask.getSql());
        history.setStartTime(beginTime);
        history.setEndTime(LocalDateTime.now().format(TASK_TIME_FORMAT));
        history.setElapsedTime(String.format(Locale.ROOT, "%.3f",
                (endMillis - beginMillis) / 1000.0) + " sec");
        history.setAffectedRows(insertedRows);
        history.setMark(I18n.t("backsql.history.mark.data_generation", "表数据生成"));
        String error = LocalDbRepository.saveSqlHistory(history);
        if (error != null && !error.isBlank()) {
            log.warn("Failed to save data generation history. table={}, error={}", tableName, error);
        }
    }

    private static void removeBackgroundTask(BackgroundSqlTask backgroundTask) {
        BackgroundSqlService.backSqlTaskList.remove(backgroundTask);
        BackgroundSqlService.updateBackSqlUIOnFinish();
    }

    private static String deepestMessage(Throwable throwable) {
        Throwable current = throwable;
        String best = "";
        while (current != null) {
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                best = message;
            }
            current = current.getCause();
        }
        return best;
    }
}
