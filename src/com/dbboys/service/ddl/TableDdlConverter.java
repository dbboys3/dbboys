package com.dbboys.service.ddl;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.ForeignKeyDdlSplitter;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.ForeignKey;
import com.dbboys.model.TableConstraint;
import com.dbboys.service.migration.SqlModeDdlSupport;
import com.dbboys.service.migration.type.CharacterLengthDefaults;
import com.dbboys.service.migration.type.TypeMapper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 跨库建表 DDL 转换管线（复制粘贴与迁移共用）：
 * 原生可回放时取 {@code printTableForMigration} 并拆分外键（随数据后置），
 * 同时从元数据补齐拆分中遗漏的外键；不可回放时按结构走 {@link TypeMapper} 重建。
 * 主键、唯一、CHECK 等约束随建表执行；外键和触发器在数据完成后执行。
 * <p>
 * DDL 转换基准：GBase 仅 mysql sqlmode 按 MySQL 处理，oracle sqlmode 忽略、按数据库类型转换。
 */
public final class TableDdlConverter {

    private static final Logger LOG = LogManager.getLogger(TableDdlConverter.class);

    private TableDdlConverter() {
    }

    /** 建表脚本 + 数据完成后执行的外键/触发器 + 目标表名 + 是否原生回放。 */
    public record ConvertedDdl(String script, List<String> deferredStatements,
                               String targetTableName, boolean nativeReplay) {
        public ConvertedDdl(String script, List<String> deferredStatements, String targetTableName) {
            this(script, deferredStatements, targetTableName, false);
        }
    }

    /**
     * @param nativeReplay 调用方按 {@code MigrationConnectInfo.canReplayNativeTableDdl} 判定的
     *                     原生 DDL 可回放标志
     */
    public static ConvertedDdl convert(Connection sourceConn, DatabasePlatform sourcePlatform,
                                       String sourceDbName, String sourceMappingType,
                                       String targetType, String sourceEffectiveType,
                                       boolean nativeReplay,
                                       String srcTable, String dstTable,
                                       boolean oracleQuoteIdentifiers) throws Exception {
        return convert(sourceConn, sourcePlatform, sourceDbName, sourceMappingType,
                targetType, sourceEffectiveType, nativeReplay, srcTable, dstTable,
                oracleQuoteIdentifiers, targetType);
    }

    public static ConvertedDdl convert(Connection sourceConn, DatabasePlatform sourcePlatform,
                                       String sourceDbName, String sourceMappingType,
                                       String targetType, String sourceEffectiveType,
                                       boolean nativeReplay,
                                       String srcTable, String dstTable,
                                       boolean oracleQuoteIdentifiers,
                                       String targetProductDbType) throws Exception {
        return convert(sourceConn, sourcePlatform, sourceDbName, sourceMappingType,
                targetType, sourceEffectiveType, nativeReplay, srcTable, dstTable,
                oracleQuoteIdentifiers, targetProductDbType, null);
    }

