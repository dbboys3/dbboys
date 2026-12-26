package com.dbboys.service.migration;

import com.dbboys.service.JdbcRawValueSupport;
import com.dbboys.service.migration.type.TypeMapper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.ParameterMetaData;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.Locale;
import java.util.Set;

/**
 * 迁移行数据的 JDBC 参数绑定与类型适配：按每列的 ColumnBinding（源/目标 GenericType
 * 及 RAW hex 绑定标记）统一处理布尔、数值、二进制、日期时间、JSON 和 NULL 类型，
 * 与 {@link TableMigrationService} 的读写管道解耦。
 */
public final class MigrationRowBinder {
    private static final Logger log = LogManager.getLogger(MigrationRowBinder.class);

    /** 单列绑定配置：源类型用于时间/值来源判定，targetType 优先决定目标列类型族。 */
    public record ColumnBinding(TypeMapper.GenericType sourceType,
                                TypeMapper.GenericType targetType,
                                boolean rawHex) {
        public ColumnBinding withRawHex(boolean value) {
            return new ColumnBinding(sourceType, targetType, value);
        }
    }

    private MigrationRowBinder() {
    }

    public static ColumnBinding[] createColumnBindings(TypeMapper.GenericType[] sourceTypes,
                                                       TypeMapper.GenericType[] targetTypes) {
        ColumnBinding[] result = new ColumnBinding[sourceTypes.length];
        for (int i = 0; i < sourceTypes.length; i++) {
            result[i] = new ColumnBinding(sourceTypes[i],
                    targetTypes != null && i < targetTypes.length ? targetTypes[i] : null, false);
        }
        return result;
    }

    /** 首次写入前根据目标 PreparedStatement 参数元数据解析 RAW 列（Oracle RAW 需要 hex 字符串绑定）。 */
    public static ColumnBinding[] resolveRawHexBindings(ColumnBinding[] base, PreparedStatement ps,
                                                        boolean rawHexTarget) {
        if (!rawHexTarget || base == null || base.length == 0) return base;
        boolean[] raw = new boolean[base.length];
        try {
            ParameterMetaData meta = ps.getParameterMetaData();
            for (int i = 0; i < base.length; i++) {
                raw[i] = isRawParameterType(meta.getParameterTypeName(i + 1));
            }
        } catch (Exception e) {
            log.debug("Parameter metadata unavailable, keep default byte binding");
            return base;
        }
        ColumnBinding[] result = new ColumnBinding[base.length];
        for (int i = 0; i < base.length; i++) {
            result[i] = base[i].withRawHex(raw[i]);
        }
        return result;
    }

    public static void bind(PreparedStatement ps, int index, Object value, ColumnBinding column,
                            boolean postgresTarget, boolean sqliteTarget) throws SQLException {
        TypeMapper.GenericType sourceType = column.sourceType();
        TypeMapper.GenericType effective = column.targetType() != null ? column.targetType() : sourceType;
        boolean rawHex = column.rawHex();
        if (value == null) {
            ps.setNull(index, sqlTypeForNull(effective, postgresTarget));
            return;
        }
        if (effective == TypeMapper.GenericType.BOOLEAN) {
            Boolean b = asBoolean(value);
            if (b != null) {
                ps.setBoolean(index, b);
                return;
            }
        }
        if (value instanceof Boolean boolVal) {
            if (isIntegerFamily(effective) || effective == TypeMapper.GenericType.DECIMAL) {
                ps.setBigDecimal(index, java.math.BigDecimal.valueOf(boolVal ? 1L : 0L));
            } else if (isCharLike(effective)) {
                ps.setString(index, boolVal ? "1" : "0");
            } else {
                ps.setBoolean(index, boolVal);
            }
        } else if (value instanceof java.math.BigDecimal decimal) {
            if (effective == TypeMapper.GenericType.BOOLEAN) {
                ps.setBoolean(index, decimal.signum() != 0);
            } else {
                ps.setBigDecimal(index, decimal);
            }
        } else if (value instanceof Double doubleValue) {
            if (effective == TypeMapper.GenericType.BOOLEAN) {
                ps.setBoolean(index, doubleValue != 0d);
            } else {
                ps.setDouble(index, doubleValue);
            }
        } else if (value instanceof Number numberVal) {
            if (effective == TypeMapper.GenericType.BOOLEAN) {
                ps.setBoolean(index, numberVal.doubleValue() != 0d);
            } else {
                ps.setBigDecimal(index, new java.math.BigDecimal(numberVal.toString()));
            }
        } else if (value instanceof byte[] bytes) {
            if (rawHex) {
                ps.setString(index, toHex(bytes));
            } else {
                ps.setBytes(index, bytes);
            }
        } else if (value instanceof Timestamp timestamp) {
            if (sqliteTarget) {
                ps.setString(index, timestamp.toLocalDateTime().toString().replace('T', ' '));
            } else if (isCharLike(effective)) {
                String text = sourceType == TypeMapper.GenericType.TIME
                        ? timestamp.toLocalDateTime().toLocalTime().toString()
                        : timestamp.toLocalDateTime().toString().replace('T', ' ');
                ps.setString(index, text);
            } else if (effective == TypeMapper.GenericType.TIME) {
                ps.setTime(index, new Time(timestamp.getTime()));
            } else {
                ps.setTimestamp(index, timestamp);
            }
        } else if (value instanceof Time timeVal) {
            if (sqliteTarget || isCharLike(effective)) ps.setString(index, timeVal.toLocalTime().toString());
            else ps.setTime(index, timeVal);
        } else if (value instanceof java.sql.Date dateVal) {
            if (sqliteTarget || isCharLike(effective)) ps.setString(index, dateVal.toLocalDate().toString());
            else ps.setDate(index, dateVal);
        } else {
            String s = String.valueOf(value);
            if (postgresTarget && effective == TypeMapper.GenericType.JSON) {
                ps.setObject(index, s, Types.OTHER);
            } else if (isIntegerFamily(effective)) {
                try {
                    ps.setLong(index, new java.math.BigDecimal(s.trim()).longValue());
                } catch (Exception e) {
                    ps.setString(index, s);
                }
            } else if (effective == TypeMapper.GenericType.DECIMAL) {
                try {
                    ps.setBigDecimal(index, new java.math.BigDecimal(s.trim()));
                } catch (Exception e) {
                    ps.setString(index, s);
                }
            } else if (effective == TypeMapper.GenericType.FLOAT || effective == TypeMapper.GenericType.DOUBLE) {
                try {
                    ps.setDouble(index, Double.parseDouble(s.trim()));
                } catch (Exception e) {
                    ps.setString(index, s);
                }
            } else if (effective == TypeMapper.GenericType.DATE || effective == TypeMapper.GenericType.DATETIME
                    || effective == TypeMapper.GenericType.TIMESTAMP) {
                if (!trySetTimestampString(ps, index, s)) ps.setString(index, s);
            } else if (effective == TypeMapper.GenericType.TIME) {
                try {
                    ps.setTime(index, Time.valueOf(s.trim()));
                } catch (Exception e) {
                    ps.setString(index, s);
                }
            } else if (effective == TypeMapper.GenericType.CHAR) {
                // CHAR 落库由数据库补齐空格；去掉补齐空格避免字节语义超长，全空格保留单个空格防止 Oracle 空串转 NULL
                String trimmed = s.replaceAll(" +$", "");
                ps.setString(index, trimmed.isEmpty() ? " " : trimmed);
            } else {
                ps.setString(index, s);
            }
        }
    }

