package com.dbboys.infra.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Tests for {@link SecretCipher}: encryption round-trip, plaintext pass-through,
 * null/empty handling, and corrupted-ciphertext behavior.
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
        Assert.assertTrue(SecretCipher.isEncrypted(encrypted),
                "encrypted value is recognized without a text prefix");
        Assert.assertNotContains(encrypted, "ENC1:",
                "new ciphertext must not carry the legacy prefix");
        Assert.assertNotContains(encrypted, plain, "ciphertext must not contain plaintext");
        Assert.assertEquals(plain, SecretCipher.decryptIfEncrypted(encrypted), "round-trip restores plaintext");
        Assert.assertTrue(SecretCipher.hasKeyFile(),
                "encryption creates the key file used by startup migration");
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
    public void plaintextPassesThroughUntilMigrated() {
        Assert.assertEquals("legacyPlain", SecretCipher.decryptIfEncrypted("legacyPlain"),
                "legacy plaintext is preserved so upgraded connections still work");
        Assert.assertEquals("pass!@#with:symbols/and+base64likechars1234567890123456789",
                SecretCipher.decryptIfEncrypted("pass!@#with:symbols/and+base64likechars1234567890123456789"),
                "long non-base64 plaintext passes through unchanged");
        Assert.assertFalse(SecretCipher.isEncrypted("legacyPlain"), "plaintext is not flagged as encrypted");
    }

    @Test
    public void nullAndEmptyPassThrough() {
        Assert.assertNull(SecretCipher.encryptIfPlain(null), "null encrypts to null");
        Assert.assertNull(SecretCipher.decryptIfEncrypted(null), "null decrypts to null");
        Assert.assertEquals("", SecretCipher.encryptIfPlain(""), "empty encrypts to empty");
        Assert.assertEquals("", SecretCipher.decryptIfEncrypted(""), "empty decrypts to empty");
    }

    @Test
    public void corruptedPrefixlessCiphertextYieldsEmpty() {
        String encrypted = SecretCipher.encryptIfPlain("corrupted-cipher");
        int index = encrypted.length() / 2;
        char original = encrypted.charAt(index);
        char replacement = original == 'A' ? 'B' : 'A';
        String corrupted = encrypted.substring(0, index)
                + replacement + encrypted.substring(index + 1);
        Assert.assertEquals("", SecretCipher.decryptIfEncrypted(corrupted),
                "an authenticated ciphertext that fails verification is cleared");
    }
}
