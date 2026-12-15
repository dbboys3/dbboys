package com.dbboys.service;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DatabaseObjectVisibility;
import com.dbboys.core.DdlSink;
import com.dbboys.core.ForeignKeyDdlSplitter;
import com.dbboys.core.MetaObjectService;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.service.BackgroundSqlService;
import com.dbboys.infra.util.ConnectionPropertyUtil;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.Connect;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.Database;
import com.dbboys.model.ObjectList;
import com.dbboys.model.Schema;
import com.dbboys.model.Sql;
import com.dbboys.model.Table;
import com.dbboys.model.UpdateResult;
import javafx.concurrent.Task;
import java.io.File;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.LongConsumer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import static com.dbboys.service.ddl.DdlTextSupport.ensureTrailingNewline;

public class DatabaseService implements MetaObjectService {
    private static final Logger log = LogManager.getLogger(DatabaseService.class);
    private final DatabasePlatformResolver platformResolver;

    public DatabaseService() {
        this(com.dbboys.app.AppContext.get(DatabasePlatformResolver.class));
    }

    public DatabaseService(DatabasePlatformResolver platformResolver) {
        this.platformResolver = platformResolver;
    }

    public List<String> getStorageSpacesForCreateDatabase(Connect connect) throws SQLException {
        return platformResolver.metadata(connect).getStorageSpacesForCreateDatabase(connect.getConn());
    }

    public List<Database> getDatabases(Connect connect) throws SQLException {
        return platformResolver.metadata(connect).getDatabases(connect.getConn());
    }

    /** 三层目录模型：加载某个库节点下的模式列表（跨库时自动走租约重连）。 */
    public List<Schema> getSchemas(Connect connect, CatalogNode database) throws Exception {
        return withMetaSession(connect, database,
                conn -> platformResolver.metadata(connect).getSchemas(conn));
    }
    @Override
    public DdlFetcher ddlFetcher() {
        return (connect, conn, objectName) ->
                printDatabaseWithVisibility(conn, connect, objectName, null);
    }

    public String exportDatabaseDdl(Connect connect, CatalogNode database) throws Exception {
        return exportDatabaseDdl(connect, database, null);
    }

    public String exportDatabaseDdl(Connect connect, CatalogNode database, BiConsumer<Long, Long> progressListener) throws Exception {
        var platform = platformResolver.getPlatform(connect.getDbtype());
        if (platform != null && platform.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA
                && !(database instanceof com.dbboys.model.Schema)) {
            // DATABASE_SCHEMA 库节点：导出所有非系统模式
            return ensureTrailingNewline(exportAllSchemaDdl(connect, database, progressListener));
        }
        String bootstrap = buildBootstrapHeader(connect, database);
        return ensureTrailingNewline(bootstrap + withMetaSession(connect, database, conn ->
                withExportProgress(conn, connect, database.getName(), progressListener,
                        cb -> printDatabaseWithVisibility(
                                conn, connect, database.getName(), cb))));
    }

    /** 统计导出对象数并构造进度回调：先回报 (0,total)，总数未知（<=0）时退化为无回调。 */
    private <T> T withExportProgress(Connection conn, Connect connect, String databaseName,
                                     BiConsumer<Long, Long> progressListener,
                                     ExportWork<T> work) throws Exception {
        var ddlRepository = platformResolver.ddl(connect);
        long total = ddlRepository.countDatabaseExportItems(conn, databaseName);
        if (progressListener != null) {
            progressListener.accept(0L, total);
        }
        LongConsumer progressCallback = (progressListener != null && total > 0)
                ? completed -> progressListener.accept(completed, total)
                : null;
        return work.run(progressCallback);
    }

    @FunctionalInterface
    private interface ExportWork<T> {
        T run(LongConsumer progressCallback) throws Exception;
    }

    /** 导出数据库下所有非系统模式的 DDL（DATABASE_SCHEMA 模型库节点用）。 */
    private String exportAllSchemaDdl(Connect connect, CatalogNode database) throws Exception {
        return exportAllSchemaDdl(connect, database, null);
    }

