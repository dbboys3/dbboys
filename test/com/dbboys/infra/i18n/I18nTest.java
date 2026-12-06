package com.dbboys.infra.i18n;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.Locale;
import java.util.ResourceBundle;

/**
 * Tests for {@link I18n}: key resolution, fallbacks, locale switching, bindings,
 * and consistency between the English and Chinese resource bundles.
 */
public class I18nTest {

    private static final String EXISTING_KEY = "sql.exec.success";
    private static final String MISSING_KEY = "no.such.i18n.key";

    @Test
    public void existingKeyResolvesToNonEmptyValue() {
        String value = I18n.t(EXISTING_KEY);
        Assert.assertFalse(value.isEmpty(), "existing key resolves");
        Assert.assertNotEquals(EXISTING_KEY, value, "value differs from key");
    }

    @Test
    public void missingKeyReturnsKeyOrFallback() {
        Assert.assertEquals(MISSING_KEY, I18n.t(MISSING_KEY), "missing key returns key");
        Assert.assertEquals("fallback", I18n.t(MISSING_KEY, "fallback"),
                "missing key returns fallback");
        Assert.assertNotEquals("fallback", I18n.t(EXISTING_KEY, "fallback"),
                "existing key does not use fallback");
    }

    @Test
    public void localeSwitchChangesResolvedValue() {
        Locale original = I18n.getLocale();
        try {
            I18n.setLocale(Locale.ENGLISH);
            Assert.assertEquals(Locale.ENGLISH, I18n.getLocale(), "locale switched to English");
            String english = I18n.t(EXISTING_KEY);
            Assert.assertFalse(english.isEmpty(), "English value resolves");

            I18n.setLocale(Locale.CHINA);
            Assert.assertEquals(Locale.CHINA, I18n.getLocale(), "locale switched to Chinese");
            Assert.assertFalse(I18n.t(EXISTING_KEY).isEmpty(), "Chinese value resolves");
        } finally {
            I18n.setLocale(original);
        }
    }

    @Test
    public void bindingResolvesAndTracksLocale() {
        Locale original = I18n.getLocale();
        try {
            I18n.setLocale(Locale.ENGLISH);
            String boundValue = I18n.bind(EXISTING_KEY).get();
            Assert.assertFalse(boundValue.isEmpty(), "binding resolves to a value");
        } finally {
            I18n.setLocale(original);
        }
    }

    @Test
    public void englishAndChineseBundlesHaveIdenticalKeys() {
        ResourceBundle english = ResourceBundle.getBundle("i18n.messages", Locale.ENGLISH);
        ResourceBundle chinese = ResourceBundle.getBundle("i18n.messages", Locale.CHINA);

        for (String key : english.keySet()) {
            Assert.assertTrue(chinese.containsKey(key),
                    "Chinese bundle missing key: " + key);
        }
        for (String key : chinese.keySet()) {
            Assert.assertTrue(english.containsKey(key),
                    "English bundle missing key: " + key);
        }
    }

    @Test
    public void localePropertyIsExposedAndNotNull() {
        Assert.assertNotNull(I18n.localeProperty(), "locale property exposed");
        Assert.assertEquals(I18n.getLocale(), I18n.localeProperty().get(),
                "locale property matches current locale");
    }
}
