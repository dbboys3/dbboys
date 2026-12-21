package com.dbboys.ui.controller.tree;

import com.dbboys.app.AppContext;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.PlatformCapability;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.Schema;
import com.dbboys.model.Table;
import com.dbboys.model.TreeData;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.DatabaseSqlScriptExporter;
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
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.WindowEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 库/模式右键“导出SQL脚本”：导出一个包含 DDL 与 INSERT 数据的 UTF-8 .sql 文件（区别于 .dbb 目录包导出）。 */
public final class DatabaseSqlScriptExportHandler {
    private static final Logger log = LogManager.getLogger(DatabaseSqlScriptExportHandler.class);
    private static final int LOB_CHECK_BATCH_SIZE = 100;

    private DatabaseSqlScriptExportHandler() {
    }

    /** 库节点是否展示该菜单：三层模型（PG 系、SQLServer 等）不挂在库节点上，PG 系按需求挂在模式节点。 */
    public static boolean showOnDatabaseNode(DatabasePlatform platform) {
        return platform == null || platform.catalogModel() != DatabasePlatform.CatalogModel.DATABASE_SCHEMA;
    }

    public static void exportSqlScript(TreeView<TreeData> treeView) {
        if (treeView == null) {
            return;
        }
        TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
        if (selectedItem == null || !(selectedItem.getValue() instanceof CatalogNode database)) {
            return;
        }

        final Connect exportBaseConnect;
        final DatabasePlatform platform;
        final String bootstrapSql;
        final String dataSessionSql;
        try {
            exportBaseConnect = TreeObjectCrudHandler.buildObjectConnect(selectedItem, false);
            if (exportBaseConnect == null) {
                return;
            }
            platform = TreeNavigator.resolvePlatform(selectedItem);
            bootstrapSql = DatabaseSqlScriptExporter.buildBootstrapSql(exportBaseConnect, database, platform);
            dataSessionSql = DatabaseSqlScriptExporter.buildDataSessionSql(exportBaseConnect, database, platform);
        } catch (Exception e) {
            AppErrorHandler.handle(e);
            return;
        }

        startLobCheck(exportBaseConnect, database, platform, bootstrapSql, dataSessionSql);
    }

    private record LobCheckResult(Map<String, Set<String>> lobNullByTable, boolean containsLob) {
    }

    private static void startLobCheck(Connect exportBaseConnect,
                                      CatalogNode database,
                                      DatabasePlatform platform,
                                      String bootstrapSql,
                                      String dataSessionSql) {
        String checkingMessage = I18n.t("metadata.export.lob_check.checking", "正在检查是否包含大对象...");
        AtomicBoolean proceed = new AtomicBoolean(false);
        AtomicReference<Connection> checkConnection = new AtomicReference<>();

        Task<LobCheckResult> checkTask = new Task<>() {
            @Override
            protected LobCheckResult call() throws Exception {
                updateMessage(checkingMessage);
                List<Table> fetched = TreeViewUtil.databaseService
                        .getUserTablesWithNewConnection(exportBaseConnect, database);
                List<Table> tableList = new ArrayList<>();
                if (fetched != null) {
                    for (Table table : fetched) {
                        if (table != null && table.getName() != null && !table.getName().isBlank()) {
                            tableList.add(table);
                        }
                    }
                }
                updateProgress(0, Math.max(1, tableList.size()));

                Map<String, Set<String>> lobNullByTable = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                boolean containsLob = false;
                if (!tableList.isEmpty()) {
                    MetadataRepository repo = platform.metadata();
                    try (Connection conn = AppContext.get(ConnectionService.class)
                            .getConnectionWithSessionInit(new Connect(exportBaseConnect))) {
                        checkConnection.set(conn);
                        try {
                            for (int start = 0; start < tableList.size(); start += LOB_CHECK_BATCH_SIZE) {
                                if (isCancelled() || Thread.currentThread().isInterrupted()) {
                                    throw new CancellationException("LOB check cancelled");
                                }
                                int end = Math.min(start + LOB_CHECK_BATCH_SIZE, tableList.size());
                                List<String> queryNames = new ArrayList<>(end - start);
                                for (int i = start; i < end; i++) {
                                    queryNames.add(qualifyTableForLobCheck(
                                            platform, database, tableList.get(i).getName()));
                                }
                                Map<String, List<ColumnsInfo>> fetchedColumns =
                                        repo.getColumnsForLobCheck(conn, database.getName(), queryNames);
                                for (int i = start; i < end; i++) {
                                    String name = tableList.get(i).getName();
                                    List<ColumnsInfo> columns = fetchedColumns != null
                                            ? fetchedColumns.get(queryNames.get(i - start)) : null;
                                    if (columns == null) {
                                        columns = List.of();
                                    }
                                    Set<String> lobColumns = TableDataTransferHandler.lobNullColumnNames(columns);
                                    lobNullByTable.put(name, lobColumns);
                                    if (!lobColumns.isEmpty()) {
                                        containsLob = true;
                                    }
                                }
                                updateProgress(end, Math.max(1, tableList.size()));
                                updateMessage(checkingMessage + " (" + end + "/" + tableList.size() + ")");
                            }
                        } finally {
                            checkConnection.compareAndSet(conn, null);
                        }
                    }
                }
                return new LobCheckResult(lobNullByTable, containsLob);
            }
        };

        AlertUtil.ContentDialog dialog = createCheckingDialog(
                I18n.t("metadata.menu.export_sql_script", "导出SQL脚本"), checkingMessage,
                checkTask, checkConnection, proceed);

        checkTask.setOnSucceeded(event -> {
            proceed.set(true);
            closeDialogQuietly(dialog);
            database.setRunning(false);
            LobCheckResult result = checkTask.getValue();
            if (result != null) {
                continueAfterLobCheck(exportBaseConnect, database, platform,
                        bootstrapSql, dataSessionSql, result);
            }
        });
        checkTask.setOnFailed(event -> {
            proceed.set(true);
            closeDialogQuietly(dialog);
            database.setRunning(false);
            Throwable error = checkTask.getException();
            if (!(error instanceof CancellationException)) {
                AppErrorHandler.handle(error != null ? error : new IOException("LOB check failed"));
            }
        });
        checkTask.setOnCancelled(event -> {
            closeDialogQuietly(dialog);
            database.setRunning(false);
        });

        database.setRunning(true);
        dialog.getStage().show();
        AppExecutor.runTask(checkTask);
    }

