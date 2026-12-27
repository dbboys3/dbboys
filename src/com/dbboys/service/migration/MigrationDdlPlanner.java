package com.dbboys.service.migration;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.ForeignKeyDdlSplitter;
import com.dbboys.core.PlatformCapability;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.ForeignKey;
import com.dbboys.model.Index;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.Sql;
import com.dbboys.model.TableConstraint;
import com.dbboys.service.GeneratedColumnPolicy;
import com.dbboys.service.ddl.DdlNormalizer;
import com.dbboys.service.ddl.DdlTextSupport;
import com.dbboys.service.ddl.ForeignKeyDdlBuilder;
import com.dbboys.service.ddl.ObjectDdlService;
import com.dbboys.service.migration.type.CharacterLengthDefaults;
import com.dbboys.service.migration.type.TargetSemantics;
import com.dbboys.service.migration.type.TypeMapper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.dbboys.model.Connect;
import com.dbboys.service.migration.TableMigrationService.WorkerSession;
import static com.dbboys.service.migration.TableMigrationService.*;

/**
 * 迁移 DDL 构建与转换规划：按源/目标方言、SQLMODE、用户类型映射和字符长度规则
 * 生成建表、索引、外键、序列及后置对象的 SQL 脚本与覆盖 DROP 语句。纯 DDL 逻辑，
 * 不执行脚本、不持有工作线程状态，与迁移读写管道解耦。
 */
final class MigrationDdlPlanner {
    private static final Logger logger = LogManager.getLogger(MigrationDdlPlanner.class);

