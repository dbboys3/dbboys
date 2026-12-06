package com.dbboys.dialect.db2;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.sql.SQLException;

/**
 * DB2 dialect connection behavior: JCC URL building, schema (session catalog)
 * derived from the uppercase username without touching the catalog, and
 * SQLState based failure classification.
 */
public class Db2DialectTest {

    private Db2Dialect dialect;

    public void setUp() {
        dialect = new Db2Dialect();
    }

    private static Connect connect(String ip, String port, String catalog, String username) {
        Connect connect = new Connect();
        connect.setDbtype("DB2");
        connect.setIp(ip);
        connect.setPort(port);
        connect.setCatalog(catalog);
        connect.setUsername(username);
        connect.setProps("[]");
        return connect;
    }

    @Test
    public void connectionParamsBuildJccUrl() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("dbhost", "50001", "books", "db2inst1"));
        Assert.assertEquals("jdbc:db2://dbhost:50001/books", params.getUrl(), "jcc url");
        Assert.assertEquals("com.ibm.db2.jcc.DB2Driver", params.getDriverClassName(), "driver class");
        Assert.assertEquals("file:extlib/DB2/jcc-11.5.9.0.jar", params.getJarFilePath(),
                "default driver jar");
    }

    @Test
    public void connectionParamsApplyDefaults() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect(" ", " ", " ", null));
        Assert.assertEquals("jdbc:db2://127.0.0.1:50000/sample", params.getUrl(),
                "blank host/port/catalog fall back to defaults");
    }

    @Test
    public void connectionParamsUseSelectedDriverJar() throws Exception {
        Connect connect = connect("h", "50000", "sample", "db2inst1");
        connect.setDriver("jcc-11.5.8.0.jar");
        Assert.assertEquals("file:extlib/DB2/jcc-11.5.8.0.jar",
                dialect.getConnectionParams(connect).getJarFilePath(), "selected driver jar");
    }

    @Test
    public void blankSessionCatalogDefaultsToUppercaseUsername() throws Exception {
        Connect connect = connect("h", "50000", "sample", "db2inst1");
        dialect.getConnectionParams(connect);
        Assert.assertEquals("DB2INST1", connect.getSessionCatalog(),
                "schema defaults to uppercase username");

        Connect explicit = connect("h", "50000", "sample", "db2inst1");
        explicit.setSessionCatalog("hr");
        dialect.getConnectionParams(explicit);
        Assert.assertEquals("hr", explicit.getSessionCatalog(), "explicit schema preserved");
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("50000", dialect.defaultPort(), "default port");
        Assert.assertEquals("sample", dialect.defaultDatabase(), "default database");
        Assert.assertEquals("db2inst1", dialect.defaultUsername(), "default username");
        Assert.assertEquals("SELECT 1 FROM SYSIBM.SYSDUMMY1", dialect.testConnectionSql(), "test sql");
        Assert.assertTrue(dialect.supportsSessionInit(), "session init supported");
        Assert.assertTrue(dialect.requiresDatabaseName(), "database name required");
        Assert.assertEquals("[]", dialect.defaultConnectionProps(), "no connection props");
    }

    @Test
    public void sessionCatalogFallsBackToUsernameVerbatim() {
        Connect connect = connect("h", "50000", "sample", "db2inst1");
        Assert.assertEquals("db2inst1", dialect.getSessionCatalog(connect),
                "session catalog falls back to username");
        Assert.assertEquals("", dialect.getSessionCatalog(null), "null connect");
    }

    @Test
    public void setSessionCatalogNeverTouchesCatalog() {
        // catalog 是 JDBC URL 里的库名；模式切换只能写 sessionCatalog
        Connect connect = connect("h", "50000", "sample", "db2inst1");
        dialect.setSessionCatalog(connect, "HR");
        Assert.assertEquals("HR", connect.getSessionCatalog(), "schema set");
        Assert.assertEquals("sample", connect.getCatalog(), "catalog (database) untouched");

        dialect.setSessionCatalog(null, "X");
        // no exception expected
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
}
