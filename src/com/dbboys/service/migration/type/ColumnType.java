package com.dbboys.service.migration.type;

import com.dbboys.model.ColumnsInfo;

import java.util.Locale;

/**
 * Normalized view of a source column type. Metadata repositories only need to
 * supply the raw type text and its parameters; matching uses the base name and
 * the generic family, never the full display text.
 */
public record ColumnType(
        String name,
        String raw,
        String base,
        int length,
        int precision,
        int scale,
        boolean unsigned) {

    public static ColumnType of(ColumnsInfo column) {
        if (column == null) {
            return new ColumnType("?", "", "", 0, 0, 0, false);
        }
        String raw = column.getColType() == null ? "" : column.getColType().trim();
        String name = column.getColName() == null || column.getColName().isEmpty()
                ? "?" : column.getColName();
        int precision = column.getTypeP();
        int length = precision > 0 ? precision : column.getColLength();
        boolean unsigned = raw.toUpperCase(Locale.ROOT).contains("UNSIGNED");
        return new ColumnType(name, raw, baseName(raw), length, precision,
                column.getTypeS(), unsigned);
    }

    /**
     * Base type name: upper case, without {@code (...)}, {@code UNSIGNED},
     * {@code ZEROFILL}, {@code IDENTITY}, or {@code AUTO_INCREMENT}.
     */
    public static String baseName(String colType) {
        if (colType == null) {
            return "";
        }
        String base = colType.trim().toUpperCase(Locale.ROOT);
        int paren = base.indexOf('(');
        if (paren >= 0) {
            base = base.substring(0, paren).trim();
        }
        StringBuilder sb = new StringBuilder();
        for (String word : base.split("\\s+")) {
            if (word.equals("UNSIGNED") || word.equals("ZEROFILL")
                    || word.equals("IDENTITY") || word.equals("AUTO_INCREMENT")) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(word);
        }
        return sb.toString();
    }

    public boolean isEmpty() {
        return raw.isEmpty();
    }
}
