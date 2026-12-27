package com.dbboys.service.migration;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.service.migration.TablePairComparator.Digest;
import com.dbboys.service.migration.type.TypeMapper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * 独立后置校验阶段：全部迁移完成后在常驻校验 worker 上执行，worker 的连接与 Statement
 * 跨行数阶段和数据阶段全程复用；行数结论全部发出并经闸门放行后才开始数据校验。
 */
final class TablePostVerifier {
    private static final Logger log = LogManager.getLogger(TablePostVerifier.class);

    record TablePlan(MigrationObjectRef table,
                     String sourceTableSql, String targetTableSql,
                     String[] columnNames,
                     TypeMapper.GenericType[] types,
                     long copiedRows, boolean skipDefaultPass,
                     long initialSourceCount) {}

    interface Connections {
        Connection openSource(MigrationObjectRef table) throws Exception;
        Connection openTarget() throws Exception;
        void close(Connection conn);
        default void trackStatement(Statement stmt) {}
        default void untrackStatement(Statement stmt) {}
    }

    private record RowOutcome(long sourceCount, long targetCount, boolean matched, String error) {}

    private TablePostVerifier() {
    }

    static boolean isVerifySkipped(MigrationObjectRef table, Set<String> maskTables) {
        boolean hasWhere = table != null && table.where() != null && !table.where().isBlank();
        return hasWhere || TableMigrationService.isMaskTableSelected(maskTables, table);
    }

