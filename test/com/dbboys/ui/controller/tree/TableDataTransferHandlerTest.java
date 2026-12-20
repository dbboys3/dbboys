package com.dbboys.ui.controller.tree;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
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
    public void confirmedSqlProjectionOmitsLobColumnsFromSelectAndInsert() {
        List<ColumnsInfo> columns = List.of(
                namedColumn("ID", "NUMBER", 10),
                namedColumn("DOC_BODY", "CLOB", 0),
                namedColumn("TITLE", "VARCHAR2", 100),
                namedColumn("ATTACHMENT", "BLOB", 0));
        Connect oracle = connect("ORACLE");
        String exportTable = "\"OWNER\".\"DOC\"";

        TableDataTransferHandler.SqlExportProjection projection =
                TableDataTransferHandler.buildSqlExportProjection(columns, oracle, exportTable);

        Assert.assertEquals("select \"ID\", \"TITLE\" from \"OWNER\".\"DOC\"",
                projection.selectSql(), "SELECT only queries non-LOB columns");
        Assert.assertNotContains(projection.selectSql(), "DOC_BODY", "CLOB column not queried");
        Assert.assertNotContains(projection.selectSql(), "ATTACHMENT", "BLOB column not queried");
        Assert.assertEquals(exportTable, projection.insertTableName(), "insert target table unchanged");
        Assert.assertEquals("\"ID\", \"TITLE\"", projection.insertColumnsSql(),
                "insert column list matches SELECT projection");
        Assert.assertEquals("insert into \"OWNER\".\"DOC\" (\"ID\", \"TITLE\") values",
                SqlIdentifierUtil.sqlInsertPrefix(projection.insertTableName(), projection.insertColumnsSql()),
                "INSERT prefix carries explicit non-LOB columns");
    }

    @Test
    public void sqlProjectionUsesDialectColumnQuoting() {
        List<ColumnsInfo> columns = List.of(
                namedColumn("order", "VARCHAR", 20),
                namedColumn("payload", "BLOB", 0));

        TableDataTransferHandler.SqlExportProjection mysql = TableDataTransferHandler
                .buildSqlExportProjection(columns, connect("MYSQL"), "`db`.`order`");
        Assert.assertEquals("select `order` from `db`.`order`", mysql.selectSql(), "MySQL column quote");
        Assert.assertEquals("`order`", mysql.insertColumnsSql(), "MySQL insert column quote");

        TableDataTransferHandler.SqlExportProjection sqlServer = TableDataTransferHandler
                .buildSqlExportProjection(columns, connect("SQLSERVER"), "[dbo].[order]");
        Assert.assertEquals("select [order] from [dbo].[order]", sqlServer.selectSql(), "SQL Server column quote");
        Assert.assertEquals("[order]", sqlServer.insertColumnsSql(), "SQL Server insert column quote");

        TableDataTransferHandler.SqlExportProjection informix = TableDataTransferHandler
                .buildSqlExportProjection(columns, connect("INFORMIX"), "orders");
        Assert.assertEquals("select order from orders", informix.selectSql(), "Informix column unquoted");
        Assert.assertEquals("order", informix.insertColumnsSql(), "Informix insert column unquoted");
    }

    @Test
    public void nonLobOrUnknownColumnsKeepSelectStarProjection() {
        String exportTable = "\"OWNER\".\"PLAIN\"";
        List<ColumnsInfo> noLob = List.of(namedColumn("ID", "INT", 10));

        for (TableDataTransferHandler.SqlExportProjection projection : List.of(
                TableDataTransferHandler.buildSqlExportProjection(noLob, connect("ORACLE"), exportTable),
                TableDataTransferHandler.buildSqlExportProjection(null, connect("ORACLE"), exportTable))) {
            Assert.assertEquals("select * from " + exportTable, projection.selectSql(), "non-LOB SELECT unchanged");
            Assert.assertEquals(exportTable, projection.insertTableName(), "non-LOB insert table unchanged");
            Assert.assertNull(projection.insertColumnsSql(), "non-LOB insert column list omitted");
            Assert.assertEquals("insert into " + exportTable + " values",
                    SqlIdentifierUtil.sqlInsertPrefix(projection.insertTableName(), projection.insertColumnsSql()),
                    "non-LOB INSERT prefix unchanged");
        }
        Assert.assertEquals("insert into dbboys_unknown_table values",
                SqlIdentifierUtil.sqlInsertPrefix(null, "  "), "fallback target when table name missing");
    }

    @Test
    public void tableWithOnlyLobColumnsProducesNoDataRows() {
        List<ColumnsInfo> onlyLob = List.of(
                namedColumn("BODY", "CLOB", 0),
                namedColumn("DATA", "BLOB", 0));
        String exportTable = "\"OWNER\".\"ONLY_LOB\"";

        TableDataTransferHandler.SqlExportProjection projection =
                TableDataTransferHandler.buildSqlExportProjection(onlyLob, connect("ORACLE"), exportTable);

        Assert.assertEquals("select * from " + exportTable + " where 1 = 0", projection.selectSql(),
                "all-LOB table query returns zero rows");
        Assert.assertNull(projection.insertColumnsSql(), "no insert column list for empty projection");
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

    private static Connect connect(String dbType) {
        Connect connect = new Connect();
        connect.setDbtype(dbType);
        return connect;
    }
}
