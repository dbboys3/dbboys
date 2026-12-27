package com.dbboys.service.migration;

import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.Connect;
import com.dbboys.service.migration.TablePairComparator.ColumnMeta;
import com.dbboys.service.migration.TablePairComparator.Digest;
import com.dbboys.service.migration.type.TypeMapper;

import java.sql.Connection;
import java.sql.Statement;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 手动“加入比对”：源侧与目标侧各一条子线程并行，每条线程只用一个 Statement
 * 顺序执行 COUNT(*) 与（行数一致时的）SELECT * 摘要计算。
 */
public final class TableCompareService {

    public record TableRef(Connect connect, String tableName, String label) {}

    public record PairResult(long rowsA, long rowsB, boolean rowsEqual,
                             boolean dataCompared,
                             long countA, long sumA, long xorA,
                             long countB, long sumB, long xorB,
                             boolean dataEqual, long elapsedMillis) {
        public boolean overallMatched() {
            return rowsEqual && (!dataCompared || dataEqual);
        }
    }

    private record SideOutcome(long rows, Digest digest) {}
    private static final class SharedPlan {
        volatile boolean dataOk;
        volatile String error;
        volatile String failureMessage;
        volatile TypeMapper.GenericType[] sharedTypes;
        volatile TablePairComparator.FieldHints hints;
    }

    private static final class Sync {
        final long[] counts = new long[2];
        final ColumnMeta[] metas = new ColumnMeta[2];
        final TablePairComparator.SideColumnProfile[] profiles = new TablePairComparator.SideColumnProfile[2];
        final SharedPlan plan = new SharedPlan();
        final CyclicBarrier countBarrier = new CyclicBarrier(2,
                () -> plan.dataOk = (counts[0] == counts[1]));
        final CyclicBarrier metaBarrier = new CyclicBarrier(2, () -> {
            if (metas[0] == null || metas[1] == null
                    || metas[0].columnNames().length != metas[1].columnNames().length) {
                plan.error = "表列数不一致：表1="
                        + (metas[0] == null ? -1 : metas[0].columnNames().length)
                        + "，表2=" + (metas[1] == null ? -1 : metas[1].columnNames().length);
                return;
            }
            plan.sharedTypes = unifyTypes(metas[0].types(), metas[1].types());
            plan.hints = profiles[0] != null && profiles[1] != null
                    ? TablePairComparator.mergeFieldHints(profiles[0], profiles[1]) : null;
        });
    }

    private TableCompareService() {
    }

    public static PairResult compare(TableRef a, TableRef b) throws Exception {
        return compare(a, b, null, null);
    }

    public static PairResult compare(TableRef a, TableRef b, BackgroundSqlTask monitor) throws Exception {
        return compare(a, b, monitor, null);
    }

