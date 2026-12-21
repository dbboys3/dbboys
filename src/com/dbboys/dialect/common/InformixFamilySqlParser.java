package com.dbboys.dialect.common;

import com.dbboys.model.Sql;

import java.util.Locale;

/**
 * Shared SQL parser for the Informix family (Informix, GBase 8S).
 * Encapsulates GBase 8S SQLMODE detection and switching logic.
 */
public abstract class InformixFamilySqlParser extends CommonSqlParser {

    private static final String[] GBASE_SQLMODES = {"gbase", "oracle", "mysql"};

    @Override
    protected String resolveEffectiveDialect() {
        return "INFORMIX";
    }

    @Override
    protected String multiLineEndPattern() {
        return "(?i)\\bend\\s+(procedure|function)\\s*;?"
                + "|" + "(?i)\\bend\\s*;\\s*/"
                + "|" + "(?i)\\bend\\b\\s+([a-zA-Z_][a-zA-Z0-9_$#\".]*)\\s*/"
                + "|" + "(?m:^\\s*/\\s*$)"
                + "|" + "(?i)\\bLANGUAGE\\s+(C|JAVA)\\s*;";
    }

    @Override
    protected boolean isMultiLineSqlStart(String sql) {
        String normalized = stripCommentsOnly(sql).trim();
        if (normalized.isEmpty()) {
            return false;
        }

        // CREATE [OR REPLACE] [FUNCTION|PROCEDURE]
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
                "(?is)^\\s*create\\s+(?:dba\\s+)?(?:or\\s+replace\\s+)?(?<TYPE>function|procedure)\\b"
        ).matcher(normalized);
        if (!matcher.find()) {
            return false;
        }

        String routineType = matcher.group("TYPE").toLowerCase(Locale.ROOT);
        int index = skipWhitespace(normalized, matcher.end());
        if (startsWithIgnoreCase(normalized, index, "if not exists")) {
            index = skipWhitespace(normalized, index + "if not exists".length());
        }

        // Skip qualified name: owner.name or "owner"."name"

        // For Informix SPL: any CREATE FUNCTION/PROCEDURE is multi-line,
        // regardless of what follows. The body must always end with
        // END FUNCTION / END PROCEDURE.
        return true;
    }

    @Override
    protected boolean isAnonymousBlockStart(String sql) {
        String normalized = stripCommentsOnly(sql);
        if (normalized.isBlank()) {
            return false;
        }
        return java.util.regex.Pattern.compile(
                "(?i)^\\s*\\b(begin)(?!\\s*(;|work))|(?i)^\\s*\\b(DECLARE)(?!\\s*;)"
        ).matcher(normalized).find();
    }

    @Override
    protected String extractBlockName(String normalizedSql) {
        String normalized = stripCommentsOnly(normalizedSql).trim();
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
                "(?is)^\\s*create\\s+(?:dba\\s+)?(?:or\\s+replace\\s+)?"
                        + "(?<TYPE>procedure|function)\\b"
        ).matcher(normalized);
        if (matcher.find()) {
            int index = skipWhitespace(normalized, matcher.end());
            if (startsWithIgnoreCase(normalized, index, "if not exists")) {
                index = skipWhitespace(normalized, index + "if not exists".length());
            }
            int nameEnd = skipQualifiedName(normalized, index);
            if (nameEnd > index) {
                return extractLastIdentifier(normalized.substring(index, nameEnd));
            }
        }
        return "";
    }

    // ------------------------------------------------------------------
    // GBase 8S SQLMODE detection
    // ------------------------------------------------------------------

    /**
     * Detects a GBase 8S {@code SET ENVIRONMENT SQLMODE 'xxx'} statement
     * and returns the sqlmode value (gbase / oracle / mysql), or null.
     */
    public static String detectGbaseSqlmodeChange(String addSql) {
        if (addSql == null || addSql.isBlank()) return null;
        // 语句可能带前导注释（如导出脚本中 "-- trigger : xxx" 与 SET 语句同属一条）
        // 只解析开头这条语句的前缀；不能对整条大 INSERT/CREATE 语句做全局正则替换。
        int index = skipSqlTrivia(addSql, 0);
        index = consumeKeyword(addSql, index, "set");
        if (index < 0) return null;
        index = skipSqlTrivia(addSql, index);
        index = consumeKeyword(addSql, index, "environment");
        if (index < 0) return null;
        index = skipSqlTrivia(addSql, index);
        index = consumeKeyword(addSql, index, "sqlmode");
        if (index < 0) return null;
        index = skipSqlTrivia(addSql, index);
        if (index >= addSql.length()) return null;
        char quote = addSql.charAt(index);
        if (quote != '\'' && quote != '"') return null;
        int modeStart = index + 1;
        for (String mode : GBASE_SQLMODES) {
            int modeEnd = modeStart + mode.length();
            if (modeEnd < addSql.length()
                    && addSql.regionMatches(true, modeStart, mode, 0, mode.length())
                    && addSql.charAt(modeEnd) == quote) {
                return mode;
            }
        }
        return null;
    }

    private static int skipSqlTrivia(String sql, int index) {
        int length = sql.length();
        while (index < length) {
            char current = sql.charAt(index);
            if (Character.isWhitespace(current) || current == '\uFEFF') {
                index++;
                continue;
            }
            if (current == '-' && index + 1 < length && sql.charAt(index + 1) == '-') {
                index += 2;
                while (index < length && sql.charAt(index) != '\n' && sql.charAt(index) != '\r') {
                    index++;
                }
                continue;
            }
            if (current == '/' && index + 1 < length && sql.charAt(index + 1) == '*') {
                int commentEnd = sql.indexOf("*/", index + 2);
                if (commentEnd < 0) {
                    return length;
                }
                index = commentEnd + 2;
                continue;
            }
            break;
        }
        return index;
    }

    private static int consumeKeyword(String sql, int index, String keyword) {
        if (index < 0 || index + keyword.length() > sql.length()
                || !sql.regionMatches(true, index, keyword, 0, keyword.length())) {
            return -1;
        }
        return index + keyword.length();
    }

    @Override
    protected void onNewStatementStart(Sql sql, String addSql) {
        String detectedMode = detectGbaseSqlmodeChange(addSql);
        if (detectedMode != null) {
            sql.setSqlmode(detectedMode);
        }
    }

    private static int findMatchingParenthesis(String sql, int openParenIndex) {
        int depth = 0;
        for (int i = openParenIndex; i < sql.length(); i++) {
            char currentChar = sql.charAt(i);
            if (currentChar == '(') {
                depth++;
            } else if (currentChar == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }
}
