package com.dbboys.dialect.gbase8c;

import com.dbboys.dialect.common.OpenGaussFamilyInstanceAdminRepository;

/**
 * GBase 8c instance-admin repository. All shared logic lives in
 * {@link OpenGaussFamilyInstanceAdminRepository}; only the GBase 8c-specific
 * system owner remains here.
 */
public final class Gbase8cInstanceAdminRepository extends OpenGaussFamilyInstanceAdminRepository {

    @Override
    protected String systemOwnerName() {
        return "gbase";
    }
}
