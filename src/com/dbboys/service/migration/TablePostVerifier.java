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
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 迁移全部完成后复用原读/写迁移连接执行的后置校验：行数校验先整阶段完成，再做数据摘要校验。 */
final class TablePostVerifier {
    private static final Logger log = LogManager.getLogger(TablePostVerifier.class);
    private static final int FETCH_SIZE = 1000;

    record TablePlan(MigrationObjectRef table,
                     String sourceTableSql, String targetTableSql,
                     String[] columnNames,
                     TypeMapper.GenericType[] types,
                     long copiedRows, boolean skipDefaultPass,
                     long initialSourceCount) {}

    record Digest(long count, long sum, long xor) {
        boolean sameAs(Digest o) {
            return o != null && count == o.count && sum == o.sum && xor == o.xor;
        }
    }

    static boolean isVerifySkipped(MigrationObjectRef table, Set<String> maskTables) {
        boolean hasWhere = table != null && table.where() != null && !table.where().isBlank();
        return hasWhere || TableMigrationService.isMaskTableSelected(maskTables, table);
    }

    private TablePostVerifier() {
    }

    /**
     * 读写 worker 线程在 WorkerSession 关闭前的多阶段屏障协调器：
     * Gate1 全部迁移任务（除视图）完成 → 主线程跑视图 → Gate2 放行行数查询（原连接）→ Gate3 汇总行数结果 →
     * Gate4 放行数据摘要（原连接）→ Gate5 汇总数据结果，worker 退出并关闭各自原连接。
     */
    static final class Coordinator {
        private final CyclicBarrier barrier;
        private final int parties;
        private final boolean verifyRows;
        private final boolean verifyData;
        private final AtomicReference<Exception> workerFatal;
        private final BooleanSupplier cancelled;
        private final Consumer<Statement> trackStmt;
        private final Consumer<Statement> untrackStmt;
        private final Supplier<List<TablePlan>> planSupplier;
        private final TableMigrationService.ProgressListener listener;
        private final AtomicBoolean aborted = new AtomicBoolean(false);

        private List<TablePlan> plans = List.of();
        private int rowVerifyTotal;
        private long[] sourceCounts = new long[0];
        private long[] targetCounts = new long[0];
        private String[] sourceErrors = new String[0];
        private String[] targetErrors = new String[0];
        private Digest[] srcDigests = new Digest[0];
        private Digest[] tgtDigests = new Digest[0];
        private String[] srcDigestErrors = new String[0];
        private String[] tgtDigestErrors = new String[0];
        private boolean[] dataEligible = new boolean[0];
        private final ConcurrentLinkedQueue<Integer> sourceRowQueue = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<Integer> targetRowQueue = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<Integer> sourceDataQueue = new ConcurrentLinkedQueue<>();
        private final ConcurrentLinkedQueue<Integer> targetDataQueue = new ConcurrentLinkedQueue<>();
        private final List<Integer> dataPlanIndexes = new ArrayList<>();

        Coordinator(int readers, int writers, boolean verifyRows, boolean verifyData,
                    AtomicReference<Exception> workerFatal, BooleanSupplier cancelled,
                    Consumer<Statement> trackStmt, Consumer<Statement> untrackStmt,
                    Supplier<List<TablePlan>> planSupplier,
                    TableMigrationService.ProgressListener listener) {
            this.parties = readers + writers + 1;
            this.barrier = new CyclicBarrier(parties);
            this.verifyRows = verifyRows;
            this.verifyData = verifyData;
            this.workerFatal = workerFatal;
            this.cancelled = cancelled;
            this.trackStmt = trackStmt;
            this.untrackStmt = untrackStmt;
            this.planSupplier = planSupplier;
            this.listener = listener;
        }

        @FunctionalInterface
        interface MainViewsStep {
            void run() throws Exception;
        }

        void onReaderReady(TableMigrationService.WorkerSession ws, boolean healthy) {
            runWorkerStages(ws, false, healthy);
        }

        void onWriterReady(TableMigrationService.WorkerSession ws, boolean healthy) {
            runWorkerStages(ws, true, healthy);
        }

