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
    private static final String PROVIDER_GPT = "gpt";
    private static final String PROVIDER_GEMINI = "gemini";
    private static final String PROVIDER_GLM = "glm";
    private static final String PROVIDER_HUNYUAN = "hunyuan";
    private static final String PROVIDER_LOCAL = "local";
    public static final String LOCAL_MODEL_ID = "local";
    public static final String DEFAULT_LOCAL_MODEL_NAME = "qwen2.5:7b";
    public static final String DEFAULT_LOCAL_BASE_URL = "http://127.0.0.1:11434/v1";
    private static final String DOUBAO_BASE_URL = "https://ark.cn-beijing.volces.com/api/v3";
    private static final String DEEPSEEK_BASE_URL = "https://api.deepseek.com/v1";
    private static final String KIMI_BASE_URL = "https://api.moonshot.cn/v1";
    private static final String GPT_BASE_URL = "https://api.openai.com/v1";
    private static final String GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/openai";
    private static final String GLM_BASE_URL = "https://open.bigmodel.cn/api/paas/v4";
    private static final String HUNYUAN_BASE_URL = "https://tokenhub.tencentmaas.com/v1";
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
        switch (getCurrentProviderKey()) {
            case PROVIDER_LOCAL:
                return getLocalBaseUrl();
            case PROVIDER_KIMI:
                return KIMI_BASE_URL;
            case PROVIDER_GPT:
                return GPT_BASE_URL;
            case PROVIDER_GEMINI:
                return GEMINI_BASE_URL;
            case PROVIDER_GLM:
                return GLM_BASE_URL;
            case PROVIDER_HUNYUAN:
                return HUNYUAN_BASE_URL;
            case PROVIDER_DEEPSEEK:
                return DEEPSEEK_BASE_URL;
            case PROVIDER_QWEN:
                return QWEN_BASE_URL;
            default:
                return DOUBAO_BASE_URL;
        }
    }

    /**
     * 获取当前请求使用的模型名（本地模型返回配置的本地模型名，其余返回选择的模型 ID）
     */
    public static String getModel() {
        if (PROVIDER_LOCAL.equals(getCurrentProviderKey())) {
            return getLocalModelName();
        }
        return getRawSelectedModel();
    }

    public static String getCurrentProviderKey() {
        return detectProvider(getRawSelectedModel());
    }

    /** 下拉框选中项 ID（本地模型固定为 "local"，区别于 getModel() 返回的实际请求模型名）。 */
    public static String getSelectedModelId() {
        return getRawSelectedModel();
    }

    private static String getRawSelectedModel() {
        String model = ConfigManager.getProperty("AI_MODEL", "").trim();
        return model.isEmpty() ? DEFAULT_MODEL : model;
    }

    public static String getLocalModelName() {
        String name = ConfigManager.getProperty("AI_LOCAL_MODEL_NAME", DEFAULT_LOCAL_MODEL_NAME).trim();
        return name.isEmpty() ? DEFAULT_LOCAL_MODEL_NAME : name;
    }

    public static void setLocalModelName(String modelName) {
        if (modelName != null) {
            ConfigManager.setProperty("AI_LOCAL_MODEL_NAME", modelName.trim());
        }
    }

    public static String getLocalBaseUrl() {
        String url = ConfigManager.getProperty("AI_LOCAL_BASE_URL", DEFAULT_LOCAL_BASE_URL).trim();
        return normalizeLocalBaseUrl(url.isEmpty() ? DEFAULT_LOCAL_BASE_URL : url);
    }

    public static void setLocalBaseUrl(String baseUrl) {
        if (baseUrl != null) {
            ConfigManager.setProperty("AI_LOCAL_BASE_URL", normalizeLocalBaseUrl(baseUrl));
        }
    }

    /** 归一化 OpenAI 兼容 Base URL；只填 host:port 根地址时自动补 /v1（如 Ollama 默认地址）。 */
    static String normalizeLocalBaseUrl(String rawUrl) {
        String url = rawUrl == null ? "" : rawUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.isEmpty()) {
            return DEFAULT_LOCAL_BASE_URL;
        }
        if (url.matches("(?i)^https?://[^/]+$")) {
            return url + "/v1";
        }
        return url;
    }

    public static boolean isKimiModel() {
        return PROVIDER_KIMI.equals(getCurrentProviderKey());
    }

    public static boolean isDoubaoModel() {
        return PROVIDER_DOUBAO.equals(getCurrentProviderKey());
    }

    public static boolean isDeepSeekModel() {
        return PROVIDER_DEEPSEEK.equals(getCurrentProviderKey());
    }

    private static boolean isDeepSeekModel(String model) {
        return PROVIDER_DEEPSEEK.equals(detectProvider(model));
    }

    public static boolean isQwenModel() {
        return PROVIDER_QWEN.equals(getCurrentProviderKey());
    }

    public static boolean isGptModel() {
        return PROVIDER_GPT.equals(getCurrentProviderKey());
    }

    public static boolean isGeminiModel() {
        return PROVIDER_GEMINI.equals(getCurrentProviderKey());
    }

    public static boolean isLocalModel() {
        return PROVIDER_LOCAL.equals(getCurrentProviderKey());
    }

    public static boolean isGlmModel() {
        return PROVIDER_GLM.equals(getCurrentProviderKey());
    }

    public static boolean isHunyuanModel() {
        return PROVIDER_HUNYUAN.equals(getCurrentProviderKey());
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
        return readApiTokenForSelection(getRawSelectedModel());
    }

    /**
     * 获取指定模型对应的 API Token
     */
    public static String getApiToken(String model) {
        return readApiTokenForSelection(model);
    }

    /**
     * 是否已配置可用的 API（baseUrl + token 均非空）
     */
    public static boolean hasConfiguredApi() {
        String base = getApiBaseUrl();
        if (base == null || base.trim().isEmpty()) {
            return false;
        }
        if (isLocalModel()) {
            return true;
        }
        String token = getApiToken();
        return token != null && !token.trim().isEmpty();
    }

    /**
     * 保存 API Token（例如用户手动粘贴）
     */
    public static void setApiToken(String token) {
        setApiTokenForSelection(getRawSelectedModel(), token);
    }

    /**
     * 保存指定模型对应的 API Token（例如用户手动粘贴）
     */
    public static void setApiToken(String model, String token) {
        setApiTokenForSelection(model, token);
    }

    private static void setApiTokenForSelection(String model, String token) {
        String safeToken = token == null ? "" : token.trim();
        Path path = resolveProviderApiTokenPath(model);
        try {
            if (safeToken.isEmpty()) {
                Files.deleteIfExists(path);
            } else {
                writeTokenFile(path, safeToken);
            }
        } catch (IOException e) {
            throw new IllegalStateException("保存 API Key 失败: " + e.getMessage(), e);
        }
    }

    public static Path getApiTokenStoragePath() {
        return resolveProviderApiTokenPath(getRawSelectedModel());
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
        String provider = detectProvider(model);
        switch (provider) {
            case PROVIDER_DEEPSEEK:
                return UserDataPaths.tokensDir().resolve(DEEPSEEK_SHARED_TOKEN_FILE);
            case PROVIDER_GPT:
                return UserDataPaths.tokensDir().resolve("gpt");
            case PROVIDER_GEMINI:
                return UserDataPaths.tokensDir().resolve("gemini");
            case PROVIDER_GLM:
                return UserDataPaths.tokensDir().resolve("glm");
            case PROVIDER_HUNYUAN:
                return UserDataPaths.tokensDir().resolve("hunyuan");
            case PROVIDER_LOCAL:
                return UserDataPaths.tokensDir().resolve("local");
            default:
                return resolveApiTokenPath(model);
        }
    }

    private static String sanitizeModelFileName(String model) {
        String safeModel = model == null ? "" : model.trim();
        if (safeModel.isEmpty()) {
            safeModel = DEFAULT_MODEL;
        }
        return safeModel.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    static String detectProvider(String model) {
        String normalized = model == null ? "" : model.trim().toLowerCase();
        if (normalized.isEmpty()) {
            return PROVIDER_DOUBAO;
        }
        if (normalized.equals(LOCAL_MODEL_ID) || normalized.startsWith("local-")) {
            return PROVIDER_LOCAL;
        }
        if (normalized.startsWith("kimi-") || normalized.startsWith("moonshot-")) {
            return PROVIDER_KIMI;
        }
        if (normalized.startsWith("deepseek-")) {
            return PROVIDER_DEEPSEEK;
        }
        if (normalized.startsWith("gpt-") || normalized.startsWith("o1-")
                || normalized.startsWith("o3-") || normalized.startsWith("o4-")) {
            return PROVIDER_GPT;
        }
        if (normalized.startsWith("gemini-") || normalized.startsWith("gemini_")) {
            return PROVIDER_GEMINI;
        }
        if (normalized.startsWith("glm")) {
            return PROVIDER_GLM;
        }
        if (normalized.startsWith("hunyuan") || normalized.startsWith("hy4") || normalized.startsWith("hy3")) {
            return PROVIDER_HUNYUAN;
        }
        if (normalized.startsWith("qwen")
                || normalized.startsWith("qwq-")
                || normalized.startsWith("qvq-")) {
            return PROVIDER_QWEN;
        }
        return PROVIDER_DOUBAO;
    }

    private static String readApiTokenForSelection(String model) {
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
