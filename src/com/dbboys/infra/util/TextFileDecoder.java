package com.dbboys.infra.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