    public static ConvertedDdl convert(Connection sourceConn, DatabasePlatform sourcePlatform,
                                       String sourceDbName, String sourceMappingType,
                                       String targetType, String sourceEffectiveType,
                                       boolean nativeReplay,
                                       String srcTable, String dstTable,
                                       boolean oracleQuoteIdentifiers,
                                       String targetProductDbType,
                                       String targetSqlMode) throws Exception {
        List<String> triggerStatements = fetchTableTriggerDdl(
                sourceConn, sourcePlatform, sourceDbName, srcTable);
        List<ForeignKey> sourceForeignKeys;
        try {
            sourceForeignKeys = sourcePlatform.metadata().getTableForeignKeys(sourceConn, srcTable);
        } catch (Exception e) {
            LOG.error("Exception caught and handled by fallback (no rethrow)", e);
            LOG.debug("获取外键约束失败: {}", e.getMessage(), e);
            sourceForeignKeys = List.of();
        }
        if (nativeReplay && sourceMappingType != null && targetType != null) {
            String baseDdl = sourcePlatform.ddl().printTableForMigration(sourceConn, srcTable);
            if (ObjectDdlService.isUnsupportedDdl(baseDdl)) {
                throw new ObjectDdlService.DdlUnsupportedException(
                        ObjectDdlService.ObjectKind.TABLE, srcTable);
            }
            if (!ForeignKeyDdlSplitter.supportsSeparatedForeignKeys(targetType)) {
                return new ConvertedDdl(
                        DdlNormalizer.removeConstraintNames(baseDdl),
                        prepareDeferredStatements(triggerStatements), dstTable, true);
            }
            ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(baseDdl);
            List<String> rawDeferred = new ArrayList<>(
                    executableStatements(parts.postDataSql()));
            Set<String> deferredForeignKeyNames = new HashSet<>();
            for (String statement : rawDeferred) {
                String name = DdlTextSupport.extractForeignConstraintName(statement);
                if (!name.isBlank()) {
                    deferredForeignKeyNames.add(DdlTextSupport.normalizeObjectName(name));
                }
            }
            List<String> deferred = new ArrayList<>(rawDeferred.size());
            for (String statement : rawDeferred) {
                deferred.add(DdlNormalizer.removeConstraintNames(statement));
            }
            addDeferredForeignKeys(deferred, sourceForeignKeys, targetType, oracleQuoteIdentifiers,
                    deferredForeignKeyNames, dstTable);
            deferred.addAll(triggerStatements);
            return new ConvertedDdl(
                    DdlNormalizer.removeConstraintNames(parts.preDataSql()),
                    prepareDeferredStatements(deferred), dstTable, true);
        }
        ArrayList<ColumnsInfo> columns = sourcePlatform.metadata().getColumns(sourceConn, srcTable);
        List<String> primaryKeyColumns = sourcePlatform.metadata().getPrimaryKeyColumns(sourceConn, srcTable);
        List<TableConstraint> tableConstraints;
        try {
            tableConstraints = sourcePlatform.metadata().getTableConstraints(sourceConn, srcTable);
        } catch (Exception e) {
            LOG.error("Exception caught and handled by fallback (no rethrow)", e);
            LOG.debug("获取表 UNIQUE/CHECK 约束失败: {}", e.getMessage(), e);
            tableConstraints = List.of();
        }
        String tableComment = null;
        try {
            tableComment = sourcePlatform.metadata().getTableComment(sourceConn, srcTable);
        } catch (Exception e) {
            LOG.error("Exception caught and handled by fallback (no rethrow)", e);
            LOG.debug("获取表注释失败: {}", e.getMessage(), e);
        }
        boolean targetHasSqlMode = CharacterLengthDefaults.hasSqlModeValue(targetSqlMode)
                || "ORACLE".equalsIgnoreCase(targetType)
                || "MYSQL".equalsIgnoreCase(targetType);
        CharacterLengthDefaults.Values charDefaults = CharacterLengthDefaults.forTarget(
                targetProductDbType, targetHasSqlMode);
        java.util.Map<String, String> columnTargetTypeOverrides = TypeMapper.applyCharacterLengthChange(
                sourceMappingType, columns, "N/A",
                charDefaults.charMaxLength(), charDefaults.charOverflowType(),
                charDefaults.charIncludeLength(),
                charDefaults.varcharMaxLength(), charDefaults.varcharOverflowType(),
                charDefaults.varcharIncludeLength());
        List<String> warnings = new ArrayList<>();
        String script = TypeMapper.buildCreateTableScript(
                sourceMappingType, targetType, dstTable, columns, primaryKeyColumns, tableComment,
                warnings, null, "MYSQL".equalsIgnoreCase(targetType),
                oracleQuoteIdentifiers, tableConstraints,
                sourcePlatform.getDbType(), targetProductDbType,
                false, java.util.Set.of(), columnTargetTypeOverrides);
        if (!warnings.isEmpty()) {
            // 类型回退说明作为注释行放在最前，确认执行时会被剔除
            StringBuilder sb = new StringBuilder();
            for (String warning : warnings) {
                sb.append("-- ").append(warning).append('\n');
            }
            script = sb + script;
        }
        List<String> deferred = new ArrayList<>();
        addDeferredForeignKeys(deferred, sourceForeignKeys, targetType, oracleQuoteIdentifiers,
                new HashSet<>(), dstTable);
        deferred.addAll(triggerStatements);
        return new ConvertedDdl(
                script, prepareDeferredStatements(deferred), dstTable, false);
    }

    /** 表上的触发器 DDL（逐条，未做任何转换）。 */
    public static List<String> fetchTableTriggerDdl(Connection conn,
                                                    DatabasePlatform sourcePlatform,
                                                    String databaseName,
                                                    String tableName) {
        List<String> result = new ArrayList<>();
        String tableBare = DdlTextSupport.lastSegment(tableName);
        try {
            for (com.dbboys.model.Trigger trigger
                    : sourcePlatform.metadata().getTableTriggers(conn, databaseName, tableName)) {
                if (trigger == null || trigger.getName() == null || trigger.getName().isBlank()) {
                    continue;
                }
                String triggerTable = trigger.getTableName();
                if (triggerTable == null || triggerTable.isBlank()
                        || !DdlTextSupport.lastSegment(triggerTable).equalsIgnoreCase(tableBare)) {
                    continue;
                }
                String triggerDdl = sourcePlatform.ddl().printTrigger(conn, trigger.getName());
                if (!ObjectDdlService.isUnsupportedDdl(triggerDdl)) {
                    result.add(triggerDdl);
                }
            }
        } catch (Exception e) {
            LOG.error("Exception caught and handled by fallback (no rethrow)", e);
            LOG.debug("获取表触发器失败: {}", e.getMessage(), e);
        }
        return result;
    }