    private MigrationDdlPlanner() {
    }
    static String buildDdlScript(MigrationContext ctx, WorkerSession ws, MigrationObjectRef object) throws Exception {
        String objectName = object.name();
        boolean isTable = object.kind() == MigrationObjectRef.Kind.TABLE;
        String connectionSourceMappingType = isTable ? sourceMappingType(ctx) : null;
        String tableSourceMappingType = isTable
                ? resolveTableSourceMappingType(ctx, ws, object)
                : null;
        String sourceDbType = ctx.request.source() == null ? null : ctx.request.source().getDbtype();
        boolean useDefaultTableMapping = isTable && shouldUseDefaultTableMapping(
                sourceDbType, tableSourceMappingType, connectionSourceMappingType);
        String sourceMappingType = isTable ? tableSourceMappingType : null;
        // 表 SQLMODE 与源连接 SQLMODE 不一致时走表模式的默认映射，忽略用户映射表、保留源类型与字符长度配置。
        Map<String, String> globalTypes = isTable && !useDefaultTableMapping
                ? ctx.request.mappings()
                : Map.of();
        Set<String> excludedSourceTypes = useDefaultTableMapping
                ? Set.of() : ctx.request.excludedMappingTypes();
        boolean applyGlobal = !globalTypes.isEmpty();
        boolean charOverflowConfigured = ctx.request.characterOverflowType() != null
                && !"N/A".equalsIgnoreCase(ctx.request.characterOverflowType().trim());
        boolean varcharOverflowConfigured = ctx.request.varcharOverflowType() != null
                && !"N/A".equalsIgnoreCase(ctx.request.varcharOverflowType().trim());
        boolean applyCharacterLengthChange = isTable && !useDefaultTableMapping
                && ((ctx.request.characterLengthChange() != null
                && !"N/A".equalsIgnoreCase(ctx.request.characterLengthChange().trim()))
                || charOverflowConfigured || varcharOverflowConfigured);
        boolean preserveSourceTypes = isTable && !useDefaultTableMapping
                && ctx.request.skipTypeMapping();
        // GBase 8s 表自身 SQLMODE 有效时忽略连接 SQLMODE：源有效类型直接取表映射类型
        String sourceModeId = isTable ? resolveSourceModeId(ctx, ws, object)
                : resolveSourceModeId(ctx, ws, null);
        boolean sameModeForNative = MigrationConnectInfo.isSameCompatibilityMode(
                sourceModeId, targetSemantics(ctx).modeId());
        boolean useNativeTableDdl = isTable && !applyGlobal && !applyCharacterLengthChange
                && sameModeForNative
                && MigrationConnectInfo.canReplayNativeTableDdl(
                        ctx.request.source(), ctx.request.target(), targetSemantics(ctx).mappingType(),
                        sourceMappingType);
        if (object.kind() != MigrationObjectRef.Kind.TABLE || useNativeTableDdl) {
            // 无自定义映射且源库类型等于目标 SQLMODE/库类型时回放原生建表 DDL；否则走 TypeMapper 转换
            DdlRepository ddl = ctx.resolver.ddl(ws.sourceSessionConnect);
            // 原生 DDL 按 kind 分派：同族全保真；视图/同义词跨族转换；
            // 序列走独立方言转换，其余跨族对象原样回放。
            ObjectDdlService.ObjectKind plainKind = ObjectDdlService.plainKindOf(object.kind());
            String script;
            if (plainKind != null) {
                script = ObjectDdlService.printDdl(ws.sourceConn, ddl, plainKind, objectName);
                logDdlFile(object, "SOURCE DDL", script);
                if (!sameModeForNative || !MigrationConnectInfo.canReplayNativeObjectDdl(
                        ctx.request.source(), ctx.request.target(), targetTypeForDdl(ctx),
                        ctx.sourceEffectiveType)) {
                    if (object.kind() == MigrationObjectRef.Kind.VIEW) {
                        script = ViewSynonymDdlConverter.convertView(
                                script, objectName, ctx.sourceEffectiveType,
                                targetTypeForDdl(ctx), ctx.request.targetSchema(),
                                oracleTargetUsesQuotes(ctx),
                                ctx.request.source() == null ? null
                                        : ctx.request.source().getDbtype(),
                                ctx.request.target() == null ? null
                                        : ctx.request.target().getDbtype());
                    } else if (object.kind() == MigrationObjectRef.Kind.SYNONYM) {
                        String targetDbType = ctx.request.target() == null
                                || ctx.request.target().getDbtype() == null
                                || ctx.request.target().getDbtype().isBlank()
                                ? targetTypeForDdl(ctx) : ctx.request.target().getDbtype();
                        script = ViewSynonymDdlConverter.convertSynonym(
                                script, objectName, ctx.sourceEffectiveType,
                                targetDbType, targetTypeForDdl(ctx),
                                ctx.request.targetSchema(),
                                oracleTargetUsesQuotes(ctx));
                    }
                }
            } else {
                script = switch (object.kind()) {
                    case TABLE -> {
                        String sourceDdl = ddl.printTableForMigration(ws.sourceConn, objectName);
                        logDdlFile(object, "SOURCE DDL", sourceDdl);
                        yield separateNativeForeignKeys(ctx, object, sourceDdl);
                    }
                    case SEQUENCE -> buildSequenceDdl(ctx, ws, ddl, objectName);
                    case INDEX -> buildIndexDdl(ctx, ws, object);
                    case FOREIGN_KEY -> buildForeignKeyDdl(ctx, ws, object);
                    default -> throw new SQLException("wildcard object has no DDL");
                };
            }
            return normalizeDdlForTarget(ctx, script);
        }
        DdlRepository sourceDdlRepository = ctx.resolver.ddl(ws.sourceSessionConnect);
        logDdlFile(object, "SOURCE DDL",
                sourceDdlRepository.printTableForMigration(ws.sourceConn, objectName));
        // 字段类型映射同时使用源/目标产品及各自有效 SQLMODE
        String sourceObjectArg = sourceScopedTableName(ctx, object.schema(), object.catalog(), objectName);
        ArrayList<ColumnsInfo> columns = ctx.sourceMeta.getColumns(ws.sourceConn, sourceObjectArg);
        if (columns == null || columns.isEmpty()) {
            String connInfo = "?";
            try {
                connInfo = "url=" + ws.sourceConn.getMetaData().getURL() + ", connCat=" + ws.sourceConn.getCatalog()
                        + ", connSchema=" + ws.sourceConn.getSchema() + ", refCat=" + object.catalog()
                        + ", refSchema=" + object.schema();
            } catch (Exception e) {
                connInfo += ", metaErr=" + e.getMessage();
            }
            throw new SQLException("source getColumns returned empty for table " + objectName + " (" + connInfo + ")");
        }
        List<TableConstraint> tableConstraints;
        try {
            tableConstraints = ctx.sourceMeta.getTableConstraints(ws.sourceConn, sourceObjectArg);
        } catch (Exception e) {
            logger.debug("Read table constraints failed for {}", objectName, e);
            tableConstraints = List.of();
        }
        Map<String, String> columnTargetTypeOverrides;
        if (!useDefaultTableMapping) {
            columnTargetTypeOverrides = TypeMapper.applyCharacterLengthChange(
                    sourceMappingType, columns, ctx.request.characterLengthChange(),
                    ctx.request.characterMaxLength(), ctx.request.characterOverflowType(),
                    ctx.request.characterOverflowIncludeLength(),
                    ctx.request.varcharMaxLength(), ctx.request.varcharOverflowType(),
                    ctx.request.varcharOverflowIncludeLength());
        } else {
            Connect targetConnect = ctx.request.target();
            String targetSqlMode = targetConnect == null ? null : targetConnect.getSqlmode();
            boolean targetHasSqlMode = CharacterLengthDefaults.hasSqlModeValue(targetSqlMode)
                    || targetSemantics(ctx).isMappingType("ORACLE")
                    || targetSemantics(ctx).isMappingType("MYSQL");
            CharacterLengthDefaults.Values charDefaults = CharacterLengthDefaults.forTarget(
                    targetConnect == null ? null : targetConnect.getDbtype(), targetHasSqlMode);
            columnTargetTypeOverrides = TypeMapper.applyCharacterLengthChange(
                    sourceMappingType, columns, "N/A",
                    charDefaults.charMaxLength(), charDefaults.charOverflowType(),
                    charDefaults.charIncludeLength(),
                    charDefaults.varcharMaxLength(), charDefaults.varcharOverflowType(),
                    charDefaults.varcharIncludeLength());
        }
        List<String> primaryKeyColumns = ctx.sourceMeta.getPrimaryKeyColumns(ws.sourceConn, sourceObjectArg);
        String tableComment = null;
        try {
            tableComment = ctx.sourceMeta.getTableComment(ws.sourceConn, sourceObjectArg);
        } catch (Exception e) {
            logger.debug("getTableComment failed for {}", objectName, e);
        }
        List<String> warnings = new ArrayList<>();
        // 主键、唯一、CHECK 等随建表执行；外键由独立迁移对象或原生 DDL 拆分器在数据后执行。
        if (!ForeignKeyDdlSplitter.supportsSeparatedForeignKeys(targetTypeForDdl(ctx))) {
            tableConstraints = new ArrayList<>(tableConstraints);
            try {
                for (ForeignKey fk : tableForeignKeys(ctx, ws.sourceConn, object.catalog(), object.schema(), objectName)) {
                    if (fk == null) continue;
                    tableConstraints.add(new TableConstraint(fk.getName(), List.of(),
                            ForeignKeyDdlBuilder.buildInlineForeignKeySql(
                                    fk, targetTypeForDdl(ctx))));
                }
            } catch (Exception e) {
                logger.debug("inline foreign keys for SQLite target skipped on {}", objectName, e);
            }
        }
        String script = TypeMapper.buildCreateTableScript(
                sourceMappingType,
                targetSemantics(ctx),
                ctx.request.source() == null ? null : ctx.request.source().getDbtype(),
                objectName, columns, primaryKeyColumns, tableComment, warnings,
                globalTypes, "MYSQL".equalsIgnoreCase(targetTypeForDdl(ctx)),
                oracleTargetUsesQuotes(ctx), tableConstraints,
                preserveSourceTypes, excludedSourceTypes,
                columnTargetTypeOverrides);
        for (String warning : warnings) {
            TableMigrationService.log(ctx.listener, String.format(
                    I18n.t("migration.log.type_fallback", "%s type fallback: %s"), object.displayName(), warning));
        }
        return normalizeDdlForTarget(ctx, script);
    }