    public static boolean isRawParameterType(String typeName) {
        return JdbcRawValueSupport.isRawTypeName(typeName);
    }

    public static String toHex(byte[] bytes) {
        return JdbcRawValueSupport.toHex(bytes);
    }

    private static boolean isIntegerFamily(TypeMapper.GenericType t) {
        return t == TypeMapper.GenericType.TINYINT || t == TypeMapper.GenericType.SMALLINT
                || t == TypeMapper.GenericType.INTEGER || t == TypeMapper.GenericType.BIGINT;
    }

    private static boolean isCharLike(TypeMapper.GenericType t) {
        return t == TypeMapper.GenericType.CHAR || t == TypeMapper.GenericType.VARCHAR
                || t == TypeMapper.GenericType.TEXT || t == TypeMapper.GenericType.CLOB;
    }

    private static Boolean asBoolean(Object value) {
        if (value instanceof Boolean b) return b;
        if (value instanceof Number n) return n.doubleValue() != 0d;
        if (value == null) return null;
        String s = value.toString().trim().toLowerCase(Locale.ROOT);
        if (Set.of("true", "t", "1", "yes", "y", "on").contains(s)) return Boolean.TRUE;
        if (Set.of("false", "f", "0", "no", "n", "off").contains(s)) return Boolean.FALSE;
        return null;
    }

    private static boolean trySetTimestampString(PreparedStatement ps, int index, String value) {
        String s = value == null ? "" : value.trim();
        try {
            if (s.length() == 10 && s.charAt(4) == '-') {
                ps.setTimestamp(index, Timestamp.valueOf(s + " 00:00:00"));
            } else {
                String normalized = s.replace('T', ' ');
                int plus = normalized.length() > 19 ? normalized.indexOf('+', 19) : -1;
                if (plus > 0) normalized = normalized.substring(0, plus).trim();
                if (normalized.endsWith("Z")) normalized = normalized.substring(0, normalized.length() - 1).trim();
                ps.setTimestamp(index, Timestamp.valueOf(normalized));
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static int sqlTypeForNull(TypeMapper.GenericType type, boolean postgresTarget) {
        if (type == null) {
            return postgresTarget ? Types.NULL : Types.VARCHAR;
        }
        return switch (type) {
            case TINYINT, SMALLINT, INTEGER -> Types.INTEGER;
            case BIGINT -> Types.BIGINT;
            case DECIMAL -> Types.DECIMAL;
            case FLOAT, DOUBLE -> Types.DOUBLE;
            case DATE -> Types.DATE;
            case TIME -> Types.TIME;
            case DATETIME, TIMESTAMP -> Types.TIMESTAMP;
            case BINARY -> Types.VARBINARY;
            case BLOB -> postgresTarget ? Types.VARBINARY : Types.BLOB;
            case CLOB -> Types.CLOB;
            case BOOLEAN -> Types.BOOLEAN;
            case JSON -> postgresTarget ? Types.OTHER : Types.VARCHAR;
            default -> Types.VARCHAR;
        };
    }
}
