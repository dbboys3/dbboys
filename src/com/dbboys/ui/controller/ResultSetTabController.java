package com.dbboys.ui.controller;
import com.dbboys.ui.dialog.SqlExportManager;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.DataMasker;
import com.dbboys.service.export.ExportPreferences;
import com.dbboys.service.export.ExportColumnFilter;
import com.dbboys.service.export.MaskColumnInfo;
import com.dbboys.service.export.MaskColumnCategory;
import com.dbboys.ui.dialog.DataMaskSettingsDialog;
import com.dbboys.ui.component.CustomContextMenu;

import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.ui.component.CustomLabelTextField;
import com.dbboys.ui.component.CustomTableView;
import com.dbboys.ui.component.CustomUserTextField;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.infra.util.SqlErrorUtil;
import com.dbboys.infra.util.*;
import com.dbboys.infra.config.ConfigManager;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.model.Connect;
import com.dbboys.model.UpdateResult;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.value.ChangeListener;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;
import javafx.fxml.FXML;
import javafx.scene.Group;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.util.Duration;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

public class ResultSetTabController {
    private static final Logger log = LogManager.getLogger(ResultSetTabController.class);

    @FXML
    public CustomLabelTextField lastSqlTextField;
    @FXML
    public Button lastSqlRefreshButton;
    @FXML
    public VBox resultSetVBox;
    @FXML
    public CustomTableView resultSetTableView;
    @FXML
    public HBox resultSetButtonHBox;
    @FXML
    public Button resultSetEditHelpButton;
    @FXML
    public Button resultSetInsertRowButton;
    @FXML
    public Button resultSetDeleteRowButton;
    @FXML
    public Button resultSetSaveEditsButton;
    @FXML
    public Button resultSetCancelEditsButton;

    /** True when PK/rowid allow editing (and connection not read-only). */
    public final BooleanProperty resultSetEditAllowed = new SimpleBooleanProperty(false);
    private SimpleStringProperty editSqlTransactionText;
    private ChoiceBox<?> editCommitMode;

    @FXML
    public Label resultSetLabelLeftBracket;
    @FXML
    public Label resultSetLabelRightBracket;
    @FXML
    public Label resultSetLabelPerTimePrefix;
    @FXML
    public Label resultSetLabelBetweenNext;
    @FXML
    public Label resultSetLabelBetweenAll;
    @FXML
    public Label resultSetLabelFetchedPrefix;
    @FXML
    public Label resultSetLabelFetchedSuffix;
    @FXML
    public Label resultSetLabelTotalPrefix;
    @FXML
    public Label resultSetLabelTotalSuffix;
    @FXML
    public Label resultSetLabelTimePrefix;
    @FXML
    public Label resultSetLabelTimeSuffix;
    @FXML
    public Label resultSetLabelEnd;
    @FXML
    public CustomUserTextField resultSetPerTimeTextField;
    @FXML
    public Button resultSetNextPageButton;
    @FXML
    public Button resultSetAllRowsButton;
    @FXML
    public Button resultSetCountButton;
    @FXML
    public Label resultSetFetchedRowsLabel;
    @FXML
    public Label resultSetTotalRowsLabel;
    @FXML
    public Label sqlUsedTimeLabel;
    @FXML
    public Button resultSetExportButton;
    public Button hiddenDisconnectedButton = new Button();
    public StackPane sqlExecuteProcessStackPane;
    public Connect sqlConnect;
    public ResultSet sqlResultSet;
    /** 结果集是否已全部取完；取完后ResultSet已关闭，下一页/取全部直接跳过。 */
    public boolean sqlResultSetExhausted = false;
    public long sqlFetchedTime = 0;
    public long sqlFetchStartTime = 0;
    public long sqlFetchEndTime = 0;
    public Integer sqlFetchedRows = 0;
    /** 当前查询已累计获取的行数，翻页重新执行查询时用于跳过这些行。 */
    public long sqlFetchedOffset = 0;
    public List<ObservableList<String>> sqlResultSetList = new ArrayList<>();
    public PreparedStatement sqlStatement;
    public ParameterMetaData parameterMetaData;
    public CallableStatement sqlCstmt;
    public Boolean callHasResultSet = false;
    public List<TableColumn<ObservableList<String>, Object>> colList = new ArrayList<>();
    public Label sqlExecuteProcessLabel;
    public Task<Void> sqlTask = new Task<Void>() {
        @Override
        protected Void call() throws Exception {
            return null;
        }
    };
//获取主键相关变量
    public List<Integer> resultTablePriNum = new ArrayList<>();
    public volatile String resultFromTable;
    public List<String> resultTableCols = new ArrayList<>();
    /** 大对象列号（1 基）：行内只存预览，生成 INSERT/UPDATE SQL 时须排除以免写入截断值。 */
    public final Set<Integer> lobColumnIndices = new HashSet<>();
    public ResultSet priSqlResult;
    public List<Object> sqlParamList = new ArrayList<>();
    /** 字节型大对象单元格的原始字节：行对象 → 列号（1 基）→ 字节，点击单元格弹框显示字节编码用。 */
    public final Map<ObservableList<String>, Map<Integer, byte[]>> binaryLobCells = new IdentityHashMap<>();
    public ResultSetMetaData sqlMetaData;
    public Runnable eventEnd = () -> Platform.runLater(this::finishFetch);
    //最后一次执行的sql
    @FXML
    private Button lastSqlCopyButton;
    private String sqlResultCount;

    ResultSetColumnBuilder columnBuilder;
    ResultSetFetchHelper fetchHelper;
    ResultSetEditHelper editHelper;
    private final List<Labeled> boundLabels = new ArrayList<>();
    private final List<Control> tooltipBoundControls = new ArrayList<>();
    private ChangeListener<Boolean> placeholderVisibilityListener;
    private ObservableList<String> emptyResultPlaceholderRow;
    private boolean placeholderInserted;
    private boolean syncingPlaceholder;

    public ResultSetTabController(Connect sqlConnect, StackPane sqlExecuteProcessStackPane) {
        this.sqlExecuteProcessStackPane = sqlExecuteProcessStackPane;
        this.sqlConnect = sqlConnect;
    }

    public void initialize() {
        columnBuilder = new ResultSetColumnBuilder(this);
        fetchHelper = new ResultSetFetchHelper(this);
        editHelper = new ResultSetEditHelper(this);

        initI18nBindings();
        setupIcons();
        bindUiState();
        initExecuteProcessLabel();
        setupLastSql();
        setupTableView();
        setupPerTimeField();
        setupButtons();
        setupResultSetEditToolbar();
    }

    public void setEditCommitContext(SimpleStringProperty tx, ChoiceBox<?> commitMode) {
        editSqlTransactionText = tx;
        editCommitMode = commitMode;
    }

    SimpleStringProperty editTransactionTextForCell() {
        return editSqlTransactionText;
    }

    ChoiceBox<?> editCommitModeForCell() {
        return editCommitMode;
    }

    private java.util.function.Consumer<List<UpdateResult>> changeResultSink;

    public void setChangeResultSink(java.util.function.Consumer<List<UpdateResult>> sink) {
        this.changeResultSink = sink;
    }

    private volatile SqlTabController sqlTabTaskOwner;
    private volatile Object currentBatchSaveToken;

    public void setSqlTabTaskOwner(SqlTabController owner) {
        this.sqlTabTaskOwner = owner;
    }

    public boolean getResultSetEditAllowed() {
        return resultSetEditAllowed.get();
    }

    private final BooleanProperty savingPendingDml = new SimpleBooleanProperty(false);

    private void bindUiState() {
        var toolbarDisabled = Bindings.createBooleanBinding(
                () -> !resultSetEditAllowed.get() || savingPendingDml.get(),
                resultSetEditAllowed, savingPendingDml);
        resultSetInsertRowButton.disableProperty().bind(toolbarDisabled);
        resultSetDeleteRowButton.disableProperty().bind(toolbarDisabled);
        resultSetSaveEditsButton.disableProperty().bind(toolbarDisabled);
        resultSetCancelEditsButton.disableProperty().bind(toolbarDisabled);
        resultSetNextPageButton.disableProperty().bind(sqlExecuteProcessStackPane.visibleProperty());
        resultSetAllRowsButton.disableProperty().bind(sqlExecuteProcessStackPane.visibleProperty());
        lastSqlRefreshButton.disableProperty().bind(sqlExecuteProcessStackPane.visibleProperty());
        resultSetExportButton.disableProperty().bind(sqlExecuteProcessStackPane.visibleProperty());
        resultSetCountButton.disableProperty().bind(sqlExecuteProcessStackPane.visibleProperty());
    }

