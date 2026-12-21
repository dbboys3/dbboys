package com.dbboys.service.export;

import java.util.Locale;

/** Cross-dialect type-name classification for character and binary large objects. */
public final class LobTypeSupport {
    public enum Kind {
        NONE,
        CHARACTER,
        BINARY
    }

    private LobTypeSupport() {
    }

    public static boolean isLargeObject(String typeName) {
        return kindOf(typeName) != Kind.NONE;
    }

    public static Kind kindOf(String typeName) {
        if (typeName == null || typeName.isBlank()) {
            return Kind.NONE;
        }
        String normalized = typeName.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (normalized.matches("n?varchar\\s*\\(\\s*max\\s*\\)")) {
            return Kind.CHARACTER;
        }
        if (normalized.matches("varbinary\\s*\\(\\s*max\\s*\\)")) {
            return Kind.BINARY;
        }
        int parameterStart = normalized.indexOf('(');
        String base = parameterStart >= 0
                ? normalized.substring(0, parameterStart).trim() : normalized;
        return switch (base) {
            case "clob", "nclob", "dbclob", "clob2", "text", "ntext",
                 "tinytext", "mediumtext", "longtext", "long text",
                 "long", "longvarchar", "long varchar",
                 "longnvarchar", "long nvarchar", "long vargraphic",
                 "character large object", "national character large object",
                 "nchar large object" -> Kind.CHARACTER;
            case "byte", "blob", "tinyblob", "mediumblob", "longblob",
                 "bytea", "image", "long raw",
                 "longvarbinary", "long varbinary", "long varbinary for bit data",
                 "long varchar for bit data", "binary large object", "bfile" -> Kind.BINARY;
            default -> Kind.NONE;
        };
    }
}
