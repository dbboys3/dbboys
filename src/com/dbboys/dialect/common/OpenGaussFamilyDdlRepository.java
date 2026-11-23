package com.dbboys.dialect.common;

/**
 * Shared DDL export implementation for the openGauss family (openGauss, GBase 8c).
 * All DDL generation is PostgreSQL-compatible; the family shares the
 * {@code public} default schema.
 */
public abstract class OpenGaussFamilyDdlRepository extends PostgreSqlFamilyDdlRepository {

    @Override
    protected String defaultSchemaName() {
        return "public";
    }
}
