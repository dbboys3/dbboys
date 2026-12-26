package com.dbboys.dialect.sqlserver;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.sql.SQLException;

/**
 * SQL Server dialect connection behavior: URL building with databaseName
 * parameter, no session init, and SQLState based failure classification.
 */
public class SqlserverDialectTest {

    private SqlserverDialect dialect;

    public void setUp() {
        dialect = new SqlserverDialect();
    }

    private static Connect connect(String ip, String port, String catalog) {
        Connect connect = new Connect();
        connect.setDbtype("SQLSERVER");
        connect.setIp(ip);
        connect.setPort(port);
        connect.setCatalog(catalog);
        connect.setProps("[]");
        return connect;
    }

    @Test
    public void connectionParamsBuildUrl() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("dbhost", "1434", "sales"));
        Assert.assertEquals("jdbc:sqlserver://dbhost:1434;databaseName=sales", params.getUrl(),
                "jdbc url");
        Assert.assertEquals("com.microsoft.sqlserver.jdbc.SQLServerDriver",
                params.getDriverClassName(), "driver class");
        Assert.assertEquals("file:extlib/SQLSERVER/mssql-jdbc-12.8.1.jre11.jar",
                params.getJarFilePath(), "default driver jar");
    }

    @Test
    public void connectionParamsApplyDefaults() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect(" ", " ", " "));
        Assert.assertEquals("jdbc:sqlserver://127.0.0.1:1433;databaseName=master", params.getUrl(),
                "blank host/port/catalog fall back to defaults");
    }

    @Test
    public void connectionParamsUseSelectedDriverJar() throws Exception {
        Connect connect = connect("h", "1433", "master");
        connect.setDriver("mssql-jdbc-12.6.1.jre11.jar");
        Assert.assertEquals("file:extlib/SQLSERVER/mssql-jdbc-12.6.1.jre11.jar",
                dialect.getConnectionParams(connect).getJarFilePath(), "selected driver jar");
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("1433", dialect.defaultPort(), "default port");
        Assert.assertEquals("master", dialect.defaultDatabase(), "default database");
        Assert.assertEquals("sa", dialect.defaultUsername(), "default username");
        Assert.assertEquals("SELECT 1", dialect.testConnectionSql(), "test sql");
        Assert.assertFalse(dialect.supportsSessionInit(),
                "schema is implicit (login default), no session init");
    }

    @Test
    public void reconnectFallbackDatabase() {
        Assert.assertEquals("master", dialect.reconnectFallbackDatabaseName(), "fallback database");
        Assert.assertEquals("sales",
                dialect.reconnectFallbackDatabaseName(connect("h", "1", "sales")),
                "fallback uses current catalog");
        Assert.assertEquals("master",
                dialect.reconnectFallbackDatabaseName(connect("h", "1", " ")),
                "blank catalog falls back");
        Assert.assertEquals("master", dialect.reconnectFallbackDatabaseName(null),
                "null connect falls back");
    }

    @Test
    public void changeDatabaseFailureClassification() {
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("broken", "08S01")),
                "08S01 disconnected");
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("reset", "08006")),
                "SQLState 08xxx");
        Assert.assertEquals(ChangeDatabaseFailureKind.RETRY_WITH_NEW_CONNECTION,
                dialect.classifyChangeDatabaseFailure(new SQLException("no tx", "25P01")),
                "25P01 retries with a new connection");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(new SQLException("denied", "28000")),
                "login failed is OTHER");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(null), "null exception");
    }

    @Test
    public void systemDatabaseAndSystemSchemaSeparated() {
        Assert.assertTrue(dialect.isSystemDatabase("master"), "master is system database");
        Assert.assertTrue(dialect.isSystemDatabase("tempdb"), "tempdb is system database");
        Assert.assertFalse(dialect.isSystemDatabase("sys"), "schema name sys is not a system database name");
        Assert.assertFalse(dialect.isSystemDatabase("db_owner"), "db_owner is not a system database");
        Assert.assertTrue(dialect.isSystemSchema("sys"), "sys is system schema");
        Assert.assertTrue(dialect.isSystemSchema("INFORMATION_SCHEMA"), "information_schema case-insensitive");
        Assert.assertTrue(dialect.isSystemSchema(" guest "), "guest trimmed and matched");
        Assert.assertTrue(dialect.isSystemSchema("db_owner"), "db_owner is system schema");
        Assert.assertFalse(dialect.isSystemSchema("dbo"), "dbo is not system schema");
        Assert.assertFalse(dialect.isSystemSchema("master"), "master is not a system schema");
    }
}
