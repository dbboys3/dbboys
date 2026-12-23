package com.dbboys.ui.controller.tree;
import com.dbboys.ui.dialog.SqlExportManager;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.DataMaskRule;
import com.dbboys.service.export.DataMaskRuleDetector;
import com.dbboys.service.export.DataMaskSpec;
import com.dbboys.service.export.DataMasker;
import com.dbboys.service.export.ExportPreferences;
import com.dbboys.service.export.ExportProgressFormat;
import com.dbboys.service.export.LobTypeSupport;
import com.dbboys.service.export.MaskColumnInfo;
import com.dbboys.service.export.MaskColumnCategory;
import com.dbboys.service.GeneratedColumnPolicy;
import com.dbboys.service.datagen.RandomDataGenerator;
import java.util.LinkedHashMap;

import com.dbboys.app.AppContext;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.app.AppState;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.*;
import com.dbboys.service.migration.MigrationConnections;
import com.dbboys.ui.treemodel.*;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.dialog.DataMaskSettingsDialog;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.util.ReadOnlyGuard;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.scene.control.TreeItem;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import java.io.File;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;


public class TableDataTransferHandler {
    private static final Logger log = LogManager.getLogger(TableDataTransferHandler.class);

    public enum ExportFormat {CSV, JSON, SQL, XLSX}

    static final class TableDataExportRequest {
        private final String tableName;
        private final String databaseName;
        private final Connect connect;
        private final File file;
        private final String sql;
        private final long totalRowsHint;
        private final String sqlInsertTableName;
        private final String sqlInsertColumnsSql;
        private final DataMaskConfig maskConfig;
        /** true 时后台 worker 在导出该表前按采样数据特征自动识别脱敏规则（忽略 maskConfig） */
        private final boolean autoMask;
        /** 非 null 时 SQL 导出的 LOB 列在 values 对应位置写 NULL */
        private final Set<String> lobNullColumnNames;

        TableDataExportRequest(String tableName,
                               String databaseName,
                               Connect connect,
                               File file,
                               String sql,
                               long totalRowsHint) {
            this(tableName, databaseName, connect, file, sql, totalRowsHint, tableName);
        }

        TableDataExportRequest(String tableName,
                               String databaseName,
                               Connect connect,
                               File file,
                               String sql,
                               long totalRowsHint,
                               boolean autoMask) {
            this(tableName, databaseName, connect, file, sql, totalRowsHint, tableName, null, null, autoMask);
        }

        TableDataExportRequest(String tableName,
                               String databaseName,
                               Connect connect,
                               File file,
                               String sql,
                               long totalRowsHint,
                               String sqlInsertTableName) {
            this(tableName, databaseName, connect, file, sql, totalRowsHint, sqlInsertTableName, null);
        }

        TableDataExportRequest(String tableName,
                               String databaseName,
                               Connect connect,
                               File file,
                               String sql,
                               long totalRowsHint,
                               String sqlInsertTableName,
                               String sqlInsertColumnsSql) {
            this(tableName, databaseName, connect, file, sql, totalRowsHint, sqlInsertTableName, sqlInsertColumnsSql, null);
        }

        TableDataExportRequest(String tableName,
                               String databaseName,
                               Connect connect,
                               File file,
                               String sql,
                               long totalRowsHint,
                               String sqlInsertTableName,
                               String sqlInsertColumnsSql,
                               DataMaskConfig maskConfig) {
            this(tableName, databaseName, connect, file, sql, totalRowsHint, sqlInsertTableName, sqlInsertColumnsSql, maskConfig, false);
        }

        TableDataExportRequest(String tableName,
                               String databaseName,
                               Connect connect,
                               File file,
                               String sql,
                               long totalRowsHint,
                               String sqlInsertTableName,
                               String sqlInsertColumnsSql,
                               DataMaskConfig maskConfig,
                               boolean autoMask) {
            this(tableName, databaseName, connect, file, sql, totalRowsHint, sqlInsertTableName,
                    sqlInsertColumnsSql, maskConfig, autoMask, null);
        }

        TableDataExportRequest(String tableName,
                               String databaseName,
                               Connect connect,
                               File file,
                               String sql,
                               long totalRowsHint,
                               String sqlInsertTableName,
                               String sqlInsertColumnsSql,
                               DataMaskConfig maskConfig,
                               boolean autoMask,
                               Set<String> lobNullColumnNames) {
            this.tableName = tableName;
            this.databaseName = databaseName;
            this.connect = connect;
            this.file = file;
            this.sql = sql;
            this.totalRowsHint = totalRowsHint;
            this.sqlInsertTableName = sqlInsertTableName;
            this.sqlInsertColumnsSql = sqlInsertColumnsSql;
            this.maskConfig = maskConfig;
            this.autoMask = autoMask;
            this.lobNullColumnNames = lobNullColumnNames;
        }
    }

    static final class DatabaseExportRuntime {
        private final AtomicBoolean cancelRequested = new AtomicBoolean(false);
        private final AtomicReference<ExecutorService> executorRef = new AtomicReference<>();
        private final Set<Connection> activeConnections = ConcurrentHashMap.newKeySet();

