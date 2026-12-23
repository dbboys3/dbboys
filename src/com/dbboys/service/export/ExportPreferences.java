package com.dbboys.service.export;

import com.dbboys.infra.config.ConfigManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ExportPreferences {
    public static final String KEY_EXPORT_SQL_CHECK_LOB = "EXPORT_SQL_CHECK_LOB";
    public static final String KEY_EXPORT_DATA_PROMPT_MASK = "EXPORT_DATA_PROMPT_MASK";
    public static final String KEY_MASK_DEFAULT_STRING = "EXPORT_MASK_DEFAULT_STRING";
    public static final String KEY_MASK_STRING_REPLACEMENTS = "EXPORT_MASK_STRING_REPLACEMENTS";
    public static final String KEY_MASK_DEFAULT_NUMERIC = "EXPORT_MASK_DEFAULT_NUMERIC";
    public static final String KEY_MASK_DEFAULT_DATE = "EXPORT_MASK_DEFAULT_DATE";
    public static final String KEY_MASK_DEFAULT_LOB = "EXPORT_MASK_DEFAULT_LOB";
    public static final String STRING_AUTO_RULE = "AUTO";

    private ExportPreferences() {
    }

    public static boolean isExportSqlCheckLob() {
        return Boolean.parseBoolean(ConfigManager.getProperty(KEY_EXPORT_SQL_CHECK_LOB, "true"));
    }

    public static boolean isExportDataPromptMask() {
        return Boolean.parseBoolean(ConfigManager.getProperty(KEY_EXPORT_DATA_PROMPT_MASK, "true"));
    }

    public static String configuredStringRuleValue() {
        return parseStringRuleValue(ConfigManager.getProperty(KEY_MASK_DEFAULT_STRING, STRING_AUTO_RULE));
    }

    public static boolean isStringAutoDefault() {
        return STRING_AUTO_RULE.equals(configuredStringRuleValue());
    }

    public static DataMaskRule configuredStringRule() {
        return parseRule(configuredStringRuleValue(), MaskColumnCategory.STRING);
    }

    public static DataMaskRule configuredNumericRule() {
        return parseRule(ConfigManager.getProperty(KEY_MASK_DEFAULT_NUMERIC, "NONE"), MaskColumnCategory.NUMERIC);
    }

    public static DataMaskRule configuredTemporalRule() {
        return parseRule(ConfigManager.getProperty(KEY_MASK_DEFAULT_DATE, "NONE"), MaskColumnCategory.TEMPORAL);
    }

    public static DataMaskRule configuredLobRule() {
        return parseRule(ConfigManager.getProperty(KEY_MASK_DEFAULT_LOB, "NONE"), MaskColumnCategory.LOB);
    }

    public static List<DataMaskRule> allowedRules(MaskColumnCategory category) {
        List<DataMaskRule> result = new ArrayList<>();
        MaskColumnCategory effective = category == null ? MaskColumnCategory.OTHER : category;
        for (DataMaskRule rule : DataMaskRule.values()) {
            boolean allowed = switch (effective) {
                case STRING -> DataMasker.isRuleApplicable(rule, MaskColumnCategory.STRING);
                case NUMERIC -> rule == DataMaskRule.NONE
                        || rule == DataMaskRule.RANDOM_NUMBER
                        || rule == DataMaskRule.NULL;
                case TEMPORAL -> rule == DataMaskRule.NONE
                        || rule == DataMaskRule.RANDOM_DATE
                        || rule == DataMaskRule.NULL;
                case LOB -> rule == DataMaskRule.NONE || rule == DataMaskRule.NULL;
                default -> rule == DataMaskRule.NONE;
            };
            if (allowed) {
                result.add(rule);
            }
        }
        return result;
    }

    public static DataMaskRule parseRule(String ruleName, MaskColumnCategory category) {
        if (ruleName != null && !ruleName.isBlank()) {
            try {
                DataMaskRule rule = DataMaskRule.valueOf(ruleName.trim());
                if (allowedRules(category).contains(rule)) {
                    return rule;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return DataMaskRule.NONE;
    }

    public static String parseStringRuleValue(String ruleValue) {
        if (ruleValue == null || ruleValue.isBlank() || STRING_AUTO_RULE.equalsIgnoreCase(ruleValue.trim())) {
            return STRING_AUTO_RULE;
        }
        return parseRule(ruleValue, MaskColumnCategory.STRING).name();
    }

    public static DataMaskRule defaultMaskRule(MaskColumnCategory category) {
        return switch (category == null ? MaskColumnCategory.OTHER : category) {
            case STRING -> configuredStringRule();
            case NUMERIC -> configuredNumericRule();
            case TEMPORAL -> configuredTemporalRule();
            case LOB -> configuredLobRule();
            default -> DataMaskRule.NONE;
        };
    }

    public static DataMaskRule initialDialogRule(MaskColumnCategory category, List<String> samples) {
        return initialDialogRule(category, samples, null);
    }

    public static DataMaskRule initialDialogRule(MaskColumnCategory category, List<String> samples, String columnName) {
        return selectAutoMaskRule(category, configuredStringRuleValue(),
                configuredNumericRule(), configuredTemporalRule(), configuredLobRule(),
                samples, columnName);
    }

    public static DataMaskConfig defaultRulesConfig(List<MaskColumnInfo> columns,
                                                    Map<String, List<String>> samplesByColumn) {
        return defaultRulesConfig(columns, samplesByColumn, configuredStringRuleValue(),
                configuredNumericRule(), configuredTemporalRule(), configuredLobRule());
    }

    public static DataMaskConfig defaultRulesConfig(List<MaskColumnInfo> columns,
                                                    Map<String, List<String>> samplesByColumn,
                                                    String stringRuleValue,
                                                    DataMaskRule numericRule,
                                                    DataMaskRule temporalRule,
                                                    DataMaskRule lobRule) {
        Map<String, DataMaskRule> rulesByColumn = new LinkedHashMap<>();
        if (columns != null) {
            for (MaskColumnInfo column : columns) {
                if (column == null || column.name().isBlank()) continue;
                List<String> samples = samplesByColumn == null ? null : samplesByColumn.get(column.name());
                DataMaskRule rule = selectAutoMaskRule(column.category(), stringRuleValue,
                        numericRule, temporalRule, lobRule, samples, column.name());
                rulesByColumn.merge(column.name(), rule, (oldRule, newRule) ->
                        oldRule != DataMaskRule.NONE ? oldRule : newRule);
            }
        }
        return toMaskConfig(rulesByColumn);
    }

    public static DataMaskRule selectAutoMaskRule(MaskColumnCategory category,
                                                  String stringRuleValue,
                                                  DataMaskRule numericRule,
                                                  DataMaskRule temporalRule,
                                                  DataMaskRule lobRule,
                                                  List<String> samples) {
        return selectAutoMaskRule(category, stringRuleValue, numericRule, temporalRule, lobRule,
                samples, null);
    }

    public static DataMaskRule selectAutoMaskRule(MaskColumnCategory category,
                                                  String stringRuleValue,
                                                  DataMaskRule numericRule,
                                                  DataMaskRule temporalRule,
                                                  DataMaskRule lobRule,
                                                  List<String> samples,
                                                  String columnName) {
        MaskColumnCategory effective = category == null ? MaskColumnCategory.OTHER : category;
        switch (effective) {
            case STRING -> {
                if (stringRuleValue == null || stringRuleValue.isBlank()
                        || STRING_AUTO_RULE.equalsIgnoreCase(stringRuleValue.trim())) {
                    return DataMasker.autoRuleForColumn(MaskColumnCategory.STRING,
                            DataMaskRuleDetector.detect(columnName, samples));
                }
                return parseRule(stringRuleValue, MaskColumnCategory.STRING);
            }
            case NUMERIC -> {
                return numericRule != null && allowedRules(MaskColumnCategory.NUMERIC).contains(numericRule)
                        ? numericRule : DataMaskRule.NONE;
            }
            case TEMPORAL -> {
                return temporalRule != null && allowedRules(MaskColumnCategory.TEMPORAL).contains(temporalRule)
                        ? temporalRule : DataMaskRule.NONE;
            }
            case LOB -> {
                return lobRule != null && allowedRules(MaskColumnCategory.LOB).contains(lobRule)
                        ? lobRule : DataMaskRule.NONE;
            }
            default -> {
                return DataMasker.autoRuleForColumn(MaskColumnCategory.OTHER,
                        DataMaskRuleDetector.detect(columnName, samples));
            }
        }
    }

    public static DataMaskConfig toMaskConfig(Map<String, DataMaskRule> rulesByColumn) {
        Map<String, DataMaskSpec> specs = new LinkedHashMap<>();
        if (rulesByColumn != null) {
            for (Map.Entry<String, DataMaskRule> entry : rulesByColumn.entrySet()) {
                String columnName = entry.getKey();
                DataMaskRule rule = entry.getValue();
                if (columnName == null || columnName.isBlank() || rule == null || rule == DataMaskRule.NONE) {
                    continue;
                }
                String parameter = DataMasker.defaultParameter(rule);
                if (DataMasker.validateParameter(rule, parameter) != null) continue;
                specs.put(columnName, new DataMaskSpec(rule, parameter));
            }
        }
        return specs.isEmpty() ? DataMaskConfig.none() : new DataMaskConfig(specs);
    }
}
