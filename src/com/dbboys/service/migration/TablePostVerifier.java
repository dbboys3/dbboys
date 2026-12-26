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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 独立后置校验阶段：在全部迁移任务（含视图）完成、原迁移连接关闭后执行。
 * 行数校验阶段整阶段完成后再进入数据校验阶段；校验 worker 使用独立连接并在 worker 内复用。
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
        for (TablePlan plan : plans) {
            if (plan == null || plan.table() == null) continue;
            if (plan.skipDefaultPass()) {
                notifyResult(listener, plan.table(),
                        I18n.t("migration.verify.default_pass", "默认通过"),
                        I18n.t("migration.verify.skip_reason", "含 WHERE 条件或脱敏，跳过校验，默认通过"));
            } else {
                eligible.add(plan);
            }
        }
        if (eligible.isEmpty()) {
            return;
        }

        Map<MigrationObjectRef, RowOutcome> rowOutcomes = new HashMap<>();

        if (verifyRows && !cancelled.getAsBoolean()) {
            logToListener(listener, I18n.t("migration.verify.after_migration_start", "全部迁移任务完成，开始校验"));
            logToListener(listener, I18n.t("migration.verify.row_start", "开始行数校验") + ": " + eligible.size());
            Map<MigrationObjectRef, RowOutcome> outcomes =
                    runRowCountPhase(eligible, parallelWorkers, connections, cancelled);
            rowOutcomes.putAll(outcomes);
            for (TablePlan plan : eligible) {
                RowOutcome outcome = outcomes.get(plan.table());
                if (outcome == null) continue;
                if (outcome.error() != null) {
                    notifyResult(listener, plan.table(), I18n.t("migration.verify.failed", "校验失败"),
                            "行数统计失败: " + outcome.error());
                } else {
                    notifyResult(listener, plan.table(), outcome.matched()
                                    ? I18n.t("migration.verify.rows_match", "行数一致")
                                    : I18n.t("migration.verify.row_mismatch", "行数不符"),
                            "源行数=" + outcome.sourceCount() + ", 目标行数=" + outcome.targetCount()
                                    + ", 本次迁移行数=" + plan.copiedRows());
                }
            }
            logToListener(listener, I18n.t("migration.verify.row_done", "行数校验完成"));
        }

        if (verifyData && !cancelled.getAsBoolean()) {
            List<TablePlan> dataPlans = new ArrayList<>();
            for (TablePlan plan : plans) {
                if (plan == null || plan.skipDefaultPass()) continue;
                RowOutcome ro = rowOutcomes.get(plan.table());
                if (verifyRows && (ro == null || !ro.matched())) continue;
                dataPlans.add(plan);
            }
            if (dataPlans.isEmpty()) return;
            logToListener(listener, I18n.t("migration.verify.data_start", "开始数据校验") + ": " + dataPlans.size());
            runDataPhase(dataPlans, rowOutcomes, parallelWorkers, connections, listener, cancelled);
            logToListener(listener, I18n.t("migration.verify.data_done", "数据校验完成"));
        }
    }

    private static Map<MigrationObjectRef, RowOutcome> runRowCountPhase(
            List<TablePlan> eligible, int parallelWorkers,
            Connections connections, BooleanSupplier cancelled) {
        ConcurrentLinkedQueue<TablePlan> queue = new ConcurrentLinkedQueue<>(eligible);
        Map<MigrationObjectRef, RowOutcome> outcomes = java.util.Collections.synchronizedMap(new HashMap<>());
        int workers = Math.max(1, Math.min(parallelWorkers, eligible.size()));
        List<Callable<Void>> tasks = new ArrayList<>();
        for (int w = 0; w < workers; w++) {
            tasks.add(() -> {
                try (WorkerConns conns = new WorkerConns(connections)) {
                    TablePlan plan;
                    while (!cancelled.getAsBoolean() && (plan = queue.poll()) != null) {
                        try {
                            long srcCount = plan.initialSourceCount() >= 0
                                    ? plan.initialSourceCount()
                                    : queryCount(conns.source(plan.table()), plan.sourceTableSql(), connections);
                            long tgtCount = queryCount(conns.target(), plan.targetTableSql(), connections);
                            outcomes.put(plan.table(), new RowOutcome(srcCount, tgtCount, srcCount == tgtCount, null));
                        } catch (Exception e) {
                            if (cancelled.getAsBoolean()) break;
                            outcomes.put(plan.table(), new RowOutcome(-1, -1, false, errorText(e)));
                        }
                    }
                } catch (Exception e) {
                    log.debug("Row count worker connections closed with error: {}", e.getMessage());
                }
                return null;
            });
        }
        invokeAllQuietly(tasks);
        return outcomes;
    }

    private static void runDataPhase(
            List<TablePlan> dataPlans, Map<MigrationObjectRef, RowOutcome> rowOutcomes,
            int parallelWorkers, Connections connections,
            TableMigrationService.ProgressListener listener, BooleanSupplier cancelled) {
        ConcurrentLinkedQueue<TablePlan> queue = new ConcurrentLinkedQueue<>(dataPlans);
        int workers = Math.max(1, Math.min(parallelWorkers, dataPlans.size()));
        List<Callable<Void>> tasks = new ArrayList<>();
        for (int w = 0; w < workers; w++) {
            tasks.add(() -> {
                try (WorkerConns conns = new WorkerConns(connections)) {
                    TablePlan plan;
                    while (!cancelled.getAsBoolean() && (plan = queue.poll()) != null) {
                        try {
                            // 同一 worker 对同一张表连续算完源、目标摘要，不存在单边缺失
                            String srcSql = "SELECT * FROM " + plan.sourceTableSql();
                            Digest src = digestQuery(conns.source(plan.table()), srcSql, plan.columnNames(),
                                    plan.types(), connections);
                            String tgtSql = "SELECT * FROM " + plan.targetTableSql();
                            Digest tgt = digestQuery(conns.target(), tgtSql, plan.columnNames(),
                                    plan.types(), connections);
                            boolean matched = src.sameAs(tgt);
                            String summary = matched
                                    ? I18n.t("migration.verify.pass", "通过")
                                    : I18n.t("migration.verify.data_mismatch", "数据不符");
                            String detail = formatDataDetail(src, tgt, plan, rowOutcomes.get(plan.table()));
                            notifyResult(listener, plan.table(), summary, detail);
                        } catch (Exception e) {
                            if (cancelled.getAsBoolean()) break;
                            String summary = I18n.t("migration.verify.failed", "校验失败");
                            notifyResult(listener, plan.table(), summary, "数据校验失败: " + errorText(e));
                        }
                    }
                } catch (Exception e) {
                    log.debug("Data verify worker connections closed with error: {}", e.getMessage());
                }
                return null;
            });
        }
        invokeAllQuietly(tasks);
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

    private static void invokeAllQuietly(List<Callable<Void>> tasks) {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size(), r -> {
            Thread t = new Thread(r, "migration-verify");
            t.setDaemon(true);
            return t;
        });
        try {
            pool.invokeAll(tasks);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
    }

    private static void commitBeforeVerify(Connection conn) throws Exception {
        if (!conn.getAutoCommit()) conn.commit();
    }

    private static long queryCount(Connection conn, String tableSql,
                                   Connections connections) throws Exception {
        if (conn == null) throw new java.sql.SQLException("connection is closed");
        commitBeforeVerify(conn);
        Statement stmt = conn.createStatement();
        connections.trackStatement(stmt);
        try {
            return TablePairComparator.countOnStatement(stmt, tableSql);
        } finally {
            connections.untrackStatement(stmt);
            try { stmt.close(); } catch (Exception ignored) {}
        }
    }

    private static Digest digestQuery(Connection conn, String sql, String[] columnNames,
                                      TypeMapper.GenericType[] types, Connections connections)
            throws Exception {
        if (conn == null) throw new java.sql.SQLException("connection is closed");
        commitBeforeVerify(conn);
        Statement stmt = conn.createStatement();
        connections.trackStatement(stmt);
        try {
            return TablePairComparator.digestOnStatement(stmt, sql, columnNames, types);
        } finally {
            connections.untrackStatement(stmt);
            try { stmt.close(); } catch (Exception ignored) {}
        }
    }

    // 以下静态方法保留为公共引擎的薄委托，兼容既有单元测试调用点
    static int[] resolveColumnIndexes(java.sql.ResultSetMetaData md, String[] names) throws java.sql.SQLException {
        return TablePairComparator.resolveColumnIndexes(md, names);
    }

    static Digest digestResultSet(ResultSet rs, TypeMapper.GenericType[] types) throws Exception {
        return TablePairComparator.digestResultSet(rs, types);
    }

    static Digest digestResultSet(ResultSet rs, int[] colIndexes, TypeMapper.GenericType[] types) throws Exception {
        return TablePairComparator.digestResultSet(rs, colIndexes, types);
    }

    private static String errorText(Exception e) {
        String msg = e.getMessage();
        return msg == null || msg.isBlank() ? e.getClass().getSimpleName() : msg;
    }

    private static void notifyResult(TableMigrationService.ProgressListener listener,
                                     MigrationObjectRef table, String summary, String detail) {
        TableMigrationService.logFile("Table verify result table="
                + (table == null ? "-" : table.displayName()) + " summary=" + summary
                + " detail=" + (detail == null ? "" : detail.replace("\n", " | ")));
        if (listener != null) listener.onTableVerify(table, summary, detail);
    }

    private static void logToListener(TableMigrationService.ProgressListener listener, String line) {
        if (listener != null) TableMigrationService.log(listener, line);
    }

    private static final class WorkerConns implements AutoCloseable {
        private final Connections factory;
        private Connection srcConn;
        private String srcKey;
        private Connection tgtConn;

        WorkerConns(Connections factory) {
            this.factory = factory;
        }

        Connection source(MigrationObjectRef table) throws Exception {
            String key = String.valueOf(table.catalog()) + '\u0000' + String.valueOf(table.schema());
            if (srcConn != null && !key.equals(srcKey)) {
                factory.close(srcConn);
                srcConn = null;
            }
            if (srcConn == null) {
                srcConn = factory.openSource(table);
                srcKey = key;
            }
            return srcConn;
        }

        Connection target() throws Exception {
            if (tgtConn == null) tgtConn = factory.openTarget();
            return tgtConn;
        }

        @Override
        public void close() {
            if (srcConn != null) {
                factory.close(srcConn);
                srcConn = null;
            }
            if (tgtConn != null) {
                factory.close(tgtConn);
                tgtConn = null;
            }
        }
    }
}
