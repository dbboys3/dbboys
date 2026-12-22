package com.dbboys.dialect.oracle;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import org.json.JSONArray;

import java.sql.SQLException;
import java.util.List;
import java.util.Properties;

/**
 * Oracle dialect connection behavior: thin-driver URL building, SYSDBA
 * auto-logon, session catalog derived from the username, and error-code based
 * disconnection classification.
 */
public class OracleDialectTest {

    private OracleDialect dialect;

    public void setUp() {
        dialect = new OracleDialect();
    }

    private static Connect connect(String ip, String port, String catalog, String username) {
        Connect connect = new Connect();
        connect.setDbtype("ORACLE");
        connect.setIp(ip);
        connect.setPort(port);
        connect.setCatalog(catalog);
        connect.setUsername(username);
        connect.setProps("[]");
        return connect;
    }

    @Test
    public void connectionParamsBuildThinUrl() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("dbhost", "1522", "ORCLPDB", "scott"));
        Assert.assertEquals("jdbc:oracle:thin:@//dbhost:1522/ORCLPDB", params.getUrl(), "thin url");
        Assert.assertEquals("oracle.jdbc.OracleDriver", params.getDriverClassName(), "driver class");
    }

    @Test
    public void connectionParamsApplyDefaults() throws Exception {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect(null, null, null, null));
        Assert.assertEquals("jdbc:oracle:thin:@//localhost:1521/ORCL", params.getUrl(),
                "null host/port/catalog fall back to defaults");
        Assert.assertEquals("file:extlib/ORACLE/ojdbc8.jar", params.getJarFilePath(),
                "default driver jar");
    }

    @Test
    public void connectionParamsUseSelectedDriverJar() throws Exception {
        Connect connect = connect("h", "1521", "ORCL", "scott");
        connect.setDriver("ojdbc11-23.26.1.0.0.jar");
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(connect);
        Assert.assertEquals("file:extlib/ORACLE/ojdbc11-23.26.1.0.0.jar", params.getJarFilePath(),
                "selected driver jar");
    }

    @Test
    public void blankSessionCatalogDefaultsToUppercaseUsername() throws Exception {
        Connect connect = connect("h", "1521", "ORCL", "scott");
        dialect.getConnectionParams(connect);
        Assert.assertEquals("SCOTT", connect.getSessionCatalog(),
                "session catalog defaults to uppercase username");

        Connect explicit = connect("h", "1521", "ORCL", "scott");
        explicit.setSessionCatalog("hr");
        dialect.getConnectionParams(explicit);
        Assert.assertEquals("hr", explicit.getSessionCatalog(),
                "explicit session catalog is preserved");
    }

    @Test
    public void sysUserGetsSysdbaLogon() {
        Connect sys = connect("h", "1521", "ORCL", "sys");
        Properties info = new Properties();
        dialect.customizeConnectionProperties(sys, info);
        Assert.assertEquals("sysdba", info.getProperty("internal_logon"),
                "SYS connects as SYSDBA by default (ORA-28009)");

        Connect sysMixed = connect("h", "1521", "ORCL", " Sys ");
        Properties infoMixed = new Properties();
        dialect.customizeConnectionProperties(sysMixed, infoMixed);
        Assert.assertEquals("sysdba", infoMixed.getProperty("internal_logon"),
                "case/whitespace-insensitive sys detection");

        Connect scott = connect("h", "1521", "ORCL", "scott");
        Properties infoScott = new Properties();
        dialect.customizeConnectionProperties(scott, infoScott);
        Assert.assertNull(infoScott.getProperty("internal_logon"), "normal user untouched");

        Properties existing = new Properties();
        existing.setProperty("internal_logon", "sysoper");
        dialect.customizeConnectionProperties(sys, existing);
        Assert.assertEquals("sysoper", existing.getProperty("internal_logon"),
                "explicit role is preserved");
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("1521", dialect.defaultPort(), "default port");
        Assert.assertEquals("ORCL", dialect.defaultDatabase(), "default database");
        Assert.assertEquals("SYSDBA", dialect.defaultUsername(), "default username");
        Assert.assertEquals("SELECT 1 FROM DUAL", dialect.testConnectionSql(), "test sql");
        Assert.assertTrue(dialect.supportsSessionInit(), "session init supported");
        Assert.assertTrue(dialect.supportsServiceName(), "service name supported");
        Assert.assertTrue(new JSONArray(dialect.defaultConnectionProps()).length() >= 0,
                "connection props are valid JSON");
    }

    @Test
    public void systemSchemasAreFilteredCaseInsensitively() {
        for (String schema : new String[]{
                "SYS", "SYSTEM", "DBSFWUSER", "GSMROOTUSER", "ORDDATA", "ORDPLUGINS", "ORDSYS"}) {
            Assert.assertTrue(dialect.isSystemDatabase(schema), schema + " is a system schema");
            Assert.assertTrue(dialect.isSystemDatabase(" " + schema.toLowerCase() + " "),
                    schema + " is filtered case-insensitively");
        }
        Assert.assertFalse(dialect.isSystemDatabase("APP_USER"), "application schema is not system");
        Assert.assertFalse(dialect.isSystemDatabase(null), "null is not system");
    }

    @Test
    public void exportedScriptsSelectTargetSchemaBeforeUnqualifiedDdl() {
        Database database = new Database("testuser");
        String sessionSql = "ALTER SESSION SET CURRENT_SCHEMA = \"TESTUSER\";";
        String bootstrap = dialect.buildBootstrapSql(database);
        int createUser = bootstrap.indexOf("CREATE USER TESTUSER");
        int selectSchema = bootstrap.indexOf(sessionSql);
        Assert.assertTrue(createUser >= 0, "bootstrap creates target user");
        Assert.assertTrue(selectSchema > createUser,
                "target schema selected immediately after user creation and before object DDL");
        Assert.assertEquals(sessionSql + "\n\n", dialect.buildExportSchemaSessionSql(database),
                "post-data script selects the same target schema");
        Assert.assertEquals("", dialect.buildExportSchemaSessionSql(null),
                "null schema produces no session SQL");
    }

    @Test
    public void schedulerJobDeleteUsesDbmsSchedulerForSchemaQualifiedName() {
        List<String> statements = dialect.dropObjectStatements(
                "job", "\"TESTUSER\".\"TEST_JOB1\"");
        Assert.assertEquals(1, statements.size(), "one job produces one drop statement");
        Assert.assertContains(statements.get(0), "DBMS_SCHEDULER.DROP_JOB",
                "batch job deletion uses DBMS_SCHEDULER");
        Assert.assertContains(statements.get(0), "\"TESTUSER\".\"TEST_JOB1\"",
                "drop statement keeps the selected schema-qualified job name");
    }

    @Test
    public void queueDeleteUsesAqAdmWithBrowsedSchemaQualification() {
        Connect connect = connect("h", "1521", "ORCL", "system");
        connect.setSessionCatalog("TESTUSER");
        List<String> statements = dialect.dropObjectStatements(connect, "queue", "TEST_QUEUE");

        Assert.assertEquals(1, statements.size(), "one queue produces one cleanup block");
        String sql = statements.get(0);
        Assert.assertContains(sql, "DBMS_AQADM.STOP_QUEUE", "queue is stopped before deletion");
        Assert.assertContains(sql, "DBMS_AQADM.DROP_QUEUE(QUEUE_NAME", "queue is removed through DBMS_AQADM");
        Assert.assertContains(sql, "DBMS_AQADM.DROP_QUEUE_TABLE",
                "queue deletion also drops the owning queue table");
        Assert.assertContains(sql, "SELECT queue_table INTO V_QUEUE_TABLE FROM all_queues",
                "queue table name is resolved before deletion");
        Assert.assertContains(sql, "FORCE => TRUE", "queue table is dropped with its remaining queues");
        Assert.assertContains(sql, "TESTUSER.TEST_QUEUE",
                "queue name is qualified with the browsed schema");
    }

    @Test
    public void changeDatabaseFailureClassification() {
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("not connected", null, 1012)),
                "ORA-01012");
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("eof", null, 3113)),
                "ORA-03113");
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("eof", null, 3114)),
                "ORA-03114");
        Assert.assertEquals(ChangeDatabaseFailureKind.DISCONNECTED,
                dialect.classifyChangeDatabaseFailure(new SQLException("closed", null, 17008)),
                "ORA-17008");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(new SQLException("table missing", null, 942)),
                "ORA-00942 is OTHER");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(null), "null exception");
    }

    @Test
    public void sessionCatalogFallsBackToUsername() {
        Connect connect = connect("h", "1521", "ORCL", "scott");
        Assert.assertEquals("scott", dialect.getSessionCatalog(connect),
                "session catalog falls back to username");
        connect.setSessionCatalog("hr");
        Assert.assertEquals("hr", dialect.getSessionCatalog(connect), "explicit wins");
        Assert.assertEquals("", dialect.getSessionCatalog(null), "null connect");
    }

    @Test
    public void setSessionCatalogDoesNotTouchCatalog() {
        Connect connect = connect("h", "1521", "ORCLPDB", "scott");
        dialect.setSessionCatalog(connect, "HR");
        Assert.assertEquals("HR", connect.getSessionCatalog(), "session catalog set");
        Assert.assertEquals("ORCLPDB", connect.getCatalog(),
                "catalog (service name) must not be overwritten by schema");

        dialect.setSessionCatalog(null, "X");
        // no exception expected
    }
}
