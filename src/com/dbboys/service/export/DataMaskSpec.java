package com.dbboys.service.export;

import java.util.List;

public record DataMaskSpec(DataMaskRule rule, String parameter, List<StringReplacer.Rule> replacements) {
    public DataMaskSpec {
        rule = rule == null ? DataMaskRule.NONE : rule;
        parameter = parameter == null ? "" : parameter;
        replacements = replacements == null ? List.of() : List.copyOf(replacements);
    }

    public DataMaskSpec(DataMaskRule rule, String parameter) {
        this(rule, parameter, List.of());
    }

    public static DataMaskSpec none() {
        return new DataMaskSpec(DataMaskRule.NONE, "");
    }

    public boolean isActive() {
        return rule != DataMaskRule.NONE || !replacements.isEmpty();
    }
}
