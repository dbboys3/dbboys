package com.dbboys.ui.controller.tree;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.DataMaskRule;
import com.dbboys.service.export.DataMaskSpec;
import com.dbboys.service.export.SqlInsertWriter;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.io.StringWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;

public class TableDataTransferHandlerTest {

    @Test
    public void detectsLargeObjectColumnTypes() {
        for (String typeName : new String[]{
                "BYTE", "TEXT", "NTEXT", "TINYTEXT", "MEDIUMTEXT", "LONGTEXT",
                "CLOB", "NCLOB", "DBCLOB", "CLOB2", "BLOB", "TINYBLOB", "MEDIUMBLOB", "LONGBLOB",
                "BFILE", "BYTEA", "IMAGE", "LONG", "LONG RAW", "LONG VARCHAR", "LONG VARGRAPHIC",
                "LONG VARBINARY", "LONG VARCHAR FOR BIT DATA",
                "CHARACTER LARGE OBJECT", "BINARY LARGE OBJECT",
                "VARCHAR(MAX)", "nvarchar ( max )", "VARBINARY(MAX)"}) {
            Assert.assertTrue(TableDataTransferHandler.isLobTypeForSqlExport(typeName),
                    "large object type: " + typeName);
        }
        Assert.assertTrue(TableDataTransferHandler.isLobTypeForSqlExport(" clob(1048576) "),
                "large object type with size parameter");
        Assert.assertTrue(TableDataTransferHandler.isLobTypeForSqlExport("TEXT(32767)"),
                "GBase 8s TEXT is a large object regardless of metadata length");
        Assert.assertTrue(TableDataTransferHandler.isLobTypeForSqlExport("BYTE(32767)"),
                "GBase 8s BYTE is a large object regardless of metadata length");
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
            Assert.assertEquals(
                    "当前导出的部分表包含大对象，为保证导出SQL的通用性，大对象数据列将会被置空，是否需要继续导出为SQL脚本？",
                    zhCn, "simplified Chinese LOB loss message");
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
    public void sqlDataExportTargetsStripCurrentSchemaQualifiers() {
        Assert.assertEquals("`test_all_type`",
                SqlIdentifierUtil.sqlInsertTableName("MYSQL", "`testdb`.`test_all_type`"),
                "MySQL quoted database qualifier removed");
        Assert.assertEquals("test_all_type",
                SqlIdentifierUtil.sqlInsertTableName("MYSQL", "testdb.test_all_type"),
                "MySQL unquoted database qualifier removed");
        Assert.assertEquals("insert into `test_all_type` values",
                SqlIdentifierUtil.sqlInsertPrefix(
                        SqlIdentifierUtil.sqlInsertTableName("MYSQL", "`testdb`.`test_all_type`"), null),
                "MySQL INSERT uses unqualified target table");
        Assert.assertEquals("\"app_schema\".\"item\"",
                SqlIdentifierUtil.sqlInsertTableName("POSTGRESQL", "\"app_schema\".\"item\""),
                "PostgreSQL INSERT target behavior unchanged");
        Assert.assertEquals("\"ITEM\"",
                SqlIdentifierUtil.sqlInsertTableName("ORACLE", "\"APP\".\"ITEM\""),
                "Oracle INSERT target omits schema qualifier");
        Assert.assertEquals("ITEM",
                SqlIdentifierUtil.sqlInsertTableName("DAMENG", "APP.ITEM"),
                "Dameng INSERT target omits schema qualifier");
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

    @Test
    public void lobNullColumnNamesIncludesGbase8sTextAndByte() {
        List<ColumnsInfo> columns = List.of(
                namedColumn("ID", "INTEGER", 10),
                namedColumn("CONTENT", "TEXT", 32767),
                namedColumn("PAYLOAD", "BYTE", 32767));

        var names = TableDataTransferHandler.lobNullColumnNames(columns);

        Assert.assertEquals(2, names.size(), "GBase 8s TEXT and BYTE are both exported as LOB NULLs");
        Assert.assertTrue(names.contains("CONTENT"), "TEXT included in SQL export LOB set");
        Assert.assertTrue(names.contains("PAYLOAD"), "BYTE included in SQL export LOB set");
        Assert.assertFalse(names.contains("ID"), "ordinary column remains in SQL export");
    }

    @Test
    public void bulkAutoDetectUsesFeaturesAndLeavesUnrecognizedNumbersAndDatesUnmasked() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE auto_mask (phone VARCHAR(20), amount INTEGER, born DATE)");
                st.execute("INSERT INTO auto_mask VALUES ('13812345678', 13812345678, '2024-01-01')");
                st.execute("INSERT INTO auto_mask VALUES ('18919122010', 18919122010, '2024-02-02')");
            }

            DataMaskConfig config = TableDataTransferHandler.buildAutoMaskConfig(
                    conn, "select * from auto_mask", null);

            DataMaskSpec phone = config.findSpec("phone", "phone");
            Assert.assertEquals(DataMaskRule.PHONE, phone.rule(),
                    "string phone column uses feature detection");
            Assert.assertNull(config.findSpec("amount", "amount"),
                    "auto detection ignores numeric columns even when values look like phone numbers");
            Assert.assertNull(config.findSpec("born", "born"),
                    "auto detection ignores date columns");
        }
    }

    @Test
    public void writeRowsWithPositionedFirstRowDoesNotSkipIt() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE t (id INTEGER, name VARCHAR(10))");
            st.execute("INSERT INTO t VALUES (7, 'x')");
            try (PreparedStatement ps = conn.prepareStatement("select * from t");
                 ResultSet rs = ps.executeQuery()) {
                Assert.assertTrue(rs.next(), "first row available");
                StringWriter out = new StringWriter();
                long rows = SqlInsertWriter.writeRows(rs, rs.getMetaData(), out, 1, null, null,
                        "t", null, DataMaskConfig.none(), null, true);
                Assert.assertEquals(1L, rows, "positioned first row included");
                Assert.assertContains(out.toString(), "values(7, 'x');", "first row literal written");
            }
        }
    }

    @Test
    public void sqlExportUsesExplicitColumnsOnlyWhenTableHasGeneratedColumn() {
        Connect mysql = new Connect();
        mysql.setDbtype("MYSQL");
        ColumnsInfo id = namedColumn("id", "BIGINT", 20);
        id.setIsAutoincrement(true);
        ColumnsInfo name = namedColumn("name", "VARCHAR", 50);
        ColumnsInfo normalized = namedColumn("normalized_name", "VARCHAR", 50);
        normalized.setGenerationExpression("upper(name)");

        TableDataTransferHandler.SqlTableExportShape ordinary =
                TableDataTransferHandler.sqlTableExportShape(mysql, "`biz`.`users`", List.of(id, name));
        Assert.assertEquals("select * from `biz`.`users`", ordinary.selectSql(),
                "table without generated columns keeps legacy select *");
        Assert.assertNull(ordinary.insertColumnsSql(),
                "auto-increment alone keeps legacy INSERT without column names");

        TableDataTransferHandler.SqlTableExportShape generated =
                TableDataTransferHandler.sqlTableExportShape(mysql, "`biz`.`users`", List.of(id, name, normalized));
        Assert.assertEquals("select `id`,`name` from `biz`.`users`", generated.selectSql(),
                "generated column excluded from export query");
        Assert.assertEquals("`id`,`name`", generated.insertColumnsSql(),
                "generated-column table uses explicit INSERT columns");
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
