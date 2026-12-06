package com.dbboys.service.migration;

import com.dbboys.model.Connect;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * Type-mapping decisions use the source database type and the target
 * SQLMODE/database type. Source SQLMODE must not affect the decision.
 */
public class MigrationConnectInfoTest {

    @Test
    public void sourceMappingTypeIgnoresSourceSqlMode() {
        Connect source = connect("GBASE 8S", "oracle");

        Assert.assertEquals("GBASE 8S", MigrationConnectInfo.sourceMappingType(source),
                "source mapping type must use dbtype only");
        ColumnsInfo date = new ColumnsInfo();
        date.setColType("DATE");
        Assert.assertEquals(TypeMapper.GenericType.DATE,
                TypeMapper.normalize(MigrationConnectInfo.sourceMappingType(source), date),
                "field mapping must use source dbtype, not source SQLMODE");
        Assert.assertTrue(MigrationConnectInfo.requiresTypeMapping(
                        MigrationConnectInfo.sourceMappingType(source), "ORACLE"),
                "GBase 8s source still needs mapping when source SQLMODE is Oracle");
    }

    @Test
    public void targetMappingTypePrefersConfiguredSqlMode() {
        Connect target = connect("KINGBASE", "oracle");

        Assert.assertEquals("ORACLE",
                MigrationConnectInfo.resolveTargetMappingType(target, null),
                "configured target SQLMODE must override target dbtype");
    }

    @Test
    public void targetMappingTypeUsesLiveModeBeforeConfiguredMode() {
        Assert.assertEquals("MYSQL",
                MigrationConnectInfo.resolveTargetMappingTypeFromModes(
                        "sqlmode=mysql", "sqlmode=oracle", "OPENGAUSS"),
                "live target SQLMODE must override a stale configured SQLMODE");
        Assert.assertEquals("ORACLE",
                MigrationConnectInfo.resolveTargetMappingTypeFromModes(
                        null, "sqlmode=oracle", "OPENGAUSS"),
                "configured SQLMODE remains the fallback when live probing is unavailable");
    }

    @Test
    public void matchingSourceDbTypeAndTargetSqlModeNeedNoMapping() {
        Assert.assertFalse(MigrationConnectInfo.requiresTypeMapping("MYSQL", "MYSQL"),
                "MySQL source and MySQL-mode target are type-compatible");
        Assert.assertFalse(MigrationConnectInfo.requiresTypeMapping("ORACLE", "ORACLE"),
                "Oracle source and Oracle-mode target are type-compatible");
        Assert.assertFalse(MigrationConnectInfo.requiresTypeMapping("GBASE 8S", "gbase 8s"),
                "comparison must be case-insensitive");
    }

    @Test
    public void differentSourceDbTypeAndTargetEffectiveTypeNeedMapping() {
        Assert.assertTrue(MigrationConnectInfo.requiresTypeMapping("GBASE 8S", "ORACLE"),
                "GBase 8s source and Oracle-mode target need mapping");
        Assert.assertTrue(MigrationConnectInfo.requiresTypeMapping("ORACLE", "KINGBASE"),
                "Oracle source and plain Kingbase target need mapping");
        Assert.assertTrue(MigrationConnectInfo.requiresTypeMapping("MYSQL", "POSTGRESQL"),
                "MySQL source and PostgreSQL target need mapping");
    }

