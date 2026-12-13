package com.dbboys.service.migration.type;

/**
 * Resolves the renderer for a target type family.
 */
public final class TargetTypeRenderers {

    private static final TargetTypeRenderer ORACLE = new OracleTypeRenderer();
    private static final TargetTypeRenderer MYSQL = new MysqlTypeRenderer();
    private static final TargetTypeRenderer POSTGRESQL = new PostgresTypeRenderer();
    private static final TargetTypeRenderer INFORMIX = new InformixTypeRenderer();
    private static final TargetTypeRenderer SQLSERVER = new SqlserverTypeRenderer();
    private static final TargetTypeRenderer SQLITE = new SqliteTypeRenderer();
    private static final TargetTypeRenderer ANSI = new AnsiTypeRenderer();

    private TargetTypeRenderers() {
    }

    public static TargetTypeRenderer forType(String targetType) {
        return switch (TypeFamily.of(targetType)) {
            case ORACLE -> ORACLE;
            case MYSQL -> MYSQL;
            case POSTGRESQL -> POSTGRESQL;
            case INFORMIX -> INFORMIX;
            case SQLSERVER -> SQLSERVER;
            case SQLITE -> SQLITE;
            case ANSI -> ANSI;
        };
    }
}
