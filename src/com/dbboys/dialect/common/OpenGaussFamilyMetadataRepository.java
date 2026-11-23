package com.dbboys.dialect.common;

/**
 * Shared metadata implementation for the openGauss family (openGauss, GBase 8c).
 * All metadata queries are PostgreSQL-compatible; this layer is the extension
 * point for openGauss-specific catalog differences.
 */
public abstract class OpenGaussFamilyMetadataRepository extends PostgreSqlFamilyMetadataRepository {
}
