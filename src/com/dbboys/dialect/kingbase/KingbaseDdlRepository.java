package com.dbboys.dialect.kingbase;

import com.dbboys.dialect.common.PostgreSqlFamilyDdlRepository;

/**
 * KingbaseES DDL export repository. All shared logic lives in {@link PostgreSqlFamilyDdlRepository};
 * only KingbaseES-specific hook values remain here.
 */
public final class KingbaseDdlRepository extends PostgreSqlFamilyDdlRepository {

    @Override
    protected String defaultSchemaName() {
        return "public";
    }
}
