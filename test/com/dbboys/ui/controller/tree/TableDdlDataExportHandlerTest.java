package com.dbboys.ui.controller.tree;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.SqlInsertWriter;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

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
    public void writeFromQueryStreamsIntoExistingWriterWithoutClosingIt() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE \"dept\" (id INTEGER, name VARCHAR(50), memo VARCHAR(50), body BLOB)");
                st.execute("INSERT INTO \"dept\" VALUES (1, '研发''部', NULL, x'0102')");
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
            TableDataTransferHandler.SqlExportProjection projection =
                    TableDataTransferHandler.buildSqlExportProjection(columns, connect, exportTable);

            TrackingWriter writer = new TrackingWriter();
            TableDdlDataExportHandler.writeDdlSection(writer, "CREATE TABLE dept (id int)");
            AtomicLong lastDone = new AtomicLong(-1);
            long rows = SqlInsertWriter.writeFromQuery(
                    conn,
                    projection.selectSql(),
                    writer,
                    -1,
                    (done, total) -> {
                        lastDone.set(done);
                        Assert.assertTrue(total > 0, "count query provides positive total rows");
                    },
                    null,
                    projection.insertTableName(),
                    projection.insertColumnsSql(),
                    DataMaskConfig.none()
            );

            String output = writer.toString();
            Assert.assertEquals(2L, rows, "two rows exported");
            Assert.assertEquals(2L, lastDone.get(), "progress callback reports completed rows");
            Assert.assertFalse(writer.closed, "writer is not closed by writeSqlInserts");
            Assert.assertTrue(output.startsWith("CREATE TABLE dept (id int);\n\n"),
                    "inserts appended after existing DDL text");
            Assert.assertNotContains(output, "body", "LOB column omitted from select and insert");
            Assert.assertContains(output,
                    "insert into " + exportTable + " (\"id\", \"name\", \"memo\") values(1, '研发''部', NULL);",
                    "numeric, quote-escaped string and NULL literal formatting");
            Assert.assertContains(output, "values(2, 'O''Brien, Inc.', 'plain');", "second row literal formatting");
        }
    }

    @Test
    public void exportedDdlAndDataScriptReplaysIntoFreshDatabase() throws Exception {
        try (Connection src = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            String ddl;
            try (Statement st = src.createStatement()) {
                st.execute("CREATE TABLE dept (id INTEGER PRIMARY KEY, name VARCHAR(60), score REAL)");
                st.execute("INSERT INTO dept VALUES (1, '研发部', 95.5)");
                st.execute("INSERT INTO dept VALUES (2, 'O''Brien', NULL)");
                st.execute("INSERT INTO dept VALUES (3, NULL, 0)");
            }
            try (Statement st = src.createStatement();
                 ResultSet rs = st.executeQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name='dept'")) {
                Assert.assertTrue(rs.next(), "table DDL exists in sqlite_master");
                ddl = rs.getString(1);
            }

            Connect connect = new Connect();
            connect.setDbtype("SQLITE");
            String exportTable = SqlIdentifierUtil.qualifiedTable(connect, null, "dept");
            StringWriter script = new StringWriter();
            TableDdlDataExportHandler.writeDdlSection(script, ddl);
            long written = SqlInsertWriter.writeFromQuery(
                    src, "select * from " + exportTable, script, 3, null, null, exportTable, null, null);
            Assert.assertEquals(3L, written, "three rows written to script");

            String text = script.toString();
            Assert.assertTrue(text.indexOf("CREATE TABLE") < text.indexOf("insert into"),
                    "DDL comes before INSERT statements");

            try (Connection dst = DriverManager.getConnection("jdbc:sqlite::memory:");
                 Statement st = dst.createStatement()) {
                for (String part : text.split(";")) {
                    String sql = part.strip();
                    if (!sql.isEmpty()) {
                        st.execute(sql);
                    }
                }
                List<List<String>> rows = new ArrayList<>();
                try (ResultSet rs = st.executeQuery("SELECT id, name, score FROM dept ORDER BY id")) {
                    while (rs.next()) {
                        rows.add(List.of(
                                String.valueOf(rs.getInt(1)),
                                rs.getString(2) == null ? "<NULL>" : rs.getString(2),
                                rs.getString(3) == null ? "<NULL>" : rs.getString(3)));
                    }
                }
                Assert.assertEquals(3, rows.size(), "replayed table has three rows");
                Assert.assertEquals(List.of("1", "研发部", "95.5"), rows.get(0), "row 1 values preserved");
                Assert.assertEquals(List.of("2", "O'Brien", "<NULL>"), rows.get(1), "row 2 values preserved");
                Assert.assertEquals(List.of("3", "<NULL>", "0.0"), rows.get(2), "row 3 values preserved");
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
            Assert.assertEquals("导出为SQL脚本",
                    I18n.t("metadata.menu.export_table_ddl_data"), "zh_CN menu text");

            I18n.setLocale(Locale.TRADITIONAL_CHINESE);
            Assert.assertEquals("匯出為SQL腳本",
                    I18n.t("metadata.menu.export_table_ddl_data"), "zh_TW menu text");

            I18n.setLocale(Locale.ENGLISH);
            Assert.assertEquals("Export as SQL Script",
                    I18n.t("metadata.menu.export_table_ddl_data"), "en menu text");
        } finally {
            I18n.setLocale(original);
        }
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
