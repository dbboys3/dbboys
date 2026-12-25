package com.dbboys.service;

import com.dbboys.core.PlatformCapability;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.ConnectionService;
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
import com.dbboys.infra.util.TextFileDecoder;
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
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import static com.dbboys.service.ddl.DdlTextSupport.ensureTrailingNewline;

public class DatabaseService extends AbstractMetaObjectService {
    private static final Logger log = LogManager.getLogger(DatabaseService.class);
    private static final Pattern SCRIPT_CREATE_DATABASE_PATTERN = Pattern.compile(
            "(?is)^create\\s+database\\s+(?:if\\s+not\\s+exists\\s+)?(\"[^\"]+\"|`[^`]+`|[^\\s;]+)");
    private static final Pattern SCRIPT_DATABASE_COMMAND_PATTERN = Pattern.compile(
            "(?is)^database\\s+(\"[^\"]+\"|`[^`]+`|[^\\s;]+)\\s*;?$");
    private static final Pattern SCRIPT_DB_LOCALE_PATTERN = Pattern.compile(
            "(?im)^\\s*--\\s*DB_LOCALE\\s*=\\s*(\\S+)\\s*$");
    private static final String SCRIPT_IMPORT_SYSTEM_DATABASE = "sysmaster";
    private static final int SCRIPT_BOOTSTRAP_SCAN_LINES = 20;
    static final long SCRIPT_STREAM_THRESHOLD_BYTES = 32L * 1024 * 1024;

    private final DatabasePlatformResolver platformResolver;

    public DatabaseService(ConnectionService connectionService, MetadataReferenceService metadataReferenceService,
                      DatabasePlatformResolver platformResolver) {
        super(connectionService, metadataReferenceService);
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
        return getSchemas(connect, database, true);
    }