    static void run(List<TablePlan> plans, boolean verifyRows, boolean verifyData,
                    int parallelWorkers, Connections connections,
                    TableMigrationService.ProgressListener listener,
                    BooleanSupplier cancelled) {
        if (plans == null || plans.isEmpty() || (!verifyRows && !verifyData)) {
            return;
        }
        List<TablePlan> eligible = new ArrayList<>();
        List<TablePlan> skippedPlans = new ArrayList<>();
        for (TablePlan plan : plans) {
            if (plan == null || plan.table() == null) continue;
            if (plan.skipDefaultPass()) skippedPlans.add(plan);
            else eligible.add(plan);
        }
        long verifyStartedMillis = System.currentTimeMillis();
        java.util.concurrent.atomic.AtomicInteger finalDone = new java.util.concurrent.atomic.AtomicInteger(0);
        if (listener != null) listener.onVerifyStart(eligible.size(), verifyStartedMillis);
        for (TablePlan plan : skippedPlans) {
            notifyResult(listener, plan.table(),
                    I18n.t("migration.verify.default_pass", "默认通过"),
                    I18n.t("migration.verify.skip_reason", "含 WHERE 条件或脱敏，跳过校验，默认通过"),
                    true, true, finalDone.get(), eligible.size());
        }
        if (eligible.isEmpty()) {
            if (listener != null) {
                listener.onVerifyFinish(System.currentTimeMillis() - verifyStartedMillis, cancelled.getAsBoolean());
            }
            return;
        }

        int workers = Math.max(1, Math.min(parallelWorkers, eligible.size()));
        java.util.concurrent.ConcurrentLinkedQueue<TablePlan> rowQueue =
                new java.util.concurrent.ConcurrentLinkedQueue<>();
        rowQueue.addAll(verifyRows ? eligible : List.of());
        java.util.concurrent.ConcurrentLinkedQueue<TablePlan> dataQueue =
                new java.util.concurrent.ConcurrentLinkedQueue<>();
        Map<MigrationObjectRef, RowOutcome> rowOutcomes = Collections.synchronizedMap(new HashMap<>());
        CountDownLatch rowDoneLatch = new CountDownLatch(workers);
        CountDownLatch rowReleaseLatch = new CountDownLatch(1);
        AtomicBoolean proceedData = new AtomicBoolean(false);

        ExecutorService pool = Executors.newFixedThreadPool(workers, r -> {
            Thread t = new Thread(r, "migration-verify");
            t.setDaemon(true);
            return t;
        });
        List<Future<?>> futures = new ArrayList<>();
        boolean failed = false;
        logToListener(listener, I18n.t("migration.verify.after_migration_start", "全部迁移任务完成，开始校验"));
        if (verifyRows) {
            logToListener(listener, I18n.t("migration.verify.row_start", "开始行数校验") + ": " + eligible.size());
        }

        try {
            for (int w = 0; w < workers; w++) {
                futures.add(pool.submit(() -> {
                    boolean counted = false;
                    try (WorkerConns conns = new WorkerConns(connections, cancelled)) {
                        if (verifyRows) {
                            try {
                                TablePlan plan;
                                while (!cancelled.getAsBoolean() && (plan = rowQueue.poll()) != null) {
                                    long srcCount, tgtCount;
                                    try {
                                        srcCount = plan.initialSourceCount() >= 0
                                                ? plan.initialSourceCount()
                                                : conns.source(plan.table()).count(plan.sourceTableSql());
                                        tgtCount = conns.target().count(plan.targetTableSql());
                                    } catch (Exception e) {
                                        if (cancelled.getAsBoolean()) break;
                                        rowOutcomes.put(plan.table(), new RowOutcome(-1, -1, false,
                                                TablePairComparator.errorText(e)));
                                        notifyResult(listener, plan.table(), I18n.t("migration.verify.failed", "校验失败"),
                                                "行数统计失败: " + TablePairComparator.errorText(e),
                                                true, false, finalDone.incrementAndGet(), eligible.size());
                                        continue;
                                    }
                                    boolean matched = srcCount == tgtCount;
                                    rowOutcomes.put(plan.table(), new RowOutcome(srcCount, tgtCount, matched, null));
                                    String detail = "源行数=" + srcCount + ", 目标行数=" + tgtCount
                                            + ", 本次迁移行数=" + plan.copiedRows();
                                    // 每查完一张立即发结果回调：小表/0 行表不再等大表结束才显示
                                    if (!matched) {
                                        notifyResult(listener, plan.table(), I18n.t("migration.verify.row_mismatch", "行数不符"),
                                                detail, true, false, finalDone.incrementAndGet(), eligible.size());
                                    } else if (!verifyData) {
                                        notifyResult(listener, plan.table(), I18n.t("migration.verify.rows_match", "行数一致"),
                                                detail, true, true, finalDone.incrementAndGet(), eligible.size());
                                    } else {
                                        notifyResult(listener, plan.table(), I18n.t("migration.verify.rows_match", "行数一致"),
                                                detail, false, true, finalDone.get(), eligible.size());
                                    }
                                }
                            } finally {
                                counted = true;
                                rowDoneLatch.countDown();
                            }
                        } else {
                            counted = true;
                            rowDoneLatch.countDown();
                        }

                        awaitLatch(rowReleaseLatch, cancelled);
                        if (proceedData.get() && !cancelled.getAsBoolean()) {
                            TablePlan plan;
                            while (!cancelled.getAsBoolean() && (plan = dataQueue.poll()) != null) {
                                try {
                                    TablePairComparator.FieldHints hints = sharedFieldHints(conns, plan);
                                    Digest src = conns.source(plan.table())
                                            .digest(plan.sourceTableSql(), plan.columnNames(), plan.types(), hints);
                                    Digest tgt = conns.target()
                                            .digest(plan.targetTableSql(), plan.columnNames(), plan.types(), hints);
                                    boolean matched = src.sameAs(tgt);
                                    notifyResult(listener, plan.table(), matched
                                                    ? I18n.t("migration.verify.pass", "通过")
                                                    : I18n.t("migration.verify.data_mismatch", "数据不符"),
                                            formatDataDetail(src, tgt, plan, rowOutcomes.get(plan.table())),
                                            true, matched, finalDone.incrementAndGet(), eligible.size());
                                } catch (Exception e) {
                                    if (cancelled.getAsBoolean()) break;
                                    notifyResult(listener, plan.table(), I18n.t("migration.verify.failed", "校验失败"),
                                            "数据校验失败: " + TablePairComparator.errorText(e),
                                            true, false, finalDone.incrementAndGet(), eligible.size());
                                }
                            }
                        }
                    } catch (Exception outer) {
                        log.debug("Verify worker ended with outer error: {}", outer.getMessage());
                    } finally {
                        if (!counted) rowDoneLatch.countDown();
                    }
                    return null;
                }));
            }

            awaitLatch(rowDoneLatch, cancelled);
            if (verifyRows) {
                logToListener(listener, I18n.t("migration.verify.row_done", "行数校验完成"));
            }

            int dataCount = 0;
            if (verifyData && !cancelled.getAsBoolean()) {
                for (TablePlan plan : eligible) {
                    RowOutcome ro = rowOutcomes.get(plan.table());
                    if (!verifyRows || (ro != null && ro.matched())) {
                        dataQueue.add(plan);
                        dataCount++;
                    }
                }
            }
            boolean runData = verifyData && !cancelled.getAsBoolean() && dataCount > 0;
            proceedData.set(runData);
            if (runData) {
                logToListener(listener, I18n.t("migration.verify.data_start", "开始数据校验") + ": " + dataCount);
            }
            rowReleaseLatch.countDown();
            awaitFutures(futures, cancelled);
            if (runData && !cancelled.getAsBoolean()) {
                logToListener(listener, I18n.t("migration.verify.data_done", "数据校验完成"));
            }
        } catch (Exception e) {
            failed = true;
            throwIfRuntime(e);
        } finally {
            rowReleaseLatch.countDown();
            if (failed) pool.shutdownNow();
            else pool.shutdown();
            if (listener != null) {
                listener.onVerifyFinish(System.currentTimeMillis() - verifyStartedMillis,
                        cancelled.getAsBoolean());
            }
        }
    }

