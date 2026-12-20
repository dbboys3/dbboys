package com.dbboys.service;

import com.dbboys.infra.i18n.I18n;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFComment;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * 流式读取 .xlsx 第一个工作表的行（首行表头、后续数据行均按普通文本列表返回）。
 * 内部用 SAX 解析在有界队列上边读边消费，避免大文件一次性载入内存；
 * 不读取 .xls 二进制老格式，扩展名匹配 .xlsx。
 */
final class XlsxImportRowStream implements AutoCloseable {
    private static final Logger log = LogManager.getLogger(XlsxImportRowStream.class);
    private static final LocalDateTime EXCEL_DATE_EPOCH = LocalDateTime.of(1899, 12, 30, 0, 0);
    private static final DateTimeFormatter DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DATETIME_MS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final Object END_MARKER = new Object();
    private static final int QUEUE_CAPACITY = 64;

    private record RowData(List<String> values, int excelRowNumber) {
    }

    private record ErrorData(String message, Throwable cause) {
    }

    private final OPCPackage pkg;
    private final InputStream sheetStream;
    private final ArrayBlockingQueue<Object> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final Thread worker;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final BooleanSupplier cancelChecker;
    private volatile boolean eof = false;
    private int currentRowNumber = 0;

    XlsxImportRowStream(File file, BooleanSupplier cancelChecker) throws Exception {
        this.cancelChecker = cancelChecker != null ? cancelChecker : () -> false;
        OPCPackage opened = OPCPackage.open(file);
        InputStream openedStream = null;
        try {
            XSSFReader reader = new XSSFReader(opened);
            StylesTable styles = reader.getStylesTable();
            ReadOnlySharedStringsTable sharedStrings = new ReadOnlySharedStringsTable(opened);
            Iterator<InputStream> sheets = reader.getSheetsData();
            if (sheets == null || !sheets.hasNext()) {
                throw new IOException(I18n.t("metadata.import.error.empty_file", "导入文件为空：%s")
                        .formatted(file.getName()));
            }
            openedStream = sheets.next();
            this.pkg = opened;
            this.sheetStream = openedStream;
            this.worker = new Thread(() -> runParser(styles, sharedStrings), "dbboys-xlsx-import-parser");
            this.worker.setDaemon(true);
            this.worker.start();
        } catch (Throwable t) {
            log.error("Exception caught and handled by fallback (no rethrow)", t);
            closeQuietly(openedStream);
            try {
                opened.close();
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            if (t instanceof Exception ex) throw ex;
            throw new IOException(t);
        }
    }

    private void runParser(StylesTable styles, ReadOnlySharedStringsTable sharedStrings) {
        try {
            XMLReader xmlReader = XMLHelper.newXMLReader();
            xmlReader.setContentHandler(new XSSFSheetXMLHandler(
                    styles, sharedStrings, new RowHandler(), new CleanDataFormatter(), false));
            xmlReader.parse(new InputSource(sheetStream));
            offer(END_MARKER);
        } catch (Throwable t) {
            log.error("Exception caught and handled by fallback (no rethrow)", t);
            if (!closed.get() && !cancelChecker.getAsBoolean()) {
                String detail = deepestMessage(t);
                offer(new ErrorData(
                        I18n.t("metadata.import.error.xlsx_parse_failed", "XLSX 文件解析失败：%s").formatted(detail),
                        t));
            }
        } finally {
            closeQuietly(sheetStream);
        }
    }

    private void offer(Object item) {
        try {
            while (!closed.get() && !cancelChecker.getAsBoolean()) {
                if (queue.offer(item, 200, TimeUnit.MILLISECONDS)) {
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    List<String> nextRow() throws Exception {
        if (eof || closed.get()) {
            return null;
        }
        while (true) {
            if (cancelChecker.getAsBoolean()) {
                throw new CancellationException("import cancelled");
            }
            Object item;
            try {
                item = queue.poll(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (closed.get() || cancelChecker.getAsBoolean()) {
                    throw new CancellationException("import cancelled");
                }
                throw new IOException(I18n.t("metadata.import.error.xlsx_parse_failed", "XLSX 文件解析失败：%s")
                        .formatted(e.getMessage()), e);
            }
            if (item == null) {
                if (eof || !worker.isAlive() && queue.isEmpty()) {
                    eof = true;
                    return null;
                }
                continue;
            }
            if (item == END_MARKER) {
                eof = true;
                return null;
            }
            if (item instanceof ErrorData errorData) {
                eof = true;
                throw new IOException(errorData.message(), errorData.cause());
            }
            if (item instanceof RowData rowData) {
                currentRowNumber = rowData.excelRowNumber();
                return rowData.values();
            }
        }
    }

    int getCurrentRowNumber() {
        return currentRowNumber;
    }

    private static int resolveColumnIndex(String cellReference, int fallback) {
        if (cellReference == null || cellReference.isEmpty()) {
            return fallback;
        }
        int col = 0;
        int i = 0;
        while (i < cellReference.length()) {
            char c = cellReference.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                col = col * 26 + (c - 'A' + 1);
                i++;
            } else if (c >= 'a' && c <= 'z') {
                col = col * 26 + (c - 'a' + 1);
                i++;
            } else {
                break;
            }
        }
        return i == 0 || col == 0 ? fallback : col - 1;
    }

    private static String deepestMessage(Throwable throwable) {
        String best = "";
        Throwable cur = throwable;
        while (cur != null) {
            if (cur.getMessage() != null && !cur.getMessage().isBlank()) {
                best = cur.getMessage();
            }
            cur = cur.getCause();
        }
        return best.isBlank() ? String.valueOf(throwable) : best;
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Exception ignored) {
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        queue.clear();
        worker.interrupt();
        closeQuietly(sheetStream);
        closeQuietly(pkg);
    }

    private final class RowHandler implements XSSFSheetXMLHandler.SheetContentsHandler {
        private List<String> currentCells = new ArrayList<>();
        private int lastColumnIndex = -1;
        private int currentRowNumber;

        @Override
        public void startRow(int rowNum) {
            currentCells = new ArrayList<>();
            lastColumnIndex = -1;
            currentRowNumber = rowNum + 1;
        }

        @Override
        public void endRow(int rowNum) {
            offer(new RowData(new ArrayList<>(currentCells), currentRowNumber));
            currentCells = new ArrayList<>();
            lastColumnIndex = -1;
        }

        @Override
        public void cell(String cellReference, String formattedValue, XSSFComment comment) {
            int colIndex = resolveColumnIndex(cellReference, lastColumnIndex + 1);
            while (currentCells.size() <= colIndex) {
                currentCells.add(null);
            }
            currentCells.set(colIndex, formattedValue == null ? "" : formattedValue);
            lastColumnIndex = Math.max(lastColumnIndex, colIndex);
        }
    }

    private static final class CleanDataFormatter extends DataFormatter {
        CleanDataFormatter() {
            super(Locale.ROOT);
        }

        @Override
        public String formatRawCellContents(double value, int formatIndex, String formatString) {
            if (DateUtil.isADateFormat(formatIndex, formatString) && DateUtil.isValidExcelDate(value)) {
                long totalMillis = Math.round(value * 86_400_000.0);
                LocalDateTime dateTime = EXCEL_DATE_EPOCH
                        .plusSeconds(totalMillis / 1000)
                        .plusNanos((totalMillis % 1000) * 1_000_000L);
                if (dateTime.toLocalTime().equals(LocalTime.MIDNIGHT)) {
                    return dateTime.toLocalDate().toString();
                }
                return dateTime.format(dateTime.getNano() > 0 ? DATETIME_MS_FMT : DATETIME_FMT);
            }
            if (Double.isNaN(value) || Double.isInfinite(value)) {
                return Double.toString(value);
            }
            return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
        }
    }
}
