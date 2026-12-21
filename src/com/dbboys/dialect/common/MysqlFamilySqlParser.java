package com.dbboys.dialect.common;

import com.dbboys.model.Sql;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared SQL parser for the MySQL family.
 * Handles BEGIN...END compound routines/triggers and single-statement bodies
 * (such as {@code RETURN ...;}, {@code SELECT ...;}, {@code INSERT ...;}).
 * DELIMITER directive handling is done by the common segmenter.
 */
public abstract class MysqlFamilySqlParser extends CommonSqlParser {

    private static final Pattern TRIGGER_START_PATTERN = Pattern.compile(
            "(?is)^\\s*create\\s+(?:or\\s+replace\\s+)?trigger\\b");
    private static final Pattern ROUTINE_START_PATTERN = Pattern.compile(
            "(?is)^\\s*create\\s+(?:or\\s+replace\\s+)?(?<TYPE>function|procedure)\\b");
    private static final Pattern FOR_EACH_ROW_PATTERN = Pattern.compile(
            "(?i)\\bfor\\s+each\\s+row\\b");

    private enum BodyKind { BEGIN_BLOCK, SINGLE_STATEMENT, UNKNOWN }

    @Override
    protected String resolveEffectiveDialect() {
        return "MYSQL";
    }

    @Override
    protected String multiLineEndPattern() {
        return "(?i)\\bend\\s+(procedure|function)\\s*;?"
                + "|" + "(?i)\\bend\\s*;\\s*/"
                + "|" + "(?i)\\bend\\s*;?$";
    }

    @Override
    protected boolean isMultiLineSqlStart(String sql) {
        BodyKind kind = resolveBodyKind(sql);
        if (kind == BodyKind.BEGIN_BLOCK) {
            return true;
        }
        if (kind == BodyKind.SINGLE_STATEMENT) {
            return false;
        }
        // 触发器头部（FOR EACH ROW）尚未写完整时保持按多行块累积，避免编辑中途误切。
        String normalized = stripCommentsOnly(sql).trim();
        return isTriggerStart(normalized);
    }

    /**
     * 单语句体（无 BEGIN...END）的函数/过程/触发器在分号段处即完成，但仍标记为
     * {@code MULTI_LINE_SQL}，使执行与导入沿用 DDL 的 Statement 直执方式。
     */
    @Override
    public Sql modifySql(Sql sql, String addSql) {
        boolean startsNewStatement = sql.getSqlstr() == null || sql.getSqlstr().isEmpty();
        Sql result = super.modifySql(sql, addSql);
        if (startsNewStatement && result.getSqlEnd()
                && resolveBodyKind(result.getSqlstr()) == BodyKind.SINGLE_STATEMENT) {
            result.setSqlType("MULTI_LINE_SQL");
            if (result.getBlockName() == null || result.getBlockName().isEmpty()) {
                result.setBlockName(extractBlockName(result.getSqlstr()));
            }
        }
        return result;
    }

    @Override
    protected boolean isAnonymousBlockStart(String sql) {
        String normalized = stripCommentsOnly(sql);
        if (normalized.isBlank()) {
            return false;
        }
        return Pattern.compile(
                "(?i)^\\s*\\b(begin)(?!\\s*(;|work))"
        ).matcher(normalized).find();
    }

