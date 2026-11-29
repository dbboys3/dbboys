package com.dbboys.service.migration;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * GBase 8s 导出的对象 DDL 可能带有会话级 SQLMODE 设置。
 * 迁移到其他数据库时必须删除这些设置，避免目标端把第一条 SET 语句当成业务 DDL。
 */
public final class SqlModeDdlSupport {

    private static final Pattern SQL_MODE_PREFIX = Pattern.compile(
            "(?i)^\\s*SET\\s+ENVIRONMENT\\s+SQLMODE\\b");
    private static final Pattern CREATE_QUALIFIED_OBJECT = Pattern.compile(
            "(?is)\\bCREATE\\s+(?:OR\\s+REPLACE\\s+)?"
                    + "(?:EDITIONABLE\\s+|EDITIONING\\s+|NONEDITIONABLE\\s+)?"
                    + "(?:TABLE|VIEW|SEQUENCE|SYNONYM|TRIGGER|FUNCTION|PROCEDURE|"
                    + "PACKAGE(?:\\s+BODY)?|TYPE(?:\\s+BODY)?|INDEX)\\s+"
                    + "(?:IF\\s+NOT\\s+EXISTS\\s+)?"
                    + "(?<OWNER>\"(?:[^\"]|\"\")+\"|`(?:[^`]|``)+`|\\[[^\\]]+\\]|"
                    + "[A-Za-z_][A-Za-z0-9_$#]*)\\s*\\.\\s*"
                    + "(?:\"(?:[^\"]|\"\")+\"|`(?:[^`]|``)+`|\\[[^\\]]+\\]|"
                    + "[A-Za-z_][A-Za-z0-9_$#]*)");

    private SqlModeDdlSupport() {
    }

    public static String removeSetEnvironmentSqlMode(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        StringBuilder result = new StringBuilder();
        for (String line : ddl.split("\n", -1)) {
            Matcher matcher = SQL_MODE_PREFIX.matcher(line);
            if (!matcher.find()) {
                result.append(line).append('\n');
                continue;
            }
            int semicolon = line.indexOf(';', matcher.end());
            if (semicolon >= 0 && semicolon + 1 < line.length()) {
                String remainder = line.substring(semicolon + 1).trim();
                if (!remainder.isEmpty()) {
                    result.append(remainder).append('\n');
                }
            }
        }
        return result.toString().trim();
    }

