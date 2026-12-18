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
 * 密文以 {@value #PREFIX} 前缀 + Base64(IV‖密文‖认证标签) 存储。
 * <p>
 * 密钥为首次运行时生成的随机 256 位密钥，保存于 {@code data/dbboys.key}
 * （可用系统属性 {@code dbboys.keyfile} 覆盖；POSIX 下权限设为 600）。
 * 无 {@value #PREFIX} 前缀的值按历史明文处理原样返回，由存储层写回时透明升级加密。
 */
public final class SecretCipher {
    public static final String PREFIX = "ENC1:";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_LENGTH = 32;
    private static final Path KEY_FILE =
            Paths.get(System.getProperty("dbboys.keyfile", "data/dbboys.key"));

    private static final Logger log = LogManager.getLogger(SecretCipher.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static volatile SecretKeySpec key;

    private SecretCipher() {
    }

    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    /** 加密明文；null/空串/已加密的值原样返回。 */
    public static String encryptIfPlain(String value) {
        if (value == null || value.isEmpty() || isEncrypted(value)) {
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
            return PREFIX + Base64.getEncoder().encodeToString(packed);
        } catch (Exception e) {
            throw new IllegalStateException("Secret encryption failed", e);
        }
    }

    /**
     * 解密带 {@value #PREFIX} 前缀的值；明文（历史数据）原样返回。
     * 解密失败（密钥丢失/数据损坏）时记录错误并返回空串，由用户重新输入密码。
     */
    public static String decryptIfEncrypted(String value) {
        if (!isEncrypted(value)) {
            return value;
        }
        try {
            byte[] packed = Base64.getDecoder().decode(value.substring(PREFIX.length()));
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
