package com.dbboys.service.migration;

import com.dbboys.model.Connect;
import com.dbboys.service.migration.TableMigrationService.MigrationRequest;
import com.dbboys.service.migration.type.TargetSemantics;

/**
 * 一次迁移任务的源/目标方言与标识符策略快照：任务初始化时解析一次，之后各 DDL
 * 生成、列类型映射与数据绑定直接复用，避免反复按 dbtype/sqlmode 字符串重算。
 */
final class MigrationDialectContext {
    final String sourceMappingType;
    final TargetSemantics targetSemantics;
    final String ddlTargetType;
    final boolean oracleQuoteIdentifiers;
    final boolean unquotedTargetIdentifiers;
    final boolean postgresTarget;
    final boolean sqliteTarget;
    final boolean rawHexTarget;
    final boolean oracleCompatibilityTarget;
    final boolean gbaseMysqlSqlMode;
    final String fkDialectTag;

    private MigrationDialectContext(Connect source, Connect target, String targetMappingType) {
        this(source, target, targetMappingType, null);
    }

    private MigrationDialectContext(Connect source, Connect target, String targetMappingType, String modeId) {
        String srcProd = source == null ? null : source.getDbtype();
        String tgtProd = target == null ? null : target.getDbtype();
        this.sourceMappingType = MigrationConnectInfo.sourceMappingType(source);
        this.targetSemantics = TargetSemantics.from(target, targetMappingType, modeId);
        this.ddlTargetType = this.targetSemantics.ddlDialect();
        this.oracleQuoteIdentifiers = MigrationConnectInfo.usesOracleQuotedIdentifiers(target, ddlTargetType);
        String trimmedProd = tgtProd == null ? null : tgtProd.trim();
        this.unquotedTargetIdentifiers = trimmedProd != null
                && ("GBASE 8S".equalsIgnoreCase(trimmedProd) || "INFORMIX".equalsIgnoreCase(trimmedProd));
        String upperProd = tgtProd == null ? "" : tgtProd.toUpperCase(java.util.Locale.ROOT);
        this.postgresTarget = upperProd.equals("POSTGRESQL") || upperProd.equals("KINGBASE")
                || upperProd.equals("OPENGAUSS") || upperProd.equals("GBASE 8C")
                || "POSTGRESQL".equalsIgnoreCase(ddlTargetType);
        this.sqliteTarget = "SQLITE".equals(upperProd) || "SQLITE".equalsIgnoreCase(ddlTargetType);
        this.rawHexTarget = "ORACLE".equalsIgnoreCase(tgtProd);
        this.oracleCompatibilityTarget = MigrationConnectInfo.isOracleCompatibilityMode(target, ddlTargetType);
        this.gbaseMysqlSqlMode = "GBASE 8S".equalsIgnoreCase(tgtProd) && "MYSQL".equalsIgnoreCase(ddlTargetType);
        this.fkDialectTag = !"GBASE 8S".equalsIgnoreCase(tgtProd) ? null
                : "MYSQL".equalsIgnoreCase(ddlTargetType) ? "GBASE8S_MYSQL"
                : "ORACLE".equalsIgnoreCase(ddlTargetType) ? "GBASE8S_ORACLE" : "GBASE8S_GBASE";
    }

    static MigrationDialectContext create(MigrationRequest request, String targetMappingType) {
        return create(request, targetMappingType, null);
    }

    static MigrationDialectContext create(MigrationRequest request, String targetMappingType, String modeId) {
        return new MigrationDialectContext(
                request == null ? null : request.source(),
                request == null ? null : request.target(), targetMappingType, modeId);
    }
}