    /**
     * 源侧 slot=0、目标侧 slot=1 的固定 Statement 槽位供外部停止时取消；内部每条线程只用自己的 Statement。
     */
    public static PairResult compare(TableRef a, TableRef b, BackgroundSqlTask monitor,
                                     Statement[] sideStatements) throws Exception {
        long started = System.nanoTime();
        Statement[] slots = sideStatements != null ? sideStatements : new Statement[2];
        Sync sync = new Sync();

        ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "table-compare-side");
            t.setDaemon(true);
            return t;
        });
        boolean failed = false;
        try (Connection ca = MigrationConnections.createSource(a.connect());
             Connection cb = MigrationConnections.createSource(b.connect())) {
            try {
                Future<SideOutcome> fa = pool.submit(() -> runSide(
                        0, ca, a, monitor, slots, sync));
                Future<SideOutcome> fb = pool.submit(() -> runSide(
                        1, cb, b, monitor, slots, sync));
                SideOutcome sa = null, sb = null;
                Exception errorA = null, errorB = null;
                try { sa = getFuture(fa, monitor, slots); } catch (Exception e) { errorA = e; }
                try { sb = getFuture(fb, monitor, slots); } catch (Exception e) { errorB = e; }
                Exception realError = nonCancelError(errorA, errorB);
                if (realError != null) throw realError;
                if (errorA != null) throw errorA;
                if (errorB != null) throw errorB;
                if (sync.plan.error != null) {
                    throw new java.sql.SQLException(sync.plan.error);
                }
                checkCancelled(monitor);
                long rowsA = sa.rows;
                long rowsB = sb.rows;
                boolean rowsEqual = rowsA == rowsB;
                boolean dataCompared = sa.digest != null && sb.digest != null;
                Digest da = sa.digest;
                Digest db = sb.digest;
                return new PairResult(rowsA, rowsB, rowsEqual, dataCompared,
                        da == null ? 0 : da.count(), da == null ? 0 : da.sum(), da == null ? 0 : da.xor(),
                        db == null ? 0 : db.count(), db == null ? 0 : db.sum(), db == null ? 0 : db.xor(),
                        dataCompared && da.sameAs(db), elapsedMs(started));
            } catch (Exception e) {
                failed = true;
                cancelStatements(slots);
                throw e;
            }
        } finally {
            if (failed) pool.shutdownNow();
            else pool.shutdown();
        }
    }

    /** 单个侧任务：用公共 SideRunner 在同一条连接上复用一个 Statement 顺序执行 COUNT → 元数据 → 摘要。 */
    private static SideOutcome runSide(int slot, Connection conn, TableRef ref,
                                       BackgroundSqlTask monitor, Statement[] slots,
                                       Sync sync) throws Exception {
        TablePairComparator.SideRunner side = new TablePairComparator.SideRunner(conn,
                s -> {
                    slots[slot] = s;
                    if (monitor != null) monitor.setStmt(s);
                },
                s -> {
                    if (slots[slot] == s) slots[slot] = null;
                    if (monitor != null && monitor.getStmt() == s) monitor.setStmt(null);
                },
                () -> monitor != null && monitor.isCancelled());
        try {
            String srcTableSql = tableSql(ref.connect(), ref.tableName());
            long rows = side.count(srcTableSql);
            sync.counts[slot] = rows;

            awaitBarrier(sync.countBarrier, sync.plan, monitor);
            checkCancelled(monitor);
            if (!sync.plan.dataOk) {
                // 行数不等立即终止：不再查询列元数据，也不执行摘要查询
                return new SideOutcome(rows, null);
            }

            String mappingType = MigrationConnectInfo.sourceMappingType(ref.connect());
            sync.metas[slot] = side.loadMeta(ref.connect(), ref.tableName(), mappingType, true);
            sync.profiles[slot] = side.columnProfile(srcTableSql, sync.metas[slot].columnNames());
            awaitBarrier(sync.metaBarrier, sync.plan, monitor);
            checkCancelled(monitor);
            if (sync.plan.error != null) {
                return new SideOutcome(rows, null);
            }

            Digest digest = side.digest(srcTableSql, sync.metas[slot].columnNames(),
                    sync.plan.sharedTypes, sync.plan.hints);
            checkCancelled(monitor);
            return new SideOutcome(rows, digest);
        } catch (Exception e) {
            // 先记录失败原因再 reset：晚到的对侧线程会在进入 awaitBarrier 前看到 failureMessage 直接退出
            if (sync.plan.failureMessage == null) {
                sync.plan.failureMessage = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            sync.countBarrier.reset();
            sync.metaBarrier.reset();
            throw e;
        } finally {
            side.close();
        }
    }

    private static Exception nonCancelError(Exception a, Exception b) {
        if (a != null && !(a instanceof CancellationException)) return a;
        if (b != null && !(b instanceof CancellationException)) return b;
        return null;
    }

    private static void awaitBarrier(CyclicBarrier barrier, SharedPlan plan, BackgroundSqlTask monitor)
            throws Exception {
        // 对侧在进 barrier 前失败并已 reset 时，检查 failureMessage 避免在 reset 后的新代次上永久 park
        if (plan.failureMessage != null) {
            throw new java.sql.SQLException("peer compare side failed: " + plan.failureMessage);
        }
        try {
            barrier.await(120, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new java.sql.SQLException("table compare barrier timed out waiting for peer side", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("table compare interrupted at barrier");
        } catch (BrokenBarrierException e) {
            if (plan.failureMessage != null) {
                throw new java.sql.SQLException("peer compare side failed: " + plan.failureMessage);
            }
            throw new CancellationException("table compare barrier broken");
        }
    }

    private static <T> T getFuture(Future<T> future, BackgroundSqlTask monitor,
                                   Statement[] slots) throws Exception {
        try {
            while (true) {
                try {
                    return future.get(500, TimeUnit.MILLISECONDS);
                } catch (TimeoutException timeout) {
                    checkCancelled(monitor);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            cancelStatements(slots);
            throw new CancellationException("table compare interrupted");
        } catch (ExecutionException e) {
            cancelStatements(slots);
            Throwable cause = e.getCause();
            if (cause instanceof CancellationException ce) throw ce;
            if (cause instanceof Exception ex) throw ex;
            throw new java.sql.SQLException(cause == null ? "comparison failed" : cause.getMessage(), cause);
        }
    }

    private static void cancelStatements(Statement[] slots) {
        for (int i = 0; i < slots.length; i++) {
            Statement s = slots[i];
            if (s != null) {
                try { s.cancel(); } catch (Exception ignored) {}
            }
        }
    }

    private static void checkCancelled(BackgroundSqlTask monitor) {
        if (Thread.currentThread().isInterrupted()
                || (monitor != null && monitor.isCancelled())) {
            throw new CancellationException("table compare cancelled");
        }
    }

    static TypeMapper.GenericType unifyType(TypeMapper.GenericType a, TypeMapper.GenericType b) {
        return TablePairComparator.unifyType(a, b);
    }

    static TypeMapper.GenericType[] unifyTypes(TypeMapper.GenericType[] a, TypeMapper.GenericType[] b) {
        return TablePairComparator.unifyTypes(a, b);
    }

    private static String tableSql(Connect connect, String tableName) {
        String sql = SqlIdentifierUtil.quotePath(tableName, connect.getDbtype(), connect.getSqlmode());
        return sql == null || sql.isBlank() ? tableName : sql;
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
