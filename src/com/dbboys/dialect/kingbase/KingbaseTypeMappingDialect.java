package com.dbboys.dialect.kingbase;

import com.dbboys.service.migration.type.TypeProfile;
import com.dbboys.service.migration.type.TypeMappingDialect;

import java.util.List;
import java.util.Map;

public final class KingbaseTypeMappingDialect implements TypeMappingDialect {

    @Override
    public String dbType() {
        return "KINGBASE";
    }

    @Override
    public List<TypeProfile> typeProfiles() {
        return List.of(
                TypeProfile.oracleCompatible("KINGBASE", "ORACLE", "ORACLE")
                        .withExactTypeMappings(Map.of(
                                "RAW", "BYTEA",
                                "LONG RAW", "BYTEA",
                                "BLOB", "BYTEA",
                                "CLOB", "TEXT",
                                "BINARY_FLOAT", "REAL",
                                "BINARY_DOUBLE", "DOUBLE PRECISION"))
                        .withOraclePassthrough(),
                TypeProfile.standard("KINGBASE", "MYSQL", "MYSQL"),
                TypeProfile.standard("KINGBASE", "KINGBASE", "KINGBASE"));
    }
}
