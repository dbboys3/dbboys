package com.dbboys.infra.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class TextFileLineStatsTest {

    @Test
    public void countsLinesAcrossNewlineConventionsAndEmptyFiles() throws Exception {
        Path tempDir = Files.createDirectories(Path.of("test", "build", "line-stats-test"));
        Path p1 = tempDir.resolve("crlf.sql");
        Path p2 = tempDir.resolve("no-trailing.sql");
        Path p3 = tempDir.resolve("empty.sql");
        Path p4 = tempDir.resolve("single.sql");
        try {
            Files.writeString(p1, "select 1;\r\nselect 2;\r\n", StandardCharsets.UTF_8);
            Assert.assertEquals(2L, TextFileDecoder.countLines(p1), "CRLF with trailing newline has 2 lines");

            Files.writeString(p2, "select 1;\nselect 2;", StandardCharsets.UTF_8);
            Assert.assertEquals(2L, TextFileDecoder.countLines(p2), "final line without LF counted");

            Files.write(p3, new byte[0]);
            Assert.assertEquals(0L, TextFileDecoder.countLines(p3), "empty file has 0 lines");

            Files.writeString(p4, "select 1;", StandardCharsets.UTF_8);
            Assert.assertEquals(1L, TextFileDecoder.countLines(p4), "single line without LF is 1");
        } finally {
            Files.deleteIfExists(p1);
            Files.deleteIfExists(p2);
            Files.deleteIfExists(p3);
            Files.deleteIfExists(p4);
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    public void formatsFileSizesInReadableUnits() {
        Assert.assertEquals("512B", TextFileDecoder.formatFileSize(512), "bytes unit");
        Assert.assertEquals("2.0KB", TextFileDecoder.formatFileSize(2048), "KB unit");
        Assert.assertEquals("1.5MB", TextFileDecoder.formatFileSize((long) (1.5 * 1024 * 1024)), "MB unit");
    }
}
