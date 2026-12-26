package com.dbboys.service.ddl;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 迁移 / 复制粘贴 / 导出共用的 DDL 文本处理：限定符重写、标识符去引号、
 * 外键约束名提取、Oracle 标识符引号风格等纯函数。
 */
public final class DdlTextSupport {

    private DdlTextSupport() {
    }

    /** Ensure non-empty DDL text ends with a line break, without adding a blank line. */
    public static String ensureTrailingNewline(String ddl) {
        if (ddl == null || ddl.isEmpty()
                || ddl.endsWith("\n") || ddl.endsWith("\r")) {
            return ddl;
        }
        return ddl + "\n";
    }

    /**
     * 替换/剥离 SQL 代码区的限定词（大小写不敏感，保留原引号风格，大小写跟随源文本）。
     * 跳过单引号字符串、行/块注释和美元引号字符串；引号必须成对匹配，不误删字符串引号。
     * {@code replacement} 为 null 时剥离 {@code qualifier.} 前缀。
     */
    public static String rewriteQualifier(String ddl, String qualifier, String replacement) {
        if (ddl == null || qualifier == null || qualifier.isBlank()) {
            return ddl;
        }
        String q = Pattern.quote(qualifier.trim());
        Pattern pattern = Pattern.compile(
                "(?i)(?<![\\w$#\"'`\\[])("
                        + "\"" + q + "\""
                        + "|`" + q + "`"
                        + "|\\[" + q + "\\]"
                        + "|" + q
                        + ")\\s*\\.");
        StringBuilder result = new StringBuilder(ddl.length());
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < ddl.length();) {
            char ch = ddl.charAt(i);
            if (ch == '\'') {
                flushQualifierCode(result, code, pattern, replacement);
                int end = scanSingleQuotedLiteral(ddl, i);
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '-' && i + 1 < ddl.length() && ddl.charAt(i + 1) == '-') {
                flushQualifierCode(result, code, pattern, replacement);
                int end = ddl.indexOf('\n', i + 2);
                end = end < 0 ? ddl.length() : end;
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && i + 1 < ddl.length() && ddl.charAt(i + 1) == '*') {
                flushQualifierCode(result, code, pattern, replacement);
                int end = ddl.indexOf("*/", i + 2);
                end = end < 0 ? ddl.length() : end + 2;
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '$' && (i == 0 || !isSqlIdentifierPart(ddl.charAt(i - 1)))) {
                int tagEnd = i + 1;
                while (tagEnd < ddl.length()
                        && (Character.isLetterOrDigit(ddl.charAt(tagEnd))
                        || ddl.charAt(tagEnd) == '_')) {
                    tagEnd++;
                }
                if (tagEnd < ddl.length() && ddl.charAt(tagEnd) == '$') {
                    String delimiter = ddl.substring(i, tagEnd + 1);
                    int close = ddl.indexOf(delimiter, tagEnd + 1);
                    if (close >= 0) {
                        flushQualifierCode(result, code, pattern, replacement);
                        int end = close + delimiter.length();
                        result.append(ddl, i, end);
                        i = end;
                        continue;
                    }
                }
            }
            code.append(ch);
            i++;
        }
        flushQualifierCode(result, code, pattern, replacement);
        return result.toString();
    }

    private static void flushQualifierCode(StringBuilder out, StringBuilder code,
                                           Pattern pattern, String replacement) {
        if (code.length() == 0) {
            return;
        }
        Matcher matcher = pattern.matcher(code);
        StringBuilder segment = new StringBuilder();
        while (matcher.find()) {
            String matched = matcher.group(1);
            String text = replacement == null ? ""
                    : replacementWithMatchedQuote(matched, replacement);
            matcher.appendReplacement(segment, Matcher.quoteReplacement(text));
        }
        matcher.appendTail(segment);
        out.append(segment);
        code.setLength(0);
    }

    private static String replacementWithMatchedQuote(String matched, String replacement) {
        char first = matched.charAt(0);
        if (first == '"' || first == '`') {
            String inner = matched.substring(1, matched.length() - 1);
            String adjusted = adjustCase(inner, replacement);
            return first + adjusted.replace(String.valueOf(first),
                    String.valueOf(first) + first) + first + ".";
        }
        if (first == '[') {
            String inner = matched.substring(1, matched.length() - 1);
            return "[" + adjustCase(inner, replacement).replace("]", "]]") + "].";
        }
        return adjustCase(matched, replacement) + ".";
    }

    private static int scanSingleQuotedLiteral(String text, int start) {
        for (int i = start + 1; i < text.length(); i++) {
            if (text.charAt(i) == '\'') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '\'') {
                    i++;
                } else {
                    return i + 1;
                }
            }
        }
        return text.length();
    }

    private static boolean isSqlIdentifierPart(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$' || ch == '#';
    }

    /** 大小写跟随源文本：源全大写则目标大写、源全小写则目标小写，否则原样。 */
    public static String adjustCase(String matched, String replacement) {
        boolean upper = !matched.isEmpty() && matched.equals(matched.toUpperCase(Locale.ROOT));
        boolean lower = !matched.isEmpty() && matched.equals(matched.toLowerCase(Locale.ROOT));
        if (upper && !lower) {
            return replacement.toUpperCase(Locale.ROOT);
        }
        if (lower && !upper) {
            return replacement.toLowerCase(Locale.ROOT);
        }
        return replacement;
    }

    /** 从 ALTER TABLE ... ADD CONSTRAINT &lt;name&gt; FOREIGN KEY 语句中提取约束名（可带引号）。 */
    public static String extractForeignConstraintName(String statement) {
        Matcher matcher = Pattern.compile(
                "(?is)\\bADD\\s+CONSTRAINT\\s+"
                        + "(\"(?:[^\"]|\"\")*\"|`(?:[^`]|``)*`|\\[[^\\]]*\\]|\\S+)"
                        + "\\s+FOREIGN\\s+KEY\\b")
                .matcher(statement);
        return matcher.find() ? matcher.group(1) : "";
    }

    /** 去引号并小写，用于对象/约束名的去重比较。 */
    public static String normalizeObjectName(String name) {
        return unquoteIdentifier(name).toLowerCase(Locale.ROOT);
    }

    /** 逐段去除标识符引号（"…"、`…`、[…]），并还原双写转义。 */
    public static String unquoteIdentifier(String identifier) {
        String value = identifier == null ? "" : identifier.trim();
        String[] parts = value.split("\\.", -1);
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.length() >= 2
                    && ((part.startsWith("\"") && part.endsWith("\""))
                    || (part.startsWith("`") && part.endsWith("`"))
                    || (part.startsWith("[") && part.endsWith("]")))) {
                part = part.substring(1, part.length() - 1);
            }
            parts[i] = part.replace("\"\"", "\"")
                    .replace("``", "`")
                    .replace("]]", "]");
        }
        return String.join(".", parts);
    }

    /** 限定名的首段（{@code schema.table} → {@code schema}），无点号返回 null。 */
    public static String firstQualifier(String qualifiedName) {
        if (qualifiedName == null) {
            return null;
        }
        String value = qualifiedName.trim();
        int dot = value.indexOf('.');
        return dot > 0 ? value.substring(0, dot) : null;
    }

    /** 去除 DDL 中的模式限定前缀，保留字符串字面量与注释（与 Oracle 家族导出同一实现）。 */
    public static String stripSchemaQualifier(String ddl, String schema) {
        if (ddl == null || ddl.isBlank() || schema == null || schema.isBlank()) {
            return ddl;
        }
        String expected = schema.trim();
        StringBuilder out = new StringBuilder(ddl.length());
        int i = 0;
        while (i < ddl.length()) {
            char ch = ddl.charAt(i);
            if (ch == '\'') {
                int end = quotedLiteralEnd(ddl, i, '\'');
                out.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '-' && i + 1 < ddl.length() && ddl.charAt(i + 1) == '-') {
                int end = i + 2;
                while (end < ddl.length() && ddl.charAt(end) != '\n' && ddl.charAt(end) != '\r') {
                    end++;
                }
                out.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && i + 1 < ddl.length() && ddl.charAt(i + 1) == '*') {
                int close = ddl.indexOf("*/", i + 2);
                int end = close < 0 ? ddl.length() : close + 2;
                out.append(ddl, i, end);
                i = end;
                continue;
            }
            int qualifierEnd = schemaQualifierEnd(ddl, i, expected);
            if (qualifierEnd > i) {
                i = qualifierEnd;
                continue;
            }
            out.append(ch);
            i++;
        }
        return out.toString();
    }

    private static int quotedLiteralEnd(String text, int start, char quote) {
        int i = start + 1;
        while (i < text.length()) {
            if (text.charAt(i) == quote) {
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

    private static int schemaQualifierEnd(String text, int start, String schema) {
        if (start > 0) {
            char previous = text.charAt(start - 1);
            if (previous == '.' || Character.isLetterOrDigit(previous)
                    || previous == '_' || previous == '$' || previous == '#' || previous == '"') {
                return start;
            }
        }
        int cursor = start;
        if (text.charAt(cursor) == '[') {
            int close = text.indexOf(']', cursor + 1);
            if (close > cursor + 1 && text.substring(cursor + 1, close).equalsIgnoreCase(schema)) {
                int after = close + 1;
                while (after < text.length() && Character.isWhitespace(text.charAt(after))) {
                    after++;
                }
                if (after < text.length() && text.charAt(after) == '.') {
                    cursor = after + 1;
                    while (cursor < text.length()
                            && (text.charAt(cursor) == ' ' || text.charAt(cursor) == '\t')) {
                        cursor++;
                    }
                    return cursor;
                }
            }
            return start;
        }
        boolean quoted = text.charAt(cursor) == '"';
        if (quoted) {
            int end = quotedLiteralEnd(text, cursor, '"');
            if (end >= text.length() || text.charAt(end - 1) != '"') {
                return start;
            }
            String identifier = text.substring(cursor + 1, end - 1).replace("\"\"", "\"");
            if (!identifier.equals(schema)) {
                return start;
            }
            cursor = end;
        } else {
            if (!text.regionMatches(true, cursor, schema, 0, schema.length())) {
                return start;
            }
            cursor += schema.length();
            if (cursor < text.length()) {
                char next = text.charAt(cursor);
                if (Character.isLetterOrDigit(next) || next == '_' || next == '$' || next == '#') {
                    return start;
                }
            }
        }
        while (cursor < text.length() && Character.isWhitespace(text.charAt(cursor))) {
            cursor++;
        }
        if (cursor >= text.length() || text.charAt(cursor) != '.') {
            return start;
        }
        cursor++;
        while (cursor < text.length() && (text.charAt(cursor) == ' ' || text.charAt(cursor) == '\t')) {
            cursor++;
        }
        return cursor;
    }

    /** 限定名的最后一段（去模式/库前缀）；无点时原样返回，null 返回空串。 */
    public static String lastSegment(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }

    /** 从 start 开始扫描一个（可多段限定的）标识符的结束位置，支持 "…"/`…`/[…] 引号及双写转义。 */
    public static int scanDdlIdentifierEnd(String sql, int start) {
        int i = start;
        while (i < sql.length()) {
            char first = sql.charAt(i);
            if (first == '"' || first == '`') {
                i++;
                while (i < sql.length()) {
                    if (sql.charAt(i) == first) {
                        if (i + 1 < sql.length() && sql.charAt(i + 1) == first) {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
            } else if (first == '[') {
                int end = sql.indexOf(']', i + 1);
                i = end < 0 ? sql.length() : end + 1;
            } else {
                while (i < sql.length()
                        && !Character.isWhitespace(sql.charAt(i))
                        && sql.charAt(i) != '.') {
                    i++;
                }
            }
            if (i < sql.length() && sql.charAt(i) == '.') {
                i++;
                continue;
            }
            break;
        }
        return i;
    }

    /** 非空白限定词 trim 后加入集合。 */
    public static void addQualifier(Set<String> qualifiers, String qualifier) {
        if (qualifier != null && !qualifier.isBlank()) {
            qualifiers.add(qualifier.trim());
        }
    }

    /** 去掉 DROP 语句中的 IF EXISTS（目标库不支持时由调用方忽略失败）。 */
    public static String withoutDropIfExists(String dropSql) {
        if (dropSql == null || dropSql.isBlank()) {
            return dropSql;
        }
        return dropSql.replaceAll("(?i)\\s+IF EXISTS\\s+", " ").trim();
    }

    /** Oracle 引号风格：去引号后逐段大写并加双引号。 */
    public static String quoteOracleIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return identifier;
        }
        String[] parts = identifier.trim()
                .replace("\"", "")
                .replace("`", "")
                .split("\\.");
        StringBuilder quoted = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                quoted.append('.');
            }
            quoted.append('"').append(parts[i].toUpperCase(Locale.ROOT)).append('"');
        }
        return quoted.toString();
    }

    /** Oracle 无引号风格：去引号后整体大写。 */
    public static String unquotedOracleIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return identifier;
        }
        return identifier.trim()
                .replace("\"", "")
                .replace("`", "")
                .toUpperCase(Locale.ROOT);
    }

    public static String quoteOracleColumnList(String columns) {
        return mapColumnList(columns, DdlTextSupport::quoteOracleIdentifier);
    }

    public static String unquotedOracleColumnList(String columns) {
        return mapColumnList(columns, DdlTextSupport::unquotedOracleIdentifier);
    }

    private static String mapColumnList(String columns, java.util.function.Function<String, String> mapper) {
        if (columns == null || columns.isBlank()) {
            return columns;
        }
        return Arrays.stream(columns.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(mapper)
                .collect(Collectors.joining(", "));
    }

    /**
     * Converts Informix / GBase postfix casts ({@code expr :: type}) into Oracle
     * {@code CAST(expr AS type)} expressions outside string literals and comments.
     */
    public static String rewriteInformixCasts(String expression, String targetDbType) {
        if (expression == null || expression.indexOf("::") < 0
                || targetDbType == null
                || "GBASE 8S".equalsIgnoreCase(targetDbType.trim())
                || "INFORMIX".equalsIgnoreCase(targetDbType.trim())) {
            return expression;
        }
        StringBuilder result = new StringBuilder(expression.length());
        for (int i = 0; i < expression.length();) {
            char ch = expression.charAt(i);
            if (ch == '\'' || ch == '"' || ch == '`') {
                int end = scanQuotedText(expression, i, ch);
                result.append(expression, i, end);
                i = end;
                continue;
            }
            if (ch == '[') {
                int end = expression.indexOf(']', i + 1);
                end = end < 0 ? expression.length() : end + 1;
                result.append(expression, i, end);
                i = end;
                continue;
            }
            if (ch == '-' && i + 1 < expression.length() && expression.charAt(i + 1) == '-') {
                int end = expression.indexOf('\n', i + 2);
                end = end < 0 ? expression.length() : end;
                result.append(expression, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && i + 1 < expression.length() && expression.charAt(i + 1) == '*') {
                int end = expression.indexOf("*/", i + 2);
                end = end < 0 ? expression.length() : end + 2;
                result.append(expression, i, end);
                i = end;
                continue;
            }
            if (ch == ':' && i + 1 < expression.length() && expression.charAt(i + 1) == ':') {
                int operandStart = findCastOperandStart(result);
                int typeStart = skipSpacesForward(expression, i + 2);
                int typeEnd = scanCastTypeEnd(expression, typeStart);
                if (operandStart >= 0 && operandStart < result.length() && typeEnd > typeStart) {
                    String operand = result.substring(operandStart).strip();
                    String rawType = expression.substring(typeStart, typeEnd).trim();
                    String targetCastType = oracleCastTypeName(rawType);
                    if (!operand.isEmpty() && targetCastType != null) {
                        result.delete(operandStart, result.length());
                        result.append("CAST(").append(operand)
                                .append(" AS ").append(targetCastType).append(')');
                        i = typeEnd;
                        continue;
                    }
                }
            }
            result.append(ch);
            i++;
        }
        return result.toString();
    }

    /**
     * Removes PostgreSQL-style {@code ::type} casts outside string literals, quoted
     * identifiers and comments (used when rendering non-PG DDL from PG-family metadata).
     */
    public static String stripPostgresCasts(String expression) {
        if (expression == null || expression.indexOf("::") < 0) {
            return expression;
        }
        StringBuilder result = new StringBuilder(expression.length());
        for (int i = 0; i < expression.length();) {
            char ch = expression.charAt(i);
            if (ch == '\'' || ch == '"' || ch == '`') {
                int end = scanQuotedText(expression, i, ch);
                result.append(expression, i, end);
                i = end;
                continue;
            }
            if (ch == '-' && i + 1 < expression.length() && expression.charAt(i + 1) == '-') {
                int end = expression.indexOf('\n', i + 2);
                end = end < 0 ? expression.length() : end;
                result.append(expression, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && i + 1 < expression.length() && expression.charAt(i + 1) == '*') {
                int end = expression.indexOf("*/", i + 2);
                end = end < 0 ? expression.length() : end + 2;
                result.append(expression, i, end);
                i = end;
                continue;
            }
            if (ch == ':' && i + 1 < expression.length() && expression.charAt(i + 1) == ':') {
                int cursor = skipSpacesForward(expression, i + 2);
                int typeEnd = scanQualifiedCastTypeEnd(expression, cursor);
                if (typeEnd > cursor) {
                    i = typeEnd;
                    while (i < expression.length() && expression.charAt(i) == '[') {
                        int close = expression.indexOf(']', i + 1);
                        if (close < 0) break;
                        i = close + 1;
                    }
                    continue;
                }
            }
            result.append(ch);
            i++;
        }
        return result.toString();
    }

    private static int scanQualifiedCastTypeEnd(String text, int start) {
        int typeStart = start;
        while (typeStart < text.length() && text.charAt(typeStart) == '"') {
            typeStart = scanQuotedText(text, typeStart, '"');
            typeStart = skipSpacesForward(text, typeStart);
            if (typeStart < text.length() && text.charAt(typeStart) == '.') {
                typeStart = skipSpacesForward(text, typeStart + 1);
            } else {
                break;
            }
        }
        int typeEnd = scanCastTypeEnd(text, typeStart);
        if (typeEnd <= typeStart) return start;
        int end = typeEnd;
        while (true) {
            int dot = skipSpacesForward(text, end);
            if (dot < text.length() && text.charAt(dot) == '.') {
                int nextStart = skipSpacesForward(text, dot + 1);
                int nextEnd = scanCastTypeEnd(text, nextStart);
                if (nextEnd > nextStart) { end = nextEnd; continue; }
            }
            break;
        }
        return end;
    }

    /** Replaces Informix datetime-qualified temporal keywords nested inside expressions. */
    public static String normalizeOracleTemporalKeywords(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String replaced = text.replaceAll(
                "(?i)\\bSYSDATE\\s+YEAR\\s+TO\\s+"
                        + "(?:SECOND|MINUTE|HOUR|DAY|MONTH|FRACTION\\s*\\(\\s*[1-5]\\s*\\))",
                "SYSDATE");
        return replaced.replaceAll(
                "(?i)\\bCURRENT\\s+YEAR\\s+TO\\s+"
                        + "(?:SECOND|MINUTE|HOUR|DAY|MONTH|FRACTION\\s*\\(\\s*[1-5]\\s*\\))",
                "CURRENT_TIMESTAMP");
    }

    private static int scanQuotedText(String text, int start, char quote) {
        for (int i = start + 1; i < text.length(); i++) {
            if (text.charAt(i) == quote) {
                if (i + 1 < text.length() && text.charAt(i + 1) == quote) {
                    i++;
                } else {
                    return i + 1;
                }
            }
        }
        return text.length();
    }

    private static int skipSpacesForward(String text, int index) {
        int i = index;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int scanCastTypeEnd(String text, int start) {
        if (start >= text.length() || !Character.isLetter(text.charAt(start))) {
            return start;
        }
        int end = start + 1;
        while (end < text.length() && isCastWordPart(text.charAt(end))) {
            end++;
        }
        String firstWord = text.substring(start, end).toUpperCase(Locale.ROOT);
        while (end < text.length()) {
            int next = skipSpacesForward(text, end);
            int wordEnd = next;
            while (wordEnd < text.length() && Character.isLetter(text.charAt(wordEnd))) {
                wordEnd++;
            }
            if (wordEnd == next) {
                break;
            }
            String nextWord = text.substring(next, wordEnd).toUpperCase(Locale.ROOT);
            boolean allowed = switch (firstWord) {
                case "TIMESTAMP" -> Set.of("WITH", "WITHOUT", "TIME", "LOCAL", "ZONE").contains(nextWord);
                case "TIME" -> Set.of("WITH", "WITHOUT", "TIME", "ZONE").contains(nextWord);
                case "DATETIME", "INTERVAL" -> Set.of("YEAR", "MONTH", "DAY", "HOUR", "MINUTE",
                        "SECOND", "TO", "FRACTION").contains(nextWord);
                case "DOUBLE" -> "PRECISION".equals(nextWord);
                case "CHARACTER" -> "VARYING".equals(nextWord);
                case "LONG" -> "RAW".equals(nextWord);
                default -> false;
            };
            if (!allowed) {
                break;
            }
            end = wordEnd;
        }
        int afterWords = skipSpacesForward(text, end);
        if (afterWords < text.length() && text.charAt(afterWords) == '(') {
            int close = findMatchingCloseParen(text, afterWords);
            if (close > afterWords) {
                return close + 1;
            }
        }
        return end;
    }

    private static boolean isCastWordPart(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$' || ch == '#';
    }

    private static int findMatchingCloseParen(String text, int openIndex) {
        int depth = 0;
        for (int i = openIndex; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"') {
                i = scanQuotedText(text, i, c) - 1;
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static int findCastOperandStart(StringBuilder sb) {
        int i = sb.length() - 1;
        while (i >= 0 && Character.isWhitespace(sb.charAt(i))) {
            i--;
        }
        if (i < 0) {
            return -1;
        }
        char last = sb.charAt(i);
        if (last == ')' || last == ']') {
            char open = last == ')' ? '(' : '[';
            int depth = 0;
            char quote = 0;
            for (int j = i; j >= 0; j--) {
                char c = sb.charAt(j);
                if (quote != 0) {
                    if (c == quote) {
                        if (j > 0 && sb.charAt(j - 1) == quote) {
                            j--;
                        } else {
                            quote = 0;
                        }
                    }
                    continue;
                }
                if (c == '\'' || c == '"') {
                    quote = c;
                } else if (c == last) {
                    depth++;
                } else if (c == open && --depth == 0) {
                    int k = j - 1;
                    while (k >= 0 && Character.isWhitespace(sb.charAt(k))) {
                        k--;
                    }
                    if (k >= 0 && (isCastWordPart(sb.charAt(k)) || sb.charAt(k) == '"')) {
                        return findQualifiedIdentifierStart(sb, k);
                    }
                    return j;
                }
            }
            return -1;
        }
        if (last == '\'' || last == '"' || last == '`') {
            for (int j = i - 1; j >= 0; j--) {
                if (sb.charAt(j) == last) {
                    return j;
                }
            }
            return -1;
        }
        if (isCastWordPart(last)) {
            return findQualifiedIdentifierStart(sb, i);
        }
        return -1;
    }

    private static int findQualifiedIdentifierStart(StringBuilder sb, int end) {
        int i = end;
        while (i >= 0) {
            char c = sb.charAt(i);
            if (isCastWordPart(c)) {
                i--;
            } else if (c == '"') {
                int open = i - 1;
                while (open >= 0 && sb.charAt(open) != '"') {
                    open--;
                }
                i = open - 1;
            } else if (c == '.') {
                i--;
            } else {
                break;
            }
        }
        int start = i + 1;
        while (start < end && sb.charAt(start) == '.') {
            start++;
        }
        return start;
    }

    private static String oracleCastTypeName(String rawType) {
        String normalized = rawType.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
        String base = normalized;
        int paren = base.indexOf('(');
        if (paren >= 0) {
            base = base.substring(0, paren).trim();
        }
        Integer param = null;
        Integer scale = null;
        if (paren >= 0 && normalized.endsWith(")")) {
            String[] parts = normalized.substring(paren + 1, normalized.length() - 1).split(",");
            String first = parts[0].trim();
            if (first.matches("\\d+")) {
                param = Integer.parseInt(first);
            }
            if (parts.length > 1 && parts[1].trim().matches("\\d+")) {
                scale = Integer.parseInt(parts[1].trim());
            }
        }
        return switch (base) {
            case "LVARCHAR", "VARCHAR", "VARCHAR2" ->
                    "VARCHAR2(" + (param == null || param <= 0 ? 255 : Math.min(param, 4000)) + ")";
            case "NVARCHAR", "NVARCHAR2" ->
                    "NVARCHAR2(" + (param == null || param <= 0 ? 255 : Math.min(param, 4000)) + ")";
            case "CHAR", "CHARACTER" ->
                    "CHAR(" + (param == null || param <= 0 ? 1 : Math.min(param, 2000)) + ")";
            case "NCHAR" ->
                    "NCHAR(" + (param == null || param <= 0 ? 1 : Math.min(param, 1000)) + ")";
            case "INT", "INT2", "INT4", "INTEGER", "BIGINT", "INT8", "SERIAL", "SERIAL8", "BIGSERIAL" ->
                    "NUMBER(38,0)";
            case "SMALLINT" -> "NUMBER(5,0)";
            case "DECIMAL", "NUMERIC", "NUMBER", "MONEY" -> param != null
                    ? "NUMBER(" + Math.min(param, 38) + ","
                    + Math.min(scale == null ? 0 : scale, 127) + ")" : "NUMBER";
            case "FLOAT", "SMALLFLOAT", "DOUBLE PRECISION" -> "DOUBLE PRECISION";
            case "TEXT" -> "VARCHAR2(4000)";
            case "DATE" -> "DATE";
            case "DATETIME", "TIMESTAMP" -> "TIMESTAMP";
            case "BLOB", "BYTE" -> "BLOB";
            case "CLOB" -> "CLOB";
            default -> null;
        };
    }
}
