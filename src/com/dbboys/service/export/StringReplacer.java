package com.dbboys.service.export;

import com.dbboys.infra.config.ConfigManager;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 自定义字符串替换规则：JSON 持久化与顺序普通字符串替换（非正则）。 */
public final class StringReplacer {
    private static volatile String cachedRaw;
    private static volatile List<Rule> cachedRules = List.of();

    public record Rule(String from, String to) {
        public Rule {
            from = from == null ? "" : from;
            to = to == null ? "" : to;
        }
    }

    private StringReplacer() {
    }

    public static List<Rule> fromJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            String trimmed = json.trim();
            if (!trimmed.startsWith("[")) {
                return List.of();
            }
            JSONArray arr = new JSONArray(trimmed);
            List<Rule> result = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                Object item = arr.get(i);
                String from = "";
                String to = "";
                if (item instanceof JSONObject obj) {
                    from = obj.optString("from", "");
                    to = obj.optString("to", "");
                } else if (item instanceof JSONArray pair) {
                    from = pair.optString(0, "");
                    to = pair.optString(1, "");
                }
                if (!from.isEmpty()) {
                    result.add(new Rule(from, to));
                }
            }
            return List.copyOf(result);
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    public static String toJson(List<Rule> rules) {
        JSONArray arr = new JSONArray();
        if (rules != null) {
            for (Rule r : rules) {
                if (r == null || r.from() == null || r.from().isEmpty()) continue;
                arr.put(new JSONObject().put("from", r.from()).put("to", r.to() == null ? "" : r.to()));
            }
        }
        return arr.toString();
    }

    /** 按列表顺序依次做普通字符串替换；from 为空的规则忽略；rules 为空时原样返回。 */
    public static String apply(String value, List<Rule> rules) {
        if (value == null || rules == null || rules.isEmpty()) {
            return value;
        }
        String out = value;
        for (Rule rule : rules) {
            if (rule == null || rule.from() == null || rule.from().isEmpty()) continue;
            out = out.replace(rule.from(), rule.to() == null ? "" : rule.to());
        }
        return out;
    }

    /** 读取当前配置文件的替换规则（按 JSON 原串缓存，配置不变时不重复解析）。 */
    public static List<Rule> cachedRules() {
        String raw = ConfigManager.getProperty(ExportPreferences.KEY_MASK_STRING_REPLACEMENTS, "[]");
        String prevRaw = cachedRaw;
        if (prevRaw != null && prevRaw.equals(raw)) {
            return cachedRules;
        }
        List<Rule> parsed = fromJson(raw);
        cachedRules = parsed;
        cachedRaw = raw;
        return parsed;
    }
}
