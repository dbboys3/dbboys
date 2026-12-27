package com.dbboys.service.migration.type;

import java.util.Locale;

/**
 * 目标兼容模式的受控标识（modeId）规范化：把各平台 sqlmode 字符串、建库兼容模式标记或映射字面量
 * 统一转成不随产品回退混淆的 modeId。modeId 描述“模式身份”，mappingType 描述“类型映射字面量”，
 * physicalProduct 描述“物理产品”，三者职责分离。
 */
public final class CompatibilityModes {
    public static final String ORACLE = "oracle";
    public static final String MYSQL = "mysql";
    public static final String PG = "pg";
    public static final String MSSQL = "mssql";
    public static final String SQL92 = "sql92";
    public static final String DM = "dm";
    public static final String DM6 = "dm6";
    public static final String OCEANBASE = "oceanbase";
    public static final String TERADATA = "teradata";
    public static final String GBASE = "gbase";

    private CompatibilityModes() {
    }

    /** 从 sqlmode 字符串（可带 sqlmode= 前缀）解析 modeId；空值或 none 返回 null，未知模式保留其小写标识。 */
    public static String fromSqlMode(String sqlMode, String physicalProduct) {
        String token = cleanToken(sqlMode);
        if (token == null || "none".equals(token)) {
            return null;
        }
        return switch (token) {
            case "oracle", "ora", "a" -> ORACLE;
            case "mysql", "b", "m" -> MYSQL;
            case "postgres", "postgresql", "pg" -> PG;
            case "mssql", "sqlserver" -> MSSQL;
            case "sql92" -> SQL92;
            case "dm" -> DM;
            case "dm6" -> DM6;
            case "oceanbase" -> OCEANBASE;
            case "teradata", "c" -> TERADATA;
            case "gbase" -> GBASE;
            default -> token;
        };
    }

    /** 只有映射字面量/物理产品名时的回退推断（无显式 sqlmode 可用时使用）。 */
    public static String inferModeId(String mappingType, String physicalProduct) {
        String mt = mappingType == null ? "" : mappingType.trim().toUpperCase(Locale.ROOT);
        String pp = physicalProduct == null ? "" : physicalProduct.trim().toUpperCase(Locale.ROOT);
        if ("ORACLE".equals(mt)) return ORACLE;
        if ("MYSQL".equals(mt)) return MYSQL;
        if ("GBASE 8S".equals(mt) && "GBASE 8S".equals(pp)) return GBASE;
        if ("GBASE 8S".equals(mt) || "INFORMIX".equals(pp) || "GBASE 8S".equals(pp)) return GBASE;
        if ("POSTGRESQL".equals(mt) || "PG".equals(mt) || "POSTGRES".equals(mt)) return PG;
        if ("GBASE 8C".equals(pp) || "KINGBASE".equals(pp)) return PG;
        if ("DAMENG".equals(pp)) return DM;
        String token = cleanToken(mt);
        return token != null ? token : cleanToken(pp);
    }

    /** TypeProfile 声明的 sqlMode 键 → modeId（方言产品兜底 profile 的 sqlMode 写的是产品名，映射到其对应模式）。 */
    public static String fromProfileSqlMode(String profileSqlMode, String product) {
        String raw = profileSqlMode == null ? "" : profileSqlMode.trim().toUpperCase(Locale.ROOT);
        String prod = product == null ? "" : product.trim().toUpperCase(Locale.ROOT);
        if (raw.equals(prod) && !raw.isEmpty()) {
            if ("GBASE 8S".equals(prod)) return GBASE;
            if ("DAMENG".equals(prod)) return DM;
            return PG;
        }
        String id = fromSqlMode(profileSqlMode, product);
        return id != null ? id : inferModeId(profileSqlMode, product);
    }

    private static String cleanToken(String value) {
        if (value == null) return null;
        String t = value.trim();
        if (t.regionMatches(true, 0, "sqlmode=", 0, 8)) t = t.substring(8).trim();
        int paren = t.indexOf('(');
        if (paren >= 0) t = t.substring(0, paren).trim();
        if (t.isEmpty()) return null;
        return t.toLowerCase(Locale.ROOT);
    }
}
