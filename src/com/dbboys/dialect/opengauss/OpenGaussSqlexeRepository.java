package com.dbboys.dialect.opengauss;

import com.dbboys.dialect.common.OpenGaussFamilySqlexeRepository;

/**
 * openGauss SQL execution repository.
 * All shared logic ({@code SET search_path} schema switching, {@code EXPLAIN},
 * error-position, session recovery and the read-only DBCOMPATIBILITY sqlmode
 * capability) lives in {@link OpenGaussFamilySqlexeRepository}.
 */
public final class OpenGaussSqlexeRepository extends OpenGaussFamilySqlexeRepository {
}
