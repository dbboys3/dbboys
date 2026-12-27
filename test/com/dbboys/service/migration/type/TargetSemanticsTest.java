package com.dbboys.service.migration.type;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;

public class TargetSemanticsTest {

    @Test
    public void separatesPhysicalMappingAndDdlDialect() {
        TargetSemantics kb = TargetSemantics.of("KINGBASE", "KINGBASE");
        Assert.assertTrue(kb.isPhysicalProduct("KINGBASE"), "physical kingbase");
        Assert.assertTrue(kb.isMappingType("KINGBASE"), "mapping kingbase");
        Assert.assertEquals(TypeFamily.POSTGRESQL, kb.mappingFamily(), "TypeFamily of KINGBASE literal");

        TargetSemantics gbase8cA = TargetSemantics.of("GBASE 8C", "ORACLE");
        Assert.assertTrue(gbase8cA.isPhysicalProduct("GBASE 8C"), "physical gbase8c");
        Assert.assertFalse(gbase8cA.isMappingType("GBASE 8C"), "mapping type is ORACLE literal");
        Assert.assertTrue(gbase8cA.isMappingType("ORACLE"), "oracle mapping type");
        Assert.assertTrue(gbase8cA.isProductTarget("GBASE 8C"), "product predicate matches physical");
        Assert.assertTrue(gbase8cA.isProductTarget("ORACLE"), "product predicate matches mapping literal");

        Connect c = new Connect();
        c.setDbtype("GBASE 8C");
        TargetSemantics fromConnect = TargetSemantics.from(c, "ORACLE");
        Assert.assertEquals("ORACLE", fromConnect.ddlDialect(), "ddl dialect follows mapping type");
        Assert.assertEquals("GBASE 8C", fromConnect.physicalProduct(), "physical product from connect");

        TargetSemantics noMapping = TargetSemantics.from(c, null);
        Assert.assertEquals("GBASE 8C", noMapping.mappingType(), "blank mapping type falls back to physical");
        Assert.assertEquals("GBASE 8C", noMapping.ddlDialect(), "blank mapping type ddl dialect falls back");
    }

    @Test
    public void nullPhysicalProductKeepsLegacyBlankChecks() {
        TargetSemantics t = TargetSemantics.of(null, "ORACLE");
        Assert.assertEquals(null, t.physicalProduct(), "raw physical product stays null when unspecified");
        Assert.assertEquals("ORACLE", t.effectivePhysicalProduct(), "effective physical fallback to mapping");
        Assert.assertFalse(t.isPhysicalProduct("ORACLE"), "isPhysicalProduct strict when unspecified");
        Assert.assertTrue(t.isProductTarget("ORACLE"), "isProductTarget still matches mapping literal");
    }

    @Test
    public void mapDefaultTypeTargetSemanticsMatchesLegacyOverload() {
        String[] sourceTypes = {"INTERVAL YEAR(2) TO MONTH", "INTERVAL DAY(2) TO SECOND(3)",
                "RAW", "LONG RAW", "BIT", "VARCHAR2", "NUMBER", "BLOB", "JSON"};
        String[][] targets = {
                {"DAMENG", "DAMENG"}, {"KINGBASE", "KINGBASE"}, {"GBASE 8C", "ORACLE"},
                {"GBASE 8C", "GBASE 8C"}, {"ORACLE", "ORACLE"}
        };
        for (String st : sourceTypes) {
            ColumnsInfo col = column(st);
            for (String[] tgt : targets) {
                List<String> w1 = new ArrayList<>();
                List<String> w2 = new ArrayList<>();
                String legacy = TypeMappingResolver.mapDefaultType("ORACLE", tgt[1], "ORACLE", tgt[0], col, w1);
                String modern = TypeMappingResolver.mapDefaultType("ORACLE",
                        TargetSemantics.of(tgt[0], tgt[1]), "ORACLE", col, w2);
                Assert.assertEquals(legacy, modern, "same mapping for " + st + " -> " + tgt[0] + "/" + tgt[1]);
                Assert.assertEquals(w1.size(), w2.size(), "same warning count");
            }
        }
    }

    private static ColumnsInfo column(String type) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName("c");
        c.setColType(type);
        return c;
    }
}
