package com.dbboys.service.migration.type;

import java.util.Locale;

/** Per-target defaults for CHAR/NCHAR and VARCHAR/NVARCHAR max-length and overflow rules. */
public final class CharacterLengthDefaults {

    public record Values(
            String charMaxLength,
            String charOverflowType,
            boolean charIncludeLength,
            String varcharMaxLength,
            String varcharOverflowType,
            boolean varcharIncludeLength) {

        public static Values none() {
            return new Values("", "", true, "", "", true);
        }
    }

    private CharacterLengthDefaults() {
    }

    /**
     * GBase 8s 按是否支持/存在 SQLMODE 取两组规则；其它产品只看产品类型（dbtype），不看 SQLMODE。
     */
    public static Values forTarget(String targetProductDbType, boolean targetHasSqlMode) {
        String product = targetProductDbType == null
                ? "" : targetProductDbType.trim().toUpperCase(Locale.ROOT);
        if ("GBASE 8S".equals(product)) {
            return targetHasSqlMode
                    ? new Values("32767", "text", false,
                            "65535", "text", false)
                    : new Values("255", "lvarchar", true,
                            "255", "lvarchar", true);
        }
        if ("SQLSERVER".equals(product)) {
            return new Values("4000", "NVARCHAR(MAX)", false,
                    "4000", "NVARCHAR(MAX)", false);
        }
        if ("MYSQL".equals(product)) {
            return new Values("255", "VARCHAR", true,
                    "16383", "TEXT", false);
        }
        if ("ORACLE".equals(product)) {
            return new Values("2000", "CLOB", false,
                    "4000", "CLOB", false);
        }
        if ("DAMENG".equals(product)) {
            return new Values("16179", "CLOB", false,
                    "16179", "CLOB", false);
        }
        if ("INFORMIX".equals(product)) {
            return new Values("255", "LVARCHAR", true,
                    "255", "LVARCHAR", true);
        }
        if (isPostgresFamily(product)) {
            return new Values("10485760", "TEXT", false,
                    "10485760", "TEXT", false);
        }
        return Values.none();
    }

    public static boolean hasSqlModeValue(String sqlMode) {
        if (sqlMode == null || sqlMode.isBlank()) {
            return false;
        }
        String value = sqlMode.trim();
        if (value.toLowerCase(Locale.ROOT).startsWith("sqlmode=")) {
            value = value.substring("sqlmode=".length()).trim();
        }
        return !value.isEmpty() && !"none".equalsIgnoreCase(value);
    }

    private static boolean isPostgresFamily(String type) {
        return "POSTGRESQL".equals(type) || "KINGBASE".equals(type)
                || "GBASE 8C".equals(type) || "OPENGAUSS".equals(type)
                || "POSTGRES".equals(type);
    }
}
