package com.dbboys.service.export;

import com.dbboys.infra.i18n.I18n;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class DataMasker {
    private static final Logger log = LogManager.getLogger(DataMasker.class);
    private static final String DEFAULT_NUMBER_RANGE = "1,1000000";
    private static final LocalDate RANDOM_DATE_START = LocalDate.of(1970, 1, 1);
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE;
    private DataMasker() {
    }

    public static String applyMask(String value, DataMaskSpec spec) {
        Object masked = maskValue(value, spec);
        return masked == null ? null : String.valueOf(masked);
    }

    public static Object maskValue(String value, DataMaskSpec spec) {
        if (value == null) {
            return null;
        }
        if (spec == null || !spec.isActive()) {
            return value;
        }
        String replaced = applyStringReplacements(value, spec.rule(), spec.replacements());
        String clean = replaced.stripTrailing();
        return switch (spec.rule()) {
            case NONE -> replaced;
            case PARTIAL -> {
                int[] keep = parseKeepPair(spec.parameter());
                yield maskKeepWindow(clean, keep[0], keep[1]);
            }
            case NAME -> maskMiddleChar(clean);
            case PHONE -> maskKeepWindow(clean, 3, 4);
            case ID_CARD -> maskKeepWindow(clean, 6, 4);
            case EMAIL -> maskEmailLocal(clean);
            case ADDRESS -> maskAddressDetail(clean);
            case CARD -> maskKeepWindow(clean, 6, 4);
            case LICENSE_PLATE -> maskKeepWindow(clean, 2, 2);
            case PASSWORD -> "******";
            case RANDOM_NUMBER -> randomNumber(spec.parameter());
            case RANDOM_DATE -> randomDate(spec.parameter()).format(DATE_FORMATTER);
            case NULL -> null;
        };
    }

    public static Object readMaskedValue(ResultSet rs, int columnIndex, DataMaskSpec spec) throws SQLException {
        if (rs == null) {
            return null;
        }
        if (spec != null && spec.rule() == DataMaskRule.NULL) {
            return null;
        }
        String raw = rs.getString(columnIndex);
        return raw == null ? null : maskValue(raw, spec);
    }

    public static String readMaskedText(ResultSet rs, int columnIndex, DataMaskSpec spec) throws SQLException {
        Object masked = readMaskedValue(rs, columnIndex, spec);
        return masked == null ? null : String.valueOf(masked);
    }

    public static String readMaskedSqlLiteral(ResultSet rs, int columnIndex, DataMaskSpec spec) throws SQLException {
        return toSqlLiteralValue(readMaskedValue(rs, columnIndex, spec));
    }

    public static String toSqlLiteral(String maskedText) {
        return maskedText == null ? "NULL" : "'" + maskedText.replace("'", "''") + "'";
    }

    public static String toSqlLiteralValue(Object maskedValue) {
        if (maskedValue == null) {
            return "NULL";
        }
        if (maskedValue instanceof Number) {
            return maskedValue.toString();
        }
        return toSqlLiteral(String.valueOf(maskedValue));
    }

    public static DataMaskSpec activeSpecAt(DataMaskConfig config, ResultSetMetaData meta, int columnIndex) {
        if (config == null || !config.hasActiveRules() || meta == null) {
            return null;
        }
        String label = null;
        String name = null;
        try {
            label = meta.getColumnLabel(columnIndex);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        try {
            name = meta.getColumnName(columnIndex);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        DataMaskSpec spec = config.findSpec(label, name);
        if (spec == null || !isRuleApplicable(spec.rule(), columnCategory(meta, columnIndex))) {
            return null;
        }
        return spec;
    }

    /** 兼容仅区分字符串类型的调用方。 */
    public static boolean isRuleApplicable(DataMaskRule rule, boolean stringColumn) {
        return isRuleApplicable(rule, stringColumn ? MaskColumnCategory.STRING : MaskColumnCategory.OTHER);
    }

    public static boolean isRuleApplicable(DataMaskRule rule, MaskColumnCategory category) {
        if (rule == null) {
            return false;
        }
        MaskColumnCategory effective = category == null ? MaskColumnCategory.OTHER : category;
        return switch (rule) {
            case NONE, NULL -> true;
            case PARTIAL -> effective == MaskColumnCategory.STRING;
            case NAME, PHONE, ID_CARD, EMAIL, ADDRESS, CARD, LICENSE_PLATE, PASSWORD ->
                    effective != MaskColumnCategory.LOB;
            case RANDOM_NUMBER -> effective == MaskColumnCategory.NUMERIC;
            case RANDOM_DATE -> effective == MaskColumnCategory.TEMPORAL;
        };
    }

    /** 自动识别跳过数字、日期和 LOB；其余列只采用数据特征结果。 */
    public static DataMaskRule autoRuleForColumn(MaskColumnCategory category, DataMaskRule detected) {
        MaskColumnCategory effective = category == null ? MaskColumnCategory.OTHER : category;
        if (effective == MaskColumnCategory.NUMERIC
                || effective == MaskColumnCategory.TEMPORAL
                || effective == MaskColumnCategory.LOB) {
            return DataMaskRule.NONE;
        }
        return detected != null && isRuleApplicable(detected, effective)
                ? detected : DataMaskRule.NONE;
    }

    /** 供脱敏设置页显示带长度/精度的数据类型。 */
    public static String formatColumnType(ResultSetMetaData meta, int columnIndex) {
        if (meta == null) {
            return "";
        }
        String type;
        try {
            type = meta.getColumnTypeName(columnIndex);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            return "";
        }
        type = type == null ? "" : type.trim();
        if (type.isEmpty() || type.contains("(")) {
            return type;
        }
        if (isLargeObjectColumn(meta, columnIndex) || isLobTypeName(type)) {
            return type;
        }
        int precision = 0;
        int scale = 0;
        try {
            precision = meta.getPrecision(columnIndex);
            scale = meta.getScale(columnIndex);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        if (isStringTypeName(type)) {
            if (precision <= 0) {
                try {
                    precision = meta.getColumnDisplaySize(columnIndex);
                } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
            }
            return precision > 0 && precision < 1_000_000
                    ? type + "(" + precision + ")" : type;
        }
        String normalized = type.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        int parenthesis = normalized.indexOf('(');
        String base = parenthesis >= 0 ? normalized.substring(0, parenthesis).trim() : normalized;
        if (base.equals("number") || base.equals("numeric") || base.equals("decimal") || base.equals("dec")) {
            if (precision > 0 && precision < 1_000_000) {
                return scale > 0 ? type + "(" + precision + "," + scale + ")"
                        : type + "(" + precision + ")";
            }
        }
        return type;
    }

    public static boolean isStringColumn(ResultSetMetaData meta, int columnIndex) {
        return columnCategory(meta, columnIndex) == MaskColumnCategory.STRING;
    }

    public static MaskColumnCategory columnCategory(ResultSetMetaData meta, int columnIndex) {
        return MaskColumnClassifier.fromMetaData(meta, columnIndex);
    }

    public static MaskColumnCategory columnCategory(String typeName) {
        return MaskColumnClassifier.fromTypeName(typeName);
    }

    public static boolean isStringTypeName(String typeName) {
        if (typeName == null || typeName.isBlank() || isLobTypeName(typeName)) {
            return false;
        }
        String normalized = typeName.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        int parenthesis = normalized.indexOf('(');
        String base = parenthesis >= 0 ? normalized.substring(0, parenthesis).trim() : normalized;
        return switch (base) {
            case "char", "character", "char varying", "character varying", "bpchar",
                 "nchar", "national char", "national character", "national char varying",
                 "national character varying", "varchar", "varchar2", "nvarchar", "nvarchar2",
                 "lvarchar", "string" -> true;
            default -> false;
        };
    }

    static boolean isNumericTypeName(String base) {
        return switch (base) {
            case "number", "numeric", "decimal", "dec", "tinyint", "smallint", "mediumint",
                 "int", "integer", "bigint", "int2", "int4", "int8", "float", "double",
                 "double precision", "real", "smallfloat", "binary_float", "binary_double",
                 "money", "smallmoney", "serial", "serial8", "bigserial", "smallserial", "bit" -> true;
            default -> false;
        };
    }

    public static boolean isLargeObjectColumn(ResultSetMetaData meta, int columnIndex) {
        if (meta == null) {
            return false;
        }
        try {
            int jdbcType = meta.getColumnType(columnIndex);
            if (jdbcType == java.sql.Types.BLOB || jdbcType == java.sql.Types.CLOB
                    || jdbcType == java.sql.Types.NCLOB || jdbcType == java.sql.Types.LONGVARBINARY
                    || jdbcType == java.sql.Types.LONGVARCHAR || jdbcType == java.sql.Types.LONGNVARCHAR) {
                return true;
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        try {
            return isLobTypeName(meta.getColumnTypeName(columnIndex));
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            return false;
        }
    }

    private static boolean isLobTypeName(String typeName) {
        return LobTypeSupport.isLargeObject(typeName);
    }

    public static String defaultParameter(DataMaskRule rule) {
        if (rule == null) {
            return "";
        }
        return switch (rule) {
            case PARTIAL -> "3,4";
            case RANDOM_NUMBER -> DEFAULT_NUMBER_RANGE;
            case RANDOM_DATE -> RANDOM_DATE_START.format(DATE_FORMATTER) + ","
                    + LocalDate.now().format(DATE_FORMATTER);
            default -> "";
        };
    }

    public static String validateParameter(DataMaskRule rule, String parameter) {
        if (rule == null || rule.paramKind() == DataMaskRule.ParamKind.NONE) {
            return null;
        }
        return switch (rule.paramKind()) {
            case PARTIAL -> parseKeepPairStrict(parameter) == null
                    ? I18n.t("export.mask.validate.partial", "保留位数格式应为“首,尾”非负整数（如 3,4）")
                    : null;
            case NUMBER_RANGE -> parseNumberRange(parameter) == null
                    ? I18n.t("export.mask.validate.range", "范围应为“最小值,最大值”，且最小值不大于最大值")
                    : null;
            case DATE_RANGE -> parseDateRange(parameter) == null
                    ? I18n.t("export.mask.validate.date_range",
                    "日期范围应为 yyyy-MM-dd,yyyy-MM-dd，且开始日期不晚于结束日期")
                    : null;
            case NONE -> null;
        };
    }

    public static String sampleInputForRule(DataMaskRule rule) {
        if (rule == null) return "abcdef123456";
        return switch (rule) {
            case PHONE -> "13812345678";
            case ID_CARD -> "110101199003071234";
            case NAME -> "李四光";
            case EMAIL -> "zhangsan@example.com";
            case ADDRESS -> "浙江省杭州市西湖区文三路128号";
            case CARD -> "6222021234567890123";
            case LICENSE_PLATE -> "京A12345";
            case PASSWORD -> "Abc123!@#";
            case RANDOM_NUMBER -> "42";
            case RANDOM_DATE -> "2024-01-01";
            default -> "abcdef123456";
        };
    }

    /** 按列精度/小数位收窄随机数默认范围，避免超出 DECIMAL(p,s) 精度。 */
    public static String numberRangeForPrecisionScale(int precision, int scale) {
        if (precision <= 0 || scale < 0 || precision > 38) return null;
        int safeScale = Math.min(scale, precision);
        int integerDigits = precision - safeScale;
        if (integerDigits <= 0) return null;
        if (integerDigits > 15) return null;
        BigDecimal upperExclusive = BigDecimal.TEN.pow(integerDigits);
        BigDecimal max = upperExclusive.subtract(BigDecimal.ONE)
                .setScale(safeScale, RoundingMode.DOWN);
        BigDecimal min = safeScale == 0 ? BigDecimal.ONE.setScale(0) : BigDecimal.ZERO.setScale(safeScale);
        if (min.compareTo(max) > 0) return null;
        String candidate = min.toPlainString() + "," + max.toPlainString();
        return validateParameter(DataMaskRule.RANDOM_NUMBER, candidate) == null ? candidate : null;
    }

    public static PreparedMask compile(DataMaskSpec spec) {
        return new PreparedMask(spec);
    }

    /** 按列预编译脱敏规则（1-based 数组，下标 1..columnCount 对应 JDBC 列号；无匹配规则的位置为 null）。 */
    public static PreparedMask[] compileColumnMasks(DataMaskConfig config, ResultSetMetaData meta) throws SQLException {
        int count = meta == null ? 0 : meta.getColumnCount();
        PreparedMask[] masks = new PreparedMask[count + 1];
        if (config == null || !config.hasActiveRules() || meta == null) {
            return masks;
        }
        for (int i = 1; i <= count; i++) {
            DataMaskSpec spec = activeSpecAt(config, meta, i);
            if (spec != null) {
                masks[i] = compile(spec);
            }
        }
        return masks;
    }

    public static Object readPreparedValue(ResultSet rs, int columnIndex, PreparedMask mask) throws SQLException {
        if (mask == null) {
            return null;
        }
        return mask.apply(rs.getString(columnIndex));
    }

    public static String readPreparedText(ResultSet rs, int columnIndex, PreparedMask mask) throws SQLException {
        Object masked = readPreparedValue(rs, columnIndex, mask);
        return masked == null ? null : String.valueOf(masked);
    }

    public static String readPreparedSqlLiteral(ResultSet rs, int columnIndex, PreparedMask mask) throws SQLException {
        if (mask == null) {
            return "NULL";
        }
        return toSqlLiteralValue(readPreparedValue(rs, columnIndex, mask));
    }

    /** 预编译脱敏规则参数：批量行处理时不重复解析参数串。 */
    public static final class PreparedMask {
        private final DataMaskRule rule;
        private final boolean active;
        private final int keepFirst;
        private final int keepLast;
        private final BigDecimal minNum;
        private final BigDecimal maxNum;
        private final int numScale;
        private final long startDay;
        private final long daySpan;
        private final String seedSalt;
        private final java.util.List<StringReplacer.Rule> replaceRules;

        private PreparedMask(DataMaskSpec spec) {
            this.rule = spec == null ? DataMaskRule.NONE : spec.rule();
            this.active = spec != null && spec.isActive();
            int[] keep = parseKeepPair(spec == null ? null : spec.parameter());
            this.keepFirst = keep[0];
            this.keepLast = keep[1];
            BigDecimal[] range = parseNumberRange(spec == null ? null : spec.parameter());
            if (range == null) range = parseNumberRange(DEFAULT_NUMBER_RANGE);
            this.minNum = range[0];
            this.maxNum = range[1];
            this.numScale = Math.max(minNum.scale(), maxNum.scale());
            LocalDate[] dr = parseDateRange(spec == null ? null : spec.parameter());
            if (dr == null) dr = new LocalDate[]{RANDOM_DATE_START, LocalDate.now()};
            this.startDay = dr[0].toEpochDay();
            long endDay = dr[1].toEpochDay();
            this.daySpan = endDay >= startDay ? (endDay - startDay + 1) : 1L;
            this.seedSalt = this.rule.name() + "|" + (spec == null ? "" : spec.parameter()) + "|dbboys-mask-v1";
            this.replaceRules = spec == null ? java.util.List.of() : spec.replacements();
        }

        public DataMaskRule rule() { return rule; }
        public boolean isActive() { return active; }

        public Object apply(String value) {
            if (value == null) return null;
            if (!active) return value;
            if (rule == DataMaskRule.NULL) return null;
            String replaced = applyStringReplacements(value, rule, replaceRules);
            String clean = replaced.stripTrailing();
            return switch (rule) {
                case NONE -> replaced;
                case PARTIAL -> maskKeepWindow(clean, keepFirst, keepLast);
                case NAME -> maskMiddleChar(clean);
                case PHONE -> maskKeepWindow(clean, 3, 4);
                case ID_CARD -> maskKeepWindow(clean, 6, 4);
                case EMAIL -> maskEmailLocal(clean);
                case ADDRESS -> maskAddressDetail(clean);
                case CARD -> maskKeepWindow(clean, 6, 4);
                case LICENSE_PLATE -> maskKeepWindow(clean, 2, 2);
                case PASSWORD -> "******";
                case RANDOM_NUMBER -> applyNumber(clean);
                case RANDOM_DATE -> applyDate(clean);
                case NULL -> null;
            };
        }

        private Object applyNumber(String input) {
            if (minNum.compareTo(maxNum) == 0) return minNum.setScale(numScale, RoundingMode.UNNECESSARY);
            double fraction = (deterministicHash64(seedSalt + "\n" + input) >>> 11) * 0x1.0p-53;            BigDecimal span = maxNum.subtract(minNum);
            BigDecimal value = minNum.add(span.multiply(BigDecimal.valueOf(fraction))).setScale(numScale, RoundingMode.DOWN);
            if (value.compareTo(minNum) < 0) return minNum.setScale(numScale, RoundingMode.DOWN);
            if (value.compareTo(maxNum) > 0) return maxNum.setScale(numScale, RoundingMode.DOWN);
            return value;
        }

        private String applyDate(String input) {
            long offset;
            if (daySpan <= 1) {
                offset = 0;
            } else {
                offset = Math.floorMod(deterministicHash64(seedSalt + "\n" + input), daySpan);
            }
            return LocalDate.ofEpochDay(startDay + offset).format(DATE_FORMATTER);
        }
    }

    private static String applyStringReplacements(String value, DataMaskRule rule, java.util.List<StringReplacer.Rule> rules) {
        if (rules == null || rules.isEmpty() || !shouldApplyStringReplace(rule)) return value;
        return StringReplacer.apply(value, rules);
    }

    private static boolean shouldApplyStringReplace(DataMaskRule rule) {
        return rule != null
                && rule != DataMaskRule.RANDOM_NUMBER && rule != DataMaskRule.RANDOM_DATE
                && rule != DataMaskRule.NULL;
    }

    private static long deterministicHash64(String s) {

        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x100000001b3L;
        }
        h ^= h >>> 33; h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33; h *= 0xc4ceb9fe1a85ec53L;
        h ^= h >>> 33;
        return h;
    }


    private static BigDecimal randomNumber(String parameter) {
        BigDecimal[] range = parseNumberRange(parameter);
        if (range == null) {
            range = parseNumberRange(DEFAULT_NUMBER_RANGE);
        }
        BigDecimal min = range[0];
        BigDecimal max = range[1];
        int scale = Math.max(min.scale(), max.scale());
        if (min.compareTo(max) == 0) {
            return min.setScale(scale, RoundingMode.UNNECESSARY);
        }
        BigDecimal span = max.subtract(min);
        BigDecimal fraction = BigDecimal.valueOf(ThreadLocalRandom.current().nextDouble());
        BigDecimal value = min.add(span.multiply(fraction)).setScale(scale, RoundingMode.DOWN);
        if (value.compareTo(min) < 0) {
            return min.setScale(scale, RoundingMode.DOWN);
        }
        if (value.compareTo(max) > 0) {
            return max.setScale(scale, RoundingMode.DOWN);
        }
        return value;
    }

    private static LocalDate randomDate(String parameter) {
        LocalDate[] range = parseDateRange(parameter);
        if (range == null) {
            range = new LocalDate[]{RANDOM_DATE_START, LocalDate.now()};
        }
        long start = range[0].toEpochDay();
        long end = range[1].toEpochDay();
        if (start == end) {
            return range[0];
        }
        long span = end - start + 1;
        long offset = span > 0
                ? ThreadLocalRandom.current().nextLong(span)
                : Math.floorMod(ThreadLocalRandom.current().nextLong(), end - start + 1);
        return LocalDate.ofEpochDay(start + offset);
    }

    private static BigDecimal[] parseNumberRange(String parameter) {
        if (parameter == null || parameter.isBlank()) {
            return null;
        }
        String[] parts = parameter.trim().split("[,，]", -1);
        if (parts.length != 2) {
            return null;
        }
        try {
            BigDecimal min = new BigDecimal(parts[0].trim());
            BigDecimal max = new BigDecimal(parts[1].trim());
            return min.compareTo(max) <= 0 ? new BigDecimal[]{min, max} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LocalDate[] parseDateRange(String parameter) {
        if (parameter == null || parameter.isBlank()) {
            return null;
        }
        String[] parts = parameter.trim().split("[,，]", -1);
        if (parts.length != 2) {
            return null;
        }
        try {
            LocalDate start = LocalDate.parse(parts[0].trim(), DATE_FORMATTER);
            LocalDate end = LocalDate.parse(parts[1].trim(), DATE_FORMATTER);
            return start.isAfter(end) ? null : new LocalDate[]{start, end};
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String maskKeepWindow(String value, int keepFirst, int keepLast) {
        int[] cps = value.codePoints().toArray();
        int n = cps.length;
        if (n == 0) return "";
        if (n == 1) return "*";
        int f = Math.max(0, keepFirst);
        int l = Math.max(0, keepLast);
        StringBuilder sb = new StringBuilder();
        if (n > f + l) {
            for (int i = 0; i < f; i++) sb.appendCodePoint(cps[i]);
            appendStars(sb, n - f - l);
            for (int i = n - l; i < n; i++) sb.appendCodePoint(cps[i]);
            return sb.toString();
        }
        int prefixKeep = Math.min(Math.max(1, f), n - 1);
        for (int i = 0; i < prefixKeep; i++) sb.appendCodePoint(cps[i]);
        appendStars(sb, n - prefixKeep);
        return sb.toString();
    }

    private static String maskMiddleChar(String value) {
        int[] cps = value.codePoints().toArray();
        int n = cps.length;
        if (n == 0) return "";
        if (n == 1) return "*";
        StringBuilder sb = new StringBuilder(value.length());
        if (n == 2) {
            sb.appendCodePoint(cps[0]).append('*');
            return sb.toString();
        }
        int mid = n / 2;
        for (int i = 0; i < n; i++) {
            if (i == mid) sb.append('*');
            else sb.appendCodePoint(cps[i]);
        }
        return sb.toString();
    }

    private static String maskEmailLocal(String value) {
        int at = value.indexOf('@');
        if (at < 0) return maskKeepWindow(value, 1, 1);
        String local = value.substring(0, at);
        String domain = value.substring(at + 1);
        int[] cps = local.codePoints().toArray();
        StringBuilder sb = new StringBuilder();
        if (cps.length == 0) {
            sb.append(local);
        } else if (cps.length == 1) {
            sb.append('*');
        } else {
            sb.appendCodePoint(cps[0]);
            appendStars(sb, cps.length - 1);
        }
        sb.append('@').append(domain);
        return sb.toString();
    }

    private static String maskAddressDetail(String value) {
        int[] cps = value.codePoints().toArray();
        int n = cps.length;
        if (n == 0) return "";
        if (n == 1) return "*";
        int keep = n <= 6 ? Math.min(n - 1, Math.max(1, n - 2)) : 6;
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < keep; i++) sb.appendCodePoint(cps[i]);
        appendStars(sb, n - keep);
        return sb.toString();
    }

    private static void appendStars(StringBuilder sb, int count) {
        for (int i = 0; i < count; i++) {
            sb.append('*');
        }
    }

    private static int[] parseKeepPair(String parameter) {
        int[] parsed = parseKeepPairStrict(parameter);
        return parsed != null ? parsed : new int[]{3, 4};
    }

    private static int[] parseKeepPairStrict(String parameter) {
        if (parameter == null) return null;
        String[] parts = parameter.trim().split("[,，~]", -1);
        if (parts.length != 2) return null;
        try {
            int first = Integer.parseInt(parts[0].trim());
            int last = Integer.parseInt(parts[1].trim());
            if (first < 0 || last < 0 || first > 10000 || last > 10000) return null;
            return new int[]{first, last};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
