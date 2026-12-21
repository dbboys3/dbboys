package com.dbboys.ui.dialog;

import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.DataMaskRule;
import com.dbboys.service.export.DataMaskSpec;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.File;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

public class XlsxExportWriterTest {

    private static final String[] LABELS = {"id", "real_name", "phone", "amount", "big_id", "payload", "memo", "doc_text"};
    private static final String[] TYPES = {"NUMBER", "VARCHAR2", "VARCHAR2", "DECIMAL", "NUMBER", "BLOB", "VARCHAR2", "CLOB"};

    @Test
    public void writesValidXlsxWithHeaderTypesAndAppliedMasking() throws Exception {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{new BigDecimal("1"), "张三", "13812345678", new BigDecimal("12.50"),
                new BigDecimal("123456789012345678"), new byte[]{1, 2, 3}, "abcdef", "大对象原始内容"});
        rows.add(new Object[]{new BigDecimal("2"), null, "13900001111", null, null, null, "normal", "第二个大对象"});

        Map<String, DataMaskSpec> rules = new HashMap<>();
        rules.put("REAL_NAME", new DataMaskSpec(DataMaskRule.NAME, ""));
        rules.put("phone", new DataMaskSpec(DataMaskRule.PHONE, ""));
        rules.put("memo", new DataMaskSpec(DataMaskRule.PARTIAL, "2,2"));
        rules.put("doc_text", new DataMaskSpec(DataMaskRule.PHONE, ""));
        DataMaskConfig maskConfig = new DataMaskConfig(rules);

