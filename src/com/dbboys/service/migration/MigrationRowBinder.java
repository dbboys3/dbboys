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
    private static final java.time.format.DateTimeFormatter HH_MM_SS =
            java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss");

    /**
     * 单列绑定配置：源类型用于时间/值来源判定，targetType 优先决定目标列类型族。intervalStyle：0 非间隔列，1 DM 字面量，2 裸文本；
     * paramJdbcType/paramTypeName 来自目标 PreparedStatement 参数元数据（paramJdbcType=0 表示未知，此时回退 postgresTarget 布尔口径）；
     * blobParam 标记目标参数元数据为 Types.BLOB（blob 需 setBlob 而非 setBytes）。
     */
    public record ColumnBinding(TypeMapper.GenericType sourceType,
                                TypeMapper.GenericType targetType,
                                boolean rawHex,
                                int intervalStyle,
                                int intervalScale,
                                boolean blobParam,
                                int paramJdbcType,
                                String paramTypeName) {
        public ColumnBinding(TypeMapper.GenericType sourceType,
                             TypeMapper.GenericType targetType,
                             boolean rawHex, int intervalStyle, int intervalScale, boolean blobParam) {
            this(sourceType, targetType, rawHex, intervalStyle, intervalScale, blobParam, 0, null);
        }

        public ColumnBinding(TypeMapper.GenericType sourceType,
                             TypeMapper.GenericType targetType,
                             boolean rawHex,
                             int intervalStyle,
                             int intervalScale) {
            this(sourceType, targetType, rawHex, intervalStyle, intervalScale, false, 0, null);
        }

        public ColumnBinding(TypeMapper.GenericType sourceType,
                             TypeMapper.GenericType targetType,
                             boolean rawHex) {
            this(sourceType, targetType, rawHex, 0, -1, false, 0, null);
        }

        public ColumnBinding(TypeMapper.GenericType sourceType,
                             TypeMapper.GenericType targetType,
                             boolean rawHex,
                             int intervalStyle) {
            this(sourceType, targetType, rawHex, intervalStyle, -1, false, 0, null);
        }

        public ColumnBinding withRawHex(boolean value) {
            return new ColumnBinding(sourceType, targetType, value, intervalStyle, intervalScale, blobParam, paramJdbcType, paramTypeName);
        }

        public ColumnBinding withIntervalStyle(int value) {
            return new ColumnBinding(sourceType, targetType, rawHex, value, intervalScale, blobParam, paramJdbcType, paramTypeName);
        }

        public ColumnBinding withIntervalScale(int value) {
            return new ColumnBinding(sourceType, targetType, rawHex, intervalStyle, value, blobParam, paramJdbcType, paramTypeName);
        }

        public ColumnBinding withBlobParam(boolean value) {
            return new ColumnBinding(sourceType, targetType, rawHex, intervalStyle, intervalScale, value, paramJdbcType, paramTypeName);
        }

        public ColumnBinding withParamMeta(int jdbcType, String typeName) {
            return new ColumnBinding(sourceType, targetType, rawHex, intervalStyle, intervalScale,
                    jdbcType == Types.BLOB, jdbcType, typeName);
        }

        /** 目标参数是否按 json/jsonb 处理：有参数元数据以参数类型名或 jdbcType=OTHER 为准，否则返回 null 交由调用方兜底。 */
        public Boolean jsonParameterOrNull() {
            if (paramTypeName != null && !paramTypeName.isBlank()) {
                String tn = paramTypeName.toLowerCase(Locale.ROOT);
                return tn.contains("json") || paramJdbcType == Types.OTHER;
            }
            return null;
        }
    }

    private MigrationRowBinder() {
    }

    public static ColumnBinding[] createColumnBindings(TypeMapper.GenericType[] sourceTypes,
                                                       TypeMapper.GenericType[] targetTypes) {
        ColumnBinding[] result = new ColumnBinding[sourceTypes.length];
        for (int i = 0; i < sourceTypes.length; i++) {
            result[i] = new ColumnBinding(sourceTypes[i],
                    targetTypes != null && i < targetTypes.length ? targetTypes[i] : null, false, 0);
        }
        return result;
    }

    /** 首次写入前根据目标 PreparedStatement 参数元数据解析 RAW hex 列与 INTERVAL 间隔列的绑定方式。 */
    public static ColumnBinding[] resolveParameterBindings(ColumnBinding[] base, PreparedStatement ps,
                                                           boolean rawHexTarget) {
        if (base == null || base.length == 0) return base;
        String[] typeNames = new String[base.length];
        int[] jdbcTypes = new int[base.length];
        int[] scales = new int[base.length];
        java.util.Arrays.fill(scales, -1);
        try {
            ParameterMetaData meta = ps.getParameterMetaData();
            for (int i = 0; i < base.length; i++) {
                try {
                    typeNames[i] = meta.getParameterTypeName(i + 1);
                } catch (Exception ignored) {
                    typeNames[i] = null;
                }
                try {
                    jdbcTypes[i] = meta.getParameterType(i + 1);
                } catch (Exception ignored) {
                    jdbcTypes[i] = Types.NULL;
                }
                try {
                    scales[i] = meta.getScale(i + 1);
                } catch (Exception ignored) {
                    scales[i] = -1;
                }
            }
        } catch (Exception e) {
            log.debug("Parameter metadata unavailable, keep default bindings");
            return base;
        }
        ColumnBinding[] result = new ColumnBinding[base.length];
        for (int i = 0; i < base.length; i++) {
            boolean raw = rawHexTarget && isRawParameterType(typeNames[i]);
            int intervalStyle = intervalStyleForParameter(typeNames[i], jdbcTypes[i]);
            int intervalScale = intervalStyle == 1 && scales[i] >= 0 && scales[i] <= 9 ? scales[i] : -1;
            result[i] = base[i].withRawHex(raw).withIntervalStyle(intervalStyle).withIntervalScale(intervalScale)
                    .withParamMeta(jdbcTypes[i], typeNames[i]);
        }
        return result;
    }

    static int intervalStyleForParameter(String typeName, int jdbcType) {
        if (jdbcType == -103 || jdbcType == -104) return 2;
        if (typeName == null || typeName.isBlank()) return 0;
        String t = typeName.trim().toUpperCase(Locale.ROOT);
        if (t.startsWith("INTERVALYM") || t.startsWith("INTERVALDS")) return 2;
        // GBase 驱动返回小写 interval year(4) to month 等，直接绑裸文本即可；DM 大写限定名使用 INTERVAL '..' 字面量
        if (t.startsWith("INTERVAL ")) return typeName.trim().startsWith("INTERVAL ") ? 1 : 2;
        if (t.equals("INTERVAL") || t.equals("YMINTERVAL") || t.equals("DSINTERVAL")) return 2;
        return 0;
    }

    /** 将源端 INTERVAL 文本（DM 的 INTERVAL '..' YEAR TO MONTH 或 Oracle/GBase 裸文本）转成目标驱动接受的格式。 */
    static String convertIntervalText(String raw, boolean dmLiteral) {
        return convertIntervalText(raw, dmLiteral, -1);
    }

    static String convertIntervalText(String raw, boolean dmLiteral, int dmSecondScale) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return raw;
        String rest = s;
        if (rest.regionMatches(true, 0, "INTERVAL", 0, 8)) {
            rest = rest.substring(8).trim();
        }
        char leadingSign = 0;
        if (rest.length() > 1 && (rest.charAt(0) == '-' || rest.charAt(0) == '+')
                && (rest.charAt(1) == '\'' || Character.isWhitespace(rest.charAt(1)))) {
            leadingSign = rest.charAt(0);
            rest = rest.substring(1).trim();
        }
        String body;
        String qual = "";
        if (rest.startsWith("'")) {
            int close = rest.indexOf('\'', 1);
            if (close > 1) {
                body = rest.substring(1, close);
                qual = rest.substring(close + 1).trim();
            } else {
                body = rest.substring(1);
            }
        } else {
            body = rest;
        }
        if (leadingSign == '-' && !body.startsWith("-")) body = "-" + body;
        body = padIntervalTime(body.trim());
        if (!dmLiteral) return body;
        String cleanQual = qual.toUpperCase(Locale.ROOT).replaceAll("\\(\\d+\\)", " ")
                .replaceAll("\\s+", " ").trim();
        if (cleanQual.isEmpty()) {
            cleanQual = body.indexOf(':') >= 0 || body.indexOf(' ') >= 0 ? "DAY TO SECOND" : "YEAR TO MONTH";
        }
        if (cleanQual.endsWith("SECOND")) {
            int secScale = dmSecondScale >= 0 && dmSecondScale <= 9 ? dmSecondScale : 6;
            cleanQual = cleanQual + "(" + secScale + ")";
        }
        return "INTERVAL '" + body + "' " + cleanQual;
    }

    private static String padIntervalTime(String body) {
        int sp = body.indexOf(' ');
        String dayPart = sp >= 0 ? body.substring(0, sp + 1) : "";
        String timePart = sp >= 0 ? body.substring(sp + 1).trim() : body;
        if (!timePart.contains(":")) return body;
        String[] hms = timePart.split(":", 3);
        if (hms.length < 3) return body;
        try {
            int h = Integer.parseInt(hms[0].trim());
            int m = Integer.parseInt(hms[1].trim());
            String sec = hms[2].trim();
            String secWhole = sec.split("\\.")[0];
            int s = Integer.parseInt(secWhole);
            String frac = sec.length() > secWhole.length() ? sec.substring(secWhole.length()) : "";
            String sign = h < 0 && dayPart.isEmpty() ? "-" : "";
            return String.format(Locale.ROOT, "%s%s%02d:%02d:%02d%s", dayPart, sign, Math.abs(h), m, s, frac);
        } catch (NumberFormatException e) {
            return body;
        }
    }

    public static void bind(PreparedStatement ps, int index, Object value, ColumnBinding column,
                            boolean postgresTarget, boolean sqliteTarget) throws SQLException {
        TypeMapper.GenericType sourceType = column.sourceType();
        TypeMapper.GenericType effective = column.targetType() != null ? column.targetType() : sourceType;
        boolean rawHex = column.rawHex();
        if (value == null) {
            int nullType = column.blobParam() ? Types.BLOB
                    : (isStandardNullJdbcType(column.paramJdbcType()) ? column.paramJdbcType()
                    : sqlTypeForNull(effective, postgresTarget));
            ps.setNull(index, nullType);
            return;
        }
        if (column.intervalStyle() != 0) {
            ps.setString(index, convertIntervalText(String.valueOf(value),
                    column.intervalStyle() == 1, column.intervalScale()));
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
            if (column.blobParam()) {
                // 参数元数据为 Types.BLOB 的目标列只接受 setBlob（如 GBase 8C A 模式 blob，setBytes 报 42804）
                ps.setBlob(index, new javax.sql.rowset.serial.SerialBlob(bytes));
            } else if (rawHex) {
                ps.setString(index, toHex(bytes));
            } else {
                ps.setBytes(index, bytes);
            }
        } else if (value instanceof Timestamp timestamp) {
            if (sqliteTarget) {
                ps.setString(index, timestamp.toLocalDateTime().toString().replace('T', ' '));
            } else if (isCharLike(effective)) {
                String text = sourceType == TypeMapper.GenericType.TIME
                        ? timestamp.toLocalDateTime().toLocalTime().format(HH_MM_SS)
                        : timestamp.toLocalDateTime().toString().replace('T', ' ');
                ps.setString(index, text);
            } else if (effective == TypeMapper.GenericType.TIME) {
                ps.setTime(index, new Time(timestamp.getTime()));
            } else if (sourceType == TypeMapper.GenericType.TIME
                    && (effective == TypeMapper.GenericType.DATETIME
                    || effective == TypeMapper.GenericType.TIMESTAMP)) {
                ps.setString(index, timestamp.toLocalDateTime().toLocalTime().format(HH_MM_SS));
            } else {
                ps.setTimestamp(index, timestamp);
            }
        } else if (value instanceof Time timeVal) {
            if (sqliteTarget || isCharLike(effective)
                    || effective == TypeMapper.GenericType.DATETIME
                    || effective == TypeMapper.GenericType.TIMESTAMP) {
                ps.setString(index, timeVal.toLocalTime().format(HH_MM_SS));
            } else {
                ps.setTime(index, timeVal);
            }
        } else if (value instanceof java.sql.Date dateVal) {
            if (sqliteTarget || isCharLike(effective)) ps.setString(index, dateVal.toLocalDate().toString());
            else ps.setDate(index, dateVal);
        } else {
            String s = String.valueOf(value);
            // Types.OTHER 的 setObject 只有 PG 协议驱动支持；GBase 8S Informix 驱动会抛 -79728 未知的对象类型，须走 setString
            Boolean jsonParam = effective == TypeMapper.GenericType.JSON ? column.jsonParameterOrNull() : null;
            if (effective == TypeMapper.GenericType.JSON
                    && postgresTarget && (jsonParam == null || jsonParam)) {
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

    /** setNull 只直接采用参数元数据里的标准正 JDBC 类型码；OTHER/NULL/厂商私有负值码回退 sqlTypeForNull 保守类型。 */
    private static boolean isStandardNullJdbcType(int jdbcType) {
        switch (jdbcType) {
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT,
                 Types.DECIMAL, Types.NUMERIC, Types.FLOAT, Types.DOUBLE, Types.REAL,
                 Types.CHAR, Types.VARCHAR, Types.NCHAR, Types.NVARCHAR,
                 Types.DATE, Types.TIME, Types.TIMESTAMP,
                 Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY,
                 Types.BLOB, Types.CLOB, Types.BOOLEAN:
                return true;
            default:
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
