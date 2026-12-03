package com.dbboys.service.migration;

import com.dbboys.service.ddl.DdlTextSupport;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 跨数据库迁移/粘贴时转换视图与同义词 DDL。
 *
 * <p>视图保留 SELECT 主体，按目标方言重建 CREATE 头，并转换标识符引号、
 * {@code DUAL}、常见空值函数和日期函数；同义词保留目标对象，按目标语法
 * 重建 {@code CREATE SYNONYM}。转换不预判目标平台是否声明支持同义词，
 * 统一生成 DDL 后交给目标数据库执行。</p>
 */
public final class ViewSynonymDdlConverter {

    private static final String IDENTIFIER =
            "(?:\"(?:[^\"]|\"\")*\"|`(?:[^`]|``)*`|\\[[^\\]]*\\]|[A-Za-z0-9_$#]+)";
    private static final String QUALIFIED_IDENTIFIER =
            IDENTIFIER + "(?:\\s*\\.\\s*" + IDENTIFIER + ")*";
    private static final Pattern VIEW_HEADER = Pattern.compile(
            "(?is)\\bCREATE\\s+(?!MATERIALIZED\\b)(?:(?!\\bVIEW\\b).)*?\\bVIEW\\s+"
                    + "(?:IF\\s+NOT\\s+EXISTS\\s+)?"
                    + "(" + QUALIFIED_IDENTIFIER + ")"
                    + "(\\s*\\([^)]*\\))?"
                    + "(?:\\s+WITH\\s*\\([^)]*\\))?"
                    + "(?:\\s+WITH\\s+(?:SCHEMABINDING|VIEW_METADATA|ENCRYPTION)"
                    + "(?:\\s*,\\s*(?:SCHEMABINDING|VIEW_METADATA|ENCRYPTION))*)?"
                    + "\\s+AS\\s+");
    private static final Pattern SYNONYM_HEADER = Pattern.compile(
            "(?is)\\bCREATE\\b(?<PREFIX>.*?)\\bSYNONYM\\s+"
                    + "(?:IF\\s+NOT\\s+EXISTS\\s+)?"
                    + "(" + QUALIFIED_IDENTIFIER + ")\\s+FOR\\s+(.+)$");
    private static final Pattern SQLSERVER_SET_OPTION = Pattern.compile(
            "(?im)^\\s*SET\\s+(?:ANSI_NULLS|QUOTED_IDENTIFIER|ANSI_PADDING|ANSI_WARNINGS|"
                    + "CONCAT_NULL_YIELDS_NULL|NUMERIC_ROUNDABORT)\\s+(?:ON|OFF)\\s*;?\\s*$");
    private static final Pattern GO_LINE = Pattern.compile("(?im)^\\s*GO(?:\\s+\\d+)?\\s*$");
    private static final Pattern DUAL_FROM = Pattern.compile(
            "(?i)\\bFROM\\s+(?:(?:\"DUAL\"|`DUAL`|\\[DUAL\\]|DUAL)"
                    + "\\s*\\.\\s*)?(?:\"DUAL\"|`DUAL`|\\[DUAL\\]|DUAL)\\b");
    private static final Pattern VIEW_CHECK_OPTION = Pattern.compile(
            "(?i)\\bWITH\\s+(?:CASCADED|LOCAL)\\s+CHECK\\s+OPTION\\b");
    private static final Pattern WITH_READ_ONLY = Pattern.compile(
            "(?i)\\bWITH\\s+READ\\s+ONLY\\b");

    private ViewSynonymDdlConverter() {
    }

