package com.dbboys.service.migration.type;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class TypeMappingResolverTest {

    private static ColumnsInfo column(String type, int length, int precision, int scale) {
        ColumnsInfo column = new ColumnsInfo();
        column.setColName("c");
        column.setColType(type);
        column.setColLength(length);
        column.setTypeP(precision);
        column.setTypeS(scale);
        return column;
    }

    @Test
    public void columnTypeUsesBaseNameAndMetadataParameters() {
        ColumnType type = ColumnType.of(column("VARCHAR2(100) UNSIGNED", 0, 100, 0));

        Assert.assertEquals("VARCHAR2", type.base(),
                "base name must remove parameters and decorations");
        Assert.assertEquals(100, type.length(),
                "length must come from metadata precision");
        Assert.assertTrue(type.unsigned(), "unsigned must be detected from raw text");
    }

    @Test
    public void profileMappingsAndDisplayTypesAreReusable() {
        TypeProfileRegistry.registerDialect(new TypeMappingDialect() {
            @Override
            public String dbType() {
                return "TYPE TEST DB";
            }

            @Override
            public List<TypeProfile> typeProfiles() {
                return List.of(TypeProfile.standard("TYPE TEST DB", "TESTMODE", "ORACLE")
                        .withExactTypeMappings(Map.of("varchar2", "VARCHAR2"))
                        .withDisplayTypes(List.of("NUMBER", "VARCHAR2")));
            }
        });

        TypeProfile profile = TypeProfileRegistry.resolve(
                "TYPE TEST DB", "TESTMODE", "TYPE TEST DB", "TESTMODE");
        Assert.assertEquals("VARCHAR2", profile.exactTypeMappings().get("VARCHAR2"),
                "profile mapping keys must be normalized");
        Assert.assertEquals(List.of("NUMBER", "VARCHAR2"),
                TypeProfileRegistry.displayTypes("TYPE TEST DB", "TESTMODE"),
                "display types must come from the profile");
    }

    @Test
    public void resolverAppliesProfileRulesBeforeTargetRenderer() {
        String mapped = TypeMappingResolver.mapDefaultType(
                "ORACLE", "ORACLE", "GBASE 8S", "GBASE 8S",
                column("BLOB", 0, 0, 0), new ArrayList<>());

        Assert.assertEquals("BYTE", mapped,
                "GBase family override must win over the generic renderer");

        String exact = TypeMappingResolver.mapDefaultType(
                "ORACLE", "ORACLE", "GBASE 8S", "GBASE 8S",
                column("BINARY_FLOAT", 0, 0, 0), new ArrayList<>());
        Assert.assertEquals("FLOAT", exact,
                "GBase exact mapping must win over generic normalization");
    }
}