    /** 跨库序列按目标 SQLMODE/方言重建；源库类型与目标有效类型一致时保持原生 DDL。 */
    static String buildSequenceDdl(MigrationContext ctx, WorkerSession ws,
                                    DdlRepository ddl, String objectName) throws Exception {
        String sourceDdl = SqlModeDdlSupport.removeSetEnvironmentSqlMode(
                ddl.printSequence(ws.sourceConn, objectName));
        logDdlFile(new MigrationObjectRef(
                null, null, MigrationObjectRef.Kind.SEQUENCE, objectName), "SOURCE DDL", sourceDdl);
        String targetSemanticType = targetTypeForDdl(ctx);
        if (MigrationConnectInfo.isSameCompatibilityMode(
                resolveSourceModeId(ctx, ws, null), targetSemantics(ctx).modeId())
                && MigrationConnectInfo.canReplayNativeObjectDdl(
                        ctx.request.source(), ctx.request.target(), targetSemanticType,
                        ctx.sourceEffectiveType)) {
            return sourceDdl;
        }
        if (MigrationConnectInfo.isOracleCompatibilityMode(
                ctx.request.target(), targetSemanticType)) {
            boolean gbase8c = targetSemantics(ctx).isPhysicalProduct("GBASE 8C");
            return SequenceDdlConverter.convertForOracleCompatibility(
                    sourceDdl, objectName, ctx.request.targetSchema(), gbase8c);
        }
        String targetDbType = ctx.request.target() == null
                || ctx.request.target().getDbtype() == null
                || ctx.request.target().getDbtype().isBlank()
                ? targetSemanticType : ctx.request.target().getDbtype();
        return SequenceDdlConverter.convert(
                sourceDdl, objectName, targetDbType, ctx.request.targetSchema(),
                oracleTargetUsesQuotes(ctx));
    }

    /**
     * 同构原生表 DDL 保留 PK/UNIQUE/CHECK；只把外键拆到数据装载后。
     */
    static String separateNativeForeignKeys(MigrationContext ctx,
                                             MigrationObjectRef object,
                                             String tableDdl) {
        String targetType = targetTypeForDdl(ctx);
        if (!ForeignKeyDdlSplitter.supportsSeparatedForeignKeys(targetType)) {
            return DdlNormalizer.removeConstraintNames(tableDdl);
        }
        ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(tableDdl);
        for (SqlParserUtil.Segment segment : SqlParserUtil.split(parts.postDataSql())) {
            String statement = segment.getText().trim();
            if (!SqlParserUtil.isExecutableStatement(statement)) {
                continue;
            }
            String targetStatement = DdlNormalizer.removeConstraintNames(statement);
            ctx.deferredConstraints.add(new DeferredTableDdl(
                    object, rewriteMigrationSchemaQualifiers(ctx, object, targetStatement)));
            String foreignKeyName = DdlTextSupport.extractForeignConstraintName(statement);
            if (!foreignKeyName.isBlank()) {
                ctx.deferredForeignKeyNames.add(DdlTextSupport.normalizeObjectName(foreignKeyName));
            }
        }
        return DdlNormalizer.removeConstraintNames(parts.preDataSql());
    }

