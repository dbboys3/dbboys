package com.dbboys.infra.ai;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class AiAuthClientTest {

    @Test
    public void detectsProvidersForNewModelsAndLocal() {
        Assert.assertEquals("kimi", AiAuthClient.detectProvider("kimi-3.2-flash"), "kimi 3.2 flash provider");
        Assert.assertEquals("gpt", AiAuthClient.detectProvider("gpt-5.2"), "gpt-5.2 provider");
        Assert.assertEquals("gpt", AiAuthClient.detectProvider("GPT-5-mini"), "case-insensitive gpt provider");
        Assert.assertEquals("gemini", AiAuthClient.detectProvider("gemini-3-flash"), "gemini provider");
        Assert.assertEquals("gemini", AiAuthClient.detectProvider("gemini-2.5-flash"), "gemini 2.5 provider");
        Assert.assertEquals("local", AiAuthClient.detectProvider("local"), "local sentinel provider");
        Assert.assertEquals("deepseek", AiAuthClient.detectProvider("deepseek-v4-flash"), "deepseek provider unchanged");
        Assert.assertEquals("qwen", AiAuthClient.detectProvider("qwen3.6-plus"), "qwen provider unchanged");
        Assert.assertEquals("doubao", AiAuthClient.detectProvider("doubao-seed-2-0-mini-260215"),
                "doubao provider unchanged");
    }

    @Test
    public void normalizesLocalBaseUrlForOllamaAndCustomServers() {
        Assert.assertEquals("http://127.0.0.1:11434/v1",
                AiAuthClient.normalizeLocalBaseUrl("http://127.0.0.1:11434"),
                "bare host:port gets /v1 appended");
        Assert.assertEquals("http://127.0.0.1:11434/v1",
                AiAuthClient.normalizeLocalBaseUrl("http://127.0.0.1:11434/"),
                "trailing slash normalized");
        Assert.assertEquals("http://127.0.0.1:1234/v1",
                AiAuthClient.normalizeLocalBaseUrl("http://127.0.0.1:1234/v1/"),
                "explicit /v1 path preserved");
        Assert.assertEquals("http://localhost:8000/custom-openai",
                AiAuthClient.normalizeLocalBaseUrl("http://localhost:8000/custom-openai"),
                "custom path with slash not altered");
        Assert.assertEquals(AiAuthClient.DEFAULT_LOCAL_BASE_URL,
                AiAuthClient.normalizeLocalBaseUrl("   "),
                "blank falls back to default local base URL");
    }
}
