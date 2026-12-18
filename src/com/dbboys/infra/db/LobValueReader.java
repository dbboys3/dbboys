package com.dbboys.infra.db;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 大对象列的限量流式读取：结果集行内只保留预览，避免 CLOB/BLOB 整段物化进堆内存。
 * 完整内容在需要时（弹窗查看/编辑）由 LobCellLoader 按主键/ROWID 回查。
 */
public final class LobValueReader {
    /** 字符型大对象在结果集行内存的预览长度（字符）；多读取 1 个字符用于判断截断。 */
    public static final int CHAR_PREVIEW_CHARS = 100;
    /** 字节型大对象在结果集行内存的预览长度（字节）。 */
    public static final int BINARY_PREVIEW_BYTES = 100;
    /** 弹窗回查全量内容的长度上限（字符/字节），防止超大 LOB 撑爆界面。 */
    public static final int POPUP_CONTENT_MAX = 10 * 1024 * 1024;

    private LobValueReader() {
    }

    /**
     * 流式读取字符型列的预览，最多 {@code maxChars + 1} 个字符。
     * 返回值长度大于 {@code maxChars} 表示内容被截断。
     */
    public static String readCharPreview(ResultSet resultSet, int column, int maxChars) throws SQLException {
        try (Reader reader = resultSet.getCharacterStream(column)) {
            if (reader == null) {
                return null;
            }
            char[] buf = new char[maxChars + 1];
            int total = 0;
            while (total < buf.length) {
                int n = reader.read(buf, total, buf.length - total);
                if (n < 0) {
                    break;
                }
                total += n;
            }
            return new String(buf, 0, total);
        } catch (IOException e) {
            throw new SQLException("Failed to read character column " + column, e);
        }
    }

    /**
     * 流式读取字符型列的完整内容，最多 {@code maxChars} 个字符。
     * 返回值长度达到 {@code maxChars} 表示内容可能被截断。
     */
    public static String readCharContent(ResultSet resultSet, int column, int maxChars) throws SQLException {
        try (Reader reader = resultSet.getCharacterStream(column)) {
            if (reader == null) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int remaining = maxChars;
            while (remaining > 0) {
                int n = reader.read(buf, 0, Math.min(buf.length, remaining));
                if (n < 0) {
                    break;
                }
                sb.append(buf, 0, n);
                remaining -= n;
            }
            return sb.toString();
        } catch (IOException e) {
            throw new SQLException("Failed to read character column " + column, e);
        }
    }

    /**
     * 流式读取字节型列，最多读取 {@code maxBytes + 1} 字节（多出 1 字节用于判断截断）。
     */
    public static byte[] readCappedBytes(ResultSet resultSet, int column, int maxBytes) throws SQLException {
        try (InputStream in = resultSet.getBinaryStream(column)) {
            if (in == null) {
                return null;
            }
            return in.readNBytes(maxBytes + 1);
        } catch (IOException e) {
            throw new SQLException("Failed to read binary column " + column, e);
        }
    }

    /** 截断到 {@code maxBytes}；入参数组长度不超过上限时原样返回。 */
    public static byte[] capBytes(byte[] bytes, int maxBytes) {
        if (bytes == null || bytes.length <= maxBytes) {
            return bytes;
        }
        byte[] capped = new byte[maxBytes];
        System.arraycopy(bytes, 0, capped, 0, maxBytes);
        return capped;
    }

    /**
     * 以 {@code hexdump -C} 格式展示字节：8 位十六进制偏移量 + 每行 16 字节
     * （两个 8 字节分组）+ ASCII 侧栏（可打印字符原样，其余显示为 .）。
     */
    public static String toHexDump(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(bytes.length * 4);
        for (int offset = 0; offset < bytes.length; offset += 16) {
            sb.append(String.format("%08x  ", offset));
            StringBuilder ascii = new StringBuilder(16);
            for (int i = 0; i < 16; i++) {
                int idx = offset + i;
                if (idx < bytes.length) {
                    byte b = bytes[idx];
                    sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                            .append(Character.forDigit(b & 0xF, 16))
                            .append(' ');
                    ascii.append(b >= 0x20 && b <= 0x7e ? (char) b : '.');
                } else {
                    sb.append("   ");
                }
                if (i == 7) {
                    sb.append(' '); // 两个 8 字节分组之间的额外空格
                }
            }
            sb.append(" |").append(ascii).append("|\n");
        }
        return sb.toString();
    }
}
