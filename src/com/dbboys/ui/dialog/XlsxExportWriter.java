package com.dbboys.ui.dialog;

import com.dbboys.infra.db.LongStreamSupport;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.DataMasker;
import com.dbboys.service.export.ExportColumnFilter;
import com.dbboys.service.export.BinaryValueSupport;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.WorkbookUtil;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.File;
import java.io.FileOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


final class XlsxExportWriter {
    private static final Logger log = LogManager.getLogger(XlsxExportWriter.class);
    private static final int EXCEL_CELL_TEXT_MAX = 32767;

    private XlsxExportWriter() {
    }

    static boolean writeXlsx(ResultSet rs,
                             ResultSetMetaData meta,
                             File file,
                             long totalRows,
                             BiConsumer<Long, Long> progressUpdater,
                             BooleanSupplier cancelChecker,
                             DataMaskConfig maskConfig) throws Exception {
        return writeXlsx(rs, meta, file, "Data", totalRows, progressUpdater, cancelChecker, maskConfig);
    }

    static boolean writeXlsx(ResultSet rs,
                             ResultSetMetaData meta,
                             File file,
                             String sheetName,
                             long totalRows,
                             BiConsumer<Long, Long> progressUpdater,
                             BooleanSupplier cancelChecker,
                             DataMaskConfig maskConfig) throws Exception {
        return writeXlsx(rs, meta, file, sheetName, totalRows, progressUpdater, cancelChecker, maskConfig, null);
    }

