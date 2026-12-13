package com.dbboys.service.migration.type;

import java.util.List;

/**
 * Describes declarative type profiles for one database product.
 */
public interface TypeMappingDialect {

    String dbType();

    List<TypeProfile> typeProfiles();

    default List<PairOverride> outgoingOverrides() {
        return List.of();
    }
}