    @Override
    protected String extractBlockName(String normalizedSql) {
        String normalized = stripCommentsOnly(normalizedSql).trim();
        Pattern namedPattern = Pattern.compile(
                "(?is)^\\s*create\\s+(?:or\\s+replace\\s+)?"
                        + "(?<TYPE>procedure|function|trigger)\\b");
        Matcher namedMatcher = namedPattern.matcher(normalized);
        if (namedMatcher.find()) {
            int index = skipWhitespace(normalized, namedMatcher.end());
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

    private static boolean isTriggerStart(String trimmedNormalized) {
        return TRIGGER_START_PATTERN.matcher(trimmedNormalized).find();
    }

    private static BodyKind resolveBodyKind(String sql) {
        if (sql == null || sql.isEmpty()) {
            return BodyKind.UNKNOWN;
        }
        String normalized = stripCommentsOnly(sql).trim();
        if (normalized.isEmpty()) {
            return BodyKind.UNKNOWN;
        }
        if (isTriggerStart(normalized)) {
            return resolveTriggerBodyKind(normalized);
        }
        return resolveRoutineBodyKind(normalized);
    }

    private static BodyKind resolveTriggerBodyKind(String normalized) {
        Matcher forEachRow = FOR_EACH_ROW_PATTERN.matcher(normalized);
        int forEachRowEnd = -1;
        while (forEachRow.find()) {
            if (!isInsideQuotes(normalized, forEachRow.start())) {
                forEachRowEnd = forEachRow.end();
            }
        }
        if (forEachRowEnd < 0) {
            return BodyKind.UNKNOWN;
        }
        int pos = skipWhitespace(normalized, forEachRowEnd);
        int orderEnd = matchWords(normalized, pos, "follows");
        if (orderEnd < 0) {
            orderEnd = matchWords(normalized, pos, "precedes");
        }
        if (orderEnd >= 0) {
            pos = skipWhitespace(normalized, orderEnd);
            pos = skipNameToken(normalized, pos);
        }
        return classifyBodyStart(normalized, pos);
    }

    private static BodyKind resolveRoutineBodyKind(String normalized) {
        Matcher matcher = ROUTINE_START_PATTERN.matcher(normalized);
        if (!matcher.find()) {
            return BodyKind.UNKNOWN;
        }
        String routineType = matcher.group("TYPE").toLowerCase(Locale.ROOT);
        int index = skipWhitespace(normalized, matcher.end());
        if (startsWithIgnoreCase(normalized, index, "if not exists")) {
            index = skipWhitespace(normalized, index + "if not exists".length());
        }

        int nameEnd = skipQualifiedName(normalized, index);
        if (nameEnd <= index) {
            return BodyKind.UNKNOWN;
        }

        int remainderStart = skipWhitespace(normalized, nameEnd);
        if (remainderStart >= normalized.length() || normalized.charAt(remainderStart) != '(') {
            return BodyKind.UNKNOWN;
        }
        int closeParenIndex = findMatchingParenthesis(normalized, remainderStart);
        if (closeParenIndex < 0) {
            return BodyKind.UNKNOWN;
        }
        int afterParams = skipWhitespace(normalized, closeParenIndex + 1);

        if ("function".equals(routineType)) {
            int afterReturns = matchWords(normalized, afterParams, "returns");
            if (afterReturns < 0) {
                return classifyBodyStart(normalized, afterParams);
            }
            int tailStart = findFunctionTypeTailKeyword(normalized, afterReturns);
            return classifyBodyStart(normalized, skipCharacteristics(normalized, tailStart));
        }

        return classifyBodyStart(normalized, skipCharacteristics(normalized, afterParams));
    }

    private static BodyKind classifyBodyStart(String normalized, int pos) {
        int p = skipWhitespace(normalized, pos);
        if (p >= normalized.length()) {
            return BodyKind.UNKNOWN;
        }
        if (matchWords(normalized, p, "begin") >= 0) {
            return BodyKind.BEGIN_BLOCK;
        }
        return BodyKind.SINGLE_STATEMENT;
    }

    /** 在 RETURNS 返回类型之后定位特征子句或例程体起始的关键字位置。 */
    private static int findFunctionTypeTailKeyword(String text, int start) {
        int i = start;
        int depth = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = skipQuoted(text, i, c);
                continue;
            }
            if (c == '(') {
                depth++;
                i++;
                continue;
            }
            if (c == ')') {
                if (depth > 0) {
                    depth--;
                }
                i++;
                continue;
            }
            if (depth == 0 && (Character.isLetter(c) || c == '_')
                    && (i == 0 || (!Character.isJavaIdentifierPart(text.charAt(i - 1))
                            && text.charAt(i - 1) != '$'))
                    && isTypeTailKeywordAt(text, i)) {
                return i;
            }
            i++;
        }
        return text.length();
    }