    /**
     * 将源视图 DDL 转为目标方言。
     *
     * @param sourceDdl           源端 CREATE VIEW 文本
     * @param fallbackName        选中的视图裸名
     * @param sourceSemanticType  源端有效语义类型（例如 GBase 8s 的 Oracle SQLMODE 传 ORACLE）
     * @param targetSemanticType  目标端有效语义类型
     * @param targetSchema        目标模式；无模式目标的库名/模式名由调用方决定，可传 null
     * @param quoteOracleNames    Oracle 目标是否使用双引号标识符
     */
    public static String convertView(String sourceDdl,
                                     String fallbackName,
                                     String sourceSemanticType,
                                     String targetSemanticType,
                                     String targetSchema,
                                     boolean quoteOracleNames) {
        if (sourceDdl == null || sourceDdl.isBlank()) {
            return sourceDdl;
        }
        String cleaned = cleanBatch(sourceDdl);
        Matcher header = VIEW_HEADER.matcher(cleaned);
        String parsedName = null;
        String columnList = "";
        String body;
        if (header.find()) {
            parsedName = header.group(1);
            columnList = header.group(2) == null ? "" : header.group(2).trim();
            body = cleaned.substring(header.end());
        } else {
            body = selectBodyOnly(cleaned);
            if (body == null) {
                return sourceDdl;
            }
        }

        String objectName = safeObjectName(fallbackName, parsedName);
        if (objectName.isBlank()) {
            return sourceDdl;
        }
        String targetName = targetObjectName(
                targetSchema, objectName, targetSemanticType, quoteOracleNames, false);
        String targetColumns = columnList.isBlank()
                ? "" : " (" + convertQuotedIdentifiers(
                        stripOuterParentheses(columnList), sourceSemanticType,
                        targetSemanticType, quoteOracleNames) + ")";
        String convertedBody = convertViewBody(
                stripTerminators(body), sourceSemanticType, targetSemanticType);

        String createPrefix = viewCreatePrefix(targetSemanticType);
        return createPrefix + targetName + targetColumns + " AS\n"
                + convertedBody + ";";
    }

    /**
     * 将源同义词 DDL 转为目标方言。
     */
    public static String convertSynonym(String sourceDdl,
                                        String fallbackName,
                                        String sourceSemanticType,
                                        String targetDbType,
                                        String targetSemanticType,
                                        String targetSchema,
                                        boolean quoteOracleNames) {
        if (sourceDdl == null || sourceDdl.isBlank()) {
            return sourceDdl;
        }
        String cleaned = cleanBatch(sourceDdl);
        Matcher matcher = SYNONYM_HEADER.matcher(cleaned);
        if (!matcher.find()) {
            return sourceDdl;
        }

        String prefix = matcher.group("PREFIX");
        String sourceScope = prefix != null
                && prefix.toUpperCase(Locale.ROOT).matches("(?s).*\\bPUBLIC\\b.*")
                ? "PUBLIC"
                : prefix != null
                && prefix.toUpperCase(Locale.ROOT).matches("(?s).*\\bPRIVATE\\b.*")
                ? "PRIVATE" : "";
        String parsedName = matcher.group(2);
        String target = stripTerminators(matcher.group(3));
        String objectName = safeObjectName(fallbackName, parsedName);
        if (objectName.isBlank() || target.isBlank()) {
            return sourceDdl;
        }

        String targetProduct = normalizedType(targetDbType);
        if (targetProduct.isBlank()) {
            targetProduct = normalizedType(targetSemanticType);
        }
        boolean publicSynonym = "PUBLIC".equals(sourceScope)
                && (isOracleFamily(targetProduct)
                || isOracleFamily(targetSemanticType));
        String targetName = targetObjectName(
                targetSchema, objectName, targetProduct, quoteOracleNames, publicSynonym);
        String convertedTarget = convertQuotedIdentifiers(
                target, sourceSemanticType, targetProduct, quoteOracleNames);

        StringBuilder ddl = new StringBuilder("CREATE ");
        if (isOracleFamily(targetProduct) || isOracleFamily(targetSemanticType)) {
            ddl.append("OR REPLACE ");
            if (publicSynonym) {
                ddl.append("PUBLIC ");
            }
        } else if (isInformixFamily(targetProduct)
                && "PRIVATE".equals(sourceScope)) {
            ddl.append("PRIVATE ");
        }
        ddl.append("SYNONYM ").append(targetName)
                .append(" FOR ").append(convertedTarget).append(';');
        return ddl.toString();
    }

    private static String viewCreatePrefix(String targetType) {
        String target = normalizedType(targetType);
        if (is(target, "MYSQL")) {
            return "CREATE OR REPLACE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW ";
        }
        if (is(target, "SQLSERVER")) {
            return "CREATE OR ALTER VIEW ";
        }
        if (isInformixFamily(target) || is(target, "SQLITE")) {
            return "CREATE VIEW ";
        }
        return "CREATE OR REPLACE VIEW ";
    }

