package com.dbboys.dialect.opengauss;

import com.dbboys.dialect.common.OpenGaussFamilyInstanceAdminRepository;

/**
 * openGauss instance-admin repository. All shared logic lives in
 * {@link OpenGaussFamilyInstanceAdminRepository}; only the openGauss-specific
 * system owner remains here.
 */
public final class OpenGaussInstanceAdminRepository extends OpenGaussFamilyInstanceAdminRepository {

    @Override
    protected String systemOwnerName() {
        return "omm";
    }
}