        void cancel() {
            cancelRequested.set(true);
            ExecutorService executor = executorRef.getAndSet(null);
            if (executor != null) {
                executor.shutdownNow();
            }
            for (Connection connection : activeConnections) {
                closeConnectionQuietly(connection);
            }
        }
    }

    public static void exportTableData(List<TreeItem<TreeData>> selectedItems, ExportFormat format) {
        if (selectedItems == null || selectedItems.isEmpty()) {
            return;
        }
        List<TreeItem<TreeData>> tableItems = new ArrayList<>();
        for (TreeItem<TreeData> item : selectedItems) {
            if (item != null && item.getValue() instanceof Table) {
                tableItems.add(item);
            }
        }
        if (tableItems.isEmpty()) {
            return;
        }
        if (format == ExportFormat.SQL) {
            startSqlExportLobCheck(tableItems);
            return;
        }
        continueExportTableData(tableItems, format, new IdentityHashMap<>());
    }

    /** SQL 导出的 LOB 检查放到后台线程并显示进度，避免 Oracle 等列元数据查询较慢时卡住界面。 */
    private static void startSqlExportLobCheck(List<TreeItem<TreeData>> tableItems) {
        String checkingMessage = ExportPreferences.isExportSqlCheckLob()
                ? I18n.t("metadata.export.lob_check.checking", "正在检查是否包含大对象...")
                : I18n.t("metadata.export.columns_loading", "正在读取导出列信息...");
        Map<TreeItem<TreeData>, List<ColumnsInfo>> sqlColumnsByTable = new IdentityHashMap<>();
        Task<Boolean> checkTask = new Task<>() {
            @Override
            protected Boolean call() throws Exception {
                updateMessage(checkingMessage);
                return collectSqlExportColumns(tableItems, sqlColumnsByTable,
                        () -> isCancelled() || Thread.currentThread().isInterrupted(),
                        (done, total) -> {
                            updateMessage(checkingMessage + " (" + done + "/" + total + ")");
                            updateProgress(done, Math.max(1, total));
                        });
            }
        };
        SqlExportLobCheckSupport.run(
                I18n.t("metadata.export.title", "导出表数据"),
                checkingMessage,
                checkTask,
                task -> {
                    Boolean containsLob = task.getValue();
                    if (ExportPreferences.isExportSqlCheckLob()) {
                        if (containsLob != null && containsLob
                                && !AlertUtil.CustomAlertConfirm(
                                        I18n.t("common.hint", "提示"),
                                        I18n.t("metadata.export.confirm.lob_loss_sql",
                                                "当前导出的部分表包含大对象，为保证导出SQL的通用性，大对象数据列将会被置空，是否需要继续导出为SQL脚本？"))) {
                            return;
                        }
                    } else if (!AlertUtil.CustomAlertConfirm(
                            I18n.t("common.hint", "提示"),
                            I18n.t("export.confirm.lob_null_compat",
                                    "为保证SQL语句的兼容性，如果导出表格里含有大对象数据，将会置空，是否继续？"))) {
                        return;
                    }
                    continueExportTableData(tableItems, ExportFormat.SQL, sqlColumnsByTable);
                },
                null, null);
    }

    private static void continueExportTableData(List<TreeItem<TreeData>> tableItems,
                                                ExportFormat format,
                                                Map<TreeItem<TreeData>, List<ColumnsInfo>> sqlColumnsByTable) {
        if (tableItems.size() == 1) {
            TreeItem<TreeData> tableItem = tableItems.get(0);
            Table table = (Table) tableItem.getValue();
            Connect connect = TreeObjectCrudHandler.buildObjectConnect(tableItem,false);

            FileChooser chooser = new FileChooser();
            File desktopDir = new File(System.getProperty("user.home") + File.separator + "Desktop");
            if (desktopDir.exists()) chooser.setInitialDirectory(desktopDir);
            chooser.setTitle(I18n.t("metadata.export.title", "导出表数据"));
            String baseName = table.getName();
            switch (format) {
                case CSV -> {
                    chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV", "*.csv"));
                    chooser.setInitialFileName(baseName + ".csv");
                }
                case JSON -> {
                    chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JSON", "*.json"));
                    chooser.setInitialFileName(baseName + ".json");
                }
                case SQL -> {
                    chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("SQL", "*.sql"));
                    chooser.setInitialFileName(baseName + ".sql");
                }
                case XLSX -> {
                    chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Excel", "*.xlsx"));
                    chooser.setInitialFileName(baseName + ".xlsx");
                }
            }
            chooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
            File file = chooser.showSaveDialog(AppState.getWindow());
            if (file == null) return;
            DataMaskConfig maskConfig = promptDataMaskSettings(tableItems);
            if (maskConfig == null) return;
            if (file.exists()) {
                file.delete();
            }

            String exportTable = SqlIdentifierUtil.qualifiedTable(
                    connect, table.getTableOwner(), table.getName());
            String sqlInsertTable = SqlIdentifierUtil.sqlInsertTableName(connect.getDbtype(), exportTable);
            SqlTableExportShape exportShape = sqlTableExportShape(
                    connect, exportTable, sqlColumnsByTable.get(tableItem));
            Set<String> lobNullColumns = format == ExportFormat.SQL
                    ? lobNullColumnNames(sqlColumnsByTable.get(tableItem))
                    : null;
            SqlExportManager.addSqlExportTask(
                    connect,
                    exportShape.selectSql(),
                    file,
                    format.name().toLowerCase(),
                    true,
                    table.getNrows(),
                    sqlInsertTable,
                    exportShape.insertColumnsSql(),
                    maskConfig,
                    null,
                    lobNullColumns
            );
            return;
        }