    private static String convertViewBody(String sourceBody,
                                          String sourceType,
                                          String targetType) {
        String body = sourceBody;
        if (!isOracleFamily(targetType)) {
            body = DUAL_FROM.matcher(body).replaceAll("");
            body = WITH_READ_ONLY.matcher(body).replaceAll("");
        }
        if (!isPostgresFamily(targetType) && !is(targetType, "MYSQL")) {
            body = VIEW_CHECK_OPTION.matcher(body).replaceAll("WITH CHECK OPTION");
        }
        body = rewriteTokensAndIdentifiers(body, sourceType, targetType);
        return body.strip();
    }

    private static String rewriteTokensAndIdentifiers(String text,
                                                      String sourceType,
                                                      String targetType) {
        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length();) {
            char ch = text.charAt(i);
            if (ch == '\'') {
                int end = scanQuoted(text, i, '\'', is(sourceType, "MYSQL"));
                result.append(text, i, end);
                i = end;
                continue;
            }
            if (ch == '$') {
                DollarToken token = readDollarQuoted(text, i);
                if (token != null) {
                    if (isPostgresFamily(sourceType) && !isPostgresFamily(targetType)) {
                        result.append('\'')
                                .append(token.content().replace("'", "''"))
                                .append('\'');
                    } else {
                        result.append(text, i, token.nextIndex());
                    }
                    i = token.nextIndex();
                    continue;
                }
            }
            if (ch == '-' && i + 1 < text.length() && text.charAt(i + 1) == '-') {
                int end = text.indexOf('\n', i + 2);
                end = end < 0 ? text.length() : end + 1;
                result.append(text, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                end = end < 0 ? text.length() : end + 2;
                result.append(text, i, end);
                i = end;
                continue;
            }
            if (ch == '"' && is(sourceType, "MYSQL") && !is(targetType, "MYSQL")) {
                QuotedToken token = readQuotedIdentifier(text, i);
                if (token != null) {
                    result.append('\'')
                            .append(token.value().replace("'", "''"))
                            .append('\'');
                    i = token.nextIndex();
                    continue;
                }
            }
            if (ch == '`' || ch == '"' || ch == '[') {
                QuotedToken token = readQuotedIdentifier(text, i);
                if (token != null) {
                    result.append(quoteIdentifier(
                            token.value(), targetType, isOracleFamily(targetType)));
                    i = token.nextIndex();
                    continue;
                }
            }
            if (isIdentifierStart(ch)) {
                int end = i + 1;
                while (end < text.length() && isIdentifierPart(text.charAt(end))) {
                    end++;
                }
                String word = text.substring(i, end);
                String mapped = mapWord(word, sourceType, targetType,
                        isFunctionCall(text, end));
                result.append(mapped);
                i = end;
                continue;
            }
            result.append(ch);
            i++;
        }
        return result.toString();
    }

    private static String mapWord(String word, String sourceType,
                                  String targetType, boolean functionCall) {
        String upper = word.toUpperCase(Locale.ROOT);
        if (functionCall && ("NVL".equals(upper)
                || "IFNULL".equals(upper)
                || "ISNULL".equals(upper))) {
            return "COALESCE";
        }
        if (functionCall && is(targetType, "SQLSERVER") && "LENGTH".equals(upper)) {
            return "LEN";
        }
        if ("SYSDATE".equals(upper) && isOracleFamily(sourceType)
                && !isOracleFamily(targetType)) {
            return dateExpression(targetType, false);
        }
        if ("SYSTIMESTAMP".equals(upper) && isOracleFamily(sourceType)
                && !isOracleFamily(targetType)) {
            return dateExpression(targetType, true);
        }
        if (functionCall && "GETDATE".equals(upper)
                && is(sourceType, "SQLSERVER") && !is(targetType, "SQLSERVER")) {
            return dateExpression(targetType, true);
        }
        if (functionCall && "NOW".equals(upper)
                && is(sourceType, "MYSQL") && !is(targetType, "MYSQL")) {
            return dateExpression(targetType, true);
        }
        if ("MINUS".equals(upper) && isOracleFamily(sourceType)
                && !isOracleFamily(targetType)) {
            return "EXCEPT";
        }
        return word;
    }

