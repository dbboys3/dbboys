package com.dbboys.service;

import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;

import java.util.ArrayList;
import java.util.List;

/** Shared write policy for database-generated expressions in imports and data exports. */
public final class GeneratedColumnPolicy {
    private GeneratedColumnPolicy() {
    }

    public static boolean isGeneratedColumn(ColumnsInfo column) {
        if (column == null) {
            return false;
        }
        if (column.isGeneratedColumn()) {
            return true;
        }
        String storage = column.getGenerationStorage();
        if (storage != null && !storage.isBlank()) {
            return true;
        }
        String expression = column.getGenerationExpression();
        return expression != null && !expression.isBlank();
    }

    /** Target columns that may be written by import. */
    public static List<ColumnsInfo> writableColumns(List<ColumnsInfo> columns) {
        if (columns == null || columns.isEmpty()) {
            return List.of();
        }
        List<ColumnsInfo> writable = new ArrayList<>(columns.size());
        for (ColumnsInfo column : columns) {
            if (column != null && !isGeneratedColumn(column)) {
                writable.add(column);
            }
        }
        return List.copyOf(writable);
    }

    /**
     * Returns null when the table has no generated columns so callers keep their legacy SQL shape.
     * Otherwise returns the explicit writable column list, which can be empty if every column is generated.
     */
    public static List<String> insertColumnsIfGenerated(List<ColumnsInfo> columns) {
        if (columns == null || columns.isEmpty()) {
            return null;
        }
        boolean hasGeneratedColumns = false;
        List<String> writableNames = new ArrayList<>(columns.size());
        for (ColumnsInfo column : columns) {
            if (column == null) {
                continue;
            }
            if (isGeneratedColumn(column)) {
                hasGeneratedColumns = true;
                continue;
            }
            String name = column.getColName();
            if (name != null && !name.isBlank()) {
                writableNames.add(name.trim());
            }
        }
        return hasGeneratedColumns ? List.copyOf(writableNames) : null;
    }

    public static String quoteColumnList(Connect connect, List<String> columns) {
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("Generated-column table has no writable columns");
        }
        List<String> quoted = new ArrayList<>(columns.size());
        for (String column : columns) {
            if (column == null || column.isBlank()) {
                continue;
            }
            quoted.add(SqlIdentifierUtil.quoteIdentifier(connect, column.trim()));
        }
        if (quoted.isEmpty()) {
            throw new IllegalArgumentException("Generated-column table has no writable columns");
        }
        return String.join(",", quoted);
    }
}