    /**
     * Removes source owner qualifiers from DDL, including the owner embedded in
     * CREATE PACKAGE/TYPE/PROCEDURE headers. Known owners supplement the owner
     * extracted from the DDL itself.
     */
    public static String removeOwnerQualifiers(String ddl, Collection<String> knownOwners) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        Set<String> owners = new LinkedHashSet<>();
        String extractedOwner = extractCreateOwnerQualifier(ddl);
        if (extractedOwner != null && !extractedOwner.isBlank()) {
            owners.add(extractedOwner);
        }
        if (knownOwners != null) {
            for (String owner : knownOwners) {
                String normalized = unquoteIdentifier(owner);
                if (normalized != null && !normalized.isBlank()) {
                    owners.add(normalized);
                }
            }
        }
        String result = ddl;
        for (String owner : owners) {
            result = removeQualifier(result, owner);
        }
        return result;
    }

    static String extractCreateOwnerQualifier(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return null;
        }
        Matcher matcher = CREATE_QUALIFIED_OBJECT.matcher(ddl);
        return matcher.find() ? unquoteIdentifier(matcher.group("OWNER")) : null;
    }

    public static boolean shouldRemoveOracleEdition(String sourceDbType,
                                                    String targetDbType) {
        return "ORACLE".equalsIgnoreCase(sourceDbType)
                && !"ORACLE".equalsIgnoreCase(targetDbType);
    }

    /**
     * Oracle 兼容目标（GBase 8s Oracle 模式）移除双引号标识符并转大写。
     * 字符串、转义字符串和 SQL 注释中的内容保持不变。
     */
    public static String removeOracleDoubleQuotedIdentifiers(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        StringBuilder result = new StringBuilder(ddl.length());
        for (int i = 0; i < ddl.length();) {
            char ch = ddl.charAt(i);
            if (ch == '\'') {
                int end = scanSingleQuoted(ddl, i);
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '-' && i + 1 < ddl.length() && ddl.charAt(i + 1) == '-') {
                int end = ddl.indexOf('\n', i + 2);
                end = end < 0 ? ddl.length() : end + 1;
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && i + 1 < ddl.length() && ddl.charAt(i + 1) == '*') {
                int end = ddl.indexOf("*/", i + 2);
                end = end < 0 ? ddl.length() : end + 2;
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '"') {
                StringBuilder identifier = new StringBuilder();
                int j = i + 1;
                boolean closed = false;
                while (j < ddl.length()) {
                    char current = ddl.charAt(j);
                    if (current == '"') {
                        if (j + 1 < ddl.length() && ddl.charAt(j + 1) == '"') {
                            identifier.append('"');
                            j += 2;
                            continue;
                        }
                        j++;
                        closed = true;
                        break;
                    }
                    identifier.append(current);
                    j++;
                }
                if (closed) {
                    result.append(identifier.toString().toUpperCase(Locale.ROOT));
                    i = j;
                    continue;
                }
            }
            result.append(ch);
            i++;
        }
        return result.toString();
    }

    /** 移除 Oracle ADG edition 修饰词，字符串、标识符和注释内容保持不变。 */
    public static String removeOracleEditionModifiers(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        StringBuilder result = new StringBuilder(ddl.length());
        for (int i = 0; i < ddl.length();) {
            char ch = ddl.charAt(i);
            if (ch == '\'') {
                int end = scanSingleQuoted(ddl, i);
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '"') {
                int end = scanDoubleQuoted(ddl, i);
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '-' && i + 1 < ddl.length() && ddl.charAt(i + 1) == '-') {
                int end = ddl.indexOf('\n', i + 2);
                end = end < 0 ? ddl.length() : end + 1;
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && i + 1 < ddl.length() && ddl.charAt(i + 1) == '*') {
                int end = ddl.indexOf("*/", i + 2);
                end = end < 0 ? ddl.length() : end + 2;
                result.append(ddl, i, end);
                i = end;
                continue;
            }
            if (Character.isLetter(ch) || ch == '_') {
                int end = i + 1;
                while (end < ddl.length()
                        && (Character.isLetterOrDigit(ddl.charAt(end))
                        || ddl.charAt(end) == '_' || ddl.charAt(end) == '$'
                        || ddl.charAt(end) == '#')) {
                    end++;
                }
                String word = ddl.substring(i, end);
                if (isEditionModifier(word)) {
                    while (result.length() > 0) {
                        char last = result.charAt(result.length() - 1);
                        if (last != ' ' && last != '\t') {
                            break;
                        }
                        result.setLength(result.length() - 1);
                    }
                } else {
                    result.append(word);
                }
                i = end;
                continue;
            }
            result.append(ch);
            i++;
        }
        return result.toString();
    }

    private static int scanSingleQuoted(String text, int start) {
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

    private static int scanDoubleQuoted(String text, int start) {
        for (int i = start + 1; i < text.length(); i++) {
            if (text.charAt(i) == '"') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    i++;
                } else {
                    return i + 1;
                }
            }
        }
        return text.length();
    }

    private static boolean isEditionModifier(String word) {
        return "EDITIONABLE".equalsIgnoreCase(word)
                || "NONEDITIONABLE".equalsIgnoreCase(word)
                || "EDITIONING".equalsIgnoreCase(word);
    }

    private static String removeQualifier(String ddl, String qualifier) {
        Pattern pattern = Pattern.compile(
                "(?i)(?<![\\w$#\"'`\\[])([\"'`\\[]?)("
                        + Pattern.quote(qualifier)
                        + ")([\"'`\\]]?)\\.");
        Matcher matcher = pattern.matcher(ddl);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(result, "");
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static String unquoteIdentifier(String identifier) {
        if (identifier == null) {
            return null;
        }
        String normalized = identifier.trim();
        if (normalized.length() >= 2) {
            char first = normalized.charAt(0);
            char last = normalized.charAt(normalized.length() - 1);
            if ((first == '"' && last == '"')
                    || (first == '`' && last == '`')
                    || (first == '[' && last == ']')) {
                normalized = normalized.substring(1, normalized.length() - 1);
            }
        }
        return normalized;
    }
}
