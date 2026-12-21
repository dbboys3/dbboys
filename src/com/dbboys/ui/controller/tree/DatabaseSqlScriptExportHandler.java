package com.dbboys.ui.controller.tree;

import com.dbboys.app.AppContext;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.app.AppState;
import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.Connect;
import com.dbboys.model.TreeData;
import com.dbboys.service.export.DatabaseSqlScriptExporter;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.ui.dialog.SqlExportManager;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.util.BrowsePathUtil;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.stage.FileChooser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedWriter;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 库/模式右键“导出SQL脚本”：导出一个包含 DDL 与 INSERT 数据的 UTF-8 .sql 文件（区别于 .dbb 目录包导出）。 */
public final class DatabaseSqlScriptExportHandler {
    private static final Logger log = LogManager.getLogger(DatabaseSqlScriptExportHandler.class);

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
        final boolean autoMask = bulkMaskChoice;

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
                                        || Thread.currentThread().isInterrupted());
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

    private static void checkCancelled(AtomicBoolean cancelRequested, Task<?> task) {
        if (cancelRequested.get() || task.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Database SQL script export cancelled");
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
