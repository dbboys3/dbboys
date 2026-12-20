package com.dbboys.ui.controller.tree;

import com.dbboys.app.AppContext;
import com.dbboys.app.AppErrorHandler;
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
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.SqlInsertWriter;
import com.dbboys.ui.dialog.AlertUtil;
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
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 表右键“导出为SQL脚本”：将单表前置 DDL、INSERT 数据与后置触发器 DDL 流式写入同一个 UTF-8 .sql 文件。 */
public final class TableDdlDataExportHandler {
    private static final Logger log = LogManager.getLogger(TableDdlDataExportHandler.class);

    private TableDdlDataExportHandler() {
    }

    public static void exportTableDdlAndData(TreeView<TreeData> treeView) {
        if (treeView == null) {
            return;
        }
        TreeItem<TreeData> tableItem = treeView.getSelectionModel().getSelectedItem();
        if (tableItem == null || !(tableItem.getValue() instanceof Table table)) {
            return;
        }
        CatalogNode database = TreeNavigator.getCurrentDatabase(tableItem);
        Connect metaConnect = TreeNavigator.getMetaConnect(tableItem);
        if (database == null || metaConnect == null) {
            AlertUtil.CustomAlert(
                    I18n.t("common.error", "错误"),
                    I18n.t("metadata.notice.database_not_found", "未找到当前数据库，数据库已被删除！")
            );
            return;
        }
        Connect connect = TreeObjectCrudHandler.buildObjectConnect(tableItem, false);

        List<ColumnsInfo> columns;
        try {
            columns = TreeViewUtil.tableService.getColumns(metaConnect, database, table.getName());
        } catch (Exception e) {
            AppErrorHandler.handle(e);
            return;
        }
        boolean containsLob = columns != null
                && columns.stream().anyMatch(TableDataTransferHandler::isLobColumnForSqlExport);
        if (containsLob && !AlertUtil.CustomAlertConfirm(
                I18n.t("common.hint", "提示"),
                I18n.t("metadata.export.confirm.lob_loss_sql",
                        "所选表包含大对象，导出为 SQL 时大对象会丢失，是否继续导出？"))) {
            return;
        }

        FileChooser chooser = new FileChooser();
        chooser.setTitle(I18n.t("metadata.menu.export_table_ddl_data", "导出为SQL脚本"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("SQL", "*.sql"));
        chooser.setInitialFileName(table.getName() + ".sql");
        chooser.setInitialDirectory(BrowsePathUtil.defaultDesktopDirectory());
        File file = chooser.showSaveDialog(AppState.getWindow());
        if (file == null) {
            return;
        }

        DataMaskConfig maskConfig = TableDataTransferHandler.promptDataMaskSettings(List.of(tableItem));
        if (maskConfig == null) {
            return;
        }

        String exportTable = SqlIdentifierUtil.qualifiedTable(connect, table.getTableOwner(), table.getName());
        String selectSql = "select * from " + exportTable;
        Set<String> lobNullColumns = TableDataTransferHandler.lobNullColumnNames(columns);

        AtomicBoolean cancelRequested = new AtomicBoolean(false);
        AtomicReference<Connection> activeConnection = new AtomicReference<>();
        Runnable cancelAction = () -> {
            cancelRequested.set(true);
            Connection conn = activeConnection.getAndSet(null);
            closeQuietly(conn);
        };

        File tempFile = new File(file.getAbsolutePath() + ".download");
        String ddlMessage = I18n.t("metadata.menu.ddl.loading.message", "正在导出DDL...");
        long totalRowsHint = table.getNrows();

        Task<Void> exportTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                boolean moved = false;
                try {
                    updateProgress(-1, 1);
                    updateMessage(ddlMessage);
                    checkCancelled(this, cancelRequested);
                    DdlRepository.TableDdlParts ddlParts =
                            TreeViewUtil.tableService.getTableDdlParts(metaConnect, database, table.getName());
                    checkCancelled(this, cancelRequested);

                    Connection conn = AppContext.get(ConnectionService.class)
                            .getConnectionWithSessionInit(new Connect(connect));
                    activeConnection.set(conn);
                    try (Connection tracked = conn;
                         BufferedWriter writer = Files.newBufferedWriter(tempFile.toPath(), StandardCharsets.UTF_8)) {
                        if (cancelRequested.get() || isCancelled()) {
                            throw new CancellationException("Table DDL and data export cancelled");
                        }
                        writeDdlSection(writer, ddlParts.preDataSql());
                        checkCancelled(this, cancelRequested);
                        updateProgress(-1, 1);
                        updateMessage(totalRowsHint > 0 ? "0/" + totalRowsHint : "0/?");
                        SqlInsertWriter.writeFromQuery(
                                tracked,
                                selectSql,
                                writer,
                                totalRowsHint,
                                (done, total) -> {
                                    if (total > 0) {
                                        updateProgress(done, total);
                                        updateMessage(done + "/" + total);
                                    } else {
                                        updateProgress(-1, 1);
                                        updateMessage(done + "/?");
                                    }
                                },
                                () -> cancelRequested.get() || isCancelled(),
                                exportTable,
                                null,
                                maskConfig,
                                lobNullColumns
                        );
                        writePostDdlSection(writer, ddlParts.postDataSql());
                        writer.flush();
                    } finally {
                        activeConnection.compareAndSet(conn, null);
                    }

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
                            table.getName(), file.getAbsolutePath(), e);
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
