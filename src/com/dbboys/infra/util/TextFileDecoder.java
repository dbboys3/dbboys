package com.dbboys.infra.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * Decodes local text files without leaking charset exceptions to the UI.
 */
public final class TextFileDecoder {
    private static final Logger log = LogManager.getLogger(TextFileDecoder.class);

    private static final Charset GB18030 = Charset.forName("GB18030");

    private TextFileDecoder() {
    }

    public static String readString(Path path) throws IOException {
        return decode(Files.readAllBytes(path));
    }

    /** 仅读取文件前 64KB 探测编码，供大文件流式读取选择 InputStreamReader 编码；BOM 由调用方读取后跳过。 */
    public static Charset detectCharset(Path path) throws IOException {
        byte[] sample;
        try (java.io.InputStream in = Files.newInputStream(path)) {
            byte[] buffer = new byte[65536];
            int total = 0;
            int n;
            while (total < buffer.length && (n = in.read(buffer, total, buffer.length - total)) > 0) {
                total += n;
            }
            sample = new byte[total];
            System.arraycopy(buffer, 0, sample, 0, total);
        }
        if (sample.length == 0) {
            return StandardCharsets.UTF_8;
        }
        if (startsWith(sample, 0xEF, 0xBB, 0xBF)) {
            return StandardCharsets.UTF_8;
        }
        if (startsWith(sample, 0xFF, 0xFE)) {
            return StandardCharsets.UTF_16LE;
        }
        if (startsWith(sample, 0xFE, 0xFF)) {
            return StandardCharsets.UTF_16BE;
        }
        if (decodeStrict(sample, 0, StandardCharsets.UTF_8) != null) {
            return StandardCharsets.UTF_8;
        }
        if (decodeStrict(sample, 0, GB18030) != null) {
            return GB18030;
        }
        return StandardCharsets.UTF_8;
    }

    /** Counts LF-terminated lines; a trailing partial line without LF counts as one line. */
    public static long countLines(Path path) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long newlines = 0;
        long totalBytes = 0;
        int lastByte = -1;
        try (java.io.InputStream in = Files.newInputStream(path)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                totalBytes += read;
                for (int i = 0; i < read; i++) {
                    if (buffer[i] == (byte) '\n') {
                        newlines++;
                    }
                }
                lastByte = buffer[read - 1] & 0xFF;
            }
        }
        if (totalBytes == 0) {
            return 0;
        }
        return newlines + (lastByte == '\n' ? 0 : 1);
    }

    public static String formatFileSize(long bytes) {
        if (bytes < 1024) {
            return Math.max(0, bytes) + "B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format(Locale.ROOT, "%.1fKB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format(Locale.ROOT, "%.1fMB", mb);
        }
        return String.format(Locale.ROOT, "%.1fGB", mb / 1024.0);
    }

    public static String decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        if (startsWith(bytes, 0xEF, 0xBB, 0xBF)) {
            return new String(bytes, 3, bytes.length - 3,
                    StandardCharsets.UTF_8);
        }
        if (startsWith(bytes, 0xFF, 0xFE)) {
            return decodeReplacing(bytes, 2, StandardCharsets.UTF_16LE);
        }
        if (startsWith(bytes, 0xFE, 0xFF)) {
            return decodeReplacing(bytes, 2, StandardCharsets.UTF_16BE);
        }
        String utf8 = decodeStrict(bytes, 0, StandardCharsets.UTF_8);
        if (utf8 != null) {
            return utf8;
        }
        String gb18030 = decodeStrict(bytes, 0, GB18030);
        return gb18030 != null
                ? gb18030
                : decodeReplacing(bytes, 0, StandardCharsets.UTF_8);
    }

    private static String decodeStrict(
            byte[] bytes, int offset, Charset charset) {
        try {
            return charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(
                            bytes, offset, bytes.length - offset))
                    .toString();
        } catch (CharacterCodingException ex) {
            log.debug("Strict charset decode failed during encoding detection, trying fallback", ex);
            return null;
        }
    }

    private static String decodeReplacing(
            byte[] bytes, int offset, Charset charset) {
        try {
            return charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
                    .decode(ByteBuffer.wrap(
                            bytes, offset, bytes.length - offset))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalStateException(
                    "Replacement decoding unexpectedly failed", ex);
        }
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
