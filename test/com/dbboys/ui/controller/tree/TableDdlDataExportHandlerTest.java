package com.dbboys.ui.controller.tree;

import com.dbboys.core.DdlRepository;
import com.dbboys.core.SqlParser;
import com.dbboys.dialect.sqlite.SqliteDdlRepository;
import com.dbboys.dialect.sqlite.SqliteSqlParser;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.model.Sql;
import com.dbboys.model.Table;
import com.dbboys.model.TreeData;
import com.dbboys.model.View;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.DataMaskRule;
import com.dbboys.service.export.DataMaskSpec;
import com.dbboys.service.export.SqlInsertWriter;
import com.dbboys.service.ddl.TableDataDdlSplitter;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import javafx.scene.control.TreeItem;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;

public class TableDdlDataExportHandlerTest {

    @Test
    public void ddlSectionAddsTerminatorAndBlankLineWhenMissing() throws Exception {
        StringWriter out = new StringWriter();
        TableDdlDataExportHandler.writeDdlSection(out, "CREATE TABLE dept (id INTEGER PRIMARY KEY)\n");
        Assert.assertEquals("CREATE TABLE dept (id INTEGER PRIMARY KEY);\n\n", out.toString(),
                "missing semicolon appended and separated by blank line");
    }

    @Test
    public void ddlSectionPreservesExistingSemicolonAndOracleSlash() throws Exception {
        StringWriter semiOut = new StringWriter();
        TableDdlDataExportHandler.writeDdlSection(semiOut, "CREATE TABLE t (id int);\n");
        Assert.assertEquals("CREATE TABLE t (id int);\n\n", semiOut.toString(),
                "existing semicolon not duplicated");

        StringWriter slashOut = new StringWriter();
        TableDdlDataExportHandler.writeDdlSection(
                slashOut, "CREATE TRIGGER trg AFTER INSERT ON t BEGIN SELECT 1; END;\n/\n");
        Assert.assertTrue(slashOut.toString().endsWith("END;\n/\n\n"),
                "PL/SQL block ending with slash is not followed by semicolon");
        Assert.assertNotContains(slashOut.toString(), "/;", "no semicolon appended after slash");
    }

    @Test
    public void ddlSectionSkipsNullOrBlankDdl() throws Exception {
        StringWriter out = new StringWriter();
        TableDdlDataExportHandler.writeDdlSection(out, null);
        TableDdlDataExportHandler.writeDdlSection(out, "  \n\t ");
        Assert.assertEquals("", out.toString(), "blank DDL writes nothing");
    }

    @Test
    public void tableItemsInSelectionOrderPreservesOrderAndFiltersNonTables() {
        TreeItem<TreeData> second = new TreeItem<>(new Table("second_table"));
        TreeItem<TreeData> view = new TreeItem<>(new View("not_a_table"));
        TreeItem<TreeData> first = new TreeItem<>(new Table("first_table"));

        List<TreeItem<TreeData>> result = TableDdlDataExportHandler.tableItemsInSelectionOrder(
                List.of(second, view, first));

        Assert.assertEquals(2, result.size(), "non-table nodes filtered");
        Assert.assertEquals("second_table", result.get(0).getValue().getName(),
                "first selected table stays first");
        Assert.assertEquals("first_table", result.get(1).getValue().getName(),
                "second selected table stays second");
    }