    public List<Schema> getSchemas(Connect connect, CatalogNode database, boolean includeSizes) throws Exception {
        return withMetaSession(connect, database,
                conn -> platformResolver.metadata(connect).getSchemas(conn, includeSizes));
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
            if (platform != null && platform.has(PlatformCapability.CAN_CREATE_DATABASE)) {
                return platform.buildBootstrapSql(database);
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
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
        if (platform.has(PlatformCapability.SUPPORTS_SYSTEM_TABLES_FOLDER)) {
            slots.add("");
        }
        slots.add(""); // tables
        slots.add(""); // views
        slots.add(""); // indexes
        if (platform.has(PlatformCapability.SUPPORTS_SEQUENCES_FOLDER)) {
            slots.add("");
        }
        if (platform.has(PlatformCapability.SUPPORTS_SYNONYMS_FOLDER)) {
            slots.add("");
        }
        slots.add(""); // triggers
        if (platform.has(PlatformCapability.SUPPORTS_FUNCTIONS_FOLDER)) {
            slots.add("");
        }
        if (platform.has(PlatformCapability.SUPPORTS_PROCEDURES_FOLDER)) {
            slots.add("");
        }
        if (platform.has(PlatformCapability.SUPPORTS_PACKAGES)) {
            slots.add("");
        }
        if (platform.has(PlatformCapability.SUPPORTS_OBJECT_TYPES_FOLDER)) {
            slots.add("");
        }
        if (platform.has(PlatformCapability.SUPPORTS_OBJECT_QUEUES_FOLDER)) {
            slots.add("");
        }
        if (platform.has(PlatformCapability.SUPPORTS_SCHEDULER_JOBS_FOLDER)) {
            slots.add("");
        }
        if (platform.has(PlatformCapability.SUPPORTS_RECYCLE_BIN_FOLDER)) {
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
        objectList.setSuccess(false);

        CatalogNode database = repo.getDatabaseInfo(conn, databaseName);
        objectList.setInfo(database);
        objectList.setItems(collectObjectFolderCounts(connect, conn, databaseName));
        objectList.setSuccess(true);
        return objectList;
    }

    /**
     * Loads all object-folder counts in one metadata session. The tree uses this
     * after creating the folder rows so opening a schema does not open a separate
     * connection for every folder type.
     */
    public ObjectList loadObjectFolderCounts(Connect connect, CatalogNode database) throws Exception {
        return withDedicatedMetaSession(connect, database, conn -> {
            ObjectList objectList = new ObjectList();
            objectList.setItems(collectObjectFolderCounts(connect, conn, database.getName()));
            objectList.setSuccess(true);
            return objectList;
        });
    }

    /**
     * Loads object-folder counts in one metadata session and reports each value
     * as soon as it is ready. Counts are emitted first; heavier folder sizes are
     * appended later through the same folder index.
     */
    public void loadObjectFolderCountsProgressively(Connect connect,
                                                    CatalogNode database,
                                                    BiConsumer<Integer, String> onCount) throws Exception {
        withDedicatedMetaSession(connect, database, conn -> {
            collectObjectFolderCounts(connect, conn, database.getName(), onCount, true);
            return null;
        });
    }

    private List<String> collectObjectFolderCounts(Connect connect,
                                                   Connection conn,
                                                   String databaseName) throws SQLException {
        List<String> result = new ArrayList<>();
        collectObjectFolderCounts(connect, conn, databaseName, (index, description) -> {
            while (result.size() <= index) {
                result.add("");
            }
            result.set(index, description == null ? "" : description);
        }, false);
        return result;
    }

    private void collectObjectFolderCounts(Connect connect,
                                           Connection conn,
                                           String databaseName,
                                           BiConsumer<Integer, String> onUpdate,
                                           boolean tolerateFailures) throws SQLException {
        var repo = platformResolver.metadata(connect);
        repo.withMetadataReadScope(conn, () -> {
            List<String> descriptions = new ArrayList<>();
            var platform = platformResolver.requirePlatform(connect);

            int systemIndex = -1;
            if (platform.has(PlatformCapability.SUPPORTS_SYSTEM_TABLES_FOLDER)) {
                systemIndex = descriptions.size();
                descriptions.add(resolveFolderCount(systemIndex, onUpdate, tolerateFailures,
                        () -> repo.getSystemTablesCount(conn, databaseName) + "个"));
            }

            int tableIndex = descriptions.size();
            descriptions.add(resolveFolderCount(tableIndex, onUpdate, tolerateFailures,
                    () -> repo.getUserTablesCount(conn, databaseName) + "个"));

            int viewIndex = descriptions.size();
            descriptions.add(resolveFolderCount(viewIndex, onUpdate, tolerateFailures,
                    () -> repo.getViewCount(conn, databaseName) + "个"));

            int indexIndex = descriptions.size();
            descriptions.add(resolveFolderCount(indexIndex, onUpdate, tolerateFailures,
                    () -> repo.getIndexCount(conn, databaseName) + "个"));

            if (platform.has(PlatformCapability.SUPPORTS_SEQUENCES_FOLDER)) {
                int sequenceIndex = descriptions.size();
                descriptions.add(resolveFolderCount(sequenceIndex, onUpdate, tolerateFailures,
                        () -> repo.getSequenceCount(conn, databaseName) + "个"));
            }

            if (platform.has(PlatformCapability.SUPPORTS_SYNONYMS_FOLDER)) {
                int synonymIndex = descriptions.size();
                descriptions.add(resolveFolderCount(synonymIndex, onUpdate, tolerateFailures,
                        () -> repo.getSynonymCount(conn, databaseName) + "个"));
            }

            int triggerIndex = descriptions.size();
            descriptions.add(resolveFolderCount(triggerIndex, onUpdate, tolerateFailures,
                    () -> repo.getTriggerCount(conn, databaseName) + "个"));

            boolean filterType = repo.hasSysProcTypeColumn(conn);
            int functionIndex = descriptions.size();
            descriptions.add(resolveFolderCount(functionIndex, onUpdate, tolerateFailures,
                    () -> repo.getFunctionCount(conn, filterType, databaseName) + "个"));

            int procedureIndex = descriptions.size();
            descriptions.add(resolveFolderCount(procedureIndex, onUpdate, tolerateFailures,
                    () -> repo.getProcedureCount(conn, filterType, databaseName) + "个"));

            if (platform.has(PlatformCapability.SUPPORTS_PACKAGES)) {
                int packageIndex = descriptions.size();
                descriptions.add(resolveFolderCount(packageIndex, onUpdate, tolerateFailures,
                        () -> repo.getPackageCount(conn, databaseName) + "个"));
            }
            if (platform.has(PlatformCapability.SUPPORTS_OBJECT_TYPES_FOLDER)) {
                int typeIndex = descriptions.size();
                descriptions.add(resolveFolderCount(typeIndex, onUpdate, tolerateFailures,
                        () -> repo.getObjectTypeCount(conn, databaseName) + "个"));
            }
            if (platform.has(PlatformCapability.SUPPORTS_OBJECT_QUEUES_FOLDER)) {
                int queueIndex = descriptions.size();
                descriptions.add(resolveFolderCount(queueIndex, onUpdate, tolerateFailures,
                        () -> repo.getQueueCount(conn, databaseName) + "个"));
            }
            if (platform.has(PlatformCapability.SUPPORTS_SCHEDULER_JOBS_FOLDER)) {
                int jobIndex = descriptions.size();
                descriptions.add(resolveFolderCount(jobIndex, onUpdate, tolerateFailures,
                        () -> repo.getSchedulerJobCount(conn, databaseName) + "个"));
            }
            if (platform.has(PlatformCapability.SUPPORTS_RECYCLE_BIN_FOLDER)) {
                int recycleIndex = descriptions.size();
                descriptions.add(resolveFolderCount(recycleIndex, onUpdate, tolerateFailures,
                        () -> repo.getRecycleBinCount(conn) + "个"));
            }

            boolean needSystemSize = systemIndex >= 0
                    && hasNonZeroFolderCount(descriptions, systemIndex);
            boolean needTableSize = tableIndex >= 0
                    && hasNonZeroFolderCount(descriptions, tableIndex);
            if (needSystemSize || needTableSize) {
                try {
                    var tableSizes = repo.getTableFolderSizes(conn, databaseName);
                    if (tableSizes != null) {
                        if (needSystemSize) {
                            enrichFolderSize(descriptions, systemIndex, onUpdate, tolerateFailures,
                                    tableSizes::systemTablesSize);
                        }
                        if (needTableSize) {
                            enrichFolderSize(descriptions, tableIndex, onUpdate, tolerateFailures,
                                    tableSizes::userTablesSize);
                        }
                    }
                } catch (SQLException e) {
                    if (!tolerateFailures) {
                        throw e;
                    }
                    log.warn("Failed to load table-folder sizes", e);
                }
            }
            if (hasNonZeroFolderCount(descriptions, indexIndex)) {
                enrichFolderSize(descriptions, indexIndex, onUpdate, tolerateFailures,
                        () -> repo.getIndexSize(conn, databaseName));
            }
            return null;
        });
    }

    private static boolean hasNonZeroFolderCount(List<String> descriptions, int index) {
        if (index < 0 || index >= descriptions.size()) {
            return false;
        }
        String description = descriptions.get(index);
        if (description == null || description.isBlank()) {
            return false;
        }
        int unit = description.indexOf('个');
        if (unit < 0) {
            return true;
        }
        try {
            return Long.parseLong(description.substring(0, unit).trim()) != 0;
        } catch (NumberFormatException ignored) {
            return true;
        }
    }

    private String resolveFolderCount(int index,
                                      BiConsumer<Integer, String> onUpdate,
                                      boolean tolerateFailures,
                                      FolderCountSupplier supplier) throws SQLException {
        try {
            String description = supplier.get();
            if (description == null) {
                description = "";
            }
            notifyFolderCount(onUpdate, index, description);
            return description;
        } catch (SQLException e) {
            if (!tolerateFailures) {
                throw e;
            }
            log.warn("Failed to load object-folder count at index {}", index, e);
            notifyFolderCount(onUpdate, index, "");
            return "";
        }
    }

    private void enrichFolderSize(List<String> descriptions,
                                  int index,
                                  BiConsumer<Integer, String> onUpdate,
                                  boolean tolerateFailures,
                                  FolderCountSupplier supplier) throws SQLException {
        if (index < 0 || index >= descriptions.size()) {
            return;
        }
        String base = descriptions.get(index);
        if (base == null || base.isBlank()) {
            return;
        }
        try {
            String size = supplier.get();
            if (size == null) {
                return;
            }
            String description = base + "/" + size;
            descriptions.set(index, description);
            notifyFolderCount(onUpdate, index, description);
        } catch (SQLException e) {
            if (!tolerateFailures) {
                throw e;
            }
            log.warn("Failed to load object-folder size at index {}", index, e);
        }
    }

    private static void notifyFolderCount(BiConsumer<Integer, String> onUpdate,
                                          int index,
                                          String description) {
        if (onUpdate != null) {
            onUpdate.accept(index, description);
        }
    }

    @FunctionalInterface
    private interface FolderCountSupplier {
        String get() throws SQLException;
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
                    int affectedRows;
                    if (file.length() > SCRIPT_STREAM_THRESHOLD_BYTES) {
                        affectedRows = executeSqlScriptStreaming(connect, file, backSqlTask);
                    } else {
                        String scriptText = readSqlScript(file);
                        if (scriptText.isBlank()) {
                            throw new IOException(I18n.t("metadata.import_sql.error.empty_file", "SQL脚本为空：%s")
                                    .formatted(file.getName()));
                        }
                        affectedRows = executeSqlScript(connect, scriptText, file.getName(), backSqlTask);
                    }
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
                    BackgroundSqlService.handleBackgroundSqlError(backSqlTask, e, "file=" + file.getAbsolutePath());
                    throw e;
                } catch (Exception e) {
                    BackgroundSqlService.logBackgroundSqlError(backSqlTask, e, "file=" + file.getAbsolutePath());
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

    /** 同步导入 SQL 脚本：异常直接抛给调用方，由最外层后台任务边界统一记录一次日志。 */
    public int importSqlScriptSync(Connect connect, File file, BackgroundSqlTask backSqlTask) throws Exception {
        if (connect == null || file == null) {
            return 0;
        }

        BackgroundSqlTask effectiveTask = backSqlTask == null ? new BackgroundSqlTask() : backSqlTask;
        if (file.length() > SCRIPT_STREAM_THRESHOLD_BYTES) {
            return executeSqlScriptStreaming(connect, file, effectiveTask);
        }
        String scriptText = readSqlScript(file);
        if (scriptText.isBlank()) {
            throw new IOException(I18n.t("metadata.import_sql.error.empty_file", "SQL脚本为空：%s")
                    .formatted(file.getName()));
        }
        return executeSqlScript(connect, scriptText, file.getName(), effectiveTask);
    }

    private int executeSqlScript(Connect connect,
                                 String scriptText,
                                 String scriptName,
                                 BackgroundSqlTask backSqlTask) throws Exception {
        checkImportSqlCancelled(backSqlTask);
        SqlParser parser = SqlParserSelector.resolve(platformResolver, connect, null);
        Connect executionConnect = prepareScriptImportConnect(connect, scriptText);
        return executeImportWalk(
                executionConnect,
                scriptName,
                backSqlTask,
                (cancellation, handler) -> SqlImportStatementWalker.walk(
                        platformResolver, executionConnect, parser, scriptText, cancellation, handler));
    }

    private int executeSqlScriptStreaming(Connect connect,
                                          File file,
                                          BackgroundSqlTask backSqlTask) throws Exception {
        checkImportSqlCancelled(backSqlTask);
        Charset charset = TextFileDecoder.detectCharset(file.toPath());
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(Files.newInputStream(file.toPath()), charset), 65536)) {
            reader.mark(4);
            int first = reader.read();
            if (first != -1 && first != '\uFEFF') {
                reader.reset();
            }

            reader.mark(1024 * 1024);
            StringBuilder headerBuilder = new StringBuilder();
            int lines = 0;
            int ch;
            while ((ch = reader.read()) != -1
                    && lines < SCRIPT_BOOTSTRAP_SCAN_LINES
                    && headerBuilder.length() < 512 * 1024) {
                headerBuilder.append((char) ch);
                if (ch == '\n') {
                    lines++;
                }
            }
            reader.reset();

            SqlParser parser = SqlParserSelector.resolve(platformResolver, connect, null);
            String headerText = scriptHeader(headerBuilder.toString(), SCRIPT_BOOTSTRAP_SCAN_LINES);
            Connect executionConnect = prepareScriptImportConnectByHeader(connect, headerText);
            return executeImportWalk(
                    executionConnect,
                    file.getName(),
                    backSqlTask,
                    (cancellation, handler) -> SqlImportStatementWalker.walk(
                            platformResolver, executionConnect, parser, reader, 65536, cancellation, handler));
        }
    }

    @FunctionalInterface
    private interface ImportWalkCall {
        int walk(BooleanSupplier cancellation, SqlImportStatementWalker.StatementHandler handler) throws Exception;
    }

    /**
     * GBase 8s / Informix 脚本包含建库语句时，建库必须在 sysmaster 会话上执行；
     * 如果脚本头声明了 DB_LOCALE，则用它创建建库连接，后续切库、建对象和数据导入
     * 继续复用这一条 JDBC 连接。没有建库语句时沿用调用方当前库的连接。
     */
    private Connect prepareScriptImportConnect(Connect connect, String scriptText) {
        return prepareScriptImportConnectByHeader(connect, scriptHeader(scriptText, SCRIPT_BOOTSTRAP_SCAN_LINES));
    }

    private Connect prepareScriptImportConnectByHeader(Connect connect, String header) {
        if (!supportsScriptDatabaseCommand(connect)) {
            return connect;
        }
        String createdDatabase = findScriptCreateDatabaseTarget(header);
        if (createdDatabase == null || createdDatabase.isBlank()) {
            return connect;
        }

        Connect executionConnect = new Connect(connect);
        executionConnect.setCatalog(SCRIPT_IMPORT_SYSTEM_DATABASE);
        executionConnect.setSessionCatalog(SCRIPT_IMPORT_SYSTEM_DATABASE);
        String dbLocale = scriptDbLocale(header);
        if (!dbLocale.isBlank()) {
            executionConnect.setProps(connectionService().modifyProps(
                    executionConnect, "DB_LOCALE", dbLocale));
        }
        return executionConnect;
    }

    /** 只保留脚本开头指定行数，建库与 locale 探测不得扫描整份大脚本。 */
    static String scriptHeader(String scriptText, int maxLines) {
        if (scriptText == null || scriptText.isEmpty() || maxLines <= 0) {
            return "";
        }
        int lines = 1;
        for (int i = 0; i < scriptText.length(); i++) {
            if (scriptText.charAt(i) == '\n') {
                lines++;
                if (lines > maxLines) {
                    return scriptText.substring(0, i);
                }
            }
        }
        return scriptText;
    }

    static String findScriptCreateDatabaseTarget(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        int start = 0;
        while (start <= header.length()) {
            int end = header.indexOf('\n', start);
            boolean hasLine = end >= 0;
            if (!hasLine) {
                end = header.length();
            }
            int lineEnd = end > start && header.charAt(end - 1) == '\r' ? end - 1 : end;
            String target = scriptCreateDatabaseTarget(header.substring(start, lineEnd));
            if (target != null && !target.isBlank()) {
                return target;
            }
            if (!hasLine) {
                break;
            }
            start = end + 1;
        }
        return null;
    }

    private int executeImportWalk(Connect connect,
                                  String scriptName,
                                  BackgroundSqlTask backSqlTask,
                                  ImportWalkCall walkCall) throws Exception {
        try (Connection conn = connectionService().getConnectionWithSessionInit(connect)) {
            if (conn == null) {
                throw new IOException(I18n.t("metadata.import_sql.error.unknown", "导入SQL脚本失败，请检查脚本内容或数据库连接"));
            }
            backSqlTask.setConnection(conn);

            AtomicInteger executedCount = new AtomicInteger();
            int totalStatements = -1;
            java.util.function.IntConsumer progressConsumer = completedCount -> {
                int done = executedCount.addAndGet(completedCount);
                updateImportSqlProgress(backSqlTask, done, totalStatements);
            };
            SqlImportBatchCommitter batchCommitter =
                    new SqlImportBatchCommitter(conn, backSqlTask);
            try {
                int walkedAffected = walkCall.walk(
                        () -> isImportSqlCancelled(backSqlTask),
                        (statement, multiLineSql) -> batchCommitter.execute(
                                statement,
                                multiLineSql,
                                progressConsumer,
                                () -> executeScriptNonInsertStatement(
                                        connect, conn, statement, backSqlTask, multiLineSql)));
                int affectedRows = walkedAffected + batchCommitter.finish(progressConsumer);
                if (executedCount.get() == 0) {
                    throw new IOException(I18n.t("metadata.import_sql.error.no_statements", "SQL脚本中没有可执行语句：%s")
                            .formatted(scriptName));
                }
                return affectedRows;
            } catch (Exception | Error e) {
                batchCommitter.rollbackOnError(e);
                throw e;
            }
        }
    }

    private int executeScriptNonInsertStatement(Connect connect, Connection conn,
                                                String sql, BackgroundSqlTask backSqlTask,
                                                boolean multiLineSql) throws Exception {
        if (!supportsScriptDatabaseCommand(connect)) {
            return executeSingleStatement(connect, conn, sql, backSqlTask, multiLineSql);
        }

        String switchTarget = explicitDatabaseCommandTarget(sql);
        if (switchTarget != null && !switchTarget.isBlank()) {
            switchImportSessionDatabase(conn, switchTarget, backSqlTask);
            if (backSqlTask != null) {
                backSqlTask.setDatabaseName(switchTarget);
            }
            return 0;
        }

        String createdDatabase = scriptCreateDatabaseTarget(sql);
        if (createdDatabase != null && !createdDatabase.isBlank()) {
            String cleanCreateSql = stripLeadingSqlTrivia(sql);
            int affected = executeSingleStatement(
                    connect, conn, cleanCreateSql, backSqlTask, multiLineSql);
            switchImportSessionDatabase(conn, createdDatabase, backSqlTask);
            if (backSqlTask != null) {
                backSqlTask.setDatabaseName(createdDatabase);
            }
            return affected;
        }

        return executeSingleStatement(connect, conn, sql, backSqlTask, multiLineSql);
    }

    static boolean supportsScriptDatabaseCommand(Connect connect) {
        if (connect == null || connect.getDbtype() == null) {
            return false;
        }
        String dbtype = connect.getDbtype().trim();
        return "GBASE 8S".equalsIgnoreCase(dbtype) || "INFORMIX".equalsIgnoreCase(dbtype);
    }

    static String scriptCreateDatabaseTarget(String sql) {
        Matcher matcher = SCRIPT_CREATE_DATABASE_PATTERN.matcher(stripLeadingSqlTrivia(sql));
        if (!matcher.find()) {
            return null;
        }
        return unquoteScriptDatabaseName(matcher.group(1));
    }

    static String scriptDbLocale(String scriptText) {
        if (scriptText == null || scriptText.isBlank()) {
            return "";
        }
        Matcher matcher = SCRIPT_DB_LOCALE_PATTERN.matcher(scriptText);
        if (!matcher.find()) {
            return "";
        }
        String locale = unquoteScriptDatabaseName(matcher.group(1));
        if (locale.length() >= 2 && locale.startsWith("'") && locale.endsWith("'")) {
            locale = locale.substring(1, locale.length() - 1).trim();
        }
        return locale;
    }

    static String explicitDatabaseCommandTarget(String sql) {
        String cleaned = stripLeadingSqlTrivia(sql).strip();
        Matcher matcher = SCRIPT_DATABASE_COMMAND_PATTERN.matcher(cleaned);
        if (!matcher.matches()) {
            return null;
        }
        return unquoteScriptDatabaseName(matcher.group(1));
    }

    private static String stripLeadingSqlTrivia(String sql) {
        if (sql == null || sql.isEmpty()) {
            return "";
        }
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c) || c == '\uFEFF') {
                i++;
                continue;
            }
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < n && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                continue;
            }
            break;
        }
        return sql.substring(Math.min(i, n)).stripLeading();
    }

    private static String unquoteScriptDatabaseName(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.endsWith(";")) {
            value = value.substring(0, value.length() - 1).trim();
        }
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1).replace("\"\"", "\"");
        }
        if (value.length() >= 2 && value.startsWith("`") && value.endsWith("`")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static void switchImportSessionDatabase(Connection conn, String databaseName,
                                                    BackgroundSqlTask backSqlTask) throws SQLException {
        String name = databaseName == null ? "" : databaseName.trim();
        if (name.isEmpty()) {
            return;
        }
        String dbIdent = name.matches("[A-Za-z0-9_]+")
                ? name
                : "\"" + name.replace("\"", "\"\"") + "\"";
        String switchSql = "database " + dbIdent;
        if (backSqlTask != null) {
            backSqlTask.setFailedSql(switchSql);
        }
        try (Statement stmt = conn.createStatement()) {
            if (backSqlTask != null) {
                backSqlTask.setStmt(stmt);
            }
            stmt.executeUpdate(switchSql);
        } catch (SQLException e) {
            if (backSqlTask != null) {
                backSqlTask.setSql(switchSql);
            }
            throw e;
        } finally {
            if (backSqlTask != null) {
                backSqlTask.setStmt(null);
            }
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
        } else if (!(upper.startsWith("BEGIN") || upper.startsWith("DECLARE")
                || SqlParserUtil.endsWithPlSqlEndSemicolon(sql)) && sql.stripTrailing().endsWith(";")) {
            sql = sql.stripTrailing();
            sql = sql.substring(0, sql.length() - 1).trim();
        }
        if (backSqlTask != null) {
            backSqlTask.setFailedSql(sql);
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
        return stripLeadingBom(TextFileDecoder.readString(file.toPath()));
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

    private void showImportError(String message) {
        UserNotifiers.error(
                I18n.t("metadata.import_sql.error.title", "导入SQL脚本失败"),
                message
        );
    }
}
