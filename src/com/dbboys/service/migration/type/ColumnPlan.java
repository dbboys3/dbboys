package com.dbboys.service.migration.type;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.TableConstraint;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 单表列类型解析器：集中处理保留源类型/排除映射/长度覆盖/用户自定义映射/自增替换/默认映射的优先级，
 * 以及目标端列类型后处理规则，输出建表所需的最终类型文本。
 */
final class ColumnPlan {
    private final String sourceDbType;
    private final TargetSemantics target;
    private final String sourceProductDbType;
    private final boolean preserveSourceTypes;
    private final Set<String> excludedSourceTypes;
    private final Map<String, String> globalTypeOverrides;
    private final Map<String, String> columnTargetTypeOverrides;
    private final AutoIncrementPolicy autoPolicy;
    private final boolean mysql;
    private final boolean oracleFamily;
    private final boolean informixFamily;
    private final boolean damengTarget;
    private final boolean kingbaseTarget;

    ColumnPlan(String sourceDbType, TargetSemantics target, String sourceProductDbType,
               boolean preserveSourceTypes, Set<String> excludedSourceTypes,
               Map<String, String> globalTypeOverrides,
               Map<String, String> columnTargetTypeOverrides,
               AutoIncrementPolicy autoPolicy, boolean mysql, boolean oracleFamily) {
        this.sourceDbType = sourceDbType;
        this.target = target;
        this.sourceProductDbType = sourceProductDbType;
        this.preserveSourceTypes = preserveSourceTypes;
        this.excludedSourceTypes = excludedSourceTypes;
        this.globalTypeOverrides = globalTypeOverrides;
        this.columnTargetTypeOverrides = columnTargetTypeOverrides;
        this.autoPolicy = autoPolicy;
        this.mysql = mysql;
        this.oracleFamily = oracleFamily;
        this.informixFamily = TypeMapper.isInformixFamily(target.mappingType());
        this.damengTarget = target.isProductTarget("DAMENG");
        this.kingbaseTarget = target.isMappingType("ORACLE") && target.isPhysicalProduct("KINGBASE");
    }

    record ResolvedType(String typeSql, boolean autoHandledByType, boolean customTypeSql) {
    }

