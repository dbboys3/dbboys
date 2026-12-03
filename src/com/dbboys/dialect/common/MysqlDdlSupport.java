package com.dbboys.dialect.common;

import java.util.regex.Pattern;

/**
 * Shared MySQL DDL formatting helpers.
 */
public final class MysqlDdlSupport {

    private static final String DELIMITER = "$$";
    private static final Pattern CREATE_DEFINER = Pattern.compile(
            "(?is)^(\\s*CREATE\\s+)(?:DEFINER\\s*=\\s*\\S+\\s+)");

    private MysqlDdlSupport() {
    }

    /** Removes the MySQL account-bound DEFINER clause following CREATE. */
    public static String removeDefiner(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        return CREATE_DEFINER.matcher(ddl).replaceFirst("$1");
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