        // 多表导出：选择目录，按表名各生成一个文件和任务
        DirectoryChooser dirChooser = new DirectoryChooser();
        dirChooser.setTitle(I18n.t("metadata.export.dir.title", "选择导出目录"));
        dirChooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
        File dir = dirChooser.showDialog(AppState.getWindow());
        if (dir == null) {
            return;
        }

        String extension = switch (format) {
            case CSV -> ".csv";
            case JSON -> ".json";
            case SQL -> ".sql";
            case XLSX -> ".xlsx";
        };

        Boolean bulkMaskChoice = promptBulkAutoMaskChoice();
        if (bulkMaskChoice == null) return;
        boolean autoMask = bulkMaskChoice;
        DataMaskConfig maskConfig = DataMaskConfig.none();

        List<TableDataExportRequest> exportRequests = new ArrayList<>();
        for (TreeItem<TreeData> tableItem : tableItems) {
            Table table = (Table) tableItem.getValue();
            Connect connect = TreeObjectCrudHandler.buildObjectConnect(tableItem,false);
            if (connect == null) {
                continue;
            }
            String databaseName = connect == null ? "" : connect.getEffectiveCatalog();
            File file = new File(dir, table.getName() + extension);
            String exportTable = SqlIdentifierUtil.qualifiedTable(
                    connect, table.getTableOwner(), table.getName());
            String sqlInsertTable = SqlIdentifierUtil.sqlInsertTableName(connect.getDbtype(), exportTable);
            SqlTableExportShape exportShape = sqlTableExportShape(
                    connect, exportTable, sqlColumnsByTable.get(tableItem));
            Set<String> lobNullColumns = format == ExportFormat.SQL
                    ? lobNullColumnNames(sqlColumnsByTable.get(tableItem))
                    : null;
            exportRequests.add(new TableDataExportRequest(
                    table.getName(),
                    databaseName,
                    new Connect(connect),
                    file,
                    exportShape.selectSql(),
                    table.getNrows(),
                    sqlInsertTable,
                    exportShape.insertColumnsSql(),
                    maskConfig,
                    autoMask,
                    lobNullColumns
            ));
        }
        if (exportRequests.isEmpty()) {
            return;
        }

