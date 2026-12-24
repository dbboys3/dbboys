package com.dbboys.dialect.kingbase;

import com.dbboys.core.SqlErrorPosition;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * KingbaseES SQL execution repository: schema switching (SET search_path),
 * EXPLAIN normalization, session recovery classification, error position, and
 * the dialect's sessionInit/testConnection behavior over a stubbed JDBC connection.
 */
public class KingbaseSqlexeRepositoryTest {

    private KingbaseSqlexeRepository repository;

    public void setUp() {
        repository = new KingbaseSqlexeRepository();
    }

    /** Minimal JDBC stub: records executed SQL and serves scripted query results. */
    private static final class JdbcStub implements InvocationHandler {
        final List<String> executedSql = new ArrayList<>();
        final List<String> preparedSql = new ArrayList<>();
        final List<List<String>> queryRows = new ArrayList<>();
        final List<List<Object>> preparedRows = new ArrayList<>();
        SQLException executeFailure;

        Connection connection() {
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{Connection.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            switch (name) {
                case "createStatement":
                    return statement();
                case "prepareStatement":
                    preparedSql.add((String) args[0]);
                    return preparedStatement();
                case "close":
                case "abort":
                    return null;
                case "isClosed":
                    return false;
                case "getAutoCommit":
                    return true;
                case "toString":
                    return "JdbcStub";
                default:
                    return defaultValue(method.getReturnType());
            }
        }

        private java.sql.PreparedStatement preparedStatement() {
            InvocationHandler handler = (proxy, method, args) -> {
                switch (method.getName()) {
                    case "executeQuery":
                        return resultSet(preparedRows.isEmpty() ? List.of() : preparedRows.remove(0));
                    case "setQueryTimeout":
                    case "setObject":
                    case "setString":
                    case "setInt":
                    case "close":
                        return null;
                    case "toString":
                        return "JdbcStubPreparedStatement";
                    default:
                        return defaultValue(method.getReturnType());
                }
            };
            return (java.sql.PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{java.sql.PreparedStatement.class}, handler);
        }

        private Statement statement() {
            InvocationHandler handler = (proxy, method, args) -> {
                String name = method.getName();
                switch (name) {
                    case "execute":
                        executedSql.add((String) args[0]);
                        if (executeFailure != null) {
                            throw executeFailure;
                        }
                        return Boolean.TRUE;
                    case "executeQuery":
                        executedSql.add((String) args[0]);
                        if (executeFailure != null) {
                            throw executeFailure;
                        }
                        List<String> rows = queryRows.isEmpty() ? List.of() : queryRows.remove(0);
                        return resultSet(new ArrayList<>(rows));
                    case "close":
                        return null;
                    case "toString":
                        return "JdbcStubStatement";
                    default:
                        return defaultValue(method.getReturnType());
                }
            };
            return (Statement) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{Statement.class}, handler);
        }

