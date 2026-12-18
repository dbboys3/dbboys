package com.dbboys.infra.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Tests for {@link SecretCipher}: encryption round-trip, legacy plaintext
 * passthrough, null/empty handling, and corrupted-ciphertext behavior.
 * Uses a temporary key file via the dbboys.keyfile system property.
 */
public class SecretCipherTest {

    static {
        try {
            Path dir = Files.createTempDirectory("secret-cipher-test");
            System.setProperty("dbboys.keyfile", dir.resolve("test.key").toString());
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Test
    public void encryptDecryptRoundTrip() {
        String plain = "GBase#123!中文密码";
        String encrypted = SecretCipher.encryptIfPlain(plain);
        Assert.assertTrue(SecretCipher.isEncrypted(encrypted), "encrypted value carries ENC1: prefix");
        Assert.assertNotContains(encrypted, plain, "ciphertext must not contain plaintext");
        Assert.assertEquals(plain, SecretCipher.decryptIfEncrypted(encrypted), "round-trip restores plaintext");
    }

    @Test
    public void encryptProducesUniqueCiphertextPerCall() {
        String plain = "same-password";
        String first = SecretCipher.encryptIfPlain(plain);
        String second = SecretCipher.encryptIfPlain(plain);
        Assert.assertNotEquals(first, second, "random IV makes each encryption unique");
        Assert.assertEquals(SecretCipher.decryptIfEncrypted(first), SecretCipher.decryptIfEncrypted(second),
                "both decrypt to the same plaintext");
    }

    @Test
    public void plaintextPassesThroughUnchanged() {
        Assert.assertEquals("legacyPlain", SecretCipher.decryptIfEncrypted("legacyPlain"),
                "legacy plaintext is returned as-is");
        Assert.assertFalse(SecretCipher.isEncrypted("legacyPlain"), "plaintext is not flagged as encrypted");
    }

    @Test
    public void encryptIsIdempotent() {
        String encrypted = SecretCipher.encryptIfPlain("abc");
        Assert.assertEquals(encrypted, SecretCipher.encryptIfPlain(encrypted),
                "re-encrypting an encrypted value is a no-op");
    }

    @Test
    public void nullAndEmptyPassThrough() {
        Assert.assertNull(SecretCipher.encryptIfPlain(null), "null encrypts to null");
        Assert.assertNull(SecretCipher.decryptIfEncrypted(null), "null decrypts to null");
        Assert.assertEquals("", SecretCipher.encryptIfPlain(""), "empty encrypts to empty");
        Assert.assertEquals("", SecretCipher.decryptIfEncrypted(""), "empty decrypts to empty");
    }

    @Test
    public void corruptedCiphertextYieldsEmpty() {
        Assert.assertEquals("", SecretCipher.decryptIfEncrypted("ENC1:not-valid-base64!!!"),
                "corrupted value decrypts to empty string");
    }
}
