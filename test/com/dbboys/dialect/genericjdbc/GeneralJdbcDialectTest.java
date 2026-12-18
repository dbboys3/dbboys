package com.dbboys.dialect.genericjdbc;

import com.dbboys.core.PlatformCapability;
import com.dbboys.core.ConnectionAddressType;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * General JDBC dialect connection behavior: free-form JDBC URL passthrough,
 * driver class resolved from the selected jar's META-INF/services entry
 * (reads the real jars in extlib/GENERAL JDBC), and isValid-first test
 * connection.
 */
public class GeneralJdbcDialectTest {

    private GeneralJdbcDialect dialect;

    public void setUp() {
        dialect = new GeneralJdbcDialect();
    }

    private static Connect connect(String url, String driverJar) {
        Connect connect = new Connect();
        connect.setDbtype("GENERAL JDBC");
        connect.setIp(url);
        connect.setDriver(driverJar);
        connect.setProps("[]");
        return connect;
    }

    @Test
    public void connectionAddressTypeIsJdbcUrl() {
        Assert.assertEquals(ConnectionAddressType.JDBC_URL, dialect.connectionAddressType(),
                "general jdbc uses a raw JDBC URL");
        Assert.assertEquals("GENERAL JDBC", dialect.getDbType(), "db type");
    }

    @Test
    public void connectionParamsPassUrlThrough() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("jdbc:mysql://dbhost:3306/shop?useSSL=false", "mysql-connector-j-8.0.32.jar"));
        Assert.assertEquals("jdbc:mysql://dbhost:3306/shop?useSSL=false", params.getUrl(),
                "url passed through verbatim");
        Assert.assertContains(params.getJarFilePath(),
                "extlib/GENERAL%20JDBC/mysql-connector-j-8.0.32.jar",
                "jar path under GENERAL JDBC (uri-escaped space)");
    }

    @Test
    public void driverClassResolvedFromJarServiceEntry() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("jdbc:mysql://h/db", "mysql-connector-j-8.0.32.jar"));
        Assert.assertEquals("com.mysql.cj.jdbc.Driver", params.getDriverClassName(),
                "mysql jar declares com.mysql.cj.jdbc.Driver");

        params = dialect.getConnectionParams(
                connect("jdbc:gbasedbt-sqli://h:9088/db", "gbasedbtjdbc_3.6.3_3X4_1_406d4c.jar"));
        Assert.assertEquals("com.gbasedbt.jdbc.Driver", params.getDriverClassName(),
                "gbasedbt jar declares com.gbasedbt.jdbc.Driver");
    }

    @Test
    public void missingUrlOrDriverIsRejected() {
        try {
            dialect.getConnectionParams(connect("  ", "mysql-connector-j-8.0.32.jar"));
            Assert.fail("blank url should be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        } catch (Exception e) {
            Assert.fail("expected IllegalArgumentException but got " + e);
        }
        try {
            dialect.getConnectionParams(connect("jdbc:mysql://h/db", " "));
            Assert.fail("blank driver should be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        } catch (Exception e) {
            Assert.fail("expected IllegalArgumentException but got " + e);
        }
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("SELECT 1", dialect.testConnectionSql(), "test sql");
        Assert.assertFalse(dialect.supportsSessionInit(), "no session init");
        Assert.assertEquals("[]", dialect.defaultConnectionProps(), "no connection props");
        Assert.assertFalse(dialect.has(PlatformCapability.CAN_CREATE_DATABASE), "cannot create database generically");
    }

    @Test
    public void testConnectionPrefersIsValid() {
        Connection valid = connectionStub(true, null);
        Assert.assertTrue(dialect.testConnection(valid), "isValid true means connected");

        Connection invalidButQueryable = connectionStub(false, null);
        Assert.assertTrue(dialect.testConnection(invalidButQueryable),
                "isValid false falls back to the query, which succeeds");

        Assert.assertFalse(dialect.testConnection(null), "null connection fails");
    }

    @Test
    public void testConnectionFallsBackToQueryWhenIsValidUnsupported() {
        Connection conn = connectionStub(false, new SQLException("unsupported"));
        // isValid 抛异常后回退到 SELECT 1；stub 的 executeQuery 返回一行
        Assert.assertTrue(dialect.testConnection(conn), "query fallback succeeds");
    }

    private static Connection connectionStub(boolean isValid, SQLException isValidFailure) {
        return (Connection) Proxy.newProxyInstance(GeneralJdbcDialectTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "isValid":
                            if (isValidFailure != null) {
                                throw isValidFailure;
                            }
                            return isValid;
                        case "createStatement":
                            return statementStub();
                        default:
                            return null;
                    }
                });
    }

    private static Statement statementStub() {
        return (Statement) Proxy.newProxyInstance(GeneralJdbcDialectTest.class.getClassLoader(),
                new Class<?>[]{Statement.class}, (proxy, method, args) -> {
                    if ("executeQuery".equals(method.getName())) {
                        return (ResultSet) Proxy.newProxyInstance(
                                GeneralJdbcDialectTest.class.getClassLoader(),
                                new Class<?>[]{ResultSet.class}, (p2, m2, a2) ->
                                        "next".equals(m2.getName()) ? Boolean.TRUE : null);
                    }
                    return null;
                });
    }
}
