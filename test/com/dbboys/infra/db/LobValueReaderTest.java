package com.dbboys.infra.db;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.Arrays;

/**
 * Tests for {@link LobValueReader}: preview truncation, capped binary reads
 * and content loading limits, using a Proxy-based ResultSet stub.
 */
public class LobValueReaderTest {

    private static ResultSet rsWith(String clob, byte[] blob) {
        return (ResultSet) Proxy.newProxyInstance(
                LobValueReaderTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getCharacterStream" -> clob == null ? null : new StringReader(clob);
                    case "getBinaryStream" -> blob == null ? null : new ByteArrayInputStream(blob);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static String repeat(String s, int count) {
        return s.repeat(count);
    }

    @Test
    public void charPreviewReadsAtMostLimitPlusOne() throws Exception {
        ResultSet rs = rsWith(repeat("x", 250), null);
        String preview = LobValueReader.readCharPreview(rs, 1, 100);
        Assert.assertEquals(101, preview.length(), "preview holds maxChars + 1 for truncation detection");
    }

    @Test
    public void charPreviewShortContentUnchanged() throws Exception {
        ResultSet rs = rsWith("短文本abc", null);
        Assert.assertEquals("短文本abc", LobValueReader.readCharPreview(rs, 1, 100), "short content passes through");
    }

    @Test
    public void charPreviewNullStream() throws Exception {
        ResultSet rs = rsWith(null, null);
        Assert.assertNull(LobValueReader.readCharPreview(rs, 1, 100), "null stream yields null");
    }

    @Test
    public void charContentHonoursLimit() throws Exception {
        ResultSet rs = rsWith(repeat("y", 20_000), null);
        String content = LobValueReader.readCharContent(rs, 1, 10_000);
        Assert.assertEquals(10_000, content.length(), "content read stops at the limit");
    }

    @Test
    public void cappedBytesReadsLimitPlusOne() throws Exception {
        byte[] blob = new byte[250];
        Arrays.fill(blob, (byte) 7);
        ResultSet rs = rsWith(null, blob);
        byte[] raw = LobValueReader.readCappedBytes(rs, 1, 100);
        Assert.assertEquals(101, raw.length, "binary preview holds maxBytes + 1 for truncation detection");
        byte[] capped = LobValueReader.capBytes(raw, 100);
        Assert.assertEquals(100, capped.length, "capBytes trims to the limit");
        Assert.assertEquals(Byte.valueOf((byte) 7), Byte.valueOf(capped[99]), "content preserved");
    }

    @Test
    public void capBytesKeepsShortArrays() {
        byte[] small = {1, 2, 3};
        Assert.assertTrue(LobValueReader.capBytes(small, 100) == small, "short array returned as-is");
        Assert.assertNull(LobValueReader.capBytes(null, 100), "null stays null");
    }

    @Test
    public void utf8MultiBytePreviewCountsChars() throws Exception {
        String content = repeat("汉", 150);
        ResultSet rs = rsWith(content, null);
        String preview = LobValueReader.readCharPreview(rs, 1, 100);
        Assert.assertEquals(101, preview.length(), "preview counts characters, not bytes");
    }

    @Test
    public void hexDumpMatchesCanonicalFormat() {
        // "Hello World" + 00 01 1f 7f 80 ff + "end"：覆盖多行、末行不足 16 字节、不可打印字节
        byte[] data = new byte[]{
                'H', 'e', 'l', 'l', 'o', ' ', 'W', 'o', 'r', 'l', 'd',
                0x00, 0x01, 0x1f, 0x7f, (byte) 0x80,
                (byte) 0xff, 'e', 'n', 'd'};
        String expected =
                "00000000  48 65 6c 6c 6f 20 57 6f  72 6c 64 00 01 1f 7f 80  |Hello World.....|\n"
                        + "00000010  ff 65 6e 64" + " ".repeat(38) + " |.end|\n";
        Assert.assertEquals(expected, LobValueReader.toHexDump(data), "hexdump -C layout");
    }

    @Test
    public void hexDumpEdgeCases() {
        Assert.assertEquals("", LobValueReader.toHexDump(new byte[0]), "empty input yields empty output");
        Assert.assertEquals("", LobValueReader.toHexDump(null), "null input yields empty output");
        Assert.assertEquals("00000000  41" + " ".repeat(47) + " |A|\n",
                LobValueReader.toHexDump(new byte[]{'A'}), "single byte padded to full field width");
        Assert.assertEquals(
                "00000000  30 31 32 33 34 35 36 37  38 39 61 62 63 64 65 66  |0123456789abcdef|\n",
                LobValueReader.toHexDump("0123456789abcdef".getBytes(StandardCharsets.UTF_8)),
                "exactly 16 bytes fills one line");
    }
}