    private static String dateExpression(String targetType, boolean timestamp) {
        String target = normalizedType(targetType);
        if (is(target, "SQLSERVER")) {
            return timestamp ? "SYSDATETIME()" : "GETDATE()";
        }
        if (is(target, "DB2")) {
            return "CURRENT TIMESTAMP";
        }
        if (isInformixFamily(target)) {
            return "CURRENT";
        }
        return "CURRENT_TIMESTAMP";
    }

    private static boolean isFunctionCall(String text, int end) {
        int i = end;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i < text.length() && text.charAt(i) == '(';
    }

    private static String convertQuotedIdentifiers(String text,
                                                   String sourceType,
                                                   String targetType,
                                                   boolean quoteOracleNames) {
        if (text == null || text.isBlank()) {
            return text;
        }
        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length();) {
            char ch = text.charAt(i);
            if (ch == '\'') {
                int end = scanQuoted(text, i, '\'', is(sourceType, "MYSQL"));
                result.append(text, i, end);
                i = end;
                continue;
            }
            if (ch == '$') {
                DollarToken token = readDollarQuoted(text, i);
                if (token != null) {
                    if (isPostgresFamily(sourceType) && !isPostgresFamily(targetType)) {
                        result.append('\'')
                                .append(token.content().replace("'", "''"))
                                .append('\'');
                    } else {
                        result.append(text, i, token.nextIndex());
                    }
                    i = token.nextIndex();
                    continue;
                }
            }
            if (ch == '-' && i + 1 < text.length() && text.charAt(i + 1) == '-') {
                int end = text.indexOf('\n', i + 2);
                end = end < 0 ? text.length() : end + 1;
                result.append(text, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                end = end < 0 ? text.length() : end + 2;
                result.append(text, i, end);
                i = end;
                continue;
            }
            if (ch == '`' || ch == '"' || ch == '[') {
                QuotedToken token = readQuotedIdentifier(text, i);
                if (token != null) {
                    result.append(quoteIdentifier(token.value(), targetType, quoteOracleNames));
                    i = token.nextIndex();
                    continue;
                }
            }
            result.append(ch);
            i++;
        }
        return result.toString();
    }

    private static String targetObjectName(String targetSchema,
                                           String objectName,
                                           String targetType,
                                           boolean quoteOracleNames,
                                           boolean unqualified) {
        String bare = lastIdentifier(objectName);
        if (unqualified || isInformixFamily(targetType)) {
            return quoteIdentifier(bare, targetType, quoteOracleNames);
        }
        String schema = targetSchema == null ? "" : targetSchema.trim();
        if (schema.isBlank() || "N/A".equalsIgnoreCase(schema)) {
            return quoteIdentifier(bare, targetType, quoteOracleNames);
        }
        return quoteIdentifier(DdlTextSupport.unquoteIdentifier(schema), targetType, quoteOracleNames)
                + "." + quoteIdentifier(bare, targetType, quoteOracleNames);
    }

