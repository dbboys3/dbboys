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
