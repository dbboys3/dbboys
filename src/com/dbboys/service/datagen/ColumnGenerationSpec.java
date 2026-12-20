package com.dbboys.service.datagen;

public record ColumnGenerationSpec(String columnName, DataGenRule rule, String parameter) {
    public ColumnGenerationSpec {
        columnName = columnName == null ? "" : columnName.trim();
        rule = rule == null ? DataGenRule.SKIP : rule;
        parameter = parameter == null ? "" : parameter;
    }
}
