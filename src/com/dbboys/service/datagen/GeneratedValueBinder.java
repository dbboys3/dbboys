package com.dbboys.service.datagen;

import com.dbboys.service.JdbcRawValueSupport;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

public final class GeneratedValueBinder {
    private GeneratedValueBinder() {
    }

    public static void bind(PreparedStatement ps,
                            int parameterIndex,
                            String columnType,
                            Object value,
                            boolean postgresFamily) throws SQLException {
        String type = columnType == null ? "" : columnType.trim().toUpperCase(Locale.ROOT);
        bindNormalized(ps, parameterIndex, type, value, postgresFamily);
    }

    /** 与 {@link #bind} 相同，但调用方传入已 trim + 大写的类型名，避免热循环内重复字符串规范化。 */
    public static void bindNormalized(PreparedStatement ps,
                                      int parameterIndex,
                                      String normalizedUpperType,
                                      Object value,
                                      boolean postgresFamily) throws SQLException {
        String type = normalizedUpperType == null ? "" : normalizedUpperType;
        if (value == null) {
            ps.setNull(parameterIndex, sqlTypeForSetNull(type));
            return;
        }
        if (value instanceof byte[] bytes) {
            bindBytes(ps, parameterIndex, type, bytes);
            return;
        }
        if (value instanceof String text) {
            bindString(ps, parameterIndex, type, text, postgresFamily);
            return;
        }
        if (value instanceof Boolean bool) {
            if (RandomDataGenerator.isNumericType(type)) {
                ps.setInt(parameterIndex, bool ? 1 : 0);
            } else {
                ps.setBoolean(parameterIndex, bool);
            }
            return;
        }
        if (value instanceof Number number) {
            if (RandomDataGenerator.isCharacterType(type)) {
                ps.setString(parameterIndex, number instanceof BigDecimal bd ? bd.toPlainString() : number.toString());
            } else {
                BigDecimal decimal = number instanceof BigDecimal bd ? bd : new BigDecimal(number.toString());
                ps.setBigDecimal(parameterIndex, decimal);
            }
            return;
        }
        if (value instanceof Timestamp timestamp) {
            ps.setTimestamp(parameterIndex, timestamp);
            return;
        }
        if (value instanceof Date date) {
            ps.setDate(parameterIndex, date);
            return;
        }
        if (value instanceof Time time) {
            ps.setTime(parameterIndex, time);
            return;
        }
        ps.setObject(parameterIndex, value);
    }

    private static void bindString(PreparedStatement ps,
                                   int parameterIndex,
                                   String type,
                                   String text,
                                   boolean postgresFamily) throws SQLException {
        if (RandomDataGenerator.isUuidType(type)) {
            try {
                ps.setObject(parameterIndex, UUID.fromString(text.trim()));
            } catch (IllegalArgumentException e) {
                throw new SQLException("无效 UUID 值: " + text, e);
            }
            return;
        }
        if (RandomDataGenerator.isJsonType(type)) {
            if (postgresFamily) {
                ps.setObject(parameterIndex, text, Types.OTHER);
            } else {
                ps.setString(parameterIndex, text);
            }
            return;
        }
        if (RandomDataGenerator.isNumericType(type)) {
            if (text.trim().isEmpty()) {
                ps.setNull(parameterIndex, sqlTypeForSetNull(type));
                return;
            }
            try {
                ps.setBigDecimal(parameterIndex, new BigDecimal(text.trim()));
            } catch (NumberFormatException e) {
                throw new SQLException("无法将 \"" + text + "\" 转换为数值类型 " + type, e);
            }
            return;
        }
        if (RandomDataGenerator.isDateType(type)
                || RandomDataGenerator.isTimestampType(type)
                || RandomDataGenerator.isTimeOnlyType(type)) {
            bindTemporalString(ps, parameterIndex, type, text);
            return;
        }
        if (RandomDataGenerator.isBooleanType(type)) {
            Boolean parsed = parseBoolean(text);
            if (parsed == null) {
                throw new SQLException("无法将 \"" + text + "\" 转换为布尔类型 " + type);
            }
            ps.setBoolean(parameterIndex, parsed);
            return;
        }
        if (RandomDataGenerator.isBinaryType(type)) {
            bindBytes(ps, parameterIndex, type, decodeBinary(text));
            return;
        }
        ps.setString(parameterIndex, text);
    }

