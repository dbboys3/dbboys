package com.dbboys.service.export;

import com.dbboys.infra.i18n.I18n;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.Locale;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class DataMasker {
    private static final Logger log = LogManager.getLogger(DataMasker.class);
    private DataMasker() {
    }

    public static String applyMask(String value, DataMaskSpec spec) {
        if (value == null) {
            return null;
        }
        if (spec == null || !spec.isActive()) {
            return value;
        }
        String clean = value.stripTrailing();
        return switch (spec.rule()) {
            case NONE -> value;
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
        };
    }

    public static String readMaskedText(ResultSet rs, int columnIndex, DataMaskSpec spec) throws SQLException {
        String raw = rs.getString(columnIndex);
        return raw == null ? null : applyMask(raw, spec);
    }

    public static String toSqlLiteral(String maskedText) {
        return maskedText == null ? "NULL" : "'" + maskedText.replace("'", "''") + "'";
    }

    public static DataMaskSpec activeSpecAt(DataMaskConfig config, ResultSetMetaData meta, int columnIndex) {
        if (config == null || !config.hasActiveRules() || meta == null) {
            return null;
        }
        if (isLargeObjectColumn(meta, columnIndex)) {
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
        return config.findSpec(label, name);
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
        if (typeName == null) return false;
        String s = typeName.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (s.matches("n?varchar\\s*\\(\\s*max\\s*\\)") || s.matches("varbinary\\s*\\(\\s*max\\s*\\)")) {
            return true;
        }
        int paren = s.indexOf('(');
        String base = paren >= 0 ? s.substring(0, paren).trim() : s;
        return switch (base) {
            case "clob", "nclob", "dbclob", "clob2", "text", "ntext", "tinytext", "mediumtext", "longtext",
                 "long", "longvarchar", "long varchar", "character large object",
                 "national character large object", "nchar large object",
                 "byte", "blob", "tinyblob", "mediumblob", "longblob", "bytea", "image", "long raw",
                 "longvarbinary", "long varbinary", "binary large object", "bfile" -> true;
            default -> false;
        };
    }

    public static String defaultParameter(DataMaskRule rule) {
        if (rule == DataMaskRule.PARTIAL) return "3,4";
        return "";
    }

    public static String validateParameter(DataMaskRule rule, String parameter) {
        if (rule == null || rule.paramKind() != DataMaskRule.ParamKind.PARTIAL) {
            return null;
        }
        int[] keep = parseKeepPairStrict(parameter);
        if (keep == null) {
            return I18n.t("export.mask.validate.partial", "保留位数格式应为“首,尾”非负整数（如 3,4）");
        }
        return null;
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
            default -> "abcdef123456";
        };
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
