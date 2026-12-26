package com.dbboys.service.ddl;

import com.dbboys.model.ForeignKey;

/**
 * 由外键元数据生成标准 ALTER TABLE ADD CONSTRAINT 语句（迁移与复制粘贴共用）。
 */
public final class ForeignKeyDdlBuilder {

    private ForeignKeyDdlBuilder() {
    }

    public static String buildAddForeignKeySql(ForeignKey fk, String targetType) {
        return buildAddForeignKeySql(fk, targetType, true);
    }

    public static String buildAddForeignKeySql(ForeignKey fk, String targetType,
                                               boolean oracleQuoteIdentifiers) {
        return buildAddForeignKeySql(fk, targetType, oracleQuoteIdentifiers, null);
    }

    /** dialectTag 仅用于 GBase 8S 的约束名摆放等语法形式；ON DELETE / ON UPDATE 规则一律按源端原样输出直接执行。 */
    public static String buildAddForeignKeySql(ForeignKey fk, String targetType,
                                               boolean oracleQuoteIdentifiers, String dialectTag) {
        boolean gbaseGbase = isGbaseGbaseDialect(targetType, dialectTag);
        boolean gbaseOracle = "GBASE8S_ORACLE".equalsIgnoreCase(dialectTag);
        boolean oracle = isOracleTarget(targetType) || gbaseOracle;
        boolean quoteOracle = oracle && !gbaseOracle && oracleQuoteIdentifiers;
        String tableName = quoteOracle
                ? DdlTextSupport.quoteOracleIdentifier(fk.getTableName())
                : (oracle && isOracleTarget(targetType)
                    ? DdlTextSupport.unquotedOracleIdentifier(fk.getTableName())
                    : cleanSimpleIdentifier(fk.getTableName(), targetType));
        String refTableName = quoteOracle
                ? DdlTextSupport.quoteOracleIdentifier(fk.getRefTableName())
                : (oracle && isOracleTarget(targetType)
                    ? DdlTextSupport.unquotedOracleIdentifier(fk.getRefTableName())
                    : cleanSimpleIdentifier(fk.getRefTableName(), targetType));
        String columns = (oracle && isOracleTarget(targetType))
                ? (quoteOracle ? DdlTextSupport.quoteOracleColumnList(fk.getColumns())
                    : DdlTextSupport.unquotedOracleColumnList(fk.getColumns()))
                : cleanColumnList(fk.getColumns(), targetType, false);
        String refColumns = (oracle && isOracleTarget(targetType))
                ? (quoteOracle ? DdlTextSupport.quoteOracleColumnList(fk.getRefColumns())
                    : DdlTextSupport.unquotedOracleColumnList(fk.getRefColumns()))
                : cleanColumnList(fk.getRefColumns(), targetType, false);

        StringBuilder sb = new StringBuilder("ALTER TABLE ").append(tableName).append(" ADD ");
        if (gbaseGbase || "INFORMIX".equalsIgnoreCase(targetType)) {
            sb.append("CONSTRAINT FOREIGN KEY (").append(columns).append(")")
                    .append(" REFERENCES ").append(refTableName).append(" (").append(refColumns).append(")");
            appendReferentialActions(sb, fk);
            if (gbaseGbase) {
                String name = cleanIdentifier(fk.getName(), false);
                if (name != null && !name.isBlank()) sb.append(" CONSTRAINT ").append(name);
            }
        } else {
            String constraintName = cleanIdentifier(fk.getName(), quoteOracle);
            if (constraintName != null && !constraintName.isBlank()) {
                sb.append("CONSTRAINT ").append(constraintName).append(' ');
            }
            sb.append("FOREIGN KEY (").append(cleanColumnList(columns, targetType, quoteOracle)).append(")")
                    .append(" REFERENCES ").append(cleanSimpleIdentifier(refTableName, targetType))
                    .append(" (").append(cleanColumnList(refColumns, targetType, quoteOracle)).append(")");
            appendReferentialActions(sb, fk);
        }
        return sb.toString();
    }

