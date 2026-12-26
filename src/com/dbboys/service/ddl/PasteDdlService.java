package com.dbboys.service.ddl;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.PlatformCapability;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.Index;
import com.dbboys.model.TableConstraint;
import com.dbboys.service.migration.IndexDdlPlanner;
import com.dbboys.service.migration.MigrationConnectInfo;
import com.dbboys.service.migration.MigrationConnections;
import com.dbboys.service.migration.SqlModeDdlSupport;
import com.dbboys.service.ddl.TableDdlConverter.ConvertedDdl;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * 表/对象粘贴的 DDL 转换、索引生成与脚本执行（service 层，供粘贴入口调用）。
 * 索引规则与迁移共用 {@link IndexDdlPlanner}；执行连接统一走 {@link MigrationConnections}
 * 并用 {@link SqlScriptRunner} 按目标方言解析切分后逐条下发。
 */
public final class PasteDdlService {
    private static final Logger LOG = LogManager.getLogger(PasteDdlService.class);

    private PasteDdlService() {
    }

    public static String targetMappingType(Connect dst) {
        return MigrationConnectInfo.resolveTargetMappingType(
                dst, dst.getCatalog(), dst.getSessionCatalog());
    }

    /** 按与迁移一致的规则转换建表 DDL（原生可回放时拆分外键，跨库时 TypeMapper 重建）。 */
    public static ConvertedDdl convertTableDdl(Connection conn, Connect src, Connect dst,
                                               String sourceDbName, String srcTable, String dstTable) throws Exception {
        DatabasePlatform sourcePlatform = PlatformResolvers.get().requirePlatform(src);
        String connectionSourceType = MigrationConnectInfo.sourceMappingType(src);
        String sourceProductDbType = src == null ? null : src.getDbtype();
        String sourceType = MigrationConnectInfo.resolveTableSourceMappingType(
                sourcePlatform.metadata(), conn, srcTable, sourceProductDbType, connectionSourceType);
        boolean defaultTableMapping = MigrationConnectInfo.shouldUseDefaultTableMapping(
                sourceProductDbType, sourceType, connectionSourceType);
        String targetType = targetMappingType(dst);
        String sourceEffectiveType = sourceType;
        boolean nativeReplay = !defaultTableMapping && sourceType != null && targetType != null
                && MigrationConnectInfo.canReplayNativeTableDdl(
                        src, dst, targetType, sourceEffectiveType);
        try {
            return TableDdlConverter.convert(conn, sourcePlatform, sourceDbName,
                    sourceType, targetType, sourceEffectiveType, nativeReplay,
                    srcTable, dstTable,
                    MigrationConnectInfo.usesOracleQuotedIdentifiers(dst, targetType),
                    dst == null ? null : dst.getDbtype(),
                    dst == null ? null : dst.getSqlmode());
        } catch (ObjectDdlService.DdlUnsupportedException e) {
            throw new IllegalStateException(
                    I18n.t("tablecopy.error.ddl_unsupported", "该数据库不支持导出此对象的DDL"));
        }
    }

