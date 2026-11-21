package com.dbboys.dialect.kingbase;

import com.dbboys.dialect.common.PostgreSqlFamilyInstanceAdminRepository;

/**
 * KingbaseES instance-admin repository. All shared logic lives in {@link PostgreSqlFamilyInstanceAdminRepository};
 * only KingbaseES-specific hook values remain here.
 */
public final class KingbaseInstanceAdminRepository extends PostgreSqlFamilyInstanceAdminRepository {

    @Override
    protected String systemOwnerName() {
        return "system";
    }
}
