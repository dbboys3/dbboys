package com.dbboys.dialect.gbase8c;

import com.dbboys.dialect.common.OpenGaussFamilySqlexeRepository;

/**
 * GBase 8c SQL execution repository.
 * All shared logic ({@code SET search_path} schema switching, {@code EXPLAIN},
 * error-position, session recovery and the read-only DBCOMPATIBILITY sqlmode
 * capability) lives in {@link OpenGaussFamilySqlexeRepository}.
 */
public final class Gbase8cSqlexeRepository extends OpenGaussFamilySqlexeRepository {
}
