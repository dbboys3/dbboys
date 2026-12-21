package com.dbboys.service;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.service.export.ExportProgressFormat;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.Locale;

public class ExportProgressFormatTest {

    @Test
    public void zhFormatsUnifiedStagesAndRows() {
        Locale original = I18n.getLocale();
        try {
            I18n.setLocale(Locale.CHINA);
            Assert.assertEquals("DDL 2/5 · t_order", ExportProgressFormat.ddl(2, 5, "t_order"),
                    "ddl stage with count and table name");
            Assert.assertEquals("DDL", ExportProgressFormat.ddl(0, 0, ""),
                    "indeterminate ddl shows bare stage label");
            Assert.assertEquals("数据 · t_order · 1,234/5,678 行",
                    ExportProgressFormat.data(1, 1, "t_order", 1234, 5678),
                    "single table omits 1/1 and formats grouped row counts");
            Assert.assertEquals("数据 2/5 · t_order · 1,234 行",
                    ExportProgressFormat.data(2, 5, "t_order", 1234, 0),
                    "unknown total shows exported row count without ? placeholder");
            Assert.assertEquals("索引/外键/触发器 2/5 · t_order",
                    ExportProgressFormat.postDdl(2, 5, "t_order"), "post ddl unified format");
            Assert.assertEquals("数据 · 表 2/5 已完成 · 累计 12,345 行",
                    ExportProgressFormat.parallelData(2, 5, 12345), "parallel data message");
            Assert.assertEquals("数据 · 1,500/3,000 行", ExportProgressFormat.simpleData(1500, 3000),
                    "simple rows message");
            Assert.assertEquals("准备中 · 对象统计", ExportProgressFormat.preparing("对象统计"),
                    "preparing detail");
            Assert.assertEquals("准备中", ExportProgressFormat.preparing(null), "preparing bare");
            Assert.assertEquals("正在保存文件", ExportProgressFormat.saving(), "saving message");

            Assert.assertEquals("--", ExportProgressFormat.percentText(-1), "indeterminate percent");
            Assert.assertEquals("0%", ExportProgressFormat.percentText(0), "zero percent");
            Assert.assertEquals("46%", ExportProgressFormat.percentText(0.456), "rounded percent");
            Assert.assertEquals("100%", ExportProgressFormat.percentText(1.0), "full percent");
            Assert.assertEquals("100%", ExportProgressFormat.percentText(1.5), "clamped percent");
            Assert.assertEquals("--", ExportProgressFormat.percentText(Double.NaN), "NaN percent");
        } finally {
            I18n.setLocale(original);
        }
    }

    @Test
    public void enFormatsUnifiedStagesAndRows() {
        Locale original = I18n.getLocale();
        try {
            I18n.setLocale(Locale.ENGLISH);
            Assert.assertEquals("Data · orders · 1,234/5,678 rows",
                    ExportProgressFormat.data(1, 1, "orders", 1234, 5678), "en single table data");
            Assert.assertEquals("Data 2/3 · orders · 10 rows",
                    ExportProgressFormat.data(2, 3, "orders", 10, 0), "en unknown total data");
            Assert.assertEquals("Data · 1/3 tables done · 50 rows total",
                    ExportProgressFormat.parallelData(1, 3, 50), "en parallel data message");
        } finally {
            I18n.setLocale(original);
        }
    }
}
