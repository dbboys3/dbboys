package com.dbboys.service.migration.type;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class CompatibilityModesTest {

    @Test
    public void normalizesRawModesWithoutCollapsingToProductFallback() {
        Assert.assertEquals("oracle", CompatibilityModes.fromSqlMode("sqlmode=oracle", "DAMENG"), "dm oracle");
        Assert.assertEquals("mssql", CompatibilityModes.fromSqlMode("sqlmode=mssql", "DAMENG"), "dm mssql");
        Assert.assertEquals("sql92", CompatibilityModes.fromSqlMode("sqlmode=sql92", "DAMENG"), "dm sql92");
        Assert.assertEquals("pg", CompatibilityModes.fromSqlMode("sqlmode=postgresql", "DAMENG"), "dm postgresql");
        Assert.assertEquals("dm", CompatibilityModes.fromSqlMode("sqlmode=dm", "DAMENG"), "dm native");
        Assert.assertEquals("dm6", CompatibilityModes.fromSqlMode("sqlmode=dm6", "DAMENG"), "dm6");
        Assert.assertEquals("oceanbase", CompatibilityModes.fromSqlMode("sqlmode=oceanbase", "DAMENG"), "oceanbase");

        Assert.assertEquals("oracle", CompatibilityModes.fromSqlMode("sqlmode=oracle", "KINGBASE"), "kb oracle");
        Assert.assertEquals("mysql", CompatibilityModes.fromSqlMode("sqlmode=mysql", "KINGBASE"), "kb mysql");
        Assert.assertEquals("pg", CompatibilityModes.fromSqlMode("sqlmode=pg", "KINGBASE"), "kb pg short token");

        Assert.assertEquals("oracle", CompatibilityModes.fromSqlMode("sqlmode=oracle", "GBASE 8C"), "8c A mode");
        Assert.assertEquals("mysql", CompatibilityModes.fromSqlMode("sqlmode=mysql", "GBASE 8C"), "8c B mode");
        Assert.assertEquals("pg", CompatibilityModes.fromSqlMode("sqlmode=postgres", "GBASE 8C"), "8c PG mode");
        Assert.assertEquals("oracle", CompatibilityModes.fromSqlMode("A", "GBASE 8C"), "raw A");
        Assert.assertEquals("mysql", CompatibilityModes.fromSqlMode("B", "GBASE 8C"), "raw B");
        Assert.assertEquals("pg", CompatibilityModes.fromSqlMode("PG", "GBASE 8C"), "raw PG");
        Assert.assertEquals(null, CompatibilityModes.fromSqlMode("sqlmode=none", "DAMENG"), "none yields null");
    }

    @Test
    public void profileResolutionPrefersProductModeIdWithLegacyFallback() {
        TypeProfile g8cOracle = TypeProfileRegistry.resolve("GBASE 8C", "ORACLE", "oracle");
        Assert.assertEquals("ORACLE", g8cOracle.targetMappingType(), "8c oracle mode profile");

        TypeProfile g8cPg = TypeProfileRegistry.resolve("GBASE 8C", "GBASE 8C", "pg");
        Assert.assertEquals("GBASE 8C", g8cPg.targetMappingType(), "8c pg mode product profile");

        TypeProfile g8cMysql = TypeProfileRegistry.resolve("GBASE 8C", "MYSQL", "mysql");
        Assert.assertEquals("MYSQL", g8cMysql.targetMappingType(), "8c mysql profile");

        TypeProfile dmMssql = TypeProfileRegistry.resolve("DAMENG", "DAMENG", "mssql");
        Assert.assertEquals("DAMENG", dmMssql.targetMappingType(), "unregistered mssql profile falls back to product default");

        TypeProfile kbOracle = TypeProfileRegistry.resolve("KINGBASE", "ORACLE", "oracle");
        Assert.assertEquals("ORACLE", kbOracle.targetMappingType(), "kb oracle profile");

        Assert.assertEquals(TypeProfileRegistry.resolve("GBASE 8C", "GBASE 8C"), g8cPg,
                "legacy 2-arg lookup returns same profile for gbase8c pg fallback");
    }

    @Test
    public void targetSemanticsCarriesExplicitModeIdWithoutInferLoss() {
        TargetSemantics dmMssql = TargetSemantics.of("DAMENG", "DAMENG", "DAMENG", "mssql");
        Assert.assertEquals("mssql", dmMssql.modeId(), "explicit modeId preserved even when mapping literal is DAMENG");
        Assert.assertEquals("DAMENG", dmMssql.mappingType(), "mappingType unchanged");

        Assert.assertEquals("mysql", TargetSemantics.of("GBASE 8C", "MYSQL").modeId(), "inferred 8c mysql");
        Assert.assertEquals("pg", TargetSemantics.of("GBASE 8C", "GBASE 8C").modeId(), "inferred 8c pg");
        Assert.assertEquals("oracle", TargetSemantics.of("GBASE 8C", "ORACLE").modeId(), "inferred 8c oracle");
    }

    @Test
    public void gbase8cAutoIncrementDependsOnModeIdNotJustProduct() {
        ColumnsInfo id = column("ID", "BIGINT");
        id.setIsAutoincrement(true);
        id.setIsNullable(false);

        TargetSemantics bMode = TargetSemantics.of("GBASE 8C", "MYSQL", "MYSQL", "mysql");
        String bDdl = TypeMapper.buildCreateTableScript("MYSQL", bMode, "MYSQL", "T_ID",
                List.of(id), List.of("ID"), null, new ArrayList<>(), null, false, false,
                Collections.emptyList(), false, Collections.emptySet(), null);
        Assert.assertContains(bDdl, "BIGINT AUTO_INCREMENT NOT NULL", "GBase 8C B mode uses native AUTO_INCREMENT");

        TargetSemantics aMode = TargetSemantics.of("GBASE 8C", "ORACLE", "ORACLE", "oracle");
        String aDdl = TypeMapper.buildCreateTableScript("ORACLE", aMode, "ORACLE", "T_ID",
                List.of(id), List.of("ID"), null, new ArrayList<>(), null, false, false,
                Collections.emptyList(), false, Collections.emptySet(), null);
        Assert.assertTrue(aDdl.contains("SERIAL"), "GBase 8C A mode uses SERIAL family");
        Assert.assertFalse(aDdl.contains("AUTO_INCREMENT"), "GBase 8C A mode must not use AUTO_INCREMENT");

        TargetSemantics pgMode = TargetSemantics.of("GBASE 8C", "GBASE 8C", "GBASE 8C", "pg");
        String pgDdl = TypeMapper.buildCreateTableScript("POSTGRESQL", pgMode, "POSTGRESQL", "T_ID",
                List.of(id), List.of("ID"), null, new ArrayList<>(), null, false, false,
                Collections.emptyList(), false, Collections.emptySet(), null);
        Assert.assertTrue(pgDdl.contains("SERIAL"), "GBase 8C PG mode uses SERIAL family");
        Assert.assertFalse(pgDdl.contains("AUTO_INCREMENT"), "GBase 8C PG mode must not use AUTO_INCREMENT");
    }

    @Test
    public void gbase8cMysqlModeBinaryDefaultsToBytea() {
        TargetSemantics bMode = TargetSemantics.of("GBASE 8C", "MYSQL", "MYSQL", "mysql");
        for (String bt : new String[]{"BLOB", "LONGBLOB", "TINYBLOB", "MEDIUMBLOB", "VARBINARY", "RAW"}) {
            Assert.assertEquals("BYTEA", TypeMappingResolver.normalizeMappedBinaryType(
                    bt + ("VARBINARY".equals(bt) ? "(32)" : ""), bMode, "MYSQL", "MYSQL", bt),
                    "B mode binary target for " + bt);
        }
        Assert.assertEquals("INT", TypeMappingResolver.normalizeMappedBinaryType(
                "INT", bMode, "MYSQL", "MYSQL", "INT"), "B mode non-binary untouched");
    }

    private static ColumnsInfo column(String name, String type) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName(name);
        c.setColType(type);
        c.setIsNullable(true);
        return c;
    }
}
