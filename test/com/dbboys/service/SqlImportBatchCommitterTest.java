package com.dbboys.service;

import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

public class SqlImportBatchCommitterTest {

    @Test
    public void consecutive1200InsertsUseAddBatchWithThreeExecuteBatchAndThreeCommits() throws Exception {
        Path dbFile = tempDbPath("addbatch1200");
        try {
            TrackingConnection tracking;
            List<Integer> progressUpdates = new ArrayList<>();
            int totalAffected;
            try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbFile)) {
                raw.createStatement().execute("CREATE TABLE t (id INTEGER PRIMARY KEY, v VARCHAR(10))");
                tracking = new TrackingConnection(raw);
                SqlImportBatchCommitter committer = new SqlImportBatchCommitter(tracking.proxy(), null);

                int returned = 0;
                for (int i = 1; i <= 1200; i++) {
                    String sql = "insert into t values (" + i + ", 'x');";
                    returned += committer.execute(sql, false, progressUpdates::add,
                            () -> { throw new AssertionError("nonInsertCall must not run for INSERT"); });
                }
                Assert.assertEquals(1000, returned, "two full 500 batches flushed during loop contribute their sums");
                returned += committer.finish(progressUpdates::add);
                totalAffected = returned;
            }

            Assert.assertEquals(1200, totalAffected, "sum of returned affected counts equals total inserted rows");
            Assert.assertEquals(1200, tracking.addBatchCount, "all 1200 INSERTs added via Statement.addBatch");
            Assert.assertEquals(3, tracking.executeBatchCount, "executeBatch called 3 times (500, 500, 200)");
            Assert.assertEquals(3, tracking.commits, "one commit per executed batch, no per-row commits");
            Assert.assertEquals(0, tracking.rollbacks, "no rollback on success");
            Assert.assertEquals(List.of(500, 500, 200), progressUpdates,
                    "progress reported once per executed batch with exact statement counts");
            Assert.assertEquals(1, tracking.autoCommitOffCount, "autoCommit switched off once for whole INSERT run");
            Assert.assertEquals(1, tracking.autoCommitOnCount, "autoCommit restored once at finish");
            Assert.assertEquals(1200L, countRowsInNewConnection(dbFile), "all 1200 rows committed to database file");
        } finally {
            deleteDbFiles(dbFile);
        }
    }

    @Test
    public void nonInsertFlushesAndCommitsBatchBeforeExecuting() throws Exception {
        Path dbFile = tempDbPath("mixed-addbatch");
        int totalAffected;
        int commitsAfterFinish;
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbFile)) {
            raw.createStatement().execute("CREATE TABLE t (id INTEGER PRIMARY KEY, v INTEGER)");
            TrackingConnection tracking = new TrackingConnection(raw);
            SqlImportBatchCommitter committer = new SqlImportBatchCommitter(tracking.proxy(), null);

            int total = 0;
            for (int i = 1; i <= 200; i++) {
                String sql = "insert into t values (" + i + ", 1)";
                total += committer.execute("-- comment\n" + sql, false, null, () -> 0);
            }
            Assert.assertEquals(0, tracking.executeBatchCount, "200 buffered rows not yet executed");
            Assert.assertEquals(0, tracking.commits, "no commit before non-INSERT boundary");

            String sql = "update t set v = 2 where id = 1";
            total += committer.execute(sql, false, null, () -> {
                tracking.events.add("update");
                return update(tracking.proxy(), sql);
            });
            Assert.assertEquals(List.of("executeBatch", "commit", "update"), tracking.events,
                    "exact order is executeBatch -> commit -> non-INSERT update");
            Assert.assertEquals(1, tracking.commits, "flushed 200 rows committed before update");

            for (int i = 201; i <= 300; i++) {
                String insert = "insert into t values (" + i + ", 1)";
                total += committer.execute(insert, false, null, () -> 0);
            }
            total += committer.finish(null);
            totalAffected = total;
            commitsAfterFinish = tracking.commits;
            Assert.assertTrue(tracking.proxy().getAutoCommit(), "autoCommit restored");
        }
        Assert.assertEquals(301, totalAffected, "total affected equals 300 INSERT rows + 1 updated row");
        Assert.assertEquals(2, commitsAfterFinish, "two batch commits total (200 + 100)");
        Assert.assertEquals(300L, countRowsInNewConnection(dbFile), "all 300 rows persisted externally");
        deleteDbFiles(dbFile);
    }

    @Test
    public void multiLineSqlTrueStatementUsesSinglePathAndFlushesPendingBatch() throws Exception {
        Path dbFile = tempDbPath("multiline-guard");
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbFile)) {
            raw.createStatement().execute("CREATE TABLE t (id INTEGER PRIMARY KEY)");
            TrackingConnection tracking = new TrackingConnection(raw);
            SqlImportBatchCommitter committer = new SqlImportBatchCommitter(tracking.proxy(), null);
            for (int i = 1; i <= 10; i++) {
                String sql = "insert into t values (" + i + ")";
                committer.execute(sql, false, null, () -> 0);
            }
            String sql = "insert into t values (99)";
            committer.execute(sql, true, null, () -> update(tracking.proxy(), sql));
            committer.finish(null);
            Assert.assertEquals(10, tracking.addBatchCount, "only non-multiLine INSERTs go through addBatch");
            Assert.assertEquals(1, tracking.executeBatchCount, "single flushed batch executed");
        }
        Assert.assertEquals(11L, countRowsInNewConnection(dbFile), "all rows present");
        deleteDbFiles(dbFile);
    }

    @Test
    public void batchFailureRollsBackFailedBatchAndKeepsPriorCommittedBatch() throws Exception {
        Path dbFile = tempDbPath("batch-fail");
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbFile)) {
            raw.createStatement().execute("CREATE TABLE t (id INTEGER PRIMARY KEY)");
            BackgroundSqlTask task = new BackgroundSqlTask();
            TrackingConnection tracking = new TrackingConnection(raw);
            SqlImportBatchCommitter committer = new SqlImportBatchCommitter(tracking.proxy(), task);
            Exception caught = null;
            try {
                for (int i = 1; i <= 500; i++) {
                    String sql = "insert into t values (" + i + ")";
                    committer.execute(sql, false, null, () -> 0);
                }
                for (int i = 501; i <= 520; i++) {
                    String sql = "insert into t values (" + i + ")";
                    committer.execute(sql, false, null, () -> 0);
                }
                committer.execute("insert into t values (1)", false, null, () -> 0);
                committer.finish(null);
            } catch (Exception e) {
                caught = e;
                committer.rollbackOnError(e);
            }

            Assert.assertTrue(caught != null, "batch failure propagated");
            Assert.assertEquals(1, tracking.commits, "only first full 500 batch committed");
            Assert.assertEquals(1, tracking.rollbacks, "failed batch rolled back exactly once");
            Assert.assertEquals(2, tracking.executeBatchCount, "one successful batch + one failed batch attempted");
            Assert.assertNull(task.getStmt(), "batch statement cleared from task after failure");
            Assert.assertTrue(task.getFailedSql() != null && task.getFailedSql().contains("insert into"),
                    "task.failedSql contains an INSERT SQL from failed batch");
        }
        Assert.assertEquals(500L, countRowsInNewConnection(dbFile),
                "committed 500 survive while failed batch's uncommitted rows are rolled back");
        deleteDbFiles(dbFile);
    }

    @Test
    public void cancellationDuringAddBatchRollsBackAndRestoresAutoCommit() throws Exception {
        Path dbFile = tempDbPath("cancel-addbatch");
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbFile)) {
            raw.createStatement().execute("CREATE TABLE t (id INTEGER PRIMARY KEY)");
            BackgroundSqlTask task = new BackgroundSqlTask();
            TrackingConnection tracking = new TrackingConnection(raw);
            tracking.cancelOnAddBatchIndex = 5;
            SqlImportBatchCommitter committer = new SqlImportBatchCommitter(tracking.proxy(), task);
            try {
                for (int i = 1; i <= 10; i++) {
                    String sql = "insert into t values (" + i + ")";
                    committer.execute(sql, false, null, () -> 0);
                }
                Assert.fail("expected CancellationException during addBatch");
            } catch (CancellationException e) {
                committer.rollbackOnError(e);
            }
            Assert.assertEquals(0, tracking.commits, "no insert commits before cancellation");
            Assert.assertEquals(1, tracking.rollbacks, "manual transaction rolled back once");
            Assert.assertTrue(tracking.proxy().getAutoCommit(), "autoCommit restored");
        }
        Assert.assertEquals(0L, countRowsInNewConnection(dbFile), "cancelled batch never committed");
        deleteDbFiles(dbFile);
    }

    @Test
    public void insertDetectionSkipsCommentsButNotOtherStatements() {
        Assert.assertTrue(SqlImportBatchCommitter.isInsertStatement("INSERT INTO t VALUES (1)"), "plain INSERT");
        Assert.assertTrue(SqlImportBatchCommitter.isInsertStatement("-- note\n /* block */ insert into t values(1)"),
                "comment-prefixed INSERT");
        Assert.assertFalse(SqlImportBatchCommitter.isInsertStatement("inserted into t values (1)"),
                "identifier starting with insert is not INSERT");
        Assert.assertFalse(SqlImportBatchCommitter.isInsertStatement("select * from t"), "SELECT is not INSERT");
        Assert.assertFalse(SqlImportBatchCommitter.isInsertStatement(null), "null is not INSERT");
    }

    private static int update(Connection conn, String sql) throws Exception {
        try (Statement st = conn.createStatement()) {
            return st.executeUpdate(sql);
        }
    }

    private static long countRowsInNewConnection(Path dbFile) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM t")) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    private static Path tempDbPath(String prefix) throws Exception {
        Path dir = Files.createTempDirectory("dbboys-addbatch-test-" + prefix);
        return dir.resolve("test.db");
    }

    private static void deleteDbFiles(Path dbFile) throws Exception {
        if (dbFile == null) return;
        Files.deleteIfExists(dbFile);
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-wal"));
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-shm"));
        Files.deleteIfExists(dbFile.getParent());
    }

    private static final class TrackingConnection {
        final Connection raw;
        int commits;
        int rollbacks;
        int autoCommitOffCount;
        int autoCommitOnCount;
        int addBatchCount;
        int executeBatchCount;
        int cancelOnAddBatchIndex = -1;
        final List<String> events = new ArrayList<>();
        private final Connection proxy;

        TrackingConnection(Connection raw) {
            this.raw = raw;
            this.proxy = (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (p, method, args) -> switch (method.getName()) {
                        case "commit" -> {
                            commits++;
                            events.add("commit");
                            raw.commit();
                            yield null;
                        }
                        case "rollback" -> {
                            rollbacks++;
                            raw.rollback();
                            yield null;
                        }
                        case "setAutoCommit" -> {
                            boolean value = (Boolean) args[0];
                            if (!value) autoCommitOffCount++;
                            else autoCommitOnCount++;
                            raw.setAutoCommit(value);
                            yield null;
                        }
                        case "createStatement" -> wrapStatement(raw.createStatement(), false);
                        case "prepareStatement" -> wrapStatement(raw.prepareStatement((String) args[0]), true);
                        case "close" -> null;
                        default -> invokeRaw(raw, method, args);
                    });
        }

        private Object wrapStatement(Object target, boolean prepared) {
            Class<?> iface = prepared ? java.sql.PreparedStatement.class : Statement.class;
            return Proxy.newProxyInstance(
                    Statement.class.getClassLoader(),
                    new Class<?>[]{iface},
                    (p, m, args) -> {
                        if ("addBatch".equals(m.getName())) {
                            addBatchCount++;
                            if (addBatchCount == cancelOnAddBatchIndex) {
                                throw new CancellationException("simulated cancel");
                            }
                        } else if ("executeBatch".equals(m.getName())) {
                            executeBatchCount++;
                            events.add("executeBatch");
                        }
                        return invokeRaw(target, m, args);
                    });
        }

        private static Object invokeRaw(Object target, java.lang.reflect.Method method, Object[] args) throws Exception {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause() instanceof Exception ex ? ex : new RuntimeException(e.getCause());
            }
        }

        Connection proxy() {
            return proxy;
        }
    }
}