        boolean runMain(MainViewsStep viewsStep) {
            try {
                if (!mainAwait()) return false;             // Gate 1：非视图迁移工作完成
                if (aborted.get()) return false;
                plans = planSupplier.get();
                allocateArrays(plans.size());
                rowVerifyTotal = 0;
                for (int i = 0; i < plans.size(); i++) {
                    TablePlan p = plans.get(i);
                    sourceCounts[i] = p.initialSourceCount();
                    if (!p.skipDefaultPass() && verifyRows) {
                        rowVerifyTotal++;
                        // 迁移时已统计到源行数的直接复用，仅缺失（-1）时补查源库
                        if (p.initialSourceCount() < 0) {
                            sourceRowQueue.offer(i);
                        }
                        targetRowQueue.offer(i);
                    }
                }
                viewsStep.run();
                if (!mainAwait()) return false;             // Gate 2：视图完成，放行行数查询
                if (verifyRows) {
                    logToListener(I18n.t("migration.verify.after_migration_start", "全部迁移任务完成，开始校验"));
                    logToListener(I18n.t("migration.verify.row_start", "开始行数校验") + ": " + rowVerifyTotal);
                }
                if (!mainAwait()) return false;             // Gate 3：所有行数查询完成
                if (verifyRows) {
                    logToListener(I18n.t("migration.verify.row_done", "行数校验完成"));
                }
                buildDataPlanAfterRowBarrier();
                if (!mainAwait()) return false;             // Gate 4：行数结果已汇总，放行数据摘要
                if (verifyData && !dataPlanIndexes.isEmpty()) {
                    logToListener(I18n.t("migration.verify.data_start", "开始数据校验") + ": " + dataPlanIndexes.size());
                }
                if (!mainAwait()) return false;             // Gate 5：所有数据摘要完成
                emitDataResults();
                return true;
            } catch (Throwable t) {
                abort();
                return false;
            }
        }

        private void allocateArrays(int n) {
            sourceCounts = new long[n];
            targetCounts = new long[n];
            sourceErrors = new String[n];
            targetErrors = new String[n];
            srcDigests = new Digest[n];
            tgtDigests = new Digest[n];
            srcDigestErrors = new String[n];
            tgtDigestErrors = new String[n];
            dataEligible = new boolean[n];
        }

        private void buildDataPlanAfterRowBarrier() {
            dataPlanIndexes.clear();
            for (int i = 0; i < plans.size(); i++) {
                TablePlan p = plans.get(i);
                if (p.skipDefaultPass()) {
                    notifyResult(p.table(), I18n.t("migration.verify.default_pass", "默认通过"),
                            I18n.t("migration.verify.skip_reason", "含 WHERE 条件或脱敏，跳过校验，默认通过"));
                    continue;
                }
                if (verifyRows) {
                    String err = firstNonBlank(sourceErrors[i], targetErrors[i]);
                    if (err != null) {
                        dataEligible[i] = false;
                        notifyResult(p.table(), I18n.t("migration.verify.failed", "校验失败"),
                                "行数统计失败: " + err);
                        continue;
                    }
                    boolean matched = sourceCounts[i] == targetCounts[i];
                    dataEligible[i] = !verifyData || matched;
                    notifyResult(p.table(), matched
                                    ? I18n.t("migration.verify.rows_match", "行数一致")
                                    : I18n.t("migration.verify.row_mismatch", "行数不符"),
                            "源行数=" + sourceCounts[i] + ", 目标行数=" + targetCounts[i]
                                    + ", 本次迁移行数=" + p.copiedRows());
                } else {
                    dataEligible[i] = true;
                }
                if (dataEligible[i] && verifyData) {
                    sourceDataQueue.offer(i);
                    targetDataQueue.offer(i);
                    dataPlanIndexes.add(i);
                }
            }
        }

