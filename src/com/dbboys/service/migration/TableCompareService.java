package com.dbboys.service.migration;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.Connect;
import com.dbboys.service.BackgroundSqlService;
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
        volatile TypeMapper.GenericType[] sharedTypes;
    }

    private static final class Sync {
        final long[] counts = new long[2];
        final ColumnMeta[] metas = new ColumnMeta[2];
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
                updateProgress(monitor, I18n.t("tablecompare.stage.row", "行数比对中"));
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

    /** 单个侧任务：独占一条连接、一个 Statement；COUNT 汇合若不等立即终止，相等才继续元数据与摘要。 */
    private static SideOutcome runSide(int slot, Connection conn, TableRef ref,
                                       BackgroundSqlTask monitor, Statement[] slots,
                                       Sync sync) throws Exception {
        Statement stmt = null;
        try {
            checkCancelled(monitor);
            stmt = conn.createStatement();
            slots[slot] = stmt;
            try { stmt.setFetchSize(1000); } catch (Exception ignored) {}
            if (monitor != null) monitor.setStmt(stmt);

            long rows = TablePairComparator.countOnStatement(
                    stmt, tableSql(ref.connect(), ref.tableName()));
            sync.counts[slot] = rows;

            awaitBarrier(sync.countBarrier, monitor);
            checkCancelled(monitor);
            if (!sync.plan.dataOk) {
                // 行数不等立即终止：不再查询列元数据，也不执行摘要查询
                return new SideOutcome(rows, null);
            }

            sync.metas[slot] = loadColumns(conn, ref.connect(), ref.tableName(), monitor);
            awaitBarrier(sync.metaBarrier, monitor);
            checkCancelled(monitor);
            if (sync.plan.error != null) {
                return new SideOutcome(rows, null);
            }

            String sql = "SELECT * FROM " + tableSql(ref.connect(), ref.tableName());
            Digest digest = TablePairComparator.digestOnStatement(
                    stmt, sql, sync.metas[slot].columnNames(), sync.plan.sharedTypes);
            checkCancelled(monitor);
            return new SideOutcome(rows, digest);
        } catch (Exception e) {
            sync.countBarrier.reset();
            sync.metaBarrier.reset();
            throw e;
        } finally {
            slots[slot] = null;
            if (stmt != null) {
                try { stmt.close(); } catch (Exception ignored) {}
            }
            if (monitor != null) monitor.setStmt(null);
        }
    }

    private static Exception nonCancelError(Exception a, Exception b) {
        if (a != null && !(a instanceof CancellationException)) return a;
        if (b != null && !(b instanceof CancellationException)) return b;
        return null;
    }

    private static void awaitBarrier(CyclicBarrier barrier, BackgroundSqlTask monitor)
            throws Exception {
        try {
            barrier.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("table compare interrupted at barrier");
        } catch (BrokenBarrierException e) {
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

    private static ColumnMeta loadColumns(Connection conn, Connect connect, String tableName,
                                          BackgroundSqlTask monitor) throws Exception {
        checkCancelled(monitor);
        return TablePairComparator.loadColumnMeta(conn, connect, tableName,
                MigrationConnectInfo.sourceMappingType(connect), true);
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

    private static void updateProgress(BackgroundSqlTask monitor, String text) {
        if (monitor != null) {
            BackgroundSqlService.updateTaskProgress(monitor, text);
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
