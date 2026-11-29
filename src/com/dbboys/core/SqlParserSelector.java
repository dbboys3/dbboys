package com.dbboys.core;

import com.dbboys.model.Connect;

import java.util.Locale;

/**
 * Selects the SQL parser by SQLMODE first, then by the actual database type.
 */
public final class SqlParserSelector {

    private SqlParserSelector() {
    }

    public static SqlParser resolve(Connect connect) {
        return resolve(DatabasePlatformResolver.getInstance(), connect, null);
    }

    public static SqlParser resolve(Connect connect, String preferredSqlMode) {
        return resolve(DatabasePlatformResolver.getInstance(), connect, preferredSqlMode);
    }

    public static SqlParser resolve(DatabasePlatformResolver resolver,
                                    Connect connect,
                                    String preferredSqlMode) {
        if (resolver == null || connect == null) {
            throw new IllegalArgumentException("resolver and connect are required");
        }
        String sqlMode = firstNonBlank(
                preferredSqlMode,
                connect.getSqlmode(),
                SqlModeCapability.sqlModeFromProps(connect));
        String syntaxType = parserDbType(sqlMode);
        if (syntaxType != null) {
            try {
                return resolver.requirePlatform(syntaxType).parser();
            } catch (Exception ignored) {
                // Unsupported compatibility mode: fall back to the actual product parser.
            }
        }
        return resolver.requirePlatform(connect).parser();
    }

    static String parserDbType(String sqlMode) {
        if (sqlMode == null || sqlMode.isBlank()) {
            return null;
        }
        String mode = sqlMode.trim().toLowerCase(Locale.ROOT);
        if (mode.startsWith("sqlmode=")) {
            mode = mode.substring("sqlmode=".length()).trim();
        }
        return switch (mode) {
            case "oracle" -> "ORACLE";
            case "mysql", "oceanbase" -> "MYSQL";
            case "gbase", "gbase 8s", "informix" -> "GBASE 8S";
            case "pg", "postgres", "postgresql" -> "POSTGRESQL";
            case "mssql", "sqlserver", "sql server" -> "SQLSERVER";
            case "none" -> null;
            default -> null;
        };
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
