package com.dbboys.infra.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

public class TextFileDecoderTest {

    @Test
    public void decodesUtf8WithOrWithoutBom() {
        String text = "中文 text";
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        Assert.assertEquals(text, TextFileDecoder.decode(utf8),
                "plain UTF-8 file");

        byte[] withBom = new byte[utf8.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(utf8, 0, withBom, 3, utf8.length);
        Assert.assertEquals(text, TextFileDecoder.decode(withBom),
                "UTF-8 BOM is removed");
    }

    @Test
    public void fallsBackToGb18030ForGbkText() {
        String text = "中文字符，GBK 文件";
        byte[] gbk = text.getBytes(Charset.forName("GBK"));
        Assert.assertEquals(text, TextFileDecoder.decode(gbk),
                "GBK text is decoded through the GB18030 fallback");
    }

    @Test
    public void malformedBytesNeverLeakCharacterCodingException() {
        String decoded = TextFileDecoder.decode(
                new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0xFF});
        Assert.assertNotNull(decoded,
                "invalid text data yields replacement characters");
    }
}