    private void initI18nBindings() {
        bindTooltip(lastSqlCopyButton, "resultset.tooltip.copy_sql");
        bindTooltip(lastSqlRefreshButton, "resultset.tooltip.refresh_sql");
        bindTooltip(resultSetEditHelpButton, "resultset.tooltip.edit_help");
        bindTooltip(resultSetInsertRowButton, "resultset.tooltip.insert_row");
        bindTooltip(resultSetDeleteRowButton, "resultset.tooltip.delete_row");
        bindTooltip(resultSetSaveEditsButton, "resultset.tooltip.save_edits");
        bindTooltip(resultSetCancelEditsButton, "resultset.tooltip.cancel_edits");
        bindTooltip(resultSetNextPageButton, "resultset.tooltip.next_page");
        bindTooltip(resultSetAllRowsButton, "resultset.tooltip.all_rows");
        bindTooltip(resultSetCountButton, "resultset.tooltip.count_rows");
        bindTooltip(resultSetExportButton, "resultset.tooltip.export_loaded");

        bindText(resultSetLabelLeftBracket, "resultset.label.left_bracket");
        bindText(resultSetLabelRightBracket, "resultset.label.right_bracket");
        bindText(resultSetLabelPerTimePrefix, "resultset.label.per_time_prefix");
        bindText(resultSetLabelBetweenNext, "resultset.label.between_next");
        bindText(resultSetLabelBetweenAll, "resultset.label.between_all");
        bindText(resultSetLabelFetchedPrefix, "resultset.label.fetched_prefix");
        bindText(resultSetLabelFetchedSuffix, "resultset.label.fetched_suffix");
        bindText(resultSetLabelTotalPrefix, "resultset.label.total_prefix");
        bindText(resultSetLabelTotalSuffix, "resultset.label.total_suffix");
        bindText(resultSetLabelTimePrefix, "resultset.label.time_prefix");
        bindText(resultSetLabelTimeSuffix, "resultset.label.time_suffix");
        bindText(resultSetLabelEnd, "resultset.label.end");

        ensureLastSqlTooltip();
        if (lastSqlTextField.getText() == null || lastSqlTextField.getText().isBlank()) {
            lastSqlTextField.setText(I18n.t("resultset.sample.sql"));
        }
        if (lastSqlTextField.getTooltip().getText() == null || lastSqlTextField.getTooltip().getText().isBlank()) {
            lastSqlTextField.getTooltip().setText(I18n.t("resultset.sample.sql"));
        }
    }

    private void setupIcons() {
        lastSqlCopyButton.setGraphic(IconFactory.group(IconPaths.COPY, 0.6));
        lastSqlRefreshButton.setGraphic(IconFactory.group(IconPaths.MAIN_REBUILD, 0.6));
        resultSetEditHelpButton.setGraphic(IconFactory.group(IconPaths.RESULTSET_EDIT_HELP, 0.528));
        resultSetInsertRowButton.setGraphic(semanticIcon(IconPaths.CREATE_CONNECT_ADD_DRIVER, 0.65, "icon-success"));
        resultSetDeleteRowButton.setGraphic(semanticIcon(IconPaths.CREATE_CONNECT_REMOVE_DRIVER, 0.52, "icon-danger"));
        resultSetSaveEditsButton.setGraphic(IconFactory.group(IconPaths.GENERIC_SAVE_AS, 0.52));
        resultSetCancelEditsButton.setGraphic(semanticIcon(IconPaths.RESULTSET_CANCEL_EDITS, 0.78, "icon-danger"));
        resultSetNextPageButton.setGraphic(IconFactory.group(IconPaths.RESULTSET_NEXT_PAGE, 0.6));
        resultSetAllRowsButton.setGraphic(IconFactory.group(IconPaths.RESULTSET_ALL_ROWS, 0.5));
        resultSetCountButton.setGraphic(IconFactory.group(IconPaths.RESULTSET_COUNT, 0.5));
        resultSetExportButton.setGraphic(IconFactory.group(IconPaths.RESULTSET_EXPORT, 0.5));
    }

    private Group semanticIcon(String path, double scale, String styleClass) {
        SVGPath icon = IconFactory.create(path, scale);
        icon.getStyleClass().remove("icon-button-default");
        icon.getStyleClass().add(styleClass);
        return new Group(icon);
    }

    private void bindText(Labeled labeled, String key) {
        boundLabels.add(labeled);
        labeled.textProperty().bind(I18n.bind(key));
    }

    private void bindTooltip(Control control, String key) {
        Tooltip tooltip = new Tooltip();
        tooltip.textProperty().bind(I18n.bind(key));
        tooltip.setShowDelay(Duration.millis(100));
        control.setTooltip(tooltip);
        tooltipBoundControls.add(control);
    }

    private void ensureLastSqlTooltip() {
        Tooltip tooltip = lastSqlTextField.getTooltip();
        if (tooltip == null) {
            tooltip = new Tooltip();
            lastSqlTextField.setTooltip(tooltip);
        }
        tooltip.setShowDelay(Duration.millis(100));
    }

    private void initExecuteProcessLabel() {
        Object labelRef = sqlExecuteProcessStackPane.getProperties().get(SqlTabController.SQL_EXECUTE_PROCESS_TASK_LABEL_KEY);
        if (labelRef instanceof Label label) {
            sqlExecuteProcessLabel = label;
            return;
        }
        throw new IllegalStateException("Missing sql execute process task label reference.");
    }

    private void setupLastSql() {
        lastSqlTextField.getTooltip().setShowDelay(Duration.millis(100));
        lastSqlCopyButton.setOnAction(event -> {
            Clipboard clipboard = Clipboard.getSystemClipboard();
            ClipboardContent content = new ClipboardContent();
            content.putString(lastSqlTextField.getTooltip().getText());
            clipboard.setContent(content);
            NotificationUtil.showMainNotification(I18n.t("resultset.notice.copied", "已复制！"));
        });
        lastSqlRefreshButton.setOnAction(event -> {
        });
    }

