package com.dbboys.ui.controller.tree;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;
import java.util.Locale;

public class TableDataTransferHandlerTest {

    @Test
    public void detectsLargeObjectColumnTypes() {
        for (String typeName : new String[]{
                "BYTE", "TEXT", "NTEXT", "TINYTEXT", "MEDIUMTEXT", "LONGTEXT",
                "CLOB", "NCLOB", "DBCLOB", "CLOB2", "BLOB", "TINYBLOB", "MEDIUMBLOB", "LONGBLOB",
                "BFILE", "BYTEA", "IMAGE", "LONG", "LONG RAW", "LONG VARCHAR", "LONG VARBINARY",
                "CHARACTER LARGE OBJECT", "BINARY LARGE OBJECT",
                "VARCHAR(MAX)", "nvarchar ( max )", "VARBINARY(MAX)"}) {
            Assert.assertTrue(TableDataTransferHandler.isLobTypeForSqlExport(typeName),
                    "large object type: " + typeName);
        }
        Assert.assertTrue(TableDataTransferHandler.isLobTypeForSqlExport(" clob(1048576) "),
                "large object type with size parameter");
    }

    @Test
    public void ordinaryColumnTypesDoNotRequireLargeObjectWarning() {
        for (String typeName : new String[]{
                "CHAR(10)", "VARCHAR(255)", "NVARCHAR(100)", "LVARCHAR(2000)",
                "BINARY(16)", "VARBINARY(100)", "RAW(100)", "INT", "NUMBER(10,2)",
                "DECIMAL(10,2)", "DATE", "TIMESTAMP(6)", "BOOLEAN", "JSON"}) {
            Assert.assertFalse(TableDataTransferHandler.isLobTypeForSqlExport(typeName),
                    "ordinary type: " + typeName);
        }
        Assert.assertFalse(TableDataTransferHandler.isLobTypeForSqlExport(null), "null type");
        Assert.assertFalse(TableDataTransferHandler.isLobTypeForSqlExport("  "), "blank type");
    }

    @Test
    public void sqlServerMaxLengthMetadataIsDetectedAsLargeObject() {
        Assert.assertTrue(TableDataTransferHandler.isLobColumnForSqlExport(column("varchar", -1)),
                "varchar(max) metadata");
        Assert.assertTrue(TableDataTransferHandler.isLobColumnForSqlExport(column("nvarchar", -1)),
                "nvarchar(max) metadata");
        Assert.assertTrue(TableDataTransferHandler.isLobColumnForSqlExport(column("varbinary", -1)),
                "varbinary(max) metadata");
        Assert.assertFalse(TableDataTransferHandler.isLobColumnForSqlExport(column("varchar", 200)),
                "bounded varchar metadata");
        Assert.assertFalse(TableDataTransferHandler.isLobColumnForSqlExport(column("varbinary", 100)),
                "bounded varbinary metadata");
        Assert.assertFalse(TableDataTransferHandler.isLobColumnForSqlExport(null), "null column");
    }

    @Test
    public void largeObjectLossConfirmationMessageIsLocalized() {
        Locale original = I18n.getLocale();
        try {
            I18n.setLocale(Locale.CHINA);
            String zhCn = I18n.t("metadata.export.confirm.lob_loss_sql");
            Assert.assertContains(zhCn, "大对象会丢失", "simplified Chinese LOB loss message");
            Assert.assertNotEquals("metadata.export.confirm.lob_loss_sql", zhCn, "zh_CN key exists");

            I18n.setLocale(Locale.TRADITIONAL_CHINESE);
            String zhTw = I18n.t("metadata.export.confirm.lob_loss_sql", "");
            Assert.assertFalse(zhTw.isEmpty(), "traditional Chinese message exists");
            Assert.assertNotEquals("metadata.export.confirm.lob_loss_sql", zhTw, "zh_TW key exists");

            I18n.setLocale(Locale.ENGLISH);
            String en = I18n.t("metadata.export.confirm.lob_loss_sql", "");
            Assert.assertContains(en, "large objects", "English LOB loss message");
            Assert.assertNotContains(en, "cannot be exported", "export is confirmable, not blocked");
        } finally {
            I18n.setLocale(original);
        }
    }

    @Test
    public void lobNullColumnNamesCollectsOnlyLobColumnsCaseInsensitively() {
        List<ColumnsInfo> columns = List.of(
                namedColumn("ID", "NUMBER", 10),
                namedColumn("Doc_Body", "CLOB", 0),
                namedColumn("TITLE", "VARCHAR2", 100),
                namedColumn("attachment", "BLOB", 0));

        var names = TableDataTransferHandler.lobNullColumnNames(columns);

        Assert.assertEquals(2, names.size(), "only LOB columns collected");
        Assert.assertTrue(names.contains("doc_body"), "lookup is case-insensitive");
        Assert.assertTrue(names.contains("ATTACHMENT"), "lookup upper case matches");
        Assert.assertFalse(names.contains("ID"), "non-LOB column not included");
        Assert.assertFalse(names.contains("TITLE"), "non-LOB string column not included");
        Assert.assertEquals("insert into \"OWNER\".\"DOC\" values",
                SqlIdentifierUtil.sqlInsertPrefix("\"OWNER\".\"DOC\"", null),
                "INSERT prefix has no column list after table name");
    }

    @Test
    public void lobNullColumnNamesHandlesVarcharMaxAndEmptyOrNullInputs() {
        List<ColumnsInfo> maxColumns = List.of(
                namedColumn("id", "INT", 10),
                namedColumn("payload", "varchar", -1),
                namedColumn("bin", "varbinary", -1));
        Assert.assertEquals(2, TableDataTransferHandler.lobNullColumnNames(maxColumns).size(),
                "varchar(max)/varbinary(max) metadata counted as LOB");

        List<ColumnsInfo> onlyLob = List.of(namedColumn("BODY", "CLOB", 0), namedColumn("DATA", "BLOB", 0));
        Assert.assertEquals(2, TableDataTransferHandler.lobNullColumnNames(onlyLob).size(),
                "all-LOB table still collects LOB column names for positional NULL values");

        Assert.assertTrue(TableDataTransferHandler.lobNullColumnNames(null).isEmpty(), "null columns gives empty set");
        Assert.assertTrue(TableDataTransferHandler.lobNullColumnNames(List.of(namedColumn("ID", "INT", 10))).isEmpty(),
                "non-LOB columns give empty set");
        Assert.assertEquals("insert into dbboys_resultset_table values",
                SqlIdentifierUtil.sqlInsertPrefix(null, "  "), "fallback target when table name missing");
    }

    private static ColumnsInfo column(String type, int length) {
        ColumnsInfo column = new ColumnsInfo();
        column.setColType(type);
        column.setColLength(length);
        return column;
    }

    private static ColumnsInfo namedColumn(String name, String type, int length) {
        ColumnsInfo column = column(type, length);
        column.setColName(name);
        return column;
    }
}
