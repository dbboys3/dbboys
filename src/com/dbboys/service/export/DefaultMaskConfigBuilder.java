package com.dbboys.service.export;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** 按首选项默认脱敏规则配置为查询/已采样数据生成脱敏配置；字符规则为自动识别时对字符列采样最多 200 行识别。 */
public final class DefaultMaskConfigBuilder {
    private static final Logger log = LogManager.getLogger(DefaultMaskConfigBuilder.class);
    public static final int MAX_SAMPLE_ROWS = 200;

    /** 脱敏规则配置快照（与 ConfigManager 解耦，便于纯单测）。 */
    public record RuleSet(String stringRuleValue,
                          DataMaskRule numericRule,
                          DataMaskRule temporalRule,
                          DataMaskRule lobRule) {
        public boolean stringAuto() {
            return stringRuleValue == null || stringRuleValue.isBlank()
                    || ExportPreferences.STRING_AUTO_RULE.equalsIgnoreCase(stringRuleValue.trim());
        }
    }

    public static RuleSet currentRuleSet() {
        return new RuleSet(ExportPreferences.configuredStringRuleValue(),
                ExportPreferences.configuredNumericRule(), ExportPreferences.configuredTemporalRule(),
                ExportPreferences.configuredLobRule());
    }

    private DefaultMaskConfigBuilder() {
    }

    public static boolean needsSampling(ResultSetMetaData meta) {
        return needsSampling(meta, currentRuleSet().stringAuto());
    }

    private static boolean needsSampling(ResultSetMetaData meta, boolean stringAuto) {
        if (meta == null) {
            return false;
        }
        int count = columnCount(meta);
        for (int i = 1; i <= count; i++) {
            MaskColumnCategory category = MaskColumnClassifier.fromMetaData(meta, i);
            if ((category == MaskColumnCategory.STRING && stringAuto)
                    || category == MaskColumnCategory.OTHER) {
                return true;
            }
        }
        return false;
    }

    public static DataMaskConfig build(Connection conn, String sql,
                                       BooleanSupplier cancelChecker) throws Exception {
        return build(conn, sql, cancelChecker, currentRuleSet());
    }

