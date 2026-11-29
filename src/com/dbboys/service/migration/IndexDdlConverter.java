package com.dbboys.service.migration;

import com.dbboys.model.Index;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 跨库迁移/粘贴时按目标数据库生成 CREATE INDEX。
 *
 * <p>统一处理唯一、聚集、标识符引用以及 MySQL、SQL Server、PostgreSQL、
 * Oracle、DB2、GBase/Informix、SQLite 的关键字差异。</p>
 */
public final class IndexDdlConverter {

    private static final String IDENTIFIER =
            "(?:\"(?:[^\"]|\"\")*\"|`(?:[^`]|``)*`|\\[[^\\]]*\\]|[A-Za-z0-9_$#]+)";
    private static final Pattern CREATE_INDEX = Pattern.compile(
            "(?is)\\bCREATE\\s+(UNIQUE\\s+)?(?:(CLUSTERED|NONCLUSTERED|CLUSTER)\\s+)?"
                    + "INDEX\\s+(?:CONCURRENTLY\\s+)?(?:IF\\s+NOT\\s+EXISTS\\s+)?"
                    + "(" + IDENTIFIER + "(?:\\s*\\.\\s*" + IDENTIFIER + ")?)\\s+ON\\s+"
                    + "(?:ONLY\\s+)?(" + IDENTIFIER + "(?:\\s*\\.\\s*" + IDENTIFIER + ")?)"
                    + "\\s*(?:USING\\s+[A-Za-z0-9_]+\\s*)?\\(");

    private IndexDdlConverter() {
    }

    /**
     * 从源端 CREATE INDEX 反解析并由目标方言重建。
     * 自动丢弃源 schema 和 PostgreSQL 的 {@code USING btree}。
     */
    public static String convertDdl(String sourceDdl, String fallbackIndexName,
                                    String fallbackTableName, String targetDbType) {
        ParsedIndex parsed = parseDdl(sourceDdl, fallbackIndexName, fallbackTableName);
        if (parsed == null) {
            return sourceDdl;
        }
        Index index = new Index(lastIdentifier(parsed.indexName()));
        index.setUnique(parsed.unique());
        index.setIndexCluster(parsed.clustered() ? "CLUSTERED" : "");
        return convert(index, lastIdentifier(parsed.indexName()),
                lastIdentifier(parsed.tableName()), parsed.columns(), targetDbType);
    }

    public static boolean isPrimary(Index index) {
        if (index == null) {
            return false;
        }
        String name = index.getName();
        String type = index.getIdxtype();
        return "PRIMARY".equalsIgnoreCase(name)
                || "P".equalsIgnoreCase(type)
                || "PRIMARY".equalsIgnoreCase(type);
    }

    public static String convert(Index index, String indexName, String tableName,
                                 String columns, String targetDbType) {
        return convert(index, indexName, tableName, columns, targetDbType,
                isOracleFamily(targetDbType));
    }

    public static String convert(Index index, String indexName, String tableName,
                                 String columns, String targetDbType,
                                 boolean quoteOracleIdentifiers) {
        if (indexName == null || indexName.isBlank()
                || tableName == null || tableName.isBlank()
                || columns == null || columns.isBlank()) {
            throw new IllegalArgumentException("index name, table and columns are required");
        }
        String target = targetDbType == null ? "" : targetDbType.trim().toUpperCase(Locale.ROOT);
        String targetColumns = convertColumnIdentifiers(
                columns, targetDbType, quoteOracleIdentifiers);
        boolean unique = index != null && (index.isUnique() || isUniqueType(index.getIdxtype()));
        boolean clustered = index != null && isClustered(index);

        if (is(target, "MYSQL")) {
            return "CREATE " + (unique ? "UNIQUE " : "") + "INDEX "
                    + quoteMysql(indexName) + " ON " + quoteMysql(tableName)
                    + " (" + targetColumns + ") USING BTREE;";
        }
        if (isPostgresFamily(target)) {
            return "CREATE " + (unique ? "UNIQUE " : "") + "INDEX "
                    + quoteLowerDouble(indexName) + " ON " + quoteLowerDouble(tableName)
                    + " (" + targetColumns + ");";
        }
        if (is(target, "SQLSERVER")) {
            return "CREATE " + (unique ? "UNIQUE " : "")
                    + (clustered ? "CLUSTERED " : "") + "INDEX "
                    + quoteSqlServer(indexName) + " ON " + quoteSqlServer(tableName)
                    + " (" + targetColumns + ");";
        }
        if (isOracleFamily(target)) {
            return "CREATE " + (unique ? "UNIQUE " : "") + "INDEX "
                    + (quoteOracleIdentifiers
                    ? quoteUpperDouble(indexName) : unquotedUpper(indexName))
                    + " ON " + (quoteOracleIdentifiers
                    ? quoteUpperDouble(tableName) : unquotedUpper(tableName))
                    + " (" + targetColumns + ");";
        }
        if (is(target, "DB2")) {
            return "CREATE " + (unique ? "UNIQUE " : "") + "INDEX "
                    + quoteUpperDouble(indexName) + " ON " + quoteUpperDouble(tableName)
                    + " (" + targetColumns + ");";
        }
        if (isInformixFamily(target)) {
            return "CREATE " + (unique ? "UNIQUE " : clustered ? "CLUSTER " : "")
                    + "INDEX " + unquotedUpper(indexName) + " ON " + unquotedUpper(tableName)
                    + " (" + targetColumns + ");";
        }
        if (is(target, "SQLITE")) {
            return "CREATE " + (unique ? "UNIQUE " : "") + "INDEX IF NOT EXISTS "
                    + quoteDouble(indexName) + " ON " + quoteDouble(tableName)
                    + " (" + targetColumns + ");";
        }
        return "CREATE " + (unique ? "UNIQUE " : "") + "INDEX " + indexName
                + " ON " + tableName + " (" + targetColumns + ");";
    }

