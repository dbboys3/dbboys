package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatforms;
import com.dbboys.dialect.sqlite.SqliteDialect;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.service.datagen.ColumnGenerationSpec;
import com.dbboys.service.datagen.DataGenerationLoadResult;
import com.dbboys.service.datagen.DataGenRule;
import com.dbboys.service.datagen.RandomDataGenerator;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class TableServiceDataGenerationTest {

    private static final class DbFixture implements AutoCloseable {
        final Path dbFile;
        final String jdbcUrl;
        final Connection adminConn;
        final TableService service;
        final Connect connect;
        final DatabasePlatforms platforms;

        final AtomicInteger sessionConnectionOpens = new AtomicInteger();
        final AtomicInteger activeSessions = new AtomicInteger();
        final AtomicInteger peakActiveSessions = new AtomicInteger();
        final Set<Long> batchThreads = ConcurrentHashMap.newKeySet();
        volatile String sessionProbedSqlMode;

        DbFixture() throws Exception {
            dbFile = Files.createTempFile("dbboys-datagen-test-", ".sqlite");
            jdbcUrl = "jdbc:sqlite:" + dbFile.toAbsolutePath();
            adminConn = DriverManager.getConnection(jdbcUrl);
            try (Statement st = adminConn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA busy_timeout=10000");
            }

            ConnectionService cs = (ConnectionService) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{ConnectionService.class},
                    (p, m, a) -> {
                        if (m.getName().equals("getConnectionWithSessionInit")
                                || m.getName().equals("createConnection")) {
                            sessionConnectionOpens.incrementAndGet();
                            Connect sessionConnect = (Connect) a[0];
                            if (sessionProbedSqlMode != null) {
                                sessionConnect.setSqlmode(sessionProbedSqlMode);
                            }
                            Connection realSession = DriverManager.getConnection(jdbcUrl);
                            try (Statement st = realSession.createStatement()) {
                                st.execute("PRAGMA busy_timeout=10000");
                            }
                            activeSessions.incrementAndGet();
                            peakActiveSessions.accumulateAndGet(activeSessions.get(), Math::max);
                            return wrapSessionConnection(realSession);
                        }
                        return defaultValue(m.getReturnType());
                    });
            platforms = new DatabasePlatforms();
            platforms.register(new SqliteDialect());
            service = new TableService(cs, null, platforms);
            connect = new Connect();
            connect.setDbtype("SQLITE");
        }

        private Connection wrapSessionConnection(Connection realSession) {
            AtomicBoolean closed = new AtomicBoolean(false);
            InvocationHandler handler = (p, m, a) -> {
                String name = m.getName();
                if (name.equals("close") || name.equals("abort")) {
                    if (closed.compareAndSet(false, true)) {
                        try {
                            realSession.close();
                        } finally {
                            activeSessions.decrementAndGet();
                        }
                    }
                    return null;
                }
                if (name.equals("isClosed")) {
                    return closed.get() || realSession.isClosed();
                }
                Object result = invokeReal(realSession, m, a);
                if (name.equals("prepareStatement") && result instanceof PreparedStatement ps) {
                    return wrapPreparedStatement(ps);
                }
                return result;
            };
            return (Connection) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{Connection.class}, handler);
        }

        private PreparedStatement wrapPreparedStatement(PreparedStatement realPs) {
            InvocationHandler handler = (p, m, a) -> {
                if (m.getName().equals("executeBatch")) {
                    batchThreads.add(Thread.currentThread().getId());
                }
                return invokeReal(realPs, m, a);
            };
            return (PreparedStatement) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{PreparedStatement.class}, handler);
        }

        void executeSql(String sql) throws Exception {
            try (Statement st = adminConn.createStatement()) {
                st.execute(sql);
            }
        }

        long countRows(String table) throws Exception {
            try (Statement st = adminConn.createStatement();
                 ResultSet rs = st.executeQuery("select count(*) from " + table)) {
                rs.next();
                return rs.getLong(1);
            }
        }

        long queryLong(String sql) throws Exception {
            try (Statement st = adminConn.createStatement();
                 ResultSet rs = st.executeQuery(sql)) {
                rs.next();
                return rs.getLong(1);
            }
        }

        @Override
        public void close() throws Exception {
            try {
                adminConn.close();
            } finally {
                Files.deleteIfExists(dbFile);
                Path wal = dbFile.resolveSibling(dbFile.getFileName() + "-wal");
                Path shm = dbFile.resolveSibling(dbFile.getFileName() + "-shm");
                Files.deleteIfExists(wal);
                Files.deleteIfExists(shm);
            }
        }
    }

    @Test
    public void sqliteEndToEndGeneratesTypedRowsAndUsesDefaultsForSkippedColumns() throws Exception {
        try (DbFixture db = new DbFixture()) {
            db.executeSql("""
                    create table gen_user (
                        id integer primary key autoincrement,
                        name varchar(50) not null,
                        id_card varchar(18) not null,
                        bank_card varchar(19),
                        address varchar(60),
                        phone varchar(11),
                        age integer not null,
                        amount decimal(10,2),
                        status varchar(10) default 'INIT',
                        nickname varchar(30) not null default 'anon',
                        note varchar(50),
                        created_date date,
                        created_at timestamp,
                        payload blob
                    )
                    """);

            List<ColumnGenerationSpec> specs = List.of(
                    new ColumnGenerationSpec("name", DataGenRule.NAME, ""),
                    new ColumnGenerationSpec("id_card", DataGenRule.ID_CARD, ""),
                    new ColumnGenerationSpec("bank_card", DataGenRule.BANK_CARD, ""),
                    new ColumnGenerationSpec("address", DataGenRule.ADDRESS, ""),
                    new ColumnGenerationSpec("phone", DataGenRule.PHONE, ""),
                    new ColumnGenerationSpec("age", DataGenRule.RANDOM_INT, "18,60"),
                    new ColumnGenerationSpec("amount", DataGenRule.RANDOM_DECIMAL, "10,100"),
                    new ColumnGenerationSpec("status", DataGenRule.SKIP, ""),
                    new ColumnGenerationSpec("nickname", DataGenRule.FIXED, "mockNick"),
                    new ColumnGenerationSpec("note", DataGenRule.NULL, ""),
                    new ColumnGenerationSpec("created_date", DataGenRule.DATE, "2024-01-01,2024-12-31"),
                    new ColumnGenerationSpec("created_at", DataGenRule.DATETIME, "2024-06-01,2024-06-02"),
                    new ColumnGenerationSpec("payload", DataGenRule.RANDOM_BYTES, "16")
            );

            int inserted = db.service.generateTableDataSync(
                    db.connect, null, "gen_user", specs, 120, new BackgroundSqlTask(), null);
            Assert.assertEquals(120, inserted, "inserted row count returned");
            Assert.assertEquals(120L, db.countRows("gen_user"), "rows persisted and committed in SQLite");
            Assert.assertEquals(0, db.activeSessions.get(), "all worker sessions closed after generation");

            try (Statement st = db.adminConn.createStatement();
                 ResultSet rs = st.executeQuery("select * from gen_user order by id")) {
                int seen = 0;
                while (rs.next()) {
                    seen++;
                    Assert.assertTrue(rs.getInt("id") > 0, "auto generated primary key populated");
                    String name = rs.getString("name");
                    Assert.assertTrue(name != null && !name.isBlank(), "generated name non blank");
                    Assert.assertTrue(RandomDataGenerator.isValidIdCard(rs.getString("id_card")),
                            "stored ID card valid checksum");
                    Assert.assertTrue(RandomDataGenerator.isValidBankCardNumber(rs.getString("bank_card")),
                            "stored bank card valid checksum");
                    Assert.assertTrue(rs.getString("address") != null && !rs.getString("address").isBlank(),
                            "stored address non blank");
                    Assert.assertTrue(rs.getString("phone").matches("1[3-9][0-9]{9}"), "stored phone format");
                    int age = rs.getInt("age");
                    Assert.assertTrue(age >= 18 && age <= 60, "age within configured range");
                    BigDecimal amount = rs.getBigDecimal("amount");
                    Assert.assertTrue(amount != null && amount.compareTo(BigDecimal.TEN) >= 0
                            && amount.compareTo(new BigDecimal(100)) <= 0, "amount within configured range");
                    Assert.assertEquals("INIT", rs.getString("status"), "skipped column uses DB default");
                    Assert.assertEquals("mockNick", rs.getString("nickname"), "fixed value applied");
                    Assert.assertNull(rs.getObject("note"), "NULL rule stores null");
                    Assert.assertNotNull(rs.getDate("created_date"), "date generated and stored");
                    Assert.assertNotNull(rs.getTimestamp("created_at"), "datetime generated and stored");
                    Assert.assertEquals(16, rs.getBytes("payload").length, "binary generated and stored");
                }
                Assert.assertEquals(120, seen, "all generated rows read back");
            }
        }
    }

    @Test
    public void csvAndJsonImportsIgnoreGeneratedTargetColumns() throws Exception {
        try (DbFixture db = new DbFixture()) {
            db.executeSql("create table gen_import (base integer not null, "
                    + "doubled integer generated always as (base * 2) stored)");

            SqliteDialect delegatePlatform = new SqliteDialect();
            com.dbboys.core.MetadataRepository delegateMetadata = delegatePlatform.metadata();
            InvocationHandler metadataHandler = (proxy, method, args) -> {
                Object result = invokeReal(delegateMetadata, method, args);
                if ("getColumns".equals(method.getName()) && result instanceof List<?> columns) {
                    for (Object value : columns) {
                        if (value instanceof ColumnsInfo column && "doubled".equalsIgnoreCase(column.getColName())) {
                            column.setGenerationExpression("base * 2");
                            column.setIsNullable(false);
                        }
                    }
                }
                return result;
            };
            com.dbboys.core.MetadataRepository metadata =
                    (com.dbboys.core.MetadataRepository) Proxy.newProxyInstance(
                            getClass().getClassLoader(),
                            new Class<?>[]{com.dbboys.core.MetadataRepository.class},
                            metadataHandler);
            com.dbboys.core.DatabasePlatform generatedPlatform =
                    (com.dbboys.core.DatabasePlatform) Proxy.newProxyInstance(
                            getClass().getClassLoader(),
                            new Class<?>[]{com.dbboys.core.DatabasePlatform.class},
                            (proxy, method, args) -> {
                                if ("getDbType".equals(method.getName())) {
                                    return "SQLITE_GENERATED";
                                }
                                if ("metadata".equals(method.getName())) {
                                    return metadata;
                                }
                                return invokeReal(delegatePlatform, method, args);
                            });
            db.platforms.register(generatedPlatform);

            Connect generatedConnect = new Connect();
            generatedConnect.setDbtype("SQLITE_GENERATED");
            Path csv = Files.createTempFile("dbboys-import-generated-", ".csv");
            Path json = Files.createTempFile("dbboys-import-generated-", ".json");
            try {
                Files.writeString(csv, "base\n1\n2\n", StandardCharsets.UTF_8);
                int csvRows = db.service.importTableDataSync(
                        generatedConnect, new com.dbboys.model.Database("main"),
                        "gen_import", csv.toFile(), new BackgroundSqlTask());
                Assert.assertEquals(2, csvRows, "CSV imports writable column without requiring generated column");

                Files.writeString(json, "[{\"base\":3,\"doubled\":999}]", StandardCharsets.UTF_8);
                int jsonRows = db.service.importTableDataSync(
                        generatedConnect, new com.dbboys.model.Database("main"),
                        "gen_import", json.toFile(), new BackgroundSqlTask());
                Assert.assertEquals(1, jsonRows, "JSON imports writable columns only");

                try (Statement statement = db.adminConn.createStatement();
                     ResultSet rs = statement.executeQuery(
                             "select base, doubled from gen_import order by base")) {
                    int[][] expected = {{1, 2}, {2, 4}, {3, 6}};
                    for (int[] row : expected) {
                        Assert.assertTrue(rs.next(), "imported row exists");
                        Assert.assertEquals(row[0], rs.getInt("base"), "base column imported");
                        Assert.assertEquals(row[1], rs.getInt("doubled"),
                                "generated column recomputed instead of taking input value");
                    }
                }
            } finally {
                Files.deleteIfExists(csv);
                Files.deleteIfExists(json);
            }
        }
    }

    @Test
    public void columnLoaderReturnsRulesMetadataForSqlite() throws Exception {
        try (DbFixture db = new DbFixture()) {
            db.executeSql("create table col_load (name varchar(40) not null, age int default 1)");
            DataGenerationLoadResult loadResult = db.service.getColumnsForDataGeneration(
                    db.connect, null, "col_load");
            List<ColumnsInfo> columns = loadResult.columns();
            Assert.assertEquals(2, columns.size(), "columns loaded through service method");
            Assert.assertEquals("name", columns.get(0).getColName(), "first column name");
            Assert.assertFalse(columns.get(0).isIsNullable(), "not null metadata preserved");
            Assert.assertTrue(RandomDataGenerator.rulesForColumn(columns.get(0)).contains(DataGenRule.NAME),
                    "loaded VARCHAR column offers NAME rule");
            Assert.assertEquals("", loadResult.sqlMode(), "unsupported SQLMODE platform returns empty mode");
        }
    }

    @Test
    public void columnLoaderReusesSameSessionForRuntimeSqlMode() throws Exception {
        try (DbFixture db = new DbFixture()) {
            db.executeSql("create table col_load_mode (name varchar(40))");
            db.sessionProbedSqlMode = "sqlmode=mysql";
            int opensBefore = db.sessionConnectionOpens.get();

            DataGenerationLoadResult loadResult = db.service.getColumnsForDataGeneration(
                    db.connect, null, "col_load_mode");

            Assert.assertEquals("sqlmode=mysql", loadResult.sqlMode(),
                    "SQLMODE detected during column loading is returned to the dialog");
            Assert.assertEquals(opensBefore + 1, db.sessionConnectionOpens.get(),
                    "column loading does not open an extra session for SQLMODE display");
        }
    }

    @Test
    public void batchConstraintFailureRollsBackUncommittedRows() throws Exception {
        try (DbFixture db = new DbFixture()) {
            db.executeSql("create table gen_fail (id integer primary key, v integer not null check (v > 0))");
            List<ColumnGenerationSpec> specs = List.of(
                    new ColumnGenerationSpec("id", DataGenRule.SEQUENCE, "1"),
                    new ColumnGenerationSpec("v", DataGenRule.FIXED, "-5")
            );
            boolean failed = false;
            try {
                db.service.generateTableDataSync(db.connect, null, "gen_fail", specs, 20, 4,
                        new BackgroundSqlTask(), null);
            } catch (Exception expected) {
                failed = true;
            }
            Assert.assertTrue(failed, "CHECK constraint violation must fail generation");
            Assert.assertEquals(0L, db.countRows("gen_fail"), "failed batch rolled back, no partial rows left");
            Assert.assertEquals(0, db.activeSessions.get(), "failed parallel workers closed all connections");
        }
    }

    @Test
    public void missingRequiredColumnAndPrecancelAreRejectedWithoutWriting() throws Exception {
        try (DbFixture db = new DbFixture()) {
            db.executeSql("create table gen_req (id integer, name varchar(30) not null)");
            boolean failed = false;
            try {
                db.service.generateTableDataSync(db.connect, null, "gen_req",
                        List.of(new ColumnGenerationSpec("id", DataGenRule.SEQUENCE, "1")),
                        5, new BackgroundSqlTask(), null);
            } catch (Exception expected) {
                failed = true;
            }
            Assert.assertTrue(failed, "missing NOT NULL column rejected before insert");
            Assert.assertEquals(0L, db.countRows("gen_req"), "no rows inserted on validation error");

            BackgroundSqlTask cancelled = new BackgroundSqlTask();
            cancelled.cancel();
            boolean cancelledThrown = false;
            try {
                db.service.generateTableDataSync(db.connect, null, "gen_req",
                        List.of(new ColumnGenerationSpec("id", DataGenRule.SEQUENCE, "1"),
                                new ColumnGenerationSpec("name", DataGenRule.NAME, "")),
                        5, 8, cancelled, null);
            } catch (CancellationException expected) {
                cancelledThrown = true;
            }
            Assert.assertTrue(cancelledThrown, "pre-cancelled task throws CancellationException");
            Assert.assertEquals(0L, db.countRows("gen_req"), "cancelled task inserts no rows");
        }
    }

    @Test
    public void parallelWriteUsesIndependentConnectionsAndGlobalUniqueSequences() throws Exception {
        try (DbFixture db = new DbFixture()) {
            db.executeSql("create table gen_par (seq_val integer not null unique, payload varchar(80) not null)");
            List<ColumnGenerationSpec> specs = List.of(
                    new ColumnGenerationSpec("seq_val", DataGenRule.SEQUENCE, "1000"),
                    new ColumnGenerationSpec("payload", DataGenRule.RANDOM_TEXT, "40")
            );
            List<Integer> progress = Collections.synchronizedList(new ArrayList<>());

            int inserted = db.service.generateTableDataSync(
                    db.connect, null, "gen_par", specs, 6000, 4, new BackgroundSqlTask(), progress::add);

            Assert.assertEquals(6000, inserted, "parallel insert returns exact row count");
            Assert.assertEquals(6000L, db.countRows("gen_par"), "all parallel rows persisted");
            Assert.assertEquals(6000L, db.queryLong("select count(distinct seq_val) from gen_par"),
                    "sequence values globally unique across threads");
            Assert.assertEquals(1000L, db.queryLong("select min(seq_val) from gen_par"), "minimum sequence value");
            Assert.assertEquals(6999L, db.queryLong("select max(seq_val) from gen_par"), "maximum sequence value");
            Assert.assertEquals(5, db.sessionConnectionOpens.get(),
                    "one metadata session plus four independent worker sessions");
            Assert.assertEquals(4, db.batchThreads.size(), "all four worker threads executed batches");
            Assert.assertTrue(db.peakActiveSessions.get() >= 2, "worker sessions overlapped in time");
            Assert.assertEquals(0, db.activeSessions.get(), "no worker connection leaked");

            int previous = 0;
            for (Integer p : progress) {
                Assert.assertTrue(p != null && p > previous, "progress callbacks strictly monotonic");
                previous = p;
            }
            Assert.assertFalse(progress.isEmpty(), "progress callbacks emitted");
            Assert.assertEquals(Integer.valueOf(6000), progress.get(progress.size() - 1),
                    "last progress reaches total row count");
        }
    }

    @Test
    public void smallRowCountStillDistributesWorkAcrossSelectedThreadsAndCapsAtRowCount() throws Exception {
        try (DbFixture db = new DbFixture()) {
            db.executeSql("create table gen_small (seq_val integer primary key)");
            List<ColumnGenerationSpec> specs = List.of(
                    new ColumnGenerationSpec("seq_val", DataGenRule.SEQUENCE, "1"));

            Assert.assertEquals(6, db.service.generateTableDataSync(
                    db.connect, null, "gen_small", specs, 6, 32, new BackgroundSqlTask(), null),
                    "six rows inserted with capped workers");
            Assert.assertEquals(6, db.batchThreads.size(),
                    "six rows with 32 threads are distributed to six worker threads");
            Assert.assertEquals(7, db.sessionConnectionOpens.get(),
                    "worker count capped to row count (1 metadata + 6 worker sessions)");
            Assert.assertEquals(6L, db.queryLong("select count(distinct seq_val) from gen_small"),
                    "all rows distinct");
            Assert.assertEquals(0, db.activeSessions.get(), "capped workers all closed connections");

            db.batchThreads.clear();
            db.sessionConnectionOpens.set(0);
            db.executeSql("create table gen_small2 (seq_val integer primary key)");
            Assert.assertEquals(40, db.service.generateTableDataSync(
                    db.connect, null, "gen_small2", specs, 40, 8, new BackgroundSqlTask(), null),
                    "forty rows inserted with eight workers");
            Assert.assertEquals(8, db.batchThreads.size(), "all eight selected threads wrote batches");
            Assert.assertEquals(9, db.sessionConnectionOpens.get(), "eight workers each reused one session");
        }
    }

    @Test
    public void writeThreadCountOutsideOneToThirtyTwoRejectedBeforeConnecting() throws Exception {
        for (int invalid : new int[]{-1, 0, 33, 100}) {
            try (DbFixture db = new DbFixture()) {
                db.executeSql("create table gen_th (seq_val integer)");
                boolean rejected = false;
                try {
                    db.service.generateTableDataSync(db.connect, null, "gen_th",
                            List.of(new ColumnGenerationSpec("seq_val", DataGenRule.SEQUENCE, "1")),
                            10, invalid, new BackgroundSqlTask(), null);
                } catch (IllegalArgumentException expected) {
                    rejected = true;
                }
                Assert.assertTrue(rejected, "invalid writeThreads rejected: " + invalid);
                Assert.assertEquals(0, db.sessionConnectionOpens.get(), "no DB session opened for invalid threads");
            }
        }
    }

    @Test
    public void readOnlyConnectGenerationRejectedBeforeAnySessionOpened() throws Exception {
        try (DbFixture db = new DbFixture()) {
            db.executeSql("create table gen_ro (seq_val integer)");
            db.connect.setReadonly(true);
            boolean rejected = false;
            try {
                db.service.generateTableDataSync(db.connect, null, "gen_ro",
                        List.of(new ColumnGenerationSpec("seq_val", DataGenRule.SEQUENCE, "1")),
                        10, 4, new BackgroundSqlTask(), null);
            } catch (IllegalStateException expected) {
                rejected = true;
            }
            Assert.assertTrue(rejected, "read-only connect must reject generation at service layer");
            Assert.assertEquals(0, db.sessionConnectionOpens.get(), "no session opened for read-only generation");
            Assert.assertEquals(0L, db.countRows("gen_ro"), "no rows written on read-only connect");
        }
    }

    private static Object invokeReal(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        return 0;
    }
}
