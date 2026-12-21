package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.sqlite.SqliteSqlParser;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public class DatabaseServiceImportSqlBatchTest {

    @Test
    public void importSqlScriptCommitsConsecutiveInsertsEvery500Rows() throws Exception {
        Path dir = Files.createTempDirectory("dbboys-import-batch-e2e");
        Path dbFile = dir.resolve("target.db");
        Path scriptFile = dir.resolve("script.sql");
        try {
            try (Connection setup = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
                 Statement st = setup.createStatement()) {
                st.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, name VARCHAR(30))");
            }

            StringBuilder script = new StringBuilder();
            for (int i = 1; i <= 1234; i++) {
                if (i % 500 == 1) {
                    script.append("-- 第 ").append(i).append(" 批注释\n");
                }
                script.append("insert into t values (").append(i).append(", 'n").append(i).append("');\n");
            }
            Files.writeString(scriptFile, script.toString(), StandardCharsets.UTF_8);

            List<TrackingProxy> opened = new ArrayList<>();
            DatabaseService service = newService(dbFile, opened);
            Connect connect = new Connect();
            connect.setDbtype("SQLITE");

            int affected = service.importSqlScriptSync(connect, scriptFile.toFile(), new BackgroundSqlTask());

            Assert.assertEquals(1234, affected, "1234 INSERT statements imported");
            Assert.assertEquals(1, opened.size(), "import opened one connection");
            TrackingProxy importConn = opened.get(0);
            Assert.assertEquals(1234, importConn.addBatchCount, "all 1234 INSERTs go through addBatch");
            Assert.assertEquals(3, importConn.executeBatchCount, "executeBatch called 3 times (500, 500, 234)");
            Assert.assertEquals(3, importConn.commits,
                    "1234 consecutive INSERT rows commit 3 times instead of 1234");
            Assert.assertEquals(0, importConn.rollbacks, "no rollback on success");
            Assert.assertEquals(1, importConn.autoCommitOff, "autoCommit disabled once for INSERT run");
            Assert.assertEquals(1, importConn.autoCommitOn, "autoCommit restored once after INSERT run");
            Assert.assertTrue(importConn.closed, "import connection closed after completion");
            Assert.assertTrue(importConn.autoCommitAtClose, "autoCommit restored before close");

            Assert.assertEquals(1234L, queryCount(dbFile), "all 1234 rows committed and visible externally");
        } finally {
            cleanup(dir, dbFile, scriptFile);
        }
    }

    @Test
    public void importSqlScriptRollsBackUncommittedTailOnError() throws Exception {
        Path dir = Files.createTempDirectory("dbboys-import-batch-err");
        Path dbFile = dir.resolve("target.db");
        Path scriptFile = dir.resolve("script.sql");
        try {
            try (Connection setup = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
                 Statement st = setup.createStatement()) {
                st.execute("CREATE TABLE t (id INTEGER PRIMARY KEY)");
            }

            StringBuilder script = new StringBuilder();
            for (int i = 1; i <= 540; i++) {
                script.append("insert into t values (").append(i).append(");\n");
            }
            script.append("insert into no_such_table values (1);\n");
            Files.writeString(scriptFile, script.toString(), StandardCharsets.UTF_8);

            List<TrackingProxy> opened = new ArrayList<>();
            DatabaseService service = newService(dbFile, opened);
            Connect connect = new Connect();
            connect.setDbtype("SQLITE");

            BackgroundSqlTask task = new BackgroundSqlTask();
            task.setSql("导入SQL脚本 script.sql");
            Exception caught = null;
            try (com.dbboys.test.LogCapture innerCapture =
                         com.dbboys.test.LogCapture.start("com.dbboys.service.DatabaseService")) {
                try {
                    service.importSqlScriptSync(connect, scriptFile.toFile(), task);
                } catch (Exception expected) {
                    caught = expected;
                }
                Assert.assertEquals(0, innerCapture.errorEvents().size(),
                        "sync import throws to boundary without logging duplicate stack traces internally");
            }
            Assert.assertTrue(caught != null, "importSqlScriptSync propagates SQL failure");
            Assert.assertEquals("insert into no_such_table values (1)", task.getFailedSql(),
                    "task.failedSql holds exact failing statement rather than summary title");
            try (com.dbboys.test.LogCapture boundaryCapture =
                         com.dbboys.test.LogCapture.start("com.dbboys.service.BackgroundSqlService")) {
                BackgroundSqlService.handleBackgroundSqlError(task, caught, "file=" + scriptFile);
                Assert.assertEquals(1, boundaryCapture.errorEvents().size(),
                        "background boundary handler writes exactly one error log for the failure");
                Assert.assertContains(boundaryCapture.errorEvents().get(0).getMessage().getFormattedMessage(),
                        "no_such_table", "single boundary error log contains failing SQL");
            }
            TrackingProxy importConn = opened.get(0);
            Assert.assertEquals(1, importConn.commits, "first full 500 batch committed");
            Assert.assertEquals(1, importConn.rollbacks, "uncommitted 40-row tail rolled back once");
            Assert.assertTrue(importConn.closed, "connection closed after failure");
            Assert.assertEquals(500L, queryCount(dbFile),
                    "committed 500 rows persist while uncommitted tail is rolled back");
        } finally {
            cleanup(dir, dbFile, scriptFile);
        }
    }

    private static DatabaseService newService(Path dbFile, List<TrackingProxy> opened) {
        ConnectionService connectionService = (ConnectionService) Proxy.newProxyInstance(
                ConnectionService.class.getClassLoader(),
                new Class<?>[]{ConnectionService.class},
                (p, method, args) -> {
                    if ("getConnectionWithSessionInit".equals(method.getName())) {
                        Connection raw = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
                        TrackingProxy tracking = new TrackingProxy(raw);
                        opened.add(tracking);
                        return tracking.proxy;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });

        DatabasePlatform platform = (DatabasePlatform) Proxy.newProxyInstance(
                DatabasePlatform.class.getClassLoader(),
                new Class<?>[]{DatabasePlatform.class},
                (p, method, args) -> {
                    if ("parser".equals(method.getName())) {
                        return new SqliteSqlParser();
                    }
                    if ("getDbType".equals(method.getName())) {
                        return "SQLITE";
                    }
                    return null;
                });

        DatabasePlatformResolver resolver = new DatabasePlatformResolver() {
            @Override
            public MetadataRepository metadata(Connect connect) {
                return null;
            }

            @Override
            public SqlexeRepository sqlexe(Connect connect) {
                return null;
            }

            @Override
            public DdlRepository ddl(Connect connect) {
                return null;
            }

            @Override
            public InstanceAdminRepository admin(Connect connect) {
                return null;
            }

            @Override
            public Collection<DatabasePlatform> allPlatforms() {
                return List.of(platform);
            }

            @Override
            public DatabasePlatform getPlatform(String dbType) {
                return platform;
            }

            @Override
            public DatabasePlatform requirePlatform(Connect connect) {
                return platform;
            }

            @Override
            public DatabasePlatform requirePlatform(String dbType) {
                return platform;
            }
        };
        return new DatabaseService(connectionService, null, resolver);
    }

    private static long queryCount(Path dbFile) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM t")) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    private static void cleanup(Path dir, Path dbFile, Path scriptFile) throws Exception {
        Files.deleteIfExists(scriptFile);
        Files.deleteIfExists(dbFile);
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-wal"));
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-shm"));
        Files.deleteIfExists(dir);
    }

    private static final class TrackingProxy {
        final Connection raw;
        int commits;
        int rollbacks;
        int autoCommitOff;
        int autoCommitOn;
        int addBatchCount;
        int executeBatchCount;
        boolean closed;
        boolean autoCommitAtClose = true;
        final Connection proxy;

        TrackingProxy(Connection raw) {
            this.raw = raw;
            this.proxy = (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (p, method, args) -> switch (method.getName()) {
                        case "commit" -> {
                            commits++;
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
                            if (value) autoCommitOn++;
                            else autoCommitOff++;
                            raw.setAutoCommit(value);
                            yield null;
                        }
                        case "createStatement" -> {
                            yield wrapStatement(raw.createStatement());
                        }
                        case "prepareStatement" -> {
                            yield wrapStatement(raw.prepareStatement((String) args[0]));
                        }
                        case "close" -> {
                            autoCommitAtClose = raw.getAutoCommit();
                            closed = true;
                            raw.close();
                            yield null;
                        }
                        default -> {
                            try {
                                yield method.invoke(raw, args);
                            } catch (java.lang.reflect.InvocationTargetException e) {
                                throw e.getCause();
                            }
                        }
                    });
        }

        private Object wrapStatement(Object stmt) {
            return Proxy.newProxyInstance(
                    Statement.class.getClassLoader(),
                    new Class<?>[]{stmt instanceof java.sql.PreparedStatement ? java.sql.PreparedStatement.class : Statement.class},
                    (p, method, args) -> {
                        if ("addBatch".equals(method.getName())) addBatchCount++;
                        if ("executeBatch".equals(method.getName())) executeBatchCount++;
                        try {
                            return method.invoke(stmt, args);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }
    }

    @Test
    public void mysqlSessionConnectEnablesRewriteBatchedStatementsWithoutMutatingOriginal() {
        Connect mysql = new Connect();
        mysql.setDbtype("MYSQL");
        mysql.setProps(null);
        Connect session = DatabaseService.buildScriptImportSessionConnect(mysql);
        Assert.assertTrue(session != mysql, "MySQL session uses a copy of connect");
        Assert.assertEquals(null, mysql.getProps(), "original connect props untouched");
        org.json.JSONArray arr1 = new org.json.JSONArray(session.getProps());
        Assert.assertEquals(1, arr1.length(), "one rewrite prop entry added");
        Assert.assertEquals("true", arr1.getJSONObject(0).getString("propValue"), "rewrite value true");

        Connect mysqlWithProps = new Connect();
        mysqlWithProps.setDbtype("mysql");
        mysqlWithProps.setProps("[{\"propName\":\"useSSL\",\"propValue\":\"false\"},"
                + "{\"propName\":\"rewriteBatchedStatements\",\"propValue\":\"false\"}]");
        Connect session2 = DatabaseService.buildScriptImportSessionConnect(mysqlWithProps);
        org.json.JSONArray arr2 = new org.json.JSONArray(session2.getProps());
        Assert.assertEquals(2, arr2.length(), "existing rewrite entry updated in place, not duplicated");
        Assert.assertEquals("false", arr2.getJSONObject(0).getString("propValue"), "useSSL kept");
        Assert.assertEquals("true", arr2.getJSONObject(1).getString("propValue"), "rewrite switched to true");

        Connect sqlite = new Connect();
        sqlite.setDbtype("SQLITE");
        Assert.assertTrue(DatabaseService.buildScriptImportSessionConnect(sqlite) == sqlite,
                "non-MySQL connection properties unchanged");
    }
}