    /**
     * 覆盖重建时的 DROP 语句。触发器走 {@link DatabasePlatform#dropTriggerSql}
     * （PostgreSQL 需要 ON &lt;table&gt;）、索引走 {@link DatabasePlatform#dropIndexSql}
     * （MySQL 需要 ON &lt;table&gt;）、外键走 ALTER TABLE ... DROP CONSTRAINT（MySQL 系 DROP FOREIGN KEY）
     * ——宿主表来自源端对象引用；统一去掉 IF EXISTS，DROP 失败由调用方忽略。
     */
    static String buildDropSql(MigrationContext ctx, MigrationObjectRef object) {
        if (object.kind() == MigrationObjectRef.Kind.TRIGGER) {
            String tableName = object.parent();
            if (tableName == null || tableName.isBlank()) {
                return null;
            }
            return DdlTextSupport.withoutDropIfExists(ctx.targetPlatform.dropTriggerSql(
                    ctx.request.target(),
                    targetDefaultName(ctx, object.name()),
                    qualifyTargetTableReference(ctx, targetDefaultName(ctx, tableName))));
        }
        if (object.kind() == MigrationObjectRef.Kind.INDEX) {
            String tableName = object.parent();
            if (tableName == null || tableName.isBlank()) {
                return null;
            }
            return DdlTextSupport.withoutDropIfExists(ctx.targetPlatform.dropIndexSql(
                    ctx.request.target(),
                    targetDefaultName(ctx, object.name()),
                    qualifyTargetTableReference(ctx, targetDefaultName(ctx, tableName))));
        }
        if (object.kind() == MigrationObjectRef.Kind.FOREIGN_KEY) {
            String tableName = object.parent();
            if (tableName == null || tableName.isBlank()) {
                return null;
            }
            // MySQL 系外键删除用 DROP FOREIGN KEY，其余按标准 DROP CONSTRAINT（跨族尽力而为）
            boolean mysqlFamily = ddlFamilyOf(ctx.resolver, ctx.request.target()) == DdlFamily.MYSQL;
            return DdlTextSupport.withoutDropIfExists("ALTER TABLE "
                    + qualifyTargetTableReference(ctx, targetDefaultName(ctx, tableName))
                    + (mysqlFamily ? " DROP FOREIGN KEY " : " DROP CONSTRAINT ") + object.name());
        }
        return DdlTextSupport.withoutDropIfExists(
                ctx.targetPlatform.dropObjectSql(
                        ctx.request.target(), dropObjectType(object.kind()),
                        qualifyTargetTableReference(ctx, targetDefaultName(ctx, object.name()))));
    }

    /** SQLServer 等无会话 schema 切换的三层库源端：元数据/查询用 schema.table 限定源表。 */
    static String sourceScopedTableName(MigrationContext ctx, String schema, String catalog, String tableName) {
        String s = blankToNull(schema);
        if (s == null || tableName == null || tableName.isBlank()
                || ctx == null || ctx.request == null || ctx.request.source() == null) {
            return tableName;
        }
        DatabasePlatformResolver resolver = ctx.resolver != null
                ? ctx.resolver : com.dbboys.core.PlatformResolvers.get();
        DatabasePlatform sourcePlatform = resolver.requirePlatform(ctx.request.source());
        if (sourcePlatform.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA
                && !sourcePlatform.connection().supportsSessionInit()) {
            return s + "." + tableName;
        }
        return tableName;
    }

    /** SQLServer 等无会话 schema 切换的三层库目标：表引用必须显式带目标模式。 */
    static boolean needsExplicitTargetSchemaQualification(MigrationContext ctx) {
        return ctx != null && ctx.request != null && ctx.targetPlatform != null
                && ctx.targetPlatform.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA
                && !ctx.targetPlatform.connection().supportsSessionInit()
                && blankToNull(ctx.request.targetSchema()) != null;
    }

    static String qualifyTargetTableReference(MigrationContext ctx, String tableName) {
        if (!needsExplicitTargetSchemaQualification(ctx) || tableName == null || tableName.isBlank()) {
            return tableName;
        }
        String clean = tableName.trim();
        if (clean.indexOf('.') >= 0) {
            return clean;
        }
        return targetDefaultName(ctx, ctx.request.targetSchema()) + "." + clean;
    }

    /** Existing target objects use the target product's default case and quote style. */
    static String targetDefaultName(MigrationContext ctx, String name) {
        if (ctx.request.target() == null || name == null || name.isBlank()) {
            return name;
        }
        return SqlIdentifierUtil.defaultTargetIdentifier(
                name, ctx.request.target().getDbtype(), targetTypeForDdl(ctx));
    }

