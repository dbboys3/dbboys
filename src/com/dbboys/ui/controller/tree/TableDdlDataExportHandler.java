package com.dbboys.ui.controller.tree;

import com.dbboys.app.AppContext;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.core.ConnectionService;
import com.dbboys.core.DdlRepository;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.Table;
import com.dbboys.model.TreeData;
import com.dbboys.service.GeneratedColumnPolicy;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.ExportProgressFormat;
import com.dbboys.service.export.SqlInsertWriter;
import com.dbboys.service.ddl.TableDataDdlSplitter;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.dialog.SqlExportManager;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.util.BrowsePathUtil;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.WindowEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** 表右键“导出SQL脚本”：按顺序将前置 DDL、INSERT 数据与后置 DDL 流式写入同一个 UTF-8 .sql 文件。 */
public final class TableDdlDataExportHandler {
    private static final Logger log = LogManager.getLogger(TableDdlDataExportHandler.class);

    record TableExportPlan(Table table,
                           CatalogNode database,
                           Connect metaConnect,
                           Connect connect,
                           String exportTable,
                           Set<String> lobNullColumns,
                           long totalRowsHint,
                           List<String> insertColumnNames) {
        TableExportPlan(Table table,
                        CatalogNode database,
                        Connect metaConnect,
                        Connect connect,
                        String exportTable,
                        Set<String> lobNullColumns,
                        long totalRowsHint) {
            this(table, database, metaConnect, connect, exportTable, lobNullColumns, totalRowsHint, null);
        }

        String selectSql() {
            if (insertColumnNames != null) {
                return "select " + GeneratedColumnPolicy.quoteColumnList(connect, insertColumnNames)
                        + " from " + exportTable;
            }
            return "select * from " + exportTable;
        }

        String insertColumnsSql() {
            return insertColumnNames == null
                    ? null : GeneratedColumnPolicy.quoteColumnList(connect, insertColumnNames);
        }

        /** INSERT 目标表名不带模式限定；源表查询 selectSql 仍用带限定的 exportTable。 */
        String insertTableName() {
            String rawName = table != null ? table.getName() : null;
            if (rawName == null || rawName.isBlank()) {
                return exportTable;
            }
            return SqlIdentifierUtil.quoteIdentifier(connect, rawName);
        }
    }

    private TableDdlDataExportHandler() {
    }

