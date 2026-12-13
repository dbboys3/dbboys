package com.dbboys.dialect.dameng;

import com.dbboys.service.migration.type.TypeProfile;
import com.dbboys.service.migration.type.TypeMappingDialect;

import java.util.List;

public final class DamengTypeMappingDialect implements TypeMappingDialect {

    @Override
    public String dbType() {
        return "DAMENG";
    }

    @Override
    public List<TypeProfile> typeProfiles() {
        return List.of(
                TypeProfile.oracleCompatible("DAMENG", "ORACLE", "ORACLE")
                        .withOraclePassthrough(),
                TypeProfile.standard("DAMENG", "MYSQL", "MYSQL"),
                TypeProfile.standard("DAMENG", "DAMENG", "DAMENG"));
    }
}
