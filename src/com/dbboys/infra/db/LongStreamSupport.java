package com.dbboys.infra.db;

import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 流式遗留 LONG 类型（Oracle LONG / LONG RAW、长 VARCHAR/BINARY 变体）的安全读取支持。
 *
 * <p>Oracle JDBC 对 LONG/LONG RAW 用流访问：若在读取它们之前先以流式方式半开读取了前面的
 * CLOB/BLOB（例如预览只读前 100 字节就关闭流），或同一列先 getObject 再 getString 二次读取，
 * 驱动预取缓冲中的 LONG 流可能被提前关闭并抛 ORA-17027（流已被关闭）。
 * 统一规则：每行先把 LONG/LONG RAW 按列号升序用 getString/getBytes 一次性物化，
 * 再按原逻辑列顺序处理其余列。</p>
 */
public final class LongStreamSupport {

    private LongStreamSupport() {
    }

    /** 是否为流式 LONG/LONG RAW 类型名（不含 MySQL LONGTEXT/LONGBLOB 等真 LOB）。 */
    public static boolean isStreamLongType(String typeName) {
        String base = baseTypeName(typeName);
        return switch (base) {
            case "long", "longvarchar", "long varchar", "longnvarchar", "long nvarchar",
                 "long vargraphic", "long raw", "longvarbinary", "long varbinary",
                 "long varbinary for bit data", "long varchar for bit data" -> true;
            default -> false;
        };
    }

    /** 是否为二进制流式 LONG 类型（LONG RAW / LONG VARBINARY 等）。 */
    public static boolean isBinaryLongType(String typeName) {
        String base = baseTypeName(typeName);
        return switch (base) {
            case "long raw", "longvarbinary", "long varbinary",
                 "long varbinary for bit data", "long varchar for bit data" -> true;
            default -> false;
        };
    }

    /**
     * 从给定的逻辑列号列表（1 基 JDBC 列号）中挑出流式 LONG 列，按物理列号升序返回。
     * 没有流式 LONG 列时返回 null，调用方无需做预读。
     */
    public static int[] streamLongColumns(ResultSetMetaData meta, int[] columns1Based) {
        if (meta == null || columns1Based == null || columns1Based.length == 0) return null;
        List<Integer> found = new ArrayList<>();
        try {
            for (int col : columns1Based) {
                if (isStreamLongType(meta.getColumnTypeName(col))) {
                    found.add(col);
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        if (found.isEmpty()) return null;
        found.sort(Integer::compare);
        int[] result = new int[found.size()];
        for (int i = 0; i < result.length; i++) result[i] = found.get(i);
        return result;
    }

    /** 便捷方法：整张结果集前 columnCount 列中按升序返回流式 LONG 列号（无则 null）。 */
    public static int[] streamLongColumns(ResultSetMetaData meta, int columnCount) {
        int[] all = new int[columnCount];
        for (int i = 0; i < columnCount; i++) all[i] = i + 1;
        return streamLongColumns(meta, all);
    }

    private static String baseTypeName(String typeName) {
        if (typeName == null) return "";
        String s = typeName.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        int paren = s.indexOf('(');
        return (paren >= 0 ? s.substring(0, paren) : s).trim();
    }
}
