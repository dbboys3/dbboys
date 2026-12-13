package com.dbboys.service.migration.type;

/**
 * Exact source-type override owned by a source dialect and restricted to one
 * target product and SQLMODE.
 */
public record PairOverride(String sourceMode, String sourceType,
                           String targetProductDbType, String targetMode,
                           String targetType) {
}