    /**
     * 迁移 DDL 的模式限定处理：
     * 可在会话中切换 schema 的目标库直接去掉源库/源模式；
     * SQL Server 无会话级 schema 切换，把源模式替换为迁移选中的目标模式。
     */
    static String rewriteMigrationSchemaQualifiers(MigrationContext ctx,
                                                    MigrationObjectRef object,
                                                    String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        String sourceSchema = blankToNull(object.schema());
        if (sourceSchema == null) {
            try {
                DatabasePlatform sourcePlatform = ctx.resolver.requirePlatform(ctx.request.source());
                if (sourcePlatform.catalogModel() == DatabasePlatform.CatalogModel.SCHEMA) {
                    sourceSchema = blankToNull(object.catalog());
                }
            } catch (Exception ignored) {
                logger.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        }
        if (sourceSchema == null) {
            sourceSchema = DdlTextSupport.firstQualifier(object.name());
        }
        if (sourceSchema == null) {
            sourceSchema = DdlTextSupport.firstQualifier(object.parent());
        }

        String targetSchema = blankToNull(ctx.request.targetSchema());
        String targetDatabase = blankToNull(ctx.request.targetDatabase());
        boolean replaceTargetSchema = ctx.targetPlatform != null
                && ctx.targetPlatform.has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA)
                && targetSchema != null;
        String sourceSchemaCandidate = sourceSchema;

        String result = ddl;
        if (!replaceTargetSchema) {
            java.util.LinkedHashSet<String> owners = new java.util.LinkedHashSet<>();
            DdlTextSupport.addQualifier(owners, object.catalog());
            DdlTextSupport.addQualifier(owners, object.schema());
            DdlTextSupport.addQualifier(owners, DdlTextSupport.firstQualifier(object.name()));
            DdlTextSupport.addQualifier(owners, DdlTextSupport.firstQualifier(object.parent()));
            if (ctx.request.source() != null) {
                DdlTextSupport.addQualifier(owners, ctx.request.source().getUsername());
            }
            result = SqlModeDdlSupport.removeOwnerQualifiers(result, owners);
        }

        java.util.LinkedHashSet<String> strip = new java.util.LinkedHashSet<>();
        DdlTextSupport.addQualifier(strip, object.catalog());
        DdlTextSupport.addQualifier(strip, DdlTextSupport.firstQualifier(object.name()));
        DdlTextSupport.addQualifier(strip, DdlTextSupport.firstQualifier(object.parent()));
        DdlTextSupport.addQualifier(strip, targetDatabase);
        if (!replaceTargetSchema) {
            DdlTextSupport.addQualifier(strip, sourceSchema);
            DdlTextSupport.addQualifier(strip, targetSchema);
        } else {
            strip.removeIf(value -> value != null
                    && sourceSchemaCandidate != null
                    && value.equalsIgnoreCase(sourceSchemaCandidate));
        }

        for (String qualifier : strip.stream()
                .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                .toList()) {
            result = DdlTextSupport.rewriteQualifier(result, qualifier, null);
        }
        if (replaceTargetSchema && sourceSchemaCandidate != null
                && !sourceSchemaCandidate.equalsIgnoreCase(targetSchema)) {
            result = DdlTextSupport.rewriteQualifier(result, sourceSchemaCandidate, targetSchema);
        }
        if (needsExplicitTargetSchemaQualification(ctx)) {
            result = qualifyBareDdlTableIdentifiers(ctx, result);
        }
        return result;
    }

    private static final String DDL_SIMPLE_IDENT = "(?:\\[[^\\]]*\\]|\"(?:\"\"|[^\"])*\"|`[^`]*`|[^\\s(;,.]+)";
    private static final String DDL_QUALIFIED_IDENT =
            DDL_SIMPLE_IDENT + "(?:\\s*\\.\\s*" + DDL_SIMPLE_IDENT + ")?";
    private static final Pattern DDL_CREATE_TABLE_NAME = Pattern.compile(
            "(?is)(\\bCREATE\\s+(?:OR\\s+REPLACE\\s+)?TABLE\\s+)(" + DDL_QUALIFIED_IDENT + ")");
    private static final Pattern DDL_INDEX_ON_TABLE = Pattern.compile(
            "(?is)(\\bCREATE\\s+(?:UNIQUE\\s+)?(?:CLUSTERED\\s+|NONCLUSTERED\\s+)?INDEX\\s+"
                    + DDL_SIMPLE_IDENT + "\\s+ON\\s+)(" + DDL_QUALIFIED_IDENT + ")");
    private static final Pattern DDL_ALTER_TABLE_NAME = Pattern.compile(
            "(?is)(\\bALTER\\s+TABLE\\s+)(" + DDL_QUALIFIED_IDENT + ")");
    private static final Pattern DDL_REFERENCES_NAME = Pattern.compile(
            "(?is)(\\bREFERENCES\\s+)(" + DDL_QUALIFIED_IDENT + ")");

    /** 对不含 schema 限定的 CREATE TABLE / INDEX ON / ALTER TABLE / REFERENCES 表名补目标模式。 */
    static String qualifyBareDdlTableIdentifiers(MigrationContext ctx, String ddl) {
        if (ddl == null || ddl.isBlank()) return ddl;
        String result = ddl;
        result = prependSchemaToBareMatches(result, DDL_CREATE_TABLE_NAME, ctx);
        result = prependSchemaToBareMatches(result, DDL_INDEX_ON_TABLE, ctx);
        result = prependSchemaToBareMatches(result, DDL_ALTER_TABLE_NAME, ctx);
        result = prependSchemaToBareMatches(result, DDL_REFERENCES_NAME, ctx);
        return result;
    }

