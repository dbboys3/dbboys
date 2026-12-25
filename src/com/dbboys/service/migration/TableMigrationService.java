package com.dbboys.service.migration;

import com.dbboys.core.PlatformCapability;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.ForeignKeyDdlSplitter;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.ForeignKey;
import com.dbboys.model.Index;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.Sql;
import com.dbboys.model.TableConstraint;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.DataMaskRule;
import com.dbboys.service.export.DataMaskSpec;
import com.dbboys.service.export.DataMasker;
import com.dbboys.service.export.DefaultMaskConfigBuilder;
import com.dbboys.service.BackgroundSqlService;
import com.dbboys.service.JdbcRawValueSupport;
import com.dbboys.service.ddl.DdlNormalizer;
import com.dbboys.service.ddl.DdlTextSupport;
import com.dbboys.service.ddl.ForeignKeyDdlBuilder;
import com.dbboys.service.ddl.ObjectDdlService;
import com.dbboys.service.migration.type.CharacterLengthDefaults;
import com.dbboys.service.migration.type.TypeMapper;
import javafx.concurrent.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.sql.ParameterMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 对象级迁移服务：把源连接中若干对象（表/视图/序列/同义词/触发器/函数/存储过程/包）的
 * 结构（DDL）和/或数据复制到目标连接。数据复制仅支持表。
 * <p>
 * 同构判定按"DDL 方言族"：取两端 {@code resolver.ddl(connect)} 实例沿类继承链归族
 * （oracle/dameng → ORACLE，postgresql → POSTGRESQL，informix/gbase8s → INFORMIX，
 * mysql/sqlite/general-jdbc 各自成族），同族即同构——非表对象原生 DDL 直接回放；
 * 跨族表走 TypeMapper 建表 + 数据复制；非表对象始终原生 DDL 回放（跨族尽力而为，目标库不兼容时报错记 FAILED）。
 * <p>
 * 会话模型（与 {@code DatabaseService#buildDatabaseSessionConnect} 一致）：
 * 源端按 catalog(+schema) 分组，每组复制 Connect 并设置 catalog/sessionCatalog 后开一个独立后台会话；
 * 目标端按目标平台 catalogModel 设置后开一个独立会话。全程不使用主树连接。
 * <p>
 * 并行（生产者-消费者）：不超过 {@code readThreadCount} 个读线程仅持源连接，
 * 获取表 DDL 并读取数据；不超过 {@code writeThreadCount} 个写线程仅持目标连接，
 * 执行表 DDL、写入数据批次以及后置对象 DDL，读写互相重叠。
 * 主线程持有的目标连接仅用于启动前的目标对象预取与后台任务展示。
 * <p>
 * 取消：返回的 Task 监听自身 stateProperty（CANCELLED），取消时中断活动 Statement 并 abort 全部活动连接；
 * 同时注册 {@link BackgroundSqlTask}（cancelAction = task.cancel），使主窗口后台任务按钮也能取消。
 * 所有 listener 回调均在工作线程触发，调用方自行切 FX 线程。
 */
public class TableMigrationService {
    private static final Logger log = LogManager.getLogger(TableMigrationService.class);
    private static final String GENERAL_JDBC = "GENERAL JDBC";
    /** 迁移在途批次缓冲字节预算：1 个信号量配额 = 1KB，共 256MB。 */
    private static final int BYTE_BUDGET_PERMITS = 256 * 1024;
    /** 单批次物化字节软上限：达到该上限即提前成批（单行本身超大时至少独立成 1 行批次）。 */
    private static final long MAX_BATCH_BYTES = 16L * 1024 * 1024;
    private static final int LOB_BATCH_SIZE_ROWS = 50;

    public enum ItemStatus { SUCCESS, FAILED }

    private enum FailureSide { SOURCE, TARGET }

    public record MigrationRequest(Connect source, Connect target,
                                   String targetDatabase, String targetSchema,
                                   List<MigrationObjectRef> objects,
                                   boolean migrateDdl, boolean migrateData, boolean overwrite,
                                   boolean truncateTable, int readThreadCount, int writeThreadCount,
                                   java.util.Map<String, String> mappings,
                                   java.util.Map<String, String> targetTableNames,
                                   int commitBatchSize, String characterLengthChange,
                                   String characterMaxLength, String characterOverflowType,
                                   boolean characterOverflowIncludeLength,
                                   String varcharMaxLength, String varcharOverflowType,
                                   boolean varcharOverflowIncludeLength,
                                   boolean skipTypeMapping,
                                   java.util.Set<String> excludedMappingTypes,
                                   java.util.Set<String> maskTables) {
        /** 读/写线程数下限 1。 */
        public MigrationRequest {
            readThreadCount = Math.max(1, readThreadCount);
            writeThreadCount = Math.max(1, writeThreadCount);
            commitBatchSize = Math.max(1, commitBatchSize);
            characterLengthChange = characterLengthChange == null
                    || characterLengthChange.isBlank() ? "N/A" : characterLengthChange.trim();
            characterMaxLength = characterMaxLength == null
                    || characterMaxLength.isBlank() ? "N/A" : characterMaxLength.trim();
            characterOverflowType = characterOverflowType == null
                    || characterOverflowType.isBlank() ? "N/A" : characterOverflowType.trim();
            varcharMaxLength = varcharMaxLength == null
                    || varcharMaxLength.isBlank() ? "N/A" : varcharMaxLength.trim();
            varcharOverflowType = varcharOverflowType == null
                    || varcharOverflowType.isBlank() ? "N/A" : varcharOverflowType.trim();
            if (targetTableNames == null) {
                targetTableNames = java.util.Map.of();
            }
            excludedMappingTypes = excludedMappingTypes == null
                    ? java.util.Set.of() : java.util.Set.copyOf(excludedMappingTypes);
            java.util.Set<String> normalizedMaskTables = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            if (maskTables != null) {
                for (String mt : maskTables) {
                    if (mt != null && !mt.isBlank()) normalizedMaskTables.add(mt.trim());
                }
            }
            maskTables = java.util.Collections.unmodifiableSet(normalizedMaskTables);
        }

        public MigrationRequest(Connect source, Connect target,
                                String targetDatabase, String targetSchema,
                                List<MigrationObjectRef> objects,
                                boolean migrateDdl, boolean migrateData, boolean overwrite,
                                boolean truncateTable, int readThreadCount, int writeThreadCount,
                                java.util.Map<String, String> mappings,
                                java.util.Map<String, String> targetTableNames,
                                int commitBatchSize, String characterLengthChange,
                                String characterMaxLength, String characterOverflowType,
                                boolean characterOverflowIncludeLength,
                                String varcharMaxLength, String varcharOverflowType,
                                boolean varcharOverflowIncludeLength,
                                boolean skipTypeMapping,
                                java.util.Set<String> excludedMappingTypes) {
            this(source, target, targetDatabase, targetSchema, objects,
                    migrateDdl, migrateData, overwrite, truncateTable,
                    readThreadCount, writeThreadCount, mappings, targetTableNames,
                    commitBatchSize, characterLengthChange, characterMaxLength,
                    characterOverflowType, characterOverflowIncludeLength,
                    varcharMaxLength, varcharOverflowType, varcharOverflowIncludeLength,
                    skipTypeMapping, excludedMappingTypes, java.util.Set.of());
        }

        /** 兼容旧调用：超长字符不替换类型、不附加长度。 */
        public MigrationRequest(Connect source, Connect target,
                                String targetDatabase, String targetSchema,
                                List<MigrationObjectRef> objects,
                                boolean migrateDdl, boolean migrateData, boolean overwrite,
                                boolean truncateTable, int readThreadCount, int writeThreadCount,
                                java.util.Map<String, String> mappings,
                                java.util.Map<String, String> targetTableNames,
                                int commitBatchSize, String characterLengthChange,
                                String characterMaxLength) {
            this(source, target, targetDatabase, targetSchema, objects,
                    migrateDdl, migrateData, overwrite, truncateTable,
                    readThreadCount, writeThreadCount, mappings, targetTableNames,
                    commitBatchSize, characterLengthChange, characterMaxLength,
                    "N/A", false, characterMaxLength, "N/A", false, false,
                    java.util.Set.of());
        }

        /** 兼容旧调用：不设置字符类型最大长度。 */
        public MigrationRequest(Connect source, Connect target,
                                String targetDatabase, String targetSchema,
                                List<MigrationObjectRef> objects,
                                boolean migrateDdl, boolean migrateData, boolean overwrite,
                                boolean truncateTable, int readThreadCount, int writeThreadCount,
                                java.util.Map<String, String> mappings,
                                java.util.Map<String, String> targetTableNames,
                                int commitBatchSize, String characterLengthChange) {
            this(source, target, targetDatabase, targetSchema, objects,
                    migrateDdl, migrateData, overwrite, truncateTable,
                    readThreadCount, writeThreadCount, mappings, targetTableNames,
                    commitBatchSize, characterLengthChange, "N/A", "N/A", false,
                    "N/A", "N/A", false, false, java.util.Set.of());
        }

        /** 兼容旧调用：不调整字符类型长度。 */
        public MigrationRequest(Connect source, Connect target,
                                String targetDatabase, String targetSchema,
                                List<MigrationObjectRef> objects,
                                boolean migrateDdl, boolean migrateData, boolean overwrite,
                                boolean truncateTable, int readThreadCount, int writeThreadCount,
                                java.util.Map<String, String> mappings,
                                java.util.Map<String, String> targetTableNames,
                                int commitBatchSize) {
            this(source, target, targetDatabase, targetSchema, objects,
                    migrateDdl, migrateData, overwrite, truncateTable,
                    readThreadCount, writeThreadCount, mappings, targetTableNames,
                    commitBatchSize, "N/A", "N/A", "N/A", false,
                    "N/A", "N/A", false, false, java.util.Set.of());
        }

        /** 兼容旧调用：默认每批提交 500 行。 */
        public MigrationRequest(Connect source, Connect target,
                                String targetDatabase, String targetSchema,
                                List<MigrationObjectRef> objects,
                                boolean migrateDdl, boolean migrateData, boolean overwrite,
                                boolean truncateTable, int readThreadCount, int writeThreadCount,
                                java.util.Map<String, String> mappings,
                                java.util.Map<String, String> targetTableNames) {
            this(source, target, targetDatabase, targetSchema, objects,
                    migrateDdl, migrateData, overwrite, truncateTable,
                    readThreadCount, writeThreadCount, mappings, targetTableNames,
                    500, "N/A", "N/A", "N/A", false,
                    "N/A", "N/A", false, false, java.util.Set.of());
        }

        public MigrationRequest(Connect source, Connect target,
                                String targetDatabase, String targetSchema,
                                List<MigrationObjectRef> objects,
                                boolean migrateDdl, boolean migrateData, boolean overwrite,
                                boolean truncateTable, int readThreadCount, int writeThreadCount,
                                java.util.Map<String, String> mappings,
                                java.util.Map<String, String> targetTableNames,
                                java.util.Set<String> maskTables) {
            this(source, target, targetDatabase, targetSchema, objects,
                    migrateDdl, migrateData, overwrite, truncateTable,
                    readThreadCount, writeThreadCount, mappings, targetTableNames,
                    500, "N/A", "N/A", "N/A", false,
                    "N/A", "N/A", false, false, java.util.Set.of(), maskTables);
        }

        /** 数据插入使用的目标表名（默认与源表同名；仅改写 INSERT，DDL 建表脚本不改写）。 */
        public String targetTableName(String sourceTableName) {
            if (sourceTableName == null || targetTableNames.isEmpty()) {
                return sourceTableName;
            }
            for (var entry : targetTableNames.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(sourceTableName)) {
                    return entry.getValue() == null || entry.getValue().isBlank()
                            ? sourceTableName : entry.getValue();
                }
            }
            return sourceTableName;
        }

        /** 兼容旧调用：无目标表改名。 */
        public MigrationRequest(Connect source, Connect target,
                                String targetDatabase, String targetSchema,
                                List<MigrationObjectRef> objects,
                                boolean migrateDdl, boolean migrateData, boolean overwrite,
                                boolean truncateTable, int readThreadCount, int writeThreadCount,
                                java.util.Map<String, String> mappings) {
            this(source, target, targetDatabase, targetSchema, objects,
                    migrateDdl, migrateData, overwrite, truncateTable, readThreadCount, writeThreadCount,
                    mappings, java.util.Map.of());
        }

        /** 兼容旧调用：无清空表/读写线程数/自定义数据映射。 */
        public MigrationRequest(Connect source, Connect target,
                                String targetDatabase, String targetSchema,
                                List<MigrationObjectRef> objects,
                                boolean migrateDdl, boolean migrateData, boolean overwrite) {
            this(source, target, targetDatabase, targetSchema, objects,
                    migrateDdl, migrateData, overwrite, false, 1, 1, java.util.Map.of());
        }

        /** 兼容旧调用：无清空表/读写线程数。 */
        public MigrationRequest(Connect source, Connect target,
                                String targetDatabase, String targetSchema,
                                List<MigrationObjectRef> objects,
                                boolean migrateDdl, boolean migrateData, boolean overwrite,
                                java.util.Map<String, String> mappings) {
            this(source, target, targetDatabase, targetSchema, objects,
                    migrateDdl, migrateData, overwrite, false, 1, 1, mappings);
        }
    }

    /** errorSql：出错时正在执行的 SQL；errorCode：数据库错误号（vendor code，无则 SQLState），无则 null。 */
    public record ItemResult(MigrationObjectRef object, ItemStatus status, long rowsCopied, String message, String errorSql, String errorCode) {}

    public record MigrationSummary(java.util.List<ItemResult> results, boolean cancelled) {
        public long count(ItemStatus status) { return results.stream().filter(r -> r.status() == status).count(); }
    }

    public interface ProgressListener {
        void onLog(String line);                                       // 工作线程回调，调用方自行切 FX 线程
        void onItemStart(int index, int total, String tableName);      // index 从 0 开始
        void onItemDone(int index, int total, ItemResult result);      // index 从 0 开始
        /** 数据复制进度（工作线程回调，每批一次；totalRows=源表行数，未知为 -1）。 */
        default void onDataProgress(MigrationObjectRef object, long totalRows, long copiedRows) {}
    }

    /**
     * 返回一个可随时 cancel() 的 Task；内部注册 BackgroundSqlTask 并监听 Task 状态（CANCELLED）中断当前 JDBC。
     * 调用方负责把 Task 提交到 {@link BackgroundSqlService#backSqlExecutor}。
     */
    public Task<MigrationSummary> createTask(MigrationRequest request, ProgressListener listener) {
        Objects.requireNonNull(request, "request");
        BackgroundSqlTask backSqlTask = new BackgroundSqlTask();
        SessionHolder sessions = new SessionHolder();
        Task<MigrationSummary> task = new Task<>() {
            @Override
            protected MigrationSummary call() throws Exception {
                return executeMigration(request, listener, backSqlTask, sessions);
            }
        };
        // 主窗口后台任务"停止"按钮 → BackgroundSqlTask.cancel() → cancelAction → task.cancel()
        backSqlTask.setCancelAction(task::cancel);
        // 对话框"取消"按钮 → task.cancel() → 中断当前 JDBC（取消语句 + abort 源/目标连接）
        // JavaFX 25 的 Task 已无 cancelledProperty()，改用 stateProperty() 监听 CANCELLED
        task.stateProperty().addListener((obs, oldState, newState) -> {
            if (newState == javafx.concurrent.Worker.State.CANCELLED) {
                sessions.interrupt();
                backSqlTask.cancel();
            }
        });
        return task;
    }

    // ==================================================================
    // 迁移主流程
    // ==================================================================

    private MigrationSummary executeMigration(MigrationRequest request,
                                              ProgressListener listener,
                                              BackgroundSqlTask backSqlTask,
                                              SessionHolder sessions) throws Exception {
        long migrationStartedNanos = System.nanoTime();
        // 1. 平台守卫：GENERAL JDBC 不参与类型映射，整任务直接失败
        if (isGeneralJdbc(request.source()) || isGeneralJdbc(request.target())) {
            String reason = I18n.t("migration.error.platform_unsupported",
                    "Data migration does not support GENERAL JDBC connections");
            log(listener, reason);
            throw new IllegalStateException(reason);
        }

        MigrationContext ctx = new MigrationContext();
        ctx.request = request;
        ctx.listener = listener;
        ctx.resolver = PlatformResolvers.get();
        ctx.backSqlTask = backSqlTask;
        ctx.sessions = sessions;
        ctx.sourceMeta = ctx.resolver.metadata(request.source());
        List<ItemResult> results = new CopyOnWriteArrayList<>();
        int total = request.objects() == null ? 0 : request.objects().size();
        logFile("Migration started, objects=" + total
                + ", migrateDdl=" + request.migrateDdl()
                + ", migrateData=" + request.migrateData()
                + ", overwrite=" + request.overwrite()
                + ", truncate=" + request.truncateTable());
        logFile("SOURCE connection: " + connectionDescription(request.source()));
        logFile("TARGET connection: " + connectionDescription(request.target()));

        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");
        backSqlTask.setConnect(request.target());
        backSqlTask.setBeginTime(sdf.format(System.currentTimeMillis()));
        backSqlTask.setConnectName(request.target().getName());
        backSqlTask.setDatabaseName(request.targetDatabase() != null && !request.targetDatabase().isBlank()
                ? request.targetDatabase() : request.targetSchema());
        backSqlTask.setSql("Data Migration"+ " (" + total + ")");
        BackgroundSqlService.backSqlTaskList.add(backSqlTask);
        BackgroundSqlService.updateBackSqlUIOnStart();

        try {
            // 迁移任务保存了目标 SQLMODE 时直接使用；仅旧任务或未保存调用做一次临时探测。
            Connect targetSessionConnect = buildTargetSessionConnect(request, ctx.resolver);
            ctx.targetPlatform = ctx.resolver.requirePlatform(targetSessionConnect);
            ctx.targetMappingType = resolveSavedTargetMappingType(targetSessionConnect);
            if (ctx.targetMappingType == null) {
                Connection targetConn = openTargetConnection(targetSessionConnect);
                try {
                    ctx.targetMappingType = resolveTargetMappingType(targetSessionConnect, targetConn);
                } finally {
                    SessionHolder.closeQuietly(targetConn);
                }
            }
            ctx.targetParser = resolveTargetParser(targetSessionConnect, ctx.targetMappingType);
            logFile("Resolved target mapping type=" + ctx.targetMappingType);
            Map<GroupKey, List<MigrationObjectRef>> groups = groupObjects(request.objects());
            GroupKey sourceGroup = groups.isEmpty() ? null : groups.keySet().iterator().next();
            ctx.sourceEffectiveType = resolveSourceEffectiveType(ctx, sourceGroup);
            logFile("Resolved source effective type=" + ctx.sourceEffectiveType);
            List<GroupKey> flatGroups = new ArrayList<>(total);
            List<MigrationObjectRef> flatObjects = new ArrayList<>(total);
            for (Map.Entry<GroupKey, List<MigrationObjectRef>> entry : groups.entrySet()) {
                for (MigrationObjectRef object : entry.getValue()) {
                    flatGroups.add(entry.getKey());
                    flatObjects.add(object);
                }
            }

            // 5. 生产者-消费者并行迁移，连接数与线程数一致：
            //    读线程只持源连接（获取 DDL + 产批），写线程只持目标连接
            //    （执行表 DDL → 消费数据队列 → 非表对象 DDL）
            ctx.total = total;
            List<GroupKey> preTableGroups = new ArrayList<>();
            List<MigrationObjectRef> preTableObjects = new ArrayList<>();
            List<GroupKey> tableGroups = new ArrayList<>();
            List<MigrationObjectRef> tableObjects = new ArrayList<>();
            List<GroupKey> otherGroups = new ArrayList<>();
            List<MigrationObjectRef> otherObjects = new ArrayList<>();
            List<GroupKey> viewGroups = new ArrayList<>();
            List<MigrationObjectRef> viewObjects = new ArrayList<>();
            for (int i = 0; i < flatObjects.size(); i++) {
                MigrationObjectRef.Kind kind = flatObjects.get(i).kind();
                if (kind == MigrationObjectRef.Kind.TYPE) {
                    preTableGroups.add(flatGroups.get(i));
                    preTableObjects.add(flatObjects.get(i));
                } else if (kind == MigrationObjectRef.Kind.TABLE) {
                    tableGroups.add(flatGroups.get(i));
                    tableObjects.add(flatObjects.get(i));
                } else if (kind == MigrationObjectRef.Kind.VIEW) {
                    viewGroups.add(flatGroups.get(i));
                    viewObjects.add(flatObjects.get(i));
                } else {
                    otherGroups.add(flatGroups.get(i));
                    otherObjects.add(flatObjects.get(i));
                }
            }
            otherGroups.addAll(viewGroups);
            otherObjects.addAll(viewObjects);
            runMigration(ctx, preTableGroups, preTableObjects,
                    tableGroups, tableObjects, otherGroups, otherObjects, results);
            return new MigrationSummary(new ArrayList<>(results), false);
        } catch (CancellationException e) {
            log(listener, I18n.t("migration.log.cancelled", "Migration cancelled"));
            return new MigrationSummary(results, true);
        } catch (Exception e) {
            log(listener, String.format(
                    I18n.t("migration.log.failed", "%s failed: %s"), "-", errorMessage(e)));
            throw e;
        } finally {
            logFile("Migration execution finished: elapsedMs=" + elapsedMillis(migrationStartedNanos));
            sessions.closeAll();
            backSqlTask.setStmt(null);
            backSqlTask.setConnection(null);
            BackgroundSqlService.backSqlTaskList.remove(backSqlTask);
            BackgroundSqlService.updateBackSqlUIOnFinish();
        }
    }

    /**
     * 单池流水线执行：
     * 读线程同时负责所分配表的 DDL 和数据读取，完成建表后立即在同一线程读取数据；
     * 写线程从迁移开始持续消费已就绪表的数据；全部表 DDL/数据完成后，
     * 写线程并行执行非表对象 DDL，同一表的索引、外键和触发器固定由同一写线程串行处理。
     * 对象结果缺失且工作线程发生过致命错误（如目标连接打不开）时抛出，整体失败。
     */
    private void runMigration(MigrationContext ctx,
                              List<GroupKey> preTableGroups, List<MigrationObjectRef> preTableObjects,
                              List<GroupKey> tableGroups, List<MigrationObjectRef> tableObjects,
                              List<GroupKey> otherGroups, List<MigrationObjectRef> otherObjects,
                              List<ItemResult> results) throws Exception {
        long pipelineStartedNanos = System.nanoTime();
        migratePreTableObjects(ctx, preTableGroups, preTableObjects, results);
        int tableCount = tableObjects.size();
        int readers = readerCountFor(
                tableCount, otherObjects.size(), ctx.request.readThreadCount());
        int writers = writerCountFor(
                tableCount, ctx.request.migrateData(), otherObjects.size(),
                ctx.request.writeThreadCount());
        // 有界队列形成反压：读快写慢时读线程在 offer 上等待，不会无限攒行
        // 每张表固定投递到所属 writer lane，避免所有 writer 集中抢写同一张大表。
        int queueCapacity = Math.max(16, writers * 4);
        int laneQueueCapacity = Math.max(4, (queueCapacity + writers - 1) / Math.max(1, writers));
        List<BlockingQueue<RowBatch>> dataQueues = new ArrayList<>(writers);
        for (int i = 0; i < writers; i++) {
            dataQueues.add(new ArrayBlockingQueue<>(laneQueueCapacity));
        }
        AtomicInteger[] queueActiveWriters = new AtomicInteger[writers];
        for (int i = 0; i < writers; i++) {
            queueActiveWriters[i] = new AtomicInteger();
        }
        BlockingQueue<TableDdlWork> tableDdlQueue =
                new LinkedBlockingQueue<>(Math.max(1, tableCount));
        AtomicInteger dataCursor = new AtomicInteger();     // 读线程取表游标
        AtomicInteger readersRunning = new AtomicInteger(readers);
        AtomicInteger activeWriters = new AtomicInteger();  // 正在写批次的写线程数（阶段 C 屏障）
        AtomicInteger stealCursor = new AtomicInteger();
        AtomicReference<Exception> workerFatal = new AtomicReference<>();
        Map<String, Integer> tablePostLanes = buildTableLanes(tableObjects, writers);
        List<List<Integer>> tableWriterLanes = buildTableWriterLanes(tableCount, writers);
        List<List<PostDdlWork>> tablePostWorksByLane = new ArrayList<>(writers);
        List<List<PostDdlWork>> standaloneWorksByLane = new ArrayList<>(writers);
        List<ConcurrentLinkedQueue<PostDdlPlan>> postDdlQueues = new ArrayList<>(writers);
        for (int i = 0; i < writers; i++) {
            tablePostWorksByLane.add(new ArrayList<>());
            standaloneWorksByLane.add(new ArrayList<>());
            postDdlQueues.add(new ConcurrentLinkedQueue<>());
        }
        for (int i = 0; i < otherObjects.size(); i++) {
            MigrationObjectRef object = otherObjects.get(i);
            int lane;
            if (isTableDependentKind(object.kind())) {
                lane = dependencyLane(object, tablePostLanes, writers);
                PostDdlWork work = new PostDdlWork(
                        tableCount + i, lane, otherGroups.get(i), object);
                tablePostWorksByLane.get(lane).add(work);
            } else {
                lane = i % writers;
                PostDdlWork work = new PostDdlWork(
                        tableCount + i, lane, otherGroups.get(i), object);
                standaloneWorksByLane.get(lane).add(work);
            }
        }
        List<PostDdlWork> postDdlWorks = new ArrayList<>(otherObjects.size());
        for (int lane = 0; lane < writers; lane++) {
            postDdlWorks.addAll(tablePostWorksByLane.get(lane));
            postDdlWorks.addAll(standaloneWorksByLane.get(lane));
        }
        AtomicInteger postDdlCursor = new AtomicInteger();
        logFile("Thread plan: tableWorkers=" + readers
                + ", writers=" + writers
                + ", queueCapacity=" + queueCapacity
                + ", laneQueueCapacity=" + laneQueueCapacity
                + ", tables=" + tableCount
                + ", postObjects=" + otherObjects.size());
        logFile("Table writer lanes: " + tableWriterLanes);
        ExecutorService pool = Executors.newFixedThreadPool(
                readers + writers, new ThreadFactory() {
            private final AtomicInteger seq = new AtomicInteger();

            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "migration-worker-" + seq.incrementAndGet());
                thread.setDaemon(true);
                logFile("CREATED " + thread.getName());
                return thread;
            }
        });
        try {
            for (int w = 0; w < writers; w++) {
                int lane = w;
                logFile("SUBMIT writer lane=" + lane);
                pool.submit(() -> runWriter(
                        ctx,
                        lane,
                        tableDdlQueue,
                        dataQueues.get(lane),
                        dataQueues,
                        stealCursor,
                        queueActiveWriters,
                        readersRunning,
                        activeWriters,
                        tablePostLanes,
                        postDdlQueues.get(lane),
                        results,
                        workerFatal));
            }
            for (int r = 0; r < readers; r++) {
                int readerIndex = r;
                logFile("SUBMIT table reader/DDL worker index=" + readerIndex);
                pool.submit(() -> runReader(ctx, tableGroups, tableObjects, dataCursor, dataQueues,
                        tableWriterLanes,
                        tableDdlQueue, postDdlWorks, postDdlQueues, postDdlCursor,
                        results, readersRunning, workerFatal));
            }
            pool.shutdown();
            while (!pool.awaitTermination(500, TimeUnit.MILLISECONDS)) {
                checkCancelled(ctx.backSqlTask);
            }
            checkCancelled(ctx.backSqlTask);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("table migration cancelled");
        } finally {
            pool.shutdownNow();
        }
        if (workerFatal.get() != null) {
            throw workerFatal.get();
        }
        logFile("Thread pipeline completed: elapsedMs=" + elapsedMillis(pipelineStartedNanos));
        executeViewsAfterAllObjects(ctx, otherObjects, postDdlQueues, results, workerFatal);
    }

    /** 兼容旧调用：只按表数量计算读线程。 */
    static int readerCountFor(int tableCount, boolean migrateData, int configuredReadThreads) {
        return readerCountFor(tableCount, 0, configuredReadThreads);
    }

    /** Read 线程同时承担表 DDL/数据以及后置对象 DDL 生成。 */
    static int readerCountFor(int tableCount, int postObjectCount,
                              int configuredReadThreads) {
        int workUnits = Math.max(0, tableCount) + Math.max(0, postObjectCount);
        if (workUnits <= 0) {
            return 0;
        }
        return Math.max(1, Math.min(configuredReadThreads, workUnits));
    }

    /**
     * Writer 数量以用户配置为准：超出表数的 writer 会被分配为各表的辅助 lane
     * （{@link #buildTableWriterLanes}），并通过跨 lane 窃取协助写同一张大表的批次，
     * 因此不按表/后置对象数量封顶。无工作单元时为 0。
     */
    static int writerCountFor(int tableCount, boolean migrateData, int postObjectCount,
                              int configuredWriteThreads) {
        int workUnits = Math.max(0, tableCount) + Math.max(0, postObjectCount);
        if (workUnits <= 0) {
            return 0;
        }
        return Math.max(1, configuredWriteThreads);
    }

    private static void recordWorkerFatal(MigrationContext ctx,
                                          AtomicReference<Exception> workerFatal,
                                          Exception error) {
        if (workerFatal.compareAndSet(null, error)) {
            // 连接失败等致命错误立即中断其他读写线程，避免继续处理对象。
            ctx.sessions.interrupt();
        }
    }

    static int writerLaneForTable(int tableIndex, int writerCount) {
        return Math.floorMod(tableIndex, Math.max(1, writerCount));
    }

    /**
     * 每张表先分配一个主 writer；writer 有富余时，把额外 writer
     * 均匀作为辅助 writer 分配给各表，使同一张表的批次可并行写入。
     */
    static List<List<Integer>> buildTableWriterLanes(int tableCount, int writerCount) {
        List<List<Integer>> lanes = new ArrayList<>(Math.max(0, tableCount));
        if (tableCount <= 0 || writerCount <= 0) {
            return lanes;
        }
        int writers = Math.max(1, writerCount);
        for (int table = 0; table < tableCount; table++) {
            List<Integer> tableLanes = new ArrayList<>();
            tableLanes.add(writers >= tableCount
                    ? table : writerLaneForTable(table, writers));
            lanes.add(tableLanes);
        }
        if (writers > tableCount) {
            for (int writer = tableCount; writer < writers; writer++) {
                lanes.get(writer % tableCount).add(writer);
            }
        }
        return lanes;
    }

    static Map<String, Integer> buildTableLanes(List<MigrationObjectRef> tables, int writerCount) {
        Map<String, Integer> lanes = new java.util.HashMap<>();
        Map<String, Integer> bareLanes = new java.util.HashMap<>();
        if (tables == null) {
            return lanes;
        }
        for (int i = 0; i < tables.size(); i++) {
            MigrationObjectRef table = tables.get(i);
            int lane = writerLaneForTable(i, writerCount);
            lanes.putIfAbsent(tableOwnerKey(table, table.name()), lane);
            String bareKey = "||" + normalizeOwnerPart(table.name());
            Integer previous = bareLanes.putIfAbsent(bareKey, lane);
            if (previous != null && previous != lane) {
                bareLanes.put(bareKey, -1);
            }
        }
        for (Map.Entry<String, Integer> entry : bareLanes.entrySet()) {
            if (entry.getValue() >= 0) {
                lanes.putIfAbsent(entry.getKey(), entry.getValue());
            }
        }
        return lanes;
    }

    static int dependencyLane(MigrationObjectRef dependency,
                              Map<String, Integer> tableLanes,
                              int writerCount) {
        String key = tableOwnerKey(dependency, dependency.parent());
        Integer lane = tableLanes == null ? null : tableLanes.get(key);
        if (lane == null && tableLanes != null) {
            lane = tableLanes.get("||" + normalizeOwnerPart(dependency.parent()));
        }
        if (lane != null) {
            return lane;
        }
        return Math.floorMod(key.hashCode(), Math.max(1, writerCount));
    }

    static List<List<Integer>> partitionTableIndexes(List<MigrationObjectRef> tables,
                                                      int writerCount,
                                                      Map<String, Integer> tableLanes) {
        List<List<Integer>> partitions = new ArrayList<>(writerCount);
        for (int i = 0; i < writerCount; i++) {
            partitions.add(new ArrayList<>());
        }
        if (tables == null) {
            return partitions;
        }
        for (int i = 0; i < tables.size(); i++) {
            MigrationObjectRef table = tables.get(i);
            int lane = tableLanes.getOrDefault(
                    tableOwnerKey(table, table.name()),
                    writerLaneForTable(i, writerCount));
            partitions.get(lane).add(i);
        }
        return partitions;
    }

    private static boolean isTableDependentKind(MigrationObjectRef.Kind kind) {
        return kind == MigrationObjectRef.Kind.INDEX
                || kind == MigrationObjectRef.Kind.FOREIGN_KEY
                || kind == MigrationObjectRef.Kind.TRIGGER;
    }

    private static String tableOwnerKey(MigrationObjectRef object, String tableName) {
        String catalog = normalizeOwnerPart(object == null ? null : object.catalog());
        String schema = normalizeOwnerPart(object == null ? null : object.schema());
        return catalog + "|" + schema + "|" + normalizeOwnerPart(tableName);
    }

    private static String normalizeOwnerPart(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String normalized = value.trim();
        int dot = normalized.lastIndexOf('.');
        if (dot >= 0) {
            normalized = normalized.substring(dot + 1);
        }
        normalized = normalized.trim();
        if (normalized.length() >= 2) {
            char first = normalized.charAt(0);
            char last = normalized.charAt(normalized.length() - 1);
            if ((first == '"' && last == '"')
                    || (first == '`' && last == '`')
                    || (first == '[' && last == ']')) {
                normalized = normalized.substring(1, normalized.length() - 1);
            }
        }
        return normalized.toLowerCase(Locale.ROOT);
    }

    /** Writer 只执行非视图后置对象，视图统一留到全部工作线程完成后由主流程最后执行。 */
    private void executeNonViewPostDdl(MigrationContext ctx, WorkerSession ws,
                                       ConcurrentLinkedQueue<PostDdlPlan> postDdlQueue,
                                       List<ItemResult> results,
                                       AtomicReference<Exception> workerFatal) {
        List<PostDdlPlan> laneNonViews = new ArrayList<>();
        for (PostDdlPlan plan : postDdlQueue) {
            if (plan.work().object().kind() != MigrationObjectRef.Kind.VIEW) {
                laneNonViews.add(plan);
            }
        }
        laneNonViews.sort(java.util.Comparator.comparingInt(plan -> plan.work().index()));
        runPostDdlBatch(ctx, ws, laneNonViews, results, workerFatal);
    }

    /** 在所有表、数据、索引、外键、触发器、函数等对象迁移完成后最后创建视图。 */
    private void executeViewsAfterAllObjects(MigrationContext ctx,
                                             List<MigrationObjectRef> otherObjects,
                                             List<ConcurrentLinkedQueue<PostDdlPlan>> allPostDdlQueues,
                                             List<ItemResult> results,
                                             AtomicReference<Exception> workerFatal) throws Exception {
        List<PostDdlPlan> viewPlans = new ArrayList<>();
        for (ConcurrentLinkedQueue<PostDdlPlan> queue : allPostDdlQueues) {
            for (PostDdlPlan plan : queue) {
                if (plan.work().object().kind() == MigrationObjectRef.Kind.VIEW) {
                    viewPlans.add(plan);
                }
            }
        }
        if (viewPlans.isEmpty() || workerFatal.get() != null) {
            return;
        }
        checkCancelled(ctx.backSqlTask);
        viewPlans.sort(java.util.Comparator.comparingInt(plan -> plan.work().index()));
        List<String> viewNames = new ArrayList<>();
        List<String> viewScripts = new ArrayList<>();
        for (PostDdlPlan plan : viewPlans) {
            viewNames.add(plan.work().object().name());
            viewScripts.add(plan.script());
        }
        List<PostDdlPlan> orderedViews = new ArrayList<>();
        for (int index : orderViewDependencyOrder(viewNames, viewScripts)) {
            orderedViews.add(viewPlans.get(index));
        }
        logFile("View DDL started after all other migration objects finished: count="
                + orderedViews.size());
        try (WorkerSession ws = new WorkerSession(ctx)) {
            recompileInvalidMigratedPlSql(ctx, ws, otherObjects);
            runPostDdlBatch(ctx, ws, orderedViews, results, workerFatal);
        }
        logFile("View DDL finished");
    }

    /**
     * 建视图前对本次迁移且处于 INVALID 的 PL/SQL 对象做一次重编译，消除例程间后建依赖；
     * 仍无效的输出 USER_ERRORS 里的真实编译错误，便于直接定位根因。
     */
    private void recompileInvalidMigratedPlSql(MigrationContext ctx, WorkerSession ws,
                                               List<MigrationObjectRef> otherObjects) {
        if (ctx.request.target() == null
                || !"ORACLE".equalsIgnoreCase(ctx.request.target().getDbtype())) {
            return;
        }
        Set<String> migratedNames = new HashSet<>();
        for (MigrationObjectRef object : otherObjects) {
            MigrationObjectRef.Kind kind = object.kind();
            if (kind == MigrationObjectRef.Kind.FUNCTION || kind == MigrationObjectRef.Kind.PROCEDURE
                    || kind == MigrationObjectRef.Kind.PACKAGE || kind == MigrationObjectRef.Kind.TRIGGER) {
                String name = normalizeOwnerPart(object.name()).toUpperCase(Locale.ROOT);
                if (!name.isEmpty()) {
                    migratedNames.add(name);
                }
            }
        }
        if (migratedNames.isEmpty()) {
            return;
        }
        List<String[]> invalid = queryInvalidMigratedObjects(ctx, ws, migratedNames);
        for (String[] row : invalid) {
            String sql = "ALTER " + row[1] + " \"" + row[0] + "\" COMPILE";
            try (Statement stmt = ws.targetConn.createStatement()) {
                ctx.sessions.track(stmt);
                try {
                    stmt.execute(sql);
                } finally {
                    ctx.sessions.untrack(stmt);
                }
            } catch (SQLException e) {
                log.debug("compile invalid migrated PL/SQL ignored: {}", sql, e);
            }
        }
        List<String[]> remaining = queryInvalidMigratedObjects(ctx, ws, migratedNames);
        for (String[] row : remaining) {
            List<String> messages = new ArrayList<>();
            String sql = "SELECT TEXT FROM USER_ERRORS WHERE NAME = ? AND ATTRIBUTE = 'ERROR'"
                    + " AND ROWNUM <= 3 ORDER BY SEQUENCE";
            try (PreparedStatement ps = ws.targetConn.prepareStatement(sql)) {
                ps.setString(1, row[0]);
                ctx.sessions.track(ps);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String text = rs.getString(1);
                        if (text != null) {
                            messages.add(text.trim());
                        }
                    }
                } finally {
                    ctx.sessions.untrack(ps);
                }
            } catch (SQLException e) {
                log.debug("read USER_ERRORS failed for {}: {}", row[0], e.getMessage());
            }
            String detail = messages.isEmpty() ? "无可用错误明细" : String.join(" | ", messages);
            logFile("PL/SQL still invalid after recompile: " + row[1] + " " + row[0] + " -> " + detail);
            log(ctx.listener, "对象编译后仍无效: " + row[1] + " " + row[0] + " -> " + detail);
        }
    }

    private List<String[]> queryInvalidMigratedObjects(MigrationContext ctx, WorkerSession ws,
                                                       Set<String> migratedNames) {
        List<String[]> result = new ArrayList<>();
        String sql = "SELECT OBJECT_NAME, OBJECT_TYPE FROM USER_OBJECTS WHERE STATUS = 'INVALID'"
                + " AND OBJECT_TYPE IN ('FUNCTION','PROCEDURE','PACKAGE','TRIGGER')";
        try (Statement stmt = ws.targetConn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            ctx.sessions.track(stmt);
            try {
                while (rs.next()) {
                    String name = rs.getString(1);
                    if (name != null && migratedNames.contains(name.toUpperCase(Locale.ROOT))) {
                        result.add(new String[]{name, rs.getString(2)});
                    }
                }
            } finally {
                ctx.sessions.untrack(stmt);
            }
        } catch (SQLException e) {
            log.debug("query USER_OBJECTS invalid failed: {}", e.getMessage());
        }
        return result;
    }

    private void runPostDdlBatch(MigrationContext ctx, WorkerSession ws,
                                 List<PostDdlPlan> plans, List<ItemResult> results,
                                 AtomicReference<Exception> workerFatal) {
        for (PostDdlPlan plan : plans) {
            if (workerFatal.get() != null) {
                return;
            }
            checkCancelled(ctx.backSqlTask);
            PostDdlWork work = plan.work();
            MigrationObjectRef object = work.object();
            if (ctx.listener != null) {
                ctx.listener.onItemStart(work.index(), ctx.total, object.name());
            }
            ItemResult result = executePostDdlPlan(ctx, ws, plan);
            results.add(result);
            if (ctx.listener != null) {
                ctx.listener.onItemDone(work.index(), ctx.total, result);
            }
        }
    }

    /**
     * Returns a topological order of view positions so a selected view referenced by
     * another selected view is created first. Cycles keep their original relative order.
     */
    static List<Integer> orderViewDependencyOrder(List<String> viewNames,
                                                  List<String> viewScripts) {
        int n = viewNames.size();
        List<Set<String>> identifiers = new ArrayList<>(n);
        List<String> names = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            String name = viewNames.get(i) == null ? "" : viewNames.get(i).trim();
            int dot = name.lastIndexOf('.');
            if (dot >= 0) {
                name = name.substring(dot + 1);
            }
            name = DdlTextSupport.unquoteIdentifier(name).toUpperCase(Locale.ROOT);
            names.add(name);
            identifiers.add(extractSqlIdentifiers(viewScripts.get(i)));
        }
        List<Set<Integer>> dependents = new ArrayList<>(n);
        int[] indegree = new int[n];
        for (int i = 0; i < n; i++) {
            dependents.add(new TreeSet<>());
        }
        for (int i = 0; i < n; i++) {
            Set<String> refs = identifiers.get(i);
            for (int j = 0; j < n; j++) {
                if (i != j && !names.get(j).isEmpty()
                        && refs.contains(names.get(j))
                        && dependents.get(j).add(i)) {
                    indegree[i]++;
                }
            }
        }
        TreeSet<Integer> ready = new TreeSet<>();
        for (int i = 0; i < n; i++) {
            if (indegree[i] == 0) {
                ready.add(i);
            }
        }
        List<Integer> order = new ArrayList<>(n);
        while (!ready.isEmpty()) {
            int current = ready.pollFirst();
            order.add(current);
            for (int dependent : dependents.get(current)) {
                if (--indegree[dependent] == 0) {
                    ready.add(dependent);
                }
            }
        }
        if (order.size() < n) {
            Set<Integer> added = new HashSet<>(order);
            for (int i = 0; i < n; i++) {
                if (!added.contains(i)) {
                    order.add(i);
                }
            }
        }
        return order;
    }

    private static Set<String> extractSqlIdentifiers(String sql) {
        Set<String> result = new HashSet<>();
        if (sql == null || sql.isEmpty()) {
            return result;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?is)'(?:[^']|'')*'|\"(?:[^\"]|\"\")*\"|[A-Za-z_][A-Za-z0-9_$#]*")
                .matcher(sql);
        while (matcher.find()) {
            String token = matcher.group();
            if (token.charAt(0) == '\'') {
                continue;
            }
            if (token.charAt(0) == '"') {
                token = token.substring(1, token.length() - 1).replace("\"\"", "\"");
            }
            result.add(token.toUpperCase(Locale.ROOT));
        }
        return result;
    }

    private ItemResult executePostDdlPlan(MigrationContext ctx, WorkerSession ws,
                                          PostDdlPlan plan) {
        PostDdlWork work = plan.work();
        MigrationObjectRef object = work.object();
        if (plan.planningFailure() != null) {
            return plan.planningFailure();
        }
        if (object.kind() == MigrationObjectRef.Kind.FOREIGN_KEY
                && ctx.deferredForeignKeyNames.remove(
                        DdlTextSupport.normalizeObjectName(object.name()))) {
            log(ctx.listener, String.format(
                    I18n.t("migration.log.foreign_key_deferred",
                            "%s foreign key already created with deferred table constraints"),
                    object.displayName()));
            return new ItemResult(object, ItemStatus.SUCCESS, 0, null, null, null);
        }
        MigrationObjectRef.Kind kind = object.kind();
        Object ddlLock = isTableDependentKind(kind)
                ? ctx.tableDdlLocks.computeIfAbsent(
                        tableOwnerKey(object,
                                object.parent() == null || object.parent().isBlank()
                                        ? object.name() : object.parent()),
                        key -> new Object())
                : kind;
        try {
            synchronized (ddlLock) {
                if (plan.dropSql() != null) {
                    try {
                        executeTargetStatement(ctx, ws, plan.dropSql());
                        commitTarget(ctx, ws);
                        log(ctx.listener, String.format(
                                I18n.t("migration.log.drop", "%s dropped in target"),
                                object.displayName()));
                    } catch (Exception e) {
                        rollbackTargetQuietly(ctx, ws);
                        log.debug("drop ignored for {}: {}",
                                object.displayName(), errorMessage(e));
                    }
                }
                if (plan.script() != null) {
                    logDdlFile(object, "TARGET DDL", plan.script());
                    executeScript(ctx, ws, plan.script());
                    commitTarget(ctx, ws);
                    log(ctx.listener, String.format(
                            I18n.t("migration.log.ddl_ok", "%s structure created"),
                            object.displayName()));
                }
            }
            return new ItemResult(object, ItemStatus.SUCCESS, 0, null, null, null);
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return failureResult(ctx, ws, object, e);
        }
    }

    private void executeDeferredForLane(MigrationContext ctx, WorkerSession ws,
                                        List<DeferredTableDdl> deferred,
                                        Map<String, Integer> tableLanes,
                                        int writerLane, int writerCount,
                                        List<ItemResult> results,
                                        AtomicReference<Exception> workerFatal) {
        for (DeferredTableDdl ddl : deferred) {
            if (workerFatal.get() != null) {
                return;
            }
            int ownerLane = dependencyLane(
                    new MigrationObjectRef(
                            ddl.table().catalog(),
                            ddl.table().schema(),
                            MigrationObjectRef.Kind.TABLE,
                            ddl.table().name(),
                            null,
                            ddl.table().name()),
                    tableLanes,
                    writerCount);
            if (writerLane == ownerLane) {
                executeDeferredDdl(ctx, ws, ddl, results);
            }
        }
    }

    private record PostDdlWork(int index, int lane, GroupKey group, MigrationObjectRef object) {
    }

    /** Read 线程生成的后置对象目标 DDL，Writer 线程只负责执行。 */
    private record PostDdlPlan(PostDdlWork work, String dropSql, String script,
                               ItemResult planningFailure) {
    }

    /** 表 DDL 计划由 Read 线程生成，由 Write 线程在目标连接上执行。 */
    private record TableDdlPlan(String dropSql, String createScript, String truncateSql) {
    }

    /** Read 线程与 Write 线程之间的一次表 DDL 协作。 */
    private static final class TableDdlWork {
        final int index;
        final MigrationObjectRef object;
        final TableDdlPlan plan;
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicReference<ItemResult> result = new AtomicReference<>();

        TableDdlWork(int index, MigrationObjectRef object, TableDdlPlan plan) {
            this.index = index;
            this.object = object;
            this.plan = plan;
        }
    }

    /** 用户定义类型先于表创建，避免表字段引用类型时目标端尚不存在该类型。 */
    private void migratePreTableObjects(MigrationContext ctx,
                                        List<GroupKey> groups,
                                        List<MigrationObjectRef> objects,
                                        List<ItemResult> results) throws Exception {
        if (objects == null || objects.isEmpty()) {
            return;
        }
        try (WorkerSession ws = new WorkerSession(ctx)) {
            for (int i = 0; i < objects.size(); i++) {
                checkCancelled(ctx.backSqlTask);
                MigrationObjectRef object = objects.get(i);
                if (ctx.listener != null) {
                    ctx.listener.onItemStart(i, ctx.total, object.name());
                }
                ItemResult result;
                try {
                    ws.ensureSource(groups.get(i));
                    result = produceObjectDdlOnly(ctx, ws, object);
                } catch (CancellationException e) {
                    throw e;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new CancellationException("table migration cancelled");
                } catch (Throwable error) {
                    log.error("Exception caught and handled by fallback (no rethrow)", error);
                    Exception e = asException(error);
                    if (isConnectionFailure(e)) {
                        throw e;
                    }
                    result = failureResult(ctx, ws, object, e);
                }
                results.add(result);
                if (ctx.listener != null) {
                    ctx.listener.onItemDone(i, ctx.total, result);
                }
            }
        }
    }

    /**
     * 表工作线程：仅持源连接，生成目标 DDL 后交给 Writer 执行，随后读取该表数据。
     */
    private void runReader(MigrationContext ctx, List<GroupKey> tableGroups, List<MigrationObjectRef> tableObjects,
                           AtomicInteger dataCursor, List<BlockingQueue<RowBatch>> dataQueues,
                           List<List<Integer>> tableWriterLanes,
                           BlockingQueue<TableDdlWork> tableDdlQueue,
                           List<PostDdlWork> postDdlWorks,
                           List<ConcurrentLinkedQueue<PostDdlPlan>> postDdlQueues,
                           AtomicInteger postDdlCursor,
                           List<ItemResult> results, AtomicInteger readersRunning,
                           AtomicReference<Exception> workerFatal) {
        int total = tableObjects.size();
        logFile("Table reader/DDL thread started, tables=" + total);
        try (WorkerSession ws = new WorkerSession(ctx, false)) {
            for (int local = dataCursor.getAndIncrement(); local < total; local = dataCursor.getAndIncrement()) {
                checkCancelled(ctx.backSqlTask);
                if (workerFatal.get() != null) {
                    return;
                }
                MigrationObjectRef object = tableObjects.get(local);
                logFile("Reader claimed table index=" + local
                        + ", table=" + object.displayName());
                if (ctx.listener != null) {
                    ctx.listener.onItemStart(local, ctx.total, object.name());
                }
                try {
                    ItemResult wildcard = wildcardFailure(ctx, object);
                    if (wildcard != null) {
                        results.add(wildcard);
                        if (ctx.listener != null) {
                            ctx.listener.onItemDone(local, ctx.total, wildcard);
                        }
                        continue;
                    }
                    ws.ensureSource(tableGroups.get(local));
                    logFile("Reader source ready, table=" + object.displayName());
                    long planStartedNanos = System.nanoTime();
                    TableDdlPlan plan = prepareTableDdl(ctx, ws, object);
                    logFile("Reader DDL prepared, table=" + object.displayName());
                    long planMillis = elapsedMillis(planStartedNanos);
                    TableDdlWork work = new TableDdlWork(local, object, plan);
                    long queuedStartedNanos = System.nanoTime();
                    while (!tableDdlQueue.offer(work, 100, TimeUnit.MILLISECONDS)) {
                        checkCancelled(ctx.backSqlTask);
                        if (workerFatal.get() != null) {
                            return;
                        }
                    }
                    while (!work.done.await(100, TimeUnit.MILLISECONDS)) {
                        checkCancelled(ctx.backSqlTask);
                        if (workerFatal.get() != null) {
                            return;
                        }
                    }
                    ItemResult ddlResult = work.result.get();
                    logFile("TABLE DDL plan ready: table=" + object.displayName()
                            + ", planMs=" + planMillis
                            + ", writerWaitMs=" + elapsedMillis(queuedStartedNanos)
                            + ", result=" + (ddlResult == null ? "pending-data" : ddlResult.status()));
                    if (ddlResult != null) {
                        // Writer 已记录无数据成功或失败结果。
                        continue;
                    }
                    ItemResult immediate = produceTableData(
                            ctx, ws, object, local, dataQueues,
                            tableWriterLanes.get(local), results, workerFatal);
                    if (immediate != null) {
                        // 无列信息/产批前失败：当场出结果；其余由管道完成时异步出结果
                        results.add(immediate);
                        if (ctx.listener != null) {
                            ctx.listener.onItemDone(local, ctx.total, immediate);
                        }
                    }
                } catch (CancellationException e) {
                    throw e;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new CancellationException("table migration cancelled");
                } catch (Exception e) {
                    if (isConnectionFailure(e)) {
                        log.error("Migration reader connection failure: object={}",
                                object.displayName(), e);
                        throw e;
                    }
                    log.error("Migration reader object failure: object={}",
                            object.displayName(), e);
                    // 源端对象级错误：记录完整源端错误号和错误信息后继续下一对象。
                    ItemResult result = failureResult(
                            ctx, ws, object, FailureSide.SOURCE, e);
                    results.add(result);
                    if (ctx.listener != null) {
                        ctx.listener.onItemDone(local, ctx.total, result);
                    }
                }
            }
            int postCount = postDdlWorks == null ? 0 : postDdlWorks.size();
            for (int local = postDdlCursor.getAndIncrement(); local < postCount;
                 local = postDdlCursor.getAndIncrement()) {
                checkCancelled(ctx.backSqlTask);
                if (workerFatal.get() != null) {
                    return;
                }
                PostDdlWork work = postDdlWorks.get(local);
                PostDdlPlan plan;
                try {
                    ws.ensureSource(work.group());
                    plan = preparePostDdl(ctx, ws, work);
                } catch (CancellationException e) {
                    throw e;
                } catch (Exception e) {
                    log.error("Exception caught and handled by fallback (no rethrow)", e);
                    if (isConnectionFailure(e)) {
                        throw e;
                    }
                    plan = new PostDdlPlan(work, null, null,
                            failureResult(ctx, ws, work.object(), FailureSide.SOURCE, e));
                }
                postDdlQueues.get(work.lane()).add(plan);
            }
        } catch (CancellationException e) {
            logFile("Reader thread cancelled: " + e.getMessage());
            // 取消：安静退出
        } catch (Throwable error) {
            Exception e = asException(error);
            recordWorkerFatal(ctx, workerFatal, e);
            log.error("Migration reader worker failure", error);
            logFile("Reader worker failed: " + errorMessage(error));
            log(ctx.listener, String.format(
                    I18n.t("migration.log.failed", "%s failed: %s"), "-", errorMessage(e)));
        } finally {
            readersRunning.decrementAndGet();
            logFile("Table reader/DDL thread finished");
        }
    }

    /** Read 线程：只生成后置对象的目标 DDL，不执行目标 SQL。 */
    private PostDdlPlan preparePostDdl(MigrationContext ctx, WorkerSession ws,
                                       PostDdlWork work) throws Exception {
        MigrationObjectRef object = work.object();
        ItemResult wildcard = wildcardFailure(ctx, object);
        if (wildcard != null) {
            return new PostDdlPlan(work, null, null, wildcard);
        }
        MigrationRequest request = ctx.request;
        String dropSql = request.overwrite() && request.migrateDdl()
                ? buildDropSql(ctx, object)
                : null;
        String script = request.migrateDdl()
                ? rewriteMigrationSchemaQualifiers(
                        ctx, object, buildDdlScript(ctx, ws, object))
                : null;
        return new PostDdlPlan(work, dropSql, script, null);
    }

    /**
     * 从持久化明细恢复的对象只有名称，实际迁移时再补宿主表。
     * 这只发生在后置对象所需的源端元数据读取阶段，不参与启动前的对象列表加载。
     */

    /**
     * 读线程拉数产批（无 DDL，阶段 A 已建好结构）：物化行 → 批次入队，写线程消费写入目标。
     * 返回非 null 表示当场出结果（无列信息按 0 行成功）；其余经 {@link #maybeCompletePipe} 异步出。
     */
    private ItemResult produceTableData(MigrationContext ctx, WorkerSession ws, MigrationObjectRef object,
                                        int index, List<BlockingQueue<RowBatch>> dataQueues,
                                        List<Integer> writerLanes, List<ItemResult> results,
                                        AtomicReference<Exception> workerFatal) throws Exception {
        TablePipe pipe = null;
        try {
            pipe = preparePipe(ctx, ws, object, index);
            if (pipe == null) {
                // 无列信息：沿用旧 copyData 的早退语义，按 0 行成功处理
                return new ItemResult(object, ItemStatus.SUCCESS, 0, null, null, null);
            }
            streamProduce(ctx, ws, pipe, dataQueues, writerLanes, workerFatal);
            pipe.produceDone = true;
        } catch (CancellationException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("table migration cancelled");
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            if (pipe == null) {
                throw e; // 管道未建立（取列元数据等失败）：走对象级失败
            }
            pipe.failure = e;
            pipe.failureSide = FailureSide.SOURCE;
            pipe.produceDone = true;
        }
        maybeCompletePipe(ctx, pipe, results);
        return null;
    }

    /** Read 线程：获取源端 DDL 并生成目标端 DDL 计划，不接触目标连接。 */
    private TableDdlPlan prepareTableDdl(MigrationContext ctx, WorkerSession ws,
                                         MigrationObjectRef object) throws Exception {
        MigrationRequest request = ctx.request;
        String objectName = object.name();
        String dropSql = null;
        String createScript = null;
        String truncateSql = null;
        if (request.overwrite() && request.migrateDdl()) {
            dropSql = buildDropSql(ctx, object);
        }
        if (request.migrateDdl()) {
            createScript = rewriteMigrationSchemaQualifiers(
                    ctx, object, buildDdlScript(ctx, ws, object));
        }
        boolean recreated = request.overwrite() && request.migrateDdl();
        if (request.migrateData() && !recreated && request.truncateTable()) {
            String targetTableName = targetDefaultName(ctx, objectName);
            truncateSql = ctx.targetPlatform.truncateTableSql(
                    ctx.request.target(), targetTableName);
            if (truncateSql == null || truncateSql.isBlank()) {
                truncateSql = "DELETE FROM " + targetTableName;
            }
        }
        return new TableDdlPlan(dropSql, createScript, truncateSql);
    }

    /** Write 线程：执行 Read 线程生成的表 DDL 计划。 */
    private ItemResult executeTableDdl(MigrationContext ctx, WorkerSession ws,
                                       TableDdlWork work) {
        MigrationRequest request = ctx.request;
        MigrationObjectRef object = work.object;
        String displayName = object.displayName();
        try {
            Object tableLock = ctx.tableDdlLocks.computeIfAbsent(
                    tableOwnerKey(object, object.name()), key -> new Object());
            synchronized (tableLock) {
                if (work.plan.dropSql() != null) {
                    try {
                        executeTargetStatement(ctx, ws, work.plan.dropSql());
                        commitTarget(ctx, ws);
                        log(ctx.listener, String.format(
                                I18n.t("migration.log.drop", "%s dropped in target"), displayName));
                    } catch (Exception e) {
                        rollbackTargetQuietly(ctx, ws);
                        log.debug("drop ignored for {}: {}", displayName, errorMessage(e));
                    }
                }
                if (work.plan.createScript() != null) {
                    logDdlFile(object, "TARGET DDL", work.plan.createScript());
                    executeScript(ctx, ws, work.plan.createScript());
                    commitTarget(ctx, ws);
                    log(ctx.listener, String.format(
                            I18n.t("migration.log.ddl_ok", "%s structure created"), displayName));
                }
                if (work.plan.truncateSql() != null) {
                    executeTargetStatement(ctx, ws, work.plan.truncateSql());
                    commitTarget(ctx, ws);
                    log(ctx.listener, String.format(
                            I18n.t("migration.log.truncate_ok", "%s target table cleared"), displayName));
                }
            }
            return request.migrateData()
                    ? null
                    : new ItemResult(object, ItemStatus.SUCCESS, 0, null, null, null);
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return failureResult(ctx, ws, object, e);
        }
    }

    /**
     * 阶段 C（写线程）：非表对象 DDL 直接回放（覆盖 DROP + 建表），当场出 ItemResult。
     * 调用前提：全部表数据迁移已完成（阶段屏障在写线程主循环里判定）。
     */
    private ItemResult produceObjectDdlOnly(MigrationContext ctx, WorkerSession ws, MigrationObjectRef object) {
        MigrationRequest request = ctx.request;
        String displayName = object.displayName();
        try {
            ItemResult wildcard = wildcardFailure(ctx, object);
            if (wildcard != null) {
                return wildcard;
            }
            if (object.kind() == MigrationObjectRef.Kind.FOREIGN_KEY
                    && ctx.deferredForeignKeyNames.remove(DdlTextSupport.normalizeObjectName(object.name()))) {
                log(ctx.listener, String.format(
                        I18n.t("migration.log.foreign_key_deferred",
                                "%s foreign key already created with deferred table constraints"),
                        displayName));
                return new ItemResult(object, ItemStatus.SUCCESS, 0, null, null, null);
            }
            MigrationObjectRef.Kind kind = object.kind();
            // 表依赖对象按宿主表串行；不同表可并行。独立对象仍按类型串行。
            Object ddlLock = isTableDependentKind(kind)
                    ? ctx.tableDdlLocks.computeIfAbsent(
                            tableOwnerKey(object,
                                    object.parent() == null || object.parent().isBlank()
                                            ? object.name() : object.parent()),
                            key -> new Object())
                    : kind;
            synchronized (ddlLock) {
                if (request.overwrite() && request.migrateDdl()) {
                    String dropSql = buildDropSql(ctx, object);
                    if (dropSql == null) {
                        log.debug("drop skipped for {}: no host table", displayName);
                    } else {
                        try {
                            executeTargetStatement(ctx, ws, dropSql);
                            commitTarget(ctx, ws);
                            log(ctx.listener, String.format(
                                    I18n.t("migration.log.drop", "%s dropped in target"), displayName));
                        } catch (Exception e) {
                            rollbackTargetQuietly(ctx, ws);
                            log.debug("drop ignored for {}: {}", displayName, errorMessage(e));
                        }
                    }
                }
                if (request.migrateDdl()) {
                    String script;
                    try {
                        script = rewriteMigrationSchemaQualifiers(
                                ctx, object, buildDdlScript(ctx, ws, object));
                    } catch (CancellationException e) {
                        throw e;
                    } catch (Exception e) {
                        log.error("Exception caught and handled by fallback (no rethrow)", e);
                        return failureResult(ctx, ws, object, FailureSide.SOURCE, e);
                    }
                    logDdlFile(object, "TARGET DDL", script);
                    executeScript(ctx, ws, script);
                    commitTarget(ctx, ws);
                    log(ctx.listener, String.format(
                            I18n.t("migration.log.ddl_ok", "%s structure created"), displayName));
                }
            }
            return new ItemResult(object, ItemStatus.SUCCESS, 0, null, null, null);
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return failureResult(ctx, ws, object, e);
        }
    }

    /** 阶段 C1：执行单条延迟 DDL（约束），失败经 {@link #failureResult} 归因到所属表。 */
    private void executeDeferredDdl(MigrationContext ctx, WorkerSession ws, DeferredTableDdl deferred,
                                    List<ItemResult> results) {
        MigrationObjectRef table = deferred.table();
        try {
            executeTargetStatement(ctx, ws, deferred.sql());
            commitTarget(ctx, ws);
            log(ctx.listener, String.format(
                    I18n.t("migration.log.deferred_ddl_ok", "%s post-data DDL applied"), table.displayName()));
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            results.add(failureResult(ctx, ws, table, e));
        }
    }

    /** 通配防御：未展开的通配条目记 FAILED 并返回结果；可正常处理返回 null。 */
    private ItemResult wildcardFailure(MigrationContext ctx, MigrationObjectRef object) {
        if (!object.needsExpansion()) {
            return null;
        }
        String message = String.format(
                I18n.t("migration.log.failed_wildcard",
                        "Wildcard object %s was not expanded before migration"),
                object.displayName());
        log(ctx.listener, message);
        return new ItemResult(object, ItemStatus.FAILED, 0, message, null, null);
    }

    /** 对象级失败收尾：回滚 + 解包 SqlFailedException/链式 SQLException，生成 FAILED ItemResult 并打日志。 */
    private ItemResult failureResult(MigrationContext ctx, WorkerSession ws, MigrationObjectRef object, Exception e) {
        return failureResult(ctx, ws, object, FailureSide.TARGET, e);
    }

    private ItemResult failureResult(MigrationContext ctx, WorkerSession ws,
                                     MigrationObjectRef object, FailureSide side, Exception e) {
        Exception originalFailure = e;
        rollbackTargetQuietly(ctx, ws);
        String errorSql = null;
        if (e instanceof SqlFailedException sqlFailed) {
            side = sqlFailed.getSide();
            errorSql = sqlFailed.getSql();
            if (sqlFailed.getCause() instanceof Exception cause) {
                e = cause;
            }
        }
        while (e instanceof SQLException sqlEx && sqlEx.getNextException() != null) {
            e = sqlEx.getNextException();
        }
        // 数据库错误号：vendor code 优先，无则 SQLState
        String errorCode = null;
        if (e instanceof SQLException sqlEx) {
            if (sqlEx.getErrorCode() != 0) {
                errorCode = String.valueOf(sqlEx.getErrorCode());
            } else if (sqlEx.getSQLState() != null && !sqlEx.getSQLState().isBlank()) {
                errorCode = sqlEx.getSQLState();
            }
        }
        String reason = endpointErrorMessage(side, errorCode, errorMessage(e));
        log(ctx.listener, String.format(
                I18n.t("migration.log.failed", "%s failed: %s"),
                object.displayName(), reason));
        logFile(object.displayName() + " FAILED: " + reason
                + (errorSql == null || errorSql.isBlank() ? "" : ", sql=" + errorSql));
        log.error("Migration item failed. object={}, side={}, sql=\n{}\n", object.displayName(), side, errorSql, originalFailure);
        return new ItemResult(object, ItemStatus.FAILED, 0, reason, errorSql, null);
    }

    /**
     * 写线程主循环：从开始即可消费已创建表的数据批次；全部表 DDL/数据处理完成后，
     * 按宿主表分组执行延迟约束、索引、外键、触发器。
     * 同一张表的后置对象只由该 writer lane 串行处理。
     * 管道已失败（读/写首错）的批次直接丢弃；全部工作完成后退出。
     */
    private void runWriter(MigrationContext ctx, int writerLane,
                           BlockingQueue<TableDdlWork> tableDdlQueue,
                           BlockingQueue<RowBatch> dataQueue,
                           List<BlockingQueue<RowBatch>> dataQueues,
                           AtomicInteger stealCursor,
                           AtomicInteger[] queueActiveWriters,
                           AtomicInteger readersRunning,
                           AtomicInteger activeWriters,
                           Map<String, Integer> tablePostLanes,
                           ConcurrentLinkedQueue<PostDdlPlan> postDdlQueue,
                           List<ItemResult> results, AtomicReference<Exception> workerFatal) {
        logFile("Writer thread started, lane=" + writerLane
                + ", deferredConstraints=" + ctx.deferredConstraints.size());
        try (WorkerSession ws = new WorkerSession(ctx)) {
            // —— 阶段 B/C：消费数据队列；全部表数据完成后转非表对象 DDL ——
            Map<TablePipe, PreparedStatement> stmtCache = new java.util.HashMap<>();
            java.util.Set<Integer> assistedTables = new java.util.HashSet<>();
            try {
                while (true) {
                    TableDdlWork tableDdlWork = tableDdlQueue.poll();
                    if (tableDdlWork != null) {
                        ItemResult ddlResult = null;
                        long ddlStartedNanos = System.nanoTime();
                        try {
                            ddlResult = executeTableDdl(ctx, ws, tableDdlWork);
                            tableDdlWork.result.set(ddlResult);
                        } finally {
                            tableDdlWork.done.countDown();
                        }
                        logFile("TABLE DDL executed: lane=" + writerLane
                                + ", table=" + tableDdlWork.object.displayName()
                                + ", elapsedMs=" + elapsedMillis(ddlStartedNanos)
                                + ", result=" + (ddlResult == null ? "data" : ddlResult.status()));
                        if (ddlResult != null) {
                            results.add(ddlResult);
                            if (ctx.listener != null) {
                                ctx.listener.onItemDone(
                                        tableDdlWork.index, ctx.total, ddlResult);
                            }
                        }
                        continue;
                    }
                    QueuedBatch queuedBatch;
                    try {
                        queuedBatch = takeQueuedBatch(
                                dataQueue, dataQueues, writerLane, stealCursor,
                                queueActiveWriters);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new CancellationException("table migration cancelled");
                    }
                    if (queuedBatch == null) {
                        // 表工作线程未尽、队列未空或有在写批次：继续等
                        if (readersRunning.get() != 0 || hasQueuedBatches(dataQueues)
                                || activeWriters.get() != 0) {
                            checkCancelled(ctx.backSqlTask);
                            if (workerFatal.get() != null) {
                                return; // 目标连接打不开等致命错误：主流程汇总后整体失败
                            }
                            continue;
                        }
                        // —— 阶段 C：全部表数据已完成 ——
                        checkCancelled(ctx.backSqlTask);
                        // 同一宿主表的延迟约束、索引、外键和触发器只由当前 lane 的执行。
                        executeDeferredForLane(ctx, ws, ctx.deferredConstraints,
                                tablePostLanes, writerLane, dataQueues.size(), results, workerFatal);
                        executeNonViewPostDdl(ctx, ws, postDdlQueue, results, workerFatal);
                        return;
                    }
                    RowBatch batch = queuedBatch.batch();
                    if (queuedBatch.queueLane() != writerLane
                            && assistedTables.add(batch.pipe.index)) {
                        logFile("WRITE ASSIST: helperLane=" + writerLane
                                + ", queueLane=" + queuedBatch.queueLane()
                                + ", table=" + batch.pipe.table.displayName());
                    }
                    TablePipe pipe = batch.pipe;
                    activeWriters.incrementAndGet();
                    long batchStartedNanos = System.nanoTime();
                    try {
                        if (pipe.failure == null) {
                            long bindStartedNanos = System.nanoTime();
                            PreparedStatement ps = stmtCache.get(pipe);
                            if (ps == null) {
                                ps = ws.targetConn.prepareStatement(pipe.insertSql);
                                ctx.sessions.track(ps);
                                stmtCache.put(pipe, ps);
                            }
                            ctx.backSqlTask.setStmt(ps);
                            boolean[] rawHexParameters = pipe.rawHexParameters;
                            if (rawHexParameters == null) {
                                rawHexParameters = rawParameterTypes(ps, pipe.types.length);
                                pipe.rawHexParameters = rawHexParameters;
                            }
                            for (Object[] row : batch.rows) {
                                checkCancelled(ctx.backSqlTask);
                                for (int i = 0; i < row.length; i++) {
                                    bindObject(ps, i + 1, row[i], pipe.types[i],
                                            rawHexParameters[i]);
                                }
                                ps.addBatch();
                            }
                            long bindNanos = System.nanoTime() - bindStartedNanos;
                            long executeStartedNanos = System.nanoTime();
                            ps.executeBatch();
                            long executeNanos = System.nanoTime() - executeStartedNanos;
                            long commitStartedNanos = System.nanoTime();
                            commitTarget(ctx, ws);
                            long commitNanos = System.nanoTime() - commitStartedNanos;
                            pipe.bindNanos.addAndGet(bindNanos);
                            pipe.executeNanos.addAndGet(executeNanos);
                            pipe.commitNanos.addAndGet(commitNanos);
                            pipe.writtenBatches.incrementAndGet();
                            long batchNanos = System.nanoTime() - batchStartedNanos;
                            pipe.maxBatchNanos.accumulateAndGet(batchNanos, Math::max);
                            if (batchNanos >= TimeUnit.MILLISECONDS.toNanos(1_000)) {
                                logFile("WRITE SLOW: lane=" + writerLane
                                        + ", table=" + pipe.table.displayName()
                                        + ", rows=" + batch.rows.size()
                                        + ", bindMs=" + bindNanos / 1_000_000L
                                        + ", executeMs=" + executeNanos / 1_000_000L
                                        + ", commitMs=" + commitNanos / 1_000_000L
                                        + ", totalMs=" + batchNanos / 1_000_000L);
                            }
                            long copied = pipe.copied.addAndGet(batch.rows.size());
                            emitDataProgress(ctx, pipe.table, pipe.totalRows, copied);
                        }
                    } catch (CancellationException e) {
                        throw e;
                    } catch (Exception e) {
                        log.error("Exception caught and handled by fallback (no rethrow)", e);
                        // 首错定格后该表后续批次全部丢弃；出错语句从缓存移除
                        if (pipe.failure == null) {
                            pipe.failure = e;
                            pipe.failureSide = FailureSide.TARGET;
                            pipe.failureSql = pipe.insertSql;
                        }
                        rollbackTargetQuietly(ctx, ws);
                        PreparedStatement broken = stmtCache.remove(pipe);
                        if (broken != null) {
                            ctx.sessions.untrack(broken);
                            try {
                                broken.close();
                            } catch (Exception ignored) {
                                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                            }
                        }
                    } finally {
                        if (batch.bytePermits > 0) {
                            ctx.byteBudget.release(batch.bytePermits);
                        }
                        queueActiveWriters[queuedBatch.queueLane()].decrementAndGet();
                        activeWriters.decrementAndGet();
                        pipe.pending.decrementAndGet();
                        maybeCompletePipe(ctx, pipe, results);
                    }
                }
            } finally {
                ctx.backSqlTask.setStmt(null);
                for (PreparedStatement ps : stmtCache.values()) {
                    ctx.sessions.untrack(ps);
                    try {
                        ps.close();
                    } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                }
            }
        } catch (CancellationException e) {
            logFile("Writer thread cancelled: " + e.getMessage());
            // 取消：安静退出
        } catch (Throwable error) {
            Exception e = asException(error);
            recordWorkerFatal(ctx, workerFatal, e);
            log.error("Migration writer worker failure", error);
            logFile("Writer worker failed: " + errorMessage(error));
            log(ctx.listener, String.format(
                    I18n.t("migration.log.failed", "%s failed: %s"), "-", errorMessage(e)));
        } finally {
            logFile("Writer thread finished, lane=" + writerLane);
        }
    }

    /** 管道完成判定（读产完 + 产出批次全部出结果），恰好出一次 ItemResult；读写线程都会调用。 */
    private static boolean hasQueuedBatches(List<BlockingQueue<RowBatch>> dataQueues) {
        for (BlockingQueue<RowBatch> queue : dataQueues) {
            if (!queue.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static QueuedBatch takeQueuedBatch(
            BlockingQueue<RowBatch> homeQueue,
            List<BlockingQueue<RowBatch>> dataQueues,
            int writerLane,
            AtomicInteger stealCursor,
            AtomicInteger[] queueActiveWriters) throws InterruptedException {
        RowBatch own = homeQueue.poll(25, TimeUnit.MILLISECONDS);
        if (own != null) {
            queueActiveWriters[writerLane].incrementAndGet();
            return new QueuedBatch(writerLane, own);
        }
        int queueCount = dataQueues.size();
        if (queueCount == 0) {
            return null;
        }
        int start = Math.floorMod(stealCursor.getAndIncrement(), queueCount);
        java.util.BitSet skipped = new java.util.BitSet(queueCount);
        for (int attempt = 0; attempt < queueCount; attempt++) {
            int bestLane = -1;
            int bestActive = Integer.MAX_VALUE;
            int bestBacklog = -1;
            for (int offset = 0; offset < queueCount; offset++) {
                int lane = (start + offset) % queueCount;
                if (lane == writerLane || skipped.get(lane)) {
                    continue;
                }
                int backlog = dataQueues.get(lane).size();
                if (backlog <= 0) {
                    continue;
                }
                int active = queueActiveWriters[lane].get();
                if (active < bestActive
                        || (active == bestActive && backlog > bestBacklog)) {
                    bestLane = lane;
                    bestActive = active;
                    bestBacklog = backlog;
                }
            }
            if (bestLane < 0) {
                return null;
            }
            RowBatch stolen = dataQueues.get(bestLane).poll();
            if (stolen != null) {
                queueActiveWriters[bestLane].incrementAndGet();
                return new QueuedBatch(bestLane, stolen);
            }
            skipped.set(bestLane);
        }
        return null;
    }

    private void maybeCompletePipe(MigrationContext ctx, TablePipe pipe, List<ItemResult> results) {
        synchronized (pipe) {
            if (pipe.completed || !pipe.produceDone || pipe.pending.get() != 0) {
                return;
            }
            pipe.completed = true;
        }
        ItemResult result = buildPipeResult(ctx, pipe);
        results.add(result);
        if (ctx.listener != null) {
            ctx.listener.onItemDone(pipe.index, ctx.total, result);
        }
    }

    /** 管道收尾：按首错（有则 FAILED）与已写入行数生成 ItemResult，并打完成日志。 */
    private ItemResult buildPipeResult(MigrationContext ctx, TablePipe pipe) {
        String displayName = pipe.table.displayName();
        long copiedRows = pipe.copied.get();
        int batches = pipe.writtenBatches.get();
        long bindMillis = pipe.bindNanos.get() / 1_000_000L;
        long executeMillis = pipe.executeNanos.get() / 1_000_000L;
        long commitMillis = pipe.commitNanos.get() / 1_000_000L;
        long maxBatchMillis = pipe.maxBatchNanos.get() / 1_000_000L;
        logFile("DATA WRITE done: table=" + displayName
                + ", rows=" + copiedRows
                + ", batches=" + batches
                + ", bindMs=" + bindMillis
                + ", executeMs=" + executeMillis
                + ", commitMs=" + commitMillis
                + ", maxBatchMs=" + maxBatchMillis);
        if (pipe.failure == null) {
            log(ctx.listener, String.format(
                    I18n.t("migration.log.data_ok", "%s data migrated, %d rows copied"),
                    displayName, copiedRows));
            return new ItemResult(pipe.table, ItemStatus.SUCCESS, copiedRows, null, null, null);
        }
        // SqlFailedException 解包：取出错 SQL；驱动链式包装（如 BatchUpdateException）下钻到链尾真实错误
        Exception e = pipe.failure;
        FailureSide side = pipe.failureSide == null ? FailureSide.TARGET : pipe.failureSide;
        String errorSql = pipe.failureSql;
        if (e instanceof SqlFailedException sqlFailed) {
            side = sqlFailed.getSide();
            errorSql = sqlFailed.getSql();
            if (sqlFailed.getCause() instanceof Exception cause) {
                e = cause;
            }
        }
        while (e instanceof SQLException sqlEx && sqlEx.getNextException() != null) {
            e = sqlEx.getNextException();
        }
        // 数据库错误号：vendor code 优先，无则 SQLState
        String errorCode = null;
        if (e instanceof SQLException sqlEx) {
            if (sqlEx.getErrorCode() != 0) {
                errorCode = String.valueOf(sqlEx.getErrorCode());
            } else if (sqlEx.getSQLState() != null && !sqlEx.getSQLState().isBlank()) {
                errorCode = sqlEx.getSQLState();
            }
        }
        String reason = endpointErrorMessage(side, errorCode, errorMessage(e));
        log(ctx.listener, String.format(
                I18n.t("migration.log.failed", "%s failed: %s"),
                displayName, reason));
        log.error("Migration write batch failed. table={}, side={}, sql=\n{}\n", displayName, side, errorSql, pipe.failure);
        return new ItemResult(pipe.table, ItemStatus.FAILED, copiedRows, reason, errorSql, null);
    }

    // ==================================================================
    // DDL
    // ==================================================================

    private String buildDdlScript(MigrationContext ctx, WorkerSession ws, MigrationObjectRef object) throws Exception {
        String objectName = object.name();
        boolean isTable = object.kind() == MigrationObjectRef.Kind.TABLE;
        String connectionSourceMappingType = isTable ? sourceMappingType(ctx) : null;
        String tableSourceMappingType = isTable
                ? resolveTableSourceMappingType(ctx, ws, object)
                : null;
        String sourceDbType = ctx.request.source() == null ? null : ctx.request.source().getDbtype();
        boolean useDefaultTableMapping = isTable && shouldUseDefaultTableMapping(
                sourceDbType, tableSourceMappingType, connectionSourceMappingType);
        String sourceMappingType = isTable ? tableSourceMappingType : null;
        // 表 SQLMODE 与源连接 SQLMODE 不一致时走表模式的默认映射，忽略用户映射表、保留源类型与字符长度配置。
        Map<String, String> globalTypes = isTable && !useDefaultTableMapping
                ? ctx.request.mappings()
                : Map.of();
        Set<String> excludedSourceTypes = useDefaultTableMapping
                ? Set.of() : ctx.request.excludedMappingTypes();
        boolean applyGlobal = !globalTypes.isEmpty();
        boolean charOverflowConfigured = ctx.request.characterOverflowType() != null
                && !"N/A".equalsIgnoreCase(ctx.request.characterOverflowType().trim());
        boolean varcharOverflowConfigured = ctx.request.varcharOverflowType() != null
                && !"N/A".equalsIgnoreCase(ctx.request.varcharOverflowType().trim());
        boolean applyCharacterLengthChange = isTable && !useDefaultTableMapping
                && ((ctx.request.characterLengthChange() != null
                && !"N/A".equalsIgnoreCase(ctx.request.characterLengthChange().trim()))
                || charOverflowConfigured || varcharOverflowConfigured);
        boolean preserveSourceTypes = isTable && !useDefaultTableMapping
                && ctx.request.skipTypeMapping();
        boolean useNativeTableDdl = isTable && !useDefaultTableMapping
                && !applyGlobal && !applyCharacterLengthChange
                && MigrationConnectInfo.canReplayNativeTableDdl(
                        ctx.request.source(), ctx.request.target(), ctx.targetMappingType,
                        ctx.sourceEffectiveType);
        if (object.kind() != MigrationObjectRef.Kind.TABLE || useNativeTableDdl) {
            // 无自定义映射且源库类型等于目标 SQLMODE/库类型时回放原生建表 DDL；否则走 TypeMapper 转换
            DdlRepository ddl = ctx.resolver.ddl(ws.sourceSessionConnect);
            // 原生 DDL 按 kind 分派：同族全保真；视图/同义词跨族转换；
            // 序列走独立方言转换，其余跨族对象原样回放。
            ObjectDdlService.ObjectKind plainKind = ObjectDdlService.plainKindOf(object.kind());
            String script;
            if (plainKind != null) {
                script = ObjectDdlService.printDdl(ws.sourceConn, ddl, plainKind, objectName);
                logDdlFile(object, "SOURCE DDL", script);
                if (!MigrationConnectInfo.canReplayNativeObjectDdl(
                        ctx.request.source(), ctx.request.target(), targetTypeForDdl(ctx),
                        ctx.sourceEffectiveType)) {
                    if (object.kind() == MigrationObjectRef.Kind.VIEW) {
                        script = ViewSynonymDdlConverter.convertView(
                                script, objectName, ctx.sourceEffectiveType,
                                targetTypeForDdl(ctx), ctx.request.targetSchema(),
                                oracleTargetUsesQuotes(ctx),
                                ctx.request.source() == null ? null
                                        : ctx.request.source().getDbtype(),
                                ctx.request.target() == null ? null
                                        : ctx.request.target().getDbtype());
                    } else if (object.kind() == MigrationObjectRef.Kind.SYNONYM) {
                        String targetDbType = ctx.request.target() == null
                                || ctx.request.target().getDbtype() == null
                                || ctx.request.target().getDbtype().isBlank()
                                ? targetTypeForDdl(ctx) : ctx.request.target().getDbtype();
                        script = ViewSynonymDdlConverter.convertSynonym(
                                script, objectName, ctx.sourceEffectiveType,
                                targetDbType, targetTypeForDdl(ctx),
                                ctx.request.targetSchema(),
                                oracleTargetUsesQuotes(ctx));
                    }
                }
            } else {
                script = switch (object.kind()) {
                    case TABLE -> {
                        String sourceDdl = ddl.printTableForMigration(ws.sourceConn, objectName);
                        logDdlFile(object, "SOURCE DDL", sourceDdl);
                        yield separateNativeForeignKeys(ctx, object, sourceDdl);
                    }
                    case SEQUENCE -> buildSequenceDdl(ctx, ws, ddl, objectName);
                    case INDEX -> buildIndexDdl(ctx, ws, object);
                    case FOREIGN_KEY -> buildForeignKeyDdl(ctx, ws, object);
                    default -> throw new SQLException("wildcard object has no DDL");
                };
            }
            return normalizeDdlForTarget(ctx, script);
        }
        DdlRepository sourceDdlRepository = ctx.resolver.ddl(ws.sourceSessionConnect);
        logDdlFile(object, "SOURCE DDL",
                sourceDdlRepository.printTableForMigration(ws.sourceConn, objectName));
        // 字段类型映射同时使用源/目标产品及各自有效 SQLMODE
        ArrayList<ColumnsInfo> columns = ctx.sourceMeta.getColumns(ws.sourceConn, objectName);
        List<TableConstraint> tableConstraints;
        try {
            tableConstraints = ctx.sourceMeta.getTableConstraints(ws.sourceConn, objectName);
        } catch (Exception e) {
            log.debug("Read table constraints failed for {}", objectName, e);
            tableConstraints = List.of();
        }
        Map<String, String> columnTargetTypeOverrides;
        if (!useDefaultTableMapping) {
            columnTargetTypeOverrides = TypeMapper.applyCharacterLengthChange(
                    sourceMappingType, columns, ctx.request.characterLengthChange(),
                    ctx.request.characterMaxLength(), ctx.request.characterOverflowType(),
                    ctx.request.characterOverflowIncludeLength(),
                    ctx.request.varcharMaxLength(), ctx.request.varcharOverflowType(),
                    ctx.request.varcharOverflowIncludeLength());
        } else {
            Connect targetConnect = ctx.request.target();
            String targetSqlMode = targetConnect == null ? null : targetConnect.getSqlmode();
            boolean targetHasSqlMode = CharacterLengthDefaults.hasSqlModeValue(targetSqlMode)
                    || "ORACLE".equalsIgnoreCase(ctx.targetMappingType)
                    || "MYSQL".equalsIgnoreCase(ctx.targetMappingType);
            CharacterLengthDefaults.Values charDefaults = CharacterLengthDefaults.forTarget(
                    targetConnect == null ? null : targetConnect.getDbtype(), targetHasSqlMode);
            columnTargetTypeOverrides = TypeMapper.applyCharacterLengthChange(
                    sourceMappingType, columns, "N/A",
                    charDefaults.charMaxLength(), charDefaults.charOverflowType(),
                    charDefaults.charIncludeLength(),
                    charDefaults.varcharMaxLength(), charDefaults.varcharOverflowType(),
                    charDefaults.varcharIncludeLength());
        }
        List<String> primaryKeyColumns = ctx.sourceMeta.getPrimaryKeyColumns(ws.sourceConn, objectName);
        String tableComment = null;
        try {
            tableComment = ctx.sourceMeta.getTableComment(ws.sourceConn, objectName);
        } catch (Exception e) {
            log.debug("getTableComment failed for {}", objectName, e);
        }
        List<String> warnings = new ArrayList<>();
        // 主键、唯一、CHECK 等随建表执行；外键由独立迁移对象或原生 DDL 拆分器在数据后执行。
        String script = TypeMapper.buildCreateTableScript(
                sourceMappingType,
                ctx.targetMappingType == null ? ctx.request.target().getDbtype() : ctx.targetMappingType,
                objectName, columns, primaryKeyColumns, tableComment, warnings,
                globalTypes, "MYSQL".equalsIgnoreCase(targetTypeForDdl(ctx)),
                oracleTargetUsesQuotes(ctx), tableConstraints,
                ctx.request.source() == null ? null : ctx.request.source().getDbtype(),
                ctx.request.target() == null ? null : ctx.request.target().getDbtype(),
                preserveSourceTypes, excludedSourceTypes,
                columnTargetTypeOverrides);
        for (String warning : warnings) {
            log(ctx.listener, String.format(
                    I18n.t("migration.log.type_fallback", "%s type fallback: %s"), object.displayName(), warning));
        }
        return normalizeDdlForTarget(ctx, script);
    }

    /** 跨库序列按目标 SQLMODE/方言重建；源库类型与目标有效类型一致时保持原生 DDL。 */
    private String buildSequenceDdl(MigrationContext ctx, WorkerSession ws,
                                    DdlRepository ddl, String objectName) throws Exception {
        String sourceDdl = SqlModeDdlSupport.removeSetEnvironmentSqlMode(
                ddl.printSequence(ws.sourceConn, objectName));
        logDdlFile(new MigrationObjectRef(
                null, null, MigrationObjectRef.Kind.SEQUENCE, objectName), "SOURCE DDL", sourceDdl);
        String targetSemanticType = targetTypeForDdl(ctx);
        if (MigrationConnectInfo.canReplayNativeObjectDdl(
                ctx.request.source(), ctx.request.target(), targetSemanticType,
                ctx.sourceEffectiveType)) {
            return sourceDdl;
        }
        if (MigrationConnectInfo.isOracleCompatibilityMode(
                ctx.request.target(), targetSemanticType)) {
            return SequenceDdlConverter.convertForOracleCompatibility(
                    sourceDdl, objectName, ctx.request.targetSchema());
        }
        String targetDbType = ctx.request.target() == null
                || ctx.request.target().getDbtype() == null
                || ctx.request.target().getDbtype().isBlank()
                ? targetSemanticType : ctx.request.target().getDbtype();
        return SequenceDdlConverter.convert(
                sourceDdl, objectName, targetDbType, ctx.request.targetSchema(),
                oracleTargetUsesQuotes(ctx));
    }

    /**
     * 同构原生表 DDL 保留 PK/UNIQUE/CHECK；只把外键拆到数据装载后。
     */
    private String separateNativeForeignKeys(MigrationContext ctx,
                                             MigrationObjectRef object,
                                             String tableDdl) {
        String targetType = targetTypeForDdl(ctx);
        if (!ForeignKeyDdlSplitter.supportsSeparatedForeignKeys(targetType)) {
            return DdlNormalizer.removeConstraintNames(tableDdl);
        }
        ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(tableDdl);
        for (SqlParserUtil.Segment segment : SqlParserUtil.split(parts.postDataSql())) {
            String statement = segment.getText().trim();
            if (!SqlParserUtil.isExecutableStatement(statement)) {
                continue;
            }
            String targetStatement = DdlNormalizer.removeConstraintNames(statement);
            ctx.deferredConstraints.add(new DeferredTableDdl(
                    object, rewriteMigrationSchemaQualifiers(ctx, object, targetStatement)));
            String foreignKeyName = DdlTextSupport.extractForeignConstraintName(statement);
            if (!foreignKeyName.isBlank()) {
                ctx.deferredForeignKeyNames.add(DdlTextSupport.normalizeObjectName(foreignKeyName));
            }
        }
        return DdlNormalizer.removeConstraintNames(parts.preDataSql());
    }

    /**
     * 覆盖重建时的 DROP 语句。触发器走 {@link DatabasePlatform#dropTriggerSql}
     * （PostgreSQL 需要 ON &lt;table&gt;）、索引走 {@link DatabasePlatform#dropIndexSql}
     * （MySQL 需要 ON &lt;table&gt;）、外键走 ALTER TABLE ... DROP CONSTRAINT（MySQL 系 DROP FOREIGN KEY）
     * ——宿主表来自源端对象引用；统一去掉 IF EXISTS，DROP 失败由调用方忽略。
     */
    private String buildDropSql(MigrationContext ctx, MigrationObjectRef object) {
        if (object.kind() == MigrationObjectRef.Kind.TRIGGER) {
            String tableName = object.parent();
            if (tableName == null || tableName.isBlank()) {
                return null;
            }
            return DdlTextSupport.withoutDropIfExists(ctx.targetPlatform.dropTriggerSql(
                    ctx.request.target(),
                    targetDefaultName(ctx, object.name()),
                    targetDefaultName(ctx, tableName)));
        }
        if (object.kind() == MigrationObjectRef.Kind.INDEX) {
            String tableName = object.parent();
            if (tableName == null || tableName.isBlank()) {
                return null;
            }
            return DdlTextSupport.withoutDropIfExists(ctx.targetPlatform.dropIndexSql(
                    ctx.request.target(),
                    targetDefaultName(ctx, object.name()),
                    targetDefaultName(ctx, tableName)));
        }
        if (object.kind() == MigrationObjectRef.Kind.FOREIGN_KEY) {
            String tableName = object.parent();
            if (tableName == null || tableName.isBlank()) {
                return null;
            }
            // MySQL 系外键删除用 DROP FOREIGN KEY，其余按标准 DROP CONSTRAINT（跨族尽力而为）
            boolean mysqlFamily = ddlFamilyOf(ctx.resolver, ctx.request.target()) == DdlFamily.MYSQL;
            return DdlTextSupport.withoutDropIfExists("ALTER TABLE "
                    + targetDefaultName(ctx, tableName)
                    + (mysqlFamily ? " DROP FOREIGN KEY " : " DROP CONSTRAINT ") + object.name());
        }
        return DdlTextSupport.withoutDropIfExists(
                ctx.targetPlatform.dropObjectSql(
                        ctx.request.target(), dropObjectType(object.kind()),
                        targetDefaultName(ctx, object.name())));
    }

    /** Existing target objects use the target product's default case and quote style. */
    private static String targetDefaultName(MigrationContext ctx, String name) {
        if (ctx.request.target() == null || name == null || name.isBlank()) {
            return name;
        }
        return SqlIdentifierUtil.defaultTargetIdentifier(
                name, ctx.request.target().getDbtype(), targetTypeForDdl(ctx));
    }

    /**
     * 迁移 DDL 的模式限定处理：
     * 可在会话中切换 schema 的目标库直接去掉源库/源模式；
     * SQL Server 无会话级 schema 切换，把源模式替换为迁移选中的目标模式。
     */
    private String rewriteMigrationSchemaQualifiers(MigrationContext ctx,
                                                    MigrationObjectRef object,
                                                    String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        String sourceSchema = blankToNull(object.schema());
        if (sourceSchema == null) {
            try {
                DatabasePlatform sourcePlatform = ctx.resolver.requirePlatform(ctx.request.source());
                if (sourcePlatform.catalogModel() == DatabasePlatform.CatalogModel.SCHEMA) {
                    sourceSchema = blankToNull(object.catalog());
                }
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        }
        if (sourceSchema == null) {
            sourceSchema = DdlTextSupport.firstQualifier(object.name());
        }
        if (sourceSchema == null) {
            sourceSchema = DdlTextSupport.firstQualifier(object.parent());
        }

        String targetSchema = blankToNull(ctx.request.targetSchema());
        String targetDatabase = blankToNull(ctx.request.targetDatabase());
        boolean replaceTargetSchema = ctx.targetPlatform != null
                && ctx.targetPlatform.has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA)
                && targetSchema != null;
        String sourceSchemaCandidate = sourceSchema;

        String result = ddl;
        if (!replaceTargetSchema) {
            java.util.LinkedHashSet<String> owners = new java.util.LinkedHashSet<>();
            DdlTextSupport.addQualifier(owners, object.catalog());
            DdlTextSupport.addQualifier(owners, object.schema());
            DdlTextSupport.addQualifier(owners, DdlTextSupport.firstQualifier(object.name()));
            DdlTextSupport.addQualifier(owners, DdlTextSupport.firstQualifier(object.parent()));
            if (ctx.request.source() != null) {
                DdlTextSupport.addQualifier(owners, ctx.request.source().getUsername());
            }
            result = SqlModeDdlSupport.removeOwnerQualifiers(result, owners);
        }

        java.util.LinkedHashSet<String> strip = new java.util.LinkedHashSet<>();
        DdlTextSupport.addQualifier(strip, object.catalog());
        DdlTextSupport.addQualifier(strip, DdlTextSupport.firstQualifier(object.name()));
        DdlTextSupport.addQualifier(strip, DdlTextSupport.firstQualifier(object.parent()));
        DdlTextSupport.addQualifier(strip, targetDatabase);
        if (!replaceTargetSchema) {
            DdlTextSupport.addQualifier(strip, sourceSchema);
            DdlTextSupport.addQualifier(strip, targetSchema);
        } else {
            strip.removeIf(value -> value != null
                    && sourceSchemaCandidate != null
                    && value.equalsIgnoreCase(sourceSchemaCandidate));
        }

        for (String qualifier : strip.stream()
                .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                .toList()) {
            result = DdlTextSupport.rewriteQualifier(result, qualifier, null);
        }
        if (replaceTargetSchema && sourceSchemaCandidate != null
                && !sourceSchemaCandidate.equalsIgnoreCase(targetSchema)) {
            result = DdlTextSupport.rewriteQualifier(result, sourceSchemaCandidate, targetSchema);
        }
        return result;
    }

    /** kind → {@link DatabasePlatform#dropObjectSql} 的 objectType 字面值（与树删除菜单一致）。 */
    private static String dropObjectType(MigrationObjectRef.Kind kind) {
        return switch (kind) {
            case TABLE -> "table";
            case VIEW -> "view";
            case SEQUENCE -> "sequence";
            case SYNONYM -> "synonym";
            case TRIGGER -> "trigger";
            case FUNCTION -> "function";
            case PROCEDURE -> "procedure";
            case PACKAGE -> "package";
            case TYPE -> "type";
            case QUEUE -> "queue";
            case JOB -> "job";
            case INDEX, FOREIGN_KEY ->
                    throw new IllegalArgumentException("index/foreign key drop needs host table");
            case ALL -> throw new IllegalArgumentException("wildcard object has no drop type");
        };
    }

    /** 外键 DDL：按 ref.parent（宿主表）从源端 JDBC 元数据取定义，生成标准 ALTER TABLE ADD CONSTRAINT。 */
    private String buildForeignKeyDdl(MigrationContext ctx, WorkerSession ws, MigrationObjectRef object) throws Exception {
        String hostTable = object.parent();
        if (hostTable == null || hostTable.isBlank()) {
            throw new SQLException("foreign key " + object.name() + " has no host table (parent)");
        }
        for (ForeignKey fk : ctx.sourceMeta.getTableForeignKeys(ws.sourceConn, hostTable)) {
            if (fk.getName() != null && fk.getName().equalsIgnoreCase(object.name())) {
                return ForeignKeyDdlBuilder.buildAddForeignKeySql(
                        fk, targetTypeForDdl(ctx), oracleTargetUsesQuotes(ctx));
            }
        }
        throw new SQLException("foreign key " + object.name() + " not found on table " + hostTable);
    }

    /** 按目标 sqlmode/dbtype 生成 CREATE INDEX；源端索引元数据读取失败时回退原生 printIndex。 */
    private String buildIndexDdl(MigrationContext ctx, WorkerSession ws, MigrationObjectRef object) throws Exception {
        String dbName = object.schema() != null && !object.schema().isBlank()
                ? object.schema()
                : object.catalog();
        String targetType = targetTypeForDdl(ctx);
        String fallbackTableName = object.parent() == null || object.parent().isBlank()
                ? null : ctx.request.targetTableName(object.parent());
        try {
            Index index = ctx.sourceMeta.getIndex(ws.sourceConn, dbName, object.name());
            if (index != null && index.getName() != null) {
                if (IndexDdlConverter.isPrimary(index)) {
                    return "";
                }
                String indexName = indexNameForTarget(index.getName(), targetType);
                String tableName = index.getTableName() != null && !index.getTableName().isBlank()
                        ? index.getTableName()
                        : object.parent();
                String columns = index.getCols() != null && !index.getCols().isBlank()
                        ? index.getCols()
                        : (index.getIndexCols() == null ? "" : index.getIndexCols());
                if (tableName == null || tableName.isBlank() || columns.isBlank()) {
                    throw new SQLException("index " + object.name() + " has no table or columns");
                }

                tableName = ctx.request.targetTableName(tableName);
                return IndexDdlConverter.convert(
                        index, indexName, tableName, columns, targetType,
                        oracleTargetUsesQuotes(ctx));
            }
        } catch (Exception e) {
            log.debug("build index ddl failed for {}, fallback to native", object.name(), e);
        }
        String sourceDdl = ctx.resolver.ddl(ws.sourceSessionConnect)
                .printIndex(ws.sourceConn, object.name());
        sourceDdl = SqlModeDdlSupport.removeSetEnvironmentSqlMode(sourceDdl);
        return IndexDdlConverter.convertDdl(
                sourceDdl, object.name(), fallbackTableName, targetType);
    }

    private static String targetTypeForDdl(MigrationContext ctx) {
        return ctx.targetMappingType == null || ctx.targetMappingType.isBlank()
                ? ctx.request.target().getDbtype()
                : ctx.targetMappingType;
    }

    /** 迁移 SQL 解析器：目标有效 SQLMODE 优先，解析器不可用时回退实际目标库。 */
    static SqlParser resolveTargetParser(Connect target, String targetEffectiveType) {
        return resolveTargetParser(PlatformResolvers.get(), target, targetEffectiveType);
    }

    static SqlParser resolveTargetParser(com.dbboys.core.DatabasePlatformResolver resolver,
                                         Connect target, String targetEffectiveType) {
        return SqlParserSelector.resolve(resolver, target, targetEffectiveType);
    }

    private static boolean oracleTargetUsesQuotes(MigrationContext ctx) {
        return MigrationConnectInfo.usesOracleQuotedIdentifiers(
                ctx.request.target(), targetTypeForDdl(ctx));
    }

    /** GBase 8s / Informix SELECT/INSERT identifiers never use enclosure characters. */
    private static boolean usesUnquotedTargetIdentifiers(MigrationContext ctx) {
        String dbtype = ctx.request.target() == null ? null
                : ctx.request.target().getDbtype();
        return dbtype != null
                && ("GBASE 8S".equalsIgnoreCase(dbtype.trim())
                || "INFORMIX".equalsIgnoreCase(dbtype.trim()));
    }

    private static String normalizeDdlForTarget(MigrationContext ctx, String ddl) {
        return DdlNormalizer.normalizeForTarget(ddl,
                ctx.request.source() == null ? null : ctx.request.source().getDbtype(),
                ctx.request.target() == null ? null : ctx.request.target().getDbtype(),
                MigrationConnectInfo.isOracleCompatibilityMode(
                        ctx.request.target(), targetTypeForDdl(ctx)));
    }

    private static String indexNameForTarget(String indexName, String targetType) {
        if ("MYSQL".equalsIgnoreCase(targetType) && indexName != null) {
            int separator = indexName.lastIndexOf("$$");
            if (separator >= 0 && separator + 2 < indexName.length()) {
                return indexName.substring(separator + 2);
            }
        }
        return indexName;
    }

    /** 类型映射的源端类型：以当前列表里源连接的 sqlmode 为准，无 sqlmode 时为源库类型。 */
    private static String sourceMappingType(MigrationContext ctx) {
        return MigrationConnectInfo.sourceMappingType(ctx.request.source());
    }

    /**
     * GBase 8s 表自身的 SQLMODE 对应的类型映射源类型（Oracle→ORACLE、MySQL→MYSQL、GBase→GBASE 8S）。
     * 查询失败或未识别时回退连接级映射类型，并按表缓存供并发读线程复用。
     */
    private String resolveTableSourceMappingType(MigrationContext ctx, WorkerSession ws,
                                                 MigrationObjectRef object) {
        String fallback = sourceMappingType(ctx);
        String sourceDbType = ctx.request.source() == null ? null : ctx.request.source().getDbtype();
        if (sourceDbType == null || !"GBASE 8S".equalsIgnoreCase(sourceDbType.trim())) {
            return fallback;
        }
        String cacheKey = tableOwnerKey(object, object.name());
        String cached = ctx.tableSourceMappingTypes.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        String resolved = fallback;
        try {
            String tableSqlMode = ctx.sourceMeta.getTableSqlMode(ws.sourceConn, object.name());
            resolved = MigrationConnectInfo.resolveDbTypeFromSqlMode(tableSqlMode, fallback);
            if (resolved == null) {
                resolved = fallback;
            }
        } catch (Exception e) {
            log.debug("Read table sqlmode failed for {}, fallback to connection mapping type",
                    object.name(), e);
        }
        String previous = ctx.tableSourceMappingTypes.putIfAbsent(cacheKey, resolved);
        if (previous != null) {
            return previous;
        }
        if (shouldUseDefaultTableMapping(sourceDbType, resolved, fallback)) {
            logFile("Table " + object.displayName() + " sqlmode mapping type=" + resolved
                    + " differs from source connection mapping type=" + fallback
                    + "; use default table sqlmode mapping without user overrides");
        }
        return resolved;
    }

    static boolean shouldUseDefaultTableMapping(String sourceProductDbType,
                                                String tableMappingType,
                                                String connectionMappingType) {
        if (sourceProductDbType == null
                || !"GBASE 8S".equalsIgnoreCase(sourceProductDbType.trim())
                || tableMappingType == null || connectionMappingType == null) {
            return false;
        }
        return !tableMappingType.trim().equalsIgnoreCase(connectionMappingType.trim());
    }

    /** 源端语义转换基准：与类型映射同口径（当前列表里源连接的 sqlmode），不建迁移会话探测。 */
    private String resolveSourceEffectiveType(MigrationContext ctx, GroupKey group) {
        return MigrationConnectInfo.sourceMappingType(ctx.request.source());
    }

    /** 目标端类型映射基准：以当前列表里目标连接的 sqlmode 为准
     *  （mysql→MYSQL、oracle→ORACLE、gbase→GBASE 8S；openGauss 兼容模式显示为具体兼容库，
     *  oracle→ORACLE、mysql→MYSQL、postgres/teradata 回退 OPENGAUSS），无 sqlmode 时用连接的数据库类型。 */
    private static String resolveTargetMappingType(Connect targetSessionConnect, Connection targetConn) {
        return MigrationConnectInfo.resolveTargetMappingType(
                targetSessionConnect, targetConn);
    }

    /** 迁移任务保存的目标 SQLMODE；未保存时返回 null，由旧任务探测兜底。 */
    private static String resolveSavedTargetMappingType(Connect target) {
        if (target == null || target.getSqlmode() == null || target.getSqlmode().isBlank()) {
            return null;
        }
        return MigrationConnectInfo.resolveTargetMappingTypeFromModes(
                target.getSqlmode(), null, target.getDbtype());
    }

    /** kind 的本地化展示名（properties 缺失时回退英文）。 */
    private static String kindLabel(MigrationObjectRef.Kind kind) {
        return switch (kind) {
            case TABLE -> I18n.t("migration.kind.table", "table");
            case VIEW -> I18n.t("migration.kind.view", "view");
            case SEQUENCE -> I18n.t("migration.kind.sequence", "sequence");
            case SYNONYM -> I18n.t("migration.kind.synonym", "synonym");
            case TRIGGER -> I18n.t("migration.kind.trigger", "trigger");
            case FUNCTION -> I18n.t("migration.kind.function", "function");
            case PROCEDURE -> I18n.t("migration.kind.procedure", "procedure");
            case PACKAGE -> I18n.t("migration.kind.package", "package");
            case TYPE -> I18n.t("migration.kind.type", "type");
            case INDEX -> I18n.t("migration.kind.index", "index");
            case FOREIGN_KEY -> I18n.t("migration.kind.foreign_key", "foreign key");
            case QUEUE -> I18n.t("migration.kind.queue", "queue");
            case JOB -> I18n.t("migration.kind.job", "job");
            case ALL -> I18n.t("migration.kind.all", "all");
        };
    }

    /** DDL 方言族：同族之间原生 DDL 可直接在目标端回放。 */
    private enum DdlFamily { ORACLE, POSTGRESQL, INFORMIX, MYSQL, SQLITE, GENERAL_JDBC, UNKNOWN }

    private static DdlFamily ddlFamilyOf(DatabasePlatformResolver resolver, Connect connect) {
        try {
            return ddlFamilyOf(resolver.ddl(connect));
        } catch (Exception e) {
            log.debug("resolve ddl repository failed", e);
            return DdlFamily.UNKNOWN;
        }
    }

    /**
     * 沿 DdlRepository 实例的类继承链匹配已知族基类/类名。
     * oracle/dameng 继承 OracleFamilyDdlRepository → ORACLE；
     * postgresql 继承 PostgreSqlFamilyDdlRepository → POSTGRESQL；
     * informix/gbase8s 的 DDL 仓库是并列 final 类（无公共基类），按类名归入 INFORMIX；
     * mysql/sqlite/general-jdbc 各自成族。
     */
    private static DdlFamily ddlFamilyOf(DdlRepository ddl) {
        if (ddl == null) {
            return DdlFamily.UNKNOWN;
        }
        for (Class<?> type = ddl.getClass(); type != null; type = type.getSuperclass()) {
            switch (type.getSimpleName()) {
                case "OracleFamilyDdlRepository", "OracleDdlRepository", "DamengDdlRepository" -> {
                    return DdlFamily.ORACLE;
                }
                case "PostgreSqlFamilyDdlRepository", "PostgresqlDdlRepository" -> {
                    return DdlFamily.POSTGRESQL;
                }
                case "InformixDdlRepository", "Gbase8sDdlRepository" -> {
                    return DdlFamily.INFORMIX;
                }
                case "MysqlDdlRepository" -> {
                    return DdlFamily.MYSQL;
                }
                case "SqliteDdlRepository" -> {
                    return DdlFamily.SQLITE;
                }
                case "GeneralJdbcDdlRepository" -> {
                    return DdlFamily.GENERAL_JDBC;
                }
                default -> {
                    // 沿继承链继续向上匹配
                }
            }
        }
        return DdlFamily.UNKNOWN;
    }

    /** 用目标平台 parser 切分 DDL 脚本文本并逐条 execute（参照 DatabaseService.importSqlScriptSync）。 */
    private void executeScript(MigrationContext ctx, WorkerSession ws, String scriptText) throws Exception {
        scriptText = SqlModeDdlSupport.removeSetEnvironmentSqlMode(scriptText);
        if (scriptText == null || scriptText.isBlank()) {
            throw new SQLException("empty DDL script");
        }
        SqlParser parser = ctx.targetParser;
        Sql currentSql = new Sql();
        for (SqlParserUtil.Segment segment : SqlParserUtil.split(scriptText)) {
            String remainingChunk = segment.getText();
            while (remainingChunk != null && !remainingChunk.isBlank()) {
                checkCancelled(ctx.backSqlTask);
                currentSql = parser.modifySql(currentSql, remainingChunk);
                if (!currentSql.getSqlEnd()) {
                    break;
                }
                String statement = currentSql.getSqlstr();
                if (SqlParserUtil.isExecutableStatement(statement)) {
                    executeTargetStatement(ctx, ws, statement.trim());
                }
                remainingChunk = currentSql.getSqlRemainder();
                currentSql = new Sql();
            }
        }
        if (SqlParserUtil.isExecutableStatement(currentSql.getSqlstr())) {
            checkCancelled(ctx.backSqlTask);
            executeTargetStatement(ctx, ws, currentSql.getSqlstr().trim());
        }
    }

    // ==================================================================
    // 数据复制
    // ==================================================================

    /**
     * 建单表数据管道：取列元数据（剔排除列）、算 SELECT/INSERT、统计源表行数并发初始进度。
     * 失败（元数据取不到等）抛给对象级 catch 记 FAILED，此时尚无批次入队。
     */
    private TablePipe preparePipe(MigrationContext ctx, WorkerSession ws, MigrationObjectRef table,
                                  int index) throws Exception {
        long prepareStartedNanos = System.nanoTime();
        String tableName = table.name();
        long columnsStartedNanos = System.nanoTime();
        ArrayList<ColumnsInfo> columns = ctx.sourceMeta.getColumns(ws.sourceConn, tableName);
        long columnsMillis = elapsedMillis(columnsStartedNanos);
        if (columns == null || columns.isEmpty()) {
            logFile("DATA PREP no columns: table=" + table.displayName()
                    + ", columnsMs=" + columnsMillis
                    + ", totalMs=" + elapsedMillis(prepareStartedNanos));
            return null;
        }
        // 自定义数据映射：剔除排除列（绑值数组同步缩小）
        int sourceColumnCount = columns.size();
        columns.removeIf(column -> column.getGenerationExpression() != null
                && !column.getGenerationExpression().isBlank());
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("all columns are generated");
        }
        // All readable source columns are selected: use SELECT * instead of
        // rebuilding the complete field list. If generated columns were
        // removed, an explicit list is required to keep rows aligned with INSERT.
        boolean selectAllSourceColumns = columns.size() == sourceColumnCount;
        int columnCount = columns.size();
        TypeMapper.GenericType[] types = new TypeMapper.GenericType[columnCount];
        // 字段类型转换以源端 sqlmode 有效类型为准
        String sourceType = sourceMappingType(ctx);
        String sourceTableName = quoteSourceTable(ctx.request.source(), sourceType, tableName);
        String targetType = targetTypeForDdl(ctx);
        boolean mysqlQuoteTarget = "MYSQL".equalsIgnoreCase(targetType);
        boolean oracleQuoteTarget = oracleTargetUsesQuotes(ctx);
        boolean unquotedTarget = usesUnquotedTargetIdentifiers(ctx);
        String insertTableName = unquotedTarget
                ? ctx.request.targetTableName(tableName)
                : TypeMapper.targetIdentifier(
                        ctx.request.targetTableName(tableName), targetType,
                        mysqlQuoteTarget, oracleQuoteTarget);
        StringBuilder sourceColumnList = new StringBuilder();
        StringBuilder insertColumnList = new StringBuilder();
        StringBuilder placeholders = new StringBuilder();
        for (int i = 0; i < columnCount; i++) {
            ColumnsInfo column = columns.get(i);
            types[i] = TypeMapper.normalize(sourceType, column);
            if (i > 0) {
                sourceColumnList.append(", ");
                insertColumnList.append(", ");
                placeholders.append(", ");
            }
            sourceColumnList.append(quoteSourceIdentifier(
                    ctx.request.source(), sourceType, column.getColName()));
            insertColumnList.append(unquotedTarget
                    ? column.getColName()
                    : TypeMapper.targetIdentifier(
                            column.getColName(), targetType,
                            mysqlQuoteTarget, oracleQuoteTarget));
            placeholders.append('?');
        }
        String selectSql = "SELECT "
                + (selectAllSourceColumns ? "*" : sourceColumnList.toString())
                + " FROM " + sourceTableName;
        // 自定义 WHERE 条件过滤（仅数据复制；用户可带或不带 WHERE 关键字）
        String whereSql = "";
        String whereClause = table.where();
        if (whereClause != null && !whereClause.isBlank()) {
            String clause = whereClause.trim();
            whereSql = clause.regionMatches(true, 0, "where", 0, 5)
                    ? " " + clause
                    : " WHERE " + clause;
            selectSql += whereSql;
        }
        String insertSql = "INSERT INTO " + insertTableName
                + " (" + insertColumnList + ") VALUES (" + placeholders + ")";

        // 源表行数（含 WHERE 过滤）：供明细 tab"行数"列展示；统计失败按未知 -1，不影响迁移
        long totalRows = -1;
        long countStartedNanos = System.nanoTime();
        try {
            totalRows = querySourceRowCount(ws.sourceConn, sourceTableName, whereSql);
        } catch (Exception e) {
            log.trace("count source rows failed for {}", tableName, e);
        }
        long countMillis = elapsedMillis(countStartedNanos);
        TablePipe pipe = new TablePipe(table, index, selectSql, insertSql, types, totalRows);
        if (isPipeMaskSelected(ctx, pipe)) {
            List<String> pkNames = new ArrayList<>();
            for (ColumnsInfo c : columns) if (c != null && c.isIsPK() && c.getColName() != null) pkNames.add(c.getColName());
            if (!pkNames.isEmpty()) {
                String warn = "MASK PK warning table=" + table.displayName()
                        + " primary-key columns masked: " + String.join(", ", pkNames)
                        + "; NAME/PARTIAL rules may cause unique-key conflicts (prefer consistent random numbers)";
                logFile(warn);
                if (ctx.listener != null) ctx.listener.onLog(warn);
            }
        }
        emitDataProgress(ctx, table, totalRows, 0);
        logFile("DATA PREP done: table=" + table.displayName()
                + ", columns=" + columnCount
                + ", totalRows=" + totalRows
                + ", columnsMs=" + columnsMillis
                + ", countMs=" + countMillis
                + ", totalMs=" + elapsedMillis(prepareStartedNanos));
        return pipe;
    }

    /**
     * 读线程流式拉数：每 {@code commitBatchSize} 行物化为一批投入有界队列
     * （先 pending 计数再入队——写线程的完成判定依赖该计数，顺序不能反）。
     * 出错归 SELECT：抛 {@link SqlFailedException}（携带 selectSql）。
     */
    private void streamProduce(MigrationContext ctx, WorkerSession ws, TablePipe pipe,
                               List<BlockingQueue<RowBatch>> dataQueues,
                               List<Integer> writerLanes,
                               AtomicReference<Exception> workerFatal) throws Exception {
        int batchSize = effectiveBatchSizeFor(ctx.request.commitBatchSize(), pipe.types);
        long readStartedNanos = System.nanoTime();
        boolean maskEnabled = isPipeMaskSelected(ctx, pipe);
        long rowsRead = 0;
        int batchCount = 0;
        long enqueueWaitNanos = 0;
        try (PreparedStatement selectStmt = ws.sourceConn.prepareStatement(
                pipe.selectSql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            try {
                selectStmt.setFetchSize(batchSize);
            } catch (Exception e) {
                log.trace("setFetchSize not supported", e);
            }
            ctx.sessions.track(selectStmt);
            ctx.backSqlTask.setStmt(selectStmt);
            try (ResultSet rs = selectStmt.executeQuery()) {
                DataMasker.PreparedMask[] preparedMasks = null;
                List<Object[]> initialBuffer = new ArrayList<>();
                if (maskEnabled) {
                    ResultSetMetaData meta = rs.getMetaData();
                    if (com.dbboys.service.export.DefaultMaskConfigBuilder.needsSampling(meta)) {
                        int maxRows = com.dbboys.service.export.DefaultMaskConfigBuilder.MAX_SAMPLE_ROWS;
                        while (initialBuffer.size() < maxRows) {
                            checkCancelled(ctx.backSqlTask);
                            if (pipe.failure != null) return;
                            if (!rs.next()) break;
                            initialBuffer.add(readRowValues(rs, pipe.types));
                        }
                    }
                    DataMaskConfig maskConfig = com.dbboys.service.export.DefaultMaskConfigBuilder.fromSamples(
                            meta, com.dbboys.service.export.DefaultMaskConfigBuilder
                                    .collectSamplesFromRows(meta, initialBuffer));
                    preparedMasks = compileMaskSpecs(meta, pipe.types.length, maskConfig);
                    String maskLog = "MASK table=" + pipe.table.displayName()
                            + ", activeRules=" + (maskConfig == null ? 0 : maskConfig.asMap().size())
                            + ", rules=" + com.dbboys.service.export.DefaultMaskConfigBuilder
                                    .activeRulesSummary(maskConfig);
                    logFile(maskLog);
                    if (ctx.listener != null) ctx.listener.onLog(maskLog);
                }
                List<Object[]> rows = new ArrayList<>(Math.min(batchSize, 1024));
                long batchBytes = 0L;
                int bufferIndex = 0;
                while (true) {
                    Object[] row;
                    if (bufferIndex < initialBuffer.size()) {
                        row = initialBuffer.get(bufferIndex++);
                    } else {
                        checkCancelled(ctx.backSqlTask);
                        if (pipe.failure != null) return;
                        if (!rs.next()) break;
                        row = readRowValues(rs, pipe.types);
                    }
                    if (preparedMasks != null) applyPreparedMasks(row, pipe.types, preparedMasks);
                    batchBytes += estimateRowBytes(row);
                    rows.add(row);
                    rowsRead++;
                    if (rows.size() >= batchSize || batchBytes >= MAX_BATCH_BYTES) {
                        pipe.pending.incrementAndGet();
                        long enqueueStartedNanos = System.nanoTime();
                        enqueueForTable(ctx, dataQueues, writerLanes, pipe, rows, batchBytes, workerFatal);
                        enqueueWaitNanos += System.nanoTime() - enqueueStartedNanos;
                        batchCount++;
                        rows = new ArrayList<>(Math.min(batchSize, 1024));
                        batchBytes = 0L;
                    }
                }
                if (!rows.isEmpty()) {
                    pipe.pending.incrementAndGet();
                    long enqueueStartedNanos = System.nanoTime();
                    enqueueForTable(ctx, dataQueues, writerLanes, pipe, rows, batchBytes, workerFatal);
                    enqueueWaitNanos += System.nanoTime() - enqueueStartedNanos;
                    batchCount++;
                }
            } finally {
                ctx.sessions.untrack(selectStmt);
                ctx.backSqlTask.setStmt(null);
            }
        } catch (SQLException e) {
            throw new SqlFailedException(pipe.selectSql, e, FailureSide.SOURCE);
        } finally {
            long readMillis = elapsedMillis(readStartedNanos);
            long enqueueWaitMillis = enqueueWaitNanos;
            long rowsPerSecond = readMillis <= 0 ? rowsRead : rowsRead * 1000L / readMillis;
            logFile("DATA READ done: table=" + pipe.table.displayName()
                    + ", rows=" + rowsRead
                    + ", batches=" + batchCount
                    + ", readMs=" + readMillis
                    + ", enqueueWaitMs=" + enqueueWaitMillis
                    + ", rowsPerSec=" + rowsPerSecond);
        }
    }

    private static boolean isPipeMaskSelected(MigrationContext ctx, TablePipe pipe) {
        return ctx.request.migrateData() && pipe.table != null
                && !ctx.request.maskTables().isEmpty()
                && isMaskTableSelected(ctx.request.maskTables(), pipe.table);
    }

    private static boolean isMaskTableSelected(java.util.Set<String> maskTables, MigrationObjectRef table) {
        if (maskTables == null || maskTables.isEmpty() || table == null) return false;
        String bare = unqualifyTableName(table.name());
        String disp = table.displayName();
        String bareDisp = unqualifyTableName(disp);
        for (String entry : maskTables) {
            if (entry == null || entry.isBlank()) continue;
            String entryBare = unqualifyTableName(entry);
            if (entry.equalsIgnoreCase(table.name()) || entry.equalsIgnoreCase(disp)
                    || (entryBare != null && (entryBare.equals(bare) || entryBare.equals(bareDisp)))) {
                return true;
            }
        }
        return false;
    }

    private static String unqualifyTableName(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int dot = s.lastIndexOf('.');
        if (dot >= 0) s = s.substring(dot + 1).trim();
        return s.replace("`", "").replace(Character.toString((char) 34), "").replace("[", "").replace("]", "").trim();
    }

    private static Object[] readRowValues(ResultSet rs, TypeMapper.GenericType[] types) throws SQLException {
        Object[] row = new Object[types.length];
        for (int i = 0; i < row.length; i++) row[i] = readValue(rs, i + 1, types[i]);
        return row;
    }

    private static DataMasker.PreparedMask[] compileMaskSpecs(ResultSetMetaData meta, int expectedColumns,
                                                               DataMaskConfig config) throws SQLException {
        if (config == null || !config.hasActiveRules() || meta == null) return null;
        int count = Math.min(expectedColumns, meta.getColumnCount());
        DataMasker.PreparedMask[] compiled = new DataMasker.PreparedMask[count];
        boolean any = false;
        for (int i = 0; i < count; i++) {
            DataMaskSpec spec = DataMasker.activeSpecAt(config, meta, i + 1);
            if (spec != null) {
                compiled[i] = DataMasker.compile(spec);
                any = true;
            }
        }
        return any ? compiled : null;
    }

    private static void applyPreparedMasks(Object[] row, TypeMapper.GenericType[] types,
                                           DataMasker.PreparedMask[] masks) {
        for (int i = 0; i < row.length && i < masks.length; i++) {
            DataMasker.PreparedMask pm = masks[i];
            if (pm == null) continue;
            row[i] = applyPreparedToValue(row[i], types[i], pm);
        }
    }

    private static Object applyPreparedToValue(Object raw, TypeMapper.GenericType type,
                                               DataMasker.PreparedMask pm) {
        if (pm.rule() == DataMaskRule.NULL) return null;
        if (raw == null) return null;
        Object masked = pm.apply(String.valueOf(raw));
        if (masked == null) return null;
        switch (type == null ? TypeMapper.GenericType.OTHER : type) {
            case TINYINT, SMALLINT, INTEGER, BIGINT, DECIMAL -> {
                if (masked instanceof java.math.BigDecimal bd) return bd;
                try { return new java.math.BigDecimal(masked.toString()); }
                catch (NumberFormatException e) { return masked.toString(); }
            }
            case FLOAT, DOUBLE -> {
                if (masked instanceof Double || masked instanceof Float) return masked;
                try { return Double.parseDouble(masked.toString()); }
                catch (NumberFormatException e) { return masked.toString(); }
            }
            case DATE -> {
                String s = masked.toString();
                try { return java.sql.Date.valueOf(s.length() >= 10 ? s.substring(0, 10) : s); }
                catch (IllegalArgumentException e) { return s; }
            }
            case TIME, DATETIME, TIMESTAMP -> {
                String s = masked.toString();
                try { return java.sql.Timestamp.valueOf(s.length() <= 10 ? s + " 00:00:00" : s); }
                catch (IllegalArgumentException e) { return s; }
            }
            default -> { return masked.toString(); }
        }
    }

    /** 有界队列反压入队：写线程全灭（workerFatal）或任务取消时退出等待，避免死锁。 */
    static int effectiveBatchSizeFor(int commitBatchSize, TypeMapper.GenericType[] types) {
        int batchSize = Math.max(1, commitBatchSize);
        if (types != null) {
            for (TypeMapper.GenericType type : types) {
                if (type == TypeMapper.GenericType.BLOB || type == TypeMapper.GenericType.CLOB) {
                    return Math.min(batchSize, LOB_BATCH_SIZE_ROWS);
                }
            }
        }
        return batchSize;
    }

    static long estimateRowBytes(Object[] row) {
        if (row == null) {
            return 0L;
        }
        long bytes = 16L + (long) row.length * 8L;
        for (Object value : row) {
            if (value == null) {
                bytes += 8L;
            } else if (value instanceof byte[] b) {
                bytes += b.length + 16L;
            } else if (value instanceof String s) {
                bytes += (long) s.length() * 2L + 24L;
            } else if (value instanceof java.math.BigDecimal) {
                bytes += 64L;
            } else {
                bytes += 32L;
            }
        }
        return bytes;
    }

    private static void enqueueForTable(MigrationContext ctx,
                                        List<BlockingQueue<RowBatch>> dataQueues,
                                        List<Integer> writerLanes,
                                        TablePipe pipe,
                                        List<Object[]> rows,
                                        long approxBytes,
                                        AtomicReference<Exception> workerFatal)
            throws InterruptedException {
        int lane = writerLanes == null || writerLanes.isEmpty()
                ? writerLaneForTable(pipe.index, dataQueues.size())
                : writerLanes.get(Math.floorMod(
                        pipe.nextWriterLane.getAndIncrement(), writerLanes.size()));
        long rawPermits = Math.max(1L, (approxBytes + 1023L) / 1024L);
        int permits = (int) Math.min((long) BYTE_BUDGET_PERMITS, rawPermits);
        enqueue(ctx, dataQueues.get(lane), new RowBatch(pipe, rows, permits), workerFatal);
    }

    private static void enqueue(MigrationContext ctx, BlockingQueue<RowBatch> dataQueue, RowBatch batch,
                                AtomicReference<Exception> workerFatal) throws InterruptedException {
        boolean acquired = false;
        try {
            ctx.byteBudget.acquire(batch.bytePermits);
            acquired = true;
            while (!dataQueue.offer(batch, 100, TimeUnit.MILLISECONDS)) {
                checkCancelled(ctx.backSqlTask);
                if (workerFatal.get() != null) {
                    throw new CancellationException("migration writers are gone");
                }
            }
            acquired = false;
        } finally {
            if (acquired) {
                ctx.byteBudget.release(batch.bytePermits);
            }
        }
    }

    /** 按 TypeMapper.normalize 的 GenericType 从 ResultSet 物化一列值；SQL NULL → null。 */
    private static Object readValue(ResultSet rs, int index, TypeMapper.GenericType type) throws SQLException {
        switch (type == null ? TypeMapper.GenericType.OTHER : type) {
            case TINYINT, SMALLINT, INTEGER, BIGINT, DECIMAL -> {
                java.math.BigDecimal value = rs.getBigDecimal(index);
                return rs.wasNull() ? null : value;
            }
            case FLOAT, DOUBLE -> {
                double value = rs.getDouble(index);
                return rs.wasNull() ? null : value;
            }
            case BINARY, BLOB -> {
                byte[] value = rs.getBytes(index);
                return rs.wasNull() ? null : value;
            }
            case DATE, TIME, DATETIME, TIMESTAMP -> {
                Timestamp value = rs.getTimestamp(index);
                return rs.wasNull() ? null : value;
            }
            default -> {
                String value = rs.getString(index);
                return rs.wasNull() ? null : value;
            }
        }
    }

    /** 绑定物化值：null 按列类型族绑定具体 JDBC 类型（Oracle 拒绝 setNull(Types.OTHER)，报 ORA-17004），
     *  其余按运行时类型绑定（与 readValue 的物化类型一一对应）。 */
    private static void bindObject(PreparedStatement ps, int index, Object value,
                                   TypeMapper.GenericType type, boolean rawHex) throws SQLException {
        if (value == null) {
            ps.setNull(index, sqlTypeForNull(type));
        } else if (value instanceof java.math.BigDecimal decimal) {
            ps.setBigDecimal(index, decimal);
        } else if (value instanceof Double doubleValue) {
            ps.setDouble(index, doubleValue);
        } else if (value instanceof byte[] bytes) {
            if (rawHex) {
                ps.setString(index, toHex(bytes));
            } else {
                ps.setBytes(index, bytes);
            }
        } else if (value instanceof Timestamp timestamp) {
            ps.setTimestamp(index, timestamp);
        } else {
            ps.setString(index, String.valueOf(value));
        }
    }

    private static boolean[] rawParameterTypes(PreparedStatement ps, int count) {
        boolean[] result = new boolean[count];
        try {
            ParameterMetaData meta = ps.getParameterMetaData();
            for (int i = 0; i < count; i++) {
                result[i] = isRawParameterType(meta.getParameterTypeName(i + 1));
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // Drivers without parameter metadata keep the normal setBytes binding.
        }
        return result;
    }

    static boolean isRawParameterType(String typeName) {
        return JdbcRawValueSupport.isRawTypeName(typeName);
    }

    static String toHex(byte[] bytes) {
        return JdbcRawValueSupport.toHex(bytes);
    }

    /** null 绑定时使用的 JDBC 类型：按列类型族给出具体类型（Oracle 不接受 Types.OTHER）。 */
    private static int sqlTypeForNull(TypeMapper.GenericType type) {
        if (type == null) {
            return Types.VARCHAR;
        }
        return switch (type) {
            case TINYINT, SMALLINT, INTEGER -> Types.INTEGER;
            case BIGINT -> Types.BIGINT;
            case DECIMAL -> Types.DECIMAL;
            case FLOAT, DOUBLE -> Types.DOUBLE;
            case DATE -> Types.DATE;
            case TIME -> Types.TIME;
            case DATETIME, TIMESTAMP -> Types.TIMESTAMP;
            case BINARY -> Types.VARBINARY;
            case BLOB -> Types.BLOB;
            case CLOB -> Types.CLOB;
            case BOOLEAN -> Types.BOOLEAN;
            default -> Types.VARCHAR; // CHAR/VARCHAR/TEXT/JSON/OTHER
        };
    }

    // ==================================================================
    // 会话构建
    // ==================================================================

    /** 源端会话：DATABASE→库、SCHEMA→模式走方言 setSessionCatalog；DATABASE_SCHEMA→catalog=库 + sessionCatalog=模式。 */
    private Connect buildSourceSessionConnect(Connect source, GroupKey group, DatabasePlatformResolver resolver) {
        Connect sessionConnect = new Connect(source);
        DatabasePlatform platform = resolver.requirePlatform(sessionConnect);
        if (group.schemaName() != null && !group.schemaName().isBlank()) {
            sessionConnect.setCatalog(group.catalogName());
            sessionConnect.setSessionCatalog(group.schemaName());
        } else if (group.catalogName() != null && !group.catalogName().isBlank()) {
            platform.connection().setSessionCatalog(sessionConnect, group.catalogName());
        }
        return sessionConnect;
    }

    /** 目标端会话：DATABASE→sessionCatalog=targetDatabase；SCHEMA→targetSchema；DATABASE_SCHEMA→两者。 */
    private Connect buildTargetSessionConnect(MigrationRequest request, DatabasePlatformResolver resolver) {
        Connect sessionConnect = new Connect(request.target());
        sessionConnect.setSqlmode(request.target() == null ? "" : request.target().getSqlmode());
        DatabasePlatform platform = resolver.requirePlatform(sessionConnect);
        String targetDatabase = blankToNull(request.targetDatabase());
        String targetSchema = blankToNull(request.targetSchema());
        switch (platform.catalogModel()) {
            case DATABASE -> {
                if (targetDatabase != null) {
                    platform.connection().setSessionCatalog(sessionConnect, targetDatabase);
                }
            }
            case SCHEMA -> {
                if (targetSchema != null) {
                    platform.connection().setSessionCatalog(sessionConnect, targetSchema);
                }
            }
            case DATABASE_SCHEMA -> {
                if (targetDatabase != null) {
                    sessionConnect.setCatalog(targetDatabase);
                }
                if (targetSchema != null) {
                    sessionConnect.setSessionCatalog(targetSchema);
                }
            }
        }
        return sessionConnect;
    }

    // ==================================================================
    // 小工具
    // ==================================================================

    private record GroupKey(String catalogName, String schemaName) {}

    private static Map<GroupKey, List<MigrationObjectRef>> groupObjects(List<MigrationObjectRef> objects) {
        Map<GroupKey, List<MigrationObjectRef>> groups = new LinkedHashMap<>();
        if (objects == null) {
            return groups;
        }
        for (MigrationObjectRef object : objects) {
            if (object == null) {
                continue;
            }
            groups.computeIfAbsent(new GroupKey(object.catalog(), object.schema()), k -> new ArrayList<>())
                    .add(object);
        }
        return groups;
    }

    private void executeTargetStatement(MigrationContext ctx, WorkerSession ws, String sql) throws SQLException {
        String execSql = sql;
        String upper = execSql.stripLeading().toUpperCase(Locale.ROOT);
        boolean preserveGbaseMysqlTriggerTerminator =
                isGbaseMysqlTrigger(ctx, upper);
        boolean oracleTarget = ctx.request.target() != null
                && "ORACLE".equalsIgnoreCase(ctx.request.target().getDbtype());
        boolean gbaseTarget = ctx.request.target() != null
                && "GBASE 8S".equalsIgnoreCase(ctx.request.target().getDbtype());
        if (preserveGbaseMysqlTriggerTerminator) {
            execSql = execSql.stripTrailing();
            if (!execSql.endsWith(";")) {
                execSql += ";";
            }
            log.info("GBase MySQL trigger execution SQL:\n{}", execSql);
        } else if ((oracleTarget || gbaseTarget) && isOraclePlSqlBlockDdl(upper)) {
            execSql = normalizePlSqlBlockTerminator(execSql);
        } else if (!(upper.startsWith("BEGIN") || upper.startsWith("DECLARE")
                || SqlParserUtil.endsWithPlSqlEndSemicolon(execSql)) && execSql.endsWith(";")) {
            execSql = execSql.substring(0, execSql.length() - 1).trim();
        }
        try (Statement stmt = ws.targetConn.createStatement()) {
            ctx.sessions.track(stmt);
            ctx.backSqlTask.setStmt(stmt);
            try {
                stmt.execute(execSql);
            } catch (SQLException e) {
                throw new SqlFailedException(execSql, e, FailureSide.TARGET);
            } finally {
                ctx.sessions.untrack(stmt);
                ctx.backSqlTask.setStmt(null);
            }
        }
    }

    private static final java.util.regex.Pattern ORACLE_PLSQL_BLOCK_DDL = java.util.regex.Pattern.compile(
            "(?i)^CREATE\\s+(OR\\s+REPLACE\\s+)?((EDITIONABLE|EDITIONING|NONEDITIONABLE)\\s+)*"
                    + "(FUNCTION|PROCEDURE|TRIGGER|PACKAGE|TYPE)\\b");

    private static boolean isOraclePlSqlBlockDdl(String upperSql) {
        return upperSql != null && ORACLE_PLSQL_BLOCK_DDL.matcher(upperSql).find();
    }

    /** Oracle PL/SQL 命名块末尾必须保留 END;（否则只存为 INVALID 而不向 JDBC 抛错）。 */
    static String normalizePlSqlBlockTerminator(String sql) {
        return SqlParserUtil.ensurePlSqlEndTerminator(sql);
    }

    /**
     * GBase 8s MySQL 兼容模式通过 JDBC 创建触发器时，触发器体必须以 END; 结束。
     * 若沿用普通 DDL 的尾分号清理逻辑，GBase 会把最终 END 字符处理成 EN。
     */
    private static boolean isGbaseMysqlTrigger(MigrationContext ctx, String upperSql) {
        if (ctx == null || upperSql == null
                || ctx.request.target() == null
                || !"GBASE 8S".equalsIgnoreCase(ctx.request.target().getDbtype())
                || !"MYSQL".equalsIgnoreCase(ctx.targetMappingType)) {
            return false;
        }
        return java.util.regex.Pattern.compile(
                        "(?is)^\\s*create\\s+(?:or\\s+replace\\s+)?trigger\\b")
                .matcher(upperSql)
                .find();
    }

    private void commitTarget(MigrationContext ctx, WorkerSession ws) throws SQLException {
        if (ws.targetTransactional) {
            ws.targetConn.commit();
        }
    }

    private void rollbackTargetQuietly(MigrationContext ctx, WorkerSession ws) {
        if (ws.targetTransactional && ws.targetConn != null) {
            try {
                ws.targetConn.rollback();
            } catch (Exception e) {
                log.trace("rollback failed", e);
            }
        }
    }

    /** Informix 无日志库等不支持事务：setAutoCommit(false) 失败则保持自动提交并跳过 commit。 */
    private static boolean tryDisableAutoCommit(Connection conn) {
        try {
            if (conn.getAutoCommit()) {
                conn.setAutoCommit(false);
            }
            return true;
        } catch (SQLException e) {
            log.debug("target connection does not support transactions, running with auto-commit", e);
            return false;
        }
    }

    private static void checkCancelled(BackgroundSqlTask backSqlTask) {
        if (backSqlTask.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("table migration cancelled");
        }
    }

    private static boolean isGeneralJdbc(Connect connect) {
        return connect != null
                && connect.getDbtype() != null
                && GENERAL_JDBC.equalsIgnoreCase(connect.getDbtype().trim());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static Connection openTargetConnection(Connect connect) {
        logFile("Opening TARGET connection: " + connectionDescription(connect));
        try {
            Connection conn = MigrationConnections.create(connect);
            if (conn == null) {
                throw new SQLException("cannot open target connection");
            }
            logFile("TARGET connection opened, url=" + safeConnectionUrl(conn));
            return conn;
        } catch (Exception e) {
            throw new MigrationConnectionException("目标端", e);
        }
    }

    private static Connection openSourceConnection(Connect connect) {
        logFile("Opening SOURCE connection: " + connectionDescription(connect));
        try {
            Connection conn = MigrationConnections.createSource(connect);
            if (conn == null) {
                throw new SQLException("cannot open source connection");
            }
            logFile("SOURCE connection opened, url=" + safeConnectionUrl(conn));
            return conn;
        } catch (Exception e) {
            throw new MigrationConnectionException("源端", e);
        }
    }

    /** 迁移对象清单展开使用轻量源连接；GBase 8s 不执行 sessionInit。 */
    static Connection openSessionInitSourceConnection(Connect connect) {
        try {
            Connection conn = MigrationConnections.createSource(connect);
            if (conn == null) {
                throw new SQLException("cannot open source connection");
            }
            return conn;
        } catch (Exception e) {
            throw new MigrationConnectionException("源端", e);
        }
    }

    /** 是否为源端/目标端 JDBC 连接建立失败。 */
    static boolean isConnectionFailure(Throwable error) {
        return findConnectionFailure(error) != null;
    }

    private static MigrationConnectionException findConnectionFailure(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof MigrationConnectionException) {
                return (MigrationConnectionException) current;
            }
            current = current.getCause();
        }
        return null;
    }

    private static final class MigrationConnectionException extends RuntimeException {
        MigrationConnectionException(String endpoint, Throwable cause) {
            super(connectionFailureMessage(endpoint, cause), cause);
        }

        private static String connectionFailureMessage(String endpoint, Throwable cause) {
            boolean source = "源端".equals(endpoint);
            String key = source
                    ? "migration.error.source_connection_failed"
                    : "migration.error.target_connection_failed";
            String fallback = source
                    ? "源端连接失败：%s"
                    : "目标端连接失败：%s";
            String detail = cause.getMessage() == null || cause.getMessage().isBlank()
                    ? cause.getClass().getSimpleName()
                    : cause.getMessage();
            return I18n.t(key, fallback).formatted(detail);
        }

    }

    /** 原始错误文本：驱动链式包装（如 BatchUpdateException）取链尾的真实 DB 错误，不再二次包装。 */
    private static String endpointErrorMessage(FailureSide side, String errorCode, String detail) {
        String message = detail == null || detail.isBlank() ? "unknown error" : detail;
        String detailWithCode = errorCode == null || errorCode.isBlank()
                ? message : errorCode + ": " + message;
        String source = side == FailureSide.SOURCE ? "Source error" : "Target error";
        return source + ": " + detailWithCode;
    }

    private static Exception asException(Throwable error) {
        return error instanceof Exception exception
                ? exception : new RuntimeException(error);
    }

    private static String errorMessage(Throwable e) {
        while (e instanceof SQLException sqlEx && sqlEx.getNextException() != null) {
            e = sqlEx.getNextException();
        }
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    /** 携带出错 SQL 的包装异常：{@link #produceObject}/{@link #buildPipeResult} 解包后把 SQL 附到 {@link ItemResult#errorSql}。 */
    private static final class SqlFailedException extends SQLException {
        private final String sql;
        private final FailureSide side;

        SqlFailedException(String sql, SQLException cause, FailureSide side) {
            super(cause);
            this.sql = sql;
            this.side = side;
        }

        String getSql() {
            return sql;
        }

        FailureSide getSide() {
            return side;
        }
    }

    /** Source-side query identifier quoting follows the source product/mode rules. */
    private static String quoteSourceTable(Connect source, String sourceMappingType,
                                           String tableName) {
        if (source == null || tableName == null || tableName.isBlank()) {
            return tableName;
        }
        return SqlIdentifierUtil.quotePath(
                tableName, source.getDbtype(), sourceMappingType);
    }

    private static String quoteSourceIdentifier(Connect source, String sourceMappingType,
                                                String identifier) {
        if (source == null || identifier == null || identifier.isBlank()) {
            return identifier;
        }
        return SqlIdentifierUtil.quoteIdentifier(
                identifier, source.getDbtype(), sourceMappingType);
    }

    /** 源表行数统计（含自定义 WHERE 过滤）；仅供明细展示，驱动不支持超时设置则忽略。 */
    private static long querySourceRowCount(Connection conn, String tableName, String whereSql) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            try {
                stmt.setQueryTimeout(60);
            } catch (Exception e) {
                log.trace("setQueryTimeout not supported", e);
            }
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + tableName + whereSql)) {
                return rs.next() ? rs.getLong(1) : -1;
            }
        }
    }

    /** 数据复制进度回调（listener 为空则跳过）。 */
    private static void emitDataProgress(MigrationContext ctx, MigrationObjectRef table, long totalRows, long copiedRows) {
        if (ctx.listener != null) {
            ctx.listener.onDataProgress(table, totalRows, copiedRows);
        }
    }

    private static void log(ProgressListener listener, String line) {
        if (listener != null) {
            listener.onLog(line);
        }
    }

    private static void logFile(String line) {
        log.info("[{}] {}", Thread.currentThread().getName(), line);
    }

    private static long elapsedMillis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    private static void logDdlFile(MigrationObjectRef object, String label, String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return;
        }
        log.info("[{}] {} {}:\n{}",
                Thread.currentThread().getName(),
                label,
                object == null ? "-" : object.displayName(),
                ddl.strip());
    }

    private static String connectionDescription(Connect connect) {
        if (connect == null) {
            return "<null>";
        }
        return "name=" + connect.getName()
                + ", dbtype=" + connect.getDbtype()
                + ", address=" + connect.getIp() + ":" + connect.getPort()
                + ", catalog=" + connect.getCatalog()
                + ", schema=" + connect.getSessionCatalog()
                + ", sqlmode=" + connect.getSqlmode()
                + ", user=" + connect.getUsername();
    }

    private static String safeConnectionUrl(Connection connection) {
        try {
            String url = connection.getMetaData().getURL();
            return url == null ? "<unavailable>"
                    : url.replaceAll("(?i)(password|pwd)=([^;&?]*)", "$1=***");
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return "<unavailable>";
        }
    }

    /** 一批已物化的行数据：读线程产出、写线程消费。 */
    private record QueuedBatch(int queueLane, RowBatch batch) {
    }

    private static final class RowBatch {
        final TablePipe pipe;
        final List<Object[]> rows;
        final int bytePermits;

        RowBatch(TablePipe pipe, List<Object[]> rows, int bytePermits) {
            this.pipe = pipe;
            this.rows = rows;
            this.bytePermits = bytePermits;
        }
    }

    /**
     * 单表数据管道：读线程建一次，写线程共享。完成 = 读线程产完（{@code produceDone}）且
     * 产出批次全部出结果（{@code pending} 归零），恰好出一次 ItemResult（见 maybeCompletePipe）。
     */
    private static final class TablePipe {
        final MigrationObjectRef table;
        final int index;
        final String selectSql;
        final String insertSql;
        final TypeMapper.GenericType[] types;
        volatile boolean[] rawHexParameters;
        final long totalRows;
        final AtomicLong copied = new AtomicLong();
        final AtomicInteger pending = new AtomicInteger();
        final AtomicInteger nextWriterLane = new AtomicInteger();
        final AtomicInteger writtenBatches = new AtomicInteger();
        final AtomicLong bindNanos = new AtomicLong();
        final AtomicLong executeNanos = new AtomicLong();
        final AtomicLong commitNanos = new AtomicLong();
        final AtomicLong maxBatchNanos = new AtomicLong();
        volatile boolean produceDone;
        volatile FailureSide failureSide;
        boolean completed;              // guarded by this pipe's monitor
        volatile Exception failure;     // 读/写首错，非空即 FAILED
        volatile String failureSql;     // 写失败时归因的 INSERT（读失败经 SqlFailedException 携带 selectSql）

        TablePipe(MigrationObjectRef table, int index, String selectSql, String insertSql,
                  TypeMapper.GenericType[] types, long totalRows) {
            this.table = table;
            this.index = index;
            this.selectSql = selectSql;
            this.insertSql = insertSql;
            this.types = types;
            this.totalRows = totalRows;
        }
    }

    /** 迁移上下文：跨方法共享的执行期状态（字段均只读或并发安全；连接在各 {@link WorkerSession} 上）。 */
    private static final class MigrationContext {
        MigrationRequest request;
        ProgressListener listener;
        DatabasePlatformResolver resolver;
        BackgroundSqlTask backSqlTask;
        SessionHolder sessions;
        MetadataRepository sourceMeta;
        DatabasePlatform targetPlatform;
        SqlParser targetParser;
        /** 目标端类型映射基准：支持 sqlmode 的平台以探测到的 sqlmode 为准，否则=目标连接 dbtype。 */
        String targetMappingType;
        /** 源端语义基准：当前源库 SQLMODE；字段类型映射仍使用 source dbtype。 */
        String sourceEffectiveType;
        int total;
        /** 阶段 C1：数据装载完成后补建的表级约束（主键 ALTER），先于索引/外键/触发器执行。 */
        final List<DeferredTableDdl> deferredConstraints = new CopyOnWriteArrayList<>();
        /** 已由表 DDL 延迟创建的外键名，避免独立外键对象重复执行。 */
        final Set<String> deferredForeignKeyNames = ConcurrentHashMap.newKeySet();
        final java.util.concurrent.Semaphore byteBudget =
                new java.util.concurrent.Semaphore(BYTE_BUDGET_PERMITS, true);
        /** 表级 DDL 锁：同一张表串行，不同表并行。 */
        final ConcurrentHashMap<String, Object> tableDdlLocks = new ConcurrentHashMap<>();
        /** GBase 8s 各表自身 SQLMODE 对应的源类型映射字面量缓存。 */
        final ConcurrentHashMap<String, String> tableSourceMappingTypes = new ConcurrentHashMap<>();
    }

    /** 数据装载后延迟执行的表级 DDL（约束），失败时归因到所属表。 */
    private record DeferredTableDdl(MigrationObjectRef table, String sql) {
    }

    /**
     * 单工作线程的 JDBC 会话：一个独立目标连接 + 按 catalog/schema 分组缓存的源连接
     * （分组切换才重建）。连接均注册进 {@link SessionHolder}，取消时可被中断。
     */
    private final class WorkerSession implements AutoCloseable {
        private final MigrationContext ctx;
        final Connection targetConn;
        final boolean targetTransactional;
        Connection sourceConn;
        Connect sourceSessionConnect;
        private GroupKey sourceGroup;
        private boolean closed;

        /** 写线程会话：目标连接 + 按分组缓存的源连接。 */
        WorkerSession(MigrationContext ctx) throws Exception {
            this(ctx, true);
        }

        /**
         * @param openTarget false 为纯读线程会话：不持目标连接（保证目标端连接数=写线程数），
         *                   源连接按需 ensureSource 打开
         */
        WorkerSession(MigrationContext ctx, boolean openTarget) throws Exception {
            this.ctx = ctx;
            if (openTarget) {
                Connect targetSessionConnect = buildTargetSessionConnect(ctx.request, ctx.resolver);
                // 迁移连接只做库/模式选择的轻量 init（MigrationConnections），不做 sqlmode 等会话级强制
                targetConn = openTargetConnection(targetSessionConnect);
                ctx.sessions.track(targetConn);
                targetTransactional = tryDisableAutoCommit(targetConn);
            } else {
                targetConn = null;
                targetTransactional = false;
            }
        }

        /** 确保源连接对应给定分组：同组复用，跨组关闭重建。 */
        void ensureSource(GroupKey group) throws Exception {
            if (sourceConn != null && Objects.equals(sourceGroup, group)) {
                return;
            }
            closeSource();
            Connect sessionConnect = buildSourceSessionConnect(ctx.request.source(), group, ctx.resolver);
            sourceConn = openSourceConnection(sessionConnect);
            ctx.sessions.track(sourceConn);
            sourceSessionConnect = sessionConnect;
            sourceGroup = group;
        }

        private void closeSource() {
            if (sourceConn == null) {
                return;
            }
            ctx.sessions.untrack(sourceConn);
            SessionHolder.closeQuietly(sourceConn);
            sourceConn = null;
            sourceSessionConnect = null;
            sourceGroup = null;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            closeSource();
            if (targetConn != null) {
                ctx.sessions.untrack(targetConn);
                SessionHolder.closeQuietly(targetConn);
            }
        }
    }

    /** 活动 JDBC 资源持有器（多工作线程并发注册）：取消时中断全部活动语句并 abort/close 全部连接。 */
    private static final class SessionHolder {
        private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
        private final Set<Statement> statements = ConcurrentHashMap.newKeySet();

        void track(Connection conn) {
            if (conn != null) {
                connections.add(conn);
            }
        }

        void untrack(Connection conn) {
            connections.remove(conn);
        }

        void track(Statement stmt) {
            if (stmt != null) {
                statements.add(stmt);
            }
        }

        void untrack(Statement stmt) {
            statements.remove(stmt);
        }

        void interrupt() {
            for (Statement stmt : new ArrayList<>(statements)) {
                try {
                    stmt.cancel();
                } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
            }
            for (Connection conn : new ArrayList<>(connections)) {
                abortQuietly(conn);
            }
        }

        void closeAll() {
            // 快照遍历 + 重试，避免并发 untrack/close 时弱一致性迭代器跳过连接
            for (int attempt = 0; attempt < 3 && !connections.isEmpty(); attempt++) {
                for (Connection conn : new ArrayList<>(connections)) {
                    abortQuietly(conn);
                    connections.remove(conn);
                }
            }
            for (Connection conn : new ArrayList<>(connections)) {
                abortQuietly(conn);
            }
            connections.clear();
        }

        private static void abortQuietly(Connection conn) {
            if (conn == null) {
                return;
            }
            try {
                conn.abort(Runnable::run);
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            closeQuietly(conn);
        }

        private static void closeQuietly(Connection conn) {
            if (conn == null) {
                return;
            }
            try {
                conn.close();
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        }
    }
}