    ResolvedType resolve(ColumnsInfo column, TypeMapper.GenericType gt, boolean generated,
                         String col, List<String> primaryKeyColumns,
                         List<TableConstraint> effectiveConstraints, List<String> warnings) {
        boolean auto = column.isIsAutoincrement();
        String globalOverride = TypeMapper.globalOverrideFor(globalTypeOverrides, column.getColType());
        boolean unmappedInWhitelist = !preserveSourceTypes
                && globalTypeOverrides != null
                && !globalTypeOverrides.isEmpty()
                && globalOverride == null;
        boolean excludedSourceType = excludedSourceTypes != null
                && excludedSourceTypes.contains(ColumnType.baseName(column.getColType()));
        String lengthOverride = columnTargetTypeOverrides == null
                ? null : columnTargetTypeOverrides.get(column.getColName());

        String typeSql;
        boolean autoHandledByType = false;
        if (preserveSourceTypes || excludedSourceType || unmappedInWhitelist) {
            typeSql = TypeMapper.sourceTypeDeclaration(column);
        } else if (lengthOverride != null && !lengthOverride.isBlank()) {
            typeSql = lengthOverride;
            warnings.add("列 " + col + " 超出最大长度，按界面规则使用目标类型 " + typeSql);
        } else if (globalOverride != null) {
            typeSql = globalOverride;
            warnings.add("列 " + col + " 使用全局自定义目标类型 " + typeSql);
        } else {
            AutoIncrementPolicy.TypeResult autoResult = autoPolicy.resolveType(auto, gt, col,
                    () -> TypeMapper.mapDefaultType(sourceDbType, target, sourceProductDbType, column, warnings),
                    () -> TypeMapper.toTargetType(target.mappingType(), gt, column, warnings),
                    warnings);
            typeSql = autoResult.typeSql();
            autoHandledByType = autoResult.handledByType();
        }

        boolean customTypeSql = TypeMapper.customTypeSqlGuard(preserveSourceTypes, excludedSourceType,
                unmappedInWhitelist, lengthOverride, globalOverride, autoHandledByType);
        if (!customTypeSql && TypeMapper.is(target.mappingType(), "DB2") && gt == TypeMapper.GenericType.BOOLEAN) {
            typeSql = "SMALLINT";
        }
        if (mysql && typeSql != null
                && !typeSql.toUpperCase(Locale.ROOT).contains("UNSIGNED")
                && TypeMapper.sourceColumnIsUnsigned(column)) {
            typeSql = typeSql + " UNSIGNED";
        }

        if (!generated && !customTypeSql && typeSql != null
                && TypeMapper.isConstrainedColumn(column.getColName(), primaryKeyColumns, effectiveConstraints)) {
            String tType = typeSql.trim().toUpperCase(Locale.ROOT);
            if (oracleFamily && tType.startsWith("CLOB")) {
                typeSql = "VARCHAR2(255)";
            } else if (TypeMapper.is(target.mappingType(), "DB2") && tType.startsWith("CLOB")) {
                typeSql = "VARCHAR(255)";
            } else if ((informixFamily || target.isPhysicalProduct("GBASE 8S"))
                    && !mysql && (tType.startsWith("CLOB") || tType.startsWith("TEXT"))) {
                typeSql = "VARCHAR(255)";
            }
        }
        if (!generated && !customTypeSql && typeSql != null) {
            typeSql = TypeMappingResolver.normalizeMappedBinaryType(
                    typeSql, target, sourceDbType, sourceProductDbType, sourceBaseNameOf(column));
        }
        if (!generated && typeSql != null) {
            String tt = typeSql.trim().toUpperCase(Locale.ROOT);
            if (damengTarget && (tt.equals("JSON") || tt.equals("JSONB"))) {
                typeSql = "CLOB";
            } else if ((informixFamily || target.isPhysicalProduct("GBASE 8S"))
                    && !TypeMapper.is(target.mappingType(), "MYSQL") && tt.contains("WITH TIME ZONE")) {
                typeSql = "DATETIME YEAR TO FRACTION(3)";
            }
        }

        String targetDbType = target.mappingType();
        String targetProductDbType = target.physicalProduct();
        boolean nativeIntTarget = damengTarget || kingbaseTarget || target.isPhysicalProduct("GBASE 8S");
        String sourceBaseName = ColumnType.baseName(column.getColType());
        boolean integerSourceBase = switch (sourceBaseName) {
            case "TINYINT", "SMALLINT", "MEDIUMINT", "INT", "INTEGER", "BIGINT" -> true;
            default -> false;
        };
        if (!generated && !customTypeSql && !autoHandledByType && nativeIntTarget
                && (auto || integerSourceBase)) {
            String baseInt = sourceBaseName;
            boolean mysqlIntSource = TypeFamily.of(sourceDbType) == TypeFamily.MYSQL
                    || TypeFamily.of(sourceProductDbType) == TypeFamily.MYSQL;
            boolean unsign = mysqlIntSource && TypeMapper.sourceColumnIsUnsigned(column);
            switch (gt) {
                case BIGINT -> typeSql = "BIGINT";
                case INTEGER -> typeSql = unsign && ("INT".equals(baseInt) || "INTEGER".equals(baseInt))
                        ? "BIGINT" : "INT";
                case TINYINT, SMALLINT -> typeSql = unsign && "SMALLINT".equals(baseInt)
                        ? "INT" : "SMALLINT";
                default -> { }
            }
            if (unsign && "BIGINT".equals(baseInt)) {
                typeSql = target.isPhysicalProduct("GBASE 8S") ? "DECIMAL(20,0)" : "NUMBER(20)";
            }
            if (!autoHandledByType && auto && gt != TypeMapper.GenericType.BIGINT
                    && gt != TypeMapper.GenericType.INTEGER && gt != TypeMapper.GenericType.TINYINT
                    && gt != TypeMapper.GenericType.SMALLINT) {
                typeSql = "INT";
            }
        }
        return new ResolvedType(typeSql, autoHandledByType, customTypeSql);
    }

    private static String sourceBaseNameOf(ColumnsInfo column) {
        return ColumnType.baseName(column == null ? null : column.getColType());
    }
}
