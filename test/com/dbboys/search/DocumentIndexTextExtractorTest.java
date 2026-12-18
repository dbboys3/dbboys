package com.dbboys.search;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Tests for {@link DocumentIndexTextExtractor}'s oversized-file guard:
 * files beyond the extraction limit must be skipped instead of being
 * loaded into memory whole.
 */
public class DocumentIndexTextExtractorTest {

    @Test
    public void oversizedFileIsSkipped() throws Exception {
        Path big = Files.createTempFile("dbboys-extract-oversize", ".md");
        try {
            // 稀疏写：把文件撑到上限以上但几乎不占磁盘/内存
            try (SeekableByteChannel channel = Files.newByteChannel(big, StandardOpenOption.WRITE)) {
                channel.position(51L * 1024 * 1024);
                channel.write(ByteBuffer.wrap(new byte[]{1}));
            }
            Assert.assertEquals("", DocumentIndexTextExtractor.extractText(big),
                    "oversized file extracts to empty text");
            Assert.assertTrue(DocumentIndexTextExtractor.extractAiSections(big).isEmpty(),
                    "oversized file extracts to no AI sections");
        } finally {
            Files.deleteIfExists(big);
        }
    }

    @Test
    public void normalFileStillExtracts() throws Exception {
        Path small = Files.createTempFile("dbboys-extract-small", ".md");
        try {
            Files.writeString(small, "# 标题\n\n正文内容");
            Assert.assertContains(DocumentIndexTextExtractor.extractText(small), "正文内容",
                    "normal markdown still extracts");
        } finally {
            Files.deleteIfExists(small);
        }
    }
}