    private String exportAllSchemaDdl(Connect connect, CatalogNode database, BiConsumer<Long, Long> progressListener) throws Exception {
        String bootstrap = buildBootstrapHeader(connect, database);
        StringBuilder result = new StringBuilder(bootstrap);
        List<Schema> schemas = getSchemas(connect, database);
        var platform = platformResolver.getPlatform(connect.getDbtype());
        List<Schema> exportSchemas = new ArrayList<>();
        for (Schema s : schemas) {
            if (platform == null || !platform.isSystemDatabase(s.getName())) {
                s.setParentDb(database.getName());
                exportSchemas.add(s);
            }
        }
        if (progressListener != null) {
            progressListener.accept(0L, (long) exportSchemas.size());
        }
        int idx = 0;
        for (Schema s : exportSchemas) {
            String schemaDdl = withMetaSession(connect, s,
                    conn -> printDatabaseWithVisibility(conn, connect, s.getName(), null));
            result.append(schemaDdl);
            idx++;
            if (progressListener != null) {
                progressListener.accept((long) idx, (long) exportSchemas.size());
            }
        }
        return result.toString();
    }

    private String buildBootstrapHeader(Connect connect, CatalogNode database) {
        try {
            var platform = platformResolver.getPlatform(connect.getDbtype());
            if (platform != null && platform.canCreateDatabase()) {
                return platform.buildBootstrapSql(database);
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    public DdlRepository.DatabaseDdlParts exportDatabaseDdlParts(Connect connect,
                                                                 CatalogNode database,
                                                                 BiConsumer<Long, Long> progressListener) throws Exception {
        var platform = platformResolver.getPlatform(connect.getDbtype());
        if (platform != null && platform.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA
                && !(database instanceof com.dbboys.model.Schema)) {
            // DATABASE_SCHEMA 库节点：汇总所有非系统模式的导出片段
            return separateForeignKeys(connect, withMetaSession(connect, database,
                    conn -> exportAllSchemaDdlParts(conn, connect, database.getName(), progressListener)));
        }
        return separateForeignKeys(connect, withMetaSession(connect, database, conn ->
                withExportProgress(conn, connect, database.getName(), progressListener,
                        cb -> exportDatabaseDdlPartsWithVisibility(
                                conn, connect, database.getName(), cb))));
    }

    /** 汇总 DATABASE_SCHEMA 库下所有非系统模式的导出片段（pre/post 分别拼接）。 */
    private DdlRepository.DatabaseDdlParts exportAllSchemaDdlParts(Connection conn, Connect connect,
                                                                   String databaseName,
                                                                   BiConsumer<Long, Long> progressListener) throws Exception {
        var platform = platformResolver.getPlatform(connect.getDbtype());
        List<Schema> schemas = platformResolver.metadata(connect).getSchemas(conn);
        List<Schema> exportSchemas = new ArrayList<>();
        for (Schema s : schemas) {
            if (platform == null || !platform.isSystemDatabase(s.getName())) {
                s.setParentDb(databaseName);
                exportSchemas.add(s);
            }
        }
        if (progressListener != null) {
            progressListener.accept(0L, (long) exportSchemas.size());
        }
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        int idx = 0;
        for (Schema s : exportSchemas) {
            var parts = exportDatabaseDdlPartsWithVisibility(
                    conn, connect, s.getName(), null);
            appendDdlPart(pre, parts.getPreDataSql());
            appendDdlPart(post, parts.getPostDataSql());
            idx++;
            if (progressListener != null) {
                progressListener.accept((long) idx, (long) exportSchemas.size());
            }
        }
        return new DdlRepository.DatabaseDdlParts(pre.toString(), post.toString());
    }

    private static void appendDdlPart(StringBuilder target, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (target.length() > 0) {
            target.append("\n\n");
        }
        target.append(text.strip());
    }

    public DdlRepository.DatabaseDdlParts exportDatabaseDdlPartsWithNewConnection(Connect connect,
                                                                                  CatalogNode database,
                                                                                  BiConsumer<Long, Long> progressListener) throws Exception {
        var platform = platformResolver.getPlatform(connect.getDbtype());
        boolean allSchemas = platform != null
                && platform.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA
                && !(database instanceof com.dbboys.model.Schema);
        Connect sessionConnect = buildDatabaseSessionConnect(connect, database);
        try (Connection conn = connectionService().getConnectionWithSessionInit(sessionConnect)) {
            if (allSchemas) {
                // DATABASE_SCHEMA 库节点：汇总所有非系统模式的导出片段
                return separateForeignKeys(sessionConnect,
                        exportAllSchemaDdlParts(conn, sessionConnect, database.getName(), progressListener));
            }
            return withExportProgress(conn, sessionConnect, database.getName(), progressListener,
                    cb -> separateForeignKeys(sessionConnect,
                            exportDatabaseDdlPartsWithVisibility(
                                    conn, sessionConnect, database.getName(), cb)));
        }
    }

    /**
     * 流式导出库 DDL：pre/post 片段逐段写 sink。全程复用同一个会话连接，不随对象数新增连接；
     * 外键拆分按产出块应用（方言默认整段输出时与 {@link #separateForeignKeys} 全量拆分等价）。
     */
    public void streamDatabaseDdlParts(Connect connect, CatalogNode database,
                                       com.dbboys.core.DdlSink preDataSink,
                                       com.dbboys.core.DdlSink postDataSink,
                                       BiConsumer<Long, Long> progressListener) throws Exception {
        var platform = platformResolver.getPlatform(connect.getDbtype());
        boolean allSchemas = platform != null
                && platform.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA
                && !(database instanceof com.dbboys.model.Schema);
        Connect sessionConnect = buildDatabaseSessionConnect(connect, database);
        try (Connection conn = connectionService().getConnectionWithSessionInit(sessionConnect)) {
            if (allSchemas) {
                // DATABASE_SCHEMA 库节点：逐模式导出直接写 sink，不再整库攒内存
                streamAllSchemaDdlParts(conn, sessionConnect, database.getName(),
                        preDataSink, postDataSink, progressListener);
                return;
            }
            DatabaseObjectVisibility visibility = captureVisibility(
                    conn, sessionConnect, database.getName());
            DdlSink visiblePre = visibility.filter(preDataSink);
            DdlSink visiblePost = visibility.filter(postDataSink);
            DdlSink preSink = foreignKeySplittingSink(
                    sessionConnect, visiblePre, visiblePost);
            var ddlRepository = platformResolver.ddl(sessionConnect);
            withExportProgress(conn, sessionConnect, database.getName(), progressListener,
                    cb -> {
                        ddlRepository.streamDatabaseDdlParts(conn, database.getName(),
                                preSink, visiblePost, cb);
                        return null;
                    });
        }
    }

    /** 汇总 DATABASE_SCHEMA 库下所有非系统模式的导出片段，逐模式写 sink（段间 "\n\n"，与 appendDdlPart 同口径）。 */
    private void streamAllSchemaDdlParts(Connection conn, Connect sessionConnect, String databaseName,
                                         com.dbboys.core.DdlSink preDataSink,
                                         com.dbboys.core.DdlSink postDataSink,
                                         BiConsumer<Long, Long> progressListener) throws Exception {
        var platform = platformResolver.getPlatform(sessionConnect.getDbtype());
        List<Schema> schemas = platformResolver.metadata(sessionConnect).getSchemas(conn);
        List<Schema> exportSchemas = new ArrayList<>();
        for (Schema s : schemas) {
            if (platform == null || !platform.isSystemDatabase(s.getName())) {
                exportSchemas.add(s);
            }
        }
        if (progressListener != null) {
            progressListener.accept(0L, (long) exportSchemas.size());
        }
        SeparatingDdlSink pre = new SeparatingDdlSink(preDataSink);
        SeparatingDdlSink post = new SeparatingDdlSink(postDataSink);
        int idx = 0;
        for (Schema s : exportSchemas) {
            DatabaseObjectVisibility visibility = captureVisibility(conn, sessionConnect, s.getName());
            DdlSink visiblePre = visibility.filter(pre);
            DdlSink visiblePost = visibility.filter(post);
            DdlSink schemaPre = foreignKeySplittingSink(
                    sessionConnect, visiblePre, visiblePost);
            platformResolver.ddl(sessionConnect)
                    .streamDatabaseDdlParts(conn, s.getName(), schemaPre, visiblePost, null);
            idx++;
            if (progressListener != null) {
                progressListener.accept((long) idx, (long) exportSchemas.size());
            }
        }
    }

    /** pre 块逐块拆分外键到 post；不支持拆分的库（SQLite）原样透传。 */
    private static com.dbboys.core.DdlSink foreignKeySplittingSink(
            Connect connect, com.dbboys.core.DdlSink preSink, com.dbboys.core.DdlSink postSink) {
        return com.dbboys.core.DdlSink.separatingForeignKeys(
                connect == null ? null : connect.getDbtype(), preSink, postSink);
    }

    private DatabaseObjectVisibility captureVisibility(Connection conn, Connect connect,
                                                       String databaseName) throws SQLException {
        DatabasePlatform platform = platformResolver.getPlatform(connect.getDbtype());
        return DatabaseObjectVisibility.capture(
                platformResolver.metadata(connect), platform, conn, databaseName);
    }

    private DdlRepository.DatabaseDdlParts exportDatabaseDdlPartsWithVisibility(
            Connection conn, Connect connect, String databaseName,
            LongConsumer progressCallback) throws Exception {
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        DatabaseObjectVisibility visibility = captureVisibility(conn, connect, databaseName);
        DdlSink visiblePre = visibility.filter(DdlSink.of(pre));
        DdlSink visiblePost = visibility.filter(DdlSink.of(post));
        DdlSink splitPre = foreignKeySplittingSink(connect, visiblePre, visiblePost);
        platformResolver.ddl(connect).streamDatabaseDdlParts(
                conn, databaseName, splitPre, visiblePost, progressCallback);
        return new DdlRepository.DatabaseDdlParts(pre.toString(), post.toString());
    }

    private String printDatabaseWithVisibility(Connection conn, Connect connect,
                                               String databaseName,
                                               LongConsumer progressCallback) throws Exception {
        DdlRepository.DatabaseDdlParts parts = exportDatabaseDdlPartsWithVisibility(
                conn, connect, databaseName, progressCallback);
        return parts.getPostDataSql().isBlank()
                ? parts.getPreDataSql()
                : parts.getPreDataSql() + "\n\n" + parts.getPostDataSql();
    }

    /** 段间插入 "\n\n" 并对每段 strip 的 sink（与 appendDdlPart 同口径）。 */
    private static final class SeparatingDdlSink implements com.dbboys.core.DdlSink {
        private final com.dbboys.core.DdlSink target;
        private boolean empty = true;

        private SeparatingDdlSink(com.dbboys.core.DdlSink target) {
            this.target = target;
        }

        @Override
        public void append(String text) {
            if (text == null || text.isBlank()) {
                return;
            }
            if (!empty) {
                target.append("\n\n");
            }
            target.append(text.strip());
            empty = false;
        }
    }

    /** 整库导出只把外键移到数据后；主键、唯一、CHECK 等保持在建表阶段。 */
    private static DdlRepository.DatabaseDdlParts separateForeignKeys(
            Connect connect,
            DdlRepository.DatabaseDdlParts parts) {
        if (connect == null || parts == null
                || !ForeignKeyDdlSplitter.supportsSeparatedForeignKeys(connect.getDbtype())) {
            return parts;
        }
        ForeignKeyDdlSplitter.Parts split = ForeignKeyDdlSplitter.split(
                parts.getPreDataSql(), parts.getPostDataSql());
        return new DdlRepository.DatabaseDdlParts(split.preDataSql(), split.postDataSql());
    }

    public List<Table> getUserTables(Connect connect, CatalogNode database) throws Exception {
        return withMetaSession(connect, database,
                conn -> platformResolver.metadata(connect).getUserTables(conn, database.getName()));
    }

    public List<Table> getUserTablesWithNewConnection(Connect connect, CatalogNode database) throws Exception {
        Connect sessionConnect = buildDatabaseSessionConnect(connect, database);
        try (Connection conn = connectionService().getConnectionWithSessionInit(sessionConnect)) {
            return platformResolver.metadata(sessionConnect).getUserTables(conn, database.getName());
        }
    }

    private Connect buildDatabaseSessionConnect(Connect connect, CatalogNode database) {
        Connect sessionConnect = new Connect(connect);
        if (database == null) {
            return sessionConnect;
        }
        // 三层目录模型：模式节点的目标库 = catalog 记所属库、sessionCatalog 记模式
        String parentDb = (database instanceof Schema s) ? s.getParentDb() : null;
        if (parentDb != null && !parentDb.isBlank()) {
            sessionConnect.setCatalog(parentDb);
            sessionConnect.setSessionCatalog(database.getName());
        } else {
            platformResolver.requirePlatform(sessionConnect).connection().setSessionCatalog(sessionConnect, database.getName());
        }
        ConnectionPropertyUtil.applySupportedConnectionProperty(
                connectionService(),
                platformResolver,
                sessionConnect,
                "DB_LOCALE",
                database.getDbLocale()
        );
        if (database.getDbLog() != null && "nolog".equalsIgnoreCase(database.getDbLog().trim())) {
            ConnectionPropertyUtil.applySupportedConnectionProperty(
                    connectionService(),
                    platformResolver,
                    sessionConnect,
                    "IFX_ISOLATION_LEVEL",
                    ""
            );
        }
        return sessionConnect;
    }

    /**
     * 数据库节点只需要解析库/模式并返回固定数量的文件夹槽位。
     * 数量和大小由 {@link #loadObjectDetails(Connect, Connection, String)} 单独加载。
     */
    @Override
    public ObjectList loadObjects(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        var platform = platformResolver.requirePlatform(connect);
        ObjectList objectList = new ObjectList();
        objectList.setSuccess(false);

        CatalogNode database = repo.getDatabaseInfo(conn, databaseName);
        objectList.setInfo(database);
        if (database == null) {
            return objectList;
        }

        List<String> slots = new ArrayList<>();
        if (platform.supportsSystemTablesFolder()) {
            slots.add("");
        }
        slots.add(""); // tables
        slots.add(""); // views
        slots.add(""); // indexes
        if (platform.supportsSequencesFolder()) {
            slots.add("");
        }
        if (platform.supportsSynonymsFolder()) {
            slots.add("");
        }
        slots.add(""); // triggers
        if (platform.supportsFunctionsFolder()) {
            slots.add("");
        }
        if (platform.supportsProceduresFolder()) {
            slots.add("");
        }
        if (platform.supportsPackages()) {
            slots.add("");
        }
        if (platform.supportsObjectTypesFolder()) {
            slots.add("");
        }
        if (platform.supportsObjectQueuesFolder()) {
            slots.add("");
        }
        if (platform.supportsSchedulerJobsFolder()) {
            slots.add("");
        }
        if (platform.supportsRecycleBinFolder()) {
            slots.add("");
        }
        objectList.setItems(slots);
        objectList.setSuccess(true);
        return objectList;
    }

    @Override
    public ObjectList loadObjectDetails(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<String> result = new ArrayList<>();
        objectList.setItems(result);
        objectList.setSuccess(false);

        CatalogNode database = repo.getDatabaseInfo(conn, databaseName);
        objectList.setInfo(database);

        boolean filterType = repo.hasSysProcTypeColumn(conn);
        var platform = platformResolver.requirePlatform(connect);

        // 只显示文件夹、不统计数量和大小：跳过全部 count/size 字典查询（顺序与下方逐项统计一致）。
        if (!platform.showObjectCountsOnExpand()) {
            if (platform.supportsSystemTablesFolder()) {
                result.add("");
            }
            result.add(""); // 表
            result.add(""); // 视图
            result.add(""); // 索引
            if (platform.supportsSequencesFolder()) {
                result.add("");
            }
            if (platform.supportsSynonymsFolder()) {
                result.add("");
            }
            result.add(""); // 触发器
            result.add(""); // 函数
            result.add(""); // 存储过程
            if (platform.supportsPackages()) {
                result.add("");
            }
            if (platform.supportsObjectTypesFolder()) {
                result.add("");
            }
            if (platform.supportsObjectQueuesFolder()) {
                result.add("");
            }
            if (platform.supportsSchedulerJobsFolder()) {
                result.add("");
            }
            if (platform.supportsRecycleBinFolder()) {
                result.add("");
            }
            objectList.setSuccess(true);
            return objectList;
        }

        if (platform.supportsSystemTablesFolder()) {
            int sysCount = repo.getSystemTablesCount(conn, databaseName);
            String sysSize = repo.getSystemTablesSize(conn, databaseName);
            result.add(sysSize == null ? (sysCount + "个") : (sysCount + "个/" + sysSize));
        }

        int tableCount = repo.getUserTablesCount(conn, databaseName);
        String tableSize = repo.getUserTablesSize(conn, databaseName);
        result.add(tableSize == null ? (tableCount + "个") : (tableCount + "个/" + tableSize));

        int viewCount = repo.getViewCount(conn, databaseName);
        result.add(viewCount + "个");

        int indexCount = repo.getIndexCount(conn, databaseName);
        String indexSize = repo.getIndexSize(conn, databaseName);
        result.add(indexSize == null ? (indexCount + "个") : (indexCount + "个/" + indexSize));

        if (platform.supportsSequencesFolder()) {
            result.add(repo.getSequenceCount(conn, databaseName) + "个");
        }

        if (platform.supportsSynonymsFolder()) {
            result.add(repo.getSynonymCount(conn, databaseName) + "个");
        }

        int triggerCount = repo.getTriggerCount(conn, databaseName);
        result.add(triggerCount + "个");

        int funcCount = repo.getFunctionCount(conn, filterType, databaseName);
        result.add(funcCount + "个");

        int procCount = repo.getProcedureCount(conn, filterType, databaseName);
        result.add(procCount + "个");

        if (platform.supportsPackages()) {
            int pkgCount = repo.getPackageCount(conn);
            result.add(pkgCount + "个");
        }
        if (platform.supportsObjectTypesFolder()) {
            result.add(repo.getObjectTypeCount(conn, databaseName) + "个");
        }
        if (platform.supportsObjectQueuesFolder()) {
            result.add(repo.getQueueCount(conn, databaseName) + "个");
        }
        if (platform.supportsSchedulerJobsFolder()) {
            result.add(repo.getSchedulerJobCount(conn, databaseName) + "个");
        }
        if (platform.supportsRecycleBinFolder()) {
            result.add(repo.getRecycleBinCount(conn) + "个");
        }

        objectList.setSuccess(true);
        return objectList;
    }

    public void updateStatistics(Connect connect, String sql, Runnable onSucceededUi) {
        executeObjectSql(connect, sql, onSucceededUi);
    }

    public void importSqlScript(Connect connect, File file, Runnable onSucceededUi) {
        if (connect == null || file == null) {
            return;
        }

        BackgroundSqlTask backSqlTask = new BackgroundSqlTask();
        String importSummary = I18n.t("metadata.import_sql.task.summary", "导入SQL脚本 %s")
                .formatted(file.getName());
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
                backSqlTask.setProgress(formatImportSqlExecuted(0));
                BackgroundSqlService.backSqlTaskList.add(backSqlTask);
                BackgroundSqlService.updateBackSqlUIOnStart();

                try {
                    String scriptText = readSqlScript(file);
                    if (scriptText.isBlank()) {
                        throw new IOException(I18n.t("metadata.import_sql.error.empty_file", "SQL脚本为空：%s")
                                .formatted(file.getName()));
                    }

                    int affectedRows = executeSqlScript(
                            connect, scriptText, file.getName(), backSqlTask);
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
                    logImportSqlError(connect, file, backSqlTask, e);
                    BackgroundSqlService.handleBackgroundSqlError(backSqlTask, e);
                    throw e;
                } catch (Exception e) {
                    logImportSqlError(connect, file, backSqlTask, e);
                    String message = e.getMessage();
                    if (message == null || message.isBlank()) {
                        message = I18n.t("metadata.import_sql.error.unknown", "导入SQL脚本失败，请检查脚本内容或数据库连接");
                    }
                    showImportError(message);
                    throw e;
                } finally {
                    backSqlTask.setStmt(null);
                    backSqlTask.setConnection(null);
                    BackgroundSqlService.backSqlTaskList.remove(backSqlTask);
                    BackgroundSqlService.updateBackSqlUIOnFinish();
                }
            }
        };

        bgTask.setOnSucceeded(event -> {
            if (onSucceededUi != null) {
                onSucceededUi.run();
            }
        });
        backSqlTask.setCancelAction(() -> bgTask.cancel(true));
        backSqlTask.setFuture(BackgroundSqlService.backSqlExecutor.submit(bgTask));
    }

    public int importSqlScriptSync(Connect connect, File file, BackgroundSqlTask backSqlTask) throws Exception {
        if (connect == null || file == null) {
            return 0;
        }

        BackgroundSqlTask effectiveTask = backSqlTask == null ? new BackgroundSqlTask() : backSqlTask;
        try {
            String scriptText = readSqlScript(file);
            if (scriptText.isBlank()) {
                throw new IOException(I18n.t("metadata.import_sql.error.empty_file", "SQL脚本为空：%s")
                        .formatted(file.getName()));
            }

            return executeSqlScript(connect, scriptText, file.getName(), effectiveTask);
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            logSynchronousImportSqlError(connect, file, effectiveTask, e);
            throw e;
        }
    }

    private int executeSqlScript(Connect connect,
                                 String scriptText,
                                 String scriptName,
                                 BackgroundSqlTask backSqlTask) throws Exception {
        checkImportSqlCancelled(backSqlTask);
        AtomicInteger executedCount = new AtomicInteger();
        AtomicInteger totalStatements = new AtomicInteger(-1);
        SqlParser parser = SqlParserSelector.resolve(platformResolver, connect, null);
        Future<Integer> countFuture = startImportSqlCountTask(
                connect,
                scriptText,
                backSqlTask,
                executedCount,
                totalStatements,
                parser
        );
        try {
            return executeStatements(
                    connect,
                    parser,
                    scriptText,
                    scriptName,
                    backSqlTask,
                    executedCount,
                    totalStatements
            );
        } finally {
            if (!countFuture.isDone()) {
                countFuture.cancel(true);
            }
        }
    }

    private Future<Integer> startImportSqlCountTask(Connect connect,
                                                    String scriptText,
                                                    BackgroundSqlTask backSqlTask,
                                                    AtomicInteger executedCount,
                                                    AtomicInteger totalStatements,
                                                    SqlParser parser) {
        return BackgroundSqlService.backSqlExecutor.submit(() -> {
            try {
                int count = SqlImportStatementWalker.walk(
                        platformResolver,
                        connect,
                        parser,
                        scriptText,
                        () -> isImportSqlCancelled(backSqlTask),
                        (statement, multiLineSql) -> 1);
                int safeTotal = Math.max(0, count);
                totalStatements.set(safeTotal);
                if (safeTotal > 0) {
                    BackgroundSqlService.updateTaskProgress(
                            backSqlTask,
                            formatImportSqlProgress(executedCount.get(), safeTotal)
                    );
                }
                return safeTotal;
            } catch (CancellationException e) {
                throw e;
            } catch (Exception e) {
                log.warn("failed to count import sql statements", e);
                return -1;
            }
        });
    }

    private int executeStatements(Connect connect,
                                  SqlParser parser,
                                  String scriptText,
                                  String scriptName,
                                  BackgroundSqlTask backSqlTask,
                                  AtomicInteger executedCount,
                                  AtomicInteger totalStatements) throws Exception {
        try (Connection conn = connectionService().getConnectionWithSessionInit(connect)) {
            if (conn == null) {
                throw new IOException(I18n.t("metadata.import_sql.error.unknown", "导入SQL脚本失败，请检查脚本内容或数据库连接"));
            }
            backSqlTask.setConnection(conn);

            int affectedRows = SqlImportStatementWalker.walk(
                    platformResolver,
                    connect,
                    parser,
                    scriptText,
                    () -> isImportSqlCancelled(backSqlTask),
                    (statement, multiLineSql) -> {
                        int affected = executeSingleStatement(
                                connect, conn, statement, backSqlTask, multiLineSql);
                        updateImportSqlProgress(
                                backSqlTask,
                                executedCount.incrementAndGet(),
                                totalStatements.get());
                        return affected;
                    });
            if (executedCount.get() == 0) {
                throw new IOException(I18n.t("metadata.import_sql.error.no_statements", "SQL脚本中没有可执行语句：%s")
                        .formatted(scriptName));
            }
            return affectedRows;
        }
    }

    private int executeSingleStatement(Connect connect, Connection conn,
                                       String sql, BackgroundSqlTask backSqlTask,
                                       boolean multiLineSql) throws Exception {
        String upper = sql.stripLeading().toUpperCase();
        if (isGbaseTrigger(connect, upper)) {
            sql = sql.stripTrailing();
            if (!sql.endsWith(";")) {
                sql += ";";
            }
            log.info("GBase trigger import SQL:\n{}", sql);
        } else if (!(upper.startsWith("BEGIN") || upper.startsWith("DECLARE")) && sql.endsWith(";")) {
            sql = sql.substring(0, sql.length() - 1).trim();
        }
        if (multiLineSql) {
            try (Statement stmt = conn.createStatement()) {
                backSqlTask.setStmt(stmt);
                boolean hasResultSet = stmt.execute(sql);
                if (hasResultSet) {
                    try (ResultSet ignored = stmt.getResultSet()) {
                        // Consume and close result sets; import script runs headlessly.
                    }
                }
                int count = stmt.getUpdateCount();
                return Math.max(count, 0);
            } catch (SQLException e) {
                backSqlTask.setSql(sql);
                throw e;
            } finally {
                backSqlTask.setStmt(null);
            }
        }
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            backSqlTask.setStmt(stmt);
            boolean hasResultSet = stmt.execute();
            if (hasResultSet) {
                try (ResultSet ignored = stmt.getResultSet()) {
                    // Consume and close result sets; import script runs headlessly.
                }
            }
            int count = stmt.getUpdateCount();
            return Math.max(count, 0);
        } catch (SQLException e) {
            backSqlTask.setSql(sql);
            throw e;
        } finally {
            backSqlTask.setStmt(null);
        }
    }

