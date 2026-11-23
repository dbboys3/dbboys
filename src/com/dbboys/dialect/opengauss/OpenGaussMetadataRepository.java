package com.dbboys.dialect.opengauss;

import com.dbboys.dialect.common.OpenGaussFamilyMetadataRepository;

/**
 * openGauss metadata repository. All shared logic lives in {@link OpenGaussFamilyMetadataRepository}
 * (including the DBCOMPATIBILITY-aware database listing and {@code getTableSqlMode}).
 */
public final class OpenGaussMetadataRepository extends OpenGaussFamilyMetadataRepository {
}