    static boolean writeXlsx(ResultSet rs,
                             ResultSetMetaData meta,
                             File file,
                             String sheetName,
                             long totalRows,
                             BiConsumer<Long, Long> progressUpdater,
                             BooleanSupplier cancelChecker,
                             DataMaskConfig maskConfig,
                             java.util.Set<Integer> excludedColumnIndices) throws Exception {
        if (rs == null || meta == null || file == null) {
            throw new IllegalArgumentException("ResultSet, meta and file are required");
        }
        if (!rs.next()) {
            return false;
        }
        File tempFile = new File(file.getAbsolutePath() + ".xlsx.tmp");
        if (tempFile.exists()) {
            tempFile.delete();
        }
        SXSSFWorkbook workbook = new SXSSFWorkbook(500);
        boolean completed = false;
        try {
            String safeSheet = safeSheetName(sheetName);
            Sheet sheet = workbook.createSheet(safeSheet);
            CellStyle headerStyle = workbook.createCellStyle();
            Font headerFont = workbook.createFont();
            headerFont.setBold(true);
            headerStyle.setFont(headerFont);

            DataMasker.PreparedMask[] masks = DataMasker.compileColumnMasks(maskConfig, meta);
            int[] included = ExportColumnFilter.includedColumnIndices(meta, excludedColumnIndices);
            sheet.createFreezePane(0, 1);
            Row headerRow = sheet.createRow(0);
            for (int k = 0; k < included.length; k++) {
                int i = included[k];
                String label = columnLabel(meta, i);
                Cell cell = headerRow.createCell(k);
                cell.setCellValue(safeCellText(label));
                cell.setCellStyle(headerStyle);
                int widthChars = Math.min(60, Math.max(10, label.length() + 2));
                sheet.setColumnWidth(k, widthChars * 256);
            }

            int[] longCols = LongStreamSupport.streamLongColumns(meta, included);
            int totalMetaCols = meta.getColumnCount();
            long dataRow = 0;
            long maxDataRows = (long) SpreadsheetVersion.EXCEL2007.getMaxRows() - 1L;
            while (true) {
                throwIfCancelled(cancelChecker);
                if (dataRow >= maxDataRows) {
                    throw new SQLException("XLSX 单工作表最多支持 "
                            + SpreadsheetVersion.EXCEL2007.getMaxRows() + " 行（含表头）");
                }
                Object[] longPre = longCols == null ? null : new Object[totalMetaCols + 1];
                if (longCols != null) {
                    for (int lc : longCols) {
                        longPre[lc] = BinaryValueSupport.isBinaryTransferType(meta.getColumnTypeName(lc))
                                ? rs.getBytes(lc) : rs.getString(lc);
                    }
                }
                Row row = sheet.createRow((int) dataRow + 1);
                for (int k = 0; k < included.length; k++) {
                    int i = included[k];
                    writeCell(row.createCell(k), rs, meta, i, masks[i], longPre);
                }
                dataRow++;
                if (progressUpdater != null) {
                    progressUpdater.accept(dataRow, totalRows);
                }
                if (!rs.next()) {
                    break;
                }
            }
            throwIfCancelled(cancelChecker);
            try (FileOutputStream out = new FileOutputStream(tempFile)) {
                workbook.write(out);
            }
            moveIntoPlace(tempFile, file);
            completed = true;
            return true;
        } finally {
            try {
                workbook.close();
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            try {
                workbook.dispose();
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            if (!completed && tempFile.exists()) {
                try {
                    tempFile.delete();
                } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
            }
        }
    }

    private static void writeCell(Cell cell, ResultSet rs, ResultSetMetaData meta,
                                  int columnIndex, DataMasker.PreparedMask mask,
                                  Object[] longPre) throws Exception {
        if (mask == null && longPre != null
                && LongStreamSupport.isStreamLongType(meta.getColumnTypeName(columnIndex))) {
            Object pv = longPre[columnIndex];
            if (pv == null) {
                return;
            }
            if (pv instanceof byte[] b) {
                cell.setCellValue(safeCellText(BinaryValueSupport.toBase64Prefixed(b)));
            } else {
                cell.setCellValue(safeCellText(String.valueOf(pv)));
            }
            return;
        }
        if (mask != null) {
            Object masked = DataMasker.readPreparedValue(rs, columnIndex, mask);
            if (masked instanceof Number number) {
                BigDecimal decimal = number instanceof BigDecimal bd ? bd : new BigDecimal(number.toString());
                BigDecimal stripped = decimal.stripTrailingZeros();
                long integerDigits = (long) stripped.precision() - stripped.scale();
                if (integerDigits > 15) {
                    cell.setCellValue(decimal.toPlainString());
                } else {
                    cell.setCellValue(decimal.doubleValue());
                }
            } else if (masked != null) {
                cell.setCellValue(safeCellText(String.valueOf(masked)));
            }
            return;
        }
        String type = normalizeType(meta.getColumnTypeName(columnIndex));
        if (BinaryValueSupport.isBinaryTransferType(type)) {
            byte[] bytes = BinaryValueSupport.readBinaryBytes(
                    rs, columnIndex, type, null);
            if (bytes != null) {
                cell.setCellValue(safeCellText(BinaryValueSupport.toBase64Prefixed(bytes)));
            }
            return;
        }
        if (isNumericType(type)) {
            BigDecimal number = rs.getBigDecimal(columnIndex);
            if (number == null) {
                return;
            }
            BigDecimal stripped = number.stripTrailingZeros();
            long integerDigits = (long) stripped.precision() - stripped.scale();
            if (integerDigits > 15) {
                cell.setCellValue(number.toPlainString());
            } else {
                cell.setCellValue(number.doubleValue());
            }
            return;
        }
        if (type.startsWith("BOOLEAN") || type.equals("BOOL")) {
            boolean b = rs.getBoolean(columnIndex);
            if (!rs.wasNull()) {
                cell.setCellValue(b);
            }
            return;
        }
        String text = rs.getString(columnIndex);
        if (text != null) {
            cell.setCellValue(safeCellText(text));
        }
    }

    private static void throwIfCancelled(BooleanSupplier cancelChecker) {
        if ((cancelChecker != null && cancelChecker.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("export cancelled");
        }
    }

    private static void moveIntoPlace(File tempFile, File targetFile) throws Exception {
        try {
            Files.move(tempFile.toPath(), targetFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception atomicError) {
            log.error("Exception caught and handled by fallback (no rethrow)", atomicError);
            Files.move(tempFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String columnLabel(ResultSetMetaData meta, int index) {
        String label = null;
        try {
            label = meta.getColumnLabel(index);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        if (label == null || label.isBlank()) {
            try {
                label = meta.getColumnName(index);
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        }
        return label == null ? "COL" + index : label;
    }

    private static String safeSheetName(String sheetName) {
        String candidate = sheetName == null || sheetName.isBlank() ? "Data" : sheetName.trim();
        try {
            return WorkbookUtil.createSafeSheetName(candidate);
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return "Data";
        }
    }

    private static String safeCellText(String text) {
        if (text == null || text.length() <= EXCEL_CELL_TEXT_MAX) {
            return text == null ? "" : text;
        }
        int end = EXCEL_CELL_TEXT_MAX;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    private static String normalizeType(String type) {
        return type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean isNumericType(String type) {
        if (type.startsWith("INTERVAL")) return false;
        return type.startsWith("NUMBER") || type.startsWith("NUMERIC") || type.startsWith("DECIMAL")
                || type.startsWith("INT") || type.startsWith("INTEGER") || type.startsWith("BIGINT")
                || type.startsWith("SMALLINT") || type.startsWith("TINYINT") || type.startsWith("MEDIUMINT")
                || type.startsWith("FLOAT") || type.startsWith("DOUBLE") || type.startsWith("REAL")
                || type.startsWith("MONEY") || type.startsWith("SERIAL");
    }
}
