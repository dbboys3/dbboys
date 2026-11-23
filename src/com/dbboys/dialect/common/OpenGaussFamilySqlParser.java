package com.dbboys.dialect.common;

/**
 * Shared SQL parser for the openGauss family (openGauss, GBase 8c).
 * The family is PostgreSQL-compatible, so all dollar-quote and PL/pgSQL
 * parsing logic comes from {@link PostgreSqlFamilySqlParser}; this layer is
 * the extension point for openGauss-specific syntax.
 */
public abstract class OpenGaussFamilySqlParser extends PostgreSqlFamilySqlParser {
}
