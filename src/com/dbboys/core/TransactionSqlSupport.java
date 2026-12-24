package com.dbboys.core;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure SQL classification and pending-transaction text rules used by the SQL tab.
 */
public final class TransactionSqlSupport {
    private static final Set<String> DDL_KEYWORDS = Set.of(
            "ALTER", "CREATE", "DROP", "TRUNCATE", "RENAME", "COMMENT", "GRANT", "REVOKE");
    private static final Pattern ROLLBACK_TO_SAVEPOINT = Pattern.compile(
            "(?is)^ROLLBACK(?:\\s+(?:WORK|TRAN|TRANSACTION))?\\s+TO\\b.*");
    private static final Pattern BEGIN_EXPLICIT = Pattern.compile(
            "(?is)^(?:BEGIN\\s+(?:WORK|TRAN|TRANSACTION)\\b.*|START\\s+TRANSACTION\\b.*)$");

    private TransactionSqlSupport() {
    }

    public static boolean isCommit(String sql) {
        String normalized = stripLeadingCommentsAndWhitespace(sql);
        return startsWithKeyword(normalized, "COMMIT");
    }

    /** ROLLBACK TO [SAVEPOINT] only undoes part of the transaction; the transaction stays open. */
    public static boolean isTransactionEndingRollback(String sql) {
        String normalized = stripLeadingCommentsAndWhitespace(sql);
        if (ROLLBACK_TO_SAVEPOINT.matcher(normalized).matches()) {
            return false;
        }
        return startsWithKeyword(normalized, "ROLLBACK");
    }

    /** Explicit transaction start such as BEGIN, BEGIN WORK, START TRANSACTION (not PL/SQL blocks). */
    public static boolean isTransactionBegin(String sql) {
        String normalized = stripTrailingSemicolon(stripLeadingCommentsAndWhitespace(sql)).trim();
        return normalized.equalsIgnoreCase("BEGIN")
                || BEGIN_EXPLICIT.matcher(normalized).matches();
    }

    public static boolean isDdl(String sql) {
        String normalized = stripLeadingCommentsAndWhitespace(sql);
        int tokenEnd = 0;
        while (tokenEnd < normalized.length()
                && Character.isLetter(normalized.charAt(tokenEnd))) {
            tokenEnd++;
        }
        if (tokenEnd == 0) {
            return false;
        }
        return DDL_KEYWORDS.contains(normalized.substring(0, tokenEnd).toUpperCase(Locale.ROOT));
    }

    public static String nextPendingSql(boolean autoCommit, boolean autoCommitsDdl,
                                       String currentPending, String executedSql) {
        String pending = currentPending == null ? "" : currentPending;
        if (isTransactionBegin(executedSql)) {
            return autoCommit ? formatSqlLine(executedSql) : pending + formatSqlLine(executedSql);
        }
        if (isCommit(executedSql) || isTransactionEndingRollback(executedSql)) {
            return "";
        }
        boolean implicitCommitDdl = autoCommitsDdl && isDdl(executedSql);
        if (!autoCommit) {
            return implicitCommitDdl ? "" : pending + formatSqlLine(executedSql);
        }
        if (pending.isEmpty()) {
            return "";
        }
        return implicitCommitDdl ? "" : pending + formatSqlLine(executedSql);
    }

    public static String stripLeadingCommentsAndWhitespace(String sql) {
        if (sql == null) {
            return "";
        }
        int i = 0;
        int n = sql.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(sql.charAt(i))) {
                i++;
            }
            if (i + 1 < n && sql.charAt(i) == '-' && sql.charAt(i + 1) == '-') {
                int newline = sql.indexOf('\n', i + 2);
                i = newline < 0 ? n : newline + 1;
            } else if (i + 1 < n && sql.charAt(i) == '/' && sql.charAt(i + 1) == '*') {
                int depth = 1;
                int j = i + 2;
                while (j < n && depth > 0) {
                    if (j + 1 < n && sql.charAt(j) == '/' && sql.charAt(j + 1) == '*') {
                        depth++;
                        j += 2;
                    } else if (j + 1 < n && sql.charAt(j) == '*' && sql.charAt(j + 1) == '/') {
                        depth--;
                        j += 2;
                    } else {
                        j++;
                    }
                }
                i = j;
            } else {
                break;
            }
        }
        return sql.substring(Math.min(i, n)).trim();
    }

    private static boolean startsWithKeyword(String sql, String keyword) {
        if (!sql.regionMatches(true, 0, keyword, 0, keyword.length())) {
            return false;
        }
        if (sql.length() == keyword.length()) {
            return true;
        }
        char next = sql.charAt(keyword.length());
        return !Character.isLetterOrDigit(next) && next != '_' && next != '$';
    }

    private static String stripTrailingSemicolon(String sql) {
        String result = sql.trim();
        while (result.endsWith(";")) {
            result = result.substring(0, result.length() - 1).trim();
        }
        return result;
    }

    private static String formatSqlLine(String sql) {
        String trimmed = stripTrailingSemicolon(sql == null ? "" : sql.trim()).trim();
        return trimmed + ";\n";
    }
}
