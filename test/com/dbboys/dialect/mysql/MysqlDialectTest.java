package com.dbboys.dialect.mysql;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import org.json.JSONArray;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * MySQL dialect connection behavior: URL building, catalog as session catalog,
 * conn.setCatalog-based session init, and SQLState/error-code disconnection
 * classification.
 */
public class MysqlDialectTest {

    private MysqlDialect dialect;

    public void setUp() {
        dialect = new MysqlDialect();
    }

    private static Connect connect(String ip, String port, String catalog) {
        Connect connect = new Connect();
        connect.setDbtype("MYSQL");
        connect.setIp(ip);
        connect.setPort(port);
        connect.setCatalog(catalog);
        connect.setProps("[]");
        return connect;
    }

    /** Connection stub recording setCatalog and serving a fixed getCatalog value. */
    private static Connection connectionStub(StringBuilder catalogHolder, String currentCatalog) {
        return (Connection) Proxy.newProxyInstance(MysqlDialectTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "setCatalog":
                            catalogHolder.append((String) args[0]);
                            return null;
                        case "getCatalog":
                            return currentCatalog;
                        default:
                            return null;
                    }
                });
    }

    @Test
    public void connectionParamsBuildUrl() {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("dbhost", "3307", "shop"));
        Assert.assertEquals("jdbc:mysql://dbhost:3307/shop", params.getUrl(), "jdbc url");
        Assert.assertEquals("com.mysql.cj.jdbc.Driver", params.getDriverClassName(), "driver class");
        Assert.assertContains(params.getJarFilePath(), "extlib/MYSQL/mysql-connector-j-8.0.32.jar",
                "default driver jar");
    }

    @Test
    public void connectionParamsApplyDefaults() {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("  ", "", null));
        Assert.assertEquals("jdbc:mysql://localhost:3306/", params.getUrl(),
                "blank host/port fall back to defaults, null catalog leaves empty path");
    }

    @Test
    public void connectionParamsUseSelectedDriverJar() {
        Connect connect = connect("h", "3306", "d");
        connect.setDriver("mysql-connector-j-9.0.0.jar");
        Assert.assertContains(dialect.getConnectionParams(connect).getJarFilePath(),
                "extlib/MYSQL/mysql-connector-j-9.0.0.jar", "selected driver jar");
    }

    @Test
    public void sessionCatalogDefaultsToCatalog() {
        Connect connect = connect("h", "3306", "shop");
        dialect.getConnectionParams(connect);
        Assert.assertEquals("shop", connect.getSessionCatalog(),
                "session catalog defaults to the database");

        Connect explicit = connect("h", "3306", "shop");
        explicit.setSessionCatalog("other");
        dialect.getConnectionParams(explicit);
        Assert.assertEquals("other", explicit.getSessionCatalog(), "explicit session catalog kept");
    }

    @Test
    public void sessionInitSetsConnectionCatalog() throws Exception {
        StringBuilder catalogHolder = new StringBuilder();
        Connection conn = connectionStub(catalogHolder, null);

        Connect connect = connect("h", "3306", "shop");
        dialect.sessionInit(conn, connect);
        Assert.assertEquals("shop", catalogHolder.toString(), "conn.setCatalog called");
        Assert.assertEquals("shop", connect.getSessionCatalog(), "session catalog synced");
    }

    @Test
    public void sessionInitReadsBackCurrentCatalog() throws Exception {
        StringBuilder catalogHolder = new StringBuilder();
        Connection conn = connectionStub(catalogHolder, "reporting");

        Connect connect = connect("h", "3306", null);
        dialect.sessionInit(conn, connect);
        Assert.assertEquals("", catalogHolder.toString(), "no setCatalog without session catalog");
        Assert.assertEquals("reporting", connect.getSessionCatalog(),
                "session catalog read back from the connection");
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("3306", dialect.defaultPort(), "default port");
        Assert.assertEquals("mysql", dialect.defaultDatabase(), "default database");
        Assert.assertEquals("root", dialect.defaultUsername(), "default username");
        Assert.assertEquals("SELECT 1", dialect.testConnectionSql(), "test sql");
        Assert.assertTrue(dialect.supportsSessionInit(), "session init supported");
        Assert.assertTrue(new JSONArray(dialect.defaultConnectionProps()).length() > 0,
                "connection props are non-empty JSON");
    }

    @Test
    public void multipleColumnChangesUseOneAlterTableStatement() {
        Assert.assertEquals(
                "ALTER TABLE `orders` ADD COLUMN `code` VARCHAR(20), "
                        + "ADD COLUMN `amount` DECIMAL(10, 2)",
                dialect.addColumnsSql("`orders`",
                        List.of("`code` VARCHAR(20)", "`amount` DECIMAL(10, 2)")),
                "multiple ADD COLUMN clauses");
        Assert.assertEquals(
                "ALTER TABLE `orders` MODIFY COLUMN `code` VARCHAR(40), "
                        + "MODIFY COLUMN `amount` DECIMAL(12, 2)",
                dialect.modifyColumnsSql("`orders`",
                        List.of("`code` VARCHAR(40)", "`amount` DECIMAL(12, 2)")),
                "multiple MODIFY COLUMN clauses");
        Assert.assertEquals(
                "ALTER TABLE `orders` DROP COLUMN `legacy_a`, DROP COLUMN `legacy_b`",
                dialect.dropColumnsSql("`orders`", List.of("`legacy_a`", "`legacy_b`")),
                "multiple DROP COLUMN clauses");
    }

    @Test
    public void changeDatabaseFailureClassification() {
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("gone", "08006")),
                "SQLState 08xxx");
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("gone", "HY000", 2006)),
                "error 2006 (server gone away)");
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("lost", "HY000", 2013)),
                "error 2013 (lost connection)");
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("closed", "HY000", 2055)),
                "error 2055");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(new SQLException("denied", "28000", 1045)),
                "access denied is OTHER");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(null), "null exception");
    }
}
