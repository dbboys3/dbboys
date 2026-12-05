package com.dbboys.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 跨方言重建表 DDL 时保留的表级约束。
 * definition 不含 CONSTRAINT 名称，例如 {@code UNIQUE (COL1, COL2)} 或 {@code CHECK (COL1 > 0)}。
 */
public record TableConstraint(String name, List<String> columns, String definition) {

    public TableConstraint {
        name = name == null || name.isBlank() ? null : name.trim();
        columns = columns == null ? List.of() : List.copyOf(new ArrayList<>(columns));
        definition = definition == null ? "" : definition.trim();
    }

    public boolean hasDefinition() {
        return !definition.isBlank();
    }
}
