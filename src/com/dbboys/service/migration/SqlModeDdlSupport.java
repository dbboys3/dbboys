package com.dbboys.service.migration;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
}
