package com.dbboys.service.migration;

import com.dbboys.app.AppExecutor;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.ConnectionPropertyUtil;
import com.dbboys.model.Connect;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.MigrationRunItem;
import com.dbboys.model.MigrationTask;
import com.dbboys.model.MigrationTaskRunItem;
import com.dbboys.service.BackgroundSqlService;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.application.Platform;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 迁移任务后台运行器：UI（迁移任务树）与 {@link TableMigrationService} 之间的静态薄层。
 * <p>
 * 启动流程：FX 线程校验连接 → 线程池展开通配 ref（独立复制 Connect 会话列对象名；
 * {@code needsExpansion()} 的整节点/类型级通配都展开）→ FX 线程按展开结果生成
 * PENDING 明细行（{@link MigrationTask#getRunItems()}，明细中央 tab 直接绑定）、
 * 组装 {@code MigrationRequest}（含任务自定义数据映射）、创建 Task 并提交
 * {@code BackgroundSqlService.backSqlExecutor}。运行状态/日志/明细行等 UI 相关属性均在 FX 线程更新。
 */
public final class MigrationTaskRunner {
    private static final Logger log = LogManager.getLogger(MigrationTaskRunner.class);
    /** 明细行开始/结束时间格式（带日期）。 */
    private static final DateTimeFormatter RUN_ITEM_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    /** 运行记录开始/结束时间格式（持久化用）。 */
    private static final java.text.SimpleDateFormat RUN_TIME_FORMAT =
            new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss");

    private static volatile com.dbboys.service.MetadataReferenceService metadataReferenceService;

    private MigrationTaskRunner() {}

    /** 由组合根（AppContext）在启动时注入。 */
    public static void initMetadataReferenceService(com.dbboys.service.MetadataReferenceService service) {
        metadataReferenceService = service;
    }

    /** 启动任务；已在运行或连接缺失/通配展开失败时直接返回（后者弹错误提示）。 */
    public static void start(MigrationTask task) {
        start(task, null);
    }

    /**
     * 启动任务；onStartHandled 在本次启动请求已处理时回调：
     * 校验失败、通配展开失败或进入运行态后都会调用，供界面恢复临时按钮状态。
     */
    public static void start(MigrationTask task, Runnable onStartHandled) {
        long requestStartedNanos = System.nanoTime();
        log.info("Migration start requested: taskId={}, taskName={}, running={}",
                task == null ? null : task.getId(),
                task == null ? null : task.getName(),
                task != null && task.isRunning());
        if (task == null || task.isRunning()) {
            notifyStartHandled(onStartHandled);
            return;
        }
        AppExecutor.runAsync(() -> {
            long connectLookupStartedNanos = System.nanoTime();
            List<Connect> connects = LocalDbRepository.getConnectLeafs();
            long connectLookupMs = elapsedMillis(connectLookupStartedNanos);
            log.info("Migration start connections loaded: taskId={}, connects={}, elapsedMs={}",
                    task.getId(), connects.size(), connectLookupMs);
            String sourceDbLocale = resolveDbLocale(task, connects, true);
            String targetDbLocale = resolveDbLocale(task, connects, false);
            Platform.runLater(() -> startWithConnections(
                    task, connects, sourceDbLocale, targetDbLocale, onStartHandled,
                    requestStartedNanos, connectLookupMs));
        });
    }

    private static void startWithConnections(MigrationTask task,
                                             List<Connect> connects,
                                             String sourceDbLocale,
                                             String targetDbLocale,
                                             Runnable onStartHandled,
                                             long requestStartedNanos,
                                             long connectLookupMs) {
        if (sourceDbLocale != null && !sourceDbLocale.isBlank()) {
            task.setSourceDbLocale(sourceDbLocale);
        }
        if (targetDbLocale != null && !targetDbLocale.isBlank()) {
            task.setTargetDbLocale(targetDbLocale);
        }
        Connect source = findConnect(connects, task.getSourceId());
        Connect target = findConnect(connects, task.getTargetId());
        if (source == null || target == null) {
            log.info("Migration start rejected: taskId={}, sourceFound={}, targetFound={}, "
                            + "connectLookupMs={}, elapsedMs={}",
                    task.getId(), source != null, target != null,
                    connectLookupMs, elapsedMillis(requestStartedNanos));
            AlertUtil.CustomAlert(I18n.t("common.error", "Error"),
                    I18n.t("migration.error.connect_missing",
                            "The source or target connection of this task no longer exists"));
            notifyStartHandled(onStartHandled);
            return;
        }
        if (Boolean.TRUE.equals(target.getReadonly())) {
            log.info("Migration start rejected: target connection readonly, taskId={}", task.getId());
            AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                    I18n.t("migration.error.target_readonly",
                            "目标连接为只读，禁止执行迁移写入。"));
            notifyStartHandled(onStartHandled);
            return;
        }
        List<MigrationObjectRef> refs = task.getObjectRefs();
        if (refs.isEmpty()) {
            log.info("Migration start rejected: taskId={}, reason=no objects, connectLookupMs={}, elapsedMs={}",
                    task.getId(), connectLookupMs, elapsedMillis(requestStartedNanos));
            AlertUtil.CustomAlert(I18n.t("common.error", "Error"),
                    I18n.t("migration.error.no_objects", "Please select at least one object"));
            notifyStartHandled(onStartHandled);
            return;
        }
        log.info("Migration start prepared: taskId={}, source={}, target={}, refs={}, "
                        + "connectLookupMs={}, elapsedMs={}",
                task.getId(), source.getName(), target.getName(), refs.size(),
                connectLookupMs, elapsedMillis(requestStartedNanos));
        // 通配展开放在线程池线程（要查源库元数据），完成后回 FX 线程提交
        List<MigrationObjectRef> listedObjects = objectRefsFromRunItems(task);
        if (listedObjects != null && !objectsMatchTaskScope(task, listedObjects)) {
            log.warn("Discard stale migration preview: taskId={}, taskScope={}, previewFirst={}",
                    task.getId(), sourceScope(task),
                    listedObjects.isEmpty() ? null : sourceScope(listedObjects));
            task.getRunItems().clear();
            listedObjects = null;
        }
        if (listedObjects != null) {
            final List<MigrationObjectRef> reusableObjects = listedObjects;
            log.info("Migration reusing run item objects: taskId={}, objects={}, elapsedMs={}",
                    task.getId(), reusableObjects.size(), elapsedMillis(requestStartedNanos));
            Platform.runLater(() -> {
                try {
                    ensureSourceScope(task, reusableObjects);
                    submit(task, source, target, reusableObjects);
                } finally {
                    notifyStartHandled(onStartHandled);
                    log.info("Migration start handled from run items: taskId={}, elapsedMs={}",
                            task.getId(), elapsedMillis(requestStartedNanos));
                }
            });
            return;
        }
        AppExecutor.runAsync(() -> {
            long expansionStartedNanos = System.nanoTime();
            log.info("Migration wildcard expansion started: taskId={}, refs={}, elapsedSinceRequestMs={}",
                    task.getId(), refs.size(), elapsedMillis(requestStartedNanos));
            List<MigrationObjectRef> expanded;
            try {
                expanded = expandWildcards(source, refs);
            } catch (Exception e) {
                log.warn("expand migration wildcards failed for task {}", task.getName(), e);
                String message = e.getMessage() == null || e.getMessage().isBlank()
                        ? e.getClass().getSimpleName()
                        : e.getMessage();
                Platform.runLater(() -> {
                    AlertUtil.CustomAlert(I18n.t("common.error", "Error"), message);
                    notifyStartHandled(onStartHandled);
                });
                return;
            }
            log.info("Migration wildcard expansion completed: taskId={}, expandedObjects={}, "
                            + "expansionMs={}, elapsedSinceRequestMs={}",
                    task.getId(), expanded.size(), elapsedMillis(expansionStartedNanos),
                    elapsedMillis(requestStartedNanos));
            Platform.runLater(() -> {
                log.info("Migration submit scheduled on FX thread: taskId={}, objects={}, "
                                + "elapsedSinceRequestMs={}",
                        task.getId(), expanded.size(), elapsedMillis(requestStartedNanos));
                try {
                    List<MigrationRunItem> pendingItems = pendingRunItems(expanded, task.getMaskTables());
                    persistPendingRunItems(task, pendingItems, expanded);
                    submit(task, source, target, expanded);
                } finally {
                    notifyStartHandled(onStartHandled);
                    log.info("Migration start handled: taskId={}, elapsedSinceRequestMs={}",
                            task.getId(), elapsedMillis(requestStartedNanos));
                }
            });
        });
    }

    private static void notifyStartHandled(Runnable onStartHandled) {
        if (onStartHandled != null) {
            onStartHandled.run();
        }
    }

    /** 取消正在运行的任务（未运行则空操作）。 */
    public static void stop(MigrationTask task) {
        if (task == null) {
            return;
        }
        log.info("Migration stop requested: taskId={}, thread={}",
                task.getId(), Thread.currentThread().getName());
        javafx.concurrent.Task<?> runningTask = task.getRunningTask();
        if (runningTask != null) {
            runningTask.cancel();
        }
    }

    /**
     * 明细 tab 打开时调用：任务从未运行（runItems 为空）且未在运行时，
     * 优先从持久化的最近运行记录恢复逐对象明细；无记录时后台展开通配 ref
     * 用 PENDING 行预填 {@link MigrationTask#getRunItems()}（仅展示，不启动迁移）。
     */
    public static void prepareRunItems(MigrationTask task) {
        prepareRunItems(task, false, null);
    }

    /** 同 {@link #prepareRunItems(MigrationTask)}；参数保留用于兼容现有调用。 */
    public static void prepareRunItems(MigrationTask task, boolean forcePreview) {
        prepareRunItems(task, forcePreview, null);
    }

    /** 保存成功后直接用本次已展开的对象快照刷新详情表，避免再次读取 SQLite。 */
    public static void showPendingPreview(MigrationTask task, List<MigrationObjectRef> refs) {
        if (task == null) {
            return;
        }
        task.getRunItems().setAll(pendingRunItems(
                refs == null ? List.of() : refs, task.getMaskTables()));
    }

    /** 编辑保存后把界面中的预览对象写回 SQLite，供重启后恢复。 */
    public static void persistPendingPreview(MigrationTask task,
                                             List<MigrationObjectRef> refs) {
        if (task == null || refs == null || refs.isEmpty()) {
            return;
        }
        List<MigrationRunItem> pendingItems = pendingRunItems(refs, task.getMaskTables());
        persistPendingRunItems(task, pendingItems, refs);
    }

    /** 预填明细行：优先恢复 SQLite；无记录时按任务配置重新展开并持久化。 */
    public static void prepareRunItems(MigrationTask task, boolean forcePreview, Runnable onFinished) {
        if (task == null || task.isRunning() || !task.getRunItems().isEmpty()) {
            notifyStartHandled(onFinished);
            return;
        }
        // 编辑保存后应已写入 SQLite；旧版本缺失记录时回退到源端重新展开。
        if (restoreLatestRunItems(task)) {
            if (objectRefsFromRunItems(task) != null) {
                notifyStartHandled(onFinished);
                return;
            }
            task.getRunItems().clear();
        }
        List<MigrationObjectRef> configuredRefs = task.getObjectRefs();
        Connect source = findConnect(task.getSourceId());
        if (configuredRefs.isEmpty() || source == null) {
            notifyStartHandled(onFinished);
            return;
        }
        AppExecutor.runAsync(() -> {
            List<MigrationObjectRef> expanded;
            try {
                expanded = expandWildcards(source, configuredRefs);
            } catch (Exception e) {
                log.warn("Migration preview expansion failed: taskId={}",
                        task.getId(), e);
                Platform.runLater(() -> notifyStartHandled(onFinished));
                return;
            }
            Platform.runLater(() -> {
                try {
                    if (task.isRunning() || !task.getRunItems().isEmpty()) {
                        return;
                    }
                    List<MigrationRunItem> pendingItems = pendingRunItems(expanded, task.getMaskTables());
                    persistPendingRunItems(task, pendingItems, expanded);
                    task.getRunItems().setAll(pendingItems);
                } finally {
                    notifyStartHandled(onFinished);
                }
            });
        });
    }

    /**
     * 从本地库恢复任务最近一次持久化的逐对象运行结果。
     *
     * @return 是否恢复了历史结果；运行中、已有明细行或无历史记录时返回 false
     */
    public static boolean restoreLatestRunItems(MigrationTask task) {
        if (task == null || task.isRunning() || !task.getRunItems().isEmpty()) {
            return false;
        }
        restoreVerifySummaryFromInfo(task);
        List<MigrationTaskRunItem> latestItems =
                LocalDbRepository.getMigrationTaskRunItems(task.getId());
        if (latestItems.isEmpty()) {
            return false;
        }
        SourceScope scope = sourceScope(task);
        List<MigrationRunItem> restored = new ArrayList<>(latestItems.size());
        for (MigrationTaskRunItem record : latestItems) {
            MigrationObjectRef.Kind kind;
            MigrationRunItem.Status status;
            try {
                kind = MigrationObjectRef.Kind.valueOf(record.getKind());
            } catch (Exception e) {
                log.error("Exception caught and handled by fallback (no rethrow)", e);
                kind = MigrationObjectRef.Kind.TABLE;
            }
            try {
                status = MigrationRunItem.Status.valueOf(record.getStatus());
            } catch (Exception e) {
                log.error("Exception caught and handled by fallback (no rethrow)", e);
                status = MigrationRunItem.Status.PENDING;
            }
            boolean interruptedRun = status == MigrationRunItem.Status.RUNNING;
            if (interruptedRun) {
                status = MigrationRunItem.Status.FAILED;
            }
            MigrationRunItem item = new MigrationRunItem(kind, record.getName());
            StoredObjectInfo storedInfo = decodeObjectInfo(record.getInfo());
            MigrationObjectRef restoredRef = new MigrationObjectRef(
                    scope.catalog(), scope.schema(), kind, record.getName(),
                    storedInfo.where(), storedInfo.parent());
            if (storedInfo.recorded()) {
                item.setObjectRef(restoredRef);
            }
            boolean masked = storedInfo.mask() != null ? storedInfo.mask()
                    : (kind == MigrationObjectRef.Kind.TABLE
                            && TableMigrationService.isMaskTableSelected(task.getMaskTables(), restoredRef));
            item.setMask(masked);
            item.setVerifyDetail(storedInfo.verifyDetail());
            item.setVerifyState(parseVerifyState(storedInfo.verifyState(), record.getChecksum()));
            item.setStatus(status);
            item.setStartTime(record.getStartTime());
            item.setEndTime(record.getEndTime());
            item.setRows(record.getSourceRows());
            item.setMigratedRows(record.getTargetRows());
            item.setSpeed(record.getSpeed());
            item.setDurationMillis(record.getElapsed());
            item.setProgress(record.getProgress());
            item.setErrorMessage(record.getError());
            if (interruptedRun && (item.getErrorMessage() == null
                    || item.getErrorMessage().isBlank())) {
                item.setErrorMessage(I18n.t("migration.status.interrupted",
                        "Previous migration run did not finish"));
            }
            item.setErrorSql(record.getErrorSql());
            item.setChecksum(record.getChecksum());
            restored.add(item);
        }
        orderRunItemsByPhase(restored);
        task.getRunItems().setAll(restored);
        int done = 0, total = 0;
        for (MigrationRunItem item : restored) {
            if (item.getVerifyState() == MigrationRunItem.VerifyState.PASSED
                    || item.getVerifyState() == MigrationRunItem.VerifyState.FAILED) {
                done++;
                total++;
            } else if (item.getVerifyState() == MigrationRunItem.VerifyState.VERIFYING) {
                total++;
            }
        }
        // 行数中已恢复的逐行状态优先确定进度范围；verifySummary 中的 done 若与行状态不一致以行为准
        if (task.getVerifyTotal() == 0 && total > 0) task.setVerifyTotal(total);
        if (task.getVerifyDone() == 0 && done > 0) task.setVerifyDone(done);
        task.setVerifyRunning(false);
        return true;
    }

    public static boolean isRunning(MigrationTask task) {
        return task != null && task.isRunning();
    }

    private static Connect findConnect(int connectId) {
        return findConnect(LocalDbRepository.getConnectLeafs(), connectId);
    }

    private static Connect findConnect(List<Connect> connects, int connectId) {
        for (Connect connect : connects) {
            if (connect != null && connect.getId() == connectId) {
                return connect;
            }
        }
        return null;
    }

    /**
     * Reuse complete object references already shown in the run-item list.
     * Returns null when the list is empty or contains legacy rows without refs.
     */
    static List<MigrationObjectRef> objectRefsFromRunItems(MigrationTask task) {
        if (task == null || task.getRunItems().isEmpty()) {
            return null;
        }
        List<MigrationObjectRef> refs = new ArrayList<>(task.getRunItems().size());
        for (MigrationRunItem item : task.getRunItems()) {
            if (item == null || item.getObjectRef() == null) {
                return null;
            }
            refs.add(item.getObjectRef());
        }
        return refs;
    }

    private static SourceScope sourceScope(MigrationTask task) {
        String catalog = task == null ? "" : task.getSourceDatabase();
        String schema = task == null ? "" : task.getSourceSchema();
        if (catalog.isBlank() || schema.isBlank()) {
            for (MigrationObjectRef ref : task == null
                    ? List.<MigrationObjectRef>of() : task.getObjectRefs()) {
                if (ref == null) {
                    continue;
                }
                if (catalog.isBlank()) {
                    catalog = nullToEmpty(ref.catalog());
                }
                if (schema.isBlank()) {
                    schema = nullToEmpty(ref.schema());
                }
                break;
            }
        }
        return new SourceScope(nullToEmpty(catalog), nullToEmpty(schema));
    }

    private static SourceScope sourceScope(List<MigrationObjectRef> refs) {
        if (refs == null) {
            return new SourceScope("", "");
        }
        for (MigrationObjectRef ref : refs) {
            if (ref != null) {
                return new SourceScope(
                        nullToEmpty(ref.catalog()), nullToEmpty(ref.schema()));
            }
        }
        return new SourceScope("", "");
    }

    private static boolean objectsMatchTaskScope(MigrationTask task,
                                                 List<MigrationObjectRef> objects) {
        SourceScope expected = sourceScope(task);
        if (expected.catalog().isBlank() && expected.schema().isBlank()) {
            return false;
        }
        for (MigrationObjectRef ref : objects) {
            if (ref == null) {
                continue;
            }
            if (!expected.catalog().equalsIgnoreCase(nullToEmpty(ref.catalog()))
                    || !expected.schema().equalsIgnoreCase(nullToEmpty(ref.schema()))) {
                return false;
            }
        }
        return !objects.isEmpty();
    }

    static String encodeObjectInfo(MigrationObjectRef ref, boolean mask) {
        return encodeObjectInfo(ref, mask, "");
    }

    static String encodeObjectInfo(MigrationObjectRef ref, boolean mask, String verifyDetail) {
        return encodeObjectInfo(ref, mask, verifyDetail, "NONE");
    }

    static String encodeObjectInfo(MigrationObjectRef ref, boolean mask,
                                   String verifyDetail, String verifyState) {
        org.json.JSONObject obj = new org.json.JSONObject();
        if (ref != null && ref.parent() != null && !ref.parent().isBlank()) {
            obj.put("parent", ref.parent());
        }
        if (ref != null && ref.where() != null && !ref.where().isBlank()) {
            obj.put("where", ref.where());
        }
        obj.put("mask", mask);
        if (verifyDetail != null && !verifyDetail.isBlank()) {
            String d = verifyDetail.trim();
            obj.put("verifyDetail", d.length() > 2000 ? d.substring(0, 2000) : d);
        }
        if (verifyState != null && !verifyState.isBlank() && !"NONE".equals(verifyState)) {
            obj.put("verifyState", verifyState);
        }
        return obj.toString();
    }

    static StoredObjectInfo decodeObjectInfo(String info) {
        if (info == null || info.isBlank()) {
            return StoredObjectInfo.EMPTY;
        }
        try {
            org.json.JSONObject obj = new org.json.JSONObject(info);
            return new StoredObjectInfo(true,
                    obj.optString("parent", ""), obj.optString("where", ""),
                    obj.has("mask") ? obj.optBoolean("mask", false) : null,
                    obj.optString("verifyDetail", ""), obj.optString("verifyState", ""));
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // Legacy c_info was a free-form note. Treat non-JSON text as WHERE.
            return new StoredObjectInfo(true, "", info, null, "", "");
        }
    }

    private static MigrationRunItem newRunItem(MigrationObjectRef ref, java.util.Set<String> maskTables) {
        MigrationRunItem item = new MigrationRunItem(ref);
        item.setMask(ref != null && ref.kind() == MigrationObjectRef.Kind.TABLE
                && TableMigrationService.isMaskTableSelected(maskTables, ref));
        return item;
    }

    private static List<MigrationRunItem> pendingRunItems(List<MigrationObjectRef> refs,
                                                          java.util.Set<String> maskTables) {
        List<MigrationRunItem> items = new ArrayList<>(refs.size());
        for (MigrationObjectRef ref : refs) {
            items.add(newRunItem(ref, maskTables));
        }
        orderRunItemsByPhase(items);
        return items;
    }

    private static void persistPendingRunItems(MigrationTask task,
                                               List<MigrationRunItem> pendingItems,
                                               List<MigrationObjectRef> expanded) {
        ensureSourceScope(task, expanded);

        LocalDbRepository.deleteMigrationTaskRunItemsByTask(task.getId());
        List<MigrationTaskRunItem> records = new ArrayList<>(pendingItems.size());
        for (MigrationRunItem item : pendingItems) {
            MigrationTaskRunItem record = new MigrationTaskRunItem();
            record.setTaskId(task.getId());
            record.setKind(item.getKind() == null ? "" : item.getKind().name());
            record.setName(item.getName() == null ? "" : item.getName());
            record.setStatus(MigrationRunItem.Status.PENDING.name());
            record.setSourceRows(-1);
            record.setTargetRows(-1);
            record.setSpeed(-1);
            record.setElapsed(-1);
            record.setProgress(-1);
            record.setInfo(encodeObjectInfo(item.getObjectRef(), item.isMask(), item.getVerifyDetail(),
                    item.getVerifyState() == null ? "NONE" : item.getVerifyState().name()));
            records.add(record);
        }
        LocalDbRepository.createMigrationTaskRunItems(records);
        log.info("Migration run items persisted: taskId={}, objects={}",
                task.getId(), records.size());
    }

    private static void ensureSourceScope(MigrationTask task,
                                          List<MigrationObjectRef> refs) {
        SourceScope scope = sourceScopeFrom(refs, sourceScope(task));
        boolean scopeChanged = !scope.catalog().equals(nullToEmpty(task.getSourceDatabase()))
                || !scope.schema().equals(nullToEmpty(task.getSourceSchema()));
        task.setSourceDatabase(scope.catalog());
        task.setSourceSchema(scope.schema());
        if (scopeChanged && task.getId() > 0) {
            LocalDbRepository.updateMigrationTask(task);
        }
    }

    private static SourceScope sourceScopeFrom(List<MigrationObjectRef> refs,
                                               SourceScope fallback) {
        String catalog = fallback.catalog();
        String schema = fallback.schema();
        if (refs != null) {
            for (MigrationObjectRef ref : refs) {
                if (ref == null) {
                    continue;
                }
                if (catalog.isBlank()) {
                    catalog = nullToEmpty(ref.catalog());
                }
                if (schema.isBlank()) {
                    schema = nullToEmpty(ref.schema());
                }
                break;
            }
        }
        return new SourceScope(nullToEmpty(catalog), nullToEmpty(schema));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record SourceScope(String catalog, String schema) {
    }

    record StoredObjectInfo(boolean recorded, String parent, String where, Boolean mask,
                            String verifyDetail, String verifyState) {
        private static final StoredObjectInfo EMPTY =
                new StoredObjectInfo(false, "", "", null, "", "");
    }

    static void orderRunItemsByPhase(List<MigrationRunItem> items) {
        MigrationObjectPlanner.orderRunItemsByPhase(items);
    }




    // ==================================================================
    // 通配展开（后台线程）
    // ==================================================================

    private static List<MigrationObjectRef> expandWildcards(Connect source,
                                                            List<MigrationObjectRef> refs) throws Exception {
        List<MigrationObjectRef> expanded = new ArrayList<>();
        for (int index = 0; index < refs.size(); index++) {
            MigrationObjectRef ref = refs.get(index);
            if (ref == null) {
                continue;
            }
            if (!ref.needsExpansion()) {
                log.info("Migration object retained: index={}, kind={}, catalog={}, schema={}, name={}",
                        index, ref.kind(), ref.catalog(), ref.schema(), ref.name());
                expanded.add(ref);
            } else {
                long itemStartedNanos = System.nanoTime();
                log.info("Migration wildcard item started: index={}, kind={}, catalog={}, schema={}",
                        index, ref.kind(), ref.catalog(), ref.schema());
                List<MigrationObjectRef> itemExpanded = expandOne(source, ref);
                expanded.addAll(itemExpanded);
                log.info("Migration wildcard item completed: index={}, kind={}, catalog={}, schema={}, "
                                + "objects={}, elapsedMs={}",
                        index, ref.kind(), ref.catalog(), ref.schema(),
                        itemExpanded.size(), elapsedMillis(itemStartedNanos));
            }
        }
        return expanded;
    }

    private static long elapsedMillis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    /**
     * 单条通配 ref → 该 catalog(/schema) 下匹配类型的全部对象（显式 ref）：
     * kind=ALL 展开全部支持类型，类型级通配只展开该类型。
     * 所有对象类型都会尝试展开，不再按源平台能力预先过滤。
     */
    private static List<MigrationObjectRef> expandOne(Connect source,
                                                      MigrationObjectRef wildcard) throws Exception {
        Connect sessionConnect = new Connect(source);
        DatabasePlatform platform = PlatformResolvers.get().requirePlatform(sessionConnect);
        String catalog = wildcard.catalog();
        String schema = wildcard.schema();
        if (schema != null && !schema.isBlank()) {
            sessionConnect.setCatalog(catalog);
            sessionConnect.setSessionCatalog(schema);
        } else if (catalog != null && !catalog.isBlank()) {
            platform.connection().setSessionCatalog(sessionConnect, catalog);
        }
        String dbName = schema != null && !schema.isBlank() ? schema : catalog;
        MigrationObjectRef.Kind kind = wildcard.kind();
        boolean all = kind == MigrationObjectRef.Kind.ALL;
        List<MigrationObjectRef> result = new ArrayList<>();
        try (Connection conn = TableMigrationService.openSessionInitSourceConnection(sessionConnect)) {
            com.dbboys.service.MetadataReferenceService references = metadataReferenceService;
            if (references == null) {
                throw new IllegalStateException("MetadataReferenceService not initialized. AppContext.init() must run first.");
            }
            List<MigrationObjectRef.Kind> requested = all
                    ? MigrationObjectRef.allKinds()
                    : List.of(kind);
            for (MigrationObjectRef.Kind requestedKind : requested) {
                MigrationObjectPlanner.addReferences(result,
                        references.load(
                                sessionConnect, conn, dbName,
                                MetadataObjectKind.valueOf(requestedKind.name())),
                        catalog, schema, requestedKind);
            }
        }
        return result;
    }

    /** 索引/外键/触发器展开：refs 需带宿主表名（parent），供目标端 DROP/DDL 生成用。 */

    // ==================================================================
    // 提交（FX 线程）
    // ==================================================================

    private static void submit(MigrationTask task, Connect source, Connect target,
                               List<MigrationObjectRef> objects) {
        if (task.isRunning()) {
            // 通配展开期间已被其他途径启动
            return;
        }
        Connect sourceSession = new Connect(source);
        sourceSession.setSqlmode(task.getSourceSqlmode());
        applyDatabaseLocale(sourceSession, task.getSourceDbLocale());
        Connect targetSession = new Connect(target);
        targetSession.setSqlmode(task.getTargetSqlmode());
        applyDatabaseLocale(targetSession, task.getTargetDbLocale());
        log.info("Migration session locales prepared: taskId={}, sourceLocale={}, targetLocale={}",
                task.getId(), task.getSourceDbLocale(), task.getTargetDbLocale());
        List<MigrationObjectRef> orderedObjects = MigrationObjectPlanner.orderRefsByPhase(objects);
        TableMigrationService.MigrationRequest request = new TableMigrationService.MigrationRequest(
                sourceSession, targetSession,
                task.getTargetDatabase(), task.getTargetSchema(),
                orderedObjects,
                task.isMigrateDdl(), task.isMigrateData(), task.isOverwrite(),
                task.isTruncateTable(), task.getReadThreadCount(), task.getWriteThreadCount(),
                task.getMappings(), java.util.Map.of(), task.getCommitBatchSize(),
                task.getCharacterLengthChange(), task.getCharMaxLength(),
                task.getCharOverflowType(),
                task.isCharOverflowIncludeLength(),
                task.getVarcharMaxLength(), task.getVarcharOverflowType(),
                task.isVarcharOverflowIncludeLength(), task.isSkipTypeMapping(),
                task.getExcludedMappingTypes(), task.getMaskTables(),
                task.isVerifyRows(), task.isVerifyData());

        // 明细行：按展开后对象生成 PENDING 行（明细中央 tab 的 TableView 直接绑定；只显示对象名）
        List<MigrationRunItem> pendingItems = new ArrayList<>(orderedObjects.size());
        for (MigrationObjectRef ref : orderedObjects) {
            pendingItems.add(newRunItem(ref, task.getMaskTables()));
        }
        orderRunItemsByPhase(pendingItems);
        task.getRunItems().setAll(pendingItems);
        resetVerifyStateUi(task);

        task.getLastRunLog().clear();
        TableMigrationService.ProgressListener listener = new TableMigrationService.ProgressListener() {
            @Override
            public void onLog(String line) {
                Platform.runLater(() -> task.getLastRunLog().add(line));
            }

            @Override
            public void onItemStart(int index, int total, String objectName) {
                Platform.runLater(() -> markItemRunning(task, objectName));
            }

            @Override
            public void onItemDone(int index, int total, TableMigrationService.ItemResult result) {
                Platform.runLater(() -> applyItemResult(task, result));
            }

            @Override
            public void onDataProgress(MigrationObjectRef object, long totalRows, long copiedRows) {
                // 工作线程直写 volatile 实时字段；FX 侧由明细 tab 每秒 tick 搬进属性，避免刷 FX 队列
                MigrationRunItem item = findRunItem(task, object);
                if (item != null) {
                    item.setSourceRowsLive(totalRows);
                    item.setCopiedRowsLive(copiedRows);
                }
            }

            @Override
            public void onTargetModeResolved(String modeId) {
                if (modeId == null || modeId.isBlank()) return;
                Platform.runLater(() -> task.setTargetModeId(modeId));
                if (task.getId() > 0) {
                    try {
                        LocalDbRepository.updateMigrationTaskTargetModeId(task.getId(), modeId);
                    } catch (Exception e) {
                        log.warn("Persist target modeId failed for task {}: {}", task.getId(), e.getMessage());
                    }
                }
            }

            @Override
            public void onVerifyStart(int totalTables, long startMillis) {
                Platform.runLater(() -> {
                    task.setVerifyRunning(true);
                    task.setVerifyDone(0);
                    task.setVerifyTotal(totalTables);
                    task.setVerifyStartMillis(startMillis);
                    task.setVerifyElapsedMillis(0);
                    for (MigrationRunItem item : task.getRunItems()) {
                        if (item.getKind() == MigrationObjectRef.Kind.TABLE
                                && item.getStatus() == MigrationRunItem.Status.SUCCESS) {
                            item.setVerifyState(MigrationRunItem.VerifyState.VERIFYING);
                        } else {
                            item.setVerifyState(MigrationRunItem.VerifyState.NONE);
                        }
                    }
                });
            }

            @Override
            public void onTableVerify(MigrationObjectRef object, String summary, String detail,
                                      boolean finalResult, boolean passed,
                                      int doneCount, int totalCount) {
                Platform.runLater(() -> {
                    MigrationRunItem item = findVerifyRunItem(task, object);
                    if (item != null) {
                        item.setVerifyDetail(detail);
                        item.setChecksum(summary == null ? "" : summary);
                        if (!finalResult) {
                            item.setVerifyState(MigrationRunItem.VerifyState.VERIFYING);
                        } else {
                            item.setVerifyState(passed
                                    ? MigrationRunItem.VerifyState.PASSED
                                    : MigrationRunItem.VerifyState.FAILED);
                        }
                    }
                    task.setVerifyDone(doneCount);
                    task.setVerifyTotal(totalCount);
                });
            }

            @Override
            public void onVerifyFinish(long elapsedMillis, boolean cancelled) {
                Platform.runLater(() -> {
                    finishVerifyUi(task, elapsedMillis, cancelled);
                });
            }
        };

        javafx.concurrent.Task<TableMigrationService.MigrationSummary> migrationTask =
                new TableMigrationService().createTask(request, listener);
        task.setRunningTask(migrationTask);
        task.setRunState(MigrationTask.RunState.RUNNING);
        task.setLastRunResult(MigrationTask.RunResult.NONE);
        final String[] startTimeHolder = { RUN_TIME_FORMAT.format(System.currentTimeMillis()) };
        // 明细 tab 底部在运行期间显示本次开始时间，并清掉上一轮完成时间避免提前显示
        task.setLastStartTime(startTimeHolder[0]);
        task.setLastEndTime("");

        migrationTask.setOnSucceeded(event -> {
            TableMigrationService.MigrationSummary summary = migrationTask.getValue();
            if (summary != null && summary.results() != null) {
                for (TableMigrationService.ItemResult result : summary.results()) {
                    applyItemResult(task, result);
                }
            }
            finishVerifyUi(task, task.getVerifyElapsedMillis(), false);
            failUnfinishedItems(task, I18n.t("migration.status.missing_result",
                    "Migration did not return a result for this object"));
            long success = countRunItems(task, MigrationRunItem.Status.SUCCESS);
            long failed = countRunItems(task, MigrationRunItem.Status.FAILED);
            long verifyPassed = countVerifyItems(task, MigrationRunItem.VerifyState.PASSED);
            long verifyFailed = countVerifyItems(task, MigrationRunItem.VerifyState.FAILED);
            task.setRunState(MigrationTask.RunState.IDLE);
            task.setLastRunResult(computeRunResult(failed, verifyFailed));
            if (verifyFailed > 0) {
                NotificationUtil.showMainNotification(String.format(
                        I18n.t("migration.notify.done_verify_fail",
                                "Migration task \"%s\" finished: %d succeeded, %d failed; data verification: %d passed, %d failed"),
                        task.getName(), success, failed, verifyPassed, verifyFailed));
            } else {
                NotificationUtil.showMainNotification(String.format(
                        I18n.t("migration.notify.done",
                                "Migration task %s finished: %d succeeded, %d failed"),
                        task.getName(), success, failed));
            }
            persistRun(task, startTimeHolder[0]);
        });
        migrationTask.setOnCancelled(event -> {
            long cancelUiStarted = System.nanoTime();
            log.info("Migration cancellation callback started: taskId={}, items={}",
                    task.getId(), task.getRunItems().size());
            task.setRunState(MigrationTask.RunState.IDLE);
            task.setLastRunResult(MigrationTask.RunResult.CANCELLED);
            finishVerifyUi(task, task.getVerifyStartMillis() > 0
                    ? Math.max(0, System.currentTimeMillis() - task.getVerifyStartMillis())
                    : task.getVerifyElapsedMillis(), true);
            // 停止后没完成的对象（待执行/运行中）置为已取消
            markUnfinishedItemsCancelled(task);
            NotificationUtil.showMainNotification(String.format(
                    I18n.t("migration.notify.failed", "Migration task %s failed: %s"),
                    task.getName(), I18n.t("migration.log.cancelled", "Migration cancelled")));
            persistRun(task, startTimeHolder[0]);
            log.info("Migration cancellation UI handled: taskId={}, elapsedMs={}",
                    task.getId(), elapsedMillis(cancelUiStarted));
        });
        migrationTask.setOnFailed(event -> {
            Throwable ex = migrationTask.getException();
            String message = ex == null || ex.getMessage() == null || ex.getMessage().isBlank()
                    ? String.valueOf(ex)
                    : ex.getMessage();
            finishVerifyUi(task, task.getVerifyStartMillis() > 0
                    ? Math.max(0, System.currentTimeMillis() - task.getVerifyStartMillis())
                    : task.getVerifyElapsedMillis(), true);
            failUnfinishedItems(task, message);
            task.setRunState(MigrationTask.RunState.IDLE);
            task.setLastRunResult(MigrationTask.RunResult.FAILED);
            boolean connectionFailure = TableMigrationService.isConnectionFailure(ex);
            if (connectionFailure) {
                AlertUtil.CustomAlert(I18n.t("common.error", "错误"), message);
            } else {
                NotificationUtil.showMainNotification(String.format(
                        I18n.t("migration.notify.failed", "Migration task %s failed: %s"),
                        task.getName(), message));
            }
            task.getLastRunLog().add(message);
            persistRun(task, startTimeHolder[0]);
        });
        BackgroundSqlService.backSqlExecutor.submit(migrationTask);
    }

    private static void applyDatabaseLocale(Connect connect, String databaseLocale) {
        if (connect == null || databaseLocale == null || databaseLocale.isBlank()) {
            return;
        }
        ConnectionPropertyUtil.applySupportedConnectionProperty(
                BackgroundSqlService.getConnectionService(),
                PlatformResolvers.get(),
                connect,
                "DB_LOCALE",
                databaseLocale.trim());
    }

    /**
     * 旧任务未保存目标库 locale 时，在后台使用目标连接的登录默认会话读取
     * 目录中的 DB_LOCALE；真正迁移动用连接仍会在建立前应用该值。
     */
    private static String resolveDbLocale(MigrationTask task, List<Connect> connects,
                                          boolean sourceSide) {
        if (task == null) {
            return "";
        }
        String saved = sourceSide ? task.getSourceDbLocale() : task.getTargetDbLocale();
        if (saved != null && !saved.isBlank()) {
            return saved.trim();
        }
        Connect connect = findConnect(connects,
                sourceSide ? task.getSourceId() : task.getTargetId());
        if (connect == null) {
            return "";
        }
        String databaseName = "";
        try {
            DatabasePlatform.CatalogModel model =
                    PlatformResolvers.get().requirePlatform(connect).catalogModel();
            databaseName = model == DatabasePlatform.CatalogModel.SCHEMA
                    ? (sourceSide ? task.getSourceSchema() : task.getTargetSchema())
                    : (sourceSide ? task.getSourceDatabase() : task.getTargetDatabase());
            if (databaseName == null || databaseName.isBlank()) {
                return "";
            }
            try (Connection conn = BackgroundSqlService.getConnectionService()
                    .getConnectionWithSessionInit(new Connect(connect))) {
                for (com.dbboys.model.Database database
                        : PlatformResolvers.get().metadata(connect).getDatabases(conn)) {
                    if (databaseName.equalsIgnoreCase(database.getName())
                            && database.getDbLocale() != null
                            && !database.getDbLocale().isBlank()) {
                        String locale = database.getDbLocale().trim();
                        log.info("Resolved {} database locale: taskId={}, database={}, locale={}",
                                sourceSide ? "source" : "target",
                                task.getId(), databaseName, locale);
                        return locale;
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Resolve {} database locale failed: taskId={}, database={}",
                    sourceSide ? "source" : "target",
                    task.getId(), databaseName, e);
        }
        return "";
    }

    private static long countRunItems(MigrationTask task, MigrationRunItem.Status status) {
        return task.getRunItems().stream().filter(item -> item.getStatus() == status).count();
    }

    private static long countVerifyItems(MigrationTask task, MigrationRunItem.VerifyState state) {
        return task.getRunItems().stream().filter(item -> item.getVerifyState() == state).count();
    }

    /** 迁移失败数或数据校验失败数任一非零则任务整体结果记 FAILED。 */
    static MigrationTask.RunResult computeRunResult(long migrationFailed, long verifyFailed) {
        return migrationFailed > 0 || verifyFailed > 0
                ? MigrationTask.RunResult.FAILED : MigrationTask.RunResult.SUCCESS;
    }

    private static void failUnfinishedItems(MigrationTask task, String message) {
        String endTime = LocalDateTime.now().format(RUN_ITEM_TIME_FORMAT);
        long endMillis = System.currentTimeMillis();
        for (MigrationRunItem item : task.getRunItems()) {
            if (item.getStatus() != MigrationRunItem.Status.RUNNING
                    && item.getStatus() != MigrationRunItem.Status.PENDING) {
                continue;
            }
            item.setStatus(MigrationRunItem.Status.FAILED);
            item.setEndTime(endTime);
            item.setEndMillis(endMillis);
            item.setDurationMillis(item.getStartMillis() > 0
                    ? Math.max(0, endMillis - item.getStartMillis()) : -1);
            item.setProgress(0.0);
            if (item.getErrorMessage() == null || item.getErrorMessage().isBlank()) {
                item.setErrorMessage(message == null ? "" : message);
            }
        }
    }

    /** 运行结束持久化：按类型成功/失败计数与起止时间写到任务表，逐对象明细整批替换。 */
    private static void persistRun(MigrationTask task, String startTime) {
        // 按类型统计成功/失败数量（跳过不计）；TOTAL 为总成功/总失败
        Map<String, long[]> counts = new LinkedHashMap<>();
        long successTotal = 0;
        long failedTotal = 0;
        for (MigrationRunItem item : task.getRunItems()) {
            if (item.getStatus() != MigrationRunItem.Status.SUCCESS
                    && item.getStatus() != MigrationRunItem.Status.FAILED) {
                continue;
            }
            String kind = item.getKind() == null ? "" : item.getKind().name();
            long[] pair = counts.computeIfAbsent(kind, k -> new long[2]);
            if (item.getStatus() == MigrationRunItem.Status.SUCCESS) {
                pair[0]++;
                successTotal++;
            } else {
                pair[1]++;
                failedTotal++;
            }
        }
        counts.put("TOTAL", new long[]{successTotal, failedTotal});
        if (task.getLastRunResult() == MigrationTask.RunResult.CANCELLED) {
            counts.put("CANCELLED", new long[]{1, 0});
        } else if (task.getLastRunResult() == MigrationTask.RunResult.FAILED) {
            counts.put("FAILED", new long[]{1, 0});
        }
        String countsJson = MigrationTask.preserveObjectTotals(
                MigrationTask.encodeRunCounts(counts), task.getRunCountsJson());
        String endTime = RUN_TIME_FORMAT.format(System.currentTimeMillis());
        // 同步任务对象上的最近结果字段
        task.setLastStartTime(startTime);
        task.setLastEndTime(endTime);
        task.setRunCountsJson(countsJson);

        // 逐对象明细整批替换（重启后明细 tab 可恢复上次执行状态）
        List<MigrationTaskRunItem> runItems = new ArrayList<>(task.getRunItems().size());
        for (MigrationRunItem item : task.getRunItems()) {
            MigrationTaskRunItem record = new MigrationTaskRunItem();
            record.setTaskId(task.getId());
            record.setKind(item.getKind() == null ? "" : item.getKind().name());
            record.setName(item.getName() == null ? "" : item.getName());
            record.setInfo(encodeObjectInfo(item.getObjectRef(), item.isMask(), item.getVerifyDetail(),
                    item.getVerifyState() == null ? "NONE" : item.getVerifyState().name()));
            record.setStatus(item.getStatus() == null ? "" : item.getStatus().name());
            record.setStartTime(item.getStartTime() == null ? "" : item.getStartTime());
            record.setEndTime(item.getEndTime() == null ? "" : item.getEndTime());
            record.setSourceRows(item.getRows());
            record.setTargetRows(item.getMigratedRows());
            record.setSpeed(item.getSpeed());
            record.setElapsed(item.getDurationMillis());
            record.setProgress(item.getProgress());
            // c_error 记录"错误号: 错误信息"（与错误列展示一致）；c_error_sql 记录出错 SQL（双击错误列可回看）
            String itemError = item.getErrorMessage() == null ? "" : item.getErrorMessage();
            String itemCode = item.getErrorCode() == null ? "" : item.getErrorCode().trim();
            record.setError(itemCode.isEmpty() ? itemError : itemCode + ": " + itemError);
            record.setErrorSql(item.getErrorSql() == null ? "" : item.getErrorSql());
            record.setChecksum(item.getChecksum() == null ? "" : item.getChecksum());
            runItems.add(record);
        }
        final int taskId = task.getId();
        AppExecutor.runAsync(() -> {
            long started = System.nanoTime();
            log.info("Migration run persistence started: taskId={}, rows={}, thread={}",
                    taskId, runItems.size(), Thread.currentThread().getName());
            String verifySummaryJson = encodeVerifySummary(task);
            task.setInfo(verifySummaryJson);
            LocalDbRepository.updateMigrationTaskRunInfo(
                    taskId, startTime, endTime, countsJson, verifySummaryJson);
            LocalDbRepository.deleteMigrationTaskRunItemsByTask(taskId);
            LocalDbRepository.createMigrationTaskRunItems(runItems);
            log.info("Migration run persistence finished: taskId={}, rows={}, elapsedMs={}",
                    taskId, runItems.size(), elapsedMillis(started));
        });
    }

    /** 任务定义变更后重置运行状态：树/详情展示与新建任务一致（未开始、无运行记录）。 */
    public static void resetRunState(MigrationTask task) {
        resetRunStateUi(task);
        if (task == null) {
            return;
        }
        task.setInfo("");
        LocalDbRepository.updateMigrationTaskRunInfo(
                task.getId(), "", "", task.getRunCountsJson(), "");
    }

    /** 仅更新 FX 可见状态；SQLite 的 run-info 写入可由保存线程单独完成。 */
    public static void resetRunStateUi(MigrationTask task) {
        resetRunStateUi(task, true);
    }

    public static void resetRunStateUi(MigrationTask task, boolean clearRunItems) {
        if (task == null) {
            return;
        }
        task.setRunState(MigrationTask.RunState.IDLE);
        task.setLastRunResult(MigrationTask.RunResult.NONE);
        task.setLastStartTime("");
        task.setLastEndTime("");
        String objectTotals = MigrationTask.objectTotalsOnly(task.getRunCountsJson());
        task.setRunCountsJson(objectTotals);
        resetVerifyStateUi(task);
        if (clearRunItems) {
            task.getRunItems().clear();
        }
    }

    // ==================================================================
    // 明细行维护（FX 线程；重复对象名场景下按出现次序一一对应）
    // ==================================================================

    /** onItemStart：首个对象名相同且仍 PENDING 的行 → RUNNING + 开始时间。 */
    private static void markItemRunning(MigrationTask task, String objectName) {
        for (MigrationRunItem item : task.getRunItems()) {
            if (item.getStatus() == MigrationRunItem.Status.PENDING
                    && Objects.equals(item.getName(), objectName)) {
                item.setStatus(MigrationRunItem.Status.RUNNING);
                item.setStartTime(LocalDateTime.now().format(RUN_ITEM_TIME_FORMAT));
                item.setStartMillis(System.currentTimeMillis());
                return;
            }
        }
    }

    /**
     * onItemDone：写入状态/结束时间/行数/速度/错误信息。
     * 行数=源表行数（实时统计值，未知保持 -1）；迁移行数=实际复制行数。
     */
    private static void applyItemResult(MigrationTask task, TableMigrationService.ItemResult result) {
        if (result == null || result.object() == null) {
            return;
        }
        MigrationRunItem target = findRunItem(task, result.object());
        if (target == null) {
            return;
        }
        switch (result.status()) {
            case SUCCESS -> target.setStatus(MigrationRunItem.Status.SUCCESS);
            case FAILED -> target.setStatus(MigrationRunItem.Status.FAILED);
        }
        target.setEndTime(LocalDateTime.now().format(RUN_ITEM_TIME_FORMAT));
        target.setEndMillis(System.currentTimeMillis());
        target.setDurationMillis(target.getEndMillis() - target.getStartMillis());
        target.setCopiedRowsLive(result.rowsCopied());
        if (target.getSourceRowsLive() >= 0) {
            target.setRows(target.getSourceRowsLive());
        }
        target.setMigratedRows(result.rowsCopied());
        target.setErrorMessage(result.message() == null ? "" : result.message());
        target.setErrorSql(result.errorSql() == null ? "" : result.errorSql());
        target.setErrorCode(result.errorCode() == null ? "" : result.errorCode());
        target.setSpeed(computeSpeed(result.rowsCopied(), target.getStartMillis(), target.getEndMillis()));
        long totalRows = target.getRows();
        if (totalRows > 0) {
            target.setProgress(Math.min(100.0, result.rowsCopied() * 100.0 / totalRows));
        } else if (result.status() == TableMigrationService.ItemStatus.SUCCESS) {
            target.setProgress(100.0);
        } else {
            target.setProgress(0.0);
        }
    }

    /** 按对象名 + kind 匹配明细行：优先 RUNNING 行，无则退回首个 PENDING 行。 */
    private static MigrationRunItem findRunItem(MigrationTask task, MigrationObjectRef object) {
        if (object == null) {
            return null;
        }
        MigrationRunItem pendingFallback = null;
        for (MigrationRunItem item : task.getRunItems()) {
            if (item.getKind() != object.kind() || !Objects.equals(item.getName(), object.name())) {
                continue;
            }
            if (item.getStatus() == MigrationRunItem.Status.RUNNING) {
                return item;
            }
            if (pendingFallback == null && item.getStatus() == MigrationRunItem.Status.PENDING) {
                pendingFallback = item;
            }
        }
        return pendingFallback;
    }

    /** 校验回调匹配明细行：迁移对象已完成，状态已是 SUCCESS/FAILED，优先匹配同名已完成行。 */
    private static MigrationRunItem.VerifyState parseVerifyState(String state, String summary) {
        if (state != null && !state.isBlank()) {
            try {
                MigrationRunItem.VerifyState parsed = MigrationRunItem.VerifyState.valueOf(state);
                return parsed == MigrationRunItem.VerifyState.VERIFYING
                        ? MigrationRunItem.VerifyState.NONE : parsed;
            } catch (IllegalArgumentException ignored) {
                // fall through to summary-based fallback
            }
        }
        if (summary != null) {
            if (summary.equals(I18n.t("migration.verify.pass", "通过"))
                    || summary.equals(I18n.t("migration.verify.rows_match", "行数一致"))
                    || summary.equals(I18n.t("migration.verify.default_pass", "默认通过"))) {
                return MigrationRunItem.VerifyState.PASSED;
            }
            if (summary.equals(I18n.t("migration.verify.row_mismatch", "行数不符"))
                    || summary.equals(I18n.t("migration.verify.data_mismatch", "数据不符"))
                    || summary.equals(I18n.t("migration.verify.failed", "校验失败"))) {
                return MigrationRunItem.VerifyState.FAILED;
            }
        }
        return MigrationRunItem.VerifyState.NONE;
    }

    private static void resetVerifyStateUi(MigrationTask task) {
        task.setVerifyRunning(false);
        task.setVerifyDone(0);
        task.setVerifyTotal(0);
        task.setVerifyStartMillis(0);
        task.setVerifyElapsedMillis(0);
    }

    private static String encodeVerifySummary(MigrationTask task) {
        org.json.JSONObject obj = new org.json.JSONObject();
        obj.put("verifyElapsed", task.getVerifyElapsedMillis());
        obj.put("verifyStart", task.getVerifyStartMillis());
        obj.put("verifyDone", task.getVerifyDone());
        obj.put("verifyTotal", task.getVerifyTotal());
        return obj.toString();
    }

    private static void restoreVerifySummaryFromInfo(MigrationTask task) {
        String info = task.getInfo();
        if (info == null || info.isBlank()) return;
        try {
            org.json.JSONObject obj = new org.json.JSONObject(info);
            if (obj.has("verifyElapsed")) {
                task.setVerifyElapsedMillis(obj.optLong("verifyElapsed", 0L));
                task.setVerifyStartMillis(obj.optLong("verifyStart", 0L));
            }
            if (obj.has("verifyTotal")) {
                task.setVerifyTotal(obj.optInt("verifyTotal", 0));
            }
            if (obj.has("verifyDone")) {
                task.setVerifyDone(obj.optInt("verifyDone", 0));
            }
        } catch (Exception ignored) {
            // 非 JSON 的旧备注信息忽略
        }
    }

    private static void finishVerifyUi(MigrationTask task, long elapsedMillis, boolean cancelled) {
        task.setVerifyRunning(false);
        if (elapsedMillis >= 0) {
            task.setVerifyElapsedMillis(elapsedMillis);
        }
        for (MigrationRunItem item : task.getRunItems()) {
            if (item.getVerifyState() == MigrationRunItem.VerifyState.VERIFYING) {
                // 结束或取消时仍未出最终结论的行回退显示原迁移状态
                item.setVerifyState(MigrationRunItem.VerifyState.NONE);
            }
        }
    }

    private static MigrationRunItem findVerifyRunItem(MigrationTask task, MigrationObjectRef object) {
        if (object == null) {
            return null;
        }
        MigrationRunItem first = null;
        for (MigrationRunItem item : task.getRunItems()) {
            if (item.getKind() != object.kind() || !Objects.equals(item.getName(), object.name())) {
                continue;
            }
            if (item.getStatus() == MigrationRunItem.Status.SUCCESS
                    || item.getStatus() == MigrationRunItem.Status.FAILED) {
                return item;
            }
            if (first == null) first = item;
        }
        return first;
    }

    /** 停止后未完成的明细行（PENDING/RUNNING）置为 CANCELLED。 */
    private static void markUnfinishedItemsCancelled(MigrationTask task) {
        for (MigrationRunItem item : task.getRunItems()) {
            if (item.getStatus() == MigrationRunItem.Status.PENDING
                    || item.getStatus() == MigrationRunItem.Status.RUNNING) {
                item.setStatus(MigrationRunItem.Status.CANCELLED);
            }
        }
    }

    /** 复制速度（行/秒）：有行数且起止毫秒已知时计算，否则 -1。 */
    public static long computeSpeed(long rows, long startMillis, long endMillis) {
        if (rows <= 0 || startMillis <= 0 || endMillis <= 0) {
            return -1;
        }
        return rows * 1000 / Math.max(1, endMillis - startMillis);
    }
}