    public static DataMaskConfig build(Connection conn, String sql, BooleanSupplier cancelChecker,
                                       RuleSet ruleSet) throws Exception {
        RuleSet effectiveRules = ruleSet == null ? currentRuleSet() : ruleSet;
        Map<String, List<String>> samples = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setMaxRows(MAX_SAMPLE_ROWS);
            try {
                ps.setFetchSize(MAX_SAMPLE_ROWS);
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                while (rs.next()) {
                    if (cancelChecker != null && cancelChecker.getAsBoolean()) {
                        throw new CancellationException("auto mask sampling cancelled");
                    }
                    for (int i = 1; i <= columnCount(meta); i++) {
                        String label = columnLabel(meta, i);
                        if (label == null) continue;
                        MaskColumnCategory category = MaskColumnClassifier.fromMetaData(meta, i);
                        boolean sample = (category == MaskColumnCategory.STRING && effectiveRules.stringAuto())
                                || category == MaskColumnCategory.OTHER;
                        if (!sample) continue;
                        List<String> colSamples = samples.computeIfAbsent(label, k -> new ArrayList<>());
                        if (colSamples.size() >= MAX_SAMPLE_ROWS) continue;
                        String value = rs.getString(i);
                        if (value != null && !value.isBlank()) {
                            colSamples.add(value);
                        }
                    }
                }
                // 必须在 ResultSet 关闭前使用 meta 组装配置（部分驱动关闭后 meta 不可用）
                return fromSamples(meta, samples, effectiveRules);
            }
        }
    }

    /** 从流式游标前若干行缓存值里提取样本（row 下标 0 对应 meta 的 1 列），不额外查询数据库。 */
    public static Map<String, List<String>> collectSamplesFromRows(ResultSetMetaData meta,
                                                                   List<Object[]> bufferedRows) {
        return collectSamplesFromRows(meta, bufferedRows, currentRuleSet().stringAuto());
    }

    public static Map<String, List<String>> collectSamplesFromRows(ResultSetMetaData meta,
                                                                   List<Object[]> bufferedRows,
                                                                   boolean stringAuto) {
        Map<String, List<String>> samples = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (meta == null || bufferedRows == null || bufferedRows.isEmpty()) {
            return samples;
        }
        int count = columnCount(meta);
        for (int i = 1; i <= count; i++) {
            String label = columnLabel(meta, i);
            if (label == null) continue;
            MaskColumnCategory category = MaskColumnClassifier.fromMetaData(meta, i);
            if (!((category == MaskColumnCategory.STRING && stringAuto)
                    || category == MaskColumnCategory.OTHER)) {
                continue;
            }
            List<String> colSamples = new ArrayList<>();
            for (Object[] row : bufferedRows) {
                if (row == null || i - 1 >= row.length || row[i - 1] == null) continue;
                String value = String.valueOf(row[i - 1]);
                if (!value.isBlank()) {
                    colSamples.add(value);
                    if (colSamples.size() >= MAX_SAMPLE_ROWS) break;
                }
            }
            samples.put(label, colSamples);
        }
        return samples;
    }

    /** 纯规则组装：不查询数据库，只根据列元数据与样本值按首选项默认规则生成脱敏配置。 */
    public static DataMaskConfig fromSamples(ResultSetMetaData meta,
                                             Map<String, List<String>> samplesByColumn) {
        return fromSamples(meta, samplesByColumn, currentRuleSet());
    }

    public static DataMaskConfig fromSamples(ResultSetMetaData meta,
                                             Map<String, List<String>> samplesByColumn,
                                             RuleSet rules) {
        return fromSamples(meta, samplesByColumn, rules, StringReplacer.cachedRules());
    }

    public static DataMaskConfig fromSamples(ResultSetMetaData meta,
                                             Map<String, List<String>> samplesByColumn,
                                             RuleSet rules,
                                             java.util.List<StringReplacer.Rule> replacements) {
        if (meta == null || rules == null) {
            return DataMaskConfig.none();
        }
        Map<String, DataMaskSpec> specs = new LinkedHashMap<>();
        java.util.List<StringReplacer.Rule> replaceRules = replacements == null ? java.util.List.of() : replacements;
        int count = columnCount(meta);
        for (int i = 1; i <= count; i++) {
            String label = columnLabel(meta, i);
            if (label == null || specs.containsKey(label)) continue;
            MaskColumnCategory category = MaskColumnClassifier.fromMetaData(meta, i);
            List<String> colSamples = samplesByColumn == null ? null : samplesByColumn.get(label);
            if (colSamples == null && samplesByColumn != null) {
                colSamples = samplesByColumn.get(label.toLowerCase(java.util.Locale.ROOT));
            }
            DataMaskRule selected = ExportPreferences.selectAutoMaskRule(
                    category, rules.stringRuleValue(), rules.numericRule(), rules.temporalRule(), rules.lobRule(),
                    colSamples, label);
            java.util.List<StringReplacer.Rule> rowReplacements =
                    category == MaskColumnCategory.STRING ? replaceRules : java.util.List.of();
            if ((selected == null || selected == DataMaskRule.NONE) && rowReplacements.isEmpty()) continue;

            // 非空约束列配了置空规则：该列不做置空掩码（若配置了字符串替换仍先执行替换）
            if (selected == DataMaskRule.NULL && isNotNullable(meta, i)) {
                log.warn("Column {} is NOT NULL; NULL mask rule skipped, no mask rule applied", label);
                selected = DataMaskRule.NONE;
                if (rowReplacements.isEmpty()) continue;
            }

            String parameter = selected == DataMaskRule.RANDOM_NUMBER
                    ? precisionNumberParameter(meta, i) : DataMasker.defaultParameter(selected);
            if (DataMasker.validateParameter(selected, parameter) != null) {
                log.warn("Invalid default mask parameter for rule {}, column {} skipped", selected, label);
                continue;
            }
            String finalParam = selected == DataMaskRule.NONE ? "" : parameter;
            specs.put(label, new DataMaskSpec(selected, finalParam, rowReplacements));
        }
        return specs.isEmpty() ? DataMaskConfig.none() : new DataMaskConfig(specs);
    }

    /** 生成“列名=规则名”明细字符串（仅列名与规则名，不含任何数据值）。 */
    public static String activeRulesSummary(DataMaskConfig config) {
        if (config == null || !config.hasActiveRules()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, DataMaskSpec> entry : config.asMap().entrySet()) {
            if (!first) sb.append(", ");
            first = false;
            sb.append(entry.getKey()).append('=').append(entry.getValue().rule().name());
            if (!entry.getValue().replacements().isEmpty()) sb.append("(+R)");
        }
        return sb.append('}').toString();
    }

    private static String precisionNumberParameter(ResultSetMetaData meta, int index) {
        try {
            String fitted = DataMasker.numberRangeForPrecisionScale(
                    meta.getPrecision(index), meta.getScale(index));
            if (fitted != null) return fitted;
        } catch (Exception ignored) {
        }
        return DataMasker.defaultParameter(DataMaskRule.RANDOM_NUMBER);
    }

    private static boolean isNotNullable(ResultSetMetaData meta, int index) {
        try {
            return meta.isNullable(index) == ResultSetMetaData.columnNoNulls;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static int columnCount(ResultSetMetaData meta) {
        try {
            return meta.getColumnCount();
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static String columnLabel(ResultSetMetaData meta, int index) {
        try {
            String label = meta.getColumnLabel(index);
            if (label != null && !label.isBlank()) return label.trim();
            String name = meta.getColumnName(index);
            return name == null || name.isBlank() ? null : name.trim();
        } catch (Exception ignored) {
            return null;
        }
    }
}
