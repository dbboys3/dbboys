package com.dbboys.dialect.opengauss;

import com.dbboys.service.migration.type.TypeProfile;
import com.dbboys.service.migration.type.TypeMappingDialect;

import java.util.List;

public final class OpenGaussTypeMappingDialect implements TypeMappingDialect {

    @Override
    public String dbType() {
        return "OPENGAUSS";
    }

    @Override
    public List<TypeProfile> typeProfiles() {
        return List.of(
                TypeProfile.oracleCompatible("OPENGAUSS", "ORACLE", "ORACLE"),
                TypeProfile.standard("OPENGAUSS", "MYSQL", "MYSQL"),
                TypeProfile.standard("OPENGAUSS", "OPENGAUSS", "OPENGAUSS"));
    }
}