    private static boolean isTypeTailKeywordAt(String text, int i) {
        return matchWords(text, i, "deterministic") >= 0
                || matchWords(text, i, "no", "sql") >= 0
                || matchWords(text, i, "contains", "sql") >= 0
                || matchWords(text, i, "reads", "sql") >= 0
                || matchWords(text, i, "modifies", "sql") >= 0
                || matchWords(text, i, "sql", "security") >= 0
                || matchWords(text, i, "comment") >= 0
                || matchWords(text, i, "language", "sql") >= 0
                || matchWords(text, i, "character", "set") >= 0
                || matchWords(text, i, "collate") >= 0
                || matchWords(text, i, "begin") >= 0
                || matchWords(text, i, "return") >= 0
                || matchWords(text, i, "select") >= 0
                || matchWords(text, i, "insert") >= 0
                || matchWords(text, i, "update") >= 0
                || matchWords(text, i, "delete") >= 0
                || matchWords(text, i, "call") >= 0
                || matchWords(text, i, "if") >= 0
                || matchWords(text, i, "case") >= 0
                || matchWords(text, i, "loop") >= 0
                || matchWords(text, i, "while") >= 0
                || matchWords(text, i, "repeat") >= 0
                || (matchWords(text, i, "set") >= 0 && !isPrecededByWord(text, i, "character"));
    }

    private static int skipCharacteristics(String text, int pos) {
        int p = skipWhitespace(text, pos);
        while (p < text.length()) {
            int end = matchWords(text, p, "deterministic");
            if (end < 0) {
                end = matchWords(text, p, "no", "sql");
            }
            if (end < 0) {
                end = matchWords(text, p, "contains", "sql");
            }
            if (end < 0) {
                end = matchWords(text, p, "reads", "sql", "data");
            }
            if (end < 0) {
                end = matchWords(text, p, "reads", "sql");
            }
            if (end < 0) {
                end = matchWords(text, p, "modifies", "sql", "data");
            }
            if (end < 0) {
                end = matchWords(text, p, "modifies", "sql");
            }
            if (end < 0 && matchWords(text, p, "sql", "security") >= 0) {
                int afterSqlSecurity = matchWords(text, p, "sql", "security");
                end = skipIdentifierToken(text, skipWhitespace(text, afterSqlSecurity));
            }
            if (end < 0) {
                end = matchWords(text, p, "language", "sql");
            }
            if (end < 0 && matchWords(text, p, "comment") >= 0) {
                int afterComment = matchWords(text, p, "comment");
                int quoteStart = skipWhitespace(text, afterComment);
                if (quoteStart < text.length() && text.charAt(quoteStart) == '\'') {
                    end = skipQuoted(text, quoteStart, '\'');
                } else {
                    break;
                }
            }
            if (end < 0 && matchWords(text, p, "character", "set") >= 0) {
                int afterCharSet = matchWords(text, p, "character", "set");
                end = skipIdentifierToken(text, skipWhitespace(text, afterCharSet));
            }
            if (end < 0) {
                end = matchWords(text, p, "collate");
            }
            if (end < 0 || end <= p) {
                break;
            }
            p = skipWhitespace(text, end);
        }
        return p;
    }

    private static int matchWords(String text, int pos, String... words) {
        int p = skipWhitespace(text, pos);
        for (int idx = 0; idx < words.length; idx++) {
            String word = words[idx];
            if (idx > 0) {
                if (p >= text.length() || !Character.isWhitespace(text.charAt(p))) {
                    return -1;
                }
                p = skipWhitespace(text, p);
            }
            if (!text.regionMatches(true, p, word, 0, word.length())) {
                return -1;
            }
            int after = p + word.length();
            if (after < text.length()) {
                char c = text.charAt(after);
                if (Character.isJavaIdentifierPart(c) || c == '$') {
                    return -1;
                }
            }
            p = after;
        }
        return p;
    }

    private static int skipIdentifierToken(String text, int pos) {
        int i = pos;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '$') {
                i++;
            } else {
                break;
            }
        }
        return i;
    }

    private static int skipNameToken(String text, int pos) {
        int i = pos;
        while (i < text.length() && !Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int skipQuoted(String text, int start, char quote) {
        int i = start + 1;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == quote) {
                if (i + 1 < text.length() && text.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return text.length();
    }

    private static boolean isInsideQuotes(String text, int target) {
        int i = 0;
        while (i < target) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                int end = skipQuoted(text, i, c);
                if (end > target) {
                    return true;
                }
                i = end;
                continue;
            }
            i++;
        }
        return false;
    }

    private static boolean isPrecededByWord(String text, int pos, String word) {
        int end = pos;
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        int start = end;
        while (start > 0) {
            char c = text.charAt(start - 1);
            if (Character.isLetterOrDigit(c) || c == '_') {
                start--;
            } else {
                break;
            }
        }
        return end > start && text.substring(start, end).equalsIgnoreCase(word);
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