    public static void exportTableDdlAndData(TreeView<TreeData> treeView) {
        if (treeView == null) {
            return;
        }
        List<TreeItem<TreeData>> selectedItems = treeView.getSelectionModel().getSelectedItems();
        if ((selectedItems == null || selectedItems.isEmpty())
                && treeView.getSelectionModel().getSelectedItem() != null) {
            selectedItems = List.of(treeView.getSelectionModel().getSelectedItem());
        }
        List<TreeItem<TreeData>> tableItems = tableItemsInSelectionOrder(selectedItems);
        if (tableItems.isEmpty()) {
            return;
        }

        String checkingMessage = I18n.t("metadata.export.lob_check.checking", "正在检查是否包含大对象...");
        Label messageLabel = new Label(checkingMessage);
        messageLabel.setWrapText(true);
        messageLabel.getStyleClass().add("alert-message-label");
        Task<LobCheckResult> checkTask = new Task<>() {
            @Override
            protected LobCheckResult call() throws Exception {
                updateMessage(checkingMessage);
                updateProgress(0, Math.max(1, tableItems.size()));
                List<TableExportPlan> plans = new ArrayList<>(tableItems.size());
                int total = tableItems.size();
                for (TreeItem<TreeData> tableItem : tableItems) {
                    TableExportPlan plan = buildExportPlanBase(tableItem);
                    if (plan == null) {
                        throw new IOException(I18n.t(
                                "metadata.notice.database_not_found", "未找到当前数据库，数据库已被删除！"));
                    }
                    plans.add(plan);
                }

                int processed = 0;
                for (List<Integer> group : groupPlanIndicesBySession(plans)) {
                    checkLobCheckCancelled(this);
                    TableExportPlan first = plans.get(group.get(0));
                    List<String> tableNames = new ArrayList<>(group.size());
                    for (Integer index : group) {
                        tableNames.add(plans.get(index).table().getName());
                    }
                    java.util.Map<String, List<ColumnsInfo>> columnsByTable =
                            TreeViewUtil.tableService.getColumnsForSqlExport(
                                    first.metaConnect(), first.database(), tableNames);
                    for (Integer index : group) {
                        TableExportPlan plan = plans.get(index);
                        List<ColumnsInfo> columns = columnsByTable.get(plan.table().getName());
                        plans.set(index, withColumns(
                                plan,
                                TableDataTransferHandler.lobNullColumnNames(columns),
                                GeneratedColumnPolicy.insertColumnsIfGenerated(columns)));
                    }
                    processed += group.size();
                    updateMessage(checkingMessage + " (" + processed + "/" + total + ")");
                    updateProgress(processed, Math.max(1, total));
                }
                return new LobCheckResult(List.copyOf(plans), containsLargeObjects(plans));
            }
        };
        checkTask.messageProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null && !newVal.isBlank()) {
                messageLabel.setText(newVal);
            }
        });

        ImageView loadingIcon = IconFactory.loadingImageView(0.8);
        HBox header = new HBox(10, loadingIcon, messageLabel);
        header.setAlignment(Pos.CENTER_LEFT);
        VBox content = new VBox(12, header);
        content.setAlignment(Pos.CENTER_LEFT);

        ButtonType cancelType = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("metadata.menu.export_table_ddl_data", "导出SQL脚本"),
                content, 400, javafx.scene.layout.Region.USE_COMPUTED_SIZE, AppState.getWindow(), cancelType);

        AtomicBoolean proceedAfterCheck = new AtomicBoolean(false);
        Runnable cancelCheckAction = () -> {
            checkTask.cancel(true);
            closeDialogQuietly(dialog);
        };
        Button cancelButton = dialog.getButton(cancelType);
        if (cancelButton != null) {
            cancelButton.setOnAction(event -> cancelCheckAction.run());
        }
        if (dialog.getFrame() != null && dialog.getFrame().closeButton != null) {
            dialog.getFrame().closeButton.setOnAction(event -> cancelCheckAction.run());
        }
        dialog.getStage().addEventHandler(WindowEvent.WINDOW_HIDDEN, event -> {
            if (!proceedAfterCheck.get()) {
                checkTask.cancel(true);
                setTablesRunning(tableItems, false);
            }
        });

        checkTask.setOnSucceeded(event -> {
            proceedAfterCheck.set(true);
            closeDialogQuietly(dialog);
            setTablesRunning(tableItems, false);
            LobCheckResult result = checkTask.getValue();
            if (result != null && !result.plans().isEmpty()) {
                continueAfterLobCheck(tableItems, result.plans(), result.containsLob());
            }
        });
        checkTask.setOnFailed(event -> {
            proceedAfterCheck.set(true);
            closeDialogQuietly(dialog);
            setTablesRunning(tableItems, false);
            Throwable error = checkTask.getException();
            AppErrorHandler.handle(error != null ? error : new IOException("LOB check failed"));
        });
        checkTask.setOnCancelled(event -> {
            closeDialogQuietly(dialog);
            setTablesRunning(tableItems, false);
        });

        setTablesRunning(tableItems, true);
        dialog.getStage().show();
        AppExecutor.runTask(checkTask);
    }

    private record LobCheckResult(List<TableExportPlan> plans, boolean containsLob) {
    }

    static boolean containsLargeObjects(List<TableExportPlan> plans) {
        if (plans == null) {
            return false;
        }
        for (TableExportPlan plan : plans) {
            if (plan != null && plan.lobNullColumns() != null && !plan.lobNullColumns().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static void checkLobCheckCancelled(Task<?> task) {
        if (task.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("LOB check cancelled");
        }
    }

    private static void setTablesRunning(List<TreeItem<TreeData>> tableItems, boolean running) {
        if (tableItems == null) {
            return;
        }
        for (TreeItem<TreeData> item : tableItems) {
            if (item != null && item.getValue() != null) {
                item.getValue().setRunning(running);
            }
        }
    }

    private static void closeDialogQuietly(AlertUtil.ContentDialog dialog) {
        if (dialog != null && dialog.getStage() != null && dialog.getStage().isShowing()) {
            dialog.getStage().close();
        }
    }

    private static void continueAfterLobCheck(List<TreeItem<TreeData>> tableItems,
                                              List<TableExportPlan> plans,
                                              boolean containsLob) {
        if (containsLob && !AlertUtil.CustomAlertConfirm(
                I18n.t("common.hint", "提示"),
                I18n.t("metadata.export.confirm.lob_loss_sql",
                        "当前导出的部分表包含大对象，为保证导出SQL的通用性，大对象数据列将会被置空，是否需要继续导出为SQL脚本？"))) {
            return;
        }

        boolean multiTable = plans.size() > 1;
        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("metadata.menu.export_table_ddl_data", "导出SQL脚本"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("SQL", "*.sql"));
        chooser.setInitialFileName(multiTable ? "tables.sql" : plans.get(0).table().getName() + ".sql");
        chooser.setInitialDirectory(BrowsePathUtil.defaultDesktopDirectory());
        File file = chooser.showSaveDialog(AppState.getWindow());
        if (file == null) {
            return;
        }

        final DataMaskConfig fixedMaskConfig;
        final boolean autoMask;
        if (multiTable) {
            Boolean choice = TableDataTransferHandler.promptBulkAutoMaskChoice();
            if (choice == null) {
                return;
            }
            fixedMaskConfig = DataMaskConfig.none();
            autoMask = choice;
        } else {
            DataMaskConfig selected = TableDataTransferHandler.promptDataMaskSettings(List.of(tableItems.get(0)));
            if (selected == null) {
                return;
            }
            fixedMaskConfig = selected;
            autoMask = false;
        }

        AtomicBoolean cancelRequested = new AtomicBoolean(false);
        AtomicReference<Connection> activeConnection = new AtomicReference<>();
        Runnable cancelAction = () -> {
            cancelRequested.set(true);
            Connection conn = activeConnection.getAndSet(null);
            closeQuietly(conn);
        };

        File tempFile = new File(file.getAbsolutePath() + ".download");
        int totalTables = plans.size();

        Task<Void> exportTask = new Task<>() {
            private double lastProgress = 0d;
            private long lastUpdateMs = 0L;

            private void reportProgress(double fraction, String message, boolean force) {
                double clamped = Math.max(lastProgress, Math.min(1d, Math.max(0d, fraction)));
                lastProgress = clamped;
                long now = System.currentTimeMillis();
                if (force || now - lastUpdateMs >= 100) {
                    lastUpdateMs = now;
                    updateProgress(clamped, 1d);
                    if (message != null) {
                        updateMessage(message);
                    }
                }
            }

            @Override
            protected Void call() throws Exception {
                boolean moved = false;
                String currentTableName = "";
                try {
                    List<TableDataDdlSplitter.Parts> ddlPartsList = new ArrayList<>(
                            java.util.Collections.nCopies(totalTables, null));
                    int[] fetchedTables = {0};
                    reportProgress(0, ExportProgressFormat.ddl(0, totalTables, ""), true);
                    try (BufferedWriter writer = Files.newBufferedWriter(tempFile.toPath(), StandardCharsets.UTF_8)) {
                        for (List<Integer> group : groupPlanIndicesBySession(plans)) {
                            checkCancelled(this, cancelRequested);
                            TableExportPlan first = plans.get(group.get(0));
                            List<String> tableNames = new ArrayList<>(group.size());
                            for (Integer planIndex : group) {
                                tableNames.add(plans.get(planIndex).table().getName());
                            }
                            final List<Integer> groupIndices = group;
                            TreeViewUtil.tableService.getTableDdlParts(
                                    first.metaConnect(), first.database(), tableNames,
                                    (k, ddlParts) -> {
                                        if (k >= 0 && k < groupIndices.size()) {
                                            int planIndex = groupIndices.get(k);
                                            TableExportPlan plan = plans.get(planIndex);
                                            TableDataDdlSplitter.Parts exportParts =
                                                    TableDataDdlSplitter.splitForExport(
                                                            plan.connect().getDbtype(),
                                                            ddlParts.preDataSql(),
                                                            ddlParts.postDataSql());
                                            ddlPartsList.set(planIndex, exportParts);
                                            int done = ++fetchedTables[0];
                                            reportProgress(0.3 * done / totalTables,
                                                    ExportProgressFormat.ddl(done, totalTables, plan.table().getName()),
                                                    true);
                                        }
                                    });
                        }
                        for (int i = 0; i < totalTables; i++) {
                            checkCancelled(this, cancelRequested);
                            writeDdlSection(writer, ddlPartsList.get(i).preDataSql());
                        }
                        writer.flush();

                        Connection exportConnection = null;
                        String activeConnectionKey = null;
                        try {
                            for (int i = 0; i < plans.size(); i++) {
                                final int planIndex = i;
                                TableExportPlan plan = plans.get(i);
                                currentTableName = plan.table().getName();
                                final String tableName = currentTableName;
                                int tableNumber = planIndex + 1;
                                final long[] rowState = {0L, plan.totalRowsHint()};
                                checkCancelled(this, cancelRequested);
                                String planConnectionKey = connectionKey(plan.connect());
                                if (exportConnection == null
                                        || !planConnectionKey.equals(activeConnectionKey)) {
                                    Connection previous = activeConnection.getAndSet(null);
                                    closeQuietly(previous);
                                    exportConnection = AppContext.get(ConnectionService.class)
                                            .getConnectionWithSessionInit(new Connect(plan.connect()));
                                    activeConnectionKey = planConnectionKey;
                                    activeConnection.set(exportConnection);
                                }
                                DataMaskConfig effectiveMaskConfig = autoMask
                                        ? TableDataTransferHandler.buildAutoMaskConfig(
                                        exportConnection, plan.selectSql(),
                                        () -> cancelRequested.get() || isCancelled())
                                        : fixedMaskConfig;
                                checkCancelled(this, cancelRequested);
                                writeTableData(
                                        exportConnection,
                                        writer,
                                        plan,
                                        effectiveMaskConfig,
                                        (done, total) -> {
                                            rowState[0] = done;
                                            if (total > 0) {
                                                rowState[1] = total;
                                            }
                                            double rowFraction = total > 0
                                                    ? Math.min(1d, (double) done / total)
                                                    : (done <= 0 ? 0 : (double) done / (done + 1000d));
                                            double fraction = 0.3 + 0.6 * (planIndex + rowFraction) / totalTables;
                                            reportProgress(fraction,
                                                    ExportProgressFormat.data(
                                                            tableNumber, totalTables, tableName, done, total),
                                                    total > 0 && done >= total);
                                        },
                                        () -> cancelRequested.get() || isCancelled()
                                );
                                long completedRows = rowState[0] > 0 ? rowState[0] : rowState[1];
                                reportProgress(0.3 + 0.6 * tableNumber / totalTables,
                                        ExportProgressFormat.data(tableNumber, totalTables, tableName,
                                                completedRows, rowState[1]),
                                        true);
                            }
                        } finally {
                            closeQuietly(activeConnection.getAndSet(null));
                        }
                        writer.flush();

                        for (int i = 0; i < plans.size(); i++) {
                            TableExportPlan plan = plans.get(i);
                            currentTableName = plan.table().getName();
                            checkCancelled(this, cancelRequested);
                            writePostDdlSection(writer, ddlPartsList.get(i).postDataSql());
                            reportProgress(0.9 + 0.1 * (i + 1) / totalTables,
                                    ExportProgressFormat.postDdl(i + 1, totalTables, currentTableName),
                                    true);
                        }
                        writer.flush();
                    }

                    reportProgress(0.99, ExportProgressFormat.saving(), true);
                    checkCancelled(this, cancelRequested);
                    moveReplacing(tempFile.toPath(), file.toPath());
                    moved = true;
                    updateProgress(1, 1);
                    Platform.runLater(() -> NotificationUtil.showMainNotification(
                            I18n.t("download.notice.export_completed", "导出已完成！")));
                    return null;
                } catch (Exception e) {
                    boolean cancelled = e instanceof CancellationException
                            || cancelRequestedByUser(this, cancelRequested);
                    if (!cancelled) {
                        cancelRequested.set(true);
                    }
                    closeQuietly(activeConnection.getAndSet(null));
                    if (cancelled) {
                        throw new CancellationException("Table DDL and data export cancelled");
                    }
                    log.error("Export table DDL and data failed, table={}, file={}",
                            currentTableName, file.getAbsolutePath(), e);
                    throw e;
                } finally {
                    if (!moved) {
                        deleteQuietly(tempFile);
                    }
                }
            }
        };

        SqlExportManager.addCustomExportTask(file.getName(), file, true, exportTask, cancelAction);
    }

    private static TableExportPlan buildExportPlanBase(TreeItem<TreeData> tableItem) {
        if (tableItem == null || !(tableItem.getValue() instanceof Table table)) {
            return null;
        }
        CatalogNode database = TreeNavigator.getCurrentDatabase(tableItem);
        Connect metaConnect = TreeNavigator.getMetaConnect(tableItem);
        if (database == null || metaConnect == null) {
            return null;
        }
        Connect connect = TreeObjectCrudHandler.buildObjectConnect(tableItem, false);
        if (connect == null) {
            return null;
        }
        String exportTable = SqlIdentifierUtil.qualifiedTable(connect, table.getTableOwner(), table.getName());
        return new TableExportPlan(
                table,
                database,
                metaConnect,
                connect,
                exportTable,
                Set.of(),
                table.getNrows()
        );
    }

    private static TableExportPlan withColumns(TableExportPlan plan,
                                              Set<String> lobNullColumns,
                                              List<String> insertColumnNames) {
        return new TableExportPlan(
                plan.table(),
                plan.database(),
                plan.metaConnect(),
                plan.connect(),
                plan.exportTable(),
                lobNullColumns == null ? Set.of() : lobNullColumns,
                plan.totalRowsHint(),
                insertColumnNames
        );
    }

    private static String connectionKey(Connect connect) {
        if (connect == null) {
            return "";
        }
        return String.join("|",
                String.valueOf(connect.getId()),
                value(connect.getDbtype()),
                value(connect.getIp()),
                value(connect.getPort()),
                value(connect.getUsername()),
                value(connect.getCatalog()),
                value(connect.getSessionCatalog()),
                value(connect.getProps()));
    }

    private static String value(String text) {
        return text == null ? "" : text;
    }

    static List<List<Integer>> groupPlanIndicesBySession(List<TableExportPlan> plans) {
        LinkedHashMap<String, List<Integer>> groups = new LinkedHashMap<>();
        if (plans != null) {
            for (int i = 0; i < plans.size(); i++) {
                TableExportPlan plan = plans.get(i);
                String key = connectionKey(plan.metaConnect()) + "\n"
                        + (plan.database() == null ? "" : plan.database().getName());
                groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(i);
            }
        }
        List<List<Integer>> result = new ArrayList<>(groups.size());
        for (List<Integer> indices : groups.values()) {
            result.add(List.copyOf(indices));
        }
        return result;
    }

    static List<TreeItem<TreeData>> tableItemsInSelectionOrder(List<TreeItem<TreeData>> selectedItems) {
        List<TreeItem<TreeData>> result = new ArrayList<>();
        if (selectedItems != null) {
            for (TreeItem<TreeData> item : selectedItems) {
                if (item != null && item.getValue() instanceof Table) {
                    result.add(item);
                }
            }
        }
        return List.copyOf(result);
    }

    static long writeTableData(Connection conn,
                               Writer writer,
                               TableExportPlan plan,
                               DataMaskConfig maskConfig,
                               BiConsumer<Long, Long> progressUpdater,
                               BooleanSupplier cancelChecker) throws Exception {
        return SqlInsertWriter.writeFromQuery(
                conn,
                plan.selectSql(),
                writer,
                plan.totalRowsHint(),
                progressUpdater,
                cancelChecker,
                plan.insertTableName(),
                plan.insertColumnsSql(),
                maskConfig,
                plan.lobNullColumns()
        );
    }

    private static boolean cancelRequestedByUser(Task<?> task, AtomicBoolean cancelRequested) {
        return task.isCancelled()
                || cancelRequested.get()
                || Thread.currentThread().isInterrupted();
    }

    private static void checkCancelled(Task<?> task, AtomicBoolean cancelRequested) {
        if (cancelRequestedByUser(task, cancelRequested)) {
            throw new CancellationException("Table DDL and data export cancelled");
        }
    }

    private static void closeQuietly(Connection conn) {
        if (conn == null) {
            return;
        }
        try {
            conn.close();
        } catch (Exception ignored) {
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }

    static void writeDdlSection(Writer writer, String ddl) throws IOException {
        String text = ddl == null ? "" : ddl.strip();
        if (text.isEmpty()) {
            return;
        }
        writer.write(text);
        if (!text.endsWith(";") && !text.endsWith("/")) {
            writer.write(";");
        }
        writer.write("\n\n");
    }

    static void writePostDdlSection(Writer writer, String postDdl) throws IOException {
        String text = postDdl == null ? "" : postDdl.strip();
        if (text.isEmpty()) {
            return;
        }
        writer.write("\n");
        writer.write(text);
        writer.write("\n");
    }

    static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