        DatabaseExportRuntime runtime = new DatabaseExportRuntime();
        int totalTables = exportRequests.size();
        String formatLabel = format.name();
        long hintSum = 0L;
        boolean allHintsKnown = !exportRequests.isEmpty();
        for (TableDataExportRequest request : exportRequests) {
            if (request.totalRowsHint > 0) {
                hintSum += request.totalRowsHint;
            } else {
                allHintsKnown = false;
                break;
            }
        }
        final long totalRowsHintSum = allHintsKnown ? hintSum : -1L;
        Task<Void> exportTask = new Task<>() {
            private double lastFraction = 0d;
            private final long[] lastDoneRows = {0L};

            private void reportLive(long completedTables, long doneRows, boolean force) {
                lastDoneRows[0] = doneRows;
                double fraction = totalRowsHintSum > 0
                        ? Math.min(0.99, doneRows / (double) totalRowsHintSum)
                        : (totalTables > 0 ? Math.min(0.99, (double) completedTables / totalTables) : 0d);
                if (fraction > lastFraction || force) {
                    lastFraction = Math.max(lastFraction, fraction);
                    updateProgress(lastFraction, 1d);
                }
                updateMessage(ExportProgressFormat.parallelData(completedTables, totalTables, doneRows));
            }

            @Override
            protected Void call() throws Exception {
                updateProgress(0, 1d);
                updateMessage(ExportProgressFormat.parallelData(0, totalTables, 0));
                try {
                    List<String> failures = exportTableDataFilesParallel(
                            exportRequests,
                            format,
                            completed -> { },
                            () -> isDatabaseExportCancelled(this, runtime),
                            runtime,
                            "Table data export cancelled",
                            "Selected table",
                            (completedTables, doneRows) -> reportLive(completedTables, doneRows, false)
                    );
                    if (!failures.isEmpty()) {
                        throw new Exception(buildSelectedTableExportFailureMessage(failures));
                    }
                    Platform.runLater(() -> NotificationUtil.showMainNotification(
                            I18n.t("metadata.export.multi.notice.completed", "已导出 %d 张表数据到：%s")
                                    .formatted(totalTables, dir.getAbsolutePath())
                    ));
                    updateProgress(1, 1);
                    updateMessage(ExportProgressFormat.parallelData(totalTables, totalTables, lastDoneRows[0]));
                    return null;
                } catch (CancellationException e) {
                    runtime.cancel();
                    throw e;
                } catch (Exception e) {
                    runtime.cancel();
                    throw e;
                }
            }
        };
        String taskDisplayName = I18n.t("export.progress.title.tables", "%d 张表 (%s)")
                .formatted(totalTables, formatLabel);
        File taskPlaceholder = new File(
                dir,
                ".dbboys-multi-export-" + format.name().toLowerCase(Locale.ROOT) + "-" + System.nanoTime() + ".task"
        );
        SqlExportManager.addCustomExportTask(taskDisplayName, taskPlaceholder, true, exportTask, runtime::cancel);
    }

    static List<String> exportTableDataFilesParallel(List<TableDataExportRequest> exportRequests,
                                                     ExportFormat format,
                                                     java.util.function.IntConsumer progressUpdater,
                                                     java.util.function.BooleanSupplier cancelChecker,
                                                     DatabaseExportRuntime runtime,
                                                     String cancelMessage,
                                                     String logPrefix) throws Exception {
        return exportTableDataFilesParallel(exportRequests, format, progressUpdater, cancelChecker,
                runtime, cancelMessage, logPrefix, null);
    }

    static List<String> exportTableDataFilesParallel(List<TableDataExportRequest> exportRequests,
                                                     ExportFormat format,
                                                     java.util.function.IntConsumer progressUpdater,
                                                     java.util.function.BooleanSupplier cancelChecker,
                                                     DatabaseExportRuntime runtime,
                                                     String cancelMessage,
                                                     String logPrefix,
                                                     java.util.function.BiConsumer<Long, Long> liveProgress) throws Exception {
        List<TableDataExportRequest> validRequests = new ArrayList<>();
        if (exportRequests != null) {
            for (TableDataExportRequest request : exportRequests) {
                if (request != null
                        && request.connect != null
                        && request.tableName != null
                        && !request.tableName.isBlank()
                        && request.file != null
                        && request.sql != null
                        && !request.sql.isBlank()) {
                    validRequests.add(request);
                }
            }
        }
        if (validRequests.isEmpty()) {
            if (progressUpdater != null) {
                progressUpdater.accept(0);
            }
            return List.of();
        }

        int maxConcurrency = Math.min(8, validRequests.size());
        ExecutorService executor = Executors.newFixedThreadPool(maxConcurrency, r -> {
            Thread thread = new Thread(r);
            thread.setDaemon(true);
            thread.setName("dbboys-table-export-" + thread.getId());
            return thread;
        });
        runtime.executorRef.set(executor);
        ConcurrentLinkedQueue<TableDataExportRequest> requestQueue = new ConcurrentLinkedQueue<>(validRequests);
        AtomicInteger completedTables = new AtomicInteger(0);
        java.util.concurrent.atomic.AtomicLong totalRowsWritten = new java.util.concurrent.atomic.AtomicLong(0L);
        java.util.concurrent.atomic.AtomicLong lastLiveNotifyMs =
                new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
        try {
            List<Future<List<String>>> futures = new ArrayList<>();
            for (int workerIndex = 0; workerIndex < maxConcurrency; workerIndex++) {
                final int workerNo = workerIndex + 1;
                futures.add(executor.submit(() -> {
                    List<String> workerFailures = new ArrayList<>();
                    java.util.Map<String, Connection> connectionCache = new java.util.HashMap<>();
                    try {
                        while (true) {
                            if (cancelChecker != null && cancelChecker.getAsBoolean()) {
                                throw new CancellationException(cancelMessage);
                            }
                            TableDataExportRequest request = requestQueue.poll();
                            if (request == null) {
                                break;
                            }

                            deleteFileQuietly(request.file);
                            try {
                                Connection conn = getOrCreateExportConnection(request.connect, connectionCache, runtime);
                                DataMaskConfig effectiveMaskConfig = request.autoMask
                                        ? buildAutoMaskConfig(conn, request.sql, cancelChecker)
                                        : request.maskConfig;
                                java.util.function.BiConsumer<Long, Long> rowProgress = null;
                                if (liveProgress != null) {
                                    final long[] tableRows = {0L};
                                    rowProgress = (done, total) -> {
                                        long current = done == null ? 0L : done;
                                        long delta = current - tableRows[0];
                                        tableRows[0] = current;
                                        long accumulated = totalRowsWritten.addAndGet(delta);
                                        long now = System.currentTimeMillis();
                                        long prev = lastLiveNotifyMs.get();
                                        if (now - prev >= 200 && lastLiveNotifyMs.compareAndSet(prev, now)) {
                                            liveProgress.accept((long) completedTables.get(), accumulated);
                                        }
                                    };
                                }
                                boolean exported = SqlExportManager.exportSqlToFile(
                                        conn,
                                        request.sql,
                                        request.file,
                                        format.name().toLowerCase(Locale.ROOT),
                                        request.totalRowsHint,
                                        rowProgress,
                                        cancelChecker,
                                        request.sqlInsertTableName,
                                        request.sqlInsertColumnsSql,
                                        effectiveMaskConfig,
                                        request.lobNullColumnNames
                                );
                                if (!exported) {
                                    deleteFileQuietly(request.file);
                                }
                            } catch (CancellationException e) {
                                deleteFileQuietly(request.file);
                                throw e;
                            } catch (Exception e) {
                                if (cancelChecker != null && cancelChecker.getAsBoolean()) {
                                    deleteFileQuietly(request.file);
                                    throw new CancellationException(cancelMessage);
                                }
                                deleteFileQuietly(request.file);
                                String message = e.getMessage();
                                log.error(
                                        "{} export failed. database={}, table={}, format={}, worker={}, thread={}",
                                        logPrefix,
                                        request.databaseName,
                                        request.tableName,
                                        format,
                                        workerNo,
                                        Thread.currentThread().getName(),
                                        e
                                );
                                workerFailures.add(request.tableName + ": " + (message == null || message.isBlank() ? e.toString() : message));
                            } finally {
                                int completed = completedTables.incrementAndGet();
                                if (progressUpdater != null) {
                                    progressUpdater.accept(completed);
                                }
                                if (liveProgress != null) {
                                    liveProgress.accept((long) completed, totalRowsWritten.get());
                                }
                            }
                        }
                        return workerFailures;
                    } finally {
                        closeExportConnections(connectionCache, runtime);
                    }
                }));
            }

            List<String> failures = new ArrayList<>();
            for (Future<List<String>> future : futures) {
                try {
                    List<String> workerFailures = future.get();
                    if (workerFailures != null && !workerFailures.isEmpty()) {
                        failures.addAll(workerFailures);
                    }
                } catch (Exception e) {
                    log.error("Exception caught and handled by fallback (no rethrow)", e);
                    Throwable cause = e.getCause();
                    if (cause instanceof CancellationException cancellationException) {
                        throw cancellationException;
                    }
                    if (e instanceof CancellationException cancellationException) {
                        throw cancellationException;
                    }
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                        throw new CancellationException(cancelMessage);
                    }
                    String message = cause == null ? e.getMessage() : cause.getMessage();
                    failures.add(message == null || message.isBlank() ? e.toString() : message);
                }
            }
            return failures;
        } finally {
            runtime.executorRef.compareAndSet(executor, null);
            executor.shutdownNow();
        }
    }

    private static Connection getOrCreateExportConnection(Connect connect,
                                                          java.util.Map<String, Connection> connectionCache,
                                                          DatabaseExportRuntime runtime) throws Exception {
        String cacheKey = buildExportConnectionCacheKey(connect);
        Connection cached = connectionCache.get(cacheKey);
        if (cached != null && !cached.isClosed()) {
            return cached;
        }
        Connect workerConnect = new Connect(connect);
        Connection created = MigrationConnections.create(workerConnect);
        connectionCache.put(cacheKey, created);
        runtime.activeConnections.add(created);
        return created;
    }

    private static void closeExportConnections(java.util.Map<String, Connection> connectionCache,
                                               DatabaseExportRuntime runtime) {
        if (connectionCache == null || connectionCache.isEmpty()) {
            return;
        }
        for (Connection connection : connectionCache.values()) {
            runtime.activeConnections.remove(connection);
            closeConnectionQuietly(connection);
        }
        connectionCache.clear();
    }

    private static String buildExportConnectionCacheKey(Connect connect) {
        if (connect == null) {
            return "";
        }
        return String.join("|",
                normalizeExportConnectionToken(connect.getDbtype()),
                normalizeExportConnectionToken(connect.getIp()),
                normalizeExportConnectionToken(connect.getPort()),
                normalizeExportConnectionToken(connect.getCatalog()),
                normalizeExportConnectionToken(connect.getSessionCatalog()),
                normalizeExportConnectionToken(connect.getUsername()),
                normalizeExportConnectionToken(connect.getPassword()),
                normalizeExportConnectionToken(connect.getDriver()),
                normalizeExportConnectionToken(connect.getProps()));
    }

    private static String normalizeExportConnectionToken(String value) {
        return value == null ? "" : value.trim();
    }

    private static String buildSelectedTableExportFailureMessage(List<String> failures) {
        int limit = Math.min(failures.size(), 10);
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                builder.append("; ");
            }
            builder.append(failures.get(i));
        }
        if (failures.size() > limit) {
            builder.append(" ...");
        }
        return I18n.t("metadata.export.multi.failure.summary", "共有 %d 张表导出失败：%s")
                .formatted(failures.size(), builder);
    }

    static boolean isDatabaseExportCancelled(Task<?> task, DatabaseExportRuntime runtime) {
        return (task != null && task.isCancelled())
                || Thread.currentThread().isInterrupted()
                || (runtime != null && runtime.cancelRequested.get());
    }

    static void deleteFileQuietly(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }

    private static void closeConnectionQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
    }

    /**
     * 导出数据前询问是否脱敏。
     *
     * @return TRUE=按首选项默认规则脱敏，FALSE=不脱敏，null=取消导出
     */
    static Boolean promptBulkAutoMaskChoice() {
        if (!ExportPreferences.isExportDataPromptMask()) {
            return Boolean.FALSE;
        }
        String message = I18n.t("export.mask.bulk_prompt.message",
                "您的首选项设置里默认数据导出询问是否脱敏，当前导出数据是否需要脱敏？如需脱敏，将默认按照您首选项里的设置规则脱敏。");
        javafx.scene.control.Label label = new javafx.scene.control.Label(message);
        label.setWrapText(true);
        label.getStyleClass().add("alert-message-label");
        javafx.scene.control.ButtonType rawButton = new javafx.scene.control.ButtonType(
                I18n.t("export.mask.bulk_prompt.none", "不脱敏"), javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        javafx.scene.control.ButtonType maskButton = new javafx.scene.control.ButtonType(
                I18n.t("export.mask.bulk_prompt.auto", "脱敏"), javafx.scene.control.ButtonBar.ButtonData.OTHER);
        javafx.scene.control.ButtonType cancelButton = new javafx.scene.control.ButtonType(
                I18n.t("common.cancel", "取消"), javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
        javafx.scene.control.ButtonType result = AlertUtil.createContentDialog(
                I18n.t("export.mask.bulk_prompt.title", "数据脱敏"),
                label,
                400,
                javafx.scene.layout.Region.USE_COMPUTED_SIZE,
                AppState.getWindow(),
                rawButton, maskButton, cancelButton).showAndWait();
        if (result == maskButton) return Boolean.TRUE;
        if (result == rawButton) return Boolean.FALSE;
        return null;
    }

    /** 在后台导出 worker 线程内执行：按首选项默认脱敏规则配置生成各列规则，字符规则为自动识别时采样最多 200 行识别。 */
    static DataMaskConfig buildAutoMaskConfig(Connection conn,
                                              String sql,
                                              java.util.function.BooleanSupplier cancelChecker) throws Exception {
        String stringRuleValue = ExportPreferences.configuredStringRuleValue();
        boolean stringAuto = ExportPreferences.STRING_AUTO_RULE.equals(stringRuleValue);
        DataMaskRule numericRule = ExportPreferences.configuredNumericRule();
        DataMaskRule temporalRule = ExportPreferences.configuredTemporalRule();
        DataMaskRule lobRule = ExportPreferences.configuredLobRule();

        Map<String, List<String>> samples = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, MaskColumnCategory> categories = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setMaxRows(200);
            try {
                ps.setFetchSize(200);
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                int columnCount = meta.getColumnCount();
                boolean[] sampleColumn = new boolean[columnCount + 1];
                for (int i = 1; i <= columnCount; i++) {
                    String label = meta.getColumnLabel(i);
                    if (label == null || label.isBlank()) continue;
                    MaskColumnCategory category = DataMasker.columnCategory(meta, i);
                    if (DataMasker.isLargeObjectColumn(meta, i)) {
                        category = MaskColumnCategory.LOB;
                    }
                    categories.put(label, category);
                    sampleColumn[i] = (category == MaskColumnCategory.STRING && stringAuto)
                            || category == MaskColumnCategory.OTHER;
                }
                while (rs.next()) {
                    if (cancelChecker != null && cancelChecker.getAsBoolean()) {
                        throw new CancellationException("auto mask sampling cancelled");
                    }
                    for (int i = 1; i <= columnCount; i++) {
                        if (!sampleColumn[i]) continue;
                        String label = meta.getColumnLabel(i);
                        if (label == null || label.isBlank()) continue;
                        List<String> colSamples = samples.computeIfAbsent(label, k -> new ArrayList<>());
                        if (colSamples.size() >= 200) continue;
                        String value = rs.getString(i);
                        if (value != null && !value.isBlank()) {
                            colSamples.add(value);
                        }
                    }
                }
            }
        }
        Map<String, DataMaskRule> rulesByColumn = new LinkedHashMap<>();
        for (Map.Entry<String, MaskColumnCategory> entry : categories.entrySet()) {
            DataMaskRule selected = ExportPreferences.selectAutoMaskRule(
                    entry.getValue(), stringRuleValue, numericRule, temporalRule, lobRule, samples.get(entry.getKey()));
            rulesByColumn.put(entry.getKey(), selected);
        }
        return ExportPreferences.toMaskConfig(rulesByColumn);
    }

    static DataMaskConfig promptDataMaskSettings(List<TreeItem<TreeData>> tableItems) {
        if (!ExportPreferences.isExportDataPromptMask()) {
            return DataMaskConfig.none();
        }
        Boolean choice = promptBulkAutoMaskChoice();
        if (choice == null) {
            return null;
        }
        if (!choice) {
            return DataMaskConfig.none();
        }
        List<MaskColumnInfo> columns;
        Map<String, List<String>> samples;
        try {
            columns = loadExportMaskColumns(tableItems);
            samples = loadExportSampleValues(tableItems);
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            String detail = e.getMessage() == null || e.getMessage().isBlank() ? e.toString() : e.getMessage();
            AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                    I18n.t("export.mask.load_columns_failed", "获取导出列信息失败：%s").formatted(detail));
            return null;
        }
        if (columns.isEmpty()) {
            AlertUtil.CustomAlert(I18n.t("export.mask.settings.title", "脱敏设置"),
                    I18n.t("export.mask.no_columns", "未获取到可配置的导出列信息"));
            return null;
        }
        return DataMaskSettingsDialog.showDialog(columns, samples);
    }

    private static Map<String, List<String>> loadExportSampleValues(List<TreeItem<TreeData>> tableItems) {
        Map<String, List<String>> samples = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (TreeItem<TreeData> item : tableItems) {
            if (item == null || !(item.getValue() instanceof Table table)) {
                continue;
            }
            CatalogNode database = TreeNavigator.getCurrentDatabase(item);
            Connect metaConnect = TreeNavigator.getMetaConnect(item);
            Connect connect = TreeObjectCrudHandler.buildObjectConnect(item, false);
            if (database == null || metaConnect == null || connect == null) {
                continue;
            }
            String exportTable = SqlIdentifierUtil.qualifiedTable(
                    connect, table.getTableOwner(), table.getName());
            try {
                List<ColumnsInfo> columns = TreeViewUtil.tableService.getColumnsDedicated(metaConnect, database, table.getName());
                if (columns == null || columns.isEmpty()) {
                    continue;
                }
                List<String> selectParts = new ArrayList<>();
                for (ColumnsInfo column : columns) {
                    if (column != null && !isLobColumnForSqlExport(column)
                            && column.getColName() != null && !column.getColName().isBlank()) {
                        selectParts.add(SqlIdentifierUtil.quoteIdentifier(connect, column.getColName()));
                    }
                }
                if (selectParts.isEmpty()) {
                    continue;
                }
                String sampleSql = "select " + String.join(", ", selectParts) + " from " + exportTable;
                try (Connection conn = MigrationConnections.create(connect);
                     PreparedStatement ps = conn.prepareStatement(sampleSql)) {
                    ps.setMaxRows(200);
                    try {
                        ps.setFetchSize(200);
                    } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                    try (ResultSet rs = ps.executeQuery()) {
                        ResultSetMetaData meta = rs.getMetaData();
                        int columnCount = meta.getColumnCount();
                        while (rs.next()) {
                            for (int i = 1; i <= columnCount; i++) {
                                String label = meta.getColumnLabel(i);
                                if (label == null || label.isBlank()) {
                                    continue;
                                }
                                List<String> colSamples = samples.computeIfAbsent(label, k -> new ArrayList<>());
                                if (colSamples.size() >= 200) {
                                    continue;
                                }
                                String value = rs.getString(i);
                                if (value != null && !value.isBlank()) {
                                    colSamples.add(value);
                                }
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("Failed to sample table data for mask auto-detect, table={}: {}", table.getName(), e.getMessage());
            }
        }
        return samples;
    }

    private static List<MaskColumnInfo> loadExportMaskColumns(List<TreeItem<TreeData>> tableItems) throws Exception {
        Map<String, MaskColumnInfo> columnsByName = new LinkedHashMap<>();
        for (TreeItem<TreeData> item : tableItems) {
            if (item == null || !(item.getValue() instanceof Table table)) {
                continue;
            }
            CatalogNode database = TreeNavigator.getCurrentDatabase(item);
            Connect metaConnect = TreeNavigator.getMetaConnect(item);
            if (database == null || metaConnect == null) {
                continue;
            }
            List<ColumnsInfo> columns = TreeViewUtil.tableService.getColumnsDedicated(metaConnect, database, table.getName());
            if (columns == null) {
                continue;
            }
            for (ColumnsInfo column : columns) {
                if (column == null || column.getColName() == null || column.getColName().isBlank()) {
                    continue;
                }
                boolean lob = isLobTypeForSqlExport(column.getColType());
                MaskColumnCategory category = DataMasker.columnCategory(column.getColType());
                MaskColumnInfo info = new MaskColumnInfo(
                        column.getColName(), lob, category, RandomDataGenerator.formatColumnType(column));
                columnsByName.merge(column.getColName(), info, MaskColumnInfo::mergeWith);
            }
        }
        List<MaskColumnInfo> result = new ArrayList<>();
        for (Map.Entry<String, MaskColumnInfo> entry : columnsByName.entrySet()) {
            result.add(entry.getValue());
        }
        return result;
    }

    static Set<String> lobNullColumnNames(List<ColumnsInfo> columns) {
        Set<String> names = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (columns != null) {
            for (ColumnsInfo column : columns) {
                if (isLobColumnForSqlExport(column)
                        && column.getColName() != null && !column.getColName().isBlank()) {
                    names.add(column.getColName().trim());
                }
            }
        }
        return names;
    }

    record SqlTableExportShape(String selectSql, String insertColumnsSql) {
    }

    /** 包含生成列的表改用显式列清单；普通表保持原有 select * 和无列名 INSERT。 */
    static SqlTableExportShape sqlTableExportShape(Connect connect,
                                                   String exportTable,
                                                   List<ColumnsInfo> columns) {
        List<String> insertColumns = GeneratedColumnPolicy.insertColumnsIfGenerated(columns);
        if (insertColumns == null) {
            return new SqlTableExportShape("select * from " + exportTable, null);
        }
        String quotedColumns = GeneratedColumnPolicy.quoteColumnList(connect, insertColumns);
        return new SqlTableExportShape(
                "select " + quotedColumns + " from " + exportTable,
                quotedColumns);
    }

    /** 同一会话（连接 + 库/模式）的一组表，批量一次查询列元数据。 */
    private record LobCheckSession(Connect connect, CatalogNode database, List<TreeItem<TreeData>> items) {
    }

    private static boolean collectSqlExportColumns(
            List<TreeItem<TreeData>> tableItems,
            Map<TreeItem<TreeData>, List<ColumnsInfo>> columnsByTable,
            java.util.function.BooleanSupplier cancelChecker,
            java.util.function.BiConsumer<Integer, Integer> progressUpdater) throws Exception {
        Map<String, LobCheckSession> sessions = new LinkedHashMap<>();
        for (TreeItem<TreeData> tableItem : tableItems) {
            if (tableItem == null || !(tableItem.getValue() instanceof Table)) {
                continue;
            }
            CatalogNode database = TreeNavigator.getCurrentDatabase(tableItem);
            Connect connect = TreeNavigator.getMetaConnect(tableItem);
            if (database == null || connect == null) {
                continue;
            }
            String key = TableDdlDataExportHandler.connectionKey(connect) + "\n" + database.getName();
            sessions.computeIfAbsent(key, k -> new LobCheckSession(connect, database, new ArrayList<>()))
                    .items().add(tableItem);
        }
        boolean containsLob = false;
        int total = tableItems.size();
        int processed = 0;
        for (LobCheckSession session : sessions.values()) {
            if (cancelChecker.getAsBoolean()) {
                throw new CancellationException("LOB check cancelled");
            }
            List<String> tableNames = new ArrayList<>(session.items().size());
            for (TreeItem<TreeData> item : session.items()) {
                tableNames.add(((Table) item.getValue()).getName());
            }
            Map<String, List<ColumnsInfo>> columnsByName = TreeViewUtil.tableService
                    .getColumnsForLobCheck(session.connect(), session.database(), tableNames);
            for (TreeItem<TreeData> item : session.items()) {
                List<ColumnsInfo> columns = columnsByName.get(((Table) item.getValue()).getName());
                columnsByTable.put(item, columns);
                if (columns != null && columns.stream().anyMatch(TableDataTransferHandler::isLobColumnForSqlExport)) {
                    containsLob = true;
                }
            }
            processed += session.items().size();
            progressUpdater.accept(processed, total);
        }
        return containsLob;
    }

    static boolean isLobColumnForSqlExport(ColumnsInfo column) {
        if (column == null) {
            return false;
        }
        String columnType = column.getColType();
        if (isLobTypeForSqlExport(columnType)) {
            return true;
        }
        String normalized = normalizeColumnType(columnType);
        return column.getColLength() < 0
                && (normalized.equals("varchar")
                    || normalized.equals("nvarchar")
                    || normalized.equals("varbinary"));
    }

    static boolean isLobTypeForSqlExport(String columnType) {
        return LobTypeSupport.isLargeObject(columnType);
    }

    private static String normalizeColumnType(String columnType) {
        if (columnType == null) {
            return "";
        }
        String normalized = columnType.trim().toLowerCase(Locale.ROOT);
        int parenIndex = normalized.indexOf('(');
        if (parenIndex >= 0) {
            normalized = normalized.substring(0, parenIndex);
        }
        return normalized.replaceAll("\\s+", " ").trim();
    }

    public static void importTableData(TreeItem<TreeData> selectedItem) {
        if (selectedItem == null || !(selectedItem.getValue() instanceof Table table)) {
            return;
        }
        if (ReadOnlyGuard.showBlockedAlertIfReadOnly(TreeNavigator.getMetaConnect(selectedItem))) {
            return;
        }

        CatalogNode database = TreeNavigator.getCurrentDatabase(selectedItem);
        if (database == null) {
            AlertUtil.CustomAlert(
                    I18n.t("common.error", "错误"),
                    I18n.t("metadata.notice.database_not_found", "未找到当前数据库，数据库已被删除！")
            );
            return;
        }

        FileChooser chooser = new FileChooser();
            File desktopDir = new File(System.getProperty("user.home") + File.separator + "Desktop");
            if (desktopDir.exists()) chooser.setInitialDirectory(desktopDir);
        chooser.setTitle(I18n.t("metadata.import.title", "导入表数据"));
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter(
                        I18n.t("metadata.import.filter.supported", "CSV / JSON / XLSX 文件"),
                        "*.csv",
                        "*.json",
                        "*.xlsx"
                ),
                new FileChooser.ExtensionFilter(
                        I18n.t("metadata.import.filter.csv", "CSV 文件"),
                        "*.csv"
                ),
                new FileChooser.ExtensionFilter(
                        I18n.t("metadata.import.filter.json", "JSON 文件"),
                        "*.json"
                ),
                new FileChooser.ExtensionFilter(
                        I18n.t("metadata.import.filter.xlsx", "XLSX 文件"),
                        "*.xlsx"
                )
        );
        chooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
        File file = chooser.showOpenDialog(AppState.getWindow());
        if (file == null) {
            return;
        }

        Connect connect = TreeObjectCrudHandler.buildObjectConnect(selectedItem, false);
        TreeViewUtil.tableService.importTableData(connect, database, table.getName(), file, insertedRows ->
                NotificationUtil.showMainNotification(
                        I18n.t("metadata.import.notice.completed", "表\"%s\"导入完成，已写入 %d 行")
                                .formatted(table.getName(), insertedRows)
                )
        );
    }
}
