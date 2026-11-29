package com.dbboys.service.migration;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Locale;

/**
 * GBase 8s 导出的对象 DDL 可能带有会话级 SQLMODE 设置。
 * 迁移到其他数据库时必须删除这些设置，避免目标端把第一条 SET 语句当成业务 DDL。
 */
public final class SqlModeDdlSupport {

    private static final Pattern SQL_MODE_PREFIX = Pattern.compile(
            "(?i)^\\s*SET\\s+ENVIRONMENT\\s+SQLMODE\\b");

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
}
