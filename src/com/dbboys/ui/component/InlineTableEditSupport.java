package com.dbboys.ui.component;

import java.util.List;

public final class InlineTableEditSupport {
    private InlineTableEditSupport() {
    }

    public static String readFieldText(List<String> row, int index) {
        if (row == null || index < 0 || index >= row.size()) {
            return "";
        }
        String value = row.get(index);
        return value == null ? "" : value;
    }

    public static void writeFieldText(List<String> row, int index, String text) {
        if (row == null || index < 0 || index >= row.size()) {
            return;
        }
        row.set(index, text == null ? "" : text);
    }

    public static boolean isCustomPropRow(List<String> row) {
        return row != null && !row.isEmpty() && "true".equals(row.get(0));
    }

    public static Object paramResultValue(List<String> row, int index) {
        if (row == null || index < 0 || index >= row.size()) {
            return null;
        }
        String value = row.get(index);
        return value == null || "[NULL]".equals(value) ? null : value;
    }
}