    private static String prependSchemaToBareMatches(String input, Pattern pattern,
                                                     MigrationContext ctx) {
        Matcher m = pattern.matcher(input);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String tablePart = m.group(2);
            String replacement = tablePart.indexOf('.') >= 0 ? m.group()
                    : m.group(1) + targetDefaultName(ctx, ctx.request.targetSchema()) + "." + tablePart;
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** kind → {@link DatabasePlatform#dropObjectSql} 的 objectType 字面值（与树删除菜单一致）。 */
    static String dropObjectType(MigrationObjectRef.Kind kind) {
        return switch (kind) {
            case TABLE -> "table";
            case VIEW -> "view";
            case SEQUENCE -> "sequence";
            case SYNONYM -> "synonym";
            case TRIGGER -> "trigger";
            case FUNCTION -> "function";
            case PROCEDURE -> "procedure";
            case PACKAGE -> "package";
            case TYPE -> "type";
            case QUEUE -> "queue";
            case JOB -> "job";
            case INDEX, FOREIGN_KEY ->
                    throw new IllegalArgumentException("index/foreign key drop needs host table");
            case ALL -> throw new IllegalArgumentException("wildcard object has no drop type");
        };
    }

    /** 外键 DDL：按 ref.parent（宿主表）从源端 JDBC 元数据取定义，生成标准 ALTER TABLE ADD CONSTRAINT。 */

    static String buildForeignKeyDdl(MigrationContext ctx, WorkerSession ws, MigrationObjectRef object) throws Exception {
        String hostTable = object.parent();
        if (hostTable == null || hostTable.isBlank()) {
            throw new SQLException("foreign key " + object.name() + " has no host table (parent)");
        }
        List<ForeignKey> found = tableForeignKeys(ctx, ws.sourceConn, object.catalog(), object.schema(), hostTable);

        for (ForeignKey fk : found) {
            if (fk != null && fk.getName() != null && fk.getName().equalsIgnoreCase(object.name())) {
                return ForeignKeyDdlBuilder.buildAddForeignKeySql(
                        fk, targetTypeForDdl(ctx), oracleTargetUsesQuotes(ctx), fkDialectTagForTarget(ctx));
            }
        }
        try {
            String scope = object.schema() != null && !object.schema().isBlank()
                    ? object.schema() : object.catalog();
            for (ForeignKey fk : ctx.sourceMeta.getForeignKeys(ws.sourceConn, scope)) {
                if (fk != null && fk.getName() != null && object.name().equalsIgnoreCase(fk.getName())
                        && fk.getTableName() != null && fk.getTableName().equalsIgnoreCase(hostTable)) {
                    return ForeignKeyDdlBuilder.buildAddForeignKeySql(
                            fk, targetTypeForDdl(ctx), oracleTargetUsesQuotes(ctx), fkDialectTagForTarget(ctx));
                }
            }
        } catch (Exception e) {
            logger.debug("bulk foreign key fallback failed for {}: {}", object.name(), e.getMessage());
        }
        throw new SQLException("foreign key " + object.name() + " not found on table " + hostTable);
    }

    /** 按目标 sqlmode/dbtype 生成 CREATE INDEX；源端索引元数据读取失败时回退原生 printIndex。 */
    static String buildIndexDdl(MigrationContext ctx, WorkerSession ws, MigrationObjectRef object) throws Exception {
        String dbName = object.schema() != null && !object.schema().isBlank()
                ? object.schema() : object.catalog();
        String targetType = targetTypeForDdl(ctx);
        String fallbackTableName = object.parent() == null || object.parent().isBlank()
                ? null : ctx.request.targetTableName(object.parent());
        try {
            Index index = ctx.sourceMeta.getIndexForMigration(ws.sourceConn, dbName, object.name());
            if (index != null && index.getName() != null) {
                String tableName = index.getTableName() != null && !index.getTableName().isBlank()
                        ? index.getTableName() : object.parent();
                String columns = index.getCols() != null && !index.getCols().isBlank()
                        ? index.getCols() : index.getIndexCols();
                String targetTable = tableName == null ? null : ctx.request.targetTableName(tableName);
                String indexName = index.getName();
                IndexDdlPlanner.TableIndexMeta meta = tableName == null ? IndexDdlPlanner.TableIndexMeta.empty()
                        : tableIndexMeta(ctx, ws, tableName, object.schema());
                return IndexDdlPlanner.buildIndexStatement(
                        index, indexName, tableName, targetTable, columns, targetType,
                        oracleTargetUsesQuotes(ctx), sourceMappingType(ctx),
                        ctx.request.source() == null ? null : ctx.request.source().getDbtype(),
                        ctx.request.target() == null ? targetType : ctx.request.target().getDbtype(),
                        meta, ctx.migratedIndexColumnSets);
            }
        } catch (Exception e) {
            logger.warn("build index ddl failed for {}, fallback to native printIndex", object.name(), e);
            TableMigrationService.log(ctx.listener, "索引 " + object.displayName()
                    + " 映射建索引失败，回退原生索引 DDL：" + e.getMessage());
        }
        String sourceDdl = ctx.resolver.ddl(ws.sourceSessionConnect)
                .printIndex(ws.sourceConn, object.name());
        sourceDdl = SqlModeDdlSupport.removeSetEnvironmentSqlMode(sourceDdl);
        return IndexDdlConverter.convertDdl(
                sourceDdl, object.name(), fallbackTableName, targetType);
    }

    /** 表级索引规划元数据缓存：每张表只查一次列/主键/约束，供全部索引共用。 */

    static TargetSemantics targetSemantics(MigrationContext ctx) {
        if (ctx.targetSemantics != null) return ctx.targetSemantics;
        if (ctx.dialect != null && ctx.dialect.targetSemantics != null) return ctx.dialect.targetSemantics;
        return TargetSemantics.from(ctx.request.target(), ctx.targetMappingType);
    }

    static String normalizeDdlForTarget(MigrationContext ctx, String ddl) {
        return DdlNormalizer.normalizeForTarget(ddl,
                ctx.request.source() == null ? null : ctx.request.source().getDbtype(),
                ctx.request.target() == null ? null : ctx.request.target().getDbtype(),
                ctx.dialect.oracleCompatibilityTarget);
    }

    /**
     * GBase 8s 表自身的 SQLMODE 对应的类型映射源类型（Oracle→ORACLE、MySQL→MYSQL、GBase→GBASE 8S）。
     * 查询失败或未识别时回退连接级映射类型，并按表缓存供并发读线程复用。
     */
    static String resolveTableSourceMappingType(MigrationContext ctx, WorkerSession ws,
                                                 MigrationObjectRef object) {
        String fallback = sourceMappingType(ctx);
        String sourceDbType = ctx.request.source() == null ? null : ctx.request.source().getDbtype();
        if (sourceDbType == null) {
            return fallback;
        }
        if (!"GBASE 8S".equalsIgnoreCase(sourceDbType.trim())) {
            // 库级兼容模式平台（GBase 8C/openGauss）按源表所属库直读 datcompatibility 对应的模式类型
            try {
                if (ws != null && ws.sourceConn != null
                        && ctx.resolver.sqlexe(ctx.request.source()) instanceof com.dbboys.core.SqlModeCapability cap
                        && cap.isDatabaseLevelSqlMode()) {
                    String srcDb = resolveSourceDatabaseName(ws, object);
                    if (srcDb != null) {
                        String cacheKey = "db:" + srcDb;
                        String cached = ctx.tableSourceMappingTypes.get(cacheKey);
                        if (cached != null) return cached;
                        String dbMode = cap.sqlModeOfDatabase(ws.sourceConn, srcDb.trim());
                        String resolved = dbMode != null
                                ? MigrationConnectInfo.resolveDbTypeFromSqlMode(dbMode, sourceDbType) : fallback;
                        String prev = ctx.tableSourceMappingTypes.putIfAbsent(cacheKey, resolved);
                        return prev != null ? prev : resolved;
                    }
                }
            } catch (Exception e) {
                logger.debug("Database-level source sqlmode lookup failed, fallback to connection type: {}", e.getMessage());
            }
            return fallback;
        }
        String cacheKey = TableMigrationService.tableOwnerKey(object, object.name());
        String cached = ctx.tableSourceMappingTypes.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        String resolved = MigrationConnectInfo.resolveTableSourceMappingType(
                ctx.sourceMeta, ws.sourceConn, object.name(), sourceDbType, fallback);
        String previous = ctx.tableSourceMappingTypes.putIfAbsent(cacheKey, resolved);
        if (previous != null) {
            return previous;
        }
        if (shouldUseDefaultTableMapping(sourceDbType, resolved, fallback)) {
            TableMigrationService.logFile("Table " + object.displayName() + " sqlmode mapping type=" + resolved
                    + " differs from source connection mapping type=" + fallback
                    + "; use default table sqlmode mapping without user overrides");
        }
        return resolved;
    }

    /** 源端规范化 modeId：库级平台按源库 datcompatibility，GBase 8S 按表 sqlmode，实例级按源会话实时 sqlmode。 */
    static String resolveSourceModeId(MigrationContext ctx, WorkerSession ws, MigrationObjectRef object) {
        String sourceDbType = ctx.request.source() == null ? null : ctx.request.source().getDbtype();
        String fallback = com.dbboys.service.migration.type.CompatibilityModes
                .inferModeId(sourceMappingType(ctx), sourceDbType);
        try {
            if (sourceDbType != null && !"GBASE 8S".equalsIgnoreCase(sourceDbType.trim())) {
                if (ctx.resolver.sqlexe(ctx.request.source()) instanceof com.dbboys.core.SqlModeCapability cap
                        && cap.isDatabaseLevelSqlMode() && ws != null && ws.sourceConn != null) {
                    String srcDb = resolveSourceDatabaseName(ws, object);
                    if (srcDb != null) {
                        String key = "db:" + srcDb;
                        String cached = ctx.sourceModeIds.get(key);
                        if (cached != null) return cached;
                        String dbMode = cap.sqlModeOfDatabase(ws.sourceConn, srcDb.trim());
                        String modeId = com.dbboys.service.migration.type.CompatibilityModes
                                .fromSqlMode(dbMode, sourceDbType);
                        if (modeId == null) modeId = com.dbboys.service.migration.type.CompatibilityModes
                                .inferModeId(resolveTableSourceMappingType(ctx, ws, object), sourceDbType);
                        String prev = ctx.sourceModeIds.putIfAbsent(key, modeId);
                        return prev != null ? prev : modeId;
                    }
                    return fallback;
                }
                if (ws != null && ws.sourceSessionConnect != null) {
                    String sessionSqlMode = ws.sourceSessionConnect.getSqlmode();
                    String key = "inst:" + String.valueOf(ws.sourceSessionConnect.getCatalog());
                    String cached = ctx.sourceModeIds.get(key);
                    if (cached != null) return cached;
                    String modeId = com.dbboys.service.migration.type.CompatibilityModes
                            .fromSqlMode(sessionSqlMode, sourceDbType);
                    if (modeId == null) modeId = fallback;
                    String prev = ctx.sourceModeIds.putIfAbsent(key, modeId);
                    return prev != null ? prev : modeId;
                }
                return fallback;
            }
            String tableMappingType = resolveTableSourceMappingType(ctx, ws, object);
            return com.dbboys.service.migration.type.CompatibilityModes
                    .inferModeId(tableMappingType, sourceDbType);
        } catch (Exception e) {
            logger.debug("resolveSourceModeId failed, use inferred fallback: {}", e.getMessage());
            return fallback;
        }
    }

    private static String resolveSourceDatabaseName(WorkerSession ws, MigrationObjectRef object) {
        String db = object != null ? object.catalog() : null;
        if (db == null || db.isBlank() || "N/A".equalsIgnoreCase(db.trim())) {
            db = ws.sourceSessionConnect != null ? ws.sourceSessionConnect.getCatalog() : null;
        }
        return db == null || db.isBlank() || "N/A".equalsIgnoreCase(db.trim()) ? null : db;
    }

    static boolean shouldUseDefaultTableMapping(String sourceProductDbType,
                                                String tableMappingType,
                                                String connectionMappingType) {
        return MigrationConnectInfo.shouldUseDefaultTableMapping(
                sourceProductDbType, tableMappingType, connectionMappingType);
    }

    static void logDdlFile(MigrationObjectRef object, String label, String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return;
        }
        logger.info("[{}] {} {}:\n{}",
                Thread.currentThread().getName(),
                label,
                object == null ? "-" : object.displayName(),
                ddl.strip());
    }


    static String targetTypeForDdl(MigrationContext ctx) {
        return ctx.dialect.ddlTargetType;
    }

    static String sourceMappingType(MigrationContext ctx) {
        return ctx.dialect.sourceMappingType;
    }

    private static boolean oracleTargetUsesQuotes(MigrationContext ctx) {
        return ctx.dialect.oracleQuoteIdentifiers;
    }

    static String fkDialectTagForTarget(MigrationContext ctx) {
        return ctx.dialect.fkDialectTag;
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** DDL 方言族：同族之间原生 DDL 可直接在目标端回放。 */
    private enum DdlFamily { ORACLE, POSTGRESQL, INFORMIX, MYSQL, SQLITE, GENERAL_JDBC, UNKNOWN }

    private static DdlFamily ddlFamilyOf(DatabasePlatformResolver resolver, Connect connect) {
        try {
            return ddlFamilyOf(resolver.ddl(connect));
        } catch (Exception e) {
            logger.debug("resolve ddl repository failed", e);
            return DdlFamily.UNKNOWN;
        }
    }

    /**
     * 沿 DdlRepository 实例的类继承链匹配已知族基类/类名。
     * oracle/dameng 继承 OracleFamilyDdlRepository → ORACLE；
     * postgresql 继承 PostgreSqlFamilyDdlRepository → POSTGRESQL；
     * informix/gbase8s 的 DDL 仓库是并列 final 类（无公共基类），按类名归入 INFORMIX；
     * mysql/sqlite/general-jdbc 各自成族。
     */
    private static DdlFamily ddlFamilyOf(DdlRepository ddl) {
        if (ddl == null) {
            return DdlFamily.UNKNOWN;
        }
        for (Class<?> type = ddl.getClass(); type != null; type = type.getSuperclass()) {
            switch (type.getSimpleName()) {
                case "OracleFamilyDdlRepository", "OracleDdlRepository", "DamengDdlRepository" -> {
                    return DdlFamily.ORACLE;
                }
                case "PostgreSqlFamilyDdlRepository", "PostgresqlDdlRepository" -> {
                    return DdlFamily.POSTGRESQL;
                }
                case "InformixDdlRepository", "Gbase8sDdlRepository" -> {
                    return DdlFamily.INFORMIX;
                }
                case "MysqlDdlRepository" -> {
                    return DdlFamily.MYSQL;
                }
                case "SqliteDdlRepository" -> {
                    return DdlFamily.SQLITE;
                }
                case "GeneralJdbcDdlRepository" -> {
                    return DdlFamily.GENERAL_JDBC;
                }
                default -> {
                    // 沿继承链继续向上匹配
                }
            }
        }
        return DdlFamily.UNKNOWN;
    }

}