    private static String quoteIdentifier(String identifier,
                                          String targetType,
                                          boolean quoteOracleNames) {
        String value = DdlTextSupport.unquoteIdentifier(identifier);
        String target = normalizedType(targetType);
        if (is(target, "MYSQL")) {
            return "`" + value.replace("`", "``") + "`";
        }
        if (is(target, "SQLSERVER")) {
            return "[" + value.replace("]", "]]") + "]";
        }
        if (isOracleFamily(target)) {
            return quoteOracleNames
                    ? "\"" + value.toUpperCase(Locale.ROOT).replace("\"", "\"\"") + "\""
                    : value.toUpperCase(Locale.ROOT);
        }
        if (isInformixFamily(target)) {
            return value.toUpperCase(Locale.ROOT);
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static QuotedToken readQuotedIdentifier(String text, int start) {
        char open = text.charAt(start);
        char close = open == '[' ? ']' : open;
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
            value.append(ch);
        }
        return null;
    }

    private static int scanQuoted(String text, int start, char quote,
                                  boolean backslashEscapes) {
        for (int i = start + 1; i < text.length(); i++) {
            if (backslashEscapes && text.charAt(i) == '\\'
                    && i + 1 < text.length()) {
                i++;
                continue;
            }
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

    private static DollarToken readDollarQuoted(String text, int start) {
        int tagEnd = start + 1;
        while (tagEnd < text.length()) {
            char ch = text.charAt(tagEnd);
            if (ch == '$') {
                break;
            }
            if (!Character.isLetterOrDigit(ch) && ch != '_') {
                return null;
            }
            tagEnd++;
        }
        if (tagEnd >= text.length() || text.charAt(tagEnd) != '$') {
            return null;
        }
        String delimiter = text.substring(start, tagEnd + 1);
        int close = text.indexOf(delimiter, tagEnd + 1);
        int next = close < 0 ? text.length() : close + delimiter.length();
        int contentEnd = close < 0 ? text.length() : close;
        return new DollarToken(text.substring(tagEnd + 1, contentEnd), next);
    }

    private static String cleanBatch(String ddl) {
        String cleaned = SqlModeDdlSupport.removeSetEnvironmentSqlMode(ddl);
        cleaned = SQLSERVER_SET_OPTION.matcher(cleaned).replaceAll("");
        cleaned = GO_LINE.matcher(cleaned).replaceAll("");
        return cleaned.strip();
    }

    private static String selectBodyOnly(String ddl) {
        String upper = ddl.stripLeading().toUpperCase(Locale.ROOT);
        if (upper.startsWith("SELECT") || upper.startsWith("WITH")) {
            return ddl;
        }
        return null;
    }

    private static String stripTerminators(String text) {
        String value = text == null ? "" : text.strip();
        while (true) {
            if (value.endsWith(";")) {
                value = value.substring(0, value.length() - 1).stripTrailing();
                continue;
            }
            if (value.endsWith("/")) {
                value = value.substring(0, value.length() - 1).stripTrailing();
                continue;
            }
            return value;
        }
    }

    private static String stripOuterParentheses(String text) {
        String value = text == null ? "" : text.trim();
        if (value.length() >= 2 && value.charAt(0) == '('
                && value.charAt(value.length() - 1) == ')') {
            return value.substring(1, value.length() - 1).trim();
        }
        return value;
    }

    private static String safeObjectName(String fallbackName, String parsedName) {
        if (fallbackName != null && !fallbackName.isBlank()) {
            return fallbackName.trim();
        }
        return lastIdentifier(parsedName);
    }

    private static String lastIdentifier(String qualifiedName) {
        String value = qualifiedName == null ? "" : qualifiedName.trim();
        int split = -1;
        boolean quoted = false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '"' || ch == '`' || ch == '[') {
                quoted = true;
            } else if ((ch == '"' || ch == '`' || ch == ']') && quoted) {
                quoted = false;
            } else if (ch == '.' && !quoted) {
                split = i;
            }
        }
        String name = split >= 0 ? value.substring(split + 1) : value;
        return DdlTextSupport.unquoteIdentifier(name);
    }

    private static boolean isIdentifierStart(char ch) {
        return Character.isLetter(ch) || ch == '_';
    }

    private static boolean isIdentifierPart(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_'
                || ch == '$' || ch == '#';
    }

    private static String normalizedType(String type) {
        return type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean is(String actual, String expected) {
        return expected != null && expected.equalsIgnoreCase(actual);
    }

    private static boolean isOracleFamily(String type) {
        return is(type, "ORACLE") || is(type, "DAMENG");
    }

    private static boolean isPostgresFamily(String type) {
        return is(type, "POSTGRESQL") || is(type, "KINGBASE")
                || is(type, "GBASE 8C") || is(type, "OPENGAUSS");
    }

    private static boolean isInformixFamily(String type) {
        return is(type, "GBASE 8S") || is(type, "INFORMIX");
    }

    private record QuotedToken(String value, int nextIndex) {
    }

    private record DollarToken(String content, int nextIndex) {
    }
}
