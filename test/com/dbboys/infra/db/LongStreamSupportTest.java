package com.dbboys.infra.db;

import com.dbboys.service.export.SqlInsertWriter;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import com.dbboys.ui.controller.ResultSetFetchHelper;
import javafx.collections.ObservableList;

import java.io.Reader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class LongStreamSupportTest {

    @Test
    public void streamLongTypesExcludeMysqlLobAliases() {
        Assert.assertTrue(LongStreamSupport.isStreamLongType("LONG"), "Oracle LONG is stream long");
        Assert.assertTrue(LongStreamSupport.isStreamLongType("LONG RAW"), "Oracle LONG RAW is stream long");
        Assert.assertTrue(LongStreamSupport.isStreamLongType("long varchar"), "long varchar is stream long");
        Assert.assertTrue(LongStreamSupport.isBinaryLongType("LONG RAW"), "LONG RAW is binary");
        Assert.assertFalse(LongStreamSupport.isBinaryLongType("LONG"), "LONG is character");
        Assert.assertFalse(LongStreamSupport.isStreamLongType("LONGTEXT"), "MySQL LONGTEXT is not legacy LONG");
        Assert.assertFalse(LongStreamSupport.isStreamLongType("LONGBLOB"), "MySQL LONGBLOB is not legacy LONG");
        Assert.assertFalse(LongStreamSupport.isStreamLongType("CLOB"), "CLOB is locator LOB");
    }

    @Test
    public void uiFetchReadsLongBeforeHalfOpenLobPreviews() throws Exception {
        MockSpec spec = new MockSpec();
        ResultSet rs = strictLongResultSet(spec, new String[]{"B_CLOB", "B_BLOB", "T_L", "T_LR", "NAME"},
                new String[]{"CLOB", "BLOB", "LONG", "LONG RAW", "VARCHAR2"});
        List<ObservableList<String>> fetched = new ArrayList<>();
        Map<ObservableList<String>, Map<Integer, byte[]>> bins = new HashMap<>();
        int total = ResultSetFetchHelper.fetchRowsBatched(rs, 10, null, 5,
                (rows, binaryCells, totalSoFar) -> {
                    fetched.addAll(rows);
                    bins.putAll(binaryCells);
                });
        Assert.assertEquals(2, total, "two rows fetched without stream error");
        Assert.assertEquals(2, fetched.size(), "batch callback rows collected");
        ObservableList<String> firstRow = fetched.get(0);
        Assert.assertEquals("v-text-1", firstRow.get(5), "varchar after LONG read correctly");
        Assert.assertTrue(firstRow.get(3).startsWith("long-value"), "LONG preview text populated");
        Assert.assertNotNull(bins.get(firstRow).get(4), "LONG RAW preview bytes cached");
        Assert.assertEquals(0, spec.charStreamCallsOnLong.get(), "getCharacterStream never called on LONG");
        Assert.assertEquals(0, spec.binaryStreamCallsOnLong.get(), "getBinaryStream never called on LONG RAW");
    }

    @Test
    public void sqlInsertExportReadsEachLongColumnOnceInStreamOrder() throws Exception {
        MockSpec spec = new MockSpec();
        ResultSet rs = strictLongResultSet(spec, new String[]{"T_L", "V", "T_LR"},
                new String[]{"LONG", "VARCHAR2", "LONG RAW"});
        StringWriterCapture capture = new StringWriterCapture();
        long n = SqlInsertWriter.writeRows(rs, rs.getMetaData(), capture.writer, 2, null, null,
                "T_EXP", "ID", null, null);
        Assert.assertEquals(2L, n, "two rows written");
        Assert.assertEquals(2, spec.longSingleColReads.get(), "LONG col read exactly once per row (2 rows)");
        String sql = capture.writer.toString();
        Assert.assertTrue(sql.contains("long-value"), "exported SQL contains LONG text");
        Assert.assertTrue(sql.contains("v-text"), "exported SQL contains varchar text");
    }

    private static final class StringWriterCapture {
        final java.io.StringWriter writer = new java.io.StringWriter();
    }

    private static final class MockSpec {
        boolean lobStreamHalfOpen = false;
        AtomicInteger charStreamCallsOnLong = new AtomicInteger();
        AtomicInteger binaryStreamCallsOnLong = new AtomicInteger();
        AtomicInteger longSingleColReads = new AtomicInteger();
        Map<Integer, Integer> colReadCounts = new HashMap<>();
        int currentRow = 0;
        boolean nextCalled = false;
    }

    /**
     * 模拟 Oracle 流规则：普通 LOB 的 getCharacterStream/getBinaryStream 半开流读取（调用方只读一部分）会留下未消费流；
     * 半开流存在时若再去读 LONG/LONG RAW 则抛 ORA-17027；若对某列重复 getter 也抛错（防止二次消费流）。
     */
    private static ResultSet strictLongResultSet(MockSpec spec, String[] labels, String[] types) {
        int[] idx = {-1};
        ResultSetMetaData md = (ResultSetMetaData) Proxy.newProxyInstance(
                LongStreamSupportTest.class.getClassLoader(), new Class<?>[]{ResultSetMetaData.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getColumnCount" -> labels.length;
                    case "getColumnName", "getColumnLabel" -> labels[(int) a[0] - 1];
                    case "getColumnTypeName" -> types[(int) a[0] - 1];
                    default -> defaultValue(m.getReturnType());
                });
        InvocationHandler handler = (proxy, method, a) -> {
            String name = method.getName();
            switch (name) {
                case "next": {
                    idx[0]++;
                    spec.currentRow = idx[0];
                    spec.colReadCounts.clear();
                    spec.lobStreamHalfOpen = false;
                    return idx[0] < 2;
                }
                case "getMetaData": return md;
                case "getStatement": return null;
                case "wasNull": return false;
                case "close": return null;
                default: break;
            }
            int col = ((Number) a[0]).intValue();
            String type = types[col - 1];
            boolean isLong = type.equals("LONG") || type.equals("LONG RAW");
            if ("getCharacterStream".equals(name) || "getBinaryStream".equals(name)) {
                if (isLong) {
                    if (type.equals("LONG")) spec.charStreamCallsOnLong.incrementAndGet();
                    else spec.binaryStreamCallsOnLong.incrementAndGet();
                    throw new java.sql.SQLException("ORA-17027: stream closed on LONG stream getter");
                }
                // 模拟普通 LOB 半开流预览读取器（读取后被调用方提前关闭但标记驱动流已消费一部分）
                spec.lobStreamHalfOpen = true;
                return "getCharacterStream".equals(name)
                        ? new java.io.StringReader("lob preview content")
                        : new java.io.ByteArrayInputStream(new byte[]{1, 2, 3});
            }
            Integer cnt = spec.colReadCounts.merge(col, 1, Integer::sum);
            if (cnt > 1) {
                throw new java.sql.SQLException("ORA-17027: duplicate getter on column " + col);
            }
            if (isLong && spec.lobStreamHalfOpen) {
                throw new java.sql.SQLException("ORA-17027: 流已被关闭");
            }
            String val = switch (col) {
                case 1 -> labels[0].equals("B_CLOB") ? null : (type.equals("LONG") ? "long-value-" + spec.currentRow : null);
                default -> null;
            };
            if (type.equals("LONG")) { spec.longSingleColReads.incrementAndGet(); val = "long-value-" + spec.currentRow; }
            if (type.equals("LONG RAW")) {
                return "getBytes".equals(name) ? new byte[]{1, 2, 3} : "010203";
            }
            if (type.equals("BLOB")) return null;
            if (type.equals("CLOB")) return null;
            if (type.equals("VARCHAR2")) return "v-text-" + (spec.currentRow + 1);
            return val;
        };
        return (ResultSet) Proxy.newProxyInstance(
                LongStreamSupportTest.class.getClassLoader(), new Class<?>[]{ResultSet.class}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == char.class) return '\0';
        return null;
    }
}
