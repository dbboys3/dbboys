package com.dbboys.service;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

public class SqlImportBatchCommitterTest {

    @Test
    public void consecutive1200InsertsCommitOnlyThreeTimes() throws Exception {
        Path dbFile = tempDbPath("commit500");
        try {
            TrackingConnection tracking;
            try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbFile)) {
                tracking = new TrackingConnection(raw);
                SqlImportBatchCommitter committer = new SqlImportBatchCommitter(tracking.proxy());
                committer.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, v VARCHAR(10))", () ->
                        update(tracking.proxy(), "CREATE TABLE t (id INTEGER PRIMARY KEY, v VARCHAR(10))"));

                for (int i = 1; i <= 1200; i++) {
                    String sql = "insert into t values (" + i + ", 'x')";
                    final int id = i;
                    committer.execute(sql, () -> update(tracking.proxy(),
                            "insert into t values (" + id + ", 'x')"));
                }
                Assert.assertEquals(2, tracking.commits,
                        "500 and 1000 thresholds commit before script end; no per-row commits");
                committer.finish();
            }

            Assert.assertEquals(3, tracking.commits, "1200 consecutive inserts commit at 500, 1000 and tail 200");
            Assert.assertEquals(0, tracking.rollbacks, "no rollback on successful import");
            Assert.assertEquals(1, tracking.autoCommitOffCount, "autoCommit switched off once for whole INSERT run");
            Assert.assertEquals(1, tracking.autoCommitOnCount, "autoCommit restored once at script end");
            Assert.assertEquals(1200L, countRowsInNewConnection(dbFile, "t"),
                    "all 1200 rows persisted to database file");
        } finally {
            deleteDbFiles(dbFile);
        }
    }

    @Test
    public void nonInsertStatementFlushesBatchBeforeExecuting() throws Exception {
        Path dbFile = tempDbPath("mixed");
        TrackingConnection tracking;
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbFile)) {
            tracking = new TrackingConnection(raw);
            SqlImportBatchCommitter committer = new SqlImportBatchCommitter(tracking.proxy());
            committer.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, v INTEGER)", () ->
                    update(tracking.proxy(), "CREATE TABLE t (id INTEGER PRIMARY KEY, v INTEGER)"));

            for (int i = 1; i <= 200; i++) {
                String sql = "insert into t values (" + i + ", 1)";
                committer.execute("-- leading comment\n" + sql, () -> update(tracking.proxy(), sql));
            }
            Assert.assertEquals(0, tracking.commits, "200 uncommitted inserts wait for threshold or boundary");

            committer.execute("update t set v = 2 where id = 1", () -> {
                tracking.events.add("execute:update");
                return update(tracking.proxy(), "update t set v = 2 where id = 1");
            });
            Assert.assertEquals(1, tracking.commits, "non-INSERT statement flushes pending 200 rows first");
            Assert.assertEquals("commit", tracking.events.get(tracking.events.size() - 2),
                    "commit happens before non-INSERT executes");
            Assert.assertEquals("execute:update", tracking.events.get(tracking.events.size() - 1),
                    "non-INSERT executes after flush commit");

            for (int i = 201; i <= 300; i++) {
                String sql = "insert into t values (" + i + ", 1)";
                committer.execute(sql, () -> update(tracking.proxy(), sql));
            }
            committer.finish();
            Assert.assertEquals(2, tracking.commits, "tail 100 rows committed at finish");
        }

        Assert.assertEquals(300L, countRowsInNewConnection(dbFile, "t"),
                "all inserts across non-INSERT boundary persisted");
        deleteDbFiles(dbFile);
    }

    @Test
    public void failureMidRunRollsBackOnlyUncommittedTail() throws Exception {
        Path dbFile = tempDbPath("rollback");
        TrackingConnection tracking;
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbFile)) {
            tracking = new TrackingConnection(raw);
            SqlImportBatchCommitter committer = new SqlImportBatchCommitter(tracking.proxy());
            committer.execute("CREATE TABLE t (id INTEGER PRIMARY KEY)", () ->
                    update(tracking.proxy(), "CREATE TABLE t (id INTEGER PRIMARY KEY)"));
            try {
                for (int i = 1; i <= 530; i++) {
                    String sql = "insert into t values (" + i + ")";
                    committer.execute(sql, () -> update(tracking.proxy(), sql));
                }
                committer.execute("insert into missing_table values (999)", () ->
                        update(tracking.proxy(), "insert into missing_table values (999)"));
                committer.finish();
                Assert.fail("expected SQLException for missing table");
            } catch (Exception e) {
                committer.rollbackOnError(e);
                Assert.assertTrue(tracking.proxy().getAutoCommit(), "autoCommit restored after rollback");
            }
            Assert.assertEquals(1, tracking.commits, "first 500 committed once");
            Assert.assertEquals(1, tracking.rollbacks, "uncommitted tail rolled back once");
        }

        Assert.assertEquals(500L, countRowsInNewConnection(dbFile, "t"),
                "committed 500 rows survive while uncommitted 30 tail rows are rolled back");
        deleteDbFiles(dbFile);
    }

    @Test
    public void cancellationMidBatchRollsBackUncommittedRows() throws Exception {
        Path dbFile = tempDbPath("cancel");
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbFile)) {
            TrackingConnection tracking = new TrackingConnection(raw);
            SqlImportBatchCommitter committer = new SqlImportBatchCommitter(tracking.proxy());
            committer.execute("CREATE TABLE t (id INTEGER PRIMARY KEY)", () ->
                    update(tracking.proxy(), "CREATE TABLE t (id INTEGER PRIMARY KEY)"));
            AtomicInteger counter = new AtomicInteger();
            try {
                for (int i = 0; i < 20; i++) {
                    committer.execute("insert into t values (1)", () -> {
                        int current = counter.incrementAndGet();
                        if (current == 10) {
                            throw new CancellationException("cancelled");
                        }
                        return update(tracking.proxy(), "insert into t values (" + current + ")");
                    });
                }
                Assert.fail("expected CancellationException");
            } catch (CancellationException e) {
                committer.rollbackOnError(e);
            }
            Assert.assertEquals(0, tracking.commits, "no partial commit before cancellation threshold");
            Assert.assertEquals(1, tracking.rollbacks, "cancelled batch rolled back once");
            Assert.assertTrue(tracking.proxy().getAutoCommit(), "autoCommit restored after cancel");
        } finally {
            deleteDbFiles(dbFile);
        }
    }

    @Test
    public void insertDetectionSkipsCommentsButNotOtherStatements() {
        Assert.assertTrue(SqlImportBatchCommitter.isInsertStatement("INSERT INTO t VALUES (1)"), "plain INSERT");
        Assert.assertTrue(SqlImportBatchCommitter.isInsertStatement("-- note\n /* block */ insert into t values(1)"),
                "comment-prefixed INSERT");
        Assert.assertTrue(SqlImportBatchCommitter.isInsertStatement("insert\ninto t values (1)"), "multiline INSERT");
        Assert.assertFalse(SqlImportBatchCommitter.isInsertStatement("inserted into t values (1)"),
                "identifier starting with insert is not INSERT");
        Assert.assertFalse(SqlImportBatchCommitter.isInsertStatement("-- insert into t values(1);\nupdate t set a=1"),
                "comment mentioning insert followed by UPDATE is not INSERT");
        Assert.assertFalse(SqlImportBatchCommitter.isInsertStatement("select * from t"), "SELECT is not INSERT");
        Assert.assertFalse(SqlImportBatchCommitter.isInsertStatement(null), "null is not INSERT");
    }

    private static int update(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            return st.executeUpdate(sql);
        }
    }

    private static long countRowsInNewConnection(Path dbFile, String table) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    private static Path tempDbPath(String prefix) throws Exception {
        Path dir = Files.createTempDirectory("dbboys-batch-commit-" + prefix);
        return dir.resolve("test.db");
    }

    private static void deleteDbFiles(Path dbFile) throws Exception {
        if (dbFile == null) {
            return;
        }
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
                            events.add("rollback");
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
                        case "close" -> null;
                        default -> {
                            try {
                                yield method.invoke(raw, args);
                            } catch (java.lang.reflect.InvocationTargetException e) {
                                throw e.getCause();
                            }
                        }
                    });
        }

        Connection proxy() {
            return proxy;
        }
    }
}
