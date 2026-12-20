package com.dbboys.service;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

public class XlsxImportRowStreamTest {

    @Test
    public void streamsFirstSheetWithAlignedSparseCellsFormattedNumbersDatesAndExcelRowNumbers() throws Exception {
        File file = File.createTempFile("dbboys-xlsx-import-test-", ".xlsx");
        try {
            try (XSSFWorkbook wb = new XSSFWorkbook(); FileOutputStream out = new FileOutputStream(file)) {
                Sheet sheet = wb.createSheet("data");
                Row header = sheet.createRow(0);
                String[] headers = {"id", "name", "amount", "created", "note"};
                for (int i = 0; i < headers.length; i++) header.createCell(i).setCellValue(headers[i]);

                CellStyle currencyStyle = wb.createCellStyle();
                currencyStyle.setDataFormat(wb.createDataFormat().getFormat("#,##0.00"));
                CellStyle dateStyle = wb.createCellStyle();
                dateStyle.setDataFormat(wb.createDataFormat().getFormat("yyyy-mm-dd"));
                CellStyle dateTimeStyle = wb.createCellStyle();
                dateTimeStyle.setDataFormat(wb.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
                CellStyle integerStyle = wb.createCellStyle();
                integerStyle.setDataFormat(wb.createDataFormat().getFormat("#,##0"));

                Row r1 = sheet.createRow(1);
                r1.createCell(0).setCellValue(1);
                r1.createCell(1).setCellValue("张三");
                Cell amt = r1.createCell(2);
                amt.setCellValue(1234.5);
                amt.setCellStyle(currencyStyle);
                Cell dt = r1.createCell(3);
                dt.setCellValue(LocalDate.of(2024, 5, 20));
                dt.setCellStyle(dateStyle);
                r1.createCell(4).setCellValue("ok");

                // Row index 2 (Excel row 3) is intentionally omitted -> blank Excel row skipped by SAX
                // Row index 3 (Excel row 4): sparse cells only at col 0 and col 4
                Row r3 = sheet.createRow(3);
                r3.createCell(0).setCellValue(2);
                r3.createCell(4).setCellValue("稀疏备注");

                Row r4 = sheet.createRow(4);
                Cell big = r4.createCell(0);
                big.setCellValue(1234567);
                big.setCellStyle(integerStyle);
                r4.createCell(1).setCellValue("李四");
                Cell dtTime = r4.createCell(3);
                dtTime.setCellValue(LocalDateTime.of(2024, 5, 20, 14, 30, 45));
                dtTime.setCellStyle(dateTimeStyle);
                Cell formula = r4.createCell(4);
                formula.setCellFormula("1+2");

                wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
                wb.write(out);
            }

            List<List<String>> rows = new ArrayList<>();
            List<Integer> rowNumbers = new ArrayList<>();
            try (XlsxImportRowStream stream = new XlsxImportRowStream(file, () -> false)) {
                List<String> row;
                while ((row = stream.nextRow()) != null) {
                    rows.add(row);
                    rowNumbers.add(stream.getCurrentRowNumber());
                }
                Assert.assertNull(stream.nextRow(), "stream stays EOF after end");
            }

            Assert.assertEquals(4, rows.size(), "header + 3 non-empty rows (absent blank row skipped)");
            Assert.assertEquals(List.of("id", "name", "amount", "created", "note"), rows.get(0), "header row values");
            Assert.assertEquals(List.of(Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(4), Integer.valueOf(5)), rowNumbers,
                    "Excel 1-based row numbers preserved across skipped blank row");

            List<String> first = rows.get(1);
            Assert.assertEquals("1", first.get(0), "numeric 1 formatted without .0");
            Assert.assertEquals("张三", first.get(1), "shared string read");
            Assert.assertEquals("1234.5", first.get(2), "currency format not grouped with commas");
            Assert.assertEquals("2024-05-20", first.get(3), "date cell converted to ISO yyyy-MM-dd");

            List<String> sparse = rows.get(2);
            Assert.assertEquals(5, sparse.size(), "sparse row padded to last present column index");
            Assert.assertEquals("2", sparse.get(0), "col A aligned at index 0");
            Assert.assertTrue(sparse.get(1) == null || sparse.get(1).isEmpty(), "missing col B placeholder empty/null");
            Assert.assertTrue(sparse.get(2) == null || sparse.get(2).isEmpty(), "missing col C placeholder empty/null");
            Assert.assertTrue(sparse.get(3) == null || sparse.get(3).isEmpty(), "missing col D placeholder empty/null");
            Assert.assertEquals("稀疏备注", sparse.get(4), "col E aligned at index 4 despite gaps");

            Assert.assertEquals("1234567", rows.get(3).get(0), "large integer formatted ungrouped");
            Assert.assertEquals("2024-05-20 14:30:45", rows.get(3).get(3), "datetime cell converted to SQL timestamp text");
            Assert.assertEquals("3", rows.get(3).get(4), "formula cached result read");

            Assert.assertTrue(file.delete(), "file handle released after close so file can be deleted");
        } finally {
            file.delete();
        }
    }

    @Test
    public void readsOnlyFirstSheetAndSkipsLeadingBlankHeaderRowsInCaller() throws Exception {
        File file = File.createTempFile("dbboys-xlsx-multisheet-", ".xlsx");
        try {
            try (XSSFWorkbook wb = new XSSFWorkbook(); FileOutputStream out = new FileOutputStream(file)) {
                Sheet first = wb.createSheet("first");
                first.createRow(0).createCell(0).setCellValue("  ");
                Row h = first.createRow(1);
                h.createCell(0).setCellValue("col_a");
                h.createCell(1).setCellValue("col_b");
                Row d = first.createRow(2);
                d.createCell(0).setCellValue("v1");
                d.createCell(1).setCellValue(true);
                wb.createSheet("second").createRow(0).createCell(0).setCellValue("SHOULD_NOT_READ");
                wb.write(out);
            }
            try (XlsxImportRowStream stream = new XlsxImportRowStream(file, () -> false)) {
                List<String> firstRow = stream.nextRow();
                Assert.assertTrue(firstRow.get(0).isBlank(), "leading styled blank row still readable by stream");
                List<String> header = stream.nextRow();
                Assert.assertEquals(List.of("col_a", "col_b"), header, "real header read");
                List<String> data = stream.nextRow();
                Assert.assertEquals("v1", data.get(0), "data col 0 read");
                Assert.assertEquals("true", data.get(1).toLowerCase(java.util.Locale.ROOT), "boolean cell read as text");
                Assert.assertNull(stream.nextRow(), "second sheet not read");
            }
        } finally {
            file.delete();
        }
    }

    @Test
    public void cancellationInterruptsBlockingAndPartialReadsCleanly() throws Exception {
        File file = File.createTempFile("dbboys-xlsx-cancel-", ".xlsx");
        try {
            try (XSSFWorkbook wb = new XSSFWorkbook(); FileOutputStream out = new FileOutputStream(file)) {
                Sheet sheet = wb.createSheet("big");
                for (int r = 0; r < 500; r++) {
                    Row row = sheet.createRow(r);
                    for (int c = 0; c < 6; c++) row.createCell(c).setCellValue("value_" + r + "_" + c);
                }
                wb.write(out);
            }
            AtomicInteger seen = new AtomicInteger(0);
            boolean cancelledThrown = false;
            try (XlsxImportRowStream stream = new XlsxImportRowStream(file, () -> seen.get() >= 3)) {
                try {
                    while (stream.nextRow() != null) {
                        seen.incrementAndGet();
                    }
                } catch (CancellationException expected) {
                    cancelledThrown = true;
                }
            }
            Assert.assertTrue(cancelledThrown, "cancel supplier triggers CancellationException");
            Assert.assertTrue(file.delete(), "file released after cancelled close");
        } finally {
            file.delete();
        }
    }
}
