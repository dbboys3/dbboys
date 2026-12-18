package com.dbboys.dialect.informix;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.sql.SQLException;

/**
 * Informix dialect connection behavior: informix-sqli URL building (direct and
 * sqlhosts named-server), session catalog resolution, and error-code based
 * failure classification.
 */
public class InformixDialectTest {

    private InformixDialect dialect;

    public void setUp() {
        dialect = new InformixDialect();
    }

    private static Connect connect(String ip, String port, String catalog) {
        Connect connect = new Connect();
        connect.setDbtype("INFORMIX");
        connect.setIp(ip);
        connect.setPort(port);
        connect.setCatalog(catalog);
        connect.setDriver("jdbc-14.10.jar");
        connect.setProps("[]");
        return connect;
    }

    @Test
    public void defaultConnectionPropsDisableLobCache() {
        String props = dialect.defaultConnectionProps();
        Assert.assertContains(props,
                "\"propName\":\"LOBCACHE\",\"propValue\":\"-1\"",
                "Informix defaults LOBCACHE to -1");
        Assert.assertNotContains(props,
                "\"propName\":\"LOBCACHE\",\"propValue\":\"\"",
                "Informix must not leave LOBCACHE empty");
    }

    @Test
    public void connectionParamsBuildDirectUrl() {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("dbhost", "9089", "stores"));
        Assert.assertEquals("jdbc:informix-sqli://dbhost:9089/stores", params.getUrl(), "direct url");
        Assert.assertEquals("com.informix.jdbc.IfxDriver", params.getDriverClassName(), "driver class");
        Assert.assertEquals("file:extlib/INFORMIX/jdbc-14.10.jar", params.getJarFilePath(),
                "driver jar path");
    }

    @Test
    public void connectionParamsApplyDefaults() {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect(" ", " ", " "));
        Assert.assertEquals("jdbc:informix-sqli://127.0.0.1:9088/sysmaster", params.getUrl(),
                "blank host/port/catalog fall back to defaults");
    }

    @Test
    public void connectionParamsBuildSqlhostsUrlForNamedServer() {
        Connect connect = connect("dbhost", "9088", "stores");
        connect.setProps("[{\"propName\":\"INFORMIXSERVER\",\"propValue\":\"ol_informix\"}]");
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(connect);
        Assert.assertEquals(
                "jdbc:informix-sqli:/stores:SQLH_TYPE=FILE;SQLH_FILE=extlib/INFORMIX/sqlhosts;",
                params.getUrl(), "named server uses sqlhosts file");
    }

    @Test
    public void sessionCatalogResolutionAndSync() {
        Connect connect = connect("h", "9088", "stores");
        dialect.getConnectionParams(connect);
        Assert.assertEquals("stores", connect.getSessionCatalog(), "catalog becomes session catalog");

        Connect blank = connect("h", "9088", null);
        dialect.getConnectionParams(blank);
        Assert.assertEquals("sysmaster", blank.getSessionCatalog(),
                "blank catalog falls back to sysmaster");
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("9088", dialect.defaultPort(), "default port");
        Assert.assertEquals("sysmaster", dialect.defaultDatabase(), "default database");
        Assert.assertEquals("informix", dialect.defaultUsername(), "default username");
        Assert.assertEquals("select first 1 tabid from systables", dialect.testConnectionSql(),
                "test sql");
        Assert.assertFalse(dialect.supportsSessionInit(), "no session init for informix");
        Assert.assertEquals("sysmaster", dialect.reconnectFallbackDatabaseName(),
                "reconnect fallback is sysmaster");
    }

    @Test
    public void changeDatabaseFailureClassification() {
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("system error", null, -79716)),
                "-79716 disconnected");
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("listen", null, -79730)),
                "-79730 disconnected");
        Assert.assertEquals(ChangeDatabaseFailureKind.RETRY_WITH_NEW_CONNECTION,
                dialect.classifyChangeDatabaseFailure(new SQLException("db locale", null, -23197)),
                "-23197 retries with a new connection");
        Assert.assertEquals(ChangeDatabaseFailureKind.RETRY_WITH_NEW_CONNECTION,
                dialect.classifyChangeDatabaseFailure(new SQLException("no db", null, -349)),
                "-349 retries with a new connection");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(new SQLException("syntax", null, -201)),
                "syntax error is OTHER");
    }

    @Test
    public void dragSelectUsesRowid() {
        Assert.assertEquals("select rowid,* from t;", dialect.metadataTreeDragTableSelectSql("t"),
                "plain table keeps owner-less rowid select");
        Assert.assertEquals("select ifx_row_id,* from t;",
                dialect.metadataTreeDragFragmentTableSelectSql("t"), "fragment table uses ifx_row_id");
    }
}
