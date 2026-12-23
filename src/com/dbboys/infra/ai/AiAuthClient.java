package com.dbboys.infra.ai;

import com.dbboys.infra.config.ConfigManager;
import com.dbboys.infra.util.SecretCipher;
import com.dbboys.infra.util.UserDataPaths;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * AI API 配置工具。
 * API Key 加密保存在当前用户专属应用数据目录，不写入配置文件。
 */
public final class AiAuthClient {
    private static final Logger log = LogManager.getLogger(AiAuthClient.class);

    private static final String PROVIDER_DOUBAO = "doubao";
    private static final String PROVIDER_DEEPSEEK = "deepseek";
    private static final String PROVIDER_KIMI = "kimi";
    private static final String PROVIDER_QWEN = "qwen";
    private static final String DOUBAO_BASE_URL = "https://ark.cn-beijing.volces.com/api/v3";
    private static final String DEEPSEEK_BASE_URL = "https://api.deepseek.com/v1";
    private static final String KIMI_BASE_URL = "https://api.moonshot.cn/v1";
    private static final String QWEN_BASE_URL =
            "https://dashscope.aliyuncs.com/api/v2/apps/protocols/compatible-mode/v1";
    // 默认模型与下拉框候选保持一致，避免配置缺失时出现额外模型项
    private static final String DEFAULT_MODEL = "deepseek-v4-flash";
    private static final String DEEPSEEK_SHARED_TOKEN_FILE = "deepseek";

    private AiAuthClient() {}

    /**
     * 获取当前保存的 API Base URL。
     * 根据当前选择的模型返回对应官方地址。
     */
    public static String getApiBaseUrl() {
        if (isKimiModel()) {
            return KIMI_BASE_URL;
        }
        if (isDeepSeekModel()) {
            return DEEPSEEK_BASE_URL;
        }
        if (isQwenModel()) {
            return QWEN_BASE_URL;
        }
        return DOUBAO_BASE_URL;
    }

    /**
     * 获取当前请求使用的模型名（如 gpt-3.5-turbo / doubao-pro-32k 或火山方舟 endpoint_id）
     */
    public static String getModel() {
        String model = ConfigManager.getProperty("AI_MODEL", "").trim();
        if (model.isEmpty()) {
            return DEFAULT_MODEL;
        }
        return model;
    }

    public static String getCurrentProviderKey() {
        return detectProvider(getModel());
    }

    public static boolean isKimiModel() {
        return PROVIDER_KIMI.equals(getCurrentProviderKey());
    }

    public static boolean isDoubaoModel() {
        return PROVIDER_DOUBAO.equals(getCurrentProviderKey());
    }

    public static boolean isDeepSeekModel() {
        return isDeepSeekModel(getModel());
    }

    private static boolean isDeepSeekModel(String model) {
        return PROVIDER_DEEPSEEK.equals(detectProvider(model));
    }

    public static boolean isQwenModel() {
        return PROVIDER_QWEN.equals(getCurrentProviderKey());
    }

    /**
     * 设置模型名（可选，不设则用当前提供商默认）
     */
    public static void setModel(String model) {
        if (model != null) {
            ConfigManager.setProperty("AI_MODEL", model.trim());
        }
    }

    /**
     * 获取当前保存的 API Token
     */
    public static String getApiToken() {
        return getApiToken(getModel());
    }

    /**
     * 获取指定模型对应的 API Token
     */
    public static String getApiToken(String model) {
        return readApiToken(model);
    }

    /**
     * 是否已配置可用的 API（baseUrl + token 均非空）
     */
    public static boolean hasConfiguredApi() {
        String base = getApiBaseUrl();
        String token = getApiToken();
        return base != null && !base.trim().isEmpty() && token != null && !token.trim().isEmpty();
    }

    /**
     * 保存 API Token（例如用户手动粘贴）
     */
    public static void setApiToken(String token) {
        setApiToken(getModel(), token);
    }

    /**
     * 保存指定模型对应的 API Token（例如用户手动粘贴）
     */
    public static void setApiToken(String model, String token) {
        String safeToken = token == null ? "" : token.trim();
        try {
            if (safeToken.isEmpty()) {
                deleteApiToken(model);
            } else {
                writeApiToken(model, safeToken);
            }
        } catch (IOException e) {
            throw new IllegalStateException("保存 API Key 失败: " + e.getMessage(), e);
        }
    }

    public static Path getApiTokenStoragePath() {
        return resolveProviderApiTokenPath(getModel());
    }

    /**
     * 保存 API Base URL
     */
    public static void setApiBaseUrl(String baseUrl) {
        if (baseUrl != null) {
            ConfigManager.setProperty("AI_API_BASE_URL", baseUrl.trim());
        }
    }

    private static Path resolveApiTokenPath(String model) {
        String safeModel = sanitizeModelFileName(model);
        return UserDataPaths.tokensDir().resolve(safeModel);
    }

    private static Path resolveProviderApiTokenPath(String model) {
        if (isDeepSeekModel(model)) {
            return UserDataPaths.tokensDir()
                    .resolve(DEEPSEEK_SHARED_TOKEN_FILE);
        }
        return resolveApiTokenPath(model);
    }

    private static String sanitizeModelFileName(String model) {
        String safeModel = model == null ? "" : model.trim();
        if (safeModel.isEmpty()) {
            safeModel = DEFAULT_MODEL;
        }
        return safeModel.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private static String detectProvider(String model) {
        String normalized = model == null ? "" : model.trim().toLowerCase();
        if (normalized.isEmpty()) {
            return PROVIDER_DOUBAO;
        }
        if (normalized.startsWith("kimi-") || normalized.startsWith("moonshot-")) {
            return PROVIDER_KIMI;
        }
        if (normalized.startsWith("deepseek-")) {
            return PROVIDER_DEEPSEEK;
        }
        if (normalized.startsWith("qwen")
                || normalized.startsWith("qwq-")
                || normalized.startsWith("qvq-")) {
            return PROVIDER_QWEN;
        }
        return PROVIDER_DOUBAO;
    }

    private static String readApiToken(String model) {
        return readTokenFile(resolveProviderApiTokenPath(model));
    }

    private static String readTokenFile(Path tokenPath) {
        if (!Files.exists(tokenPath)) {
            return "";
        }
        try {
            return SecretCipher.decryptIfEncrypted(
                    Files.readString(tokenPath, StandardCharsets.UTF_8).trim());
        } catch (IOException e) {
            log.warn("Read AI API token failed: {}", tokenPath, e);
            return "";
        }
    }

    private static void writeApiToken(String model, String token) throws IOException {
        writeTokenFile(resolveProviderApiTokenPath(model), token);
    }

    private static void writeTokenFile(Path tokenPath, String token) throws IOException {
        Path parent = tokenPath.getParent();
        if (parent != null) {
            UserDataPaths.ensurePrivateDirectory(parent);
        }
        Files.writeString(
                tokenPath,
                SecretCipher.encryptIfPlain(token),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
        );
        UserDataPaths.restrictOwnerOnly(tokenPath);
    }

    private static void deleteApiToken(String model) throws IOException {
        Files.deleteIfExists(resolveProviderApiTokenPath(model));
    }

    public static void deleteAllApiTokens() {
        Path dir = UserDataPaths.tokensDir();
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path path : stream) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("Delete AI API token failed: {}", path, e);
                }
            }
        } catch (IOException e) {
            log.warn("Clean AI API token directory failed: {}", dir, e);
        }
        try {
            Files.deleteIfExists(dir);
        } catch (IOException e) {
            log.warn("Delete empty AI API token directory failed: {}", dir, e);
        }
    }

}