    /** 生成粘贴表的 post-data 索引脚本：与迁移共用去重/主键唯一重叠跳过/LOB 跳过/文本索引前缀规则。
     *  元数据或转换失败直接抛异常由界面报错，不再把错误拼成 SQL 注释混入脚本。 */
    public static String buildTableIndexesDdl(Connection conn, Connect src, Connect dst,
                                              String dbName, String srcTable, String dstTable,
                                              String convertedDdlScript) throws SQLException {
        DatabasePlatform sourcePlatform = PlatformResolvers.get().requirePlatform(src);
        String connectionSourceType = MigrationConnectInfo.sourceMappingType(src);
        String sourceProductDbType = src == null ? null : src.getDbtype();
        String sourceMappingType = MigrationConnectInfo.resolveTableSourceMappingType(
                sourcePlatform.metadata(), conn, srcTable, sourceProductDbType, connectionSourceType);
        boolean defaultTableMapping = MigrationConnectInfo.shouldUseDefaultTableMapping(
                sourceProductDbType, sourceMappingType, connectionSourceType);
        String targetType = targetMappingType(dst);
        boolean nativeDdl = !defaultTableMapping && sourceMappingType != null && targetType != null
                && MigrationConnectInfo.canReplayNativeTableDdl(src, dst, targetType, sourceMappingType);
        if (tableDdlAlreadyHasIndexes(convertedDdlScript, targetType, nativeDdl)) {
            return "";
        }
        List<Index> indexes = sourcePlatform.metadata().getTableIndexes(conn, dbName, srcTable);
        if (indexes == null || indexes.isEmpty()) {
            return "";
        }
        List<String> pkColumns = sourcePlatform.metadata().getPrimaryKeyColumns(conn, srcTable);
        List<ColumnsInfo> sourceColumns = sourcePlatform.metadata().getColumns(conn, srcTable);
        List<TableConstraint> constraints;
        try {
            constraints = sourcePlatform.metadata().getTableConstraints(conn, srcTable);
        } catch (Exception e) {
            LOG.debug("获取表约束失败（仅影响唯一索引去重）: {}", e.getMessage());
            constraints = List.of();
        }
        IndexDdlPlanner.TableIndexMeta meta = new IndexDdlPlanner.TableIndexMeta(
                sourceColumns == null ? List.of() : sourceColumns,
                pkColumns == null ? List.of() : pkColumns,
                constraints == null ? List.of() : constraints);
        boolean oracleQuoteIdentifiers = MigrationConnectInfo.usesOracleQuotedIdentifiers(dst, targetType);
        String srcTableBare = lastSegment(srcTable);
        String dstTableBare = lastSegment(dstTable);
        java.util.Set<String> tracker = new java.util.HashSet<>();
        StringBuilder sb = new StringBuilder();
        for (Index index : indexes) {
            if (index == null) continue;
            String idxTable = index.getTableName() != null && !index.getTableName().isBlank()
                    ? index.getTableName() : index.getTabname();
            if (idxTable == null || !idxTable.equalsIgnoreCase(srcTableBare)) continue;
            String columns = index.getCols() != null && !index.getCols().isBlank()
                    ? index.getCols() : index.getIndexCols();
            if (columns == null || columns.isBlank()) continue;
            String indexName = index.getName();
            if (indexName == null || indexName.isBlank()) continue;
            String targetIndexName = srcTableBare.equalsIgnoreCase(dstTableBare)
                    ? indexName : dstTableBare + "_" + indexName;
            String one = IndexDdlPlanner.buildIndexStatement(
                    index, targetIndexName, srcTableBare, dstTableBare, columns, targetType,
                    oracleQuoteIdentifiers, sourceMappingType,
                    src == null ? null : src.getDbtype(), dst == null ? null : dst.getDbtype(),
                    meta, tracker);
            if (!one.isBlank()) sb.append(one).append('\n');
        }
        return sb.toString();
    }

    /** 建表 DDL 已含索引定义时不再追加索引语句。 */
    public static boolean tableDdlAlreadyHasIndexes(String ddl, String dbType, boolean nativeDdl) {
        if (ddl == null || ddl.isBlank()) return false;
        if (java.util.regex.Pattern.compile("(?is)\\bCREATE\\s+(?:UNIQUE\\s+|CLUSTER\\s+)?INDEX\\b")
                .matcher(ddl).find()) return true;
        return nativeDdl && "MYSQL".equalsIgnoreCase(dbType)
                && java.util.regex.Pattern.compile("(?is)\\b(?:KEY|INDEX)\\b").matcher(ddl).find();
    }