    private void setupTableView() {
        Label tableviewEmptyLabel = new Label();
        tableviewEmptyLabel.textProperty().bind(I18n.bind("resultset.placeholder.empty"));
        StackPane runningPlaceholder = new StackPane();
        runningPlaceholder.setMinSize(0, 0);
        runningPlaceholder.setPrefSize(0, 0);
        resultSetTableView.getStyleClass().add("resultset-table-view");
        resultSetTableView.setPlaceholder(sqlExecuteProcessStackPane.isVisible() ? runningPlaceholder : tableviewEmptyLabel);
        placeholderVisibilityListener = (obs, oldVal, running) ->
                resultSetTableView.setPlaceholder(running ? runningPlaceholder : tableviewEmptyLabel);
        sqlExecuteProcessStackPane.visibleProperty().addListener(placeholderVisibilityListener);
        resultSetTableView.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        resultSetTableView.getSelectionModel().setCellSelectionEnabled(true);
        resultSetTableView.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        resultSetTableView.setSortPolicy(tv -> {
            resultSetTableView.getSelectionModel().clearSelection();
            TableView.DEFAULT_SORT_POLICY.call((TableView<?>) tv);
            return true;
        });
        // 必须在 updateItem 里同步行样式：虚拟化复用 TableRow 时仅依赖 itemProperty 可能残留插入/删除着色
        resultSetTableView.setRowFactory(tv -> new TableRow<ObservableList<String>>() {
            @Override
            protected void updateItem(ObservableList<String> item, boolean empty) {
                super.updateItem(item, empty);
                boolean isPlaceholder = item == emptyResultPlaceholderRow;
                setVisible(!isPlaceholder);
                setDisable(isPlaceholder);
                setOpacity(isPlaceholder ? 0 : 1);
                setMouseTransparent(isPlaceholder);
                getStyleClass().removeAll(
                        "resultset-pending-dml-row",
                        "resultset-pending-delete-row");
                if (isPlaceholder || empty || item == null) {
                    return;
                }
                if (item instanceof ResultSetRow rr && rr.isPendingDelete()) {
                    getStyleClass().add("resultset-pending-delete-row");
                } else if (item instanceof ResultSetRow rr && rr.isPendingInsert()) {
                    getStyleClass().add("resultset-pending-dml-row");
                }
            }
        });


        // Ctrl+V 批量粘贴：单元格编辑器打开时放行，让编辑器 TextField 正常粘贴
        resultSetTableView.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.isControlDown() && event.getCode() == KeyCode.V) {
                if (CustomTableView.isEventFromTextInput(event.getTarget())
                        || resultSetTableView.getEditingCell() != null) {
                    return;
                }
                if (resultSetEditAllowed.get()) {
                    pasteClipboardIntoSelection();
                    event.consume();
                }
            }
        });

        setupResultSetContextMenu();
    }

    void syncEmptyResultPlaceholder() {
        if (syncingPlaceholder) {
            return;
        }
        syncingPlaceholder = true;
        try {
            if (placeholderInserted) {
                ObservableList<ObservableList<String>> items = resultSetTableView.getItems();
                for (int i = 0; i < items.size(); i++) {
                    if (items.get(i) == emptyResultPlaceholderRow) {
                        items.remove(i);
                        break;
                    }
                }
                placeholderInserted = false;
            }
            boolean hasDataColumns = resultSetTableView.getColumns().size() > 1;
            boolean hasRows = !resultSetTableView.getItems().isEmpty();
            if (!hasRows && hasDataColumns) {
                if (emptyResultPlaceholderRow == null) {
                    ResultSetRow ph = new ResultSetRow(resultSetTableView.getColumns().size());
                    for (int i = 0; i < ph.size(); i++) {
                        ph.setValueDirect(i, "");
                    }
                    emptyResultPlaceholderRow = ph;
                }
                resultSetTableView.getItems().add(emptyResultPlaceholderRow);
                placeholderInserted = true;
            }
        } finally {
            syncingPlaceholder = false;
        }
    }

    boolean hasResultRows() {
        return resultRowCount() > 0;
    }

    int resultRowCount() {
        return resultSetTableView.getItems().size() - (placeholderInserted ? 1 : 0);
    }

    public boolean isSingleTableSource() {
        return resultFromTable != null && !resultFromTable.isBlank();
    }

    static String singleSourceTable(String sql) {
        String table = sql == null ? null : SqlParserUtil.getFromTable(sql);
        if (table == null || table.isBlank() || table.indexOf(',') >= 0) {
            return null;
        }
        return table;
    }

    private void setupResultSetContextMenu() {
        resultSetTableView.generateInsertSqlMenuItem.setOnAction(e -> generateInsertSql());
        resultSetTableView.generateUpdateSqlMenuItem.setOnAction(e -> generateUpdateSql());
        resultSetTableView.generateDeleteSqlMenuItem.setOnAction(e -> generateDeleteSql());
        resultSetTableView.generateSelectSqlMenuItem.setOnAction(e -> generateSelectSql());
        resultSetTableView.getContextMenu().getItems().add(1, resultSetTableView.pasteMenuItem);
        resultSetTableView.pasteMenuItem.setOnAction(e -> pasteClipboardIntoSelection());

        // 结果集单元格不创建自身菜单（useOwnContextMenu=false），右键由 TableView 原生弹出 table 菜单
        resultSetTableView.getContextMenu().setOnShowing(e -> {
            boolean hasSelection = !resultSetTableView.getSelectionModel().getSelectedCells().isEmpty()
                    && resultRowCount() > 0;
            resultSetTableView.copyMenuItem.setDisable(!hasSelection);

            boolean singleTable = isSingleTableSource();
            boolean hasKey = resultTablePriNum != null && !resultTablePriNum.isEmpty();
            resultSetTableView.generateInsertSqlMenuItem.setDisable(!singleTable || !hasSelection);
            resultSetTableView.generateSelectSqlMenuItem.setDisable(!singleTable || !hasSelection);
            resultSetTableView.generateUpdateSqlMenuItem.setDisable(!singleTable || !hasSelection || !hasKey);
            resultSetTableView.generateDeleteSqlMenuItem.setDisable(!singleTable || !hasSelection || !hasKey);
            resultSetTableView.generateSqlMenu.setDisable(!singleTable || !hasSelection);
            resultSetTableView.pasteMenuItem.setDisable(!hasSelection || !resultSetEditAllowed.get()
                    || !Clipboard.getSystemClipboard().hasString());
        });
    }

    private void setupPerTimeField() {
        resultSetPerTimeTextField.setText(ConfigManager.getProperty("RESULT_FETCH_PER_TIME", "200"));
        resultSetPerTimeTextField.textProperty().addListener((observable, oldValue, newValue) -> {
            if (!newValue.matches("\\d*")) {
                resultSetPerTimeTextField.setText(newValue.replaceAll("[^\\d]", ""));
            }
        });
    }

    private void setupButtons() {
        resultSetNextPageButton.setOnAction(event -> {
            sqlTask = createGetNextPageResultSetTask();
            AppExecutor.runTask(sqlTask);
        });
        resultSetAllRowsButton.setOnAction(event -> {
            sqlTask = createGetAllResultSetTask();
            AppExecutor.runTask(sqlTask);
        });
        resultSetCountButton.setOnAction(event -> {
            Task<Void> countTask = createGetResultSetCountTask();
            if (countTask != null) {
                sqlTask = countTask;
                AppExecutor.runTask(countTask);
            }
        });
        resultSetExportButton.setOnAction(event -> {
            if (!hasResultRows()) {
                AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                        I18n.t("resultset.export.empty_sql", "没有可以导出的结果集！"));
                return;
            }
            MenuItem csvItem = new MenuItem("CSV (*.csv)");
            MenuItem jsonItem = new MenuItem("JSON (*.json)");
            MenuItem sqlItem = new MenuItem("SQL (*.sql)");
            MenuItem xlsxItem = new MenuItem("Excel (*.xlsx)");
            csvItem.setOnAction(e -> Platform.runLater(() -> exportResultSetInFormat("csv", "csv", "CSV")));
            jsonItem.setOnAction(e -> Platform.runLater(() -> exportResultSetInFormat("json", "json", "JSON")));
            sqlItem.setOnAction(e -> Platform.runLater(() -> exportResultSetInFormat("sql", "sql", "SQL")));
            xlsxItem.setOnAction(e -> Platform.runLater(() -> exportResultSetInFormat("xlsx", "xlsx", "Excel")));

            CustomContextMenu formatMenu = new CustomContextMenu(csvItem, jsonItem, sqlItem, xlsxItem);
            javafx.geometry.Bounds bounds = resultSetExportButton.localToScreen(
                    resultSetExportButton.getBoundsInLocal());
            if (bounds != null) {
                formatMenu.show(resultSetExportButton, bounds.getMinX(), bounds.getMaxY());
            }
        });
    }

    private void exportResultSetInFormat(String format, String ext, String filterLabel) {
        try {
            String sqlText = lastSqlTextField.getText();
            if (sqlText == null || sqlText.isBlank()) {
                sqlText = lastSqlTextField.getTooltip() != null ? lastSqlTextField.getTooltip().getText() : null;
            }
            if (sqlText == null || sqlText.isBlank()) {
                AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                        I18n.t("resultset.export.empty_sql", "没有可以导出的结果集！"));
                return;
            }
            String exportSql = sqlText.trim();
            if (exportSql.endsWith(";")) exportSql = exportSql.substring(0, exportSql.length() - 1);

            final Set<Integer> lobColumnIndicesForSql = "sql".equalsIgnoreCase(format)
                    ? collectLobColumnIndices() : Set.of();
            if (!lobColumnIndicesForSql.isEmpty()
                    && ExportPreferences.isExportSqlCheckLob()
                    && !AlertUtil.CustomAlertConfirm(
                            I18n.t("common.hint", "提示"),
                            I18n.t("resultset.export.confirm.lob_loss_sql",
                                    "结果集包含大对象，导出为 SQL 时大对象会丢失，是否继续导出？"))) {
                return;
            }

            FileChooser fileChooser = new FileChooser();
            File desktopDir = new File(System.getProperty("user.home") + File.separator + "Desktop");
            if (desktopDir.exists()) fileChooser.setInitialDirectory(desktopDir);
            fileChooser.setTitle(I18n.t("resultset.export.title", "结果集导出"));
            fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(filterLabel, "*." + ext));
            String defaultName = I18n.t("resultset.export.filename_prefix", "结果集导出")
                    + "_"
                    + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"))
                    + "." + ext;
            fileChooser.setInitialFileName(defaultName);
            fileChooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
            File file = fileChooser.showSaveDialog(AppState.getWindow());
            if (file == null) return;

            DataMaskConfig maskConfig = promptDataMaskSettings();
            if (maskConfig == null) return;
            if (file.exists() && !file.delete()) {
                AlertUtil.CustomAlert(I18n.t("common.error", "错误"), file.getAbsolutePath());
                return;
            }

            final String finalExportSql = exportSql;
            final Set<Integer> excludedRowIdColumns = collectRowIdColumnIndices();
            String insertColumnsSql = null;
            if (!lobColumnIndicesForSql.isEmpty()) {
                excludedRowIdColumns.addAll(lobColumnIndicesForSql);
                insertColumnsSql = buildIncludedInsertColumnsSql(excludedRowIdColumns);
            }
            // 复用 SqlExportManager 统一的 SQL 导出入口，在内部获取连接并流式写出
            SqlExportManager.addSqlExportTask(sqlConnect, finalExportSql, file, format, true,
                    -1, null, insertColumnsSql, maskConfig, excludedRowIdColumns);
        } catch (Exception ex) {
            log.error("Result set export failed to start, format={}", format, ex);
            String detail = ex.getMessage() == null || ex.getMessage().isBlank() ? ex.toString() : ex.getMessage();
            AlertUtil.CustomAlert(I18n.t("common.error", "错误"), detail);
        }
    }

    private Set<Integer> collectRowIdColumnIndices() {
        Set<Integer> indices = new HashSet<>();
        if (sqlMetaData != null) {
            try {
                int count = sqlMetaData.getColumnCount();
                for (int i = 1; i <= count; i++) {
                    if (ExportColumnFilter.isRowIdColumn(sqlMetaData, i)) {
                        indices.add(i);
                    }
                }
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        }
        List<String> names = colNames();
        for (int i = 0; i < names.size(); i++) {
            if (ExportColumnFilter.isRowIdColumnName(names.get(i))) {
                indices.add(i + 1);
            }
        }
        return indices;
    }

    private Set<Integer> collectLobColumnIndices() {
        Set<Integer> indices = new HashSet<>();
        if (sqlMetaData != null) {
            try {
                int count = sqlMetaData.getColumnCount();
                for (int i = 1; i <= count; i++) {
                    if (lobColumnIndices.contains(i) || DataMasker.isLargeObjectColumn(sqlMetaData, i)) {
                        indices.add(i);
                    }
                }
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        }
        List<String> names = colNames();
        for (int i = 0; i < names.size(); i++) {
            if (lobColumnIndices.contains(i + 1)) {
                indices.add(i + 1);
            }
        }
        return indices;
    }

    private String buildIncludedInsertColumnsSql(Set<Integer> excludedColumns) {
        if (sqlMetaData == null) return null;
        try {
            int[] included = ExportColumnFilter.includedColumnIndices(sqlMetaData, excludedColumns);
            List<String> quoted = new ArrayList<>();
            for (int i : included) {
                String colName = sqlMetaData.getColumnName(i);
                if (colName == null || colName.isBlank()) colName = sqlMetaData.getColumnLabel(i);
                if (colName == null || colName.isBlank()) continue;
                quoted.add(com.dbboys.infra.util.SqlIdentifierUtil.quoteIdentifier(sqlConnect, colName));
            }
            return quoted.isEmpty() ? null : String.join(", ", quoted);
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    private DataMaskConfig promptDataMaskSettings() {
        List<String> names = colNames();
        if (!ExportPreferences.isExportDataPromptMask()) {
            return DataMaskConfig.none();
        }
        List<MaskColumnInfo> columns = new ArrayList<>();
        Map<String, List<String>> samples = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            int columnIndex = i + 1;
            if (name == null || name.isBlank()) continue;
            if (ExportColumnFilter.isRowIdColumn(sqlMetaData, columnIndex)
                    || ExportColumnFilter.isRowIdColumnName(name)) {
                continue;
            }
            boolean lob = lobColumnIndices.contains(columnIndex)
                    || DataMasker.isLargeObjectColumn(sqlMetaData, columnIndex);
            MaskColumnCategory category = DataMasker.columnCategory(sqlMetaData, columnIndex);
            String dataType = DataMasker.formatColumnType(sqlMetaData, columnIndex);
            columns.add(new MaskColumnInfo(name, lob, category, dataType));
            if (!lob) {
                List<String> colSamples = new ArrayList<>();
                for (Object item : resultSetTableView.getItems()) {
                    if (!(item instanceof ObservableList<?> row) || item == emptyResultPlaceholderRow
                            || columnIndex >= row.size()) {
                        continue;
                    }
                    Object rawValue = row.get(columnIndex);
                    String value = rawValue == null ? null : rawValue.toString();
                    if (value != null && !value.isBlank()) {
                        colSamples.add(value);
                        if (colSamples.size() >= 200) break;
                    }
                }
                samples.compute(name, (k, old) -> {
                    if (old == null) return colSamples;
                    for (String v : colSamples) {
                        if (old.size() >= 200) break;
                        old.add(v);
                    }
                    return old;
                });
            }
        }
        if (columns.isEmpty()) {
            AlertUtil.CustomAlert(I18n.t("export.mask.settings.title", "脱敏设置"),
                    I18n.t("export.mask.no_columns", "未获取到可配置的导出列信息"));
            return null;
        }
        return DataMaskSettingsDialog.showDialog(columns, samples);
    }

    private void setupResultSetEditToolbar() {
        resultSetInsertRowButton.setOnAction(e -> insertResultSetRow());
        resultSetDeleteRowButton.setOnAction(e -> deleteSelectedResultSetRows());
        resultSetSaveEditsButton.setOnAction(e -> saveAllPendingDml());
        resultSetCancelEditsButton.setOnAction(e -> cancelAllPendingDml());
    }

    private void stopResultSetCellEdit() {
        resultSetTableView.edit(-1, null);
    }

    private void insertResultSetRow() {
        if (!resultSetEditAllowed.get()) {
            return;
        }
        int n = colList.size();
        if (n <= 0) {
            return;
        }
        ObservableList<ObservableList<String>> items = resultSetTableView.getItems();
        int insertIndex;
        ObservableList<String> template;
        int anchor = minSelectedRowIndex();
        boolean hasValidAnchor = anchor >= 0 && anchor < items.size();
        if (!hasResultRows()) {
            insertIndex = 0;
            template = null;
        } else if (hasValidAnchor) {
            insertIndex = anchor + 1;
            template = (ObservableList<String>) items.get(anchor);
        } else {
            insertIndex = items.size();
            template = (ObservableList<String>) items.get(items.size() - 1);
        }
        ResultSetRow newRow = template == null
                ? newEmptyResultRow(n) : ResultSetRow.copyOf(template);
        newRow.markInsert();
        items.add(insertIndex, newRow);
        syncEmptyResultPlaceholder();
        resultSetTableView.getSelectionModel().clearSelection();
        resultSetTableView.getSelectionModel().select(insertIndex);
        resultSetTableView.refresh();
        boolean appendedAsLastRow = insertIndex == items.size() - 1;
        Platform.runLater(() -> {
            if (appendedAsLastRow) {
                resultSetTableView.scrollTo(insertIndex);
            }
            resultSetTableView.requestFocus();
        });
    }

    /**
     * Local cell edit only (no DB). Call before row data reflects new value for snapshot.
     */
    public void applyLocalCellEdit(int columnIndex, ObservableList<String> row, Object oldValue, String newCellText) {
        if (!resultSetEditAllowed.get() || row == null) {
            return;
        }
        String normalized = normalizeEditedCellValue(newCellText);
        if (isSameLocalCellValue(oldValue, normalized)) {
            return;
        }
        if (row instanceof ResultSetRow rr) {
            rr.applyTextEdit(columnIndex, normalized);
        } else {
            row.set(columnIndex, normalized);
        }
        resultSetTableView.refresh();
    }

    /**
     * Local binary cell edit staging (no DB): file bytes loaded in the BLOB popup.
     * Row cell shows a size marker; the real bytes are bound with setBytes on save.
     */
    public void applyBinaryCellEdit(int columnIndex, ObservableList<String> row, byte[] bytes) {
        if (!resultSetEditAllowed.get() || row == null || bytes == null) {
            return;
        }
        String marker = I18n.t("resultset.binary.pending_edit", "[二进制 %d 字节, 待保存]")
                .formatted(bytes.length);
        if (row instanceof ResultSetRow rr) {
            rr.applyBinaryEdit(columnIndex, bytes, marker);
        } else {
            row.set(columnIndex, marker);
        }
        resultSetTableView.refresh();
    }

    /** 该行该列是否有待保存的二进制编辑。 */
    public boolean hasPendingBinaryEdit(ObservableList<String> row, int columnIndex) {
        return row instanceof ResultSetRow rr && rr.hasPendingBinaryEdit(columnIndex);
    }

    /** 取待保存的二进制编辑内容（无则 null）。 */
    public byte[] pendingBinaryEdit(ObservableList<String> row, int columnIndex) {
        return row instanceof ResultSetRow rr ? rr.binaryEdit(columnIndex) : null;
    }

    /**
     * Batch paste (Ctrl+V / context menu): Excel-style clipboard text (Tab separates columns,
     * newline separates rows) into editable cells, reusing the local-edit staging path.
     * A single clipboard value fills every selected editable cell; larger grids start at the
     * top-left selected cell and are clipped to the rows/columns below it.
     */
    void pasteClipboardIntoSelection() {
        if (!resultSetEditAllowed.get()) {
            return;
        }
        ObservableList<? extends TablePosition> selectedCells =
                resultSetTableView.getSelectionModel().getSelectedCells();
        Clipboard clipboard = Clipboard.getSystemClipboard();
        if (selectedCells == null || selectedCells.isEmpty() || !clipboard.hasString()) {
            NotificationUtil.showMainNotification(I18n.t("resultset.edit.paste_nothing", "没有可粘贴的单元格。"));
            return;
        }
        if (selectedCells.size() > 20000) {
            NotificationUtil.showMainNotification(I18n.t("resultset.edit.paste_too_large_selection",
                    "当前选中区域过大，请缩小粘贴目标区域后再粘贴。"));
            return;
        }
        stopResultSetCellEdit();

        String[] lines = clipboard.getString().split("\r\n|\r|\n", -1);
        int lineCount = lines.length;
        if (lineCount > 1 && lines[lineCount - 1].isEmpty()) {
            lineCount--;
        }
        String[][] grid = new String[lineCount][];
        for (int i = 0; i < lineCount; i++) {
            grid[i] = lines[i].split("\t", -1);
        }

        int applied = 0;
        int skipped = 0;
        if (grid.length == 1 && grid[0].length == 1 && selectedCells.size() > 1) {
            for (TablePosition<?, ?> pos : selectedCells) {
                if (applyPastedCell(pos.getRow(), pos.getColumn(), grid[0][0])) {
                    applied++;
                } else {
                    skipped++;
                }
            }
        } else {
            int anchorRow = Integer.MAX_VALUE;
            int anchorCol = Integer.MAX_VALUE;
            for (TablePosition<?, ?> pos : selectedCells) {
                anchorRow = Math.min(anchorRow, pos.getRow());
                anchorCol = Math.min(anchorCol, pos.getColumn());
            }
            if (anchorCol == 0) {
                anchorCol = 1;
            }
            for (int i = 0; i < grid.length; i++) {
                for (int j = 0; j < grid[i].length; j++) {
                    if (applyPastedCell(anchorRow + i, anchorCol + j, grid[i][j])) {
                        applied++;
                    } else {
                        skipped++;
                    }
                }
            }
        }

        if (applied > 0) {
            NotificationUtil.showMainNotification(String.format(
                    I18n.t("resultset.edit.paste_done", "已粘贴 %d 个单元格，跳过 %d 个。"), applied, skipped));
        } else {
            NotificationUtil.showMainNotification(I18n.t("resultset.edit.paste_nothing", "没有可粘贴的单元格。"));
        }
    }

    /** Writes one pasted value through the normal local-edit path; false = target rejected (not writable). */
    private boolean applyPastedCell(int targetRow, int targetCol, String value) {
        ObservableList<ObservableList<String>> items = resultSetTableView.getItems();
        if (items == null || targetRow < 0 || targetRow >= items.size()
                || targetCol <= 0 || targetCol >= resultSetTableView.getColumns().size()) {
            return false;
        }
        ObservableList<String> row = items.get(targetRow);
        if (row == null || row == emptyResultPlaceholderRow) {
            return false;
        }
        @SuppressWarnings("unchecked")
        TableColumn<ObservableList<String>, Object> column =
                (TableColumn<ObservableList<String>, Object>) resultSetTableView.getColumns().get(targetCol);
        if (!column.isEditable() || !columnBuilder.isValidNumericPasteValue(column, value)) {
            return false;
        }
        applyLocalCellEdit(targetCol, row, row.get(targetCol), value);
        return true;
    }

    /** True if committed text equals the value before this edit (no pending DML / highlight). */
    private static boolean isSameLocalCellValue(Object oldValue, String normalizedNew) {
        if (oldValue == null) {
            return normalizedNew == null || normalizedNew.isEmpty();
        }
        String o = oldValue.toString().replaceAll("\u21B5", "\n");
        return o.equals(normalizedNew);
    }

    private String normalizeEditedCellValue(String newCellText) {
        if (newCellText == null) {
            return "";
        }
        String value = newCellText.replaceAll("\u21B5", "\n");
        return getNullLabel().equals(value) ? null : value;
    }

    /** Smallest selected row index, or -1 if nothing selected. */
    private int minSelectedRowIndex() {
        ObservableList<Integer> indices = resultSetTableView.getSelectionModel().getSelectedIndices();
        int itemCount = resultSetTableView.getItems() == null ? 0 : resultSetTableView.getItems().size();
        if (indices == null || indices.isEmpty()) {
            return -1;
        }
        int min = Integer.MAX_VALUE;
        for (Integer rObj : indices) {
            if (rObj == null) continue;
            int r = rObj;
            if (r >= 0 && r < itemCount && r < min) {
                min = r;
            }
        }
        return min == Integer.MAX_VALUE ? -1 : min;
    }

    private static ResultSetRow newEmptyResultRow(int dataColumnCount) {
        ResultSetRow row = new ResultSetRow(dataColumnCount + 1);
        for (int i = 1; i <= dataColumnCount; i++) {
            row.setValueDirect(i, "");
        }
        return row;
    }

    private void deleteSelectedResultSetRows() {
        if (!resultSetEditAllowed.get()) {
            return;
        }
        ObservableList<Integer> selectedIndices = resultSetTableView.getSelectionModel().getSelectedIndices();
        if (selectedIndices == null || selectedIndices.isEmpty()) {
            NotificationUtil.showMainNotification(I18n.t("resultset.edit.select_rows", "请先选中要删除的行。"));
            return;
        }
        TreeSet<Integer> rowNums = new TreeSet<>(selectedIndices);
        List<ObservableList<String>> snapshot = new ArrayList<>(rowNums.size());
        for (int r : rowNums) {
            if (r >= 0 && r < resultSetTableView.getItems().size()) {
                ObservableList<String> row = (ObservableList<String>) resultSetTableView.getItems().get(r);
                if (row != emptyResultPlaceholderRow) {
                    snapshot.add(row);
                }
            }
        }
        if (snapshot.isEmpty()) {
            return;
        }
        int firstDeletedIndex = rowNums.last();
        List<ObservableList<String>> insertRowsToRemove = new ArrayList<>();
        for (ObservableList<String> row : snapshot) {
            if (!(row instanceof ResultSetRow rr)) {
                continue;
            }
            if (rr.isPendingInsert()) {
                insertRowsToRemove.add(row);
            } else {
                rr.markPendingDelete();
            }
        }
        if (!insertRowsToRemove.isEmpty()) {
            removeDeletedRowsInBatch(insertRowsToRemove);
            selectPreviousRowAfterDelete(firstDeletedIndex);
        }
        syncEmptyResultPlaceholder();
        resultSetTableView.refresh();
    }

    private void selectPreviousRowAfterDelete(int deletedRowIndex) {
        ObservableList<ObservableList<String>> items = resultSetTableView.getItems();
        resultSetTableView.getSelectionModel().clearSelection();
        if (items == null || !hasResultRows()) {
            return;
        }
        int targetIndex = deletedRowIndex <= 0 ? 0 : Math.min(deletedRowIndex - 1, items.size() - 1);
        resultSetTableView.getSelectionModel().select(targetIndex);
    }

    private boolean hasPendingDml() {
        for (Object itemObj : resultSetTableView.getItems()) {
            if (itemObj instanceof ResultSetRow rr && rr.hasPendingDml()) {
                return true;
            }
        }
        return false;
    }

    /** Whether this data cell should show the pending-update (success green, same as INSERT cells) highlight. */
    public boolean isPendingUpdatedDataCell(ObservableList<String> row, int columnIndex) {
        return row instanceof ResultSetRow rr
                && !rr.isPendingDelete() && !rr.isPendingInsert()
                && rr.hasPendingUpdatedColumn(columnIndex);
    }

    private void saveAllPendingDml() {
        if (savingPendingDml.get()) {
            return;
        }
        stopResultSetCellEdit();
        if (!hasPendingDml()) {
            NotificationUtil.showMainNotification(I18n.t("resultset.edit.nothing_to_save", "没有待保存的更改。"));
            return;
        }

        List<ObservableList<String>> deletedRowsToRemove = new ArrayList<>();
        List<ResultSetBatchSqlBuilder.RowData> deleteData = new ArrayList<>();
        List<ResultSetBatchSqlBuilder.RowData> updateData = new ArrayList<>();
        List<ResultSetBatchSqlBuilder.RowData> insertData = new ArrayList<>();
        for (Object itemObj : resultSetTableView.getItems()) {
            if (!(itemObj instanceof ResultSetRow row) || !row.hasPendingDml()) {
                continue;
            }
            if (row.isPendingDelete()) {
                deletedRowsToRemove.add(row);
                deleteData.add(new ResultSetBatchSqlBuilder.RowData(row, null, row.binaryEditsMap()));
            } else if (row.isPendingInsert()) {
                insertData.add(new ResultSetBatchSqlBuilder.RowData(row, null, row.binaryEditsMap()));
            } else if (row.isPendingUpdate() && row.snapshotAsList() != null) {
                updateData.add(new ResultSetBatchSqlBuilder.RowData(row, row.snapshotAsList(), row.binaryEditsMap()));
            }
        }
        String table = resultFromTable;
        List<String> colsSnapshot = resultTableCols != null ? new ArrayList<>(resultTableCols) : new ArrayList<>();
        List<Integer> pkSnapshot = resultTablePriNum != null ? new ArrayList<>(resultTablePriNum) : new ArrayList<>();

        final Object saveToken = new Object();
        currentBatchSaveToken = saveToken;
        editHelper.resetBatchSaveCancelFlag();
        savingPendingDml.set(true);
        resultSetTableView.setDisable(true);
        sqlExecuteProcessStackPane.setVisible(true);
        sqlExecuteProcessLabel.setText(I18n.t("resultset.notice.batch_saving", "结果集变更正在保存，请稍等..."));

        final java.util.concurrent.atomic.AtomicBoolean executionStarted =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicBoolean uiFinalized =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicReference<Runnable> cancelActionRef =
                new java.util.concurrent.atomic.AtomicReference<>();

        Task<Void> batchSaveTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                if (isCancelled() || editHelper.isBatchSaveCancelRequested()
                        || !executionStarted.compareAndSet(false, true)) {
                    finishBatchSaveUiOnce(uiFinalized, false, true, List.of(), null,
                            cancelActionRef.get(), deletedRowsToRemove);
                    return null;
                }
                try {
                    List<UpdateResult> savedResults = editHelper.saveBatchInNewConnectionTransaction(
                            table, colsSnapshot, pkSnapshot, deleteData, updateData, insertData,
                            msg -> postBatchSaveProgress(saveToken, msg));
                    finishBatchSaveUiOnce(uiFinalized, true, false, savedResults, null,
                            cancelActionRef.get(), deletedRowsToRemove);
                    return null;
                } catch (java.util.concurrent.CancellationException ce) {
                    finishBatchSaveUiOnce(uiFinalized, false, true, List.of(), ce,
                            cancelActionRef.get(), deletedRowsToRemove);
                    throw ce;
                } catch (Exception ex) {
                    boolean cancelled = editHelper.isBatchSaveCancelRequested();
                    finishBatchSaveUiOnce(uiFinalized, false, cancelled, List.of(), ex,
                            cancelActionRef.get(), deletedRowsToRemove);
                    throw ex;
                }
            }
        };

        Runnable cancelAction = () -> {
            editHelper.requestCancelBatchSave();
            batchSaveTask.cancel(false);
        };
        cancelActionRef.set(cancelAction);

        batchSaveTask.setOnCancelled(ev -> {
            if (executionStarted.compareAndSet(false, true)) {
                finishBatchSaveUiOnce(uiFinalized, false, true, List.of(), null,
                        cancelAction, deletedRowsToRemove);
            }
        });

        if (sqlTabTaskOwner != null) {
            sqlTabTaskOwner.resultSetBatchSaveCancellers.add(cancelAction);
            sqlTabTaskOwner.sqlTask = batchSaveTask;
        }
        AppExecutor.runTask(batchSaveTask);
    }

    private void finishBatchSaveUiOnce(
            java.util.concurrent.atomic.AtomicBoolean uiFinalized,
            boolean success,
            boolean cancelledOnly,
            List<UpdateResult> savedResults,
            Exception error,
            Runnable cancelAction,
            List<ObservableList<String>> deletedRowsToRemove) {
        Runnable work = () -> {
            if (!uiFinalized.compareAndSet(false, true)) {
                return;
            }
            if (sqlTabTaskOwner != null && cancelAction != null) {
                sqlTabTaskOwner.resultSetBatchSaveCancellers.remove(cancelAction);
            }
            if (success) {
                sqlExecuteProcessLabel.setText(I18n.t("resultset.progress.sync_table",
                        "数据库处理完成，正在同步结果集表格..."));
                resultSetTableView.getSelectionModel().clearSelection();
                for (Object itemObj : resultSetTableView.getItems()) {
                    if (itemObj instanceof ResultSetRow rr) {
                        rr.clearStateAfterSave();
                    }
                }
                removeDeletedRowsInBatch(deletedRowsToRemove);
                if (!deletedRowsToRemove.isEmpty()) {
                    sqlFetchedOffset = Math.max(0, sqlFetchedOffset - deletedRowsToRemove.size());
                }
                syncEmptyResultPlaceholder();
                resultSetTableView.refresh();
                finishBatchSaveProgress();
                if (changeResultSink != null && savedResults != null && !savedResults.isEmpty()) {
                    changeResultSink.accept(savedResults);
                }
                if (savedResults != null && !savedResults.isEmpty()) {
                    NotificationUtil.showMainNotification(
                            I18n.t("resultset.notice.batch_save_done", "保存成功，已在新连接的单个事务中提交"));
                }
            } else if (cancelledOnly || error instanceof java.util.concurrent.CancellationException) {
                finishBatchSaveProgress();
                NotificationUtil.showMainNotification(
                        I18n.t("resultset.notice.batch_save_cancelled", "已取消保存，本批修改已回滚"));
            } else if (error != null) {
                finishBatchSaveProgress();
                log.error("Result set batch save failed: {}", error.getMessage(), error);
                String detail = error instanceof SQLException sqlEx
                        ? "[" + sqlEx.getErrorCode() + "]" + sqlEx.getMessage()
                        : error.getMessage();
                AlertUtil.CustomAlert(
                        I18n.t("common.error", "错误"),
                        I18n.t("resultset.error.batch_rollback", "保存失败，已回滚本批全部修改：")
                                + "\n" + (detail != null ? detail : error.toString()));
            }
        };
        if (Platform.isFxApplicationThread()) {
            work.run();
        } else {
            Platform.runLater(work);
        }
    }

    private void finishBatchSaveProgress() {
        savingPendingDml.set(false);
        resultSetTableView.setDisable(false);
        sqlExecuteProcessStackPane.setVisible(false);
    }

    private void postBatchSaveProgress(Object token, String message) {
        if (message == null) return;
        Platform.runLater(() -> {
            if (savingPendingDml.get() && currentBatchSaveToken == token && sqlExecuteProcessLabel != null) {
                sqlExecuteProcessLabel.setText(message);
            }
        });
    }

    private void cancelAllPendingDml() {
        stopResultSetCellEdit();
        List<ObservableList<String>> insertCopy = new ArrayList<>();
        for (Object itemObj : resultSetTableView.getItems()) {
            if (itemObj instanceof ResultSetRow rr && rr.hasPendingDml()) {
                if (rr.isPendingInsert()) {
                    insertCopy.add(rr);
                } else {
                    rr.revertOnCancel();
                }
            }
        }
        removeDeletedRowsInBatch(insertCopy);
        syncEmptyResultPlaceholder();
        resultSetTableView.refresh();
    }

    private void removeDeletedRowsInBatch(List<ObservableList<String>> rowsToRemove) {
        if (rowsToRemove == null || rowsToRemove.isEmpty()) {
            return;
        }
        Set<ObservableList<String>> removeSet = Collections.newSetFromMap(new IdentityHashMap<>());
        removeSet.addAll(rowsToRemove);
        ObservableList<ObservableList<String>> items = resultSetTableView.getItems();
        if (items == null || items.isEmpty()) {
            return;
        }
        List<ObservableList<String>> remaining = new ArrayList<>(items.size());
        for (ObservableList<String> row : items) {
            if (!removeSet.contains(row)) {
                remaining.add(row);
            }
        }
        items.setAll(remaining);
    }

    private final java.util.concurrent.atomic.AtomicLong fetchGeneration =
            new java.util.concurrent.atomic.AtomicLong();

    long bumpFetchGeneration() {
        return fetchGeneration.incrementAndGet();
    }

    boolean isFetchGenerationCurrent(long generation) {
        return fetchGeneration.get() == generation;
    }

    /** FX 线程调用：把一批已读出的行一次性追加进表格（每批一次列表变更）。 */
    void appendStreamedRowsOnUi(List<ObservableList<String>> batch,
                                Map<ObservableList<String>, Map<Integer, byte[]>> batchBinary) {
        if (batch == null || batch.isEmpty()) {
            return;
        }
        if (batchBinary != null && !batchBinary.isEmpty()) {
            binaryLobCells.putAll(batchBinary);
        }
        resultSetTableView.getItems().addAll(batch);
        resultSetFetchedRowsLabel.setText(String.valueOf(dataRowCountOnUi()));
    }

    private int dataRowCountOnUi() {
        ObservableList<ObservableList<String>> items = resultSetTableView.getItems();
        int size = items == null ? 0 : items.size();
        return size - (placeholderInserted && size > 0 ? 1 : 0);
    }

    private void finishFetch() {
        sqlExecuteProcessStackPane.setVisible(false);
        sqlFetchEndTime = System.currentTimeMillis();
        sqlFetchedTime += sqlFetchEndTime - sqlFetchStartTime;
        if (!sqlResultSetList.isEmpty()) {
            resultSetTableView.getItems().addAll(sqlResultSetList);
            sqlResultSetList.clear();
        }
        syncEmptyResultPlaceholder();
        resultSetFetchedRowsLabel.setText(String.valueOf(dataRowCountOnUi()));
        sqlUsedTimeLabel.setText(String.format(Locale.ROOT, "%.3f", sqlFetchedTime / 1000.0));
    }

    public void init() {
        resetInternal(true);
    }

    public void resetForNewQuery() {
        resetInternal(false);
    }

    private void resetInternal(boolean clearDataColumns) {
        resultFromTable = null;
        bumpFetchGeneration();
        callHasResultSet = false;
        closeResultSet();
        sqlResultSetExhausted = false;
        sqlFetchedOffset = 0;
        sqlFetchedTime = 0;
        sqlFetchedRows = 0;
        binaryLobCells.clear();
        Platform.runLater(() -> {
            setEditCommitContext(null, null);
            resultSetEditAllowed.set(false);
            resultSetTableView.setEditable(false);
            resultSetTableView.getSelectionModel().clearSelection();
            if (clearDataColumns) {
                retainRowNumberColumn(resultSetTableView.getColumns());
                colList.clear();
                if (columnBuilder != null) {
                    columnBuilder.clearAppliedSpecs();
                }
            }
            resultSetCountButton.setVisible(true);
            resultSetCountButton.setManaged(true);
            resultSetTableView.getItems().clear();
            placeholderInserted = false;
            resultSetFetchedRowsLabel.setText("0");
            resultSetTotalRowsLabel.setText("?");
            sqlUsedTimeLabel.setText("0.000");
        });
    }

    static void retainRowNumberColumn(ObservableList<?> columns) {
        if (columns != null && columns.size() > 1) {
            columns.remove(1, columns.size());
        }
    }

    public Task<Void> createGetNextPageResultSetTask() {
        return fetchHelper.createFetchTask(false);
    }

    public Task<Void> createGetAllResultSetTask() {
        return fetchHelper.createFetchTask(true);
    }


    public Task<Void> createGetResultSetCountTask() {
        Tooltip tooltip = lastSqlTextField.getTooltip();
        String lastSql = tooltip != null ? tooltip.getText() : null;
        if (lastSql == null || lastSql.isBlank()) {
            AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                    I18n.t("resultset.export.empty_sql", "没有可以导出的结果集！"));
            return null;
        }
        String sqlCount = "select count(*) from (" + lastSql.replaceFirst(";\\s*$", "") + ")";
        sqlExecuteProcessStackPane.setVisible(true);
        fetchHelper.setFetchStatus(" " + I18n.t("sql.result.fetching_total"));
        final String[] countedRows = {null};
        sqlTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                try (PreparedStatement ps = sqlConnect.getConn().prepareStatement(sqlCount)) {
                    sqlStatement = ps;
                    if (isCancelled()) {
                        return null;
                    }
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            countedRows[0] = String.valueOf(rs.getLong(1));
                        }
                    } finally {
                        sqlStatement = null;
                    }
                } catch (SQLException e) {
                    log.error(e.getMessage(), e);
                    if (isCancelled()) {
                        return null;
                    }
                    Platform.runLater(() -> {
                        sqlExecuteProcessStackPane.setVisible(false);
                        if (SqlErrorUtil.isDisconnectError(sqlConnect, e)) {
                            hiddenDisconnectedButton.fire();
                        } else {
                            AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                                    "[" + e.getErrorCode() + "]" + e.getMessage());
                        }
                    });
                }
                return null;
            }
        };

        sqlTask.setOnSucceeded(event1 -> {
            sqlExecuteProcessStackPane.setVisible(false);
            if (countedRows[0] != null) {
                resultSetTotalRowsLabel.setText(countedRows[0]);
            }
        });
        sqlTask.setOnCancelled(event1 -> sqlExecuteProcessStackPane.setVisible(false));
        sqlTask.setOnFailed(event1 -> sqlExecuteProcessStackPane.setVisible(false));

        return sqlTask;
    }


    public long executeSelect(String sqlExe, Task<?> sqlTask, Boolean showFething, SimpleStringProperty sqlTransactionText, ChoiceBox<?> commitmode) throws SQLException {
        resetForNewQuery();
        sqlFetchedRows = 0;
        final boolean showFetching = Boolean.TRUE.equals(showFething);
        sqlStatement = sqlConnect.getConn().prepareStatement(sqlExe);
        parameterMetaData = sqlStatement.getParameterMetaData();

        if (!editHelper.prepareParams(parameterMetaData, sqlStatement)) {
            return 0;
        }

        long sqlStartTime = System.currentTimeMillis();
        bindParams(sqlStatement);

        long generation = fetchGeneration.get();
        sqlStatement.setFetchSize(ResultSetFetchHelper.FETCH_SIZE);
        try {
            sqlResultSet = sqlStatement.executeQuery();
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            if (sqlTask != null && sqlTask.isCancelled()) {
                return 0;
            }
            throw e;
        }
        long sqlEndTime = System.currentTimeMillis();
        sqlFetchedTime = sqlEndTime - sqlStartTime;
        sqlMetaData = sqlResultSet.getMetaData();
        int columnCount = sqlMetaData.getColumnCount();
        resultFromTable = singleSourceTable(sqlExe);
        List<ResultSetColumnBuilder.ColumnSpec> columnSpecs = columnBuilder.buildColumnSpecs(sqlMetaData);
        sqlStartTime = System.currentTimeMillis();
        int perpage = fetchHelper.getPerPageLimit();
        if (showFetching) {
            fetchHelper.setFetchStatus(" " + I18n.t("sql.result.fetching"));
        }
        Platform.runLater(() -> {
            if (!isFetchGenerationCurrent(generation)) {
                return;
            }
            lastSqlTextField.setText(sqlExe);
            lastSqlTextField.getTooltip().setText(sqlExe);
            columnBuilder.applyColumnsOnFx(columnSpecs, showFetching, sqlTransactionText, commitmode);
            syncEmptyResultPlaceholder();
        });

        int fetched = ResultSetFetchHelper.fetchRowsBatched(
                sqlResultSet, perpage, sqlTask, columnCount,
                (batch, batchBinary, totalSoFar) -> {
                    Platform.runLater(() -> {
                        if (isFetchGenerationCurrent(generation)) {
                            appendStreamedRowsOnUi(batch, batchBinary);
                        }
                    });
                    if (showFetching) {
                        Platform.runLater(() -> {
                            if (isFetchGenerationCurrent(generation) && sqlExecuteProcessLabel != null) {
                                sqlExecuteProcessLabel.setText(fetchHelper.formatFetchedRows(totalSoFar));
                            }
                        });
                    }
                });
        sqlFetchedRows += fetched;
        sqlFetchedOffset = fetched;
        //与DBeaver对齐：每页取完立即关闭游标释放表锁，翻页时重新执行查询
        sqlResultSetExhausted = fetched < perpage;
        closeExhaustedResultSet();

        sqlEndTime = System.currentTimeMillis();
        sqlFetchedTime += sqlEndTime - sqlStartTime;
        Platform.runLater(() -> {
            if (isFetchGenerationCurrent(generation)) {
                syncEmptyResultPlaceholder();
                resultSetFetchedRowsLabel.setText(String.valueOf(dataRowCountOnUi()));
                sqlUsedTimeLabel.setText(String.format(Locale.ROOT, "%.3f", sqlFetchedTime / 1000.0));
            }
        });
        return sqlFetchedTime;


    }


    public long executeCall(String sqlExe, Task<?> sqlTask, Boolean showFething) throws SQLException {
        init();
        sqlFetchedRows = 0;
        final boolean showFetching = Boolean.TRUE.equals(showFething);
        sqlCstmt = sqlConnect.getConn().prepareCall(sqlExe);

        parameterMetaData = sqlCstmt.getParameterMetaData();
        long sqlStartTime = System.currentTimeMillis();
        if (!editHelper.prepareParams(parameterMetaData, sqlCstmt)) {
            return 0;
        }
        sqlStartTime = System.currentTimeMillis();
        bindParams(sqlCstmt);

        long generation = fetchGeneration.get();
        try {
            callHasResultSet = sqlCstmt.execute();
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            if (sqlTask != null && sqlTask.isCancelled()) {
                return 0;
            }
            throw e;
        }

        if (callHasResultSet) {
            sqlResultSet = sqlCstmt.getResultSet();
            long sqlEndTime = System.currentTimeMillis();
            sqlFetchedTime = sqlEndTime - sqlStartTime;
            sqlMetaData = sqlResultSet.getMetaData();
            int columnCount = sqlMetaData.getColumnCount();
            List<ResultSetColumnBuilder.ColumnSpec> callColumnSpecs = columnBuilder.buildColumnSpecs(sqlMetaData);

            sqlStartTime = System.currentTimeMillis();
            //存储过程结果无法通过重新执行查询来翻页，一次全部取完
            int perpage = Integer.MAX_VALUE;
            if (showFetching) {
                fetchHelper.setFetchStatus(" " + I18n.t("sql.result.fetching"));
            }
            Platform.runLater(() -> {
                if (!isFetchGenerationCurrent(generation)) {
                    return;
                }
                lastSqlTextField.setText(sqlExe);
                lastSqlTextField.getTooltip().setText(sqlExe);
                columnBuilder.applyColumnsOnFx(callColumnSpecs, false, null, null);
                syncEmptyResultPlaceholder();
            });

            int fetched = ResultSetFetchHelper.fetchRowsBatched(
                    sqlResultSet, perpage, sqlTask, columnCount,
                    (batch, batchBinary, totalSoFar) -> {
                        Platform.runLater(() -> {
                            if (isFetchGenerationCurrent(generation)) {
                                appendStreamedRowsOnUi(batch, batchBinary);
                            }
                        });
                        if (showFetching) {
                            Platform.runLater(() -> {
                                if (isFetchGenerationCurrent(generation) && sqlExecuteProcessLabel != null) {
                                    sqlExecuteProcessLabel.setText(fetchHelper.formatFetchedRows(totalSoFar));
                                }
                            });
                        }
                    });
            sqlFetchedRows += fetched;
            sqlFetchedOffset = fetched;
            //与DBeaver对齐：取完立即关闭游标释放表锁
            sqlResultSetExhausted = true;
            closeExhaustedResultSet();

            sqlEndTime = System.currentTimeMillis();
            sqlFetchedTime += sqlEndTime - sqlStartTime;
            Platform.runLater(() -> {
                if (isFetchGenerationCurrent(generation)) {
                    resultSetCountButton.setVisible(false);
                    resultSetCountButton.setManaged(false);
                    resultSetFetchedRowsLabel.setText(String.valueOf(dataRowCountOnUi()));
                    sqlUsedTimeLabel.setText(String.format(Locale.ROOT, "%.3f", sqlFetchedTime / 1000.0));
                }
            });
        }
        return sqlFetchedTime;
    }


    public void getPrimaryKeys(String sqlExe) {
        resultTablePriNum.clear();
        resultFromTable = singleSourceTable(sqlExe);
        sqlTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                if (resultFromTable == null || resultFromTable.isBlank()) {
                    Platform.runLater(() -> {
                        resultSetTableView.setEditable(false);
                        resultSetEditAllowed.set(false);
                    });
                    return null;
                }

                try {
                    ResultSetEditHelper.PrimaryKeyInfo info = editHelper.fetchPrimaryKeyInfo(sqlExe);
                    Platform.runLater(() -> editHelper.applyPrimaryKeyInfo(info));
                } catch (SQLException | UnsupportedOperationException e) {
                    // 主键/ROWID 探测失败时结果集不可编辑；记录日志便于定位（此前静默吞掉）
                    log.warn("Load primary key info failed for {}: {}", resultFromTable, e.getMessage());
                }
                return null;
            }
        };

        AppExecutor.runTask(sqlTask);
    }

    public void closeResultSet() {
        closeQuietly(sqlResultSet, "result set");
        sqlResultSet = null;

        closeQuietly(priSqlResult, "primary-key result set");
        priSqlResult = null;

        closeQuietly(sqlStatement, "statement");
        sqlStatement = null;
        parameterMetaData = null;

        closeQuietly(sqlCstmt, "callable statement");
        sqlCstmt = null;
        callHasResultSet = false;
    }

    /** 结果集已全部取完时关闭ResultSet和Statement，释放数据库端游标及其持有的表锁。 */
    public void closeExhaustedResultSet() {
        closeQuietly(sqlResultSet, "result set");
        sqlResultSet = null;

        closeQuietly(sqlStatement, "statement");
        sqlStatement = null;
        parameterMetaData = null;

        closeQuietly(sqlCstmt, "callable statement");
        sqlCstmt = null;
    }

    public void cancel() {
        if (sqlTask != null && sqlTask.isRunning()) {
            sqlTask.cancel();

        }
        if (sqlStatement != null) {
            try {
                sqlStatement.cancel();
            } catch (SQLException e) {
                log.debug("Cancel statement failed", e);
            }
        }
        if (sqlCstmt != null) {
            try {
                sqlCstmt.cancel();
            } catch (SQLException e) {
                log.debug("Cancel callable statement failed", e);
            }
        }
        closeResultSet();

    }

    public void dispose() {
        Runnable cleanup = () -> {
            cancel();

            resultSetInsertRowButton.disableProperty().unbind();
            resultSetDeleteRowButton.disableProperty().unbind();
            resultSetSaveEditsButton.disableProperty().unbind();
            resultSetCancelEditsButton.disableProperty().unbind();
            resultSetNextPageButton.disableProperty().unbind();
            resultSetAllRowsButton.disableProperty().unbind();
            lastSqlRefreshButton.disableProperty().unbind();
            resultSetExportButton.disableProperty().unbind();
            resultSetCountButton.disableProperty().unbind();

            resultSetTableView.prefWidthProperty().unbind();
            resultSetTableView.prefHeightProperty().unbind();

            if (placeholderVisibilityListener != null) {
                sqlExecuteProcessStackPane.visibleProperty().removeListener(placeholderVisibilityListener);
                placeholderVisibilityListener = null;
            }

            for (Labeled labeled : boundLabels) {
                labeled.textProperty().unbind();
            }
            boundLabels.clear();

            for (Control control : tooltipBoundControls) {
                Tooltip tooltip = control.getTooltip();
                if (tooltip != null) {
                    tooltip.textProperty().unbind();
                }
            }
            tooltipBoundControls.clear();

            resultSetTableView.getColumns().clear();
            resultSetTableView.getSelectionModel().clearSelection();
            resultSetTableView.getItems().clear();
            resultSetTableView.setPlaceholder(null);
            sqlResultSetList.clear();
            colList.clear();
            lobColumnIndices.clear();
            if (columnBuilder != null) {
                columnBuilder.clearAppliedSpecs();
            }
            resultTablePriNum.clear();
            resultTableCols.clear();
            sqlParamList.clear();
        };
        if (Platform.isFxApplicationThread()) {
            cleanup.run();
        } else {
            Platform.runLater(cleanup);
        }
    }

    private void closeQuietly(AutoCloseable resource, String resourceName) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception e) {
            log.debug("Close {} failed", resourceName, e);
        }
    }


    void bindParams(PreparedStatement stmt) throws SQLException {
        if (sqlParamList == null || sqlParamList.isEmpty()) {
            return;
        }
        for (int z = 1; z <= sqlParamList.size(); z++) {
            ResultSetFetchHelper.bindParamValue(stmt, parameterMetaData, z, sqlParamList.get(z - 1));
        }
    }

    private void bindParams(CallableStatement stmt) throws SQLException {
        if (sqlParamList == null || sqlParamList.isEmpty()) {
            return;
        }
        for (int z = 1; z <= sqlParamList.size(); z++) {
            ResultSetFetchHelper.bindParamValue(stmt, parameterMetaData, z, sqlParamList.get(z - 1));
        }
    }

    /** 字节型大对象单元格的原始字节（无记录时返回 null，调用方回退显示单元格文本）。 */
    public byte[] binaryLobCellBytes(ObservableList<String> row, int columnIndex) {
        Map<Integer, byte[]> cells = binaryLobCells.get(row);
        return cells == null ? null : cells.get(columnIndex);
    }

    String getNullLabel() {
        return I18n.t("customtablecell.null", "[NULL]");
    }

    // ==================== 右键菜单 SQL 生成 ====================

    private void generateInsertSql() {
        String sql = buildInsertSql();
        closeSqlGenerationMenu();
        if (sql != null && !sql.isEmpty()) {
            ClipboardContent content = new ClipboardContent();
            content.putString(sql);
            Clipboard.getSystemClipboard().setContent(content);
            NotificationUtil.showMainNotification(I18n.t("resultset.notice.sql_copied", "SQL已复制到剪贴板！"));
        }
    }

    private void generateUpdateSql() {
        String sql = buildUpdateSql();
        closeSqlGenerationMenu();
        if (sql != null && !sql.isEmpty()) {
            ClipboardContent content = new ClipboardContent();
            content.putString(sql);
            Clipboard.getSystemClipboard().setContent(content);
            NotificationUtil.showMainNotification(I18n.t("resultset.notice.sql_copied", "SQL已复制到剪贴板！"));
        }
    }

    private void generateDeleteSql() {
        String sql = buildDeleteSql();
        closeSqlGenerationMenu();
        if (sql != null && !sql.isEmpty()) {
            ClipboardContent content = new ClipboardContent();
            content.putString(sql);
            Clipboard.getSystemClipboard().setContent(content);
            NotificationUtil.showMainNotification(I18n.t("resultset.notice.sql_copied", "SQL已复制到剪贴板！"));
        }
    }

    private void generateSelectSql() {
        String sql = buildSelectSql();
        closeSqlGenerationMenu();
        if (sql != null && !sql.isEmpty()) {
            ClipboardContent content = new ClipboardContent();
            content.putString(sql);
            Clipboard.getSystemClipboard().setContent(content);
            NotificationUtil.showMainNotification(I18n.t("resultset.notice.sql_copied", "SQL已复制到剪贴板！"));
        }
    }

    private void closeSqlGenerationMenu() {
        if (resultSetTableView.generateSqlMenu != null) resultSetTableView.generateSqlMenu.hide();
        ContextMenu ctx = resultSetTableView.getContextMenu();
        if (ctx != null) ctx.hide();
    }

    private String formatSqlValue(String val) {
        if (val == null || "[NULL]".equals(val)) return "NULL";
        if (val.isEmpty()) return "''";
        try {
            Double.parseDouble(val);
            return val;
        } catch (NumberFormatException ignored) {
        }
        return "'" + val.replace("'", "''") + "'";
    }

    private boolean isRowIdColumn(String colName) {
        String trimmed = colName == null ? "" : colName.trim();
        return "ROWID".equalsIgnoreCase(trimmed)
                || "IFX_ROW_ID".equalsIgnoreCase(trimmed);
    }

    private String bareCol(String colName) {
        if (colName == null || colName.isBlank()) return colName;
        String s = colName.trim();
        if (s.startsWith("\"")) return s;
        int idx = s.lastIndexOf('.');
        return idx > 0 && idx < s.length() - 1 ? s.substring(idx + 1) : s;
    }

    private List<String> colNames() {
        List<String> names = new ArrayList<>();
        for (TableColumn<ObservableList<String>, Object> col : colList) {
            // 列名存在 column 的 properties 中（由 ResultSetColumnBuilder.HEADER_NAME 存储）
            Object name = col.getProperties().get("resultset.header.name");
            names.add(name != null ? name.toString() : col.getText());
        }
        return names;
    }

    /** 获取选中行（去重，按行号升序），多行时逐行生成 SQL。 */
    private List<ObservableList<String>> selectedRows() {
        ObservableList<Integer> indices = resultSetTableView.getSelectionModel().getSelectedIndices();
        if (indices == null || indices.isEmpty()) return new ArrayList<>();
        ObservableList<ObservableList<String>> items = resultSetTableView.getItems();
        List<ObservableList<String>> rows = new ArrayList<>(indices.size());
        for (Integer rObj : indices) {
            if (rObj != null && rObj >= 0 && rObj < items.size()) rows.add(items.get(rObj));
        }
        return rows;
    }

    String buildInsertSql() {
        if (resultFromTable == null || resultFromTable.isBlank()) return "";
        List<ObservableList<String>> rows = selectedRows();
        if (rows.isEmpty()) return "";
        List<String> cols = colNames();
        if (cols.isEmpty()) return "";

        List<Integer> idxs = new ArrayList<>();
        List<String> exprs = new ArrayList<>();
        List<String> skippedLobCols = new ArrayList<>();
        for (int i = 0; i < cols.size(); i++) {
            String bare = bareCol(cols.get(i));
            if (isRowIdColumn(bare)) continue;
            // 大对象列行内仅存预览，拼入 SQL 会写入截断值，跳过并在注释中说明
            if (lobColumnIndices.contains(i + 1)) {
                skippedLobCols.add(bare);
                continue;
            }
            exprs.add(bare);
            idxs.add(i);
        }
        if (exprs.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        if (!skippedLobCols.isEmpty()) {
            sb.append("-- ").append(I18n.t("resultset.sqlgen.lob_skipped", "大对象列只读预览，未包含: "))
                    .append(String.join(", ", skippedLobCols)).append("\n");
        }
        for (ObservableList<String> row : rows) {
            sb.append("INSERT INTO ").append(resultFromTable).append(" (");
            sb.append(String.join(", ", exprs)).append(") VALUES (");
            for (int j = 0; j < idxs.size(); j++) {
                if (j > 0) sb.append(", ");
                sb.append(formatSqlValue(row.get(idxs.get(j) + 1)));
            }
            sb.append(");\n");
        }
        return sb.toString().trim();
    }

    String buildUpdateSql() {
        if (resultFromTable == null || resultFromTable.isBlank()) return "";
        if (resultTablePriNum.isEmpty()) return "";
        List<ObservableList<String>> rows = selectedRows();
        if (rows.isEmpty()) return "";
        List<String> cols = colNames();
        if (cols.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        Set<String> skippedLobCols = new TreeSet<>();
        for (ObservableList<String> row : rows) {
            sb.append("UPDATE ").append(resultFromTable).append(" SET ");
            Set<Integer> pkSet = new HashSet<>(resultTablePriNum);
            List<String> setParts = new ArrayList<>();
            for (int i = 0; i < cols.size(); i++) {
                if (pkSet.contains(i)) continue;
                String bare = bareCol(cols.get(i));
                if (isRowIdColumn(bare)) continue;
                // 大对象列行内仅存预览，拼入 SQL 会写入截断值，跳过并在注释中说明
                if (lobColumnIndices.contains(i + 1)) {
                    skippedLobCols.add(bare);
                    continue;
                }
                setParts.add(bare + "=" + formatSqlValue(row.get(i + 1)));
            }
            if (setParts.isEmpty()) continue;
            sb.append(String.join(", ", setParts)).append(" WHERE ");
            List<String> where = new ArrayList<>();
            for (int idx : resultTablePriNum) {
                if (idx < cols.size())
                    where.add(bareCol(cols.get(idx)) + "=" + formatSqlValue(row.get(idx + 1)));
            }
            if (where.isEmpty()) continue;
            sb.append(String.join(" AND ", where)).append(";\n");
        }
        if (!skippedLobCols.isEmpty()) {
            sb.insert(0, "-- " + I18n.t("resultset.sqlgen.lob_skipped", "大对象列只读预览，未包含: ")
                    + String.join(", ", skippedLobCols) + "\n");
        }
        return sb.toString().trim();
    }

    String buildDeleteSql() {
        if (resultFromTable == null || resultFromTable.isBlank()) return "";
        if (resultTablePriNum.isEmpty()) return "";
        List<ObservableList<String>> rows = selectedRows();
        if (rows.isEmpty()) return "";
        List<String> cols = colNames();
        if (cols.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        for (ObservableList<String> row : rows) {
            sb.append("DELETE FROM ").append(resultFromTable).append(" WHERE ");
            List<String> where = new ArrayList<>();
            for (int idx : resultTablePriNum) {
                if (idx < cols.size())
                    where.add(bareCol(cols.get(idx)) + "=" + formatSqlValue(row.get(idx + 1)));
            }
            if (where.isEmpty()) continue;
            sb.append(String.join(" AND ", where)).append(";\n");
        }
        return sb.toString().trim();
    }

    String buildSelectSql() {
        if (resultFromTable == null || resultFromTable.isBlank()) return "";
        List<ObservableList<String>> rows = selectedRows();
        if (rows.isEmpty()) return "";
        List<String> cols = colNames();
        if (cols.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        for (ObservableList<String> row : rows) {
            sb.append("SELECT * FROM ").append(resultFromTable).append(" WHERE ");
            List<String> where = new ArrayList<>();
            if (!resultTablePriNum.isEmpty()) {
                for (int idx : resultTablePriNum)
                    if (idx < cols.size())
                        where.add(bareCol(cols.get(idx)) + "=" + formatSqlValue(row.get(idx + 1)));
            } else {
                for (int i = 0; i < cols.size(); i++)
                    where.add(bareCol(cols.get(i)) + "=" + formatSqlValue(row.get(i + 1)));
            }
            sb.append(String.join(" AND ", where)).append(";\n");
        }
        return sb.toString().trim();
    }
}
