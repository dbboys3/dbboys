package com.dbboys.test;

import com.dbboys.model.Connect;
import com.dbboys.service.migration.MigrationConnectInfo;

public class MigrationConnectInfoTest {

    @Test
    public void targetSqlModeHasPriorityOverDatabaseType() {
        Assert.assertEquals("ORACLE",
                MigrationConnectInfo.resolveTargetMappingType(
                        connect("KINGBASE", "Oracle"), null),
                "Kingbase Oracle mode");
        Assert.assertEquals("MYSQL",
                MigrationConnectInfo.resolveTargetMappingType(
                        connect("DAMENG", "MySQL"), null),
                "Dameng MySQL mode");
        Assert.assertEquals("ORACLE",
                MigrationConnectInfo.resolveTargetMappingType(
                        connect("GBASE 8C", "Oracle"), null),
                "GBase 8c Oracle mode");
    }

    @Test
    public void databaseTypeIsFallbackWithoutSqlMode() {
        Assert.assertEquals("OPENGAUSS",
                MigrationConnectInfo.resolveTargetMappingType(
                        connect("OPENGAUSS", null), null),
                "fallback database type");
    }

    private static Connect connect(String dbtype, String sqlMode) {
        Connect connect = new Connect();
        connect.setDbtype(dbtype);
        connect.setProps(sqlMode == null
                ? "[]"
                : "[{\"propName\":\"SQLMODE\",\"propValue\":\"" + sqlMode + "\"}]");
        return connect;
    }
}
