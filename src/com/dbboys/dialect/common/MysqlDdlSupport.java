package com.dbboys.dialect.common;

/**
 * Shared MySQL DDL formatting helpers.
 */
public final class MysqlDdlSupport {

    private static final String DELIMITER = "$$";

    private MysqlDdlSupport() {
    }

    /**
     * Wraps a routine or trigger DDL in a MySQL custom-delimiter block.
     * The final semicolon is removed so the closing {@code $$} terminates the statement.
     */
    public static String wrapDelimiterBlock(String ddl) {
        if (ddl == null || ddl.isBlank() || "--".equals(ddl.trim())) {
            return ddl;
        }
        String body = ddl.trim();
        if (body.regionMatches(true, 0, "DELIMITER", 0, "DELIMITER".length())) {
            return body;
        }
        while (body.endsWith(";")) {
            body = body.substring(0, body.length() - 1).stripTrailing();
        }
        if (body.isEmpty()) {
            return ddl;
        }
        return "DELIMITER " + DELIMITER + "\n"
                + body + "\n"
                + DELIMITER;
    }
}