    private static void addDeferredForeignKeys(List<String> deferred,
                                               List<ForeignKey> sourceForeignKeys,
                                               String targetType, boolean oracleQuoteIdentifiers,
                                               Set<String> deferredForeignKeyNames, String dstTable) {
        for (ForeignKey foreignKey : sourceForeignKeys) {
            String name = DdlTextSupport.normalizeObjectName(foreignKey.getName());
            if (foreignKey.getName() == null || foreignKey.getName().isBlank()
                    || deferredForeignKeyNames.contains(name)) {
                continue;
            }
            String foreignKeySql = ForeignKeyDdlBuilder.buildAddForeignKeySql(
                    foreignKey, targetType, oracleQuoteIdentifiers);
            deferred.add(retargetDdlTable(foreignKeySql, foreignKey.getTableName(), dstTable));
            deferredForeignKeyNames.add(name);
        }
    }

    /** 脚本中的可执行语句（切分后去掉注释/空段）。 */
    public static List<String> executableStatements(String script) {
        return SqlScriptRunner.executableStatements(script);
    }

    /** 后置 SQL 统一移除会话 SQLMODE 设置，并保证每个外键/触发器语句以分号结尾。 */
    public static List<String> prepareDeferredStatements(List<String> statements) {
        List<String> result = new ArrayList<>();
        if (statements == null) {
            return result;
        }
        for (String statement : statements) {
            String cleaned = SqlModeDdlSupport.removeSetEnvironmentSqlMode(statement);
            if (cleaned == null || cleaned.isBlank()) {
                continue;
            }
            result.add(terminateDeferredStatement(cleaned.trim()));
        }
        return result;
    }

    private static String terminateDeferredStatement(String statement) {
        if (statement.endsWith(";")) {
            return statement;
        }
        if (statement.endsWith("/")) {
            int slash = statement.lastIndexOf('/');
            String beforeSlash = statement.substring(0, slash).stripTrailing();
            return beforeSlash.endsWith(";")
                    ? statement
                    : beforeSlash + ";\n/";
        }
        return statement + ";";
    }

    /** 把延迟语句（ALTER TABLE … / … ON &lt;table&gt;）中的宿主表名改为目标表名。 */
    public static String retargetDeferredSql(String sql, String oldTable, String newTable) {
        String retargeted = retargetDdlTable(sql, oldTable, newTable);
        java.util.regex.Matcher onMatcher = java.util.regex.Pattern.compile(
                "(?i)\\bON\\s+").matcher(retargeted);
        while (onMatcher.find()) {
            int nameStart = onMatcher.end();
            int nameEnd = DdlTextSupport.scanDdlIdentifierEnd(retargeted, nameStart);
            String actual = DdlTextSupport.unquoteIdentifier(retargeted.substring(nameStart, nameEnd));
            if (actual.equalsIgnoreCase(DdlTextSupport.unquoteIdentifier(oldTable))) {
                return retargeted.substring(0, nameStart) + newTable
                        + retargeted.substring(nameEnd);
            }
        }
        return retargeted;
    }

    /** 把 ALTER TABLE &lt;oldTable&gt; 语句的宿主表名改为 newTable（去引号后大小写不敏感比较）。 */
    public static String retargetDdlTable(String sql, String oldTable, String newTable) {
        if (sql == null || oldTable == null || newTable == null || oldTable.equals(newTable)) {
            return sql;
        }
        String prefix = "ALTER TABLE ";
        if (!sql.regionMatches(true, 0, prefix, 0, prefix.length())) {
            return sql;
        }
        int nameStart = prefix.length();
        int nameEnd = DdlTextSupport.scanDdlIdentifierEnd(sql, nameStart);
        String actual = DdlTextSupport.unquoteIdentifier(sql.substring(nameStart, nameEnd));
        if (!actual.equalsIgnoreCase(DdlTextSupport.unquoteIdentifier(oldTable))) {
            return sql;
        }
        return sql.substring(0, nameStart) + newTable + sql.substring(nameEnd);
    }
}
