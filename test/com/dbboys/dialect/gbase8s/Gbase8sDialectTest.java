package com.dbboys.dialect.gbase8s;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * GBase 8S dialect connection behavior: gbasedbt-sqli URL building (direct and
 * sqlhosts named-server), session catalog resolution, sqlmode session init,
 * and error-code based failure classification.
 */
public class Gbase8sDialectTest {

    private Gbase8sDialect dialect;

    public void setUp() {
        dialect = new Gbase8sDialect();
    }

    private static Connect connect(String ip, String port, String catalog) {
        Connect connect = new Connect();
        connect.setDbtype("GBASE 8S");
        connect.setIp(ip);
        connect.setPort(port);
        connect.setCatalog(catalog);
        connect.setDriver("gbasedbtjdbc_3.6.3_3X4_1_406d4c.jar");
        connect.setProps("[]");
        return connect;
    }

    @Test
    public void defaultConnectionPropsDisableLobCache() {
        String props = dialect.defaultConnectionProps();
        Assert.assertContains(props,
                "\"propName\":\"LOBCACHE\",\"propValue\":\"-1\"",
                "GBase 8s defaults LOBCACHE to -1");
        Assert.assertNotContains(props,
                "\"propName\":\"LOBCACHE\",\"propValue\":\"\"",
                "GBase 8s must not leave LOBCACHE empty");
    }

