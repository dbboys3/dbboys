package com.dbboys.dialect.gbase8c;

import com.dbboys.dialect.common.PostgreSqlFamilyDdlRepository;

/**
 * GBase 8c DDL export repository. All shared logic lives in {@link PostgreSqlFamilyDdlRepository};
 * only GBase 8c-specific hook values remain here.
 */
public final class Gbase8cDdlRepository extends PostgreSqlFamilyDdlRepository {

    @Override
    protected String defaultSchemaName() {
        return "public";
    }
}
