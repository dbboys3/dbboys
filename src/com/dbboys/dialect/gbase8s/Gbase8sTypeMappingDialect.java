package com.dbboys.dialect.gbase8s;

import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.service.migration.type.TypeMappingDialect;
import com.dbboys.service.migration.type.TypeProfile;

import java.util.List;
import java.util.Map;

public final class Gbase8sTypeMappingDialect implements TypeMappingDialect {

    @Override
    public String dbType() {
        return "GBASE 8S";
    }

    @Override
    public List<TypeProfile> typeProfiles() {
        return List.of(
                TypeProfile.oracleCompatible("GBASE 8S", "ORACLE", "ORACLE")
                        .withExactTypeMappings(Map.of(
                                "BINARY_FLOAT", "FLOAT",
                                "BINARY_DOUBLE", "DOUBLE PRECISION",
                                "DOUBLE", "DOUBLE PRECISION"))
                        .withFamilyOverrides(Map.of(
                                TypeMapper.GenericType.BLOB, "BYTE",
                                TypeMapper.GenericType.CLOB, "TEXT",
                                TypeMapper.GenericType.TEXT, "TEXT",
                                TypeMapper.GenericType.DATETIME,
                                "DATETIME YEAR TO SECOND"))
                        .withOraclePassthrough(),
                TypeProfile.standard("GBASE 8S", "MYSQL", "MYSQL"),
                TypeProfile.standard("GBASE 8S", "GBASE 8S", "GBASE 8S"));
    }
}
