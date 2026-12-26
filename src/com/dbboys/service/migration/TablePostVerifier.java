package com.dbboys.service.migration;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.service.migration.type.TypeMapper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Blob;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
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
    private static final int FETCH_SIZE = 1000;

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

    record Digest(long count, long sum, long xor) {
        boolean sameAs(Digest o) {
            return o != null && count == o.count && sum == o.sum && xor == o.xor;
        }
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
        String sql = "SELECT COUNT(*) FROM " + tableSql;
        Statement stmt = conn.createStatement();
        connections.trackStatement(stmt);
        try {
            try (ResultSet rs = stmt.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : -1;
            }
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
            try { stmt.setFetchSize(FETCH_SIZE); } catch (Exception ignored) {}
            try (ResultSet rs = stmt.executeQuery(sql)) {
                int[] colIndexes = resolveColumnIndexes(rs.getMetaData(), columnNames);
                return digestResultSet(rs, colIndexes, types);
            }
        } finally {
            connections.untrackStatement(stmt);
            try { stmt.close(); } catch (Exception ignored) {}
        }
    }

    /** 按列名（忽略大小写）解析实际列下标（0 基）；避免显式列名 SQL 在不同会话 SQLMODE 下的折叠/引号陷阱。 */
    static int[] resolveColumnIndexes(java.sql.ResultSetMetaData md, String[] names) throws java.sql.SQLException {
        Map<String, Integer> byName = new HashMap<>();
        for (int c = 1; c <= md.getColumnCount(); c++) {
            String cn = md.getColumnName(c);
            if (cn != null) byName.putIfAbsent(cn.toUpperCase(Locale.ROOT), c - 1);
        }
        int[] result = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            Integer pos = names[i] == null ? null : byName.get(names[i].toUpperCase(Locale.ROOT));
            if (pos == null) throw new java.sql.SQLException("verify column not found in result set: " + names[i]);
            result[i] = pos;
        }
        return result;
    }

    static Digest digestResultSet(ResultSet rs, TypeMapper.GenericType[] types) throws Exception {
        int[] identity = new int[types.length];
        for (int i = 0; i < identity.length; i++) identity[i] = i;
        return digestResultSet(rs, identity, types);
    }

    private static Digest digestResultSet(ResultSet rs, int[] colIndexes, TypeMapper.GenericType[] types) throws Exception {
        long count = 0, sum = 0, xor = 0;
        MessageDigest md = MessageDigest.getInstance("MD5");
        while (rs.next()) {
            for (int i = 0; i < types.length; i++) {
                int col = colIndexes[i] + 1;
                TypeMapper.GenericType gt = types[i] == null ? TypeMapper.GenericType.OTHER : types[i];
                switch (gt) {
                    case TINYINT, SMALLINT, INTEGER, BIGINT, DECIMAL, FLOAT, DOUBLE -> {
                        BigDecimal bd;
                        try {
                            bd = rs.getBigDecimal(col);
                        } catch (Exception e) {
                            bd = null;
                        }
                        if (bd == null) {
                            String s = rs.getString(col);
                            if (s != null) {
                                try { bd = new BigDecimal(s.trim()); } catch (Exception ignored) {}
                            }
                        }
                        String v = bd == null ? null : normalizeDecimal(bd);
                        updateField(md, v == null ? null : v.getBytes(StandardCharsets.UTF_8));
                    }
                    case BOOLEAN -> {
                        Object o = rs.getObject(col);
                        String v = null;
                        if (o instanceof Boolean b) {
                            v = b ? "1" : "0";
                        } else if (o instanceof Number n) {
                            v = n.longValue() == 0 ? "0" : "1";
                        } else if (o != null) {
                            String s = o.toString().trim();
                            v = ("true".equalsIgnoreCase(s) || "t".equalsIgnoreCase(s)
                                    || "1".equals(s) || "yes".equalsIgnoreCase(s)) ? "1" : "0";
                        }
                        updateField(md, v == null ? null : v.getBytes(StandardCharsets.UTF_8));
                    }
                    case DATE, DATETIME, TIMESTAMP -> {
                        Timestamp ts = rs.getTimestamp(col);
                        String v = ts == null ? null : formatTimestamp(ts);
                        updateField(md, v == null ? null : v.getBytes(StandardCharsets.UTF_8));
                    }
                    case TIME -> {
                        Time t = rs.getTime(col);
                        String v = t == null ? null : t.toLocalTime().toString();
                        updateField(md, v == null ? null : v.getBytes(StandardCharsets.UTF_8));
                    }
                    case CHAR -> {
                        String s = rs.getString(col);
                        String v = s == null ? null : s.replaceAll(" +$", "");
                        updateField(md, v == null ? null : v.getBytes(StandardCharsets.UTF_8));
                    }
                    case BLOB, BINARY -> {
                        byte[] b = rs.getBytes(col);
                        if (b == null) {
                            try {
                                Blob blob = rs.getBlob(col);
                                if (blob != null) b = blob.getBytes(1, (int) blob.length());
                            } catch (Exception ignored) {}
                        }
                        updateField(md, b);
                    }
                    default -> {
                        String s = rs.getString(col);
                        updateField(md, s == null ? null : s.getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
            byte[] rowHash = md.digest();
            long h = 0;
            for (int i = 0; i < 8; i++) {
                h = (h << 8) | (rowHash[i] & 0xffL);
            }
            count++;
            sum += h;
            xor ^= Long.rotateLeft(h, 23);
        }
        return new Digest(count, sum, xor);
    }

    private static String normalizeDecimal(BigDecimal bd) {
        BigDecimal stripped = bd.stripTrailingZeros();
        return stripped.signum() == 0 ? "0" : stripped.toPlainString();
    }

    private static String formatTimestamp(Timestamp ts) {
        java.time.LocalDateTime ldt = ts.toLocalDateTime();
        String base = String.format(Locale.ROOT, "%04d-%02d-%02d %02d:%02d:%02d",
                ldt.getYear(), ldt.getMonthValue(), ldt.getDayOfMonth(),
                ldt.getHour(), ldt.getMinute(), ldt.getSecond());
        String frac = String.format(Locale.ROOT, "%09d", ldt.getNano()).replaceAll("0+$", "");
        return frac.isEmpty() ? base : base + "." + frac;
    }

    private static void updateField(MessageDigest md, byte[] bytes) {
        int len = bytes == null ? -1 : bytes.length;
        md.update((byte) (len >>> 24));
        md.update((byte) (len >>> 16));
        md.update((byte) (len >>> 8));
        md.update((byte) len);
        if (bytes != null && bytes.length > 0) {
            md.update(bytes);
        }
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
