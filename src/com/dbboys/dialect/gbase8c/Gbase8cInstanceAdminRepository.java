package com.dbboys.dialect.gbase8c;

import com.dbboys.dialect.common.PostgreSqlFamilyInstanceAdminRepository;

/**
 * GBase 8c instance-admin repository. All shared logic lives in
 * {@link PostgreSqlFamilyInstanceAdminRepository}; only GBase 8c-specific
 * hook values remain here.
 */
public final class Gbase8cInstanceAdminRepository extends PostgreSqlFamilyInstanceAdminRepository {

    @Override
    protected String systemOwnerName() {
        return "gbase";
    }
}
