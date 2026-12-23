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

/** 按首选项默认脱敏规则配置为查询生成脱敏配置；字符规则为自动识别时对字符列采样最多 200 行识别。 */
public final class DefaultMaskConfigBuilder {
    private static final Logger log = LogManager.getLogger(DefaultMaskConfigBuilder.class);

    private DefaultMaskConfigBuilder() {
    }

    public static DataMaskConfig build(Connection conn, String sql,
                                       BooleanSupplier cancelChecker) throws Exception {
        String stringRuleValue = ExportPreferences.configuredStringRuleValue();
        boolean stringAuto = ExportPreferences.STRING_AUTO_RULE.equals(stringRuleValue);
        DataMaskRule numericRule = ExportPreferences.configuredNumericRule();
        DataMaskRule temporalRule = ExportPreferences.configuredTemporalRule();
        DataMaskRule lobRule = ExportPreferences.configuredLobRule();

        Map<String, List<String>> samples = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, MaskColumnCategory> categories = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setMaxRows(200);
            try {
                ps.setFetchSize(200);
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                int columnCount = meta.getColumnCount();
                boolean[] sampleColumn = new boolean[columnCount + 1];
                for (int i = 1; i <= columnCount; i++) {
                    String label = meta.getColumnLabel(i);
                    if (label == null || label.isBlank()) continue;
                    MaskColumnCategory category = DataMasker.columnCategory(meta, i);
                    if (DataMasker.isLargeObjectColumn(meta, i)) {
                        category = MaskColumnCategory.LOB;
                    }
                    categories.put(label, category);
                    sampleColumn[i] = (category == MaskColumnCategory.STRING && stringAuto)
                            || category == MaskColumnCategory.OTHER;
                }
                while (rs.next()) {
                    if (cancelChecker != null && cancelChecker.getAsBoolean()) {
                        throw new CancellationException("auto mask sampling cancelled");
                    }
                    for (int i = 1; i <= columnCount; i++) {
                        if (!sampleColumn[i]) continue;
                        String label = meta.getColumnLabel(i);
                        if (label == null || label.isBlank()) continue;
                        List<String> colSamples = samples.computeIfAbsent(label, k -> new ArrayList<>());
                        if (colSamples.size() >= 200) continue;
                        String value = rs.getString(i);
                        if (value != null && !value.isBlank()) {
                            colSamples.add(value);
                        }
                    }
                }
            }
        }
        Map<String, DataMaskRule> rulesByColumn = new LinkedHashMap<>();
        for (Map.Entry<String, MaskColumnCategory> entry : categories.entrySet()) {
            DataMaskRule selected = ExportPreferences.selectAutoMaskRule(
                    entry.getValue(), stringRuleValue, numericRule, temporalRule, lobRule, samples.get(entry.getKey()));
            rulesByColumn.put(entry.getKey(), selected);
        }
        return ExportPreferences.toMaskConfig(rulesByColumn);
    }
}