    /** Inline CREATE TABLE fragment (FOREIGN KEY ... REFERENCES ...) for targets like SQLite. */
    public static String buildInlineForeignKeySql(ForeignKey fk, String targetType) {
        return buildInlineForeignKeySql(fk, targetType, null);
    }

    public static String buildInlineForeignKeySql(ForeignKey fk, String targetType, String dialectTag) {
        boolean oracle = isOracleTarget(targetType) && !isGbaseGbaseDialect(targetType, dialectTag);
        String columns = oracle ? DdlTextSupport.unquotedOracleColumnList(fk.getColumns())
                : cleanColumnList(fk.getColumns(), targetType, false);
        String refColumns = oracle ? DdlTextSupport.unquotedOracleColumnList(fk.getRefColumns())
                : cleanColumnList(fk.getRefColumns(), targetType, false);
        String tableRef = oracle ? DdlTextSupport.unquotedOracleIdentifier(fk.getRefTableName())
                : cleanSimpleIdentifier(fk.getRefTableName(), targetType);
        StringBuilder sb = new StringBuilder("FOREIGN KEY (").append(columns).append(")")
                .append(" REFERENCES ").append(tableRef).append(" (").append(refColumns).append(")");
        appendReferentialActions(sb, fk);
        return sb.toString();
    }

    private static boolean isGbaseGbaseDialect(String targetType, String dialectTag) {
        if ("GBASE8S_GBASE".equalsIgnoreCase(dialectTag)) return true;
        if (dialectTag != null) return false;
        return "GBASE 8S".equalsIgnoreCase(targetType) || "GBASE".equalsIgnoreCase(targetType);
    }

    private static boolean isOracleTarget(String targetType) {
        return "ORACLE".equalsIgnoreCase(targetType) || "DAMENG".equalsIgnoreCase(targetType);
    }

    private static void appendReferentialActions(StringBuilder sb, ForeignKey fk) {
        String deleteRule = normalizeRule(fk.getDeleteRule());
        if (!deleteRule.isEmpty() && !"NO ACTION".equals(deleteRule)) {
            sb.append(" ON DELETE ").append(deleteRule);
        }
        String updateRule = normalizeRule(fk.getUpdateRule());
        if (!updateRule.isEmpty() && !"NO ACTION".equals(updateRule)) {
            sb.append(" ON UPDATE ").append(updateRule);
        }
    }

    private static String normalizeRule(String rule) {
        return rule == null ? "" : rule.trim().replaceAll("\\s+", " ").toUpperCase(java.util.Locale.ROOT);
    }

    private static String cleanIdentifier(String name, boolean quoteOracle) {
        if (name == null || name.isBlank()) return "";
        String t = name.trim();
        if (t.startsWith("\"") && t.endsWith("\"")) t = t.substring(1, t.length() - 1);
        t = t.replace("`", "");
        if (quoteOracle) return DdlTextSupport.quoteOracleIdentifier(t);
        return t;
    }

    private static String cleanSimpleIdentifier(String name, String targetType) {
        if (name == null) return "";
        String t = name.trim();
        if ("SQLSERVER".equalsIgnoreCase(targetType)) return bracketIdentifier(t);
        if (!"MYSQL".equalsIgnoreCase(targetType)) t = t.replace("`", "");
        return t;
    }

    private static String cleanColumnList(String columns, String targetType, boolean oracle) {
        if (columns == null || oracle) return columns;
        if ("MYSQL".equalsIgnoreCase(targetType)) return columns;
        if ("SQLSERVER".equalsIgnoreCase(targetType)) {
            StringBuilder sb = new StringBuilder();
            for (String part : columns.split(",")) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(bracketIdentifier(part));
            }
            return sb.toString();
        }
        return columns.replace("`", "");
    }

    private static String bracketIdentifier(String part) {
        String v = part == null ? "" : part.trim().replace("`", "").replace("\"", "");
        if (v.startsWith("[") && v.endsWith("]")) return v;
        return "[" + v.replace("]", "]]") + "]";
    }
}