    private static boolean isGbaseTrigger(Connect connect, String upperSql) {
        if (connect == null || upperSql == null
                || !"GBASE 8S".equalsIgnoreCase(connect.getDbtype())) {
            return false;
        }
        return upperSql.contains("CREATE TRIGGER")
                || upperSql.contains("CREATE OR REPLACE TRIGGER");
    }

    private void checkImportSqlCancelled(BackgroundSqlTask backSqlTask) {
        if (isImportSqlCancelled(backSqlTask)) {
            throw new CancellationException("import sql script cancelled");
        }
    }

    private static boolean isImportSqlCancelled(BackgroundSqlTask backSqlTask) {
        return (backSqlTask != null && backSqlTask.isCancelled())
                || Thread.currentThread().isInterrupted();
    }

    private String readSqlScript(File file) throws IOException {
        byte[] bytes = Files.readAllBytes(file.toPath());
        if (bytes.length == 0) {
            return "";
        }

        Charset bomCharset = detectBomCharset(bytes);
        if (bomCharset != null) {
            if (!StandardCharsets.UTF_8.equals(bomCharset)) {
                throw new IOException(I18n.t(
                        "metadata.import_sql.error.not_utf8",
                        "SQL脚本不是UTF-8编码，请先转为UTF-8后再导入：%s"
                ).formatted(file.getName()));
            }
        }

        try {
            return decodeUtf8Script(bytes);
        } catch (CharacterCodingException e) {
            throw new IOException(I18n.t(
                    "metadata.import_sql.error.not_utf8",
                    "SQL脚本不是UTF-8编码，请先转为UTF-8后再导入：%s"
            ).formatted(file.getName()), e);
        }
    }