        private void emitDataResults() {
            if (!verifyData) return;
            for (int i : dataPlanIndexes) {
                if (i < 0 || i >= plans.size()) continue;
                TablePlan p = plans.get(i);
                String err = firstNonBlank(srcDigestErrors[i], tgtDigestErrors[i]);
                if (err != null || srcDigests[i] == null || tgtDigests[i] == null) {
                    notifyResult(p.table(), I18n.t("migration.verify.failed", "校验失败"),
                            "数据校验失败: " + (err != null ? err : "摘要为空"));
                    continue;
                }
                Digest s = srcDigests[i];
                Digest t = tgtDigests[i];
                boolean matched = s.sameAs(t);
                String summary = matched
                        ? I18n.t("migration.verify.pass", "通过")
                        : I18n.t("migration.verify.data_mismatch", "数据不符");
                StringBuilder detail = new StringBuilder();
                detail.append("源摘要 count/sum/xor=").append(s.count()).append('/')
                        .append(s.sum()).append('/').append(s.xor());
                detail.append("\n目标摘要 count/sum/xor=").append(t.count()).append('/')
                        .append(t.sum()).append('/').append(t.xor());
                detail.append("\n本次迁移行数=").append(p.copiedRows());
                if (verifyRows) {
                    detail.append("\n源行数=").append(sourceCounts[i])
                            .append(", 目标行数=").append(targetCounts[i]);
                }
                notifyResult(p.table(), summary, detail.toString());
            }
        }

        private void runWorkerStages(TableMigrationService.WorkerSession ws,
                                     boolean isWriter, boolean healthy) {
            try {
                if (!workerAwait(healthy)) return;
                if (!workerAwait(healthy)) return;
                if (verifyRows && !aborted.get()) {
                    ConcurrentLinkedQueue<Integer> myRowQueue = isWriter ? targetRowQueue : sourceRowQueue;
                    Integer idx;
                    while (!aborted.get() && (idx = myRowQueue.poll()) != null) {
                        runOneRowCount(ws, isWriter, idx);
                    }
                }
                if (!workerAwait(healthy)) return;
                if (!workerAwait(healthy)) return;
                if (verifyData && !aborted.get()) {
                    ConcurrentLinkedQueue<Integer> myDataQueue = isWriter ? targetDataQueue : sourceDataQueue;
                    Integer idx;
                    while (!aborted.get() && (idx = myDataQueue.poll()) != null) {
                        runOneDataDigest(ws, isWriter, idx);
                    }
                }
                workerAwait(healthy);
            } catch (Throwable t) {
                abort();
            }
        }

        private void runOneRowCount(TableMigrationService.WorkerSession ws, boolean isWriter, int idx) {
            TablePlan plan = plans.get(idx);
            try {
                if (isWriter) {
                    targetCounts[idx] = queryCount(ws.targetConn, plan.targetTableSql(), trackStmt, untrackStmt);
                } else {
                    ws.ensureSource(new TableMigrationService.GroupKey(
                            plan.table().catalog(), plan.table().schema()));
                    sourceCounts[idx] = queryCount(ws.sourceConn, plan.sourceTableSql(), trackStmt, untrackStmt);
                }
            } catch (Exception e) {
                if (isWriter) targetErrors[idx] = errorText(e);
                else sourceErrors[idx] = errorText(e);
            }
        }

        private void runOneDataDigest(TableMigrationService.WorkerSession ws, boolean isWriter, int idx) {
            TablePlan plan = plans.get(idx);
            try {
                if (isWriter) {
                    String tgtSql = "SELECT * FROM " + plan.targetTableSql();
                    tgtDigests[idx] = digestQuery(ws.targetConn, tgtSql, plan.columnNames(), plan.types(), trackStmt, untrackStmt);
                } else {
                    ws.ensureSource(new TableMigrationService.GroupKey(
                            plan.table().catalog(), plan.table().schema()));
                    String srcSql = "SELECT * FROM " + plan.sourceTableSql();
                    srcDigests[idx] = digestQuery(ws.sourceConn, srcSql, plan.columnNames(), plan.types(), trackStmt, untrackStmt);
                }
            } catch (Exception e) {
                if (isWriter) tgtDigestErrors[idx] = errorText(e);
                else srcDigestErrors[idx] = errorText(e);
            }
        }