        private static ResultSet resultSet(List<?> rows) {
            InvocationHandler handler = new InvocationHandler() {
                private int index = -1;

                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    switch (method.getName()) {
                        case "next":
                            return ++index < rows.size();
                        case "getString":
                            Object value = rows.get(index);
                            return value == null ? null : value.toString();
                        case "getBoolean":
                            return rows.get(index);
                        case "close":
                            return null;
                        case "toString":
                            return "JdbcStubResultSet";
                        default:
                            return defaultValue(method.getReturnType());
                    }
                }
            };
            return (ResultSet) Proxy.newProxyInstance(KingbaseSqlexeRepositoryTest.class.getClassLoader(),
                    new Class<?>[]{ResultSet.class}, handler);
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) {
                return Boolean.FALSE;
            }
            if (type == int.class || type == long.class || type == short.class || type == byte.class) {
                return 0;
            }
            if (type == double.class || type == float.class) {
                return 0.0;
            }
            return null;
        }
    }

    // ------------------------------------------------------------------
    // setDatabase / search_path
    // ------------------------------------------------------------------

    @Test
    public void setDatabaseIssuesSetSearchPath() throws Exception {
        JdbcStub stub = new JdbcStub();
        repository.setDatabase(stub.connection(), "hr");
        Assert.assertEquals(1, stub.executedSql.size(), "one statement executed");
        Assert.assertEquals("SET search_path TO \"hr\"", stub.executedSql.get(0), "search_path sql");
    }

    @Test
    public void setDatabaseEscapesDoubleQuotes() throws Exception {
        JdbcStub stub = new JdbcStub();
        repository.setDatabase(stub.connection(), "we\"ird");
        Assert.assertEquals("SET search_path TO \"we\"\"ird\"", stub.executedSql.get(0),
                "double quotes escaped");
    }

    @Test
    public void setDatabaseIgnoresNullAndBlank() throws Exception {
        JdbcStub stub = new JdbcStub();
        repository.setDatabase(stub.connection(), null);
        repository.setDatabase(stub.connection(), "   ");
        repository.setDatabase(null, "hr");
        Assert.assertTrue(stub.executedSql.isEmpty(), "no statement for null/blank input");
    }

    // ------------------------------------------------------------------
    // sessionInit / testConnection via the dialect
    // ------------------------------------------------------------------

    @Test
    public void sessionInitAppliesSchemaViaSearchPath() throws Exception {
        KingbaseDialect dialect = new KingbaseDialect();
        JdbcStub stub = new JdbcStub();
        stub.preparedRows.add(List.of(Boolean.FALSE)); // "hr" is not a database -> schema

        Connect connect = new Connect();
        connect.setCatalog("test");
        connect.setSessionCatalog("hr");
        dialect.sessionInit(stub.connection(), connect);

        Assert.assertEquals(1, stub.preparedSql.size(), "database existence probed");
        Assert.assertContains(stub.preparedSql.get(0), "pg_catalog.pg_database", "probe query");
        Assert.assertEquals(List.of("SET search_path TO \"hr\""), stub.executedSql,
                "schema session catalog applied via search_path");
    }

    @Test
    public void sessionInitOnCurrentDatabaseIsNoop() throws Exception {
        KingbaseDialect dialect = new KingbaseDialect();
        JdbcStub stub = new JdbcStub();
        stub.preparedRows.add(List.of(Boolean.TRUE)); // "test" is a database
        stub.preparedRows.add(List.of("test"));        // current_database() is already "test"

        Connect connect = new Connect();
        connect.setCatalog("test");
        connect.setSessionCatalog("test");
        dialect.sessionInit(stub.connection(), connect);

        Assert.assertTrue(stub.executedSql.isEmpty(), "already on target database, no search_path");
    }

    @Test
    public void sessionInitToOtherDatabaseRequestsReconnect() {
        KingbaseDialect dialect = new KingbaseDialect();
        JdbcStub stub = new JdbcStub();
        stub.preparedRows.add(List.of(Boolean.TRUE)); // "sales" is a database
        stub.preparedRows.add(List.of("test"));       // current database is "test"

        Connect connect = new Connect();
        connect.setCatalog("test");
        connect.setSessionCatalog("sales");
        try {
            dialect.sessionInit(stub.connection(), connect);
            Assert.fail("cross-database session init should request reconnect");
        } catch (SQLException e) {
            Assert.assertEquals("25P01", e.getSQLState(), "25P01 asks for a new connection");
        } catch (Exception e) {
            Assert.fail("expected SQLException but got " + e);
        }
    }

    @Test
    public void sessionInitSkipsWhenNoCatalogAtAll() throws Exception {
        KingbaseDialect dialect = new KingbaseDialect();
        JdbcStub stub = new JdbcStub();

        Connect connect = new Connect();
        dialect.sessionInit(stub.connection(), connect);
        Assert.assertTrue(stub.executedSql.isEmpty(), "no session init without any catalog");
        Assert.assertTrue(stub.preparedSql.isEmpty(), "no probe without any catalog");
    }

    @Test
    public void testConnectionRunsSelectOne() {
        KingbaseDialect dialect = new KingbaseDialect();
        JdbcStub stub = new JdbcStub();
        stub.queryRows.add(List.of("1"));
        Assert.assertTrue(dialect.testConnection(stub.connection()), "SELECT 1 succeeds");
        Assert.assertEquals(List.of("SELECT 1"), stub.executedSql, "test connection sql sent");
        Assert.assertFalse(dialect.testConnection(null), "null connection fails");

        JdbcStub failing = new JdbcStub();
        failing.executeFailure = new SQLException("connection refused", "08001");
        Assert.assertFalse(dialect.testConnection(failing.connection()), "broken connection fails");
    }

    // ------------------------------------------------------------------
    // explain
    // ------------------------------------------------------------------

    @Test
    public void explainPrefixesAndCollectsPlanLines() throws Exception {
        JdbcStub stub = new JdbcStub();
        stub.queryRows.add(List.of("Seq Scan on t  (cost=0.00..1.00 rows=1 width=4)",
                "Planning Time: 0.01 ms"));
        String plan = repository.explain(stub.connection(), "select * from t");
        Assert.assertEquals("EXPLAIN (FORMAT TEXT) select * from t", stub.executedSql.get(0),
                "explain prefix");
        Assert.assertContains(plan, "Seq Scan on t", "first plan line");
        Assert.assertContains(plan, "Planning Time", "second plan line");
        Assert.assertTrue(plan.endsWith("\n"), "plan ends with newline");
    }

    @Test
    public void explainStripsTrailingSemicolon() throws Exception {
        JdbcStub stub = new JdbcStub();
        stub.queryRows.add(List.of("plan"));
        repository.explain(stub.connection(), "select * from t;");
        Assert.assertEquals("EXPLAIN (FORMAT TEXT) select * from t", stub.executedSql.get(0),
                "trailing semicolon removed");
    }

    @Test
    public void explainIgnoresBlankSql() throws Exception {
        JdbcStub stub = new JdbcStub();
        Assert.assertEquals("", repository.explain(stub.connection(), "  "), "blank sql");
        Assert.assertEquals("", repository.explain(stub.connection(), null), "null sql");
        Assert.assertEquals("", repository.explain(null, "select 1"), "null connection");
        Assert.assertTrue(stub.executedSql.isEmpty(), "nothing executed for blank input");
    }

    // ------------------------------------------------------------------
    // session recovery
    // ------------------------------------------------------------------

    @Test
    public void sessionRecoveryClassification() {
        Assert.assertTrue(repository.requiresSessionRecovery(new SQLException("reset", "08006")),
                "08006 requires recovery");
        Assert.assertTrue(repository.requiresSessionRecovery(new SQLException("eof", "08P01")),
                "08P01 requires recovery");
        Assert.assertTrue(repository.requiresSessionRecovery(new SQLException("idle tx", "25P01")),
                "25P01 requires recovery");
        Assert.assertFalse(repository.requiresSessionRecovery(new SQLException("syntax", "42601")),
                "syntax error does not");
        Assert.assertFalse(repository.requiresSessionRecovery(new SQLException("no state")),
                "null state does not");
        Assert.assertFalse(repository.requiresSessionRecovery(null), "null exception does not");
    }

    @Test
    public void recoverSessionReappliesSearchPath() throws Exception {
        JdbcStub stub = new JdbcStub();
        repository.recoverSession(stub.connection(), "hr");
        Assert.assertEquals(List.of("SET search_path TO \"hr\""), stub.executedSql,
                "recover session re-applies search_path");
    }

    @Test
    public void autoCommitsDdl() {
        Assert.assertFalse(repository.autoCommitsDdl(), "kingbase ddl participates in transaction");
        Assert.assertFalse(repository.autoCommitsDdl("sqlmode=oracle"),
                "kingbase oracle-compatible ddl participates in transaction");
    }

    // ------------------------------------------------------------------
    // error position
    // ------------------------------------------------------------------

    @Test
    public void errorPositionFallsBackToQuotedToken() {
        String sql = "select id from accountss where id = 1";
        SQLException error = new SQLException(
                "ERROR: relation \"accountss\" does not exist\n  Position: 15", "42P01");
        SqlErrorPosition position = repository.locateErrorPosition(null, error, sql, error.getMessage());
        Assert.assertNotNull(position, "quoted token located");
        Assert.assertEquals(sql.indexOf("accountss"), position.offset(), "token offset");
    }

    @Test
    public void errorPositionReturnsNullWhenNothingMatches() {
        SqlErrorPosition position = repository.locateErrorPosition(null,
                new SQLException("some opaque failure"), "select 1", "some opaque failure");
        Assert.assertNull(position, "no position for opaque error");
    }

    @Test
    public void errorPositionToleratesNullError() {
        String sql = "select * from mytable";
        SqlErrorPosition position = repository.locateErrorPosition(null, null, sql,
                "ERROR: relation \"mytable\" does not exist");
        Assert.assertNotNull(position, "message fallback still works without exception");
        Assert.assertEquals(sql.indexOf("mytable"), position.offset(), "token offset");
    }
}
