package com.dbboys.infra.config;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.Map;

public class ConfigManagerDefaultsTest {

    @Test
    public void defaultsCoverAllKnownConfigKeysWithExpectedValues() {
        Map<String, String> defaults = ConfigManager.getDefaults();
        Assert.assertEquals("deepseek-v4-flash", defaults.get("AI_MODEL"), "default AI model");
        Assert.assertEquals("180", defaults.get("CONNECT_KEEPALIVE_SECONDS"), "default keepalive");
        Assert.assertEquals("0", defaults.get("DEFAULT_LISTVIEW_TAB"), "default listview tab");
        Assert.assertEquals("200", defaults.get("RESULT_FETCH_PER_TIME"), "default fetch size");
        Assert.assertEquals("0.2", defaults.get("SPLIT_DRIVER_MAIN"), "default main split");
        Assert.assertEquals("0.6", defaults.get("SPLIT_DRIVER_SQL"), "default sql split");
        Assert.assertEquals("13", defaults.get("SQL_EDITOR_FONT_SIZE"), "default editor font size");
        Assert.assertEquals("13", defaults.get("SSH_TERMINAL_FONT_SIZE"), "default terminal font size");
        Assert.assertEquals("false", defaults.get("SSH_TERMINAL_RAWLOG"), "default terminal rawlog");
        Assert.assertEquals("zh-CN", defaults.get("UI_LANG"), "default language");
        Assert.assertEquals("dark", defaults.get("UI_THEME"), "default theme");
        Assert.assertTrue(!defaults.containsKey("AUTOCOMPLETE_ENABLED")
                && !defaults.containsKey("AUTOCOMPLETE_TRIGGER_DELAY_MS"), "autocomplete keys use code defaults only");

        Assert.assertEquals("true", defaults.get("EXPORT_SQL_CHECK_LOB"), "default export lob check");
        Assert.assertEquals("true", defaults.get("EXPORT_DATA_PROMPT_MASK"), "default export mask prompt");
        Assert.assertEquals("AUTO", defaults.get("EXPORT_MASK_DEFAULT_STRING"), "default string mask rule");
        Assert.assertEquals("NONE", defaults.get("EXPORT_MASK_DEFAULT_NUMERIC"), "default numeric mask rule");
        Assert.assertEquals("NONE", defaults.get("EXPORT_MASK_DEFAULT_DATE"), "default date mask rule");
        Assert.assertEquals("NONE", defaults.get("EXPORT_MASK_DEFAULT_LOB"), "default lob mask rule");
        Assert.assertEquals("[]", defaults.get("EXPORT_MASK_STRING_REPLACEMENTS"), "default empty replacements json");
        Assert.assertTrue(!defaults.containsKey("AI_API_BASE_URL"), "legacy non-read AI_API_BASE_URL not part of defaults");
    }
}