        private boolean workerAwait(boolean healthy) {
            if (!healthy || aborted.get() || cancelled.getAsBoolean()
                    || (workerFatal != null && workerFatal.get() != null)) {
                abort();
                return false;
            }
            try {
                barrier.await(10, TimeUnit.MINUTES);
                return !aborted.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                abort();
                return false;
            } catch (BrokenBarrierException | TimeoutException e) {
                abort();
                return false;
            }
        }

        private boolean mainAwait() {
            if (aborted.get() || cancelled.getAsBoolean()) {
                abort();
                return false;
            }
            try {
                barrier.await(10, TimeUnit.MINUTES);
                return !aborted.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                abort();
                return false;
            } catch (BrokenBarrierException | TimeoutException e) {
                abort();
                return false;
            }
        }

        private void abort() {
            aborted.set(true);
            try { barrier.reset(); } catch (Exception ignored) {}
        }

        private void notifyResult(MigrationObjectRef table, String summary, String detail) {
            TableMigrationService.logFile("Table verify result table="
                    + (table == null ? "-" : table.displayName()) + " summary=" + summary
                    + " detail=" + (detail == null ? "" : detail.replace("\n", " | ")));
            if (listener != null) listener.onTableVerify(table, summary, detail);
        }

        private void logToListener(String line) {
            if (listener != null) TableMigrationService.log(listener, line);
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b != null && !b.isBlank() ? b : null;
    }

    private static void commitBeforeVerify(Connection conn) throws Exception {
        if (!conn.getAutoCommit()) {
            conn.commit();
        }
    }

    private static long queryCount(Connection conn, String tableSql,
                                   Consumer<Statement> trackStmt, Consumer<Statement> untrackStmt)
            throws Exception {
        if (conn == null) throw new java.sql.SQLException("connection is closed");
        commitBeforeVerify(conn);
        String sql = "SELECT COUNT(*) FROM " + tableSql;
        Statement stmt = conn.createStatement();
        trackStmt.accept(stmt);
        try {
            try (ResultSet rs = stmt.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : -1;
            }
        } finally {
            untrackStmt.accept(stmt);
            try { stmt.close(); } catch (Exception ignored) {}
        }
    }

    private static Digest digestQuery(Connection conn, String sql, String[] columnNames,
                                      TypeMapper.GenericType[] types,
                                      Consumer<Statement> trackStmt, Consumer<Statement> untrackStmt)
            throws Exception {
        if (conn == null) throw new java.sql.SQLException("connection is closed");
        commitBeforeVerify(conn);
        Statement stmt = conn.createStatement();
        trackStmt.accept(stmt);
        try {
            try { stmt.setFetchSize(FETCH_SIZE); } catch (Exception ignored) {}
            try (ResultSet rs = stmt.executeQuery(sql)) {
                int[] colIndexes = resolveColumnIndexes(rs.getMetaData(), columnNames);
                return digestResultSet(rs, colIndexes, types);
            }
        } finally {
            untrackStmt.accept(stmt);
            try { stmt.close(); } catch (Exception ignored) {}
        }
    }

    /** 按列名（忽略大小写）解析实际列下标（0 基）；避免显式列名 SQL 在不同会话 SQLMODE 下的折叠/引号陷阱。 */
    static int[] resolveColumnIndexes(java.sql.ResultSetMetaData md, String[] names) throws java.sql.SQLException {
        java.util.Map<String, Integer> byName = new java.util.HashMap<>();
        for (int c = 1; c <= md.getColumnCount(); c++) {
            String cn = md.getColumnName(c);
            if (cn != null) byName.putIfAbsent(cn.toUpperCase(java.util.Locale.ROOT), c - 1);
        }
        int[] result = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            Integer pos = names[i] == null ? null : byName.get(names[i].toUpperCase(java.util.Locale.ROOT));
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
        if (stripped.signum() == 0) return "0";
        return stripped.toPlainString();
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
}