    private Charset detectBomCharset(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return StandardCharsets.UTF_8;
        }
        if (bytes.length >= 2
                && (bytes[0] & 0xFF) == 0xFE
                && (bytes[1] & 0xFF) == 0xFF) {
            return StandardCharsets.UTF_16BE;
        }
        if (bytes.length >= 2
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xFE) {
            return StandardCharsets.UTF_16LE;
        }
        return null;
    }

    private String decodeUtf8Script(byte[] bytes) throws CharacterCodingException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder();
        return stripLeadingBom(decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString());
    }

    private String stripLeadingBom(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.charAt(0) == '\uFEFF' ? text.substring(1) : text;
    }

    private String formatImportSqlExecuted(int executedCount) {
        int safeExecutedCount = Math.max(0, executedCount);
        return I18n.t("metadata.import_sql.task.executed", "已执行 %d 条").formatted(safeExecutedCount);
    }

    private void updateImportSqlProgress(BackgroundSqlTask backSqlTask, int executedCount, int totalStatements) {
        if (totalStatements > 0) {
            BackgroundSqlService.updateTaskProgress(backSqlTask, formatImportSqlProgress(executedCount, totalStatements));
            return;
        }
        BackgroundSqlService.updateTaskProgress(backSqlTask, formatImportSqlExecuted(executedCount));
    }

    private String formatImportSqlProgress(int executedCount, int totalStatements) {
        int safeExecutedCount = Math.max(0, executedCount);
        int safeTotalStatements = Math.max(safeExecutedCount, Math.max(0, totalStatements));
        return safeExecutedCount + "/" + safeTotalStatements;
    }

    private void logImportSqlError(Connect connect, File file,
                                   BackgroundSqlTask task, Exception e) {
        String connectName = connect == null ? "" : connect.getName();
        String databaseName = connect == null ? "" : connect.getEffectiveCatalog();
        String fileName = file == null ? "" : file.getAbsolutePath();
        String failedSql = task == null || task.getSql() == null ? "" : task.getSql();
        String sqlState = "";
        int errorCode = 0;
        Throwable current = e;
        while (current != null) {
            if (current instanceof SQLException sqlException) {
                sqlState = sqlException.getSQLState();
                errorCode = sqlException.getErrorCode();
                break;
            }
            current = current.getCause();
        }
        log.error(
                "Import SQL script failed. connect={}, database={}, file={}, sqlState={}, errorCode={}, failedSql=\n{}",
                connectName,
                databaseName,
                fileName,
                sqlState,
                errorCode,
                failedSql,
                e
        );
    }

    private void logSynchronousImportSqlError(Connect connect,
                                              File file,
                                              BackgroundSqlTask task,
                                              Exception e) {
        String connectName = connect == null ? "" : connect.getName();
        String driver = connect == null ? "" : connect.getDbtype();
        String catalog = connect == null ? "" : connect.getCatalog();
        String sessionCatalog = connect == null ? "" : connect.getSessionCatalog();
        String fileName = file == null ? "" : file.getAbsolutePath();
        String failedSql = task == null || task.getSql() == null ? "" : task.getSql();
        String sqlState = "";
        int errorCode = 0;
        Throwable current = e;
        while (current != null) {
            if (current instanceof SQLException sqlException) {
                sqlState = sqlException.getSQLState();
                errorCode = sqlException.getErrorCode();
                break;
            }
            current = current.getCause();
        }
        log.error(
                "Synchronous SQL import failed. connect={}, driver={}, catalog={}, sessionCatalog={}, file={}, sqlState={}, errorCode={}, failedSql={}",
                connectName,
                driver,
                catalog,
                sessionCatalog,
                fileName,
                sqlState,
                errorCode,
                failedSql,
                e
        );
    }

    private void showImportError(String message) {
        UserNotifiers.error(
                I18n.t("metadata.import_sql.error.title", "导入SQL脚本失败"),
                message
        );
    }
}
