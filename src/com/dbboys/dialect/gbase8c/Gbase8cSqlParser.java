package com.dbboys.dialect.gbase8c;

import com.dbboys.dialect.common.PostgreSqlFamilySqlParser;

/**
 * GBase 8c SQL parser.
 * GBase 8c is openGauss-based (PostgreSQL-compatible), so all dollar-quote and
 * PL/pgSQL parsing logic comes from {@link PostgreSqlFamilySqlParser}.
 */
public class Gbase8cSqlParser extends PostgreSqlFamilySqlParser {
}
