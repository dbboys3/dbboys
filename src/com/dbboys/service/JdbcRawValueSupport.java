package com.dbboys.service;

import java.util.Locale;

/** JDBC RAW parameter helpers shared by migration, import and generated data binding. */
public final class JdbcRawValueSupport {
    private JdbcRawValueSupport() {
    }

    public static boolean isRawTypeName(String typeName) {
        if (typeName == null) {
            return false;
        }
        String normalized = typeName.trim().toUpperCase(Locale.ROOT);
        return normalized.equals("RAW") || normalized.startsWith("RAW(");
    }

    public static String toHex(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                    .append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString().toUpperCase(Locale.ROOT);
    }
}