    /** 用户在弹窗中改名建表语句时，同步修正生成索引语句里的目标表名/索引名。 */
    public static String rewriteIndexStatementsForTarget(String ddlText, String oldTable, String newTable) {
        String newBare = lastSegment(newTable);
        if (ddlText == null || ddlText.isBlank()
                || oldTable == null || newTable == null || oldTable.equalsIgnoreCase(newBare)) {
            return ddlText;
        }
        StringBuilder sb = new StringBuilder();
        for (String line : ddlText.split("\n", -1)) {
            String upper = line.toUpperCase(Locale.ROOT);
            if (upper.contains("CREATE") && upper.contains("INDEX")) {
                line = line.replaceAll("(?i)\\bON\\s+(?:[\"'`\\[\\]\\w.]+\\.)?[\"'`\\[\\]]*"
                                + java.util.regex.Pattern.quote(oldTable) + "[\"'`\\[\\]]*\\b",
                        " ON " + java.util.regex.Matcher.quoteReplacement(newTable));
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("(?i)^\\s*CREATE\\s+(?:UNIQUE\\s+|CLUSTER\\s+|CLUSTERED\\s+|NONCLUSTERED\\s+)*INDEX\\s+([^\\s(]+)")
                        .matcher(line);
                if (m.find()) {
                    String indexName = m.group(1);
                    String bare = indexName.replaceAll("[\"'`\\[\\]]", "");
                    if (!bare.regionMatches(true, 0, newBare + "_", 0, newBare.length() + 1)) {
                        line = line.substring(0, m.start(1)) + newBare + "_" + indexName
                                + line.substring(m.end(1));
                    }
                }
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** 跨库 DDL 文本归一化，并对无模式限定词的库剥掉源属主/模式限定。 */
    public static String normalizeForTarget(String ddl, Connect src, Connect target,
                                            Collection<String> ownerCandidates) {
        if (ddl == null || ddl.isBlank()) return ddl;
        String normalized = DdlNormalizer.normalizeForTarget(ddl,
                src == null ? null : src.getDbtype(),
                target == null ? null : target.getDbtype(), false);
        try {
            if (target != null && PlatformResolvers.get().requirePlatform(target)
                    .has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA)) {
                return normalized;
            }
        } catch (Exception e) {
            LOG.debug("平台能力检查跳过: {}", e.getMessage());
        }
        LinkedHashSet<String> owners = new LinkedHashSet<>();
        if (ownerCandidates != null) {
            for (String q : ownerCandidates) if (q != null && !q.isBlank()) owners.add(q);
        }
        if (src != null && src.getUsername() != null && !src.getUsername().isBlank()) {
            owners.add(src.getUsername());
        }
        return SqlModeDdlSupport.removeOwnerQualifiers(normalized, owners);
    }

    /** 把 DDL 里的源模式限定词对齐到目标模式（有模式的库）或剥掉（无模式的库）。 */
    public static String rewriteSchemaQualifiers(String ddl, Connect dst, String targetSchema,
                                                 Collection<String> sourceQualifiers) {
        if (ddl == null || ddl.isBlank()) return ddl;
        boolean strip;
        try {
            strip = PlatformResolvers.get().requirePlatform(dst).catalogModel()
                    == DatabasePlatform.CatalogModel.DATABASE;
        } catch (Exception e) {
            LOG.debug("获取目标 catalogModel 失败，跳过限定词重写: {}", e.getMessage());
            return ddl;
        }
        String replacement = targetSchema == null || targetSchema.isBlank() ? null : targetSchema.trim();
        if (!strip && replacement == null) return ddl;
        String result = ddl;
        for (String qualifier : sourceQualifiers) {
            if (qualifier == null || qualifier.isBlank()) continue;
            result = DdlTextSupport.rewriteQualifier(result, qualifier, strip ? null : replacement);
        }
        return result;
    }

    /** 去掉源库/源模式/目标库/目标模式限定词（目标不支持会话 schema 切换时保留目标模式限定）。 */
    public static String stripSchemaQualifiers(String ddl, Connect dst,
                                               String targetDatabase, String targetSchema,
                                               Collection<String> sourceQualifiers) {
        if (ddl == null || ddl.isBlank()) return ddl;
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        for (String q : sourceQualifiers) if (q != null && !q.isBlank()) candidates.add(q.trim());
        if (targetDatabase != null && !targetDatabase.isBlank()) candidates.add(targetDatabase.trim());
        boolean stripTargetSchema = true;
        try {
            stripTargetSchema = !PlatformResolvers.get().requirePlatform(dst)
                    .has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA);
        } catch (Exception e) {
            LOG.debug("检查目标 schema 限定能力失败，默认剥离目标模式限定: {}", e.getMessage());
        }
        if (stripTargetSchema && targetSchema != null && !targetSchema.isBlank()) {
            candidates.add(targetSchema.trim());
        }
        String result = ddl;
        for (String qualifier : candidates.stream()
                .filter(s -> s != null && !s.isBlank())
                .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                .toList()) {
            result = DdlTextSupport.rewriteQualifier(result, qualifier, null);
        }
        return result;
    }

    /** 按目标有效 SQLMODE 解析并执行 DDL 脚本；连接走迁移统一的 MigrationConnections 会话初始化。 */
    public static void executeScript(Connect dst, String ddlText, String targetSyntaxType) throws Exception {
        executeScripts(dst, targetSyntaxType, ddlText);
    }

    /** 同一目标连接与一次会话初始化下顺序执行多段脚本（用于不迁数据时建表 + 后置脚本一次下发）。 */
    public static void executeScripts(Connect dst, String targetSyntaxType, String... scripts) throws Exception {
        if (scripts == null || scripts.length == 0) return;
        boolean anyNonBlank = false;
        for (String s : scripts) if (s != null && !s.isBlank()) { anyNonBlank = true; break; }
        if (!anyNonBlank) return;
        SqlParser parser = SqlParserSelector.resolve(
                PlatformResolvers.get(), dst, targetSyntaxType);
        try (Connection conn = MigrationConnections.create(dst);
             Statement stmt = conn.createStatement()) {
            applyPasteSchema(conn, dst);
            for (String script : scripts) {
                if (script == null || script.isBlank()) continue;
                SqlScriptRunner.run(script, parser, sql -> executeStatement(stmt, sql));
            }
        }
    }


    private static void applyPasteSchema(Connection conn, Connect dst) {
        String schema = dst == null ? null : dst.getSessionCatalog();
        if (schema == null || schema.isBlank()) {
            return;
        }
        DatabasePlatform targetPlatform = PlatformResolvers.get().requirePlatform(dst);
        if (targetPlatform.has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA)) {
            return;
        }
        try {
            conn.setSchema(schema);
            return;
        } catch (Exception e) {
            LOG.debug("conn.setSchema 不支持，尝试方言 schema SQL: {}", e.getMessage());
        }
        String dbtype = dst.getDbtype() == null ? "" : dst.getDbtype().toUpperCase(Locale.ROOT);
        String quoted = "\"" + schema.replace("\"", "\"\"") + "\"";
        String sql = switch (dbtype) {
            case "ORACLE", "DAMENG" -> "ALTER SESSION SET CURRENT_SCHEMA = " + quoted;
            case "POSTGRESQL", "OPENGAUSS", "KINGBASE", "GBASE 8C" -> "SET search_path TO " + quoted;
            case "DB2" -> "SET CURRENT SCHEMA " + quoted;
            default -> null;
        };
        if (sql != null) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute(sql);
            } catch (Exception e) {
                LOG.debug("设置会话 schema 跳过: {}", e.getMessage());
            }
        }
    }

    private static void executeStatement(Statement stmt, String statement) throws Exception {
        String execSql = statement == null ? "" : statement.trim();
        String upper = execSql.toUpperCase(Locale.ROOT);
        if (!(upper.startsWith("BEGIN") || upper.startsWith("DECLARE")
                || SqlParserUtil.endsWithPlSqlEndSemicolon(execSql)) && execSql.endsWith(";")) {
            execSql = execSql.substring(0, execSql.length() - 1).trim();
        }
        if (!execSql.isEmpty()) {
            stmt.execute(execSql);
        }
    }

    private static String lastSegment(String name) {
        return DdlTextSupport.lastSegment(name);
    }
}
