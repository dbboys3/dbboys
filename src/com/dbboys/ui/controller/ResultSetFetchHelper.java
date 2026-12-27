package com.dbboys.ui.controller;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.db.LobValueReader;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.infra.util.SqlErrorUtil;
import com.dbboys.service.export.BinaryValueSupport;
import com.dbboys.service.export.LobTypeSupport;
import javafx.application.Platform;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;

import java.nio.charset.StandardCharsets;
import java.sql.ParameterMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public class ResultSetFetchHelper {
    private static final Logger log = LogManager.getLogger(ResultSetFetchHelper.class);
    /** 大对象单元格在结果集表格里的预览长度（字符数）；完整内容点击单元格弹框查看。 */
    public static final int LOB_PREVIEW_CHARS = LobValueReader.CHAR_PREVIEW_CHARS;

    /** 大对象类别：字符型（CLOB/TEXT 等）/ 字节型（BLOB/BYTE 等），按结果集列类型名识别。 */
    public enum LobKind { NONE, CHAR, BINARY }

    /** 与结果集列构建（ResultSetColumnBuilder）共用的 LOB 类型名分类。 */
    public static LobKind lobKindOf(String typeName) {
        return switch (LobTypeSupport.kindOf(typeName)) {
            case CHARACTER -> LobKind.CHAR;
            case BINARY -> LobKind.BINARY;
            case NONE -> LobKind.NONE;
        };
    }

    /** 字符大对象单元格预览：超长时保留前 {@value #LOB_PREVIEW_CHARS} 个字符并追加提示。 */
    public static String lobPreview(String text) {
        return lobPreview(text, LobKind.CHAR);
    }

    /**
     * LOB 表格预览。字符大对象在这里完成截断和提示；字节大对象的提示已在
     * {@link #binaryLobPreview(byte[], boolean)} 中生成，单元格层不得再次截断。
     */
    public static String lobPreview(String text, LobKind kind) {
        String preview = text.replace("\n", "↵");
        if (kind == LobKind.BINARY) {
            return preview;
        }
        String hint = lobTruncationHint(LobKind.CHAR);
        if (preview.endsWith(hint)) {
            return preview;
        }
        if (preview.length() <= LOB_PREVIEW_CHARS) {
            return preview;
        }
        return preview.substring(0, LOB_PREVIEW_CHARS)
                + hint;
    }

    /** 字节大对象只保留前 100 字节，并使用与弹框“字节”页相同的 hex dump。 */
    public static String binaryLobPreview(byte[] bytes, boolean truncated) {
        if (bytes == null) {
            return null;
        }
        String display = LobValueReader.toHexDump(bytes);
        return truncated
                ? display + lobTruncationHint(LobKind.BINARY)
                : display;
    }

    public static String lobTruncationHint(LobKind kind) {
        return kind == LobKind.BINARY
                ? I18n.t("resultset.binary.truncated", " …[仅前100字节]")
                : I18n.t("resultset.lob.truncated", " …[仅前100字符]");
    }

    /** 字符大对象行值：前 100 个字符，超限时把提示一并写入结果行。 */
    public static String characterLobPreview(String rawPreview) {
        if (rawPreview == null) {
            return null;
        }
        if (rawPreview.length() <= LOB_PREVIEW_CHARS) {
            return rawPreview;
        }
        return rawPreview.substring(0, LOB_PREVIEW_CHARS)
                + lobTruncationHint(LobKind.CHAR);
    }

    /** 字节编码展示（弹框用）：连续大写十六进制。 */
    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString().toUpperCase(Locale.ROOT);
    }

    /** 绑定变量按类型绑定：字节型（BLOB/BYTE/RAW 等）把输入字符按 UTF-8 转为字节绑定，其余原样。 */
    public static void bindParamValue(PreparedStatement stmt, ParameterMetaData meta,
                                      int index, Object value) throws SQLException {
        if (value != null && isBinaryParameter(meta, index)) {
            stmt.setBytes(index, value.toString().getBytes(StandardCharsets.UTF_8));
        } else {
            stmt.setObject(index, value);
        }
    }

    private static boolean isBinaryParameter(ParameterMetaData meta, int index) {
        try {
            if (meta == null) {
                return false;
            }
            int type = meta.getParameterType(index);
            if (type == Types.BLOB || type == Types.BINARY || type == Types.VARBINARY
                    || type == Types.LONGVARBINARY) {
                return true;
            }
            String typeName = meta.getParameterTypeName(index);
            String t = typeName == null ? "" : typeName.trim().toLowerCase(Locale.ROOT);
            return switch (t) {
                case "byte", "blob", "bytea", "image", "longvarbinary",
                     "raw", "binary", "varbinary" -> true;
                default -> false;
            };
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return false;
        }
    }

    /** 一页行数据 + 字节型大对象单元格的原始字节（行对象 → 列号 → 字节，供弹框显示字节编码）。 */
    public record FetchResult(List<ObservableList<String>> rows,
                              Map<ObservableList<String>, Map<Integer, byte[]>> binaryCells) {}

    private final ResultSetTabController ctrl;

    public ResultSetFetchHelper(ResultSetTabController ctrl) {
        this.ctrl = ctrl;
    }

    /** JDBC 游标每次网络取数行数。 */
    public static final int FETCH_SIZE = 1000;
    /** 后台取数每攒满多少行往表格增量上屏一批（每批一次列表变更）。 */
    public static final int UI_BATCH_ROWS = 1000;

    @FunctionalInterface
    public interface FetchBatchListener {
        void onBatch(List<ObservableList<String>> rows,
                     Map<ObservableList<String>, Map<Integer, byte[]>> binaryCells,
                     int totalFetchedSoFar);
    }

    public static FetchResult fetchRows(ResultSet resultSet,
                                        int perpage,
                                        Task<?> sqlTask,
                                        int columnCount,
                                        java.util.function.IntConsumer progressCallback) throws SQLException {
        List<ObservableList<String>> rows = new ArrayList<>();
        Map<ObservableList<String>, Map<Integer, byte[]>> binaryCells = new IdentityHashMap<>();
        RowTypePlan plan = RowTypePlan.create(resultSet.getMetaData(), resultSet, columnCount);
        int fetched = 0;
        while (fetched < perpage && resultSet.next()) {
            if (sqlTask != null && sqlTask.isCancelled()) {
                break;
            }
            rows.add(plan.readRow(resultSet, binaryCells));
            fetched++;
            if (progressCallback != null && fetched % 200 == 0) {
                progressCallback.accept(fetched);
            }
        }
        return new FetchResult(rows, binaryCells);
    }

    /** 流式分批读取：每攒满 {@link #UI_BATCH_ROWS} 行回调一次，不把所有行攒在一个总列表里。 */
    public static int fetchRowsBatched(ResultSet resultSet,
                                       int perpage,
                                       Task<?> sqlTask,
                                       int columnCount,
                                       FetchBatchListener batchListener) throws SQLException {
        RowTypePlan plan = RowTypePlan.create(resultSet.getMetaData(), resultSet, columnCount);
        List<ObservableList<String>> chunk = new ArrayList<>(UI_BATCH_ROWS);
        Map<ObservableList<String>, Map<Integer, byte[]>> chunkBinary = new IdentityHashMap<>();
        int fetched = 0;
        while (fetched < perpage && resultSet.next()) {
            if (sqlTask != null && sqlTask.isCancelled()) {
                break;
            }
            ObservableList<String> row = plan.readRow(resultSet, chunkBinary);
            chunk.add(row);
            fetched++;
            if (chunk.size() >= UI_BATCH_ROWS) {
                batchListener.onBatch(new ArrayList<>(chunk), copyIdentityMap(chunkBinary), fetched);
                chunk.clear();
                chunkBinary.clear();
            }
        }
        if (!chunk.isEmpty()) {
            batchListener.onBatch(chunk, copyIdentityMap(chunkBinary), fetched);
        }
        return fetched;
    }

    private static Map<ObservableList<String>, Map<Integer, byte[]>> copyIdentityMap(
            Map<ObservableList<String>, Map<Integer, byte[]>> source) {
        Map<ObservableList<String>, Map<Integer, byte[]>> copy = new IdentityHashMap<>();
        copy.putAll(source);
        return copy;
    }

    private static final class RowTypePlan {
        final int columnCount;
        final String dbType;
        final LobKind[] lobKinds;
        final boolean[] scalarBinary;
        final String[] columnTypes;
        final boolean[] streamLong;
        final boolean[] streamLongBin;
        final int[] longCols;

        private RowTypePlan(int columnCount, String dbType, LobKind[] lobKinds,
                            boolean[] scalarBinary, String[] columnTypes,
                            boolean[] streamLong, boolean[] streamLongBin, int[] longCols) {
            this.columnCount = columnCount;
            this.dbType = dbType;
            this.lobKinds = lobKinds;
            this.scalarBinary = scalarBinary;
            this.columnTypes = columnTypes;
            this.streamLong = streamLong;
            this.streamLongBin = streamLongBin;
            this.longCols = longCols;
        }

        static RowTypePlan create(ResultSetMetaData meta, ResultSet resultSet, int columnCount)
                throws SQLException {
            LobKind[] lobKinds = new LobKind[columnCount + 1];
            boolean[] scalarBinary = new boolean[columnCount + 1];
            String[] columnTypes = new String[columnCount + 1];
            boolean[] streamLong = new boolean[columnCount + 1];
            boolean[] streamLongBin = new boolean[columnCount + 1];
            String dbType = BinaryValueSupport.detectDbType(resultSet);
            for (int z = 1; z <= columnCount; z++) {
                String typeName = meta.getColumnTypeName(z);
                columnTypes[z] = typeName;
                streamLong[z] = com.dbboys.infra.db.LongStreamSupport.isStreamLongType(typeName);
                streamLongBin[z] = com.dbboys.infra.db.LongStreamSupport.isBinaryLongType(typeName);
                lobKinds[z] = streamLong[z] ? LobKind.NONE : lobKindOf(typeName);
                scalarBinary[z] = lobKinds[z] == LobKind.NONE
                        && BinaryValueSupport.isScalarBinaryType(typeName);
            }
            int[] longCols = com.dbboys.infra.db.LongStreamSupport.streamLongColumns(meta, columnCount);
            return new RowTypePlan(columnCount, dbType, lobKinds, scalarBinary, columnTypes,
                    streamLong, streamLongBin, longCols);
        }

        ObservableList<String> readRow(ResultSet resultSet,
                                       Map<ObservableList<String>, Map<Integer, byte[]>> binaryCells)
                throws SQLException {
            ResultSetRow row = new ResultSetRow(columnCount + 1);
            row.setValueDirect(0, null);
            // LONG/LONG RAW 必须在普通 LOB 预览流之前一次性物化，避免半开流导致驱动关闭 LONG 流
            Object[] longPre = longCols == null ? null : new Object[columnCount + 1];
            if (longPre != null) {
                for (int lc : longCols) {
                    longPre[lc] = streamLongBin[lc]
                            ? resultSet.getBytes(lc) : resultSet.getString(lc);
                }
            }
            for (int z = 1; z <= columnCount; z++) {
                if (streamLong[z]) {
                    Object pv = longPre[z];
                    if (pv == null) {
                        row.setValueDirect(z, null);
                    } else if (streamLongBin[z]) {
                        byte[] raw = (byte[]) pv;
                        boolean truncated = raw.length > LobValueReader.BINARY_PREVIEW_BYTES;
                        byte[] bytes = LobValueReader.capBytes(raw, LobValueReader.BINARY_PREVIEW_BYTES);
                        row.setValueDirect(z, binaryLobPreview(bytes, truncated));
                        binaryCells.computeIfAbsent(row, k -> new HashMap<>()).put(z, bytes);
                    } else {
                        String s = String.valueOf(pv);
                        int cap = LobValueReader.CHAR_PREVIEW_CHARS + 1;
                        String preview = s.length() > cap ? s.substring(0, cap) : s;
                        row.setValueDirect(z, characterLobPreview(preview));
                    }
                } else if (lobKinds[z] == LobKind.CHAR) {
                    row.setValueDirect(z, characterLobPreview(
                            LobValueReader.readCharPreview(
                                    resultSet, z, LobValueReader.CHAR_PREVIEW_CHARS)));
                } else if (lobKinds[z] == LobKind.BINARY) {
                    byte[] raw = LobValueReader.readCappedBytes(resultSet, z, LobValueReader.BINARY_PREVIEW_BYTES);
                    if (raw == null) {
                        row.setValueDirect(z, null);
                    } else {
                        boolean truncated = raw.length > LobValueReader.BINARY_PREVIEW_BYTES;
                        byte[] bytes = LobValueReader.capBytes(raw, LobValueReader.BINARY_PREVIEW_BYTES);
                        row.setValueDirect(z, binaryLobPreview(bytes, truncated));
                        binaryCells.computeIfAbsent(row, k -> new HashMap<>()).put(z, bytes);
                    }
                } else if (scalarBinary[z]) {
                    byte[] bytes = BinaryValueSupport.readBinaryBytes(resultSet, z, columnTypes[z], dbType);
                    row.setValueDirect(z, bytes == null ? null : BinaryValueSupport.toHex(bytes));
                } else {
                    row.setValueDirect(z, resultSet.getString(z));
                }
            }
            return row;
        }
    }

    public String formatFetchedRows(int fetched) {
        String template = I18n.t("sql.result.fetched_rows");
        return template.replace("{0}", String.valueOf(fetched));
    }

    public int getPerPageLimit() {
        String text = ctrl.resultSetPerTimeTextField.getText();
        if (text == null || text.isBlank() || "0".equals(text) || text.startsWith("-")) {
            return Integer.MAX_VALUE;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    public void setFetchStatus(String message) {
        Platform.runLater(() -> ctrl.sqlExecuteProcessLabel.setText(message));
    }

    public Task<Void> createFetchTask(boolean fetchAll) {
        ctrl.sqlExecuteProcessStackPane.setVisible(true);
        ctrl.sqlFetchedRows = 0;
        long generation = ctrl.bumpFetchGeneration();
        ctrl.sqlTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                //结果集已取完，无需再取
                if (ctrl.sqlResultSetExhausted) {
                    return null;
                }
                java.sql.PreparedStatement stmt = null;
                ResultSet rs = null;
                try {
                    //与DBeaver对齐：翻页时重新执行查询，跳过已获取的行数，不再持有游标
                    String sqlExe = ctrl.lastSqlTextField.getTooltip().getText();
                    stmt = ctrl.sqlConnect.getConn().prepareStatement(sqlExe);
                    ctrl.bindParams(stmt);
                    stmt.setFetchSize(FETCH_SIZE);
                    rs = stmt.executeQuery();
                    int columnCount = rs.getMetaData().getColumnCount();
                    long offsetAtStart = ctrl.sqlFetchedOffset;
                    long skipped = 0;
                    while (skipped < offsetAtStart && rs.next()) {
                        skipped++;
                    }
                    ctrl.sqlResultSetList.clear();
                    setFetchStatus(" " + I18n.t("sql.result.fetching"));
                    ctrl.sqlFetchStartTime = System.currentTimeMillis();
                    int perPage = fetchAll ? Integer.MAX_VALUE : getPerPageLimit();
                    int fetched = fetchRowsBatched(
                            rs, perPage, this, columnCount,
                            (batch, batchBinary, totalSoFar) -> {
                                Platform.runLater(() -> {
                                    if (ctrl.isFetchGenerationCurrent(generation)) {
                                        ctrl.appendStreamedRowsOnUi(batch, batchBinary);
                                    }
                                });
                                Platform.runLater(() -> {
                                    if (ctrl.isFetchGenerationCurrent(generation)
                                            && ctrl.sqlExecuteProcessLabel != null) {
                                        ctrl.sqlExecuteProcessLabel.setText(formatFetchedRows(totalSoFar));
                                    }
                                });
                            });
                    ctrl.sqlFetchedRows = fetched;
                    ctrl.sqlFetchedOffset = offsetAtStart + fetched;
                    if (fetched < perPage) {
                        ctrl.sqlResultSetExhausted = true;
                    }
                } catch (SQLException e) {
                    log.error("Exception caught and handled by fallback (no rethrow)", e);
                    if (SqlErrorUtil.isDisconnectError(ctrl.sqlConnect, e)) {
                        ctrl.hiddenDisconnectedButton.fire();
                    } else {
                        Platform.runLater(() -> AlertUtil.CustomAlert("错误", "[" + e.getErrorCode() + "]" + e.getMessage()));
                    }
                } finally {
                    //取完即关闭游标，释放数据库端持有的表锁
                    if (rs != null) {
                        try {
                            rs.close();
                        } catch (SQLException e) {
                            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
                            // ignore
                        }
                    }
                    if (stmt != null) {
                        try {
                            stmt.close();
                        } catch (SQLException e) {
                            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
                            // ignore
                        }
                    }
                }
                return null;
            }
        };
        if (fetchAll) {
            ctrl.sqlTask.setOnSucceeded(event1 -> {
                ctrl.eventEnd.run();
                Platform.runLater(() -> ctrl.resultSetTotalRowsLabel.setText(ctrl.resultSetFetchedRowsLabel.getText()));
            });
        } else {
            ctrl.sqlTask.setOnSucceeded(event1 -> ctrl.eventEnd.run());
        }
        ctrl.sqlTask.setOnCancelled(event1 -> ctrl.eventEnd.run());
        ctrl.sqlTask.setOnFailed(event1 -> ctrl.eventEnd.run());
        return ctrl.sqlTask;
    }
}
