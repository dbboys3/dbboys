package com.dbboys.dialect.opengauss;

import com.dbboys.dialect.common.OpenGaussFamilyDdlRepository;

/**
 * openGauss DDL export repository. All shared logic lives in {@link OpenGaussFamilyDdlRepository}
 * (including the {@code public} default schema); only openGauss-specific hooks would remain here.
 */
public final class OpenGaussDdlRepository extends OpenGaussFamilyDdlRepository {

    @Override
    protected boolean includeRoutineInExport(String routineName, String routineType) {
        return !"f".equalsIgnoreCase(routineType)
                || !OpenGaussMetadataRepository.isSystemFunction(routineName);
    }
}
