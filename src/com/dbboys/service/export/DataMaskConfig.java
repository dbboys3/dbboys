package com.dbboys.service.export;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

public final class DataMaskConfig {
    private static final DataMaskConfig NONE = new DataMaskConfig(Map.of());

    private final TreeMap<String, DataMaskSpec> specs = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    public DataMaskConfig(Map<String, DataMaskSpec> rulesByColumn) {
        if (rulesByColumn != null) {
            for (Map.Entry<String, DataMaskSpec> entry : rulesByColumn.entrySet()) {
                String key = entry.getKey() == null ? "" : entry.getKey().trim();
                DataMaskSpec spec = entry.getValue();
                if (!key.isEmpty() && spec != null && spec.isActive()) {
                    specs.put(key, spec);
                }
            }
        }
    }

    public static DataMaskConfig none() {
        return NONE;
    }

    public boolean hasActiveRules() {
        return !specs.isEmpty();
    }

    public DataMaskSpec findSpec(String columnLabel, String columnName) {
        DataMaskSpec spec = lookup(columnLabel);
        if (spec == null) {
            spec = lookup(columnName);
        }
        return spec;
    }

    private DataMaskSpec lookup(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        DataMaskSpec spec = specs.get(key);
        if (spec == null) {
            spec = specs.get(key.trim());
        }
        return spec;
    }

    public Map<String, DataMaskSpec> asMap() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(specs));
    }
}
