package com.dbboys.core;

import com.dbboys.model.Connect;

import java.util.Locale;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * Selects the SQL parser by SQLMODE first, then by the actual database type.
 */
public final class SqlParserSelector {
    private static final Logger log = LogManager.getLogger(SqlParserSelector.class);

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
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                // Unsupported compatibility mode: fall back to the actual product parser.
            }
        }
        return resolver.requirePlatform(connect).parser();
    }

    /**
     * 容错解析：连接未选或 dbtype 为空时静默回退 {@link DefaultSqlParser}；
     * 解析失败也回退并只打 debug 日志，供 SQL 编辑器等允许空连接的界面初始化使用。
     */
    public static SqlParser resolveOrDefault(DatabasePlatformResolver resolver,
                                             Connect connect,
                                             String preferredSqlMode) {
        if (connect == null || connect.getDbtype() == null || connect.getDbtype().isBlank()) {
            return new DefaultSqlParser();
        }
        try {
            return resolve(resolver, connect, preferredSqlMode);
        } catch (Exception e) {
            log.debug("Fallback to DefaultSqlParser for dbtype={}", connect.getDbtype(), e);
            return new DefaultSqlParser();
        }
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
