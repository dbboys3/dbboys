package com.dbboys.dialect.postgresql;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import org.json.JSONArray;

import java.sql.SQLException;

/**
 * PostgreSQL dialect connection behavior: URL building, database/schema
 * catalog split, failure classification, and reconnect fallback.
 */
public class PostgresqlDialectTest {

    private PostgresqlDialect dialect;

    public void setUp() {
        dialect = new PostgresqlDialect();
    }

    private static Connect connect(String ip, String port, String catalog, String sessionCatalog) {
        Connect connect = new Connect();
        connect.setDbtype("POSTGRESQL");
        connect.setIp(ip);
        connect.setPort(port);
        connect.setCatalog(catalog);
        connect.setSessionCatalog(sessionCatalog);
        connect.setDriver("postgresql-42.7.3.jar");
        connect.setProps("[]");
        return connect;
    }

    @Test
    public void connectionParamsBuildUrl() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("dbhost", "5433", "sales", null));
        Assert.assertEquals("jdbc:postgresql://dbhost:5433/sales", params.getUrl(), "jdbc url");
        Assert.assertEquals("org.postgresql.Driver", params.getDriverClassName(), "driver class");
        Assert.assertEquals("file:extlib/POSTGRESQL/postgresql-42.7.3.jar", params.getJarFilePath(),
                "driver jar path");
    }

    @Test
    public void connectionParamsApplyDefaults() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("", null, "  ", null));
        Assert.assertEquals("jdbc:postgresql://127.0.0.1:5432/postgres", params.getUrl(),
                "blank host/port/catalog fall back to defaults");

        params = dialect.getConnectionParams(connect("dbhost", "5432", "  ", "hr"));
        Assert.assertEquals("jdbc:postgresql://dbhost:5432/hr", params.getUrl(),
                "blank catalog uses session catalog as database");
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("5432", dialect.defaultPort(), "default port");
        Assert.assertEquals("postgres", dialect.defaultDatabase(), "default database");
        Assert.assertEquals("public", dialect.defaultSchemaName(), "default schema");
        Assert.assertEquals("postgres", dialect.defaultUsername(), "default username");
        Assert.assertEquals("SELECT 1", dialect.testConnectionSql(), "test sql");
        Assert.assertTrue(dialect.supportsSessionInit(), "session init supported");
        Assert.assertTrue(new JSONArray(dialect.defaultConnectionProps()).length() > 0,
                "connection props are non-empty JSON");
    }

    @Test
    public void changeDatabaseFailureClassification() {
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("reset", "08006")),
                "SQLState 08xxx");
        Assert.assertEquals(ChangeDatabaseFailureKind.RETRY_WITH_NEW_CONNECTION,
                dialect.classifyChangeDatabaseFailure(new SQLException("no tx", "25P01")),
                "25P01 retries with a new connection");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(new SQLException("syntax", "42601")),
                "syntax error is OTHER");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(null), "null exception");
    }

    @Test
    public void reconnectFallbackDatabase() {
        Assert.assertEquals("postgres", dialect.reconnectFallbackDatabaseName(), "fallback database");
        Assert.assertEquals("sales",
                dialect.reconnectFallbackDatabaseName(connect("h", "1", "sales", null)),
                "fallback uses current catalog");
        Assert.assertEquals("postgres",
                dialect.reconnectFallbackDatabaseName(connect("h", "1", " ", null)),
                "blank catalog falls back");
        Assert.assertEquals("postgres", dialect.reconnectFallbackDatabaseName(null),
                "null connect falls back");
    }

    @Test
    public void setSessionCatalogSyncsCatalog() {
        Connect connect = connect("h", "5432", "olddb", null);
        dialect.setSessionCatalog(connect, "newdb");
        Assert.assertEquals("newdb", connect.getSessionCatalog(), "session catalog set");
        Assert.assertEquals("newdb", connect.getCatalog(), "catalog synced (db = catalog)");

        dialect.setSessionCatalog(null, "x");
        // no exception expected
    }
}
