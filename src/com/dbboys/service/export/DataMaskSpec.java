package com.dbboys.service.export;

public record DataMaskSpec(DataMaskRule rule, String parameter) {
    public DataMaskSpec {
        rule = rule == null ? DataMaskRule.NONE : rule;
        parameter = parameter == null ? "" : parameter;
    }

    public static DataMaskSpec none() {
        return new DataMaskSpec(DataMaskRule.NONE, "");
    }

    public boolean isActive() {
        return rule != DataMaskRule.NONE;
    }
}
