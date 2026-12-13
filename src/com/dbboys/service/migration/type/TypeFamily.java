package com.dbboys.service.migration.type;

import java.util.Locale;

/**
 * SQL type semantics shared by database products with compatible type systems.
 */
public enum TypeFamily {
    ORACLE,
    MYSQL,
    POSTGRESQL,
    INFORMIX,
    SQLSERVER,
    SQLITE,
    ANSI;

    public static TypeFamily of(String dbType) {
        if (dbType == null || dbType.isBlank()) {
            return ANSI;
        }
        return switch (dbType.trim().toUpperCase(Locale.ROOT)) {
            case "ORACLE", "DAMENG" -> ORACLE;
            case "MYSQL" -> MYSQL;
            case "POSTGRESQL", "KINGBASE", "GBASE 8C", "OPENGAUSS" -> POSTGRESQL;
            case "GBASE 8S", "INFORMIX" -> INFORMIX;
            case "SQLSERVER" -> SQLSERVER;
            case "SQLITE" -> SQLITE;
            default -> ANSI;
        };
    }
}
