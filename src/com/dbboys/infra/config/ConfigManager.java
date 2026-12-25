package com.dbboys.infra.config;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.*;
import java.util.Map;
import java.util.Properties;

public class ConfigManager {
    private static final Logger log = LogManager.getLogger(ConfigManager.class);
    private static Properties properties = new Properties();
    private static String filePath="etc/config.properties";
    private static final Map<String, String> DEFAULTS = Map.ofEntries(
        Map.entry("AI_MODEL", "deepseek-v4-flash"),

        Map.entry("CONNECT_KEEPALIVE_SECONDS", "180"),
        Map.entry("DEFAULT_LISTVIEW_TAB", "0"),
        Map.entry("RESULT_FETCH_PER_TIME", "200"),
        Map.entry("SPLIT_DRIVER_MAIN", "0.2"),
        Map.entry("SQL_EDITOR_FONT_SIZE", "13"),
        Map.entry("SSH_TERMINAL_FONT_SIZE", "13"),
        Map.entry("SSH_TERMINAL_RAWLOG", "false"),
        Map.entry("UI_LANG", "zh-CN"),
        Map.entry("UI_THEME", "dark"),
        Map.entry("EXPORT_SQL_CHECK_LOB", "true"),
        Map.entry("EXPORT_DATA_PROMPT_MASK", "true"),
        Map.entry("EXPORT_MASK_DEFAULT_STRING", "AUTO"),
        Map.entry("EXPORT_MASK_DEFAULT_NUMERIC", "NONE"),
        Map.entry("EXPORT_MASK_DEFAULT_DATE", "NONE"),
        Map.entry("EXPORT_MASK_DEFAULT_LOB", "NONE"),
        Map.entry("EXPORT_MASK_STRING_REPLACEMENTS", "[]"),
        Map.entry("METADATA_SHOW_SYSTEM_OBJECTS", "false")
    );

    public static Map<String, String> getDefaults() {
        return DEFAULTS;
    }

    static{
        loadProperties();
    }

    // 璇诲彇閰嶇疆鏂囦欢
    private static void loadProperties() {
        try (InputStream input = new FileInputStream(filePath)) {
            properties.load(input);
        } catch (IOException e) {
            log.error("Operation failed", e);
        }
    }

    // 鑾峰彇灞炴€у€?鏂囦欢涓嶅瓨鍦ㄦ椂杩斿洖鍑哄巶榛樿鍊?
    public static String getProperty(String key) {
        String val = properties.getProperty(key);
        return val != null ? val : DEFAULTS.get(key);
    }

    // 鑾峰彇灞炴€у€?甯﹂粯璁ゅ€?,鏂囦欢涓嶅瓨鍦ㄦ椂鍏堟煡鍑哄巶榛樿鍊?娌℃湁鍐嶈繑鍥炲弬鏁?default
    public static String getProperty(String key, String defaultValue) {
        String val = properties.getProperty(key);
        return val != null ? val : DEFAULTS.getOrDefault(key, defaultValue);
    }

    // 淇敼灞炴€у€?
    public static void setProperty(String key, String value) {
        properties.setProperty(key, value);
        saveProperties();
    }

    public static void setProperties(Map<String, String> updates) {
        if (updates == null || updates.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> entry : updates.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                properties.setProperty(entry.getKey(), entry.getValue());
            }
        }
        saveProperties();
    }

    public static void resetToDefaults() {
        Properties fresh = new Properties();
        for (Map.Entry<String, String> entry : DEFAULTS.entrySet()) {
            fresh.setProperty(entry.getKey(), entry.getValue());
        }
        properties.clear();
        properties.putAll(fresh);
        saveProperties();
    }

    // 淇濆瓨淇敼鍒版枃浠?
    private static void saveProperties() {
        try (OutputStream output = new FileOutputStream(filePath)) {
            properties.store(output, "Updated configuration");
        } catch (IOException e) {
            log.error("Operation failed", e);
        }
    }

}
