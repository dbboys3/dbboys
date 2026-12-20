package com.dbboys.service.migration;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * Task-level source-type to target-type overrides.
 *
 * <p>Only the current direct type-to-type JSON format is supported.</p>
 */
public final class MigrationTypeMapping {
    private static final Logger log = LogManager.getLogger(MigrationTypeMapping.class);

    private MigrationTypeMapping() {
    }

    public static String toJson(Map<String, String> overrides) {
        JSONObject root = new JSONObject();
        if (overrides != null) {
            for (Map.Entry<String, String> entry : overrides.entrySet()) {
                if (entry.getKey() != null && !entry.getKey().isBlank()
                        && entry.getValue() != null && !entry.getValue().isBlank()) {
                    root.put(entry.getKey().trim(), entry.getValue().trim());
                }
            }
        }
        return root.toString();
    }

    public static Map<String, String> fromJson(String json) {
        Map<String, String> result = new LinkedHashMap<>();
        if (json == null || json.isBlank()) {
            return result;
        }
        try {
            JSONObject root = new JSONObject(json);
            for (String sourceType : root.keySet()) {
                Object value = root.opt(sourceType);
                if (sourceType != null && !sourceType.isBlank()
                        && value instanceof String targetType && !targetType.isBlank()) {
                    result.put(sourceType.trim(), targetType.trim());
                }
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // Corrupt task data degrades to no custom mapping.
        }
        return result;
    }
}
