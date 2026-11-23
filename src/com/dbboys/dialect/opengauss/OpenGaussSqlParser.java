package com.dbboys.dialect.opengauss;

import com.dbboys.dialect.common.OpenGaussFamilySqlParser;

/**
 * openGauss SQL parser.
 * openGauss is PostgreSQL-compatible, so all dollar-quote and PL/pgSQL
 * parsing logic comes from {@link OpenGaussFamilySqlParser}.
 */
public class OpenGaussSqlParser extends OpenGaussFamilySqlParser {
}
