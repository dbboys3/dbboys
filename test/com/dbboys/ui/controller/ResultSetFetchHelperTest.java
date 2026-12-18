package com.dbboys.ui.controller;

import com.dbboys.infra.db.LobValueReader;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class ResultSetFetchHelperTest {

    @Test
    public void classifiesCharacterAndBinaryLargeObjectAliases() {
        for (String typeName : new String[]{
                "CLOB", "NCLOB", "DBCLOB", "TEXT", "NTEXT",
                "TINYTEXT", "MEDIUMTEXT", "LONGTEXT", "LONG VARCHAR",
                "CHARACTER LARGE OBJECT", "VARCHAR(MAX)", "NVARCHAR(MAX)"}) {
            Assert.assertEquals(ResultSetFetchHelper.LobKind.CHAR,
                    ResultSetFetchHelper.lobKindOf(typeName),
                    "character LOB alias: " + typeName);
        }
        for (String typeName : new String[]{
                "BYTE", "BLOB", "TINYBLOB", "MEDIUMBLOB", "LONGBLOB",
                "BYTEA", "IMAGE", "LONG RAW", "LONG VARBINARY",
                "BINARY LARGE OBJECT", "VARBINARY(MAX)"}) {
            Assert.assertEquals(ResultSetFetchHelper.LobKind.BINARY,
                    ResultSetFetchHelper.lobKindOf(typeName),
                    "binary LOB alias: " + typeName);
        }
        Assert.assertEquals(ResultSetFetchHelper.LobKind.NONE,
                ResultSetFetchHelper.lobKindOf("VARCHAR"),
                "ordinary VARCHAR is not a LOB");
        Assert.assertEquals(ResultSetFetchHelper.LobKind.NONE,
                ResultSetFetchHelper.lobKindOf("VARBINARY"),
                "ordinary VARBINARY is not a LOB");
    }

    @Test
    public void characterPreviewAddsHintOnlyWhenOverOneHundredCharacters() {
        String exact = "x".repeat(ResultSetFetchHelper.LOB_PREVIEW_CHARS);
        Assert.assertEquals(exact, ResultSetFetchHelper.lobPreview(exact),
                "exactly 100 characters must not show a truncation hint");

        String longer = "y".repeat(ResultSetFetchHelper.LOB_PREVIEW_CHARS) + "z";
        String expected = "y".repeat(ResultSetFetchHelper.LOB_PREVIEW_CHARS)
                + I18n.t("resultset.lob.truncated", " …[仅前100字符]");
        Assert.assertEquals(expected, ResultSetFetchHelper.lobPreview(longer),
                "over 100 characters must show a truncation hint");
        Assert.assertEquals(expected,
                ResultSetFetchHelper.characterLobPreview(longer),
                "the result row itself must contain the character truncation hint");
        Assert.assertEquals(expected,
                ResultSetFetchHelper.lobPreview(expected),
                "cell formatting must not duplicate the stored character hint");
    }

    @Test
    public void binaryPreviewKeepsHintAfterCellFormatting() {
        byte[] exact = "a".repeat(100).getBytes(StandardCharsets.UTF_8);
        String exactPreview = ResultSetFetchHelper.binaryLobPreview(exact, false);
        Assert.assertEquals(LobValueReader.toHexDump(exact), exactPreview,
                "exactly 100 bytes must not show a truncation hint");

        byte[] overLimit = "b".repeat(101).getBytes(StandardCharsets.UTF_8);
        String binaryPreview = ResultSetFetchHelper.binaryLobPreview(
                Arrays.copyOf(overLimit, 100), true);
        String expected = LobValueReader.toHexDump(Arrays.copyOf(overLimit, 100))
                + I18n.t("resultset.binary.truncated", " …[仅前100字节]");
        Assert.assertEquals(expected, binaryPreview,
                "over 100 bytes keeps the first 100 bytes and shows a hint");
        Assert.assertEquals(binaryPreview.replace("\n", "↵"),
                ResultSetFetchHelper.lobPreview(
                        binaryPreview, ResultSetFetchHelper.LobKind.BINARY),
                "cell formatting only renders line breaks and keeps the hint");
    }

    @Test
    public void binaryPreviewUsesTheSameHexDumpAsThePopup() {
        byte[] bytes = new byte[]{0x41, 0x0A, 0x7F, (byte) 0xFF, 0x20, 0x5A};
        Assert.assertEquals(LobValueReader.toHexDump(bytes),
                ResultSetFetchHelper.binaryLobPreview(bytes, false),
                "result preview must use the popup byte-view format");
    }
}