    /**
     * 转换列清单中的标识符引用符，同时保留函数、排序、表达式和单引号字面量。
     * 例如 GBase MySQL 模式的 {@code `tabname`} → Oracle 模式的 {@code "TABNAME"}。
     */
    private static String convertColumnIdentifiers(String columns, String targetDbType) {
        return convertColumnIdentifiers(columns, targetDbType, isOracleFamily(targetDbType));
    }

    private static String convertColumnIdentifiers(String columns, String targetDbType,
                                                   boolean quoteOracleIdentifiers) {
        String target = targetDbType == null ? ""
                : targetDbType.trim().toUpperCase(Locale.ROOT);
        boolean quoteOracleWords = isOracleFamily(target);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < columns.length();) {
            char ch = columns.charAt(i);
            if (ch == '\'') {
                QuotedToken literal = readQuotedToken(columns, i, '\'');
                if (literal != null) {
                    result.append(columns, i, literal.nextIndex());
                    i = literal.nextIndex();
                    continue;
                }
            } else if (ch == '`' || ch == '"') {
                QuotedToken identifier = readQuotedToken(columns, i, ch);
                if (identifier != null) {
                    result.append(quoteColumnIdentifier(
                            identifier.value(), targetDbType, quoteOracleIdentifiers));
                    i = identifier.nextIndex();
                    continue;
                }
            } else if (ch == '[') {
                QuotedToken identifier = readQuotedToken(columns, i, ']');
                if (identifier != null) {
                    result.append(quoteColumnIdentifier(
                            identifier.value(), targetDbType, quoteOracleIdentifiers));
                    i = identifier.nextIndex();
                    continue;
                }
            } else if (quoteOracleWords && isIdentifierStart(ch)) {
                int end = i + 1;
                while (end < columns.length() && isIdentifierPart(columns.charAt(end))) {
                    end++;
                }
                String word = columns.substring(i, end);
                if (isIndexExpressionKeyword(word)) {
                    result.append(word);
                } else {
                    result.append(quoteOracleIdentifiers
                            ? quoteUpperDouble(word) : unquotedUpper(word));
                }
                i = end;
                continue;
            }
            result.append(ch);
            i++;
        }
        return result.toString();
    }

    private static boolean isIdentifierStart(char ch) {
        return Character.isLetter(ch) || ch == '_';
    }

    private static boolean isIdentifierPart(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$' || ch == '#';
    }

    private static boolean isIndexExpressionKeyword(String word) {
        return switch (word.toUpperCase(Locale.ROOT)) {
            case "ASC", "DESC", "NULLS", "FIRST", "LAST" -> true;
            default -> false;
        };
    }

    private static QuotedToken readQuotedToken(String text, int start, char close) {
        char open = text.charAt(start);
        StringBuilder value = new StringBuilder();
        for (int i = start + 1; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == close) {
                if (i + 1 < text.length() && text.charAt(i + 1) == close) {
                    value.append(close);
                    i++;
                    continue;
                }
                return new QuotedToken(value.toString(), i + 1);
            }
            if (open != '[' || ch != ']') {
                value.append(ch);
            }
        }
        return null;
    }

    private static String quoteColumnIdentifier(String identifier, String targetDbType,
                                                boolean quoteOracleIdentifiers) {
        String target = targetDbType == null ? "" : targetDbType.trim().toUpperCase(Locale.ROOT);
        if (is(target, "MYSQL")) {
            return quoteMysql(identifier);
        }
        if (isPostgresFamily(target)) {
            return quoteLowerDouble(identifier);
        }
        if (isOracleFamily(target)) {
            return quoteOracleIdentifiers
                    ? quoteUpperDouble(identifier) : unquotedUpper(identifier);
        }
        if (is(target, "DB2")) {
            return quoteUpperDouble(identifier);
        }
        if (is(target, "SQLSERVER")) {
            return quoteSqlServer(identifier);
        }
        if (isInformixFamily(target)) {
            return unquotedUpper(identifier);
        }
        return quoteDouble(identifier);
    }

    private static boolean isUniqueType(String type) {
        if (type == null) {
            return false;
        }
        String upper = type.trim().toUpperCase(Locale.ROOT);
        return upper.equals("U")
                || (upper.contains("UNIQUE") && !upper.contains("NONUNIQUE"));
    }

    private static ParsedIndex parseDdl(String ddl, String fallbackIndexName,
                                        String fallbackTableName) {
        if (ddl == null || ddl.isBlank()) {
            return null;
        }
        Matcher matcher = CREATE_INDEX.matcher(ddl);
        if (!matcher.find()) {
            return null;
        }
        int openParen = matcher.end() - 1;
        int closeParen = matchingParen(ddl, openParen);
        if (closeParen < 0) {
            return null;
        }
        String sourceIndexName = matcher.group(3);
        String sourceTableName = matcher.group(4);
        String indexName = fallbackIndexName == null || fallbackIndexName.isBlank()
                ? sourceIndexName : fallbackIndexName;
        String tableName = fallbackTableName == null || fallbackTableName.isBlank()
                ? sourceTableName : fallbackTableName;
        return new ParsedIndex(indexName, tableName,
                ddl.substring(openParen + 1, closeParen).trim(),
                matcher.group(1) != null,
                matcher.group(2) != null
                        && !"NONCLUSTERED".equalsIgnoreCase(matcher.group(2)));
    }

    private static int matchingParen(String text, int open) {
        int depth = 0;
        char quote = 0;
        for (int i = open; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    if (i + 1 < text.length() && text.charAt(i + 1) == quote) {
                        i++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }
            if (ch == '\'' || ch == '"' || ch == '`') {
                quote = ch;
            } else if (ch == '(') {
                depth++;
            } else if (ch == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static String lastIdentifier(String identifier) {
        String[] parts = normalizedParts(identifier);
        return parts.length == 0 ? "" : parts[parts.length - 1];
    }

    private static boolean isClustered(Index index) {
        String cluster = index.getIndexCluster();
        if (cluster != null) {
            String value = cluster.trim().toUpperCase(Locale.ROOT);
            if (value.equals("C") || value.equals("Y") || value.equals("CLUSTER")
                    || value.equals("CLUSTERED") || value.contains("CLUSTERED")) {
                return !value.contains("NONCLUSTERED");
            }
        }
        String type = index.getIdxtype();
        return type != null
                && type.toUpperCase(Locale.ROOT).contains("CLUSTERED")
                && !type.toUpperCase(Locale.ROOT).contains("NONCLUSTERED");
    }

    private static String quoteMysql(String identifier) {
        return quoteParts(identifier, '`', '`', true);
    }

    private static String quoteLowerDouble(String identifier) {
        return quoteParts(identifier, '"', '"', true);
    }

    private static String quoteUpperDouble(String identifier) {
        String[] parts = normalizedParts(identifier);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                result.append('.');
            }
            result.append('"').append(parts[i].toUpperCase(Locale.ROOT).replace("\"", "\"\""))
                    .append('"');
        }
        return result.toString();
    }

    private static String quoteSqlServer(String identifier) {
        return quoteParts(identifier, '[', ']', false);
    }

    private static String quoteDouble(String identifier) {
        return quoteParts(identifier, '"', '"', false);
    }

    private static String quoteParts(String identifier, char open, char close, boolean lowerCase) {
        String[] parts = normalizedParts(identifier);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                result.append('.');
            }
            String part = lowerCase ? parts[i].toLowerCase(Locale.ROOT) : parts[i];
            if (open == '[') {
                part = part.replace("]", "]]");
            } else {
                part = part.replace(String.valueOf(close), String.valueOf(close) + close);
            }
            result.append(open).append(part).append(close);
        }
        return result.toString();
    }

    private static String unquotedUpper(String identifier) {
        return String.join(".", normalizedParts(identifier)).toUpperCase(Locale.ROOT);
    }

    private static String[] normalizedParts(String identifier) {
        String value = identifier == null ? "" : identifier.trim();
        String[] parts = value.split("\\.", -1);
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i].trim();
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
        return parts;
    }

    private static boolean is(String target, String expected) {
        return target != null && target.equalsIgnoreCase(expected);
    }

    private static boolean isOracleFamily(String target) {
        return is(target, "ORACLE") || is(target, "DAMENG");
    }

    private static boolean isPostgresFamily(String target) {
        return is(target, "POSTGRESQL") || is(target, "KINGBASE")
                || is(target, "GBASE 8C") || is(target, "OPENGAUSS");
    }

    private static boolean isInformixFamily(String target) {
        return is(target, "GBASE 8S") || is(target, "INFORMIX");
    }

    private record ParsedIndex(String indexName, String tableName, String columns,
                               boolean unique, boolean clustered) {
    }

    private record QuotedToken(String value, int nextIndex) {
    }
}