        File out = File.createTempFile("dbboys-export-test-", ".xlsx");
        try {
            List<Long> progress = new ArrayList<>();
            ResultSet rs = mockResultSet(rows);
            boolean ok = XlsxExportWriter.writeXlsx(rs, rs.getMetaData(), out, "Sheet1", 2L,
                    (done, total) -> progress.add(done), () -> false, maskConfig);
            Assert.assertTrue(ok, "xlsx write returns true");
            Assert.assertFalse(new File(out.getAbsolutePath() + ".xlsx.tmp").exists(), "temp file cleaned after move");

            try (InputStream in = Files.newInputStream(out.toPath()); XSSFWorkbook wb = new XSSFWorkbook(in)) {
                Assert.assertEquals(1, wb.getNumberOfSheets(), "one sheet written");
                var sheet = wb.getSheetAt(0);
                Assert.assertEquals("Sheet1", sheet.getSheetName(), "sheet name applied");
                Assert.assertEquals(2, sheet.getLastRowNum(), "header + 2 data rows");

                Row header = sheet.getRow(0);
                for (int i = 0; i < LABELS.length; i++) {
                    Assert.assertEquals(LABELS[i], header.getCell(i).getStringCellValue(), "header col " + i);
                }

                Row r1 = sheet.getRow(1);
                Assert.assertEquals(CellType.NUMERIC, r1.getCell(0).getCellType(), "id written as numeric cell");
                Assert.assertEquals(1.0, r1.getCell(0).getNumericCellValue(), "id numeric value");
                Assert.assertEquals("张*", r1.getCell(1).getStringCellValue(), "name rule replaces removed char with star in xlsx");
                Assert.assertEquals("138****5678", r1.getCell(2).getStringCellValue(), "phone middle 4 digits replaced by stars in xlsx");
                Assert.assertEquals(12.5, r1.getCell(3).getNumericCellValue(), "decimal numeric value");
                Assert.assertEquals(CellType.STRING, r1.getCell(4).getCellType(), "long 18-digit id kept as string to avoid precision loss");
                Assert.assertEquals("123456789012345678", r1.getCell(4).getStringCellValue(), "exact big number text");
                Assert.assertEquals("base64:AQID", r1.getCell(5).getStringCellValue(), "blob base64 convention");
                Assert.assertEquals("ab**ef", r1.getCell(6).getStringCellValue(), "memo partial mask replaces 2 middle chars with 2 stars");
                Assert.assertEquals("大对象原始内容", r1.getCell(7).getStringCellValue(), "CLOB column never masked even with rule configured");

                Row r2 = sheet.getRow(2);
                Assert.assertTrue(r2.getCell(1) == null || r2.getCell(1).getCellType() == CellType.BLANK
                        || r2.getCell(1).getStringCellValue().isEmpty(), "NULL name stays blank after mask");
                Assert.assertEquals("no**al", r2.getCell(6).getStringCellValue(), "non-null second row partial masked with stars per removed char");
            }
            Assert.assertEquals(List.of(1L, 2L), progress, "progress callback reports each row");
        } finally {
            out.delete();
        }
    }

    @Test
    public void unmaskedExportKeepsRawValuesAndTruncatesExcelCellLimit() throws Exception {
        List<Object[]> rows = List.<Object[]>of(new Object[]{new BigDecimal("5"), "张三", "13812345678", new BigDecimal("1"),
                new BigDecimal("42"), new byte[]{10}, "长".repeat(40000), "clob raw"});
        File out = File.createTempFile("dbboys-export-plain-", ".xlsx");
        try {
            ResultSet rs = mockResultSet(rows);
            XlsxExportWriter.writeXlsx(rs, rs.getMetaData(), out, null, 1L, null, () -> false, DataMaskConfig.none());
            try (InputStream in = Files.newInputStream(out.toPath()); XSSFWorkbook wb = new XSSFWorkbook(in)) {
                var sheet = wb.getSheetAt(0);
                Row r1 = sheet.getRow(1);
                Assert.assertEquals("张三", r1.getCell(1).getStringCellValue(), "unmasked name raw value");
                Assert.assertEquals(32767, r1.getCell(6).getStringCellValue().length(), "long text capped at Excel 32767 limit");
            }
        } finally {
            out.delete();
        }
    }

    @Test
    public void cancelledXlsxWriteDoesNotCreateOrReplaceTargetFile() throws Exception {
        List<Object[]> rows = List.<Object[]>of(new Object[]{new BigDecimal("1"), "张三", "138", new BigDecimal("1"),
                new BigDecimal("1"), new byte[]{1}, "ok", "lob"});
        File target = File.createTempFile("dbboys-export-cancel-", ".xlsx");
        try {
            Files.writeString(target.toPath(), "original");
            ResultSet rs = mockResultSet(rows);
            boolean cancelledThrown = false;
            try {
                XlsxExportWriter.writeXlsx(rs, rs.getMetaData(), target, "Data", 1L, null, () -> true, DataMaskConfig.none());
            } catch (CancellationException expected) {
                cancelledThrown = true;
            }
            Assert.assertTrue(cancelledThrown, "cancel checker triggers CancellationException");
            Assert.assertEquals("original", Files.readString(target.toPath()), "existing target untouched on cancel");
            Assert.assertFalse(new File(target.getAbsolutePath() + ".xlsx.tmp").exists(), "temp file removed on cancel");
        } finally {
            target.delete();
        }
    }

    @Test
    public void skipsExcludedLeadingAndMiddleColumnsInXlsx() throws Exception {
        List<Object[]> rows = List.<Object[]>of(new Object[]{new BigDecimal("1"), "张三", "13812345678", new BigDecimal("12.50"),
                new BigDecimal("99"), new byte[]{1, 2}, "memo", "lob"});
        File out = File.createTempFile("dbboys-export-skipcols-", ".xlsx");
        try {
            ResultSet rs = mockResultSet(rows);
            XlsxExportWriter.writeXlsx(rs, rs.getMetaData(), out, "Sheet1", 1L, null, () -> false, null, java.util.Set.of(1, 3));
            try (InputStream in = Files.newInputStream(out.toPath()); XSSFWorkbook wb = new XSSFWorkbook(in)) {
                var sheet = wb.getSheetAt(0);
                Row header = sheet.getRow(0);
                Row r1 = sheet.getRow(1);
                Assert.assertEquals(6, (int) header.getLastCellNum(), "8 columns minus 2 excluded = 6 header cells");
                Assert.assertEquals("real_name", header.getCell(0).getStringCellValue(), "col0 header shifted cleanly to real_name");
                Assert.assertEquals("amount", header.getCell(1).getStringCellValue(), "col1 header shifted cleanly to amount");
                Assert.assertEquals("张三", r1.getCell(0).getStringCellValue(), "row value aligns with header real_name");
                Assert.assertEquals(12.5, r1.getCell(1).getNumericCellValue(), "row value aligns with header amount");
            }
        } finally {
            out.delete();
        }
    }

    @Test
    public void emptyResultCreatesNoXlsxFile() throws Exception {
        File out = File.createTempFile("dbboys-export-empty-", ".xlsx");
        Assert.assertTrue(out.delete(), "temp name released so absence can be asserted");
        try {
            ResultSet rs = mockResultSet(List.of());
            boolean ok = XlsxExportWriter.writeXlsx(rs, rs.getMetaData(), out, "Data", 0L,
                    null, () -> false, DataMaskConfig.none());
            Assert.assertFalse(ok, "empty result returns false");
            Assert.assertFalse(out.exists(), "empty result creates no xlsx file");
            Assert.assertFalse(new File(out.getAbsolutePath() + ".xlsx.tmp").exists(), "no xlsx temp file left behind");
        } finally {
            out.delete();
        }
    }

    private static ResultSet mockResultSet(List<Object[]> rows) {
        int[] cursor = {-1};
        boolean[] wasNull = {false};
        ResultSetMetaData meta = (ResultSetMetaData) Proxy.newProxyInstance(
                XlsxExportWriterTest.class.getClassLoader(), new Class<?>[]{ResultSetMetaData.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getColumnCount" -> LABELS.length;
                    case "getColumnLabel", "getColumnName" -> LABELS[(int) a[0] - 1];
                    case "getColumnTypeName" -> TYPES[(int) a[0] - 1];
                    default -> defaultValue(m.getReturnType());
                });

        InvocationHandler handler = (proxy, method, args) -> {
            String name = method.getName();
            switch (name) {
                case "next" -> {
                    cursor[0]++;
                    return cursor[0] < rows.size();
                }
                case "getMetaData" -> {
                    return meta;
                }
                case "wasNull" -> {
                    return wasNull[0];
                }
                case "getObject", "getString", "getBytes", "getBigDecimal", "getBoolean" -> {
                    Object value = rows.get(cursor[0])[(int) args[0] - 1];
                    wasNull[0] = value == null;
                    return switch (name) {
                        case "getString" -> value == null ? null : String.valueOf(value);
                        case "getBytes" -> value instanceof byte[] b ? b : null;
                        case "getBigDecimal" -> value instanceof BigDecimal bd ? bd : (value instanceof Number n ? new BigDecimal(n.toString()) : null);
                        case "getBoolean" -> value instanceof Boolean b && b;
                        default -> value;
                    };
                }
                default -> {
                    return defaultValue(method.getReturnType());
                }
            }
        };
        return (ResultSet) Proxy.newProxyInstance(
                XlsxExportWriterTest.class.getClassLoader(), new Class<?>[]{ResultSet.class}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        return 0;
    }
}
