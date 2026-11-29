package com.dbboys.dialect.common;

import java.util.List;
import java.util.Locale;

/**
 * openGauss 系（openGauss、GBase 8c）建库兼容模式（DBCOMPATIBILITY）的换算：
 * 建库选项、界面展示名（oracle/mysql/postgres/teradata）与迁移类型映射名（"Oracle"/"MySQL"）。
 * 兼容模式是建库属性，创建后不可修改。
 */
public final class OpenGaussCompatModes {

    private OpenGaussCompatModes() {}

    /**
     * 建库兼容模式选项（openGauss 与 GBase 8c 一致）：A（Oracle，服务端默认）、
     * PG（POSTGRES）、B（MySQL）、C（Teradata，已废弃）。
     */
    public static List<String> createDatabaseOptions() {
        return List.of(
                "A(兼容Oracle)",
                "PG(兼容POSTGRES)",
                "B(兼容MySQL)",
                "C(兼容Teradata)"
        );
    }

    /** 把兼容模式选项（如 "A(兼容Oracle)"）拼成 DBCOMPATIBILITY 子句；空选项原样返回。 */
    public static String appendCompatMode(String createDatabaseSql, String compatMode) {
        String mode = normalizeCreateDatabaseMode(compatMode);
        if (mode.isEmpty()) {
            return createDatabaseSql;
        }
        return createDatabaseSql + " DBCOMPATIBILITY = '" + mode + "'";
    }

    /** 接受数据库元数据中的 oracle/mysql/postgres/teradata 或建库选项 A/PG/B/C。 */
    public static String normalizeCreateDatabaseMode(String compatMode) {
        String mode = compatMode == null ? "" : compatMode.replaceAll("\\([^()]*\\)", "").trim();
        return switch (mode.toUpperCase(Locale.ROOT)) {
            case "A", "ORACLE", "ORA" -> "A";
            case "PG", "POSTGRES", "POSTGRESQL" -> "PG";
            case "B", "M", "MYSQL" -> "B";
            case "C", "TERADATA" -> "C";
            default -> "";
        };
    }

    /** datcompatibility 原值 → 界面展示名：A→oracle、B/M→mysql、PG→postgres、C→teradata。 */
    public static String displayName(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return "postgres";
        }
        return switch (rawMode.trim().toUpperCase(Locale.ROOT)) {
            case "A" -> "oracle";
            case "B", "M" -> "mysql";
            case "C" -> "teradata";
            default -> "postgres";
        };
    }

    /** datcompatibility 原值 → 迁移/粘贴类型映射名：A→"Oracle"、B/M→"MySQL"，其余 null（按 PG 系）。 */
    public static String mappingSqlMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return null;
        }
        return switch (rawMode.trim().toUpperCase(Locale.ROOT)) {
            case "A" -> "Oracle";
            case "B", "M" -> "MySQL";
            default -> null;
        };
    }
}
