package com.dbboys.service.ddl;

import com.dbboys.model.ForeignKey;

/**
 * 由外键元数据生成标准 ALTER TABLE ADD CONSTRAINT 语句（迁移与复制粘贴共用）。
 */
public final class ForeignKeyDdlBuilder {

    private ForeignKeyDdlBuilder() {
    }

    /** 标准外键 DDL（跨族尽力而为；目标库不兼容由执行报错记 FAILED）。规则仅在有显式动作时附加。 */
    public static String buildAddForeignKeySql(ForeignKey fk, String targetType) {
        return buildAddForeignKeySql(fk, targetType, true);
    }

    public static String buildAddForeignKeySql(ForeignKey fk, String targetType,
                                               boolean oracleQuoteIdentifiers) {
        boolean oracle = "ORACLE".equalsIgnoreCase(targetType);
        boolean quoteOracle = oracle && oracleQuoteIdentifiers;
        String tableName = oracle
                ? (quoteOracle ? DdlTextSupport.quoteOracleIdentifier(fk.getTableName())
                : DdlTextSupport.unquotedOracleIdentifier(fk.getTableName())) : fk.getTableName();
        String refTableName = oracle
                ? (quoteOracle ? DdlTextSupport.quoteOracleIdentifier(fk.getRefTableName())
                : DdlTextSupport.unquotedOracleIdentifier(fk.getRefTableName())) : fk.getRefTableName();
        String columns = oracle
                ? (quoteOracle ? DdlTextSupport.quoteOracleColumnList(fk.getColumns())
                : DdlTextSupport.unquotedOracleColumnList(fk.getColumns())) : fk.getColumns();
        String refColumns = oracle
                ? (quoteOracle ? DdlTextSupport.quoteOracleColumnList(fk.getRefColumns())
                : DdlTextSupport.unquotedOracleColumnList(fk.getRefColumns())) : fk.getRefColumns();
        StringBuilder sb = new StringBuilder("ALTER TABLE ").append(tableName);
        String name = oracle
                ? (quoteOracle ? DdlTextSupport.quoteOracleIdentifier(fk.getName())
                : DdlTextSupport.unquotedOracleIdentifier(fk.getName())) : fk.getName();
        if (isGbaseConstraintSyntax(targetType)) {
            sb.append(" ADD CONSTRAINT FOREIGN KEY (").append(columns).append(")")
                    .append(" REFERENCES ").append(refTableName)
                    .append(" (").append(refColumns).append(")");
            if (name != null && !name.isBlank()) {
                sb.append(" CONSTRAINT ").append(name);
            }
        } else {
            if (name != null && !name.isBlank()) {
                sb.append(" ADD CONSTRAINT ").append(name);
            }
            sb.append(" FOREIGN KEY (").append(columns).append(")")
                    .append(" REFERENCES ").append(refTableName)
                    .append(" (").append(refColumns).append(")");
        }
        if (fk.getDeleteRule() != null) {
            sb.append(" ON DELETE ").append(fk.getDeleteRule());
        }
        if (fk.getUpdateRule() != null) {
            sb.append(" ON UPDATE ").append(fk.getUpdateRule());
        }
        return sb.toString();
    }

    private static boolean isGbaseConstraintSyntax(String targetType) {
        return "GBASE 8S".equalsIgnoreCase(targetType) || "INFORMIX".equalsIgnoreCase(targetType);
    }
}
