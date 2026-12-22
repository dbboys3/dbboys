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
     * 替换/剥离 DDL 中的限定词（大小写不敏感，保留原引号风格，替换时大小写跟随源文本）。
     * {@code replacement} 为 null 时剥离 {@code qualifier.} 前缀。
     */
    public static String rewriteQualifier(String ddl, String qualifier, String replacement) {
        if (ddl == null || qualifier == null || qualifier.isBlank()) {
            return ddl;
        }
        Pattern pattern = Pattern.compile(
                "(?i)(?<![\\w$#\"'`\\[])([\"'`\\[]?)("
                        + Pattern.quote(qualifier.trim())
                        + ")([\"'`\\]]?)\\.");
        Matcher matcher = pattern.matcher(ddl);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String text = replacement == null
                    ? ""
                    : matcher.group(1) + adjustCase(matcher.group(2), replacement)
                    + matcher.group(3) + ".";
            matcher.appendReplacement(result, Matcher.quoteReplacement(text));
        }
        matcher.appendTail(result);
        return result.toString();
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
}