    @Test
    public void connectionParamsBuildDirectUrl() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("dbhost", "9089", "stores"));
        Assert.assertEquals("jdbc:gbasedbt-sqli://dbhost:9089/stores", params.getUrl(), "direct url");
        Assert.assertEquals("com.gbasedbt.jdbc.Driver", params.getDriverClassName(), "driver class");
        Assert.assertEquals("file:extlib/GBASE 8S/gbasedbtjdbc_3.6.3_3X4_1_406d4c.jar",
                params.getJarFilePath(), "driver jar path");
    }

    @Test
    public void connectionParamsBuildSqlhostsUrlForNamedServer() throws Exception {
        Connect connect = connect("dbhost", "9088", "stores");
        connect.setProps("[{\"propName\":\"GBASEDBTSERVER\",\"propValue\":\"ol_gbase\"}]");
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(connect);
        Assert.assertEquals(
                "jdbc:gbasedbt-sqli:/stores:SQLH_TYPE=FILE;SQLH_FILE=extlib/GBASE 8S/sqlhosts;",
                params.getUrl(), "named server uses sqlhosts file");
    }

    @Test
    public void sessionCatalogResolutionAndSync() throws Exception {
        Connect connect = connect("h", "9088", "stores");
        dialect.getConnectionParams(connect);
        Assert.assertEquals("stores", connect.getSessionCatalog(), "catalog becomes session catalog");

        Connect blank = connect("h", "9088", "  ");
        dialect.getConnectionParams(blank);
        Assert.assertEquals("sysmaster", blank.getSessionCatalog(),
                "blank catalog falls back to sysmaster");

        Connect explicit = connect("h", "9088", "stores");
        explicit.setSessionCatalog("otherdb");
        dialect.getConnectionParams(explicit);
        Assert.assertEquals("otherdb", explicit.getSessionCatalog(), "explicit session catalog wins");
    }

    @Test
    public void sessionInitPreservesServerDefaultSqlmode() throws Exception {
        List<String> executed = new ArrayList<>();
        Connection conn = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    if ("createStatement".equals(method.getName())) {
                        return Proxy.newProxyInstance(getClass().getClassLoader(),
                                new Class<?>[]{java.sql.Statement.class}, (p2, m2, a2) -> {
                                    if ("execute".equals(m2.getName())) {
                                        executed.add((String) a2[0]);
                                        return Boolean.TRUE;
                                    }
                                    return null;
                                });
                    }
                    return null;
                });
        dialect.sessionInit(conn, connect("h", "9088", "stores"));
        Assert.assertEquals(List.of(), executed,
                "session init must not change SQLMODE; catalog operations scope it explicitly");
    }

    @Test
    public void currentSqlModeProbeIsReadOnly() throws Exception {
        List<String> modeChanges = new ArrayList<>();
        Connection conn = (Connection) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    if (!"createStatement".equals(method.getName())) {
                        return null;
                    }
                    return Proxy.newProxyInstance(
                            getClass().getClassLoader(),
                            new Class<?>[]{java.sql.Statement.class}, (p2, operation, values) -> {
                                if ("executeQuery".equals(operation.getName())) {
                                    throw new SQLException("feature unavailable");
                                }
                                if ("execute".equals(operation.getName())
                                        || "executeUpdate".equals(operation.getName())) {
                                    modeChanges.add(String.valueOf(values[0]));
                                }
                                return null;
                            });
                });

        String current = new Gbase8sSqlexeRepository().currentSqlMode(conn);
        Assert.assertEquals("sqlmode=oracle", current,
                "unavailable feature probes fall back to Oracle");
        Assert.assertEquals(List.of(), modeChanges,
                "current-mode probing must not switch the session");
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("9088", dialect.defaultPort(), "default port");
        Assert.assertEquals("sysmaster", dialect.defaultDatabase(), "default database");
        Assert.assertEquals("gbasedbt", dialect.defaultUsername(), "default username");
        Assert.assertEquals("select first 1 tabid from systables", dialect.testConnectionSql(),
                "test sql");
        Assert.assertTrue(dialect.supportsSessionInit(), "session init supported");
        Assert.assertEquals("sysmaster", dialect.reconnectFallbackDatabaseName(),
                "reconnect fallback is sysmaster");
    }

    @Test
    public void dbLocaleAliasesNormalizeToConnectionNumbers() {
        Connect connect = connect("dbhost", "9088", "stores");
        connect.setProps(modifyDbLocale(connect, "zh_CN.utf8"));
        Assert.assertEquals("zh_CN.57372", connect.getPropByName("DB_LOCALE"),
                "UTF-8 locale alias");

        connect.setProps(modifyDbLocale(connect, "zh_CN.GB18030-2000"));
        Assert.assertEquals("zh_CN.5488", connect.getPropByName("DB_LOCALE"),
                "GB18030 locale alias");
        Assert.assertTrue(dialect.reconnectWhenConnectionPropertyChanges("db_locale"),
                "DB_LOCALE changes require a new JDBC connection");
        Assert.assertFalse(dialect.reconnectWhenConnectionPropertyChanges("SQLMODE"),
                "other properties do not request a locale reconnect");
    }

    private String modifyDbLocale(Connect connect, String locale) {
        return dialect.modifyProps(connect, "DB_LOCALE", locale);
    }

    @Test
    public void tableStatisticsQuoteEachIdentifierInMysqlMode() {
        Connect mysql = connect("dbhost", "9088", "stores");
        mysql.setSqlmode("sqlmode=mysql");
        Assert.assertEquals(
                "update statistics for table `order`",
                dialect.gatherTableSql(mysql, "stores", "order"),
                "MySQL-mode table statistics");
        Assert.assertEquals(
                "update statistics high for table `order`(`order-id`,`status`)",
                dialect.gatherTableHighSql(
                        mysql, "stores", "order", "order-id,status"),
                "MySQL-mode column statistics quote every column");
        Assert.assertEquals(
                "update statistics high for table `order`(`order-id`,`status`)",
                dialect.gatherTableHighSql(
                        mysql, "stores", "order", List.of("order-id", "status")),
                "structured column list is quoted without CSV parsing");
        Assert.assertTrue(dialect.statisticsNeedsIndexColumns(mysql),
                "GBase 8s statistics use indexed columns");

        Connect oracle = connect("dbhost", "9088", "stores");
        oracle.setSqlmode("sqlmode=oracle");
        Assert.assertEquals(
                "update statistics for table order",
                dialect.gatherTableSql(oracle, "stores", "order"),
                "Oracle mode stays unquoted");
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
        Assert.assertEquals("select rowid,* from t;", dialect.metadataTreeDragTableSelectSql("user.t"),
                "owner prefix stripped for drag sql");
    }

    @Test
    public void dropPackageAndTypeSwitchToOracleSqlmodeFirst() {
        Assert.assertEquals(
                List.of("set environment sqlmode 'oracle'", "drop package pkg_demo"),
                dialect.dropObjectStatements("package", "pkg_demo"),
                "package drop must enter Oracle compatibility mode first");
        Assert.assertEquals(
                List.of("set environment sqlmode 'oracle'", "drop type type_demo"),
                dialect.dropObjectStatements("type", "type_demo"),
                "type drop must enter Oracle compatibility mode first");
        Assert.assertEquals(
                List.of("drop table t"),
                dialect.dropObjectStatements("table", "t"),
                "ordinary objects keep a single drop statement");
    }
}
