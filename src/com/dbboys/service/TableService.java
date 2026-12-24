package com.dbboys.service;

import com.dbboys.core.PlatformCapability;
import com.dbboys.app.AppExecutor;
import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.MetaObjectService;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.MetaObjectService.DdlFetcher;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.service.BackgroundSqlService;
import com.dbboys.service.datagen.ColumnGenerationSpec;
import com.dbboys.service.datagen.DataGenColumnPlan;
import com.dbboys.service.datagen.DataGenerationLoadResult;
import com.dbboys.service.datagen.DataGenRule;
import com.dbboys.service.datagen.GeneratedValueBinder;
import com.dbboys.service.datagen.RandomDataGenerator;
import com.dbboys.service.export.BinaryValueSupport;
import com.dbboys.model.*;
import javafx.concurrent.Task;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public class TableService extends AbstractMetaObjectService {
    private static final Logger log = LogManager.getLogger(TableService.class);
    private static final int IMPORT_BATCH_SIZE = 500;
    private static final String CSV_BINARY_PREFIX = "base64:";
    private static final Pattern ZONED_TIMESTAMP_PATTERN = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2})[ T](\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?)"
                    + "(?:\\s*(Z|[+-]\\d{2}(?::?\\d{2})?(?::?\\d{2})?"
                    + "|[A-Za-z][A-Za-z0-9_.+\\-]*(?:/[A-Za-z0-9_.+\\-]+)*))?$");
    private final DatabasePlatformResolver platformResolver;

    public TableService(ConnectionService connectionService, MetadataReferenceService metadataReferenceService,
                      DatabasePlatformResolver platformResolver) {
        super(connectionService, metadataReferenceService);
        this.platformResolver = platformResolver;
    }

    @Override
    public MetadataObjectKind metadataKind() {
        return MetadataObjectKind.TABLE;
    }

    @Override
    public ObjectList loadObjects(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<Table> result = new ArrayList<>();
        objectList.setItems(result);
        result.addAll(repo.getUserTableDetails(conn, databaseName));
        return objectList;
    }

    @Override
    public ObjectList loadObjectDetails(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<Table> result = new ArrayList<>();
        objectList.setItems(result);

        if (platformResolver.requirePlatform(connect).has(PlatformCapability.PREFERS_TABLE_COUNT_FROM_TABLE_LIST_QUERY)) {
            int count = repo.getUserTablesCount(conn, databaseName);
            String size = repo.getUserTablesSize(conn, databaseName);
            String info = count + "个";
            if (size != null) {
                info = info + "/" + size;
            }
            objectList.setInfo(info);
            LOG.info("loadObjects: " + info);
            return objectList;
        }

        int count = repo.getUserTablesCount(conn, databaseName);
        String size = repo.getUserTablesSize(conn, databaseName);
        String info = count + "个";
        if (size != null) {
            info = info + "/" + size;
        }
        objectList.setInfo(info);
        LOG.info("loadObjects: " + info);
        return objectList;
    }


    @Override
    public DdlFetcher ddlFetcher() {
        return (connect, conn, objectName) -> platformResolver.ddl(connect).printTableWithDependencies(conn, objectName);
    }

    /** 表导出为 SQL 脚本的 pre/post DDL：与 getDDL 一样在对应模式的元数据会话里取数。 */
    public DdlRepository.TableDdlParts getTableDdlParts(Connect connect, CatalogNode database,
                                                         String tableName) throws Exception {
        return getTableDdlParts(connect, database, List.of(tableName)).get(0);
    }

    /** 同一库/模式下批量读取表导出 DDL：共用一个独立专用元数据会话，按 tableNames 入参顺序返回。 */
    public List<DdlRepository.TableDdlParts> getTableDdlParts(Connect connect, CatalogNode database,
                                                              List<String> tableNames) throws Exception {
        return getTableDdlParts(connect, database, tableNames, null);
    }

    /** 批量读取导出 DDL，每完成一张表立即通过 perTableCallback 回调索引（组内序号）与 DDL。 */
    public List<DdlRepository.TableDdlParts> getTableDdlParts(
            Connect connect, CatalogNode database,
            List<String> tableNames,
            java.util.function.BiConsumer<Integer, DdlRepository.TableDdlParts> perTableCallback) throws Exception {
        return withDedicatedMetaSession(connect, database, conn -> {
            DdlRepository ddlRepository = platformResolver.ddl(connect);
            List<DdlRepository.TableDdlParts> parts = new ArrayList<>(tableNames.size());
            for (int i = 0; i < tableNames.size(); i++) {
                DdlRepository.TableDdlParts part = ddlRepository.printTableDdlParts(
                        conn, MetaObjectService.qualifyDdlObjectName(connect, database, tableNames.get(i)));
                parts.add(part);
                if (perTableCallback != null) {
                    perTableCallback.accept(i, part);
                }
            }
            return parts;
        });
    }


    public ObjectList loadSystemTables(Connect connect, CatalogNode database) throws Exception {
        return withDedicatedMetaSession(connect, database,
                conn -> buildSystemTables(connect, conn, database.getName()));
    }

    public List<MetadataObjectRef> loadSystemTableReferences(Connect connect, CatalogNode database)
            throws Exception {
        return withDedicatedMetaSession(connect, database, conn ->
                new com.dbboys.service.MetadataReferenceService(platformResolver).load(
                        connect, conn, database.getName(), MetadataObjectKind.SYSTEM_TABLE));
    }

    private ObjectList buildSystemTables(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<SysTable> result = new ArrayList<>();
        objectList.setItems(result);
        int count = repo.getSystemTablesCount(conn, databaseName);
        String size = repo.getSystemTablesSize(conn, databaseName);
        objectList.setInfo(size == null ? (count + "个") : (count + "个/" + size));
        return objectList;
    }
    public ArrayList<ColumnsInfo> getColumns(Connect connect, CatalogNode database,String objectName) throws Exception {
        return withMetaSession(connect, database, conn -> new ArrayList<>(
                platformResolver.metadata(connect).getColumns(conn, qualifyForSchema(connect, database, objectName))));
    }

    /** 独立专用会话读取单表列元数据（不在树共享连接上切库）。 */
    public ArrayList<ColumnsInfo> getColumnsDedicated(Connect connect, CatalogNode database,
                                                      String tableName) throws Exception {
        return withDedicatedMetaSession(connect, database, conn -> new ArrayList<>(
                platformResolver.metadata(connect).getColumns(conn, qualifyForSchema(connect, database, tableName))));
    }

    /**
     * 大对象检查专用批量列读取：整组只开一次独立专用会话连接（不占用/改动树共享连接），
     * 方言支持时用一条轻量批量 SQL 只取类型所需字段。
     */
    public Map<String, List<ColumnsInfo>> getColumnsForLobCheck(
            Connect connect, CatalogNode database, List<String> tableNames) throws Exception {
        Map<String, List<ColumnsInfo>> result = new LinkedHashMap<>();
        if (tableNames == null || tableNames.isEmpty()) {
            return result;
        }
        return withDedicatedMetaSession(connect, database, conn -> {
            MetadataRepository repo = platformResolver.metadata(connect);
            List<String> queryNames = new ArrayList<>(tableNames.size());
            for (String name : tableNames) {
                queryNames.add(qualifyForSchema(connect, database, name));
            }
            String databaseName = database == null ? null : database.getName();
            Map<String, List<ColumnsInfo>> fetched = repo.getColumnsForLobCheck(conn, databaseName, queryNames);
            for (int i = 0; i < tableNames.size(); i++) {
                result.put(tableNames.get(i), fetched.getOrDefault(queryNames.get(i), List.of()));
            }
            return result;
        });
    }

    public Table getTable(Connect connect, CatalogNode database,String objectName) throws Exception {
        return withMetaSession(connect, database, conn -> platformResolver.metadata(connect).getTable(conn, database.getName(), objectName));
    }

    public String getTableComment(Connect connect, CatalogNode database, String objectName) throws Exception {
        return withMetaSession(connect, database, conn -> platformResolver.metadata(connect)
                .getTableComment(conn, qualifyForSchema(connect, database, objectName)));
    }

    /** 无会话级模式切换的方言（SQL Server）：元数据读取的对象名必须带模式限定。 */
    private String qualifyForSchema(Connect connect, CatalogNode database, String objectName) {
        try {
            return qualifyTableNameForSchema(platformResolver.requirePlatform(connect),
                    database == null ? null : database.getName(), objectName);
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return objectName;
        }
    }

    public void updateStatistics(Connect connect, String sql, Runnable onSucceededUi) {
        executeObjectSql(connect, sql, onSucceededUi);
    }

    public void modifyTableToRaw(Connect connect, String tableName, Runnable onSucceededUi) {
        var platform = platformResolver.requirePlatform(connect);
        String sql = platform.has(PlatformCapability.SUPPORTS_TABLE_TYPE_MODIFICATION)
                ? "alter table " + tableName + " type(raw)"
                : null;
        if (sql != null) {
            executeObjectSql(connect, sql, onSucceededUi);
        }
    }

    public void modifyTableToStandard(Connect connect, String tableName, Runnable onSucceededUi) {
        var platform = platformResolver.requirePlatform(connect);
        String sql = platform.has(PlatformCapability.SUPPORTS_TABLE_TYPE_MODIFICATION)
                ? "alter table " + tableName + " type(standard)"
                : null;
        if (sql != null) {
            executeObjectSql(connect, sql, onSucceededUi);
        }
    }

    public void modifyTableLogging(Connect connect, String tableName, boolean logging, Runnable onSucceededUi) {
        var platform = platformResolver.requirePlatform(connect);
        if (!platform.has(PlatformCapability.SUPPORTS_TABLE_LOGGING_TOGGLE)) {
            return;
        }
        String sql = platform.alterTableLoggingSql(connect, tableName, logging);
        if (sql != null && !sql.isBlank()) {
            executeObjectSql(connect, sql, onSucceededUi);
        }
    }

    public void truncateTable(Connect connect, String tableName, Runnable onSucceededUi) {
        var platform = platformResolver.requirePlatform(connect);
        executeObjectSql(connect, platform.truncateTableSql(connect, tableName), onSucceededUi);
    }

    /** 无会话级模式切换的方言（SQL Server）需要显式模式限定；其余方言原样返回。 */
    private static String qualifyTableNameForSchema(com.dbboys.core.DatabasePlatform platform,
                                                    String schemaName, String tableName) {
        if (platform == null || !platform.has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA)
                || schemaName == null || schemaName.isBlank()
                || tableName == null || tableName.isBlank() || tableName.contains(".")) {
            return tableName;
        }
        return schemaName.trim() + "." + tableName.trim();
    }

    public void updateStatisticsForTable(Connect connect, String tableName, Runnable onSucceededUi){
        updateStatisticsForTable(connect, tableName, null, null, onSucceededUi);
    }

    public void updateStatisticsForTable(Connect connect, String tableName,
                                         com.dbboys.core.DatabasePlatform platform, String schemaName,
                                         Runnable onSucceededUi){
        // 无会话级模式切换的方言（SQL Server）：统计与索引列查询都要带模式限定
        String qualifiedTableName = qualifyTableNameForSchema(platform, schemaName, tableName);
        boolean needsIndexColumns = platform == null
                || platform.statisticsNeedsIndexColumns(connect);
        if (needsIndexColumns) {
            executeObjectSql(connect, (requestConnect, conn) -> {
                List<String> indexColumns = platformResolver.metadata(requestConnect)
                        .getIndexColumnsForTable(conn, qualifiedTableName);
                if (platform != null) {
                    return indexColumns.isEmpty()
                            ? platform.gatherTableSql(requestConnect, schemaName, qualifiedTableName)
                            : platform.gatherTableHighSql(requestConnect, schemaName,
                                    qualifiedTableName, indexColumns);
                }
                return indexColumns.isEmpty()
                        ? "update statistics for table " + qualifiedTableName
                        : "update statistics high for table " + qualifiedTableName
                                + "(" + String.join(",", indexColumns) + ")";
            }, onSucceededUi);
        } else {
            executeObjectSql(connect,
                    platform.gatherTableSql(connect, schemaName, qualifiedTableName),
                    onSucceededUi);
        }
    }

    public void refreshTableMeta(Connect connect,
                                 CatalogNode database,
                                 String tableName,
                                 Consumer<Table> onLoadedUi,
                                 Runnable onFinishedUi) {
        Task<Table> tableMetaTask = new Task<>() {
            @Override
            protected Table call() throws Exception {
                LOG.info("刷新表元数据: {} {} {}", connect.getName(), database.getName(), tableName);
                return getTable(connect, database, tableName);
            }
        };
        tableMetaTask.setOnSucceeded(event -> {
            Table table = tableMetaTask.getValue();
            if (table != null && table.getName() != null && onLoadedUi != null) {
                onLoadedUi.accept(table);
            }
            if (onFinishedUi != null) {
                onFinishedUi.run();
            }
        });
        tableMetaTask.setOnFailed(event -> {
            AppErrorHandler.handle(tableMetaTask.getException());
            if (onFinishedUi != null) {
                onFinishedUi.run();
            }
        });
        tableMetaTask.setOnCancelled(event -> {
            if (onFinishedUi != null) {
                onFinishedUi.run();
            }
        });
        connect.executeSqlTask(tableMetaTask);
    }


    public void modifyTableFromUi(Connect connect, List<String> sqlList, Runnable onSucceededUi, Runnable onNotSucceededUi) {
            executeObjectSqls(connect, sqlList, onSucceededUi, onNotSucceededUi);

    }

    public void importTableData(Connect connect,
                                CatalogNode database,
                                String tableName,
                                File file,
                                IntConsumer onSucceededUi) {
        if (connect == null || database == null || file == null || tableName == null || tableName.isBlank()) {
            return;
        }

        BackgroundSqlTask backSqlTask = new BackgroundSqlTask();
        String importSummary = I18n.t("metadata.import.task.summary", "导入表%s <- %s")
                .formatted(tableName, file.getName());
        Task<Integer> bgTask = new Task<>() {
            @Override
            protected Integer call() throws Exception {
                long beginTime = System.currentTimeMillis();
                SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");
                UpdateResult updateResult = new UpdateResult();
                updateResult.setConnectId(connect.getId());
                updateResult.setDatabase(connect.getEffectiveCatalog());
                updateResult.setUpdateSql(importSummary);
                updateResult.setStartTime(sdf.format(beginTime));

                backSqlTask.setConnect(connect);
                backSqlTask.setBeginTime(sdf.format(beginTime));
                backSqlTask.setConnectName(connect.getName());
                backSqlTask.setDatabaseName(connect.getEffectiveCatalog());
                backSqlTask.setSql(importSummary);
                BackgroundSqlService.backSqlTaskList.add(backSqlTask);
                BackgroundSqlService.updateBackSqlUIOnStart();

                try {
                    int affectedRows = executeStreamImport(connect, database, tableName, file, backSqlTask);
                    long endTime = System.currentTimeMillis();
                    updateResult.setAffectedRows(affectedRows);
                    updateResult.setElapsedTime(String.format("%.3f", (endTime - beginTime) / 1000.0) + " sec");
                    updateResult.setEndTime(sdf.format(endTime));
                    updateResult.setMark(I18n.t("backsql.history.mark.ui_task", "界面操作任务,独立事务"));
                    LocalDbRepository.saveSqlHistory(updateResult);
                    return affectedRows;
                } catch (CancellationException e) {
                    throw e;
                } catch (SQLException e) {
                    BackgroundSqlService.handleBackgroundSqlError(backSqlTask, e);
                    throw e;
                } catch (TableImportException e) {
                    BackgroundSqlService.logBackgroundSqlError(backSqlTask, e);
                    showImportError(backSqlTask, e.getMessage());
                    throw e;
                } catch (Exception e) {
                    BackgroundSqlService.logBackgroundSqlError(backSqlTask, e);
                    String message = e.getMessage();
                    if (message == null || message.isBlank()) {
                        message = I18n.t("metadata.import.error.unknown", "导入失败，请检查文件内容或数据库连接");
                    }
                    showImportError(backSqlTask, message);
                    throw e;
                } finally {
                    backSqlTask.setStmt(null);
                    BackgroundSqlService.backSqlTaskList.remove(backSqlTask);
                    BackgroundSqlService.updateBackSqlUIOnFinish();
                }
            }
        };
        bgTask.setOnSucceeded(event -> {
            if (onSucceededUi != null) {
                onSucceededUi.accept(bgTask.getValue());
            }
        });
        backSqlTask.setCancelAction(() -> bgTask.cancel(true));
        backSqlTask.setFuture(BackgroundSqlService.backSqlExecutor.submit(bgTask));
    }

    public int importTableDataSync(Connect connect,
                                   CatalogNode database,
                                   String tableName,
                                   File file,
                                   BackgroundSqlTask backSqlTask) throws Exception {
        if (connect == null || database == null || file == null || tableName == null || tableName.isBlank()) {
            return 0;
        }

        BackgroundSqlTask effectiveTask = backSqlTask == null ? new BackgroundSqlTask() : backSqlTask;
        return executeStreamImport(connect, database, tableName, file, effectiveTask);
    }

    public DataGenerationLoadResult getColumnsForDataGeneration(Connect connect,
                                                                CatalogNode database,
                                                                String tableName) throws Exception {
        if (connect == null || tableName == null || tableName.isBlank()) {
            return new DataGenerationLoadResult(List.of(), connect == null ? "" : connect.getSqlmode());
        }
        String qualified = qualifyForSchema(connect, database, tableName);
        try (Connection conn = connectionService().getConnectionWithSessionInit(connect)) {
            if (conn == null) {
                return new DataGenerationLoadResult(List.of(), connect.getSqlmode());
            }
            ArrayList<ColumnsInfo> columns = new ArrayList<>(
                    platformResolver.metadata(connect).getColumns(conn, qualified));
            if (columns.isEmpty() && qualified != null && qualified.contains(".")
                    && tableName != null && !tableName.contains(".")) {
                // schema 前缀未命中（如节点 schema 与表实际所在 schema 不一致）时，按当前会话默认 schema 再查一次
                columns = new ArrayList<>(
                        platformResolver.metadata(connect).getColumns(conn, tableName));
            }
            applyDataGenIdentityFlags(conn, connect, tableName, columns);
            // getConnectionWithSessionInit 已在本次列加载会话中完成 SQLMODE 探测，
            // 直接复用结果，避免界面为了展示再建立一次探测连接。
            return new DataGenerationLoadResult(columns, connect.getSqlmode());
        }
    }

    public static final int MIN_WRITE_THREADS = 1;
    public static final int MAX_WRITE_THREADS = 32;

    public int generateTableDataSync(Connect connect,
                                     CatalogNode database,
                                     String tableName,
                                     List<ColumnGenerationSpec> specs,
                                     int rowCount,
                                     BackgroundSqlTask backSqlTask,
                                     IntConsumer progressCallback) throws Exception {
        return generateTableDataSync(connect, database, tableName, specs, rowCount, MIN_WRITE_THREADS,
                backSqlTask, progressCallback);
    }

    public int generateTableDataSync(Connect connect,
                                     CatalogNode database,
                                     String tableName,
                                     List<ColumnGenerationSpec> specs,
                                     int rowCount,
                                     int writeThreads,
                                     BackgroundSqlTask backSqlTask,
                                     IntConsumer progressCallback) throws Exception {
        if (connect != null && Boolean.TRUE.equals(connect.getReadonly())) {
            throw new IllegalStateException(I18n.t("readonly.error.write_disabled", "当前连接为只读，禁止执行变更操作。"));
        }
        if (rowCount <= 0 || rowCount > RandomDataGenerator.MAX_ROWS) {
            throw new IllegalArgumentException(I18n.t("metadata.datagen.error.invalid_row_count",
                    "生成行数须为 1 ~ %d 之间的整数").formatted(RandomDataGenerator.MAX_ROWS));
        }
        if (writeThreads < MIN_WRITE_THREADS || writeThreads > MAX_WRITE_THREADS) {
            throw new IllegalArgumentException(I18n.t("metadata.datagen.error.invalid_thread_count",
                    "写入线程数须为 1 ~ %d 之间的整数").formatted(MAX_WRITE_THREADS));
        }
        Map<String, ColumnGenerationSpec> specByName = new LinkedHashMap<>();
        if (specs != null) {
            for (ColumnGenerationSpec spec : specs) {
                if (spec != null && spec.rule() != DataGenRule.SKIP && !spec.columnName().isBlank()) {
                    specByName.putIfAbsent(normalizeFieldName(spec.columnName()), spec);
                }
            }
        }
        if (specByName.isEmpty()) {
            throw new TableImportException(I18n.t("metadata.datagen.error.no_columns", "请至少为一列配置生成规则"));
        }

        String effectiveTableName = qualifyForSchema(connect, database, tableName);
        BackgroundSqlTask task = backSqlTask == null ? new BackgroundSqlTask() : backSqlTask;
        checkImportCancelled(task);
        boolean noLogDatabase = isNoLogDatabase(database);

        List<ColumnsInfo> targetColumns = new ArrayList<>();
        List<ColumnGenerationSpec> targetSpecs = new ArrayList<>();
        String insertSql;
        try (Connection metaConn = connectionService().getConnectionWithSessionInit(connect)) {
            if (metaConn == null) {
                throw new SQLException(I18n.t("metadata.import.error.unknown", "导入失败，请检查文件内容或数据库连接"));
            }
            ArrayList<ColumnsInfo> allColumns = new ArrayList<>(
                    platformResolver.metadata(connect).getColumns(metaConn, effectiveTableName));
            applyDataGenIdentityFlags(metaConn, connect, tableName, allColumns);

            for (ColumnsInfo column : allColumns) {
                ColumnGenerationSpec spec = specByName.get(normalizeFieldName(column.getColName()));
                if (spec != null && spec.rule() != DataGenRule.SKIP
                        && !RandomDataGenerator.isDatabaseGenerated(column)) {
                    targetColumns.add(column);
                    targetSpecs.add(spec);
                }
            }
            if (targetColumns.isEmpty()) {
                throw new TableImportException(I18n.t("metadata.datagen.error.no_columns", "请至少为一列配置生成规则"));
            }

            Set<String> includedNames = new HashSet<>();
            for (ColumnsInfo column : targetColumns) {
                includedNames.add(normalizeFieldName(column.getColName()));
            }
            for (ColumnsInfo column : allColumns) {
                if (!RandomDataGenerator.isDatabaseGenerated(column)
                        && !column.isIsNullable() && !RandomDataGenerator.hasDefaultValue(column)
                        && !includedNames.contains(normalizeFieldName(column.getColName()))) {
                    throw new TableImportException(I18n.t("metadata.datagen.error.missing_required",
                            "必填列\"%s\"未配置生成规则").formatted(column.getColName()));
                }
            }
            for (int i = 0; i < targetColumns.size(); i++) {
                ColumnsInfo column = targetColumns.get(i);
                ColumnGenerationSpec spec = targetSpecs.get(i);
                String paramError = RandomDataGenerator.validateParameter(spec.rule(), spec.parameter(), column);
                if (paramError != null) {
                    throw new TableImportException(I18n.t("metadata.datagen.error.invalid_param",
                            "列\"%s\"的参数无效：%s").formatted(column.getColName(), paramError));
                }
            }
            insertSql = buildInsertSql(connect, effectiveTableName, targetColumns);
        }
        task.setFailedSql(insertSql);

        int workerCount = Math.min(writeThreads, rowCount);
        DataGenWriteContext context = new DataGenWriteContext(
                connect, tableName, insertSql, List.copyOf(targetColumns), List.copyOf(targetSpecs),
                isPostgresFamilyForDataGen(connect), noLogDatabase, rowCount, workerCount, task, progressCallback);
        task.setCancelAction(context::cancelResourcesAsync);
        ExecutorService pool = Executors.newFixedThreadPool(workerCount, r -> {
            Thread thread = new Thread(r);
            thread.setDaemon(true);
            thread.setName("dbboys-datagen-write-" + thread.getId());
            return thread;
        });
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < workerCount; i++) {
            final int workerIndex = i;
            futures.add(pool.submit(() -> context.runWorkerSafely(workerIndex)));
        }

        boolean interrupted = false;
        try {
            for (Future<?> future : futures) {
                while (!future.isDone()) {
                    try {
                        future.get(100, TimeUnit.MILLISECONDS);
                    } catch (TimeoutException ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    } catch (InterruptedException e) {
                        interrupted = true;
                        task.cancel();
                    } catch (ExecutionException e) {
                        context.recordFailure(e.getCause() == null ? e : e.getCause());
                    }
                }
            }
        } finally {
            task.setCancelAction(null);
            pool.shutdownNow();
            context.closeRemainingConnections();
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (task.isCancelled() || interrupted) {
            throw new CancellationException("data generation cancelled");
        }
        Throwable failure = context.firstFailure.get();
        if (failure != null) {
            if (failure instanceof Exception exception) {
                throw exception;
            }
            throw new RuntimeException(failure);
        }
        return context.completedRowsSnapshot();
    }

    private class DataGenWriteContext {
        final Connect connect;
        final String tableName;
        final String insertSql;
        final List<ColumnsInfo> targetColumns;
        final List<ColumnGenerationSpec> targetSpecs;
        final boolean postgresFamily;
        final boolean noLogDatabase;
        final int rowCount;
        final int sliceBase;
        final int sliceExtra;
        final BackgroundSqlTask task;
        final IntConsumer progressCallback;
        final AtomicBoolean stopRequested = new AtomicBoolean(false);
        final AtomicReference<Throwable> firstFailure = new AtomicReference<>();
        final Set<Connection> activeConnections = ConcurrentHashMap.newKeySet();
        final Set<Statement> activeStatements = ConcurrentHashMap.newKeySet();
        final Object progressLock = new Object();
        int completedRows;
        long lastProgressReportMillis;
        final List<DataGenColumnPlan> columnPlans;
        final String[] normalizedColumnTypes;
        final int batchSize;

        DataGenWriteContext(Connect connect,
                            String tableName,
                            String insertSql,
                            List<ColumnsInfo> targetColumns,
                            List<ColumnGenerationSpec> targetSpecs,
                            boolean postgresFamily,
                            boolean noLogDatabase,
                            int rowCount,
                            int workerCount,
                            BackgroundSqlTask task,
                            IntConsumer progressCallback) {
            this.connect = connect;
            this.tableName = tableName;
            this.insertSql = insertSql;
            this.targetColumns = targetColumns;
            this.targetSpecs = targetSpecs;
            this.postgresFamily = postgresFamily;
            this.noLogDatabase = noLogDatabase;
            this.rowCount = rowCount;
            this.sliceBase = rowCount / workerCount;
            this.sliceExtra = rowCount % workerCount;
            this.task = task;
            this.progressCallback = progressCallback;
            List<DataGenColumnPlan> plans = new ArrayList<>(targetColumns.size());
            String[] types = new String[targetColumns.size()];
            long estimatedRowBytes = 0;
            for (int i = 0; i < targetColumns.size(); i++) {
                DataGenColumnPlan plan = new DataGenColumnPlan(targetColumns.get(i), targetSpecs.get(i));
                plans.add(plan);
                types[i] = plan.normalizedType();
                estimatedRowBytes += plan.estimatedHeapBytesPerRow();
            }
            this.columnPlans = plans;
            this.normalizedColumnTypes = types;
            this.batchSize = DataGenColumnPlan.batchSizeForPayload(estimatedRowBytes, IMPORT_BATCH_SIZE);
        }

        boolean isStopped() {
            return task.isCancelled() || stopRequested.get() || Thread.currentThread().isInterrupted();
        }

        void throwIfStopped() {
            if (isStopped()) {
                throw new CancellationException("data generation cancelled");
            }
        }

        void runWorkerSafely(int workerIndex) {
            try {
                runWorker(workerIndex);
            } catch (CancellationException ignored) {
                // 外部取消或兄弟线程失败触发的停止，不覆盖根因
            } catch (Throwable t) {
                recordFailure(t);
            }
        }

        void runWorker(int workerIndex) throws Exception {
            if (isStopped()) {
                return;
            }
            Connection conn = connectionService().getConnectionWithSessionInit(new Connect(connect));
            if (conn == null) {
                throw new SQLException(I18n.t("metadata.import.error.unknown", "导入失败，请检查文件内容或数据库连接"));
            }
            activeConnections.add(conn);
            boolean originalAutoCommit = true;
            boolean autoCommitChanged = false;
            try {
                originalAutoCommit = conn.getAutoCommit();
                if (noLogDatabase) {
                    if (!originalAutoCommit) {
                        conn.setAutoCommit(true);
                        autoCommitChanged = true;
                    }
                } else if (originalAutoCommit) {
                    conn.setAutoCommit(false);
                    autoCommitChanged = true;
                }
                if (isStopped()) {
                    return;
                }
                try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                    activeStatements.add(ps);
                    try {
                        Random random = new Random();
                        int startRow = workerIndex * sliceBase + Math.min(workerIndex, sliceExtra) + 1;
                        int endRow = startRow + sliceBase + (workerIndex < sliceExtra ? 1 : 0) - 1;
                        for (int batchStart = startRow; batchStart <= endRow && !isStopped();
                             batchStart += batchSize) {
                            int batchEnd = Math.min(endRow, batchStart + batchSize - 1);
                            runWorkerBatch(conn, ps, batchStart, batchEnd, random);
                        }
                    } finally {
                        activeStatements.remove(ps);
                    }
                }
            } finally {
                if (autoCommitChanged) {
                    restoreAutoCommitQuietly(conn, originalAutoCommit);
                }
                try {
                    conn.close();
                } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
                activeConnections.remove(conn);
            }
        }

        private void runWorkerBatch(Connection conn,
                                    PreparedStatement ps,
                                    int startRow,
                                    int endRow,
                                    Random random) throws Exception {
            int actualBatchRows = endRow - startRow + 1;
            int columnCount = targetColumns.size();
            try {
                // 边生成边绑定，不额外驻留整批 List<Object[]>，降低多线程峰值堆占用
                for (int row = startRow; row <= endRow; row++) {
                    throwIfStopped();
                    try {
                        for (int i = 0; i < columnCount; i++) {
                            Object value = columnPlans.get(i).generate(random, row);
                            GeneratedValueBinder.bindNormalized(
                                    ps, i + 1, normalizedColumnTypes[i], value, postgresFamily);
                        }
                        ps.addBatch();
                    } catch (SQLException e) {
                        throwIfStopped();
                        throw new TableImportException(I18n.t("metadata.datagen.error.bind",
                                "表\"%s\"第 %d 行数据绑定失败：%s")
                                .formatted(tableName, row, buildImportErrorMessage(e)), e);
                    }
                }
                throwIfStopped();
                executeImportBatch(ps, tableName, startRow, task);
                if (!noLogDatabase) {
                    conn.commit();
                }
            } catch (Exception e) {
                rollbackQuietly(conn);
                throw e;
            } finally {
                // 部分驱动 executeBatch 后仍保留批次参数引用，显式清理防止跨批次累积
                try {
                    ps.clearBatch();
                } catch (Exception ignored) {
                    log.debug("clearBatch failed: {}", ignored.getMessage());
                }
            }
            synchronized (progressLock) {
                completedRows += actualBatchRows;
                long now = System.currentTimeMillis();
                if (progressCallback != null
                        && (completedRows >= rowCount || now - lastProgressReportMillis >= 200)) {
                    lastProgressReportMillis = now;
                    progressCallback.accept(completedRows);
                }
            }
        }

        void recordFailure(Throwable failure) {
            if (failure == null) {
                return;
            }
            if (firstFailure.compareAndSet(null, failure)) {
                stopRequested.set(true);
                cancelStatementsAsync();
            }
        }

        void cancelResourcesAsync() {
            List<Statement> statementCopy = new ArrayList<>(activeStatements);
            List<Connection> connectionCopy = new ArrayList<>(activeConnections);
            AppExecutor.runAsync(() -> {
                for (Statement statement : statementCopy) {
                    try {
                        if (statement != null) {
                            statement.cancel();
                        }
                    } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                }
                for (Connection connection : connectionCopy) {
                    try {
                        if (connection != null) {
                            connection.abort(AppExecutor.getPool());
                        }
                    } catch (Exception e) {
                        log.error("Exception caught and handled by fallback (no rethrow)", e);
                        try {
                            if (connection != null) {
                                connection.close();
                            }
                        } catch (Exception ignored) {
                            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                        }
                    }
                }
            });
        }

        private void cancelStatementsAsync() {
            List<Statement> statementCopy = new ArrayList<>(activeStatements);
            if (statementCopy.isEmpty()) {
                return;
            }
            AppExecutor.runAsync(() -> {
                for (Statement statement : statementCopy) {
                    try {
                        if (statement != null) {
                            statement.cancel();
                        }
                    } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                }
            });
        }

        void closeRemainingConnections() {
            for (Connection connection : new ArrayList<>(activeConnections)) {
                try {
                    connection.close();
                } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
            }
            activeConnections.clear();
        }

        int completedRowsSnapshot() {
            synchronized (progressLock) {
                return completedRows;
            }
        }
    }

    private void applyDataGenIdentityFlags(Connection conn,
                                           Connect connect,
                                           String rawTableName,
                                           List<ColumnsInfo> columns) {
        if (conn == null || connect == null || rawTableName == null || columns == null || columns.isEmpty()) {
            return;
        }
        String dbType;
        try {
            dbType = platformResolver.requirePlatform(connect).getDbType();
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            dbType = connect.getDbtype();
        }
        String product = dbType == null ? "" : dbType.trim().toUpperCase(Locale.ROOT);
        if (product.equals("ORACLE") || product.equals("DAMENG")) {
            Set<String> identityColumns = new HashSet<>();
            String sql = "select column_name from all_tab_columns "
                    + "where owner = sys_context('USERENV','CURRENT_SCHEMA') "
                    + "and table_name = ? and identity_column = 'YES'";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, rawTableName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String name = rs.getString(1);
                        if (name != null) {
                            identityColumns.add(name.trim().toLowerCase(Locale.ROOT));
                        }
                    }
                }
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                // 11g 或部分兼容库没有 identity_column 列，忽略即可
            }
            for (ColumnsInfo column : columns) {
                if (column != null && identityColumns.contains(normalizeFieldName(column.getColName()))) {
                    column.setIsAutoincrement(true);
                }
            }
            return;
        }
        if (isPostgresFamilyName(product)) {
            Set<String> alwaysGenerated = new HashSet<>();
            String sql = "select a.attname, a.attidentity::text as attidentity, a.attgenerated::text as attgenerated "
                    + "from pg_attribute a join pg_class c on c.oid = a.attrelid "
                    + "where c.relname = ? and pg_table_is_visible(c.oid) and a.attnum > 0 and not a.attisdropped "
                    + "and (a.attidentity::text <> '' or a.attgenerated::text <> '')";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, rawTableName);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String name = rs.getString("attname");
                        String identity = rs.getString("attidentity");
                        String generated = rs.getString("attgenerated");
                        if (name != null && ("a".equals(identity) || "s".equals(generated))) {
                            alwaysGenerated.add(name.trim().toLowerCase(Locale.ROOT));
                        }
                    }
                }
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                // 非标准 PG 系统视图或权限受限时保留原有元数据标记
            }
            for (ColumnsInfo column : columns) {
                if (column != null && alwaysGenerated.contains(normalizeFieldName(column.getColName()))) {
                    column.setIsAutoincrement(true);
                }
            }
        }
    }

    private static boolean isPostgresFamilyForDataGen(Connect connect) {
        return isPostgresFamilyName(connect == null || connect.getDbtype() == null
                ? "" : connect.getDbtype().trim().toUpperCase(Locale.ROOT));
    }

    private static boolean isPostgresFamilyName(String product) {
        return product.equals("POSTGRESQL") || product.equals("KINGBASE")
                || product.equals("OPENGAUSS") || product.equals("GBASE 8C");
    }

    private int executeStreamImport(Connect connect,
                                    CatalogNode database,
                                    String tableName,
                                    File file,
                                    BackgroundSqlTask backSqlTask) throws Exception {
        // 无会话级模式切换的方言（SQL Server）：列元数据读取与 INSERT 都要带当前导入模式限定
        tableName = qualifyForSchema(connect, database, tableName);
        checkImportCancelled(backSqlTask);
        if (!file.exists() || !file.isFile()) {
            throw new TableImportException(
                    I18n.t("metadata.import.error.file_missing", "导入文件不存在：%s").formatted(file.getAbsolutePath())
            );
        }
        ArrayList<ColumnsInfo> tableColumns = loadImportColumns(connect, tableName);
        if (tableColumns == null || tableColumns.isEmpty()) {
            throw new TableImportException(
                    I18n.t("metadata.import.error.no_table_columns", "未获取到表\"%s\"的列信息").formatted(tableName)
            );
        }
        ImportFileFormat importFormat = resolveImportFormat(file);
        BackgroundSqlService.updateTaskProgress(
                backSqlTask,
                I18n.t("metadata.import.progress.counting", "统计行数")
        );
        int totalRows = countImportRows(file, importFormat, backSqlTask);
        if (totalRows <= 0) {
            throw new TableImportException(
                    I18n.t("metadata.import.error.no_rows", "文件中没有可导入的数据：%s").formatted(file.getName())
            );
        }
        BackgroundSqlService.updateTaskProgress(backSqlTask, formatImportProgress(0, totalRows));
        int affectedRows = switch (importFormat) {
            case CSV -> executeCsvStreamImport(connect, database, tableName, file, tableColumns, totalRows, backSqlTask);
            case JSON -> executeJsonStreamImport(connect, database, tableName, file, tableColumns, totalRows, backSqlTask);
            case XLSX -> executeXlsxStreamImport(connect, database, tableName, file, tableColumns, totalRows, backSqlTask);
        };
        BackgroundSqlService.updateTaskProgress(backSqlTask, formatImportProgress(affectedRows, totalRows));
        return affectedRows;
    }

    private int executeCsvStreamImport(Connect connect,
                                       CatalogNode database,
                                       String tableName,
                                       File file,
                                       List<ColumnsInfo> tableColumns,
                                       int totalRows,
                                       BackgroundSqlTask backSqlTask) throws Exception {
        try (CsvRowStream rowStream = new CsvRowStream(file)) {
            List<String> headerRow = rowStream.nextRow(backSqlTask);
            if (headerRow == null || isAllBlankRow(headerRow)) {
                throw new TableImportException(
                        I18n.t("metadata.import.error.empty_file", "导入文件为空：%s").formatted(file.getName())
                );
            }
            CsvImportSchema schema = buildCsvImportSchema(tableName, tableColumns, headerRow);
            return executeStreamingImport(connect, database, backSqlTask, (conn, noLogDatabase) -> {
                try (PreparedStatement preparedStatement = prepareImportStatement(conn,
                        buildInsertSql(connect, tableName, schema.targetColumns), backSqlTask)) {
                    backSqlTask.setStmt(preparedStatement);
                    int importedRowCount = 0;
                    int batchCount = 0;
                    int batchStartRowNumber = 1;
                    List<String> rawRow;
                    while ((rawRow = rowStream.nextRow(backSqlTask)) != null) {
                        checkImportCancelled(backSqlTask);
                        if (isAllBlankRow(rawRow)) {
                            continue;
                        }
                        if (rawRow.size() > headerRow.size()) {
                            throw new TableImportException(
                                    I18n.t("metadata.import.error.csv_column_overflow", "CSV 第 %d 行的列数超过表头列数")
                                            .formatted(rowStream.getCurrentRowNumber())
                            );
                        }
                        bindCsvImportRow(preparedStatement, schema, rawRow, importedRowCount + 1, tableName);
                        preparedStatement.addBatch();
                        importedRowCount++;
                        batchCount++;
                        if (importedRowCount == totalRows || importedRowCount % 50 == 0) {
                            BackgroundSqlService.updateTaskProgress(backSqlTask, formatImportProgress(importedRowCount, totalRows));
                        }
                        if (batchCount >= IMPORT_BATCH_SIZE) {
                            executeImportBatch(preparedStatement, tableName, batchStartRowNumber, backSqlTask);
                            if (!noLogDatabase) {
                                conn.commit();
                            }
                            batchStartRowNumber = importedRowCount + 1;
                            batchCount = 0;
                        }
                    }
                    if (importedRowCount <= 0) {
                        throw new TableImportException(
                                I18n.t("metadata.import.error.no_rows", "文件中没有可导入的数据：%s").formatted(file.getName())
                        );
                    }
                    if (batchCount > 0) {
                        executeImportBatch(preparedStatement, tableName, batchStartRowNumber, backSqlTask);
                        if (!noLogDatabase) {
                            conn.commit();
                        }
                    }
                    checkImportCancelled(backSqlTask);
                    return importedRowCount;
                } finally {
                    backSqlTask.setStmt(null);
                }
            });
        }
    }

    private int executeXlsxStreamImport(Connect connect,
                                        CatalogNode database,
                                        String tableName,
                                        File file,
                                        List<ColumnsInfo> tableColumns,
                                        int totalRows,
                                        BackgroundSqlTask backSqlTask) throws Exception {
        try (XlsxImportRowStream rowStream = new XlsxImportRowStream(
                file, () -> backSqlTask != null && backSqlTask.isCancelled())) {
            List<String> headerRow = readXlsxHeaderRow(rowStream, backSqlTask);
            if (headerRow == null) {
                throw new TableImportException(
                        I18n.t("metadata.import.error.empty_file", "导入文件为空：%s").formatted(file.getName())
                );
            }
            CsvImportSchema schema = buildCsvImportSchema(tableName, tableColumns, headerRow);
            return executeStreamingImport(connect, database, backSqlTask, (conn, noLogDatabase) -> {
                try (PreparedStatement preparedStatement = prepareImportStatement(conn,
                        buildInsertSql(connect, tableName, schema.targetColumns), backSqlTask)) {
                    backSqlTask.setStmt(preparedStatement);
                    int importedRowCount = 0;
                    int batchCount = 0;
                    int batchStartRowNumber = 1;
                    List<String> rawRow;
                    while ((rawRow = rowStream.nextRow()) != null) {
                        checkImportCancelled(backSqlTask);
                        if (isAllBlankRow(rawRow)) {
                            continue;
                        }
                        if (rawRow.size() > headerRow.size()) {
                            throw new TableImportException(
                                    I18n.t("metadata.import.error.xlsx_column_overflow", "XLSX 第 %d 行的列数超过表头列数")
                                            .formatted(rowStream.getCurrentRowNumber())
                            );
                        }
                        bindCsvImportRow(preparedStatement, schema, rawRow, importedRowCount + 1, tableName);
                        preparedStatement.addBatch();
                        importedRowCount++;
                        batchCount++;
                        if (importedRowCount == totalRows || importedRowCount % 50 == 0) {
                            BackgroundSqlService.updateTaskProgress(backSqlTask, formatImportProgress(importedRowCount, totalRows));
                        }
                        if (batchCount >= IMPORT_BATCH_SIZE) {
                            executeImportBatch(preparedStatement, tableName, batchStartRowNumber, backSqlTask);
                            if (!noLogDatabase) {
                                conn.commit();
                            }
                            batchStartRowNumber = importedRowCount + 1;
                            batchCount = 0;
                        }
                    }
                    if (importedRowCount <= 0) {
                        throw new TableImportException(
                                I18n.t("metadata.import.error.no_rows", "文件中没有可导入的数据：%s").formatted(file.getName())
                        );
                    }
                    if (batchCount > 0) {
                        executeImportBatch(preparedStatement, tableName, batchStartRowNumber, backSqlTask);
                        if (!noLogDatabase) {
                            conn.commit();
                        }
                    }
                    checkImportCancelled(backSqlTask);
                    return importedRowCount;
                } finally {
                    backSqlTask.setStmt(null);
                }
            });
        }
    }

    private List<String> readXlsxHeaderRow(XlsxImportRowStream rowStream,
                                                  BackgroundSqlTask backSqlTask) throws Exception {
        List<String> row;
        while ((row = rowStream.nextRow()) != null) {
            checkImportCancelled(backSqlTask);
            if (!isAllBlankRow(row)) {
                return row;
            }
        }
        return null;
    }

    private int executeJsonStreamImport(Connect connect,
                                        CatalogNode database,
                                        String tableName,
                                        File file,
                                        List<ColumnsInfo> tableColumns,
                                        int totalRows,
                                        BackgroundSqlTask backSqlTask) throws Exception {
        try (JsonRowStream rowStream = new JsonRowStream(file)) {
            Map<String, String> sourceColumns = new LinkedHashMap<>();
            List<Map<String, Object>> bufferedRows = new ArrayList<>();
            List<ColumnsInfo> currentColumns = List.of();
            while (true) {
                JSONObject jsonObject = rowStream.nextObject(backSqlTask);
                if (jsonObject == null) {
                    break;
                }
                bufferedRows.add(parseJsonImportRow(jsonObject, sourceColumns));
                currentColumns = resolveMatchedImportColumns(tableColumns, sourceColumns);
                if (!currentColumns.isEmpty()) {
                    break;
                }
            }
            if (bufferedRows.isEmpty()) {
                throw new TableImportException(
                        I18n.t("metadata.import.error.no_rows", "文件中没有可导入的数据：%s").formatted(file.getName())
                );
            }
            validateMatchedImportColumns(tableName, currentColumns);
            final List<ColumnsInfo> initialColumns = new ArrayList<>(currentColumns);
            return executeStreamingImport(connect, database, backSqlTask, (conn, noLogDatabase) -> {
                PreparedStatement preparedStatement = null;
                try {
                    List<ColumnsInfo> activeColumns = initialColumns;
                    preparedStatement = prepareImportStatement(conn,
                            buildInsertSql(connect, tableName, activeColumns), backSqlTask);
                    backSqlTask.setStmt(preparedStatement);
                    int importedRowCount = 0;
                    int batchCount = 0;
                    int batchStartRowNumber = 1;

                    for (Map<String, Object> row : bufferedRows) {
                        PreparedStatement activeStatement = preparedStatement;
                        if (hasJsonImportColumnsChanged(tableColumns, sourceColumns, activeColumns)) {
                            if (batchCount > 0) {
                                executeImportBatch(activeStatement, tableName, batchStartRowNumber, backSqlTask);
                                if (!noLogDatabase) {
                                    conn.commit();
                                }
                                batchStartRowNumber = importedRowCount + 1;
                                batchCount = 0;
                            }
                            activeColumns = new ArrayList<>(resolveMatchedImportColumns(tableColumns, sourceColumns));
                            closeStatementQuietly(activeStatement);
                            preparedStatement = prepareImportStatement(conn,
                                    buildInsertSql(connect, tableName, activeColumns), backSqlTask);
                            backSqlTask.setStmt(preparedStatement);
                            activeStatement = preparedStatement;
                        }
                        bindImportRow(activeStatement, activeColumns, row, importedRowCount + 1, tableName);
                        activeStatement.addBatch();
                        importedRowCount++;
                        batchCount++;
                        if (importedRowCount == totalRows || importedRowCount % 50 == 0) {
                            BackgroundSqlService.updateTaskProgress(backSqlTask, formatImportProgress(importedRowCount, totalRows));
                        }
                        if (batchCount >= IMPORT_BATCH_SIZE) {
                            executeImportBatch(activeStatement, tableName, batchStartRowNumber, backSqlTask);
                            if (!noLogDatabase) {
                                conn.commit();
                            }
                            batchStartRowNumber = importedRowCount + 1;
                            batchCount = 0;
                        }
                    }

                    JSONObject jsonObject;
                    while ((jsonObject = rowStream.nextObject(backSqlTask)) != null) {
                        Map<String, Object> row = parseJsonImportRow(jsonObject, sourceColumns);
                        PreparedStatement activeStatement = preparedStatement;
                        if (hasJsonImportColumnsChanged(tableColumns, sourceColumns, activeColumns)) {
                            if (batchCount > 0) {
                                executeImportBatch(activeStatement, tableName, batchStartRowNumber, backSqlTask);
                                if (!noLogDatabase) {
                                    conn.commit();
                                }
                                batchStartRowNumber = importedRowCount + 1;
                                batchCount = 0;
                            }
                            activeColumns = new ArrayList<>(resolveMatchedImportColumns(tableColumns, sourceColumns));
                            closeStatementQuietly(activeStatement);
                            preparedStatement = prepareImportStatement(conn,
                                    buildInsertSql(connect, tableName, activeColumns), backSqlTask);
                            backSqlTask.setStmt(preparedStatement);
                            activeStatement = preparedStatement;
                        }
                        bindImportRow(activeStatement, activeColumns, row, importedRowCount + 1, tableName);
                        activeStatement.addBatch();
                        importedRowCount++;
                        batchCount++;
                        if (importedRowCount == totalRows || importedRowCount % 50 == 0) {
                            BackgroundSqlService.updateTaskProgress(backSqlTask, formatImportProgress(importedRowCount, totalRows));
                        }
                        if (batchCount >= IMPORT_BATCH_SIZE) {
                            executeImportBatch(activeStatement, tableName, batchStartRowNumber, backSqlTask);
                            if (!noLogDatabase) {
                                conn.commit();
                            }
                            batchStartRowNumber = importedRowCount + 1;
                            batchCount = 0;
                        }
                    }

                    if (batchCount > 0) {
                        executeImportBatch(preparedStatement, tableName, batchStartRowNumber, backSqlTask);
                        if (!noLogDatabase) {
                            conn.commit();
                        }
                    }
                    checkImportCancelled(backSqlTask);
                    return importedRowCount;
                } finally {
                    closeStatementQuietly(preparedStatement);
                    backSqlTask.setStmt(null);
                }
            });
        }
    }

    @FunctionalInterface
    private interface StreamingImportExecutor {
        int execute(Connection conn, boolean noLogDatabase) throws Exception;
    }

    private int executeStreamingImport(Connect connect,
                                       CatalogNode database,
                                       BackgroundSqlTask backSqlTask,
                                       StreamingImportExecutor executor) throws Exception {
        try (Connection conn = connectionService().getConnectionWithSessionInit(connect)) {
            if (conn == null) {
                throw new TableImportException(
                    I18n.t("metadata.import.error.unknown", "导入失败，请检查文件内容或数据库连接")
                );
            }
            backSqlTask.setConnection(conn);

            boolean noLogDatabase = isNoLogDatabase(database);
            boolean originalAutoCommit = conn.getAutoCommit();
            boolean autoCommitChanged = false;
            if (noLogDatabase) {
                if (!originalAutoCommit) {
                    conn.setAutoCommit(true);
                    autoCommitChanged = true;
                }
            } else if (originalAutoCommit) {
                conn.setAutoCommit(false);
                autoCommitChanged = true;
            }
            try {
                int importedRows = executor.execute(conn, noLogDatabase);
                checkImportCancelled(backSqlTask);
                return importedRows;
            } catch (CancellationException e) {
                if (!noLogDatabase) {
                    rollbackQuietly(conn);
                }
                throw e;
            } catch (SQLException e) {
                if (backSqlTask != null && backSqlTask.isCancelled()) {
                    throw new CancellationException("import cancelled");
                }
                if (!noLogDatabase) {
                    rollbackQuietly(conn);
                }
                throw e;
            } catch (Exception e) {
                if (backSqlTask != null && backSqlTask.isCancelled()) {
                    throw new CancellationException("import cancelled");
                }
                if (!noLogDatabase) {
                    rollbackQuietly(conn);
                }
                throw e;
            } finally {
                backSqlTask.setConnection(null);
                backSqlTask.setStmt(null);
                if (autoCommitChanged) {
                    restoreAutoCommitQuietly(conn, originalAutoCommit);
                }
            }
        }
    }

    private CsvImportSchema buildCsvImportSchema(String tableName,
                                                 List<ColumnsInfo> tableColumns,
                                                 List<String> headerRow) throws Exception {
        Map<String, String> sourceColumns = new LinkedHashMap<>();
        Map<String, Integer> sourceIndexes = new LinkedHashMap<>();
        for (int i = 0; i < headerRow.size(); i++) {
            String displayName = stripLeadingBom(headerRow.get(i)).trim();
            if (displayName.isBlank()) {
                throw new TableImportException(
                        I18n.t("metadata.import.error.blank_header", "CSV 表头第 %d 列为空").formatted(i + 1)
                );
            }
            String normalizedName = normalizeFieldName(displayName);
            if (sourceColumns.containsKey(normalizedName)) {
                throw new TableImportException(
                        I18n.t("metadata.import.error.duplicate_header", "文件中存在重复列名：%s").formatted(displayName)
                );
            }
            sourceColumns.put(normalizedName, displayName);
            sourceIndexes.put(normalizedName, i);
        }
        List<ColumnsInfo> matchedColumns = resolveMatchedImportColumns(tableColumns, sourceColumns);
        validateMatchedImportColumns(tableName, matchedColumns);
        validateRequiredImportColumns(tableName, tableColumns, sourceColumns);
        List<Integer> matchedSourceIndexes = new ArrayList<>();
        for (ColumnsInfo column : matchedColumns) {
            matchedSourceIndexes.add(sourceIndexes.get(normalizeFieldName(column.getColName())));
        }
        return new CsvImportSchema(matchedColumns, matchedSourceIndexes);
    }

    private int countImportRows(File file,
                                ImportFileFormat importFormat,
                                BackgroundSqlTask backSqlTask) throws Exception {
        return switch (importFormat) {
            case CSV -> countCsvRows(file, backSqlTask);
            case JSON -> countJsonRows(file, backSqlTask);
            case XLSX -> countXlsxRows(file, backSqlTask);
        };
    }

    private int countXlsxRows(File file, BackgroundSqlTask backSqlTask) throws Exception {
        try (XlsxImportRowStream rowStream = new XlsxImportRowStream(
                file, () -> backSqlTask != null && backSqlTask.isCancelled())) {
            List<String> headerRow = readXlsxHeaderRow(rowStream, backSqlTask);
            if (headerRow == null) {
                throw new TableImportException(
                        I18n.t("metadata.import.error.empty_file", "导入文件为空：%s").formatted(file.getName())
                );
            }
            int totalRows = 0;
            List<String> row;
            while ((row = rowStream.nextRow()) != null) {
                if (!isAllBlankRow(row)) {
                    totalRows++;
                }
            }
            return totalRows;
        }
    }

    private int countCsvRows(File file, BackgroundSqlTask backSqlTask) throws Exception {
        try (CsvRowStream rowStream = new CsvRowStream(file)) {
            List<String> headerRow = rowStream.nextRow(backSqlTask);
            if (headerRow == null || isAllBlankRow(headerRow)) {
                throw new TableImportException(
                        I18n.t("metadata.import.error.empty_file", "导入文件为空：%s").formatted(file.getName())
                );
            }
            int totalRows = 0;
            List<String> row;
            while ((row = rowStream.nextRow(backSqlTask)) != null) {
                if (!isAllBlankRow(row)) {
                    totalRows++;
                }
            }
            return totalRows;
        }
    }

    private int countJsonRows(File file, BackgroundSqlTask backSqlTask) throws Exception {
        try (JsonRowStream rowStream = new JsonRowStream(file)) {
            int totalRows = 0;
            while (rowStream.nextObject(backSqlTask) != null) {
                totalRows++;
            }
            return totalRows;
        }
    }

    private List<ColumnsInfo> resolveMatchedImportColumns(List<ColumnsInfo> tableColumns,
                                                          Map<String, String> sourceColumns) {
        List<ColumnsInfo> matchedColumns = new ArrayList<>();
        for (ColumnsInfo column : tableColumns) {
            if (GeneratedColumnPolicy.isGeneratedColumn(column)) {
                continue;
            }
            String normalizedColumnName = normalizeFieldName(column.getColName());
            if (sourceColumns.containsKey(normalizedColumnName)) {
                matchedColumns.add(column);
            }
        }
        return matchedColumns;
    }

    private void validateMatchedImportColumns(String tableName,
                                              List<ColumnsInfo> matchedColumns) throws TableImportException {
        if (matchedColumns == null || matchedColumns.isEmpty()) {
            throw new TableImportException(
                    I18n.t("metadata.import.error.no_matched_columns", "文件列与表\"%s\"的列没有匹配项").formatted(tableName)
            );
        }
    }

    private void validateRequiredImportColumns(String tableName,
                                               List<ColumnsInfo> tableColumns,
                                               Map<String, String> sourceColumns) throws TableImportException {
        List<String> missingRequiredColumns = new ArrayList<>();
        for (ColumnsInfo column : tableColumns) {
            String normalizedColumnName = normalizeFieldName(column.getColName());
            if (!sourceColumns.containsKey(normalizedColumnName) && isRequiredImportColumn(column)) {
                missingRequiredColumns.add(column.getColName());
            }
        }
        if (!missingRequiredColumns.isEmpty()) {
            throw new TableImportException(
                    I18n.t("metadata.import.error.missing_required_columns", "表\"%s\"存在文件中未提供的必填列：%s")
                            .formatted(tableName, String.join(", ", missingRequiredColumns))
            );
        }
    }

    private boolean hasJsonImportColumnsChanged(List<ColumnsInfo> tableColumns,
                                                Map<String, String> sourceColumns,
                                                List<ColumnsInfo> currentColumns) {
        List<ColumnsInfo> resolvedColumns = resolveMatchedImportColumns(tableColumns, sourceColumns);
        return !sameImportColumns(currentColumns, resolvedColumns);
    }

    private boolean sameImportColumns(List<ColumnsInfo> left, List<ColumnsInfo> right) {
        if (left == right) {
            return true;
        }
        if (left == null || right == null || left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            if (!normalizeFieldName(left.get(i).getColName()).equals(normalizeFieldName(right.get(i).getColName()))) {
                return false;
            }
        }
        return true;
    }

    private void bindCsvImportRow(PreparedStatement preparedStatement,
                                  CsvImportSchema schema,
                                  List<String> rawRow,
                                  int rowNumber,
                                  String tableName) throws SQLException, TableImportException {
        for (int i = 0; i < schema.targetColumns.size(); i++) {
            ColumnsInfo column = schema.targetColumns.get(i);
            int sourceIndex = schema.sourceIndexes.get(i);
            Object value = sourceIndex < rawRow.size() ? rawRow.get(sourceIndex) : null;
            try {
                bindImportValue(preparedStatement, i + 1, column, value);
            } catch (SQLException e) {
                throw new TableImportException(
                        I18n.t(
                                "metadata.import.error.bind_column",
                                "表\"%s\"第 %d 行列\"%s\"(%s) 导入失败：%s"
                        ).formatted(
                                tableName,
                                rowNumber,
                                column == null ? "" : column.getColName(),
                                column == null ? "" : normalizeColumnType(column.getColType()),
                                buildImportErrorMessage(e)
                        ),
                        e
                );
            }
        }
    }

    private void bindImportRow(PreparedStatement preparedStatement,
                               List<ColumnsInfo> targetColumns,
                               Map<String, Object> row,
                               int rowNumber,
                               String tableName) throws SQLException, TableImportException {
        for (int i = 0; i < targetColumns.size(); i++) {
            ColumnsInfo column = targetColumns.get(i);
            Object value = row.get(normalizeFieldName(column.getColName()));
            try {
                bindImportValue(preparedStatement, i + 1, column, value);
            } catch (SQLException e) {
                throw new TableImportException(
                        I18n.t(
                                "metadata.import.error.bind_column",
                                "表\"%s\"第 %d 行列\"%s\"(%s) 导入失败：%s"
                        ).formatted(
                                tableName,
                                rowNumber,
                                column == null ? "" : column.getColName(),
                                column == null ? "" : normalizeColumnType(column.getColType()),
                                buildImportErrorMessage(e)
                        ),
                        e
                );
            }
        }
    }

    private void bindImportValue(PreparedStatement preparedStatement,
                                 int parameterIndex,
                                 ColumnsInfo column,
                                 Object value) throws SQLException {
        String columnType = normalizeColumnType(column == null ? null : column.getColType());
        Object normalizedValue = normalizeImportedValue(value);
        if (normalizedValue == null) {
            preparedStatement.setNull(parameterIndex, resolveImportSqlType(columnType));
            return;
        }
        if (normalizedValue instanceof byte[] bytesValue) {
            bindImportBinaryValue(preparedStatement, parameterIndex, columnType, bytesValue);
            return;
        }
        if (normalizedValue instanceof String stringValue) {
            bindImportStringValue(preparedStatement, parameterIndex, columnType, stringValue);
            return;
        }
        if (isTextImportColumnType(columnType)) {
            preparedStatement.setString(parameterIndex, normalizedValue.toString());
            return;
        }
        preparedStatement.setObject(parameterIndex, normalizedValue);
    }

    private void bindImportStringValue(PreparedStatement preparedStatement,
                                       int parameterIndex,
                                       String columnType,
                                       String value) throws SQLException {
        if (shouldImportBlankAsNull(columnType, value)) {
            preparedStatement.setNull(parameterIndex, resolveImportSqlType(columnType));
            return;
        }
        if (isBinaryImportColumnType(columnType)) {
            bindImportBinaryValue(preparedStatement, parameterIndex, columnType,
                    decodeBinaryImportValue(value));
            return;
        }
        if (isNumericImportColumnType(columnType)) {
            String trimmed = value.trim();
            try {
                preparedStatement.setBigDecimal(parameterIndex, new BigDecimal(trimmed));
            } catch (NumberFormatException e) {
                throw new SQLException("无法将 \"" + trimmed + "\" 转换为数字类型 " + columnType, e);
            }
            return;
        }
        if (isTemporalImportColumnType(columnType)) {
            bindTemporalImportValue(preparedStatement, parameterIndex, columnType, value);
            return;
        }
        if (shouldTrimImportValue(columnType)) {
            preparedStatement.setString(parameterIndex, value.trim());
            return;
        }
        preparedStatement.setString(parameterIndex, value);
    }

    static String normalizeTemporalImportText(String value) {
        String normalized = normalizeTemporalDateSeparators(value);
        normalized = normalized.replace('T', ' ').trim();
        Matcher timestamp = ZONED_TIMESTAMP_PATTERN.matcher(normalized);
        if (timestamp.matches()) {
            return timestamp.group(1) + " " + timestamp.group(2);
        }
        if (normalized.indexOf(':') >= 0) {
            normalized = normalized.replaceFirst(
                    "\\s*(?:[Zz]|[+-]\\d{2}(?::?\\d{2})?(?::?\\d{2})?"
                            + "|UTC|GMT|[A-Za-z][A-Za-z0-9_.+\\-]*(?:/[A-Za-z0-9_.+\\-]+)+|[A-Z]{2,5})\\s*$",
                    "").trim();
        }
        return normalized;
    }

    private static String normalizeTemporalDateSeparators(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.length() >= 10
                && normalized.charAt(4) == '/'
                && normalized.charAt(7) == '/') {
            normalized = normalized.substring(0, 4) + "-"
                    + normalized.substring(5, 7) + "-"
                    + normalized.substring(8);
        }
        return normalized;
    }

    static OffsetDateTime parseZonedTemporalImportValue(String value) {
        String normalized = normalizeTemporalDateSeparators(value).replace('T', ' ').trim();
        Matcher matcher = ZONED_TIMESTAMP_PATTERN.matcher(normalized);
        if (!matcher.matches()) {
            return null;
        }
        LocalDateTime local = LocalDateTime.parse(
                matcher.group(1) + "T" + matcher.group(2), DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        String zone = matcher.group(3);
        if (zone == null || zone.isBlank()) {
            return local.atZone(ZoneId.systemDefault()).toOffsetDateTime();
        }
        if ("Z".equalsIgnoreCase(zone)) {
            return OffsetDateTime.of(local, ZoneOffset.UTC);
        }
        if (zone.charAt(0) == '+' || zone.charAt(0) == '-') {
            return OffsetDateTime.of(local, parseZoneOffset(zone));
        }
        return ZonedDateTime.of(local, ZoneId.of(zone)).toOffsetDateTime();
    }

    private static ZoneOffset parseZoneOffset(String value) {
        if (value.matches("[+-]\\d{2}")) {
            return ZoneOffset.of(value + ":00");
        }
        if (value.matches("[+-]\\d{4}")) {
            return ZoneOffset.of(value.substring(0, 3) + ":" + value.substring(3));
        }
        if (value.matches("[+-]\\d{6}")) {
            return ZoneOffset.of(value.substring(0, 3) + ":" + value.substring(3, 5)
                    + ":" + value.substring(5));
        }
        return ZoneOffset.of(value);
    }

    void bindTemporalImportValue(PreparedStatement preparedStatement,
                                 int parameterIndex,
                                 String columnType,
                                 String value) throws SQLException {
        String normalized = normalizeTemporalImportText(value);
        if (normalized.isBlank()) {
            preparedStatement.setNull(parameterIndex, resolveImportSqlType(columnType));
            return;
        }
        if (columnType.startsWith("DATE") && !columnType.startsWith("DATETIME")) {
            String dateText = normalized.length() >= 10 ? normalized.substring(0, 10) : normalized;
            try {
                preparedStatement.setDate(parameterIndex, Date.valueOf(LocalDate.parse(dateText)));
            } catch (DateTimeParseException e) {
                throw invalidTemporalValue(value, columnType, e);
            }
            return;
        }
        if (columnType.startsWith("TIME") && !columnType.startsWith("TIMESTAMP")) {
            String timeText = normalized.contains(" ")
                    ? normalized.substring(normalized.indexOf(' ') + 1).trim()
                    : normalized;
            try {
                preparedStatement.setTime(parameterIndex, Time.valueOf(LocalTime.parse(timeText)));
            } catch (DateTimeParseException e) {
                throw invalidTemporalValue(value, columnType, e);
            }
            return;
        }
        boolean timestampWithZone = columnType.startsWith("TIMESTAMP")
                && (columnType.contains("WITH TIME ZONE")
                || columnType.contains("WITH LOCAL TIME ZONE")
                || columnType.startsWith("TIMESTAMPTZ"));
        if (timestampWithZone) {
            try {
                OffsetDateTime zoned = parseZonedTemporalImportValue(value);
                if (zoned != null) {
                    try {
                        preparedStatement.setObject(parameterIndex, zoned, Types.TIMESTAMP_WITH_TIMEZONE);
                    } catch (SQLException offsetDateTimeUnsupported) {
                        preparedStatement.setTimestamp(parameterIndex, Timestamp.from(zoned.toInstant()));
                    }
                    return;
                }
            } catch (RuntimeException e) {
                throw invalidTemporalValue(value, columnType, e);
            }
        }
        try {
            String dateTimeText = normalized;
            if (dateTimeText.length() == 10) {
                dateTimeText += " 00:00:00";
            }
            preparedStatement.setTimestamp(parameterIndex, Timestamp.valueOf(dateTimeText));
        } catch (IllegalArgumentException e) {
            throw invalidTemporalValue(value, columnType, e);
        }
    }

    private SQLException invalidTemporalValue(String value, String columnType, Exception cause) {
        return new SQLException("无法将日期时间值 \"" + value + "\" 转换为 " + columnType, cause);
    }

    private void executeImportBatch(PreparedStatement preparedStatement,
                                    String tableName,
                                    int batchStartRowNumber,
                                    BackgroundSqlTask backSqlTask) throws SQLException, TableImportException {
        try {
            preparedStatement.executeBatch();
            checkImportCancelled(backSqlTask);
        } catch (BatchUpdateException e) {
            if (backSqlTask != null && backSqlTask.isCancelled()) {
                throw new CancellationException("import cancelled");
            }
            int failedRowNumber = batchStartRowNumber + countBatchRowsBeforeFailure(e.getUpdateCounts());
            throw new TableImportException(
                    I18n.t(
                            "metadata.import.error.batch_row_failed",
                            "表\"%s\"第 %d 行导入失败：%s"
                    ).formatted(tableName, failedRowNumber, buildImportErrorMessage(e)),
                    e
            );
        } catch (SQLException e) {
            if (backSqlTask != null && backSqlTask.isCancelled()) {
                throw new CancellationException("import cancelled");
            }
            throw new TableImportException(
                    I18n.t(
                            "metadata.import.error.batch_failed",
                            "表\"%s\"从第 %d 行开始的批量导入失败：%s"
                    ).formatted(tableName, batchStartRowNumber, buildImportErrorMessage(e)),
                    e
            );
        }
    }

    private Map<String, Object> parseJsonImportRow(JSONObject jsonObject,
                                                   Map<String, String> sourceColumns) throws TableImportException {
        Map<String, Object> row = new LinkedHashMap<>();
        for (String key : jsonObject.keySet()) {
            String displayName = stripLeadingBom(key).trim();
            if (displayName.isBlank()) {
                throw new TableImportException(
                        I18n.t("metadata.import.error.blank_field_name", "存在空字段名，无法导入")
                );
            }
            String normalizedName = normalizeFieldName(displayName);
            sourceColumns.putIfAbsent(normalizedName, displayName);
            row.put(normalizedName, normalizeImportedValue(jsonObject.opt(key)));
        }
        return row;
    }

    private void closeStatementQuietly(PreparedStatement statement) {
        if (statement == null) {
            return;
        }
        try {
            statement.close();
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
    }

    private ArrayList<ColumnsInfo> loadImportColumns(Connect connect, String tableName) throws Exception {
        try (Connection conn = connectionService().getConnectionWithSessionInit(connect)) {
            return new ArrayList<>(platformResolver.metadata(connect).getColumns(conn, tableName));
        }
    }

    private PreparedStatement prepareImportStatement(Connection conn, String insertSql,
                                                     BackgroundSqlTask task) throws SQLException {
        if (task != null) {
            task.setFailedSql(insertSql);
        }
        return conn.prepareStatement(insertSql);
    }

    private String buildInsertSql(Connect connect, String tableName,
                                  List<ColumnsInfo> targetColumns) {
        List<String> columnNames = new ArrayList<>();
        List<String> placeholders = new ArrayList<>();
        for (ColumnsInfo column : targetColumns) {
            columnNames.add(SqlIdentifierUtil.quoteIdentifier(connect, column.getColName()));
            placeholders.add("?");
        }
        String quotedTable = SqlIdentifierUtil.quotePath(
                tableName, connect.getDbtype(), connect.getSqlmode());
        return "insert into " + quotedTable + "(" + String.join(",", columnNames) + ") values(" +
                String.join(",", placeholders) + ")";
    }

    private boolean isRequiredImportColumn(ColumnsInfo column) {
        if (column == null || GeneratedColumnPolicy.isGeneratedColumn(column)
                || column.isIsNullable() || column.isIsAutoincrement()) {
            return false;
        }
        String defaultType = column.getColDefType();
        if (defaultType != null && !defaultType.isBlank()) {
            return false;
        }
        String defaultValue = column.getColDef();
        return defaultValue == null || defaultValue.isBlank();
    }

    private boolean isAllBlankRow(List<String> row) {
        if (row == null || row.isEmpty()) {
            return true;
        }
        for (String value : row) {
            if (value != null && !value.isBlank()) {
                return false;
            }
        }
        return true;
    }

    private String normalizeFieldName(String value) {
        return stripLeadingBom(value).trim().toLowerCase(Locale.ROOT);
    }

    private String stripLeadingBom(String value) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }
        return value.charAt(0) == '\uFEFF' ? value.substring(1) : value;
    }

    private Object normalizeImportedValue(Object value) {
        if (value == null || value == JSONObject.NULL) {
            return null;
        }
        if (value instanceof JSONObject || value instanceof JSONArray) {
            return value.toString();
        }
        return value;
    }

    private String normalizeColumnType(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private boolean isTextImportColumnType(String columnType) {
        if (columnType == null || columnType.isEmpty()) {
            return false;
        }
        return columnType.startsWith("CHAR")
                || columnType.startsWith("NCHAR")
                || columnType.startsWith("VARCHAR")
                || columnType.startsWith("NVARCHAR")
                || columnType.startsWith("LVARCHAR")
                || columnType.startsWith("TEXT")
                || columnType.startsWith("CLOB")
                || columnType.startsWith("JSON")
                || columnType.startsWith("BSON");
    }

    private boolean isBinaryImportColumnType(String columnType) {
        return BinaryValueSupport.isBinaryTransferType(columnType);
    }

    private boolean isNumericImportColumnType(String columnType) {
        if (columnType == null || columnType.isEmpty()) {
            return false;
        }
        return columnType.startsWith("NUMBER")
                || columnType.startsWith("NUMERIC")
                || columnType.startsWith("DECIMAL")
                || columnType.startsWith("INTEGER")
                || columnType.startsWith("INT")
                || columnType.startsWith("TINYINT")
                || columnType.startsWith("SMALLINT")
                || columnType.startsWith("BIGINT")
                || columnType.startsWith("FLOAT")
                || columnType.startsWith("DOUBLE")
                || columnType.startsWith("REAL")
                || columnType.startsWith("SMALLFLOAT")
                || columnType.startsWith("SERIAL")
                || columnType.startsWith("BIGSERIAL")
                || columnType.startsWith("SERIAL8")
                || columnType.startsWith("MONEY");
    }

    private boolean isTemporalImportColumnType(String columnType) {
        if (columnType == null || columnType.isEmpty()) {
            return false;
        }
        return columnType.startsWith("DATE")
                || columnType.startsWith("TIME")
                || columnType.startsWith("DATETIME")
                || columnType.startsWith("TIMESTAMP");
    }

    private boolean shouldImportBlankAsNull(String columnType, String value) {
        if (value == null || !value.isBlank()) {
            return false;
        }
        return !isTextImportColumnType(columnType);
    }

    private boolean shouldTrimImportValue(String columnType) {
        return !isTextImportColumnType(columnType) && !isBinaryImportColumnType(columnType);
    }

    private boolean isNoLogDatabase(CatalogNode database) {
        return database != null
                && database.getDbLog() != null
                && "nolog".equalsIgnoreCase(database.getDbLog().trim());
    }

    private String formatImportProgress(int completedRows, int totalRows) {
        if (totalRows <= 0) {
            return Math.max(0, completedRows) + "/?";
        }
        int safeCompletedRows = Math.max(0, Math.min(completedRows, totalRows));
        return safeCompletedRows + "/" + totalRows;
    }

    private byte[] decodeBinaryImportValue(String value) throws SQLException {
        if (value == null) {
            return null;
        }
        if (value.regionMatches(true, 0, CSV_BINARY_PREFIX, 0, CSV_BINARY_PREFIX.length())) {
            String encoded = value.substring(CSV_BINARY_PREFIX.length());
            try {
                return Base64.getDecoder().decode(encoded);
            } catch (IllegalArgumentException e) {
                throw new SQLException("BYTE/BLOB 列内容不是有效的 Base64 数据", e);
            }
        }
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private void bindImportBinaryValue(PreparedStatement preparedStatement,
                                       int parameterIndex,
                                       String columnType,
                                       byte[] bytes) throws SQLException {
        if (JdbcRawValueSupport.isRawTypeName(columnType)) {
            preparedStatement.setString(parameterIndex, JdbcRawValueSupport.toHex(bytes));
        } else {
            preparedStatement.setBytes(parameterIndex, bytes);
        }
    }

    private int resolveImportSqlType(String columnType) {
        if (columnType == null || columnType.isEmpty()) {
            return Types.NULL;
        }
        if (isTextImportColumnType(columnType)) {
            return columnType.startsWith("CLOB") ? Types.CLOB : Types.VARCHAR;
        }
        if (isBinaryImportColumnType(columnType)) {
            if (columnType.startsWith("BLOB")) {
                return Types.BLOB;
            }
            return BinaryValueSupport.isScalarBinaryType(columnType)
                    ? Types.VARBINARY : Types.LONGVARBINARY;
        }
        if (columnType.startsWith("TINYINT")) {
            return Types.TINYINT;
        }
        if (columnType.startsWith("SMALLINT")) {
            return Types.SMALLINT;
        }
        if (columnType.startsWith("INTEGER") || columnType.startsWith("SERIAL")) {
            return Types.INTEGER;
        }
        if (columnType.startsWith("BIGINT") || columnType.startsWith("BIGSERIAL") || columnType.startsWith("SERIAL8")) {
            return Types.BIGINT;
        }
        if (columnType.startsWith("NUMBER") || columnType.startsWith("DECIMAL") || columnType.startsWith("NUMERIC") || columnType.startsWith("MONEY")) {
            return Types.DECIMAL;
        }
        if (columnType.startsWith("FLOAT") || columnType.startsWith("DOUBLE") || columnType.startsWith("REAL") || columnType.startsWith("SMALLFLOAT")) {
            return Types.DOUBLE;
        }
        if (columnType.startsWith("DATE")) {
            return Types.DATE;
        }
        if (columnType.startsWith("TIMESTAMP")
                && (columnType.contains("WITH TIME ZONE")
                || columnType.contains("WITH LOCAL TIME ZONE")
                || columnType.startsWith("TIMESTAMPTZ"))) {
            return Types.TIMESTAMP_WITH_TIMEZONE;
        }
        if (columnType.startsWith("DATETIME") || columnType.startsWith("TIMESTAMP")) {
            return Types.TIMESTAMP;
        }
        if (columnType.startsWith("BOOLEAN")) {
            return Types.BOOLEAN;
        }
        return Types.NULL;
    }

    private int countBatchRowsBeforeFailure(int[] updateCounts) {
        if (updateCounts == null || updateCounts.length == 0) {
            return 0;
        }
        int successCount = 0;
        for (int updateCount : updateCounts) {
            if (updateCount == Statement.EXECUTE_FAILED) {
                break;
            }
            successCount++;
        }
        return successCount;
    }

    private String buildImportErrorMessage(Throwable throwable) {
        if (throwable == null) {
            return "";
        }
        Throwable current = throwable;
        String bestMessage = "";
        while (current != null) {
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                bestMessage = message;
            }
            current = current.getCause();
        }
        if (!bestMessage.isBlank()) {
            return bestMessage;
        }
        Throwable root = throwable;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName();
    }

    private static void checkImportCancelled(BackgroundSqlTask backSqlTask) {
        if ((backSqlTask != null && backSqlTask.isCancelled()) || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("import cancelled");
        }
    }

    private void rollbackQuietly(Connection conn) {
        if (conn == null) {
            return;
        }
        try {
            conn.rollback();
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
    }

    private void restoreAutoCommitQuietly(Connection conn, boolean autoCommit) {
        if (conn == null) {
            return;
        }
        try {
            conn.setAutoCommit(autoCommit);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
    }

    private void showImportError(BackgroundSqlTask backSqlTask, String message) {
        if (backSqlTask != null && backSqlTask.isCancelled()) {
            return;
        }
        UserNotifiers.error(
                I18n.t("metadata.import.error.title", "导入数据失败"),
                message == null || message.isBlank()
                        ? I18n.t("metadata.import.error.unknown", "导入失败，请检查文件内容或数据库连接")
                        : message
        );
    }

    private ImportFileFormat resolveImportFormat(File file) throws TableImportException {
        String fileName = file.getName().toLowerCase(Locale.ROOT);
        if (fileName.endsWith(".csv")) {
            return ImportFileFormat.CSV;
        }
        if (fileName.endsWith(".json")) {
            return ImportFileFormat.JSON;
        }
        if (fileName.endsWith(".xlsx")) {
            return ImportFileFormat.XLSX;
        }
        throw new TableImportException(
                I18n.t("metadata.import.error.unsupported_file", "仅支持导入 CSV、JSON 或 XLSX 文件：%s")
                        .formatted(file.getName())
        );
    }

    private enum ImportFileFormat {
        CSV,
        JSON,
        XLSX
    }

    private static class CsvImportSchema {
        private final List<ColumnsInfo> targetColumns;
        private final List<Integer> sourceIndexes;

        private CsvImportSchema(List<ColumnsInfo> targetColumns, List<Integer> sourceIndexes) {
            this.targetColumns = targetColumns;
            this.sourceIndexes = sourceIndexes;
        }
    }

    private static class CsvRowStream implements AutoCloseable {
        private final PushbackReader reader;
        private boolean atFileStart = true;
        private int currentRowNumber = 0;

        private CsvRowStream(File file) throws Exception {
            this.reader = new PushbackReader(
                    new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)),
                    1
            );
        }

        private List<String> nextRow(BackgroundSqlTask backSqlTask) throws Exception {
            List<String> currentRow = new ArrayList<>();
            StringBuilder currentField = new StringBuilder();
            boolean inQuotes = false;
            int nextChar;
            while ((nextChar = reader.read()) != -1) {
                if ((currentField.length() & 63) == 0) {
                    checkImportCancelled(backSqlTask);
                }
                char currentChar = (char) nextChar;
                if (atFileStart) {
                    atFileStart = false;
                    if (currentChar == '\uFEFF') {
                        continue;
                    }
                }
                if (inQuotes) {
                    if (currentChar == '"') {
                        int escapedChar = reader.read();
                        if (escapedChar == '"') {
                            currentField.append('"');
                        } else {
                            inQuotes = false;
                            if (escapedChar != -1) {
                                reader.unread(escapedChar);
                            }
                        }
                    } else {
                        currentField.append(currentChar);
                    }
                    continue;
                }
                if (currentChar == '"') {
                    if (currentField.length() == 0) {
                        inQuotes = true;
                    } else {
                        currentField.append(currentChar);
                    }
                    continue;
                }
                if (currentChar == ',') {
                    currentRow.add(currentField.toString());
                    currentField.setLength(0);
                    continue;
                }
                if (currentChar == '\r') {
                    int lineFeed = reader.read();
                    if (lineFeed != '\n' && lineFeed != -1) {
                        reader.unread(lineFeed);
                    }
                    currentRow.add(currentField.toString());
                    currentRowNumber++;
                    return currentRow;
                }
                if (currentChar == '\n') {
                    currentRow.add(currentField.toString());
                    currentRowNumber++;
                    return currentRow;
                }
                currentField.append(currentChar);
            }
            if (inQuotes) {
                throw new TableImportException(
                        I18n.t("metadata.import.error.csv_quote_unclosed", "CSV 文件格式错误：存在未闭合的引号")
                );
            }
            if (currentField.length() > 0 || !currentRow.isEmpty()) {
                currentRow.add(currentField.toString());
                currentRowNumber++;
                return currentRow;
            }
            return null;
        }

        private int getCurrentRowNumber() {
            return currentRowNumber;
        }

        @Override
        public void close() throws Exception {
            reader.close();
        }
    }

    private static class JsonRowStream implements AutoCloseable {
        private final PushbackReader reader;
        private final JSONTokener tokener;
        private boolean initialized;
        private boolean arrayMode;
        private boolean finished;
        private int currentItemIndex;

        private JsonRowStream(File file) throws Exception {
            this.reader = new PushbackReader(
                    new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)),
                    1
            );
            int firstChar = reader.read();
            if (firstChar != -1 && firstChar != '\uFEFF') {
                reader.unread(firstChar);
            }
            this.tokener = new JSONTokener(reader);
        }

        private JSONObject nextObject(BackgroundSqlTask backSqlTask) throws Exception {
            checkImportCancelled(backSqlTask);
            Object rowObject;
            if (!initialized) {
                char first = tokener.nextClean();
                initialized = true;
                if (first == 0) {
                    finished = true;
                    return null;
                }
                if (first == '{') {
                    tokener.back();
                    rowObject = tokener.nextValue();
                    finished = true;
                } else if (first == '[') {
                    arrayMode = true;
                    char next = tokener.nextClean();
                    if (next == ']') {
                        finished = true;
                        return null;
                    }
                    tokener.back();
                    rowObject = tokener.nextValue();
                    consumeArraySeparator();
                } else {
                    throw new TableImportException(
                            I18n.t("metadata.import.error.json_root", "JSON 文件必须是对象数组或单个对象")
                    );
                }
            } else {
                if (finished) {
                    return null;
                }
                rowObject = tokener.nextValue();
                consumeArraySeparator();
            }
            currentItemIndex++;
            if (!(rowObject instanceof JSONObject jsonObject)) {
                throw new TableImportException(
                        I18n.t("metadata.import.error.json_row_object", "JSON 第 %d 项必须是对象").formatted(currentItemIndex)
                );
            }
            return jsonObject;
        }

        private void consumeArraySeparator() throws Exception {
            if (!arrayMode || finished) {
                return;
            }
            char separator = tokener.nextClean();
            if (separator == ',') {
                char next = tokener.nextClean();
                if (next == ']') {
                    finished = true;
                } else {
                    tokener.back();
                }
                return;
            }
            if (separator == ']') {
                finished = true;
                return;
            }
            throw new TableImportException(
                    I18n.t("metadata.import.error.json_root", "JSON 文件必须是对象数组或单个对象")
            );
        }

        @Override
        public void close() throws Exception {
            tokener.close();
        }
    }

    private static class TableImportException extends Exception {
        private TableImportException(String message) {
            super(message);
        }

        private TableImportException(String message, Throwable cause) {
            super(message, cause);
        }
    }


}
