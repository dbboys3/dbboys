package com.dbboys.infra.util;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * 本地敏感信息（数据库/SSH 密码、AI Key）的落盘加密：AES-256-GCM，每个值随机 IV，
 * 密文直接以 Base64(IV‖密文‖认证标签) 存储，不附加文本前缀。
 * <p>
 * 密钥为首次运行时生成的随机 256 位密钥，保存于 {@code data/dbboys.key}
 * （可用系统属性 {@code dbboys.keyfile} 覆盖；POSIX 下权限设为 600）。
 * 不使用明文兼容格式：密钥文件不存在时由启动迁移把已有值按明文加密。
 */
public final class SecretCipher {
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_LENGTH = 32;
    private static final int PACKED_MIN_LENGTH = IV_LENGTH + TAG_BITS / 8 + 1;
    private static final Path KEY_FILE =
            Paths.get(System.getProperty("dbboys.keyfile", "data/dbboys.key"));

    private static final Logger log = LogManager.getLogger(SecretCipher.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static volatile SecretKeySpec key;

    private SecretCipher() {
    }

    public static boolean isEncrypted(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        return decodeEncryptedPayload(value) != null;
    }

    public static boolean hasKeyFile() {
        return Files.exists(KEY_FILE);
    }

    /** 加密明文；null 和空串原样返回。 */
    public static String encryptIfPlain(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] packed = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, packed, 0, iv.length);
            System.arraycopy(ciphertext, 0, packed, iv.length, ciphertext.length);
            return Base64.getEncoder().encodeToString(packed);
        } catch (Exception e) {
            throw new IllegalStateException("Secret encryption failed", e);
        }
    }

    /**
     * 解密当前无前缀密文。解密失败时记录错误并返回空串，由用户重新输入密码。
     */
    public static String decryptIfEncrypted(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        byte[] packed = decodeEncryptedPayload(value);
        if (packed == null) {
            log.error("Secret decryption failed (not a valid encrypted value); the stored secret is cleared");
            return "";
        }
        try {
            byte[] iv = Arrays.copyOfRange(packed, 0, IV_LENGTH);
            byte[] ciphertext = Arrays.copyOfRange(packed, IV_LENGTH, packed.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.error("Secret decryption failed (key file lost or data corrupted); the stored secret is cleared", e);
            return "";
        }
    }

    private static byte[] decodeEncryptedPayload(String value) {
        if (value == null || value.length() < 40
                || value.length() % 4 != 0) {
            return null;
        }
        try {
            byte[] packed = Base64.getDecoder().decode(value);
            if (packed.length < PACKED_MIN_LENGTH) {
                return null;
            }
            String canonical = Base64.getEncoder().encodeToString(packed);
            return canonical.equals(value) ? packed : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static SecretKeySpec key() {
        SecretKeySpec k = key;
        if (k == null) {
            synchronized (SecretCipher.class) {
                k = key;
                if (k == null) {
                    k = loadOrGenerateKey();
                    key = k;
                }
            }
        }
        return k;
    }

    private static SecretKeySpec loadOrGenerateKey() {
        try {
            if (Files.exists(KEY_FILE)) {
                byte[] encoded = Files.readAllBytes(KEY_FILE);
                byte[] raw = Base64.getDecoder().decode(new String(encoded, StandardCharsets.UTF_8).trim());
                if (raw.length != KEY_LENGTH) {
                    throw new IllegalStateException("Invalid key length in " + KEY_FILE);
                }
                return new SecretKeySpec(raw, "AES");
            }
            byte[] raw = new byte[KEY_LENGTH];
            RANDOM.nextBytes(raw);
            Path parent = KEY_FILE.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(KEY_FILE, Base64.getEncoder().encodeToString(raw), StandardCharsets.UTF_8);
            restrictPermissions(KEY_FILE);
            log.info("Generated new secret key file: {}", KEY_FILE);
            return new SecretKeySpec(raw, "AES");
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load or create secret key file: " + KEY_FILE, e);
        }
    }

    /** POSIX 系统下限制密钥文件仅属主可读写；不支持的文件系统（Windows）忽略。 */
    private static void restrictPermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows 等非 POSIX 文件系统不支持，依赖用户目录 ACL
        }
    }
}
