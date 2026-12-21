package com.dbboys.service.export;

import com.dbboys.infra.i18n.I18n;

import java.util.Locale;

/** 右下角导出进度条统一文案格式：阶段 [序号/总数] · 当前表 · 行数进度，字段间统一用“ · ”分隔。 */
public final class ExportProgressFormat {
    private static final String SEP = " · ";

    private ExportProgressFormat() {
    }

    public static String count(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    public static String rows(long doneRows, long totalRows) {
        if (totalRows > 0) {
            return I18n.t("export.progress.rows.known", "%s/%s 行")
                    .formatted(count(doneRows), count(totalRows));
        }
        return I18n.t("export.progress.rows.unknown", "%s 行").formatted(count(doneRows));
    }

    public static String preparing(String detail) {
        String stage = I18n.t("export.progress.stage.preparing", "准备中");
        return detail == null || detail.isBlank() ? stage : stage + SEP + detail.strip();
    }

    public static String ddl(long done, long total, String tableName) {
        StringBuilder sb = new StringBuilder(I18n.t("export.progress.stage.ddl", "DDL"));
        if (total > 0) {
            sb.append(' ').append(done).append('/').append(total);
        }
        if (tableName != null && !tableName.isBlank()) {
            sb.append(SEP).append(tableName.strip());
        }
        return sb.toString();
    }

    public static String data(int tableIndex, int totalTables, String tableName, long doneRows, long totalRows) {
        StringBuilder sb = new StringBuilder(I18n.t("export.progress.stage.data", "数据"));
        if (totalTables > 1 && tableIndex > 0) {
            sb.append(' ').append(tableIndex).append('/').append(totalTables);
        }
        if (tableName != null && !tableName.isBlank()) {
            sb.append(SEP).append(tableName.strip());
        }
        sb.append(SEP).append(rows(doneRows, totalRows));
        return sb.toString();
    }

    public static String postDdl(long done, long total, String tableName) {
        StringBuilder sb = new StringBuilder(I18n.t("export.progress.stage.post_ddl", "索引/外键/触发器"));
        if (total > 1 && done > 0) {
            sb.append(' ').append(done).append('/').append(total);
        }
        if (tableName != null && !tableName.isBlank()) {
            sb.append(SEP).append(tableName.strip());
        }
        return sb.toString();
    }

    public static String parallelData(long completedTables, long totalTables, long doneRows) {
        return I18n.t("export.progress.parallel.data", "数据 · 表 %d/%d 已完成 · 累计 %s 行")
                .formatted(completedTables, Math.max(1, totalTables), count(doneRows));
    }

    public static String simpleData(long doneRows, long totalRows) {
        return I18n.t("export.progress.stage.data", "数据") + SEP + rows(doneRows, totalRows);
    }

    public static String saving() {
        return I18n.t("export.progress.stage.saving", "正在保存文件");
    }

    public static String percentText(double progress) {
        if (progress < 0 || Double.isNaN(progress)) {
            return "--";
        }
        return String.format(Locale.ROOT, "%.0f%%", Math.min(1d, progress) * 100);
    }
}