    private static void continueAfterLobCheck(Connect exportBaseConnect,
                                              CatalogNode database,
                                              DatabasePlatform platform,
                                              String bootstrapSql,
                                              String dataSessionSql,
                                              LobCheckResult result) {
        if (result.containsLob() && !AlertUtil.CustomAlertConfirm(
                I18n.t("common.hint", "提示"),
                I18n.t("metadata.export.confirm.lob_loss_sql",
                        "当前导出的部分表包含大对象，为保证导出SQL的通用性，大对象数据列将会被置空，是否需要继续导出为SQL脚本？"))) {
            return;
        }

        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("metadata.menu.export_sql_script", "导出SQL脚本"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("SQL", "*.sql"));
        chooser.setInitialFileName(database.getName() + ".sql");
        chooser.setInitialDirectory(BrowsePathUtil.defaultDesktopDirectory());
        File file = chooser.showSaveDialog(AppState.getWindow());
        if (file == null) {
            return;
        }

        Boolean bulkMaskChoice = TableDataTransferHandler.promptBulkAutoMaskChoice();
        if (bulkMaskChoice == null) {
            return;
        }
        startExport(exportBaseConnect, database, file, bootstrapSql, dataSessionSql,
                bulkMaskChoice, result.lobNullByTable());
    }

