package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatforms;
import com.dbboys.dialect.sqlite.SqliteDialect;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.service.datagen.ColumnGenerationSpec;
import com.dbboys.service.datagen.DataGenRule;
import com.dbboys.service.datagen.RandomDataGenerator;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CancellationException;

public class TableServiceDataGenerationTest {

    private static final class DbFixture implements AutoCloseable {
        final Connection realConn;
        final Connection proxyConn;
        final TableService service;
        final Connect connect;
        final DatabasePlatforms platforms;

        DbFixture() throws Exception {
            realConn = DriverManager.getConnection("jdbc:sqlite::memory:");
            InvocationHandler connHandler = (p, m, a) -> {
                if (m.getName().equals("close") || m.getName().equals("abort")) {
                    return null;
                }
                return invokeReal(realConn, m, a);
            };
            proxyConn = (Connection) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{Connection.class}, connHandler);

            ConnectionService cs = (ConnectionService) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[]{ConnectionService.class},
                    (p, m, a) -> {
                        if (m.getName().equals("getConnectionWithSessionInit")
                                || m.getName().equals("createConnection")) {
                            return proxyConn;
                        }
                        return defaultValue(m.getReturnType());
                    });
            platforms = new DatabasePlatforms();
            platforms.register(new SqliteDialect());
            service = new TableService(cs, null, platforms);
            connect = new Connect();
            connect.setDbtype("SQLITE");
        }

        void executeSql(String sql) throws Exception {
            try (Statement st = realConn.createStatement()) {
                st.execute(sql);
            }
        }

        long countRows(String table) throws Exception {
            try (Statement st = realConn.createStatement();
                 ResultSet rs = st.executeQuery("select count(*) from " + table)) {
                rs.next();
                return rs.getLong(1);
            }
        }

        @Override
        public void close() throws Exception {
            realConn.close();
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

            try (Statement st = db.realConn.createStatement();
                 ResultSet rs = st.executeQuery("select * from gen_user order by id")) {
                int seen = 0;
                while (rs.next()) {
                    seen++;
                    Assert.assertTrue(rs.getInt("id") > 0, "auto generated primary key populated");
                    String name = rs.getString("name");
                    Assert.assertTrue(name != null && !name.isBlank(), "generated name non blank");
                    Assert.assertTrue(RandomDataGenerator.isValidIdCard(rs.getString("id_card")),
                            "stored ID card valid checksum");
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
    public void columnLoaderReturnsRulesMetadataForSqlite() throws Exception {
        try (DbFixture db = new DbFixture()) {
            db.executeSql("create table col_load (name varchar(40) not null, age int default 1)");
            List<ColumnsInfo> columns = db.service.getColumnsForDataGeneration(db.connect, null, "col_load");
            Assert.assertEquals(2, columns.size(), "columns loaded through service method");
            Assert.assertEquals("name", columns.get(0).getColName(), "first column name");
            Assert.assertFalse(columns.get(0).isIsNullable(), "not null metadata preserved");
            Assert.assertTrue(RandomDataGenerator.rulesForColumn(columns.get(0)).contains(DataGenRule.NAME),
                    "loaded VARCHAR column offers NAME rule");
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
                db.service.generateTableDataSync(db.connect, null, "gen_fail", specs, 20, new BackgroundSqlTask(), null);
            } catch (Exception expected) {
                failed = true;
            }
            Assert.assertTrue(failed, "CHECK constraint violation must fail generation");
            Assert.assertEquals(0L, db.countRows("gen_fail"), "failed batch rolled back, no partial rows left");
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
                        5, cancelled, null);
            } catch (CancellationException expected) {
                cancelledThrown = true;
            }
            Assert.assertTrue(cancelledThrown, "pre-cancelled task throws CancellationException");
            Assert.assertEquals(0L, db.countRows("gen_req"), "cancelled task inserts no rows");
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