    @Test
    public void oracleQuoteDecisionUsesActualTargetProduct() {
        Connect gbase = new Connect();
        gbase.setDbtype("GBASE 8S");
        Connect openGauss = new Connect();
        openGauss.setDbtype("OPENGAUSS");
        Connect gbase8c = new Connect();
        gbase8c.setDbtype("GBASE 8C");
        Connect oracle = new Connect();
        oracle.setDbtype("ORACLE");

        Assert.assertFalse(MigrationConnectInfo.usesOracleQuotedIdentifiers(gbase, "ORACLE"),
                "GBase Oracle mode must not quote identifiers");
        Assert.assertFalse(MigrationConnectInfo.usesOracleQuotedIdentifiers(openGauss, "ORACLE"),
                "openGauss Oracle mode must not quote identifiers");
        Assert.assertFalse(MigrationConnectInfo.usesOracleQuotedIdentifiers(gbase8c, "ORACLE"),
                "GBase 8c Oracle mode must not quote identifiers");
        Assert.assertTrue(MigrationConnectInfo.usesOracleQuotedIdentifiers(oracle, "ORACLE"),
                "real Oracle target must quote identifiers");
        Assert.assertTrue(MigrationConnectInfo.isOracleCompatibilityMode(gbase, "ORACLE"),
                "GBase Oracle compatibility target");
        Assert.assertTrue(MigrationConnectInfo.isOracleCompatibilityMode(openGauss, "ORACLE"),
                "openGauss Oracle compatibility target");
        Assert.assertTrue(MigrationConnectInfo.isOracleCompatibilityMode(gbase8c, "ORACLE"),
                "GBase 8c Oracle compatibility target");
        Assert.assertFalse(MigrationConnectInfo.isOracleCompatibilityMode(oracle, "ORACLE"),
                "real Oracle is not a compatibility target");
    }

    @Test
    public void nativeReplayRequiresSameActualDatabaseType() {
        Connect oracle = new Connect();
        oracle.setDbtype("ORACLE");
        Connect kingbase = new Connect();
        kingbase.setDbtype("KINGBASE");
        Connect gbase = new Connect();
        gbase.setDbtype("GBASE 8S");

        Assert.assertFalse(MigrationConnectInfo.canReplayNativeTableDdl(
                        oracle, kingbase, "ORACLE"),
                "same Oracle SQLMODE but different database product must use TypeMapper");
        Assert.assertFalse(MigrationConnectInfo.canReplayNativeTableDdl(
                        oracle, gbase, "ORACLE"),
                "Oracle and GBase Oracle mode must use TypeMapper");
        Assert.assertTrue(MigrationConnectInfo.canReplayNativeTableDdl(
                        oracle, oracle, "ORACLE"),
                "same actual Oracle database can replay native DDL");
        Assert.assertFalse(MigrationConnectInfo.canReplayNativeTableDdl(
                        gbase, gbase, "GBASE 8S"),
                "GBase target must rebuild DDL from its target SQLMODE");
        Assert.assertFalse(MigrationConnectInfo.canReplayNativeTableDdl(
                        kingbase, kingbase, "ORACLE"),
                "same Kingbase product but different effective SQLMODE must use TypeMapper");
        Assert.assertFalse(MigrationConnectInfo.canReplayNativeObjectDdl(
                        oracle, kingbase, "ORACLE"),
                "sequence must convert when actual database products differ");
        Assert.assertTrue(MigrationConnectInfo.canReplayNativeObjectDdl(
                        oracle, oracle, "ORACLE"),
                "sequence may replay for the same actual database type");
    }

    @Test
    public void nativeReplayComparesSourceAndTargetSqlModes() {
        Connect source = new Connect();
        source.setDbtype("GBASE 8C");
        Connect target = new Connect();
        target.setDbtype("GBASE 8C");

        Assert.assertFalse(MigrationConnectInfo.canReplayNativeTableDdl(
                        source, target, "MYSQL", "ORACLE"),
                "same GBase 8c product with different compatibility modes must convert");
        Assert.assertTrue(MigrationConnectInfo.canReplayNativeTableDdl(
                        source, target, "ORACLE", "ORACLE"),
                "same SQLMODE may replay native table DDL");
        Assert.assertFalse(MigrationConnectInfo.canReplayNativeObjectDdl(
                        source, target, "MYSQL", "ORACLE"),
                "same GBase 8c product with different modes must convert sequences");
        Assert.assertTrue(MigrationConnectInfo.canReplayNativeObjectDdl(
                        source, target, "MYSQL", "MYSQL"),
                "same SQLMODE may replay native sequence DDL");
    }

    private static Connect connect(String dbType, String sqlMode) {
        Connect connect = new Connect();
        connect.setDbtype(dbType);
        connect.setProps("[{\"propName\":\"SQLMODE\",\"propValue\":\"" + sqlMode + "\"}]");
        connect.setSqlmode(sqlMode);
        return connect;
    }
}
