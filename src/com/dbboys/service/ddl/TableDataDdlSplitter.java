package com.dbboys.service.ddl;

import com.dbboys.core.ForeignKeyDdlSplitter;
import com.dbboys.infra.util.SqlParserUtil;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 将单表导出 DDL 拆成建表前置块与数据后的索引/外键/触发器块。
 * 复制粘贴在数据全部完成后才创建这些依赖，批量 SQL 导出沿用相同顺序。
 */
public final class TableDataDdlSplitter {
    private static final Pattern CREATE_INDEX = Pattern.compile(
            "(?is)^CREATE\\s+(?:(?:UNIQUE|CLUSTERED|NONCLUSTERED|BITMAP|CLUSTER)\\s+)*INDEX\\b");

    private TableDataDdlSplitter() {
    }

    public record Parts(String preDataSql, String postDataSql) {
        public Parts {
            preDataSql = preDataSql == null ? "" : preDataSql;
            postDataSql = postDataSql == null ? "" : postDataSql;
        }
    }

    public static Parts splitForExport(String dbType, String preDataSql, String postDataSql) {
        String pre = preDataSql == null ? "" : preDataSql;
        String post = postDataSql == null ? "" : postDataSql;
        if (ForeignKeyDdlSplitter.supportsSeparatedForeignKeys(dbType)) {
            ForeignKeyDdlSplitter.Parts foreignKeys = ForeignKeyDdlSplitter.split(pre, post);
            pre = foreignKeys.preDataSql();
            post = foreignKeys.postDataSql();
        }

        List<SqlParserUtil.Segment> segments = SqlParserUtil.split(pre);
        if (segments.isEmpty()) {
            return new Parts(pre, post);
        }
        StringBuilder keptPre = new StringBuilder(pre.length());
        StringBuilder deferredIndexes = new StringBuilder();
        for (SqlParserUtil.Segment segment : segments) {
            String text = segment.getText();
            if (isCreateIndex(text)) {
                appendStatement(deferredIndexes, text);
            } else {
                keptPre.append(text);
            }
        }
        if (deferredIndexes.length() == 0) {
            return new Parts(pre, post);
        }

        StringBuilder mergedPost = new StringBuilder(deferredIndexes);
        if (!post.isBlank()) {
            mergedPost.append('\n').append(post.stripLeading());
        }
        return new Parts(keptPre.toString().stripTrailing(), mergedPost.toString().stripTrailing());
    }

    private static boolean isCreateIndex(String sql) {
        String executable = stripLeadingComments(sql).stripLeading();
        return CREATE_INDEX.matcher(executable).find();
    }

    private static String stripLeadingComments(String sql) {
        if (sql == null || sql.isEmpty()) {
            return "";
        }
        int index = 0;
        while (index < sql.length()) {
            while (index < sql.length() && Character.isWhitespace(sql.charAt(index))) {
                index++;
            }
            if (index + 1 < sql.length() && sql.charAt(index) == '-' && sql.charAt(index + 1) == '-') {
                index += 2;
                while (index < sql.length() && sql.charAt(index) != '\n' && sql.charAt(index) != '\r') {
                    index++;
                }
                continue;
            }
            if (index + 1 < sql.length() && sql.charAt(index) == '/' && sql.charAt(index + 1) == '*') {
                int end = sql.indexOf("*/", index + 2);
                index = end < 0 ? sql.length() : end + 2;
                continue;
            }
            break;
        }
        return sql.substring(Math.min(index, sql.length()));
    }

    private static void appendStatement(StringBuilder target, String sql) {
        String text = sql.strip();
        if (text.isEmpty()) {
            return;
        }
        if (!text.endsWith(";") && !text.endsWith("/")) {
            text += ";";
        }
        target.append(text).append("\n\n");
    }
}