    private static void throwIfRuntime(Exception e) {
        // 校验结果异常不阻断已完成的迁移：记录日志即可
        log.warn("Post-migration verification finished with error: {}", e.getMessage(), e);
    }

    private static void awaitLatch(CountDownLatch latch, BooleanSupplier cancelled) {
        try {
            while (!latch.await(200, TimeUnit.MILLISECONDS)) {
                if (cancelled != null && cancelled.getAsBoolean()) return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void awaitFutures(List<Future<?>> futures, BooleanSupplier cancelled) {
        for (Future<?> f : futures) {
            try {
                while (true) {
                    try {
                        f.get(500, TimeUnit.MILLISECONDS);
                        break;
                    } catch (java.util.concurrent.TimeoutException timeout) {
                        if (cancelled != null && cancelled.getAsBoolean()) break;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception ignored) {
                // worker 内部已兜底，取消时不向外抛出
            }
        }
    }

    /**
     * 计算源/目标共享的 FieldHints（mergeFieldHints 统一工厂），两侧按各自 types 取值但共享
     * 时间精度上限与 INTERVAL 归一标志，与手动比对服务 TableCompareService 共用同一 hints 口径。
     */
    private static TablePairComparator.FieldHints sharedFieldHints(WorkerConns conns, TablePlan plan) {
        try {
            TablePairComparator.SideColumnProfile src = conns.source(plan.table())
                    .columnProfile(plan.sourceTableSql(), plan.columnNames());
            TablePairComparator.SideColumnProfile tgt = conns.target()
                    .columnProfile(plan.targetTableSql(), plan.columnNames());
            return TablePairComparator.mergeFieldHints(src, tgt);
        } catch (Exception e) {
            log.debug("Shared field hints lookup failed for {}, fallback to per-side hints: {}",
                    plan.table() == null ? "-" : plan.table().displayName(), e.getMessage());
            return null;
        }
    }

    private static String formatDataDetail(Digest src, Digest tgt, TablePlan plan, RowOutcome rc) {
        StringBuilder detail = new StringBuilder();
        detail.append("源摘要 count/sum/xor=").append(src.count()).append('/')
                .append(src.sum()).append('/').append(src.xor());
        detail.append("\n目标摘要 count/sum/xor=").append(tgt.count()).append('/')
                .append(tgt.sum()).append('/').append(tgt.xor());
        detail.append("\n本次迁移行数=").append(plan.copiedRows());
        if (rc != null) {
            detail.append("\n源行数=").append(rc.sourceCount())
                    .append(", 目标行数=").append(rc.targetCount());
        }
        return detail.toString();
    }

    // 保留给既有单元测试调用的薄委托
    static int[] resolveColumnIndexes(java.sql.ResultSetMetaData md, String[] names) throws java.sql.SQLException {
        return TablePairComparator.resolveColumnIndexes(md, names);
    }

    static Digest digestResultSet(ResultSet rs, TypeMapper.GenericType[] types) throws Exception {
        return TablePairComparator.digestResultSet(rs, types);
    }

    static Digest digestResultSet(ResultSet rs, int[] colIndexes, TypeMapper.GenericType[] types) throws Exception {
        return TablePairComparator.digestResultSet(rs, colIndexes, types);
    }

    static Digest digestResultSet(ResultSet rs, int[] colIndexes, TypeMapper.GenericType[] types,
                                  TablePairComparator.FieldHints hints) throws Exception {
        return TablePairComparator.digestResultSet(rs, colIndexes, types, hints);
    }

    private static void notifyResult(TableMigrationService.ProgressListener listener,
                                     MigrationObjectRef table, String summary, String detail,
                                     boolean finalResult, boolean passed,
                                     int doneCount, int totalCount) {
        TableMigrationService.logFile("Table verify result table="
                + (table == null ? "-" : table.displayName()) + " summary=" + summary
                + " detail=" + (detail == null ? "" : detail.replace("\n", " | ")));
        if (listener != null) {
            listener.onTableVerify(table, summary, detail, finalResult, passed, doneCount, totalCount);
        }
    }

    private static void logToListener(TableMigrationService.ProgressListener listener, String line) {
        if (listener != null) TableMigrationService.log(listener, line);
    }

    /** 对连接缓存 Statement 的封装：源连接按分组复用、目标连接单条复用，Statement 跨查询与跨阶段复用。 */
    private static final class WorkerConns implements AutoCloseable {
        private final Connections factory;
        private final BooleanSupplier cancelled;
        private Connection srcConn;
        private String srcKey;
        private TablePairComparator.SideRunner srcRunner;
        private Connection tgtConn;
        private TablePairComparator.SideRunner tgtRunner;

        WorkerConns(Connections factory, BooleanSupplier cancelled) {
            this.factory = factory;
            this.cancelled = cancelled;
        }

        TablePairComparator.SideRunner source(MigrationObjectRef table) throws Exception {
            String key = String.valueOf(table.catalog()) + '\u0000' + String.valueOf(table.schema());
            if (srcRunner != null && !key.equals(srcKey)) {
                closeSource();
            }
            if (srcRunner == null) {
                srcConn = factory.openSource(table);
                srcKey = key;
                srcRunner = new TablePairComparator.SideRunner(srcConn,
                        factory::trackStatement, factory::untrackStatement, cancelled);
            }
            return srcRunner;
        }

        TablePairComparator.SideRunner target() throws Exception {
            if (tgtRunner == null) {
                tgtConn = factory.openTarget();
                tgtRunner = new TablePairComparator.SideRunner(tgtConn,
                        factory::trackStatement, factory::untrackStatement, cancelled);
            }
            return tgtRunner;
        }

        private void closeSource() {
            if (srcRunner != null) {
                srcRunner.close();
                srcRunner = null;
            }
            if (srcConn != null) {
                factory.close(srcConn);
                srcConn = null;
            }
        }

        private void closeTarget() {
            if (tgtRunner != null) {
                tgtRunner.close();
                tgtRunner = null;
            }
            if (tgtConn != null) {
                factory.close(tgtConn);
                tgtConn = null;
            }
        }

        @Override
        public void close() {
            closeSource();
            closeTarget();
        }
    }
}
