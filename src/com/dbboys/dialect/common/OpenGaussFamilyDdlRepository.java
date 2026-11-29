package com.dbboys.dialect.common;

/**
 * Shared DDL export implementation for the openGauss family (openGauss, GBase 8c).
 * All DDL generation is PostgreSQL-compatible; the family shares the
 * {@code public} default schema.
 */
public abstract class OpenGaussFamilyDdlRepository extends PostgreSqlFamilyDdlRepository {

    private static final String SQL_SEQUENCE_DDL = """
            SELECT
                s.sequence_name,
                s.data_type,
                COALESCE(s.start_value::text, '1') AS start_value,
                s.minimum_value::text AS min_value,
                s.maximum_value::text AS max_value,
                s.increment::text AS increment,
                CASE WHEN s.cycle_option = 'YES' THEN 'CYCLE' ELSE 'NO CYCLE' END AS cycle_option,
                '1' AS cache_size
            FROM information_schema.sequences s
            WHERE s.sequence_schema = ? AND s.sequence_name = ?
            """;

    @Override
    protected String defaultSchemaName() {
        return "public";
    }

    @Override
    protected String sequenceDdlSql() {
        return SQL_SEQUENCE_DDL;
    }
}
