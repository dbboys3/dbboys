package com.dbboys.dialect.dameng;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import org.json.JSONArray;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/**
 * Dameng dialect connection behavior: DM JDBC URL with Oracle compatibility
 * mode, schema (session catalog) derived from the uppercase username, and
 * catalog-vs-schema separation.
 */
public class DamengDialectTest {

    private DamengDialect dialect;

    public void setUp() {
        dialect = new DamengDialect();
    }

    private static Connect connect(String ip, String port, String username) {
        Connect connect = new Connect();
        connect.setDbtype("DAMENG");
        connect.setIp(ip);
        connect.setPort(port);
        connect.setUsername(username);
        connect.setProps("[]");
        return connect;
    }

    @Test
    public void connectionParamsBuildUrlWithOracleCompatibleMode() {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("dbhost", "5237", "scott"));
        Assert.assertEquals("jdbc:dm://dbhost:5237?compatibleMode=oracle", params.getUrl(),
                "dm url pins oracle compatibility mode");
        Assert.assertEquals("dm.jdbc.driver.DmDriver", params.getDriverClassName(), "driver class");
        Assert.assertContains(params.getJarFilePath(), "extlib/DAMENG/DmJdbcDriver11.jar",
                "default driver jar");
    }

    @Test
    public void connectionParamsApplyDefaults() {
        ConnectionSupport.ConnectionParams params = dialect.getConnectionParams(
                connect("  ", null, null));
        Assert.assertEquals("jdbc:dm://localhost:5236?compatibleMode=oracle", params.getUrl(),
                "blank host/port fall back to defaults");
    }

    @Test
    public void connectionParamsUseSelectedDriverJar() {
        Connect connect = connect("h", "5236", "scott");
        connect.setDriver("DmJdbcDriver18.jar");
        Assert.assertContains(dialect.getConnectionParams(connect).getJarFilePath(),
                "extlib/DAMENG/DmJdbcDriver18.jar", "selected driver jar");
    }

    @Test
    public void blankSessionCatalogDefaultsToUppercaseUsername() {
        Connect connect = connect("h", "5236", "scott");
        dialect.getConnectionParams(connect);
        Assert.assertEquals("SCOTT", connect.getSessionCatalog(),
                "schema defaults to uppercase username");

        Connect explicit = connect("h", "5236", "scott");
        explicit.setSessionCatalog("hr");
        dialect.getConnectionParams(explicit);
        Assert.assertEquals("hr", explicit.getSessionCatalog(), "explicit schema preserved");
    }

    @Test
    public void connectionDefaults() {
        Assert.assertEquals("5236", dialect.defaultPort(), "default port");
        Assert.assertEquals("DAMENG", dialect.defaultDatabase(), "default database");
        Assert.assertEquals("SYSDBA", dialect.defaultUsername(), "default username");
        Assert.assertEquals("SELECT 1 FROM DUAL", dialect.testConnectionSql(), "test sql");
        Assert.assertTrue(new JSONArray(dialect.defaultConnectionProps()).length() >= 0,
                "connection props are valid JSON");
    }

    @Test
    public void sessionCatalogFallsBackToUsername() {
        Connect connect = connect("h", "5236", "scott");
        Assert.assertEquals("scott", dialect.getSessionCatalog(connect),
                "session catalog falls back to username verbatim");
        connect.setSessionCatalog("HR");
        Assert.assertEquals("HR", dialect.getSessionCatalog(connect), "explicit wins");
        Assert.assertEquals("", dialect.getSessionCatalog(null), "null connect");
    }

    @Test
    public void setSessionCatalogDoesNotTouchCatalog() {
        Connect connect = connect("h", "5236", "scott");
        connect.setCatalog("DAMENG");
        dialect.setSessionCatalog(connect, "HR");
        Assert.assertEquals("HR", connect.getSessionCatalog(), "schema set");
        Assert.assertEquals("DAMENG", connect.getCatalog(), "catalog untouched");

        dialect.setSessionCatalog(null, "X");
        // no exception expected
    }

    @Test
    public void changeDatabaseFailureUsesDefaultClassification() {
        // DamengDialect 没有重写分类逻辑：默认全部归为 OTHER
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(new SQLException("x", "08006")),
                "no dialect-specific disconnection mapping");
        Assert.assertEquals(ChangeDatabaseFailureKind.OTHER,
                dialect.classifyChangeDatabaseFailure(null), "null exception");
    }

    @Test
    public void internalConstraintTriggersAreFiltered() {
        Assert.assertTrue(DamengMetadataRepository.isDamengInternalTrigger(
                "SREF_CON_TRIG134218787_AR"), "SREF trigger A");
        Assert.assertTrue(DamengMetadataRepository.isDamengInternalTrigger(
                "sref_con_trig134218787_bs"), "SREF trigger B");
        Assert.assertTrue(DamengMetadataRepository.isDamengInternalTrigger(
                "MTRG$_123"), "materialized view trigger");
        Assert.assertFalse(DamengMetadataRepository.isDamengInternalTrigger(
                "TRG_EMP_AUDIT"), "user trigger");
    }

    @Test
    public void triggerStatusAcceptsDamengAndOracleValues() {
        Assert.assertFalse(DamengMetadataRepository.isDamengTriggerDisabled("Y"), "Y enabled");
        Assert.assertFalse(DamengMetadataRepository.isDamengTriggerDisabled("ENABLED"), "enabled");
        Assert.assertTrue(DamengMetadataRepository.isDamengTriggerDisabled("N"), "N disabled");
        Assert.assertTrue(DamengMetadataRepository.isDamengTriggerDisabled("DISABLED"), "disabled");
    }

    @Test
    public void generatedColumnExpressionsDoNotChangeNormalDefaults() {
        ColumnsInfo normal = new ColumnsInfo();
        normal.setColName("T_INTEGER");
        normal.setColDefType("DEFAULT");
        normal.setColDef("1000");
        ColumnsInfo generated = new ColumnsInfo();
        generated.setColName("T_SUM");
        generated.setColDefType("DEFAULT");
        generated.setColDef("(T_INTEGER + 100)");

        DamengMetadataRepository.applyGeneratedColumns(
                List.of(normal, generated), Map.of("T_SUM", "(T_INTEGER + 100)"));

        Assert.assertEquals("1000", normal.getColDef(), "normal default preserved");
        Assert.assertEquals("DEFAULT", normal.getColDefType(), "normal default type preserved");
        Assert.assertEquals("", normal.getGenerationExpression(), "normal column is not generated");
        Assert.assertEquals("(T_INTEGER + 100)", generated.getGenerationExpression(),
                "generated expression transferred");
        Assert.assertEquals("VIRTUAL", generated.getGenerationStorage(), "Dameng virtual storage");
        Assert.assertEquals("", generated.getColDef(), "generated expression is not a default");
        Assert.assertEquals("", generated.getColDefType(), "generated expression is not a default");
    }

    @Test
    public void numberPrecisionFallsBackToDataLength() {
        ColumnsInfo number = new ColumnsInfo();
        number.setColName("ID");
        number.setColType("NUMBER");
        number.setColLength(19);
        ColumnsInfo bareNumber = new ColumnsInfo();
        bareNumber.setColName("AMOUNT");
        bareNumber.setColType("NUMBER");
        bareNumber.setColLength(0);
        ColumnsInfo decimal = new ColumnsInfo();
        decimal.setColName("PRICE");
        decimal.setColType("DECIMAL");
        decimal.setColLength(7);
        decimal.setTypeP(7);

        DamengMetadataRepository.applyNumericPrecision(
                List.of(number, bareNumber, decimal));

        Assert.assertEquals(19, number.getTypeP(),
                "Number precision comes from Dameng DATA_LENGTH");
        Assert.assertEquals(0, bareNumber.getTypeP(),
                "Bare NUMBER keeps no explicit precision");
        Assert.assertEquals(7, decimal.getTypeP(),
                "Existing precision is preserved");
    }
}