    private static void bindTemporalString(PreparedStatement ps,
                                           int parameterIndex,
                                           String type,
                                           String value) throws SQLException {
        String normalized = value.trim().replace('/', '-');
        if (normalized.isEmpty()) {
            ps.setNull(parameterIndex, sqlTypeForSetNull(type));
            return;
        }
        try {
            if (RandomDataGenerator.isTimeOnlyType(type)) {
                String timeText = normalized.contains(" ")
                        ? normalized.substring(normalized.indexOf(' ') + 1).trim()
                        : normalized;
                ps.setTime(parameterIndex, Time.valueOf(LocalTime.parse(timeText)));
                return;
            }
            if (RandomDataGenerator.isDateType(type)) {
                String dateText = normalized.length() >= 10 ? normalized.substring(0, 10) : normalized;
                ps.setDate(parameterIndex, Date.valueOf(LocalDate.parse(dateText)));
                return;
            }
            String dateTimeText = normalized.replace('T', ' ');
            if (dateTimeText.length() == 10) {
                dateTimeText += " 00:00:00";
            }
            ps.setTimestamp(parameterIndex, Timestamp.valueOf(dateTimeText));
        } catch (IllegalArgumentException e) {
            throw new SQLException("无法将 \"" + value + "\" 转换为日期时间类型 " + type, e);
        }
    }

    private static Boolean parseBoolean(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.equals("1") || normalized.equals("true")
                || normalized.equals("t") || normalized.equals("yes") || normalized.equals("y")) {
            return Boolean.TRUE;
        }
        if (normalized.equals("0") || normalized.equals("false")
                || normalized.equals("f") || normalized.equals("no") || normalized.equals("n")) {
            return Boolean.FALSE;
        }
        return null;
    }

    private static byte[] decodeBinary(String value) throws SQLException {
        if (value.regionMatches(true, 0, "base64:", 0, 7)) {
            try {
                return Base64.getDecoder().decode(value.substring(7).trim());
            } catch (IllegalArgumentException e) {
                throw new SQLException("无效 base64 二进制数据", e);
            }
        }
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static void bindBytes(PreparedStatement ps,
                                  int parameterIndex,
                                  String columnType,
                                  byte[] bytes) throws SQLException {
        if (JdbcRawValueSupport.isRawTypeName(columnType)) {
            ps.setString(parameterIndex, JdbcRawValueSupport.toHex(bytes));
        } else {
            ps.setBytes(parameterIndex, bytes);
        }
    }

    static int sqlTypeForSetNull(String type) {
        if (type == null || type.isEmpty()) {
            return Types.NULL;
        }
        if (type.startsWith("CLOB") || type.startsWith("NCLOB")) return Types.CLOB;
        if (type.startsWith("CHAR") || type.startsWith("NCHAR")
                || type.startsWith("VARCHAR") || type.startsWith("NVARCHAR")
                || type.startsWith("TEXT") || type.startsWith("NTEXT") || type.startsWith("LVARCHAR")) return Types.VARCHAR;
        if (type.startsWith("BLOB")) return Types.BLOB;
        if (RandomDataGenerator.isBinaryType(type)) return Types.VARBINARY;
        if (RandomDataGenerator.isTimestampType(type)) return Types.TIMESTAMP;
        if (RandomDataGenerator.isDateType(type)) return Types.DATE;
        if (RandomDataGenerator.isTimeOnlyType(type)) return Types.TIME;
        if (RandomDataGenerator.isBooleanType(type)) return Types.BOOLEAN;
        if (type.startsWith("BIGINT") || type.startsWith("BIGSERIAL") || type.startsWith("SERIAL8")) return Types.BIGINT;
        if (type.startsWith("SMALLINT") || type.startsWith("TINYINT")) return Types.SMALLINT;
        if (type.startsWith("INT") || type.startsWith("INTEGER") || type.startsWith("SERIAL")) return Types.INTEGER;
        if (type.startsWith("NUMBER") || type.startsWith("NUMERIC") || type.startsWith("DECIMAL")) return Types.DECIMAL;
        if (type.startsWith("FLOAT") || type.startsWith("DOUBLE") || type.startsWith("REAL")) return Types.DOUBLE;
        return Types.NULL;
    }
}