    @Test
    public void multiTableScriptWritesTablesSequentiallyWithMasking() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE customers (id INTEGER, name VARCHAR(40), phone VARCHAR(20))");
                st.execute("CREATE TABLE orders (id INTEGER, customer_id INTEGER, note VARCHAR(40))");
                st.execute("INSERT INTO customers VALUES (1, 'Alice', '13812345678')");
                st.execute("INSERT INTO orders VALUES (1, 1, 'secret')");
            }
            Connect connect = new Connect();
            connect.setDbtype("SQLITE");
            String customers = SqlIdentifierUtil.qualifiedTable(connect, null, "customers");
            String orders = SqlIdentifierUtil.qualifiedTable(connect, null, "orders");
            TableDdlDataExportHandler.TableExportPlan customerPlan =
                    new TableDdlDataExportHandler.TableExportPlan(
                            new Table("customers"), null, null, connect,
                            customers, Set.of(), 1);
            TableDdlDataExportHandler.TableExportPlan orderPlan =
                    new TableDdlDataExportHandler.TableExportPlan(
                            new Table("orders"), null, null, connect,
                            orders, Set.of(), 1);
            DataMaskConfig maskConfig = new DataMaskConfig(Map.of(
                    "name", new DataMaskSpec(DataMaskRule.NAME, ""),
                    "phone", new DataMaskSpec(DataMaskRule.PHONE, ""),
                    "note", new DataMaskSpec(DataMaskRule.NULL, "")));
            StringWriter script = new StringWriter();
            TableDataDdlSplitter.Parts customerParts = TableDataDdlSplitter.splitForExport(
                    "SQLITE",
                    "CREATE TABLE customers (id INTEGER, name VARCHAR(40), phone VARCHAR(20))",
                    "CREATE INDEX idx_customers_name ON customers(name);");
            TableDataDdlSplitter.Parts orderParts = TableDataDdlSplitter.splitForExport(
                    "SQLITE",
                    "CREATE TABLE orders (id INTEGER, customer_id INTEGER, note VARCHAR(40))",
                    "CREATE INDEX idx_orders_customer ON orders(customer_id);\n"
                            + "CREATE TRIGGER trg_orders AFTER INSERT ON orders BEGIN SELECT 1; END;");

            TableDdlDataExportHandler.writeDdlSection(script, customerParts.preDataSql());
            TableDdlDataExportHandler.writeDdlSection(script, orderParts.preDataSql());
            TableDdlDataExportHandler.writeTableData(conn, script, customerPlan, maskConfig, null, null);
            TableDdlDataExportHandler.writeTableData(conn, script, orderPlan, maskConfig, null, null);
            TableDdlDataExportHandler.writePostDdlSection(script, customerParts.postDataSql());
            TableDdlDataExportHandler.writePostDdlSection(script, orderParts.postDataSql());

            String sql = script.toString();
            int customerDdl = sql.indexOf("CREATE TABLE customers");
            int customerData = sql.indexOf("insert into " + customers);
            int orderDdl = sql.indexOf("CREATE TABLE orders");
            int orderData = sql.indexOf("insert into " + orders);
            int firstIndex = sql.indexOf("CREATE INDEX");
            int trigger = sql.indexOf("CREATE TRIGGER");
            Assert.assertTrue(customerDdl >= 0 && customerDdl < orderDdl
                            && orderDdl < customerData && customerData < orderData,
                    "all table DDL is written before any table data");
            Assert.assertTrue(orderData < firstIndex && firstIndex < trigger,
                    "all indexes and triggers follow every INSERT");
            Assert.assertContains(sql, "'138****5678'", "phone masking is applied to generated INSERTs");
            Assert.assertNotContains(sql, "13812345678", "original phone value is not exported");
            Assert.assertNotContains(sql, "Alice", "name masking is applied");
            Assert.assertNotContains(sql, "secret", "NULL mask clears configured string column");
            Assert.assertContains(sql, "NULL);", "masked NULL value is written as SQL NULL");
        }
    }

    @Test
    public void writeFromQueryStreamsIntoExistingWriterWithoutClosingIt() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE \"dept\" (id INTEGER, name VARCHAR(50), memo VARCHAR(50), body BLOB)");
                st.execute("INSERT INTO \"dept\" VALUES (1, '研发''部', 'note1', x'0102')");
                st.execute("INSERT INTO \"dept\" VALUES (2, 'O''Brien, Inc.', 'plain', NULL)");
            }

            Connect connect = new Connect();
            connect.setDbtype("SQLITE");
            String exportTable = SqlIdentifierUtil.qualifiedTable(connect, null, "dept");
            List<ColumnsInfo> columns = List.of(
                    column("id", "INTEGER", 10),
                    column("name", "VARCHAR", 50),
                    column("memo", "VARCHAR", 50),
                    column("body", "BLOB", 0));
            String selectSql = "select * from " + exportTable;
            java.util.Set<String> lobNullColumns = TableDataTransferHandler.lobNullColumnNames(columns);

            TrackingWriter writer = new TrackingWriter();
            TableDdlDataExportHandler.writeDdlSection(writer, "CREATE TABLE dept (id int, body BLOB)");
            AtomicLong lastDone = new AtomicLong(-1);
            long rows = SqlInsertWriter.writeFromQuery(
                    conn,
                    selectSql,
                    writer,
                    -1,
                    (done, total) -> {
                        lastDone.set(done);
                        Assert.assertTrue(total > 0, "count query provides positive total rows");
                    },
                    null,
                    exportTable,
                    null,
                    DataMaskConfig.none(),
                    lobNullColumns
            );

            String output = writer.toString();
            Assert.assertEquals(2L, rows, "two rows exported");
            Assert.assertEquals(2L, lastDone.get(), "progress callback reports completed rows");
            Assert.assertFalse(writer.closed, "writer is not closed by writeFromQuery");
            Assert.assertTrue(output.startsWith("CREATE TABLE dept (id int, body BLOB);\n\n"),
                    "inserts appended after existing DDL text");
            Assert.assertNotContains(output, "base64:", "LOB content is not read or encoded into SQL");
            Assert.assertContains(output,
                    "insert into " + exportTable + " values(1, '研发''部', 'note1', NULL);",
                    "LOB column written as positional NULL without insert column list");
            Assert.assertContains(output,
                    "insert into " + exportTable + " values(2, 'O''Brien, Inc.', 'plain', NULL);",
                    "second row literal formatting with LOB NULL");
        }
    }

    @Test
    public void sqlExportWritesGbase8sTextAndByteAsNull() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE gbase_lob (id INTEGER, doc TEXT, payload BYTE)");
                st.execute("INSERT INTO gbase_lob VALUES (1, 'secret-text', x'0102')");
            }
            List<ColumnsInfo> columns = List.of(
                    column("id", "INTEGER", 10),
                    column("doc", "TEXT", 32767),
                    column("payload", "BYTE", 32767));
            java.util.Set<String> lobNullColumns = TableDataTransferHandler.lobNullColumnNames(columns);
            StringWriter out = new StringWriter();

            long rows = SqlInsertWriter.writeFromQuery(
                    conn,
                    "select * from gbase_lob",
                    out,
                    1,
                    null,
                    null,
                    "gbase_lob",
                    null,
                    DataMaskConfig.none(),
                    lobNullColumns);

            Assert.assertEquals(1L, rows, "one row exported");
            Assert.assertContains(out.toString(), "insert into gbase_lob values(1, NULL, NULL);",
                    "GBase 8s TEXT and BYTE are written as positional NULL values");
            Assert.assertNotContains(out.toString(), "secret-text", "TEXT content is not inlined into SQL");
            Assert.assertNotContains(out.toString(), "base64:", "BYTE content is not encoded into SQL");
        }
    }

    @Test
    public void sqlExportUsesTypedMaskRulesForNumberDateAndNull() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE mask_types (id INTEGER, birthday DATE, note VARCHAR(100))");
                st.execute("INSERT INTO mask_types VALUES (7, '2020-01-01', 'secret')");
            }
            DataMaskConfig maskConfig = new DataMaskConfig(java.util.Map.of(
                    "id", new DataMaskSpec(DataMaskRule.RANDOM_NUMBER, ""),
                    "birthday", new DataMaskSpec(DataMaskRule.RANDOM_DATE, ""),
                    "note", new DataMaskSpec(DataMaskRule.NULL, "")));
            StringWriter out = new StringWriter();

            SqlInsertWriter.writeFromQuery(
                    conn,
                    "select * from mask_types",
                    out,
                    1,
                    null,
                    null,
                    "mask_types",
                    null,
                    maskConfig,
                    null);

            String sql = out.toString();
            Assert.assertTrue(sql.matches(
                            "insert into mask_types values\\([1-9]\\d{0,8}, '\\d{4}-\\d{2}-\\d{2}', NULL\\);\\n"),
                    "random number is unquoted, random date is quoted, and NULL rule writes SQL NULL: " + sql);
            Assert.assertNotContains(sql, "secret", "string value is cleared by NULL rule");
        }
    }

    @Test
    public void exportedDdlAndDataScriptReplaysIntoFreshDatabase() throws Exception {
        try (Connection src = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            String ddl;
            try (Statement st = src.createStatement()) {
                st.execute("CREATE TABLE dept (id INTEGER PRIMARY KEY, name VARCHAR(60), score REAL, attachment BLOB)");
                st.execute("INSERT INTO dept VALUES (1, '研发部', 95.5, x'CAFE')");
                st.execute("INSERT INTO dept VALUES (2, 'O''Brien', NULL, x'0102')");
                st.execute("INSERT INTO dept VALUES (3, NULL, 0, NULL)");
            }
            try (Statement st = src.createStatement();
                 ResultSet rs = st.executeQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='dept'")) {
                Assert.assertTrue(rs.next(), "table DDL exists in sqlite_master");
                ddl = rs.getString(1);
            }

            Connect connect = new Connect();
            connect.setDbtype("SQLITE");
            String exportTable = SqlIdentifierUtil.qualifiedTable(connect, null, "dept");
            List<ColumnsInfo> columns = List.of(
                    column("id", "INTEGER", 10),
                    column("name", "VARCHAR", 60),
                    column("score", "REAL", 8),
                    column("attachment", "BLOB", 0));
            StringWriter script = new StringWriter();
            TableDdlDataExportHandler.writeDdlSection(script, ddl);
            long written = SqlInsertWriter.writeFromQuery(
                    src, "select * from " + exportTable, script, 3, null, null, exportTable, null,
                    DataMaskConfig.none(), TableDataTransferHandler.lobNullColumnNames(columns));
            Assert.assertEquals(3L, written, "three rows written to script");

            String text = script.toString();
            Assert.assertTrue(text.indexOf("CREATE TABLE") < text.indexOf("insert into"),
                    "DDL comes before INSERT statements");
            Assert.assertNotContains(text, "base64:", "LOB bytes not exported in INSERT statements");

            try (Connection dst = DriverManager.getConnection("jdbc:sqlite::memory:");
                 Statement st = dst.createStatement()) {
                for (String part : text.split(";")) {
                    String sql = part.strip();
                    if (!sql.isEmpty()) {
                        st.execute(sql);
                    }
                }
                List<List<String>> rows = new ArrayList<>();
                try (ResultSet rs = st.executeQuery("SELECT id, name, score, attachment FROM dept ORDER BY id")) {
                    while (rs.next()) {
                        List<String> row = new ArrayList<>();
                        row.add(String.valueOf(rs.getInt(1)));
                        row.add(rs.getString(2) == null ? "<NULL>" : rs.getString(2));
                        row.add(rs.getString(3) == null ? "<NULL>" : rs.getString(3));
                        row.add(rs.getObject(4) == null ? "<NULL>" : "<NOT_NULL>");
                        rows.add(row);
                    }
                }
                Assert.assertEquals(3, rows.size(), "replayed table has three rows");
                Assert.assertEquals(List.of("1", "研发部", "95.5", "<NULL>"), rows.get(0),
                        "row 1 values preserved and LOB column set to NULL");
                Assert.assertEquals(List.of("2", "O'Brien", "<NULL>", "<NULL>"), rows.get(1),
                        "row 2 values preserved");
                Assert.assertEquals(List.of("3", "<NULL>", "0.0", "<NULL>"), rows.get(2),
                        "row 3 values preserved");
            }
        }
    }

    @Test
    public void writeFromQueryHonoursCancellationChecker() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE t (id INTEGER)");
            st.execute("INSERT INTO t VALUES (1)");
            StringWriter out = new StringWriter();
            boolean cancelled = false;
            try {
                SqlInsertWriter.writeFromQuery(conn, "select * from t", out, 1, null, () -> true,
                        "t", null, null);
            } catch (CancellationException e) {
                cancelled = true;
            }
            Assert.assertTrue(cancelled, "CancellationException thrown when cancel checker returns true");
        }
    }

    @Test
    public void moveReplacingOverwritesExistingTarget() throws Exception {
        Path dir = Files.createTempDirectory("dbboys-table-export-test");
        try {
            Path source = dir.resolve("out.sql.download");
            Path target = dir.resolve("out.sql");
            Files.writeString(source, "new script", StandardCharsets.UTF_8);
            Files.writeString(target, "old script", StandardCharsets.UTF_8);

            TableDdlDataExportHandler.moveReplacing(source, target);

            Assert.assertEquals("new script", Files.readString(target, StandardCharsets.UTF_8),
                    "target replaced with exported content");
            Assert.assertFalse(Files.exists(source), "temporary source moved away");
        } finally {
            try (var stream = Files.list(dir)) {
                for (Path p : stream.toList()) {
                    Files.deleteIfExists(p);
                }
            }
            Files.deleteIfExists(dir);
        }
    }

    @Test
    public void menuItemKeyIsLocalizedInAllBundles() {
        Locale original = I18n.getLocale();
        try {
            I18n.setLocale(Locale.CHINA);
            Assert.assertEquals("导出SQL脚本",
                    I18n.t("metadata.menu.export_table_ddl_data"), "zh_CN menu text");

            I18n.setLocale(Locale.TRADITIONAL_CHINESE);
            Assert.assertEquals("匯出SQL腳本",
                    I18n.t("metadata.menu.export_table_ddl_data"), "zh_TW menu text");

            I18n.setLocale(Locale.ENGLISH);
            Assert.assertEquals("Export SQL Script",
                    I18n.t("metadata.menu.export_table_ddl_data"), "en menu text");
        } finally {
            I18n.setLocale(original);
        }
    }

    @Test
    public void lobCheckAndLossMessagesLocalizedInAllBundles() {
        Locale original = I18n.getLocale();
        try {
            I18n.setLocale(Locale.CHINA);
            Assert.assertEquals("正在检查是否包含大对象...",
                    I18n.t("metadata.export.lob_check.checking"), "zh_CN checking message");
            Assert.assertEquals("当前导出的部分表包含大对象，为保证导出SQL的通用性，大对象数据列将会被置空，是否需要继续导出为SQL脚本？",
                    I18n.t("metadata.export.confirm.lob_loss_sql"), "zh_CN LOB loss message");

            I18n.setLocale(Locale.TRADITIONAL_CHINESE);
            Assert.assertEquals("正在檢查是否包含大物件...",
                    I18n.t("metadata.export.lob_check.checking"), "zh_TW checking message");
            Assert.assertTrue(I18n.t("metadata.export.confirm.lob_loss_sql").contains("置空"),
                    "zh_TW LOB loss message");

            I18n.setLocale(Locale.ENGLISH);
            Assert.assertEquals("Checking for large objects...",
                    I18n.t("metadata.export.lob_check.checking"), "en checking message");
            Assert.assertEquals("Some of the tables being exported contain large objects. To ensure SQL portability, large object data columns will be set to NULL. Do you want to continue exporting as a SQL script?",
                    I18n.t("metadata.export.confirm.lob_loss_sql"), "en LOB loss message");
        } finally {
            I18n.setLocale(original);
        }
    }

    @Test
    public void containsLargeObjectsReflectsLobColumnPlans() {
        Connect connect = new Connect();
        connect.setDbtype("SQLITE");
        TableDdlDataExportHandler.TableExportPlan noLob = new TableDdlDataExportHandler.TableExportPlan(
                new Table("plain_t"), null, connect, connect, "plain_t", Set.of(), 1);
        TableDdlDataExportHandler.TableExportPlan withLob = new TableDdlDataExportHandler.TableExportPlan(
                new Table("lob_t"), null, connect, connect, "lob_t", Set.of("ATTACHMENT"), 1);

        Assert.assertFalse(TableDdlDataExportHandler.containsLargeObjects(null), "null plans have no LOB");
        Assert.assertFalse(TableDdlDataExportHandler.containsLargeObjects(List.of()), "empty plans have no LOB");
        Assert.assertFalse(TableDdlDataExportHandler.containsLargeObjects(List.of(noLob)),
                "non-LOB table alone does not trigger LOB prompt");
        Assert.assertTrue(TableDdlDataExportHandler.containsLargeObjects(List.of(noLob, withLob)),
                "any table with LOB columns triggers LOB prompt");
    }

    @Test
    public void postDdlSectionWritesRawTriggerTextWithoutAddingSemicolon() throws Exception {
        StringWriter blankOut = new StringWriter();
        TableDdlDataExportHandler.writePostDdlSection(blankOut, null);
        TableDdlDataExportHandler.writePostDdlSection(blankOut, "  \n");
        Assert.assertEquals("", blankOut.toString(), "blank post DDL writes nothing");

        StringWriter oracleOut = new StringWriter();
        TableDdlDataExportHandler.writePostDdlSection(
                oracleOut, "CREATE TRIGGER trg AFTER INSERT ON t BEGIN NULL; END;\n/\n");
        Assert.assertEquals("\nCREATE TRIGGER trg AFTER INSERT ON t BEGIN NULL; END;\n/\n",
                oracleOut.toString(), "Oracle slash-terminated trigger written verbatim");

        StringWriter mysqlOut = new StringWriter();
        TableDdlDataExportHandler.writePostDdlSection(mysqlOut,
                "DELIMITER $$\nCREATE TRIGGER trg AFTER INSERT ON t FOR EACH ROW SET @a = 1\n$$\nDELIMITER ;");
        Assert.assertTrue(mysqlOut.toString().endsWith("DELIMITER ;\n"),
                "MySQL DELIMITER block keeps trailing delimiter reset");
        Assert.assertNotContains(mysqlOut.toString(), "$$;", "no semicolon appended after custom delimiter");
    }

    @Test
    public void sqliteTriggersDeferredAfterInsertDoNotFireDuringReplay() throws Exception {
        try (Connection src = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = src.createStatement()) {
                st.execute("CREATE TABLE parent (id INTEGER PRIMARY KEY)");
                st.execute("INSERT INTO parent VALUES (10)");
                st.execute("CREATE TABLE item (id INTEGER PRIMARY KEY, pid INTEGER REFERENCES parent(id), name VARCHAR(30))");
                st.execute("CREATE INDEX idx_item_name ON item(name)");
                st.execute("CREATE TABLE trigger_log (note VARCHAR(50))");
                st.execute("CREATE TRIGGER trg_item AFTER INSERT ON item "
                        + "BEGIN INSERT INTO trigger_log(note) VALUES ('fired:' || NEW.name); END");
                st.execute("INSERT INTO item VALUES (1, 10, 'alpha')");
                st.execute("INSERT INTO item VALUES (2, 10, 'beta')");
            }

            SqliteDdlRepository repo = new SqliteDdlRepository();
            DdlRepository.TableDdlParts rawParts = repo.printTableDdlParts(src, "item");
            TableDataDdlSplitter.Parts parts = TableDataDdlSplitter.splitForExport(
                    "SQLITE", rawParts.preDataSql(), rawParts.postDataSql());
            Assert.assertContains(parts.preDataSql(), "CREATE TABLE item", "pre keeps CREATE TABLE");
            Assert.assertContains(parts.preDataSql(), "REFERENCES parent(id)", "foreign key stays in pre DDL");
            Assert.assertNotContains(parts.preDataSql(), "idx_item_name", "index moved out of pre DDL");
            Assert.assertNotContains(parts.preDataSql(), "CREATE TRIGGER", "trigger removed from pre DDL");
            Assert.assertContains(parts.postDataSql(), "idx_item_name", "index moved to post DDL");
            Assert.assertContains(parts.postDataSql(), "CREATE TRIGGER trg_item", "trigger moved to post DDL");
            Assert.assertTrue(parts.postDataSql().indexOf("idx_item_name")
                            < parts.postDataSql().indexOf("CREATE TRIGGER trg_item"),
                    "post index precedes trigger like database export post order");
            Assert.assertContains(repo.printTableWithDependencies(src, "item"), "CREATE TRIGGER trg_item",
                    "view-DDL method still includes triggers");
            Assert.assertEquals("", repo.printTableDdlParts(src, "parent").postDataSql(),
                    "table without standalone indexes or triggers has empty post DDL");

            Connect connect = new Connect();
            connect.setDbtype("SQLITE");
            String exportTable = SqlIdentifierUtil.qualifiedTable(connect, null, "item");
            StringWriter script = new StringWriter();
            TableDdlDataExportHandler.writeDdlSection(script, parts.preDataSql());
            long rows = SqlInsertWriter.writeFromQuery(src, "select * from " + exportTable, script, 2,
                    null, null, exportTable, null, DataMaskConfig.none(), null);
            TableDdlDataExportHandler.writePostDdlSection(script, parts.postDataSql());
            Assert.assertEquals(2L, rows, "two rows exported");

            String text = script.toString();
            int ddlPos = text.indexOf("CREATE TABLE item");
            int insertPos = text.indexOf("insert into");
            int indexPos = text.indexOf("CREATE INDEX idx_item_name");
            int triggerPos = text.indexOf("CREATE TRIGGER trg_item");
            Assert.assertTrue(ddlPos >= 0 && insertPos > ddlPos && indexPos > insertPos && triggerPos > indexPos,
                    "expected order CREATE TABLE -> INSERT -> CREATE INDEX -> CREATE TRIGGER");

            try (Connection dst = DriverManager.getConnection("jdbc:sqlite::memory:")) {
                try (Statement st = dst.createStatement()) {
                    st.execute("PRAGMA foreign_keys = ON");
                    st.execute("CREATE TABLE parent (id INTEGER PRIMARY KEY)");
                    st.execute("INSERT INTO parent VALUES (10)");
                    st.execute("CREATE TABLE trigger_log (note VARCHAR(50))");
                }
                replaySqliteScript(dst, text);

                try (Statement st = dst.createStatement()) {
                    Assert.assertEquals(2, queryInt(st, "SELECT COUNT(*) FROM item"),
                            "replayed item row count");
                    Assert.assertEquals(0, queryInt(st, "SELECT COUNT(*) FROM trigger_log"),
                            "deferred trigger did not fire while inserting exported rows");
                    Assert.assertEquals(1, queryInt(st,
                            "SELECT COUNT(*) FROM sqlite_master WHERE type='trigger' AND name='trg_item'"),
                            "trigger exists after replay");
                    Assert.assertEquals(1, queryInt(st,
                            "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='idx_item_name'"),
                            "index exists after replay");
                    Assert.assertEquals(0, queryInt(st, "SELECT COUNT(*) FROM pragma_foreign_key_check"),
                            "foreign key constraint satisfied and still enforced");

                    st.execute("INSERT INTO item VALUES (3, 10, 'gamma')");
                    Assert.assertEquals(1, queryInt(st, "SELECT COUNT(*) FROM trigger_log"),
                            "deferred trigger fires normally for new inserts after replay");
                }
            }
        }
    }

    @Test
    public void groupPlanIndicesBySessionGroupsSameSchemaAndKeepsSelectionOrder() {
        Connect sharedMeta = new Connect();
        sharedMeta.setId(7);
        sharedMeta.setDbtype("ORACLE");
        Connect otherMeta = new Connect();
        otherMeta.setId(8);
        otherMeta.setDbtype("ORACLE");
        Database dbA = new Database("dbA");
        Database dbB = new Database("dbB");

        List<TableDdlDataExportHandler.TableExportPlan> plans = List.of(
                plan("t1", sharedMeta, dbA),
                plan("t2", otherMeta, dbA),
                plan("t3", sharedMeta, dbB),
                plan("t4", sharedMeta, dbA));

        List<List<Integer>> groups = TableDdlDataExportHandler.groupPlanIndicesBySession(plans);

        Assert.assertEquals(3, groups.size(), "different connection or schema forms separate groups");
        Assert.assertEquals(List.of(0, 3), groups.get(0),
                "same meta connection and database grouped together in first-seen order");
        Assert.assertEquals(List.of(1), groups.get(1), "second group keeps original index");
        Assert.assertEquals(List.of(2), groups.get(2), "third group keeps original index");
    }

    @Test
    public void insertTargetOmitsSchemaQualifierWhileSelectKeepsIt() throws Exception {
        Connect pg = new Connect();
        pg.setDbtype("POSTGRESQL");
        Table pgTable = new Table("item");
        pgTable.setTableOwner("app_schema");
        TableDdlDataExportHandler.TableExportPlan pgPlan = new TableDdlDataExportHandler.TableExportPlan(
                pgTable, null, pg, pg,
                SqlIdentifierUtil.qualifiedTable(pg, pgTable.getTableOwner(), pgTable.getName()),
                Set.of(), -1);
        Assert.assertEquals("select * from \"app_schema\".\"item\"", pgPlan.selectSql(),
                "PG source select keeps schema qualifier");
        Assert.assertEquals("\"item\"", pgPlan.insertTableName(),
                "PG insert target omits schema qualifier");

        Connect oracle = new Connect();
        oracle.setDbtype("ORACLE");
        Table oracleTable = new Table("item");
        oracleTable.setTableOwner("app_schema");
        TableDdlDataExportHandler.TableExportPlan oraclePlan =
                new TableDdlDataExportHandler.TableExportPlan(
                        oracleTable, null, oracle, oracle,
                        SqlIdentifierUtil.qualifiedTable(
                                oracle, oracleTable.getTableOwner(), oracleTable.getName()),
                        Set.of(), -1);
        Assert.assertEquals("select * from \"app_schema\".\"item\"", oraclePlan.selectSql(),
                "Oracle source select keeps schema qualifier");
        Assert.assertEquals("\"item\"", oraclePlan.insertTableName(),
                "Oracle insert target omits schema qualifier");

        Connect mysql = new Connect();
        mysql.setDbtype("MYSQL");
        Table mysqlTable = new Table("order_log");
        mysqlTable.setTableOwner("biz");
        TableDdlDataExportHandler.TableExportPlan mysqlPlan =
                new TableDdlDataExportHandler.TableExportPlan(
                        mysqlTable, null, mysql, mysql,
                        SqlIdentifierUtil.qualifiedTable(mysql, "biz", "order_log"),
                        Set.of(), -1);
        Assert.assertEquals("select * from `biz`.`order_log`", mysqlPlan.selectSql(),
                "MySQL source select keeps schema qualifier");
        Assert.assertEquals("`order_log`", mysqlPlan.insertTableName(),
                "MySQL insert target omits schema qualifier");

        Connect sqlserver = new Connect();
        sqlserver.setDbtype("SQLSERVER");
        Assert.assertEquals("[item]", new TableDdlDataExportHandler.TableExportPlan(
                pgTable, null, sqlserver, sqlserver, "x", Set.of(), -1).insertTableName(),
                "SQL Server insert target omits schema qualifier");

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE dept (id INTEGER, name VARCHAR(20))");
                st.execute("INSERT INTO dept VALUES (1, '研发')");
            }
            Connect sqlite = new Connect();
            sqlite.setDbtype("SQLITE");
            Table dept = new Table("dept");
            dept.setTableOwner("main");
            TableDdlDataExportHandler.TableExportPlan plan =
                    new TableDdlDataExportHandler.TableExportPlan(
                            dept, null, sqlite, sqlite, "\"main\".\"dept\"", Set.of(), 1);
            StringWriter out = new StringWriter();
            long rows = TableDdlDataExportHandler.writeTableData(
                    conn, out, plan, DataMaskConfig.none(), null, null);
            Assert.assertEquals(1L, rows, "qualified source select reads the row");
            Assert.assertEquals("insert into \"dept\" values(1, '研发');\n", out.toString().strip() + "\n",
                    "generated INSERT target omits main schema qualifier");
        }
    }

    @Test
    public void generatedColumnPlanWritesExplicitInsertColumns() throws Exception {
        Connect sqlite = new Connect();
        sqlite.setDbtype("SQLITE");
        Table sourceTable = new Table("source");
        TableDdlDataExportHandler.TableExportPlan plan =
                new TableDdlDataExportHandler.TableExportPlan(
                        sourceTable, null, sqlite, sqlite, "\"main\".\"source\"",
                        Set.of(), 1, List.of("base"));

        try (Connection source = DriverManager.getConnection("jdbc:sqlite::memory:");
             Connection target = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement sourceSt = source.createStatement();
             Statement targetSt = target.createStatement()) {
            sourceSt.execute("CREATE TABLE source (base INTEGER, doubled INTEGER)");
            sourceSt.execute("INSERT INTO source VALUES (10, 999)");
            targetSt.execute("CREATE TABLE source (base INTEGER, "
                    + "doubled INTEGER GENERATED ALWAYS AS (base * 2) STORED)");

            StringWriter out = new StringWriter();
            long rows = TableDdlDataExportHandler.writeTableData(
                    source, out, plan, DataMaskConfig.none(), null, null);
            Assert.assertEquals(1L, rows, "one row exported");
            Assert.assertEquals("insert into \"source\" (\"base\") values(10);\n",
                    out.toString(), "generated column table uses explicit INSERT columns");
            targetSt.execute(out.toString());
            try (ResultSet rs = targetSt.executeQuery("SELECT base, doubled FROM source")) {
                Assert.assertTrue(rs.next(), "row imported into generated-column target");
                Assert.assertEquals(10, rs.getInt("base"), "base column imported");
                Assert.assertEquals(20, rs.getInt("doubled"), "target database recomputes generated column");
            }
        }
    }

    private static TableDdlDataExportHandler.TableExportPlan plan(
            String tableName, Connect metaConnect, Database database) {
        Connect dataConnect = new Connect(metaConnect);
        return new TableDdlDataExportHandler.TableExportPlan(
                new Table(tableName), database, metaConnect, dataConnect,
                tableName, Set.of(), -1);
    }

    private static void replaySqliteScript(Connection target, String scriptText) throws Exception {
        SqlParser parser = new SqliteSqlParser();
        Sql[] current = {new Sql()};
        try (Statement st = target.createStatement()) {
            SqlParserUtil.forEachSegment(scriptText, segment -> {
                String remaining = segment.getText();
                while (remaining != null && !remaining.isBlank()) {
                    current[0] = parser.modifySql(current[0], remaining);
                    if (!current[0].getSqlEnd()) {
                        break;
                    }
                    String statement = current[0].getSqlstr().trim();
                    if (SqlParserUtil.isExecutableStatement(statement)) {
                        st.execute(statement);
                    }
                    remaining = current[0].getSqlRemainder();
                    current[0] = new Sql();
                }
                return true;
            });
        }
        String remainingStatement = current[0].getSqlstr();
        if (SqlParserUtil.isExecutableStatement(remainingStatement)) {
            try (Statement st = target.createStatement()) {
                st.execute(remainingStatement.trim());
            }
        }
    }

    private static int queryInt(Statement st, String sql) throws Exception {
        try (ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    @Test
    public void qualifyTableForLobCheckOnlyPrefixesSchemaOnSchemaQualifyingDialects() {
        Assert.assertEquals("dbo.t1",
                DatabaseSqlScriptExportHandler.qualifyTableForLobCheck(
                        new com.dbboys.dialect.sqlserver.SqlserverDialect(), new com.dbboys.model.Schema("dbo"), "t1"),
                "SQL Server schema node prefixes schema name");
        Assert.assertEquals("t1",
                DatabaseSqlScriptExportHandler.qualifyTableForLobCheck(
                        new com.dbboys.dialect.postgresql.PostgresqlDialect(), new com.dbboys.model.Schema("app"), "t1"),
                "PG relies on session search_path with bare table name");
        Assert.assertEquals("t1",
                DatabaseSqlScriptExportHandler.qualifyTableForLobCheck(
                        new com.dbboys.dialect.mysql.MysqlDialect(), new Database("testdb"), "t1"),
                "MySQL database node uses bare table name on target catalog connection");
    }

    private static ColumnsInfo column(String name, String type, int length) {
        ColumnsInfo column = new ColumnsInfo();
        column.setColName(name);
        column.setColType(type);
        column.setColLength(length);
        return column;
    }

    private static final class TrackingWriter extends Writer {
        private final StringWriter delegate = new StringWriter();
        private boolean closed;

        @Override
        public void write(char[] cbuf, int off, int len) throws IOException {
            if (closed) {
                throw new IOException("writer already closed");
            }
            delegate.write(cbuf, off, len);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public String toString() {
            return delegate.toString();
        }
    }
}
