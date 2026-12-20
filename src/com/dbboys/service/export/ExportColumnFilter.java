package com.dbboys.service.export;

import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class ExportColumnFilter {
    private static final Logger log = LogManager.getLogger(ExportColumnFilter.class);
    private ExportColumnFilter() {
    }

    public static boolean isRowIdColumnName(String name) {
        String normalized = normalizeIdentifier(name);
        return "ROWID".equalsIgnoreCase(normalized) || "IFX_ROW_ID".equalsIgnoreCase(normalized);
    }

    public static boolean isRowIdColumn(ResultSetMetaData meta, int columnIndex) {
        if (meta == null) {
            return false;
        }
        try {
            if (meta.getColumnType(columnIndex) == Types.ROWID) {
                return true;
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        try {
            if (isRowIdColumnName(meta.getColumnLabel(columnIndex)) || isRowIdColumnName(meta.getColumnName(columnIndex))) {
                return true;
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        try {
            String typeName = normalizeIdentifier(meta.getColumnTypeName(columnIndex));
            return "ROWID".equalsIgnoreCase(typeName) || "UROWID".equalsIgnoreCase(typeName);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            return false;
        }
    }

    public static int[] includedColumnIndices(ResultSetMetaData meta, Set<Integer> excludedOneBased) throws SQLException {
        int count = meta.getColumnCount();
        List<Integer> indices = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            if (excludedOneBased == null || !excludedOneBased.contains(i)) {
                indices.add(i);
            }
        }
        int[] result = new int[indices.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = indices.get(i);
        }
        return result;
    }

    private static String normalizeIdentifier(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int dot = s.lastIndexOf('.');
        if (dot >= 0 && dot < s.length() - 1) {
            s = s.substring(dot + 1).trim();
        }
        while (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\""))
                || (s.startsWith("`") && s.endsWith("`"))
                || (s.startsWith("[") && s.endsWith("]")))) {
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }
}
