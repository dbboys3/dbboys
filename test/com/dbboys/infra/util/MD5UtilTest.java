package com.dbboys.infra.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

/**
 * Tests for {@link MD5Util}: file checksum calculation and hex formatting.
 */
public class MD5UtilTest {

    @Test
    public void md5ChecksumMatchesKnownDigest() throws Exception {
        Path file = Files.createTempFile("dbboys-md5-test", ".txt");
        try {
            Files.writeString(file, "hello", StandardCharsets.UTF_8);
            Assert.assertEquals("5d41402abc4b2a76b9719d911017c592",
                    MD5Util.getMD5Checksum(file.toString()), "md5 of 'hello'");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    public void md5ChecksumOfEmptyFileMatchesKnownDigest() throws Exception {
        Path file = Files.createTempFile("dbboys-md5-empty", ".txt");
        try {
            Files.write(file, new byte[0]);
            Assert.assertEquals("d41d8cd98f00b204e9800998ecf8427e",
                    MD5Util.getMD5Checksum(file.toString()), "md5 of empty file");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    public void md5ChecksumHandlesUtf8AndMultipleReads() throws Exception {
        Path file = Files.createTempFile("dbboys-md5-utf8", ".txt");
        try {
            String content = "line1\n\u4e2d\u6587\nthe quick brown fox jumps over the lazy dog";
            Files.writeString(file, content, StandardCharsets.UTF_8);

            MessageDigest digest = MessageDigest.getInstance("MD5");
            digest.update(content.getBytes(StandardCharsets.UTF_8));
            StringBuilder expected = new StringBuilder();
            for (byte b : digest.digest()) {
                expected.append(Integer.toString((b & 0xff) + 0x100, 16).substring(1));
            }
            Assert.assertEquals(expected.toString(),
                    MD5Util.getMD5Checksum(file.toString()), "md5 of utf-8 content");
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