    private static void startExport(Connect exportBaseConnect,
                                    CatalogNode database,
                                    File file,
                                    String bootstrapSql,
                                    String dataSessionSql,
                                    boolean autoMask,
                                    Map<String, Set<String>> lobNullByTable) {
        AtomicBoolean cancelRequested = new AtomicBoolean(false);
        AtomicReference<Connection> activeDataConnection = new AtomicReference<>();
        Runnable cancelAction = () -> {
            cancelRequested.set(true);
            Connection conn = activeDataConnection.getAndSet(null);
            closeQuietly(conn);
        };

        File tempFile = new File(file.getAbsolutePath() + ".download");
        String taskDisplayName = I18n.t("metadata.export_sql_script.task_name", "导出SQL脚本\"%s\"")
                .formatted(database.getName());
        Task<Void> exportTask = new Task<>() {
            private double lastProgress = 0d;
            private long lastUpdateMs = 0L;
            private String currentTableName = "";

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
                try (BufferedWriter writer = Files.newBufferedWriter(tempFile.toPath(), StandardCharsets.UTF_8)) {
                    final String ddlMessage = I18n.t("metadata.menu.ddl.loading.message", "正在导出DDL...");
                    final String dataMessage = I18n.t("metadata.export.progress.data", "正在导出数据...");
                    final String tablePattern = I18n.t("metadata.export.multi.progress.tables", "表 %d/%d");
                    reportProgress(0, ddlMessage, true);

                    Connection dataConn = AppContext.get(ConnectionService.class)
                            .getConnectionWithSessionInit(new Connect(exportBaseConnect));
                    activeDataConnection.set(dataConn);
                    try {
                        DatabaseSqlScriptExporter.writeScript(
                                writer,
                                TreeViewUtil.databaseService,
                                exportBaseConnect,
                                database,
                                bootstrapSql,
                                dataSessionSql,
                                dataConn,
                                (conn, selectSql, cancelChecker) -> autoMask
                                        ? TableDataTransferHandler.buildAutoMaskConfig(conn, selectSql, cancelChecker)
                                        : DataMaskConfig.none(),
                                (tableIndex, totalTables, tableName, doneRows, totalRows) -> {
                                    currentTableName = tableName;
                                    double rowFraction = totalRows > 0
                                            ? Math.min(1d, (double) doneRows / totalRows)
                                            : (doneRows <= 0 ? 0 : (double) doneRows / (doneRows + 1000d));
                                    double fraction = 0.3 + 0.65 * (tableIndex + rowFraction)
                                            / Math.max(1, totalTables);
                                    String rowProgress = totalRows > 0
                                            ? doneRows + "/" + totalRows : doneRows + "/?";
                                    String message = dataMessage + " "
                                            + tablePattern.formatted(tableIndex + 1, Math.max(1, totalTables))
                                            + " " + rowProgress;
                                    reportProgress(fraction, message,
                                            totalRows > 0 && doneRows >= totalRows);
                                },
                                (completed, total) -> {
                                    double fraction = total > 0
                                            ? 0.3 * Math.min(1d, (double) completed / total)
                                            : lastProgress;
                                    String loading = total > 0
                                            ? ddlMessage + " (" + completed + "/" + total + ")" : ddlMessage;
                                    reportProgress(fraction, loading, false);
                                },
                                () -> cancelRequested.get() || isCancelled()
                                        || Thread.currentThread().isInterrupted(),
                                table -> {
                                    Set<String> lobColumns = lobNullByTable.get(table.getName());
                                    return lobColumns != null ? lobColumns : Set.of();
                                });
                    } finally {
                        activeDataConnection.compareAndSet(dataConn, null);
                        closeQuietly(dataConn);
                    }
                    writer.flush();

                    reportProgress(1, dataMessage, true);
                    checkCancelled(cancelRequested, this);
                    TableDdlDataExportHandler.moveReplacing(tempFile.toPath(), file.toPath());
                    moved = true;
                    updateProgress(1, 1);
                    Platform.runLater(() -> NotificationUtil.showMainNotification(
                            I18n.t("download.notice.export_completed", "导出已完成！")));
                    return null;
                } catch (Exception e) {
                    boolean cancelled = e instanceof CancellationException
                            || cancelRequested.get() || isCancelled() || Thread.currentThread().isInterrupted();
                    closeQuietly(activeDataConnection.getAndSet(null));
                    if (cancelled) {
                        throw new CancellationException("Database SQL script export cancelled");
                    }
                    cancelRequested.set(true);
                    log.error("Export SQL script failed, target={}, table={}, file={}",
                            database.getName(), currentTableName, file.getAbsolutePath(), e);
                    throw e;
                } finally {
                    closeQuietly(activeDataConnection.getAndSet(null));
                    if (!moved) {
                        TableDataTransferHandler.deleteFileQuietly(tempFile);
                    }
                }
            }
        };
        SqlExportManager.addCustomExportTask(taskDisplayName, file, true, exportTask, cancelAction);
    }

    static String qualifyTableForLobCheck(DatabasePlatform platform, CatalogNode database, String tableName) {
        if (tableName == null || tableName.isBlank() || tableName.contains(".")) {
            return tableName;
        }
        if (platform != null && platform.has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA)
                && database instanceof Schema
                && database.getName() != null && !database.getName().isBlank()) {
            return database.getName().trim() + "." + tableName.trim();
        }
        return tableName.trim();
    }

    private static AlertUtil.ContentDialog createCheckingDialog(String title,
                                                                String initialMessage,
                                                                Task<?> task,
                                                                AtomicReference<Connection> connectionRef,
                                                                AtomicBoolean proceed) {
        Label messageLabel = new Label(initialMessage);
        messageLabel.setWrapText(true);
        messageLabel.getStyleClass().add("alert-message-label");
        task.messageProperty().addListener((obs, oldVal, newVal) -> {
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
                title, content, 400, Region.USE_COMPUTED_SIZE, AppState.getWindow(), cancelType);
        Runnable cancelAction = () -> {
            task.cancel(true);
            closeQuietly(connectionRef.getAndSet(null));
            closeDialogQuietly(dialog);
        };
        Button cancelButton = dialog.getButton(cancelType);
        if (cancelButton != null) {
            cancelButton.setOnAction(event -> cancelAction.run());
        }
        if (dialog.getFrame() != null && dialog.getFrame().closeButton != null) {
            dialog.getFrame().closeButton.setOnAction(event -> cancelAction.run());
        }
        dialog.getStage().addEventHandler(WindowEvent.WINDOW_HIDDEN, event -> {
            if (!proceed.get()) {
                task.cancel(true);
                closeQuietly(connectionRef.getAndSet(null));
            }
        });
        return dialog;
    }

    private static void checkCancelled(AtomicBoolean cancelRequested, Task<?> task) {
        if (cancelRequested.get() || task.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Database SQL script export cancelled");
        }
    }

    private static void closeDialogQuietly(AlertUtil.ContentDialog dialog) {
        if (dialog != null && dialog.getStage() != null && dialog.getStage().isShowing()) {
            dialog.getStage().close();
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
}
