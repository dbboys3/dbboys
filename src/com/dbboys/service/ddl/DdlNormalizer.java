package com.dbboys.service.ddl;

import com.dbboys.service.migration.SqlModeDdlSupport;

/**
 * 目标端 DDL 规范化：迁移与复制粘贴共用的同一份规则。
 */
public final class DdlNormalizer {

    private DdlNormalizer() {
    }

    /**
     * 统一规范化：去掉会话级 SET SQLMODE；Oracle 源到非 Oracle 目标（或目标处于 Oracle 兼容模式）
     * 时去掉 EDITIONABLE 等版本修饰；Oracle 兼容模式再去掉双引号标识符并转大写。
     */
    public static String normalizeForTarget(String ddl, String sourceDbType,
                                            String targetDbType, boolean oracleCompatibilityMode) {
        String normalized = SqlModeDdlSupport.removeSetEnvironmentSqlMode(ddl);
        if (SqlModeDdlSupport.shouldRemoveOracleEdition(sourceDbType, targetDbType)
                || oracleCompatibilityMode) {
            normalized = SqlModeDdlSupport.removeOracleEditionModifiers(normalized);
        }
        if (oracleCompatibilityMode) {
            normalized = SqlModeDdlSupport.removeOracleDoubleQuotedIdentifiers(normalized);
        }
        return normalized;
    }

    /** Oracle 兼容模式目标的完整规范化：去版本修饰 + 去双引号转大写。 */
    public static String normalizeOracleCompatibility(String ddl) {
        return SqlModeDdlSupport.removeOracleDoubleQuotedIdentifiers(
                SqlModeDdlSupport.removeOracleEditionModifiers(ddl));
    }

    /**
     * Removes explicit constraint names while retaining the constraint keyword
     * required by dialects such as Informix/GBase 8s.
     * For example {@code CONSTRAINT UK_CODE UNIQUE (CODE)} becomes
     * {@code UNIQUE (CODE)}, and {@code ADD CONSTRAINT FK_EMP FOREIGN KEY}
     * becomes {@code ADD FOREIGN KEY}. DROP/ENABLE/DISABLE/RENAME operations
     * keep names because they need the original identifier.
     */
    public static String removeConstraintNames(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        StringBuilder result = new StringBuilder(ddl.length());
        String previousWord = "";
        for (int i = 0; i < ddl.length();) {
            char ch = ddl.charAt(i);
            char next = i + 1 < ddl.length() ? ddl.charAt(i + 1) : 0;
            if (ch == '\'' || ch == '"' || ch == '`') {
                int end = scanQuoted(ddl, i, ch);
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '[') {
                int end = scanBracketQuoted(ddl, i);
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '-' && next == '-') {
                int end = ddl.indexOf('\n', i + 2);
                end = end < 0 ? ddl.length() : end + 1;
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && next == '*') {
                int end = ddl.indexOf("*/", i + 2);
                end = end < 0 ? ddl.length() : end + 2;
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (isWordStart(ch)) {
                int end = scanWord(ddl, i);
                String word = ddl.substring(i, end);
                if ("CONSTRAINT".equalsIgnoreCase(word)
                        && !keepsConstraintName(previousWord)) {
                    int nameStart = skipWhitespaceAndComments(ddl, end);
                    if (!isConstraintTypeAt(ddl, nameStart)) {
                        int nameEnd = scanConstraintName(ddl, nameStart);
                        if (nameEnd > nameStart) {
                            int typeStart = skipWhitespaceAndComments(ddl, nameEnd);
                            if (isConstraintTypeAt(ddl, typeStart)) {
                                i = typeStart;
                                continue;
                            }
                            // Informix/GBase places the name after REFERENCES.
                            i = nameEnd;
                            continue;
                        }
                    }
                }
                result.append(word);
                previousWord = word;
                i = end;
                continue;
            }
            result.append(ch);
            if (ch == ';') {
                previousWord = "";
            }
            i++;
        }
        return result.toString();
    }

    private static boolean keepsConstraintName(String previousWord) {
        return "DROP".equalsIgnoreCase(previousWord)
                || "ENABLE".equalsIgnoreCase(previousWord)
                || "DISABLE".equalsIgnoreCase(previousWord)
                || "RENAME".equalsIgnoreCase(previousWord);
    }

    private static boolean isConstraintTypeAt(String sql, int index) {
        String word = wordAt(sql, index);
        return "PRIMARY".equalsIgnoreCase(word)
                || "UNIQUE".equalsIgnoreCase(word)
                || "CHECK".equalsIgnoreCase(word)
                || "FOREIGN".equalsIgnoreCase(word)
                || "REFERENCES".equalsIgnoreCase(word)
                || "DEFAULT".equalsIgnoreCase(word)
                || "EXCLUDE".equalsIgnoreCase(word)
                || "NOT".equalsIgnoreCase(word);
    }

    private static String wordAt(String sql, int index) {
        if (index < 0 || index >= sql.length() || !isWordStart(sql.charAt(index))) {
            return "";
        }
        return sql.substring(index, scanWord(sql, index));
    }

    private static int skipWhitespaceAndComments(String sql, int index) {
        int i = index;
        while (i < sql.length()) {
            while (i < sql.length() && Character.isWhitespace(sql.charAt(i))) {
                i++;
            }
            if (i + 1 < sql.length() && sql.charAt(i) == '-' && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            if (i + 1 < sql.length() && sql.charAt(i) == '/' && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? sql.length() : end + 2;
                continue;
            }
            break;
        }
        return i;
    }

    private static int scanConstraintName(String sql, int index) {
        if (index >= sql.length()) {
            return index;
        }
        char ch = sql.charAt(index);
        if (ch == '"' || ch == '`') {
            return scanQuoted(sql, index, ch);
        }
        if (ch == '[') {
            return scanBracketQuoted(sql, index);
        }
        if (!isWordStart(ch)) {
            return index;
        }
        int end = scanWord(sql, index);
        while (end < sql.length() && sql.charAt(end) == '.') {
            int partStart = end + 1;
            if (partStart < sql.length()
                    && (sql.charAt(partStart) == '"' || sql.charAt(partStart) == '`'
                    || sql.charAt(partStart) == '[' || isWordStart(sql.charAt(partStart)))) {
                char part = sql.charAt(partStart);
                end = part == '"' || part == '`'
                        ? scanQuoted(sql, partStart, part)
                        : part == '[' ? scanBracketQuoted(sql, partStart)
                        : scanWord(sql, partStart);
            } else {
                break;
            }
        }
        return end;
    }

    private static int scanQuoted(String sql, int start, char quote) {
        int i = start + 1;
        while (i < sql.length()) {
            char ch = sql.charAt(i);
            if (ch == '\\' && quote != '"' && i + 1 < sql.length()) {
                i += 2;
                continue;
            }
            if (ch == quote) {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return sql.length();
    }

    private static int scanBracketQuoted(String sql, int start) {
        int i = start + 1;
        while (i < sql.length()) {
            if (sql.charAt(i) == ']') {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == ']') {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return sql.length();
    }

    private static boolean isWordStart(char ch) {
        return Character.isLetter(ch) || ch == '_';
    }

    private static int scanWord(String sql, int start) {
        int i = start + 1;
        while (i < sql.length()) {
            char ch = sql.charAt(i);
            if (!(Character.isLetterOrDigit(ch) || ch == '_' || ch == '$' || ch == '#')) {
                break;
            }
            i++;
        }
        return i;
    }
}
