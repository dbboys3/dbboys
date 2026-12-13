package com.dbboys.service.migration.type;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;
import java.util.Optional;

public class TypeProfileRegistryTest {

    @Test
    public void resolvesProductSpecificSqlModeProfiles() {
        TypeProfile gbaseMysql = TypeProfileRegistry.resolve(
                "ORACLE", "ORACLE", "GBASE 8S", "MYSQL");
        Assert.assertEquals("GBASE8S_MYSQL", gbaseMysql.name(),
                "GBase mysql mode must select its product profile");
        Assert.assertEquals("MYSQL", gbaseMysql.targetMappingType(),
                "GBase mysql profile must use MySQL base mapping");
        Assert.assertTrue(gbaseMysql.passthroughTypes().isEmpty(),
                "GBase MySQL mode must not keep Oracle national or JSON types");

        TypeProfile gbaseOracle = TypeProfileRegistry.resolve(
                "ORACLE", "ORACLE", "GBASE 8S", "ORACLE");
        Assert.assertEquals("GBASE8S_ORACLE", gbaseOracle.name(),
                "GBase Oracle mode must select its product profile");
        Assert.assertEquals("ORACLE", gbaseOracle.targetMappingType(),
                "GBase Oracle mode must keep Oracle target mapping type");
        Assert.assertEquals("BYTE", gbaseOracle.familyOverrides().get(
                        TypeMapper.GenericType.BLOB),
                "GBase Oracle profile must apply physical type rules");
        Assert.assertTrue(gbaseOracle.passthroughUnmappedOracleTypes(),
                "GBase Oracle profile keeps Oracle source types");
    }

    @Test
    public void fallsBackToGenericModeProfile() {
        TypeProfile oracle = TypeProfileRegistry.resolve(
                "ORACLE", "ORACLE", "ORACLE", "ORACLE");
        Assert.assertEquals("ORACLE", oracle.targetMappingType(),
                "real Oracle target must use the generic Oracle profile");
        Assert.assertTrue(oracle.familyOverrides().isEmpty(),
                "generic Oracle profile must not apply GBase physical rules");
        Assert.assertTrue(oracle.passthroughUnmappedOracleTypes(),
                "generic Oracle profile keeps original Oracle types");

        TypeProfile mysql = TypeProfileRegistry.resolve(
                "CUSTOM", "CUSTOMMODE", "MYSQL", "MYSQL");
        Assert.assertEquals("MYSQL", mysql.targetMappingType(),
                "unknown products must fall back to the target mode profile");

        TypeProfile custom = TypeProfileRegistry.resolve(
                "CUSTOM", "CUSTOMMODE", "CUSTOM", "CUSTOMMODE");
        Assert.assertEquals("CUSTOMMODE", custom.targetMappingType(),
                "unknown modes must use a generic profile");
    }

    @Test
    public void kingbaseOracleModeUsesOracleOriginalTypes() {
        TypeProfile profile = TypeProfileRegistry.resolve(
                "ORACLE", "ORACLE", "KINGBASE", "ORACLE");
        Assert.assertEquals("ORACLE", profile.targetMappingType(),
                "Kingbase Oracle mode must keep Oracle target mapping type");
        Assert.assertTrue(profile.passthroughUnmappedOracleTypes(),
                "Kingbase Oracle mode must preserve unmapped Oracle types");
        Assert.assertEquals("BYTEA", profile.exactTypeMappings().get("RAW"),
                "Kingbase Oracle mode must map RAW to BYTEA");
    }

    @Test
    public void dialectCanDeclareExactCrossProductOverride() {
        TypeProfileRegistry.registerDialect(new TypeMappingDialect() {
            @Override
            public String dbType() {
                return "TEST SOURCE";
            }

            @Override
            public List<TypeProfile> typeProfiles() {
                return List.of(TypeProfile.standard("TEST SOURCE", "ORACLE", "ORACLE"));
            }

            @Override
            public List<PairOverride> outgoingOverrides() {
                return List.of(new PairOverride(
                        "ORACLE", "A", "DAMENG", "ORACLE", "B"));
            }
        });

        Optional<String> mapped = TypeProfileRegistry.resolveTypeOverride(
                "TEST SOURCE", "ORACLE", "A", "DAMENG", "ORACLE");
        Assert.assertEquals("B", mapped.orElse(null),
                "source dialect must own its cross-product override");
        Assert.assertTrue(TypeProfileRegistry.resolveTypeOverride(
                        "TEST SOURCE", "ORACLE", "A", "DAMENG", "MYSQL").isEmpty(),
                "override must not leak into another target mode");
    }
}
