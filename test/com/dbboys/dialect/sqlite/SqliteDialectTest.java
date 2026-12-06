package com.dbboys.dialect.sqlite;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.sql.SQLException;

/**
 * SQLite dialect connection behavior: file-based JDBC URL, bundled slf4j
 * extra jar, and no session init.
 */
public class SqliteDialectTest {

    private SqliteDialect dialect;

    public void setUp() {
        dialect = new SqliteDialect();
    }

    private static Connect connect(String filePath) {
        Connect connect = new Connect();
        connect.setDbtype("SQLITE");
        connect.setIp(filePath);
        connect.setProps("[]");
        return connect;
    }

    @Test
    public void connectionParamsBuildFileUrl() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("data/app.db"));
        Assert.assertEquals("jdbc:sqlite:data/app.db", params.getUrl(), "file url");
        Assert.assertEquals("org.sqlite.JDBC", params.getDriverClassName(), "driver class");
        Assert.assertContains(params.getJarFilePath(), "extlib/SQLITE/sqlite-jdbc-3.46.0.0.jar",
                "default driver jar");
    }

    @Test
    public void connectionParamsDefaultFileIsTestDb() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(connect("  "));
        Assert.assertEquals("jdbc:sqlite:test.db", params.getUrl(), "blank path uses test.db");
    }

    @Test
    public void connectionParamsBundleSlf4jExtraJar() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(connect("a.db"));
        Assert.assertEquals(1, params.getExtraJarPaths().size(), "one extra jar");
        Assert.assertContains(params.getExtraJarPaths().get(0), "slf4j-api-2.0.13.jar",
                "slf4j bundled for the sqlite driver");
    }

    @Test
    public void connectionParamsUseSelectedDriverJar() throws Exception {
        Connect connect = connect("a.db");
        connect.setDriver("sqlite-jdbc-3.45.0.0.jar");
        Assert.assertContains(dialect.getConnectionParams(connect).getJarFilePath(),
                "extlib/SQLITE/sqlite-jdbc-3.45.0.0.jar", "selected driver jar");
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("", dialect.defaultPort(), "no port for sqlite");
        Assert.assertEquals("", dialect.defaultDatabase(), "no default database");
        Assert.assertEquals("SELECT 1", dialect.testConnectionSql(), "test sql");
        Assert.assertFalse(dialect.supportsSessionInit(), "no session init");
        Assert.assertEquals("[]", dialect.defaultConnectionProps(), "no connection props");
    }

    @Test
    public void changeDatabaseFailureClassification() {
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("gone", "08006")),
                "SQLState 08xxx");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(new SQLException("locked", "HY000")),
                "database locked is OTHER");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(null), "null exception");
    }
}
