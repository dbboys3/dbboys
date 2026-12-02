package com.dbboys.service.ddl;

import com.dbboys.service.migration.SqlModeDdlSupport;

/**
 * 目标端 DDL 规范化：迁移与复制粘贴共用的同一份规则。
 */
public final class DdlNormalizer {

    private DdlNormalizer() {
    }

    /**
     * 统一规范化：去掉会话级 SET SQLMODE；Oracle 源到非 Oracle 目标（或目标处于 Oracle 兼容模式）
     * 时去掉 EDITIONABLE 等版本修饰；Oracle 兼容模式再去掉双引号标识符并转大写。
     */
    public static String normalizeForTarget(String ddl, String sourceDbType,
                                            String targetDbType, boolean oracleCompatibilityMode) {
        String normalized = SqlModeDdlSupport.removeSetEnvironmentSqlMode(ddl);
        if (SqlModeDdlSupport.shouldRemoveOracleEdition(sourceDbType, targetDbType)
                || oracleCompatibilityMode) {
            normalized = SqlModeDdlSupport.removeOracleEditionModifiers(normalized);
        }
        if (oracleCompatibilityMode) {
            normalized = SqlModeDdlSupport.removeOracleDoubleQuotedIdentifiers(normalized);
        }
        return normalized;
    }

    /** Oracle 兼容模式目标的完整规范化：去版本修饰 + 去双引号转大写。 */
    public static String normalizeOracleCompatibility(String ddl) {
        return SqlModeDdlSupport.removeOracleDoubleQuotedIdentifiers(
                SqlModeDdlSupport.removeOracleEditionModifiers(ddl));
    }
}
