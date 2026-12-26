package com.dbboys.service.migration;

import com.dbboys.service.ddl.DdlTextSupport;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
        return convertView(sourceDdl, fallbackName, sourceSemanticType, targetSemanticType,
                targetSchema, quoteOracleNames, null, null);
    }

    public static String convertView(String sourceDdl,
                                     String fallbackName,
                                     String sourceSemanticType,
                                     String targetSemanticType,
                                     String targetSchema,
                                     boolean quoteOracleNames,
                                     String sourceProductDbType,
                                     String targetProductDbType) {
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
        String sourceBody = stripTerminators(body);
        boolean gbaseSource = is(sourceProductDbType, "GBASE 8S")
                || is(sourceProductDbType, "INFORMIX")
                || sourceDdl.toUpperCase(Locale.ROOT).contains("SET ENVIRONMENT SQLMODE");
        boolean realOracleTarget = is(targetSemanticType, "ORACLE")
                && (targetProductDbType == null || targetProductDbType.isBlank()
                || is(targetProductDbType, "ORACLE"));
        if (gbaseSource && !isInformixFamily(targetSemanticType)) {
            sourceBody = sourceBody.replaceAll("(?i)(?:'[A-Za-z0-9_$]+'|\"[A-Za-z0-9_$]+\")\\s*\\.\\s*", "");
        }
        if (gbaseSource && realOracleTarget) {
            sourceBody = stripDerivedTableColumnLists(sourceBody);
            sourceBody = DdlTextSupport.rewriteInformixCasts(sourceBody, "ORACLE");
            sourceBody = rewriteInformixFunctionCalls(sourceBody);
            sourceBody = DdlTextSupport.normalizeOracleTemporalKeywords(sourceBody);
        }
        String convertedBody = convertViewBody(
                sourceBody, sourceSemanticType, targetSemanticType);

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
        if (!isPostgresFamily(targetType)) {
            body = DdlTextSupport.stripPostgresCasts(body);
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
        if (functionCall && ("IFNULL".equals(upper) || "ISNULL".equals(upper))) {
            return isOracleFamily(targetType) ? "NVL" : "COALESCE";
        }
        if (functionCall && "NVL".equals(upper) && !isOracleFamily(targetType)) {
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
        if (isInformixFamily(target) || is(target, "DB2")) {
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

    private static final Pattern DERIVED_ALIAS_CANDIDATE = Pattern.compile(
            "\\)\\s*(?:AS\\s+)?(\"(?:[^\"]|\"\")*\"|[A-Za-z_][A-Za-z0-9_$#]*)\\s*\\(",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern COLUMN_LIST_ITEMS = Pattern.compile(
            "\\s*(?:\"[^\"]*\"|`[^`]*`|\\[[^\\]]*\\]|[A-Za-z_][A-Za-z0-9_$#]*)"
                    + "(?:\\s*,\\s*(?:\"[^\"]*\"|`[^`]*`|\\[[^\\]]*\\]|[A-Za-z_][A-Za-z0-9_$#]*))*\\s*");
    private static final Pattern SELECT_KEYWORD = Pattern.compile("(?i)\\b(?:SELECT|WITH)\\b");
    private static final Set<String> DERIVED_ALIAS_RESERVED = Set.of(
            "AND", "OR", "ON", "WHERE", "WHEN", "THEN", "ELSE", "END", "LEFT", "RIGHT",
            "INNER", "OUTER", "CROSS", "FULL", "JOIN", "FROM", "GROUP", "ORDER", "BY",
            "HAVING", "UNION", "MINUS", "INTERSECT", "AS", "IN", "NOT", "EXISTS", "VALUES",
            "SELECT", "CASE", "FETCH", "LIMIT", "OFFSET", "CONNECT", "START", "QUALIFY");
    private static final Set<String> DERIVED_ALIAS_FOLLOWERS = Set.of(
            "ON", "WHERE", "LEFT", "RIGHT", "INNER", "OUTER", "CROSS", "FULL", "JOIN",
            "GROUP", "ORDER", "HAVING", "UNION", "MINUS", "INTERSECT", "CONNECT", "START",
            "QUALIFY");
    private static final Pattern INFORMIX_FUNC_CALL = Pattern.compile(
            "\\b(LEFT|RIGHT|EQUAL)\\s*\\(", Pattern.CASE_INSENSITIVE);

    /**
     * GBase / Informix emit {@code (subquery) alias(col1, col2)} where the outer
     * column list names the subquery columns positionally. Oracle does not allow
     * the alias column list, so push each name into the first SELECT branch as
     * {@code AS col} and keep only {@code alias}. Innermost lists go first.
     */
    static String stripDerivedTableColumnLists(String sql) {
        if (sql == null || sql.indexOf(')') < 0) {
            return sql;
        }
        String current = sql;
        for (int pass = 0; pass < 128; pass++) {
            String clean = codeOnlySql(current);
            List<AliasCandidate> all = new ArrayList<>();
            Matcher matcher = DERIVED_ALIAS_CANDIDATE.matcher(clean);
            while (matcher.find()) {
                AliasCandidate candidate = toAliasCandidate(current, clean, matcher);
                if (candidate != null) {
                    all.add(candidate);
                }
            }
            List<AliasCandidate> innermost = new ArrayList<>();
            for (AliasCandidate candidate : all) {
                boolean hasInner = false;
                for (AliasCandidate other : all) {
                    if (other != candidate
                            && other.openSubquery > candidate.openSubquery
                            && other.closeSubquery <= candidate.closeSubquery) {
                        hasInner = true;
                        break;
                    }
                }
                if (!hasInner) {
                    innermost.add(candidate);
                }
            }
            if (innermost.isEmpty()) {
                return current;
            }
            innermost.sort(java.util.Comparator.comparingInt(
                    (AliasCandidate c) -> c.openSubquery).reversed());
            StringBuilder next = new StringBuilder(current);
            for (AliasCandidate candidate : innermost) {
                String inner = current.substring(candidate.openSubquery + 1, candidate.closeSubquery);
                String innerRewritten = applyPositionalColumnAliases(inner, candidate.columnTokens);
                next.replace(candidate.openSubquery, candidate.replaceEnd,
                        "(" + innerRewritten + ") " + candidate.aliasToken + " ");
            }
            current = next.toString();
        }
        return current;
    }

    private record AliasCandidate(int openSubquery, int closeSubquery,
                                  int replaceEnd, String aliasToken,
                                  List<String> columnTokens) {
    }

    private static AliasCandidate toAliasCandidate(String sql, String clean, Matcher matcher) {
        String aliasToken = matcher.group(1);
        String bareAlias = unquoteAlias(aliasToken);
        if (DERIVED_ALIAS_RESERVED.contains(bareAlias.toUpperCase(Locale.ROOT))) {
            return null;
        }
        int closeSubquery = matcher.start();
        int openColumns = matcher.end() - 1;
        int closeColumns = matchingParen(clean, openColumns);
        if (closeColumns < 0
                || !COLUMN_LIST_ITEMS.matcher(clean.substring(openColumns + 1, closeColumns)).matches()) {
            return null;
        }
        int openSubquery = matchingOpenParen(clean, closeSubquery);
        if (openSubquery < 0 || !SELECT_KEYWORD.matcher(
                clean.substring(openSubquery + 1, closeSubquery)).find()) {
            return null;
        }
        int after = closeColumns + 1;
        while (after < clean.length() && Character.isWhitespace(clean.charAt(after))) {
            after++;
        }
        if (after < clean.length()) {
            char next = clean.charAt(after);
            if (next != ',' && next != ')' && next != ';') {
                int wordEnd = after;
                while (wordEnd < clean.length() && Character.isLetter(clean.charAt(wordEnd))) {
                    wordEnd++;
                }
                if (wordEnd == after || !DERIVED_ALIAS_FOLLOWERS.contains(
                        clean.substring(after, wordEnd).toUpperCase(Locale.ROOT))) {
                    return null;
                }
            }
        }
        List<String> columnTokens = new ArrayList<>();
        Matcher columns = Pattern.compile(
                "\"(?:[^\"]|\"\")*\"|`[^`]*`|\\[[^\\]]*\\]|[A-Za-z_][A-Za-z0-9_$#]*")
                .matcher(sql.substring(openColumns + 1, closeColumns));
        while (columns.find()) {
            columnTokens.add(columns.group());
        }
        if (columnTokens.isEmpty()) {
            return null;
        }
        return new AliasCandidate(openSubquery, closeSubquery, after, aliasToken, columnTokens);
    }

    private static String applyPositionalColumnAliases(String inner, List<String> columnTokens) {
        String clean = codeOnlySql(inner);
        int p = 0;
        while (p < clean.length() && Character.isWhitespace(clean.charAt(p))) {
            p++;
        }
        if (!startsWithKeyword(clean, p, "SELECT")) {
            return inner;
        }
        int itemsStart = p + "SELECT".length();
        itemsStart = skipWhitespace(clean, itemsStart);
        for (String modifier : List.of("DISTINCT", "ALL")) {
            if (startsWithKeyword(clean, itemsStart, modifier)) {
                itemsStart = skipWhitespace(clean, itemsStart + modifier.length());
                break;
            }
        }
        int depth = 0;
        int listEnd = inner.length();
        List<Integer> commas = new ArrayList<>();
        for (int i = itemsStart; i < clean.length(); i++) {
            char c = clean.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth < 0) {
                    return inner;
                }
            } else if (c == ',' && depth == 0) {
                commas.add(i);
            } else if (depth == 0 && Character.isLetter(c)
                    && (i == itemsStart || !isWordPart(clean.charAt(i - 1)))) {
                int wEnd = i + 1;
                while (wEnd < clean.length() && isWordPart(clean.charAt(wEnd))) {
                    wEnd++;
                }
                String word = clean.substring(i, wEnd).toUpperCase(Locale.ROOT);
                if (word.equals("FROM") || word.equals("UNION")
                        || word.equals("MINUS") || word.equals("INTERSECT")) {
                    listEnd = i;
                    break;
                }
                i = wEnd - 1;
            }
        }
        List<String> selectItems = new ArrayList<>();
        int itemStart = itemsStart;
        for (int comma : commas) {
            selectItems.add(inner.substring(itemStart, comma).trim());
            itemStart = comma + 1;
        }
        selectItems.add(inner.substring(itemStart, listEnd).trim());
        if (selectItems.size() != columnTokens.size()
                || selectItems.stream().anyMatch(String::isEmpty)) {
            return inner;
        }
        List<String> aliased = new ArrayList<>(selectItems.size());
        for (int i = 0; i < selectItems.size(); i++) {
            aliased.add(withSelectItemAlias(selectItems.get(i), columnTokens.get(i)));
        }
        String tail = inner.substring(listEnd).stripLeading();
        return inner.substring(0, itemsStart) + String.join(", ", aliased)
                + (tail.isEmpty() ? "" : " " + tail);
    }

    private static String withSelectItemAlias(String item, String aliasToken) {
        Matcher existing = Pattern.compile(
                "(?is)^(.+)\\s+AS\\s+(?:\"(?:[^\"]|\"\")*\"|[A-Za-z_][A-Za-z0-9_$#]*)\\s*$")
                .matcher(item);
        String expr = existing.matches() ? existing.group(1).trim() : item;
        return expr + " AS " + aliasToken;
    }

    private static boolean startsWithKeyword(String text, int index, String keyword) {
        if (index < 0 || index + keyword.length() > text.length()
                || !text.regionMatches(true, index, keyword, 0, keyword.length())) {
            return false;
        }
        int after = index + keyword.length();
        return after >= text.length() || !isWordPart(text.charAt(after));
    }

    private static int skipWhitespace(String text, int index) {
        int i = index;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isWordPart(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$' || ch == '#';
    }

    /** Rewrites Informix LEFT/RIGHT/equal functions into Oracle expressions. */
    static String rewriteInformixFunctionCalls(String body) {
        if (body == null || body.isEmpty()) {
            return body;
        }
        String current = body;
        for (int guard = 0; guard < 10_000; guard++) {
            String clean = codeOnlySql(current);
            Matcher matcher = INFORMIX_FUNC_CALL.matcher(clean);
            boolean replaced = false;
            while (matcher.find()) {
                int nameStart = matcher.start();
                int before = nameStart - 1;
                while (before >= 0 && Character.isWhitespace(current.charAt(before))) {
                    before--;
                }
                if (before >= 0 && current.charAt(before) == '.') {
                    continue;
                }
                int openParen = matcher.end() - 1;
                int closeParen = matchingParen(clean, openParen);
                if (closeParen < 0) {
                    continue;
                }
                List<String> args = splitFunctionArguments(current, clean, openParen, closeParen);
                String name = matcher.group(1).toUpperCase(Locale.ROOT);
                String replacement = null;
                if ("LEFT".equals(name) && args.size() == 2) {
                    replacement = "SUBSTR(" + args.get(0) + ", 1, " + args.get(1) + ")";
                } else if ("RIGHT".equals(name) && args.size() == 2) {
                    replacement = "SUBSTR(" + args.get(0) + ", -(" + args.get(1) + "))";
                } else if ("EQUAL".equals(name) && args.size() == 2) {
                    replacement = "(" + args.get(0) + " = " + args.get(1) + ")";
                }
                if (replacement != null) {
                    current = current.substring(0, nameStart) + replacement
                            + current.substring(closeParen + 1);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                return current;
            }
        }
        return current;
    }

    private static List<String> splitFunctionArguments(String original, String clean,
                                                       int openParen, int closeParen) {
        List<String> args = new ArrayList<>();
        int depth = 0;
        int argStart = openParen + 1;
        for (int i = openParen + 1; i < closeParen; i++) {
            char c = clean.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                args.add(original.substring(argStart, i).trim());
                argStart = i + 1;
            }
        }
        String last = original.substring(argStart, closeParen).trim();
        if (!last.isEmpty() || !args.isEmpty()) {
            args.add(last);
        }
        return args;
    }

    private static int matchingParen(String clean, int openParen) {
        int depth = 0;
        for (int i = openParen; i < clean.length(); i++) {
            char c = clean.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static int matchingOpenParen(String clean, int closeParen) {
        int depth = 0;
        for (int i = closeParen; i >= 0; i--) {
            char c = clean.charAt(i);
            if (c == ')') {
                depth++;
            } else if (c == '(' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static String unquoteAlias(String token) {
        String value = token.trim();
        if (value.length() >= 2 && value.charAt(0) == '"'
                && value.charAt(value.length() - 1) == '"') {
            return value.substring(1, value.length() - 1).replace("\"\"", "\"");
        }
        return value;
    }

    /** Same-length SQL text with string literals, comments and quoted interiors blanked. */
    private static String codeOnlySql(String sql) {
        char[] chars = sql.toCharArray();
        for (int i = 0; i < sql.length();) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                int end = scanQuoted(sql, i, c, false);
                for (int j = i + 1; j < end - 1 && j < sql.length(); j++) {
                    chars[j] = ' ';
                }
                i = end;
                continue;
            }
            if (c == '[') {
                int end = sql.indexOf(']', i + 1);
                end = end < 0 ? sql.length() : end + 1;
                for (int j = i + 1; j < end - 1 && j < sql.length(); j++) {
                    chars[j] = ' ';
                }
                i = end;
                continue;
            }
            if (c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                int end = sql.indexOf('\n', i + 2);
                end = end < 0 ? sql.length() : end;
                for (int j = i; j < end; j++) {
                    chars[j] = ' ';
                }
                i = end;
                continue;
            }
            if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                end = end < 0 ? sql.length() : end + 2;
                for (int j = i; j < end && j < sql.length(); j++) {
                    chars[j] = ' ';
                }
                i = end;
                continue;
            }
            i++;
        }
        return new String(chars);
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
