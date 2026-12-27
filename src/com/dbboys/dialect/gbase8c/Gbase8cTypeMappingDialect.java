package com.dbboys.dialect.gbase8c;

import com.dbboys.service.migration.type.TypeProfile;
import com.dbboys.service.migration.type.TypeMappingDialect;

import java.util.List;
import java.util.Map;

public final class Gbase8cTypeMappingDialect implements TypeMappingDialect {

    @Override
    public String dbType() {
        return "GBASE 8C";
    }

    @Override
    public List<TypeProfile> typeProfiles() {
        return List.of(
                TypeProfile.oracleCompatible("GBASE 8C", "ORACLE", "ORACLE")
                        .withExactTypeMappings(Map.of(
                                "RAW", "BYTEA",
                                "LONG RAW", "BYTEA")),
                TypeProfile.standard("GBASE 8C", "MYSQL", "MYSQL"),
                TypeProfile.standard("GBASE 8C", "GBASE 8C", "GBASE 8C"));
    }
}
