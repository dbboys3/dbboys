package com.dbboys.service.migration.type;

import com.dbboys.model.ColumnsInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Single entry point for source type normalization and target type selection.
 *
 * <p>Precedence is explicit: task mapping (handled by the caller), exact
 * cross-product override, profile exact mapping, generic type resolution,
 * profile family override, optional Oracle passthrough, then target renderer.</p>
 */
public final class TypeMappingResolver {

    /**
     * Type names that are valid Oracle declarations. An Oracle-compatible
     * source product can report both these names and its own physical names;
     * only the former may use Oracle passthrough.
     */
    private static final Set<String> ORACLE_TYPE_NAMES = Set.of(
            "NUMBER", "INTEGER", "INT", "SMALLINT", "DECIMAL", "NUMERIC",
            "FLOAT", "REAL", "DOUBLE PRECISION",
            "BINARY_FLOAT", "BINARY_DOUBLE",
            "CHAR", "CHARACTER", "CHARACTER VARYING", "CHAR VARYING",
            "VARCHAR", "VARCHAR2",
            "NCHAR", "NATIONAL CHAR", "NATIONAL CHARACTER", "NCHAR VARYING",
            "NVARCHAR", "NVARCHAR2",
            "DATE", "TIMESTAMP", "TIMESTAMP WITH TIME ZONE",
            "TIMESTAMP WITH LOCAL TIME ZONE",
            "INTERVAL YEAR TO MONTH", "INTERVAL DAY TO SECOND",
            "RAW", "LONG", "LONG RAW",
            "BLOB", "CLOB", "NCLOB", "BFILE",
            "BOOLEAN", "JSON", "ROWID", "UROWID", "XMLTYPE");

    private TypeMappingResolver() {
    }

    public static TypeMapper.GenericType normalize(String sourceDbType,
                                                   ColumnsInfo column) {
        return normalize(TypeFamily.of(sourceDbType), ColumnType.of(column));
    }

    public static TypeMapper.GenericType normalize(TypeFamily sourceFamily,
                                                   ColumnType column) {
        if (column == null || column.isEmpty()) {
            return TypeMapper.GenericType.OTHER;
        }
        String type = column.base();
        if (type.equals("DATETIME WITH TIME ZONE")) {
            return TypeMapper.GenericType.TIMESTAMP;
        }
        if (type.startsWith("DATETIME")) {
            return TypeMapper.GenericType.DATETIME;
        }
        if (type.startsWith("TIMESTAMP")) {
            return TypeMapper.GenericType.TIMESTAMP;
        }
        if (type.startsWith("TIME")) {
            return TypeMapper.GenericType.TIME;
        }
        if (type.startsWith("INTERVAL")) {
            return TypeMapper.GenericType.OTHER;
        }
        if (type.equals("CHARACTER VARYING")) {
            return TypeMapper.GenericType.VARCHAR;
        }
        if (type.equals("DOUBLE PRECISION")) {
            return TypeMapper.GenericType.DOUBLE;
        }

        int precision = column.precision();
        int scale = column.scale();
        return switch (type) {
            case "TINYINT" -> TypeMapper.GenericType.TINYINT;
            case "SMALLINT", "INT2", "YEAR" -> TypeMapper.GenericType.SMALLINT;
            case "INT", "INTEGER", "INT4", "MEDIUMINT", "SERIAL" ->
                    TypeMapper.GenericType.INTEGER;
            case "BIGINT", "INT8", "BIGSERIAL", "SERIAL8" ->
                    TypeMapper.GenericType.BIGINT;
            case "NUMBER" -> {
                if (scale > 0) {
                    yield TypeMapper.GenericType.DECIMAL;
                }
                if (precision > 0 && precision <= 4) {
                    yield TypeMapper.GenericType.SMALLINT;
                }
                if (precision > 0 && precision <= 9) {
                    yield TypeMapper.GenericType.INTEGER;
                }
                if (precision > 0 && precision <= 18) {
                    yield TypeMapper.GenericType.BIGINT;
                }
                yield TypeMapper.GenericType.DECIMAL;
            }
            case "DECIMAL", "NUMERIC", "MONEY" -> TypeMapper.GenericType.DECIMAL;
            case "REAL", "SMALLFLOAT", "FLOAT4", "BINARY_FLOAT" ->
                    TypeMapper.GenericType.FLOAT;
            case "FLOAT", "DOUBLE", "FLOAT8", "BINARY_DOUBLE" ->
                    TypeMapper.GenericType.DOUBLE;
            case "CHAR", "NCHAR", "BPCHAR", "CHARACTER" -> TypeMapper.GenericType.CHAR;
            case "VARCHAR", "VARCHAR2", "NVARCHAR", "NVARCHAR2", "LVARCHAR" ->
                    TypeMapper.GenericType.VARCHAR;
            case "TEXT", "TINYTEXT", "MEDIUMTEXT", "LONGTEXT" ->
                    TypeMapper.GenericType.TEXT;
            case "CLOB", "CLOB2", "NCLOB", "LONG" -> TypeMapper.GenericType.CLOB;
            case "DATE" -> sourceFamily == TypeFamily.ORACLE
                    ? TypeMapper.GenericType.DATETIME : TypeMapper.GenericType.DATE;
            case "BINARY", "VARBINARY", "RAW" -> TypeMapper.GenericType.BINARY;
            case "BLOB", "BYTEA", "BFILE", "LONG RAW", "TINYBLOB",
                    "MEDIUMBLOB", "LONGBLOB", "BYTE" -> TypeMapper.GenericType.BLOB;
            case "BIT" -> sourceFamily == TypeFamily.MYSQL && column.length() > 1
                    ? TypeMapper.GenericType.BINARY : TypeMapper.GenericType.BOOLEAN;
            case "BOOLEAN", "BOOL" -> TypeMapper.GenericType.BOOLEAN;
            case "JSON", "JSONB" -> TypeMapper.GenericType.JSON;
            default -> TypeMapper.GenericType.OTHER;
        };
    }

    public static String mapDefaultType(String sourceDbType, String targetDbType,
                                        String sourceProductDbType,
                                        String targetProductDbType,
                                        ColumnsInfo column, List<String> warnings) {
        return mapDefaultType(sourceDbType, TargetSemantics.of(targetProductDbType, targetDbType),
                sourceProductDbType, column, warnings);
    }

    public static String mapDefaultType(String sourceDbType, TargetSemantics target,
                                        String sourceProductDbType,
                                        ColumnsInfo column, List<String> warnings) {
        String mapped = mapDefaultTypeInternal(sourceDbType, target, sourceProductDbType, column, warnings);
        mapped = normalizeMappedBinaryType(mapped, target, sourceDbType, sourceProductDbType,
                ColumnType.baseName(column == null ? null : column.getColType()));
        return applyMysqlUnsignedTargetType(mapped, sourceDbType, sourceProductDbType,
                target.mappingType(), target.physicalProduct(), column,
                target.isPhysicalProduct("GBASE 8C") && target.isModeId(CompatibilityModes.MYSQL));
    }

    /**
     * 二进制目标类型统一收敛规则：GBase 8C 的 RAW/LONG RAW 及映射为 RAW 的列用 BYTEA；金仓（Oracle 语义）
     * 的 RAW 映射列用 BYTEA；GBase 8S Oracle 模式下非 Oracle 来源的 RAW 用 VARBINARY（RAW 为 hex 文本语义）。
     */
    public static String normalizeMappedBinaryType(String typeSql, TargetSemantics target,
                                                   String sourceDbType, String sourceProductDbType,
                                                   String sourceBaseType) {
        if (typeSql == null || typeSql.isBlank() || target == null) {
            return typeSql;
        }
        String trimmed = typeSql.trim();
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (target.isPhysicalProduct("GBASE 8C") && target.isModeId(CompatibilityModes.MYSQL)) {
            // GBase 8C B 模式下 LONGBLOB/VARBINARY 等为 jdbcType=1111(OTHER) 域类型，驱动 setBytes 会存成 hex 文本；
            // BYTEA 参数为 jdbcType=-2，原生收发 byte[]。用户保留源类型/自定义类型映射不走这里。
            switch (ColumnType.baseName(trimmed)) {
                case "BINARY", "VARBINARY", "TINYBLOB", "BLOB", "MEDIUMBLOB", "LONGBLOB", "BYTEA", "RAW", "LONG RAW" -> {
                    return "BYTEA";
                }
                default -> { return typeSql; }
            }
        }
        if (target.isPhysicalProduct("GBASE 8C")
                && ("RAW".equalsIgnoreCase(sourceBaseType) || "LONG RAW".equalsIgnoreCase(sourceBaseType)
                || "RAW".equalsIgnoreCase(ColumnType.baseName(trimmed)))) {
            return "BYTEA";
        }
        if (target.isMappingType("ORACLE") && target.isPhysicalProduct("KINGBASE")
                && upper.startsWith("RAW")) {
            return "BYTEA";
        }
        if (target.isPhysicalProduct("GBASE 8S") && target.isMappingType("ORACLE")
                && !"ORACLE".equalsIgnoreCase(sourceProductDbType) && !"ORACLE".equalsIgnoreCase(sourceDbType)
                && upper.startsWith("RAW")) {
            String rest = trimmed.length() > 3 ? trimmed.substring(3).trim() : "";
            return rest.startsWith("(") ? "VARBINARY" + rest : "VARBINARY(16)";
        }
        return typeSql;
    }

    private static String applyMysqlUnsignedTargetType(String mapped, String sourceDbType,
                                                       String sourceProductDbType,
                                                       String targetDbType, String targetProductDbType,
                                                       ColumnsInfo column, boolean gbase8cMysqlMode) {
        if (mapped == null || column == null || !ColumnType.of(column).unsigned()) {
            return mapped;
        }
        // GBase 8C B 模式原生支持整型 UNSIGNED，不做 PG 族数值加宽，避免拼出 NUMERIC UNSIGNED 非法语法
        if (gbase8cMysqlMode) {
            return mapped;
        }
        boolean mysqlSource = TypeFamily.of(sourceDbType) == TypeFamily.MYSQL
                || TypeFamily.of(sourceProductDbType) == TypeFamily.MYSQL;
        if (!mysqlSource) return mapped;
        String base = ColumnType.baseName(column.getColType());
        TypeFamily targetFamily = TypeFamily.of(targetProductDbType != null && !targetProductDbType.isBlank()
                ? targetProductDbType : targetDbType);
        if (targetFamily == TypeFamily.POSTGRESQL) {
            return switch (base) {
                case "TINYINT" -> "SMALLINT";
                case "SMALLINT", "MEDIUMINT" -> "INTEGER";
                case "INT", "INTEGER" -> "BIGINT";
                case "BIGINT" -> "NUMERIC(20)";
                default -> mapped;
            };
        }
        if (targetFamily == TypeFamily.ORACLE && "BIGINT".equals(base)) {
            return "NUMBER(20)";
        }
        if ("DB2".equalsIgnoreCase(targetProductDbType) || "DB2".equalsIgnoreCase(targetDbType)) {
            return switch (base) {
                case "TINYINT" -> "SMALLINT";
                case "SMALLINT", "MEDIUMINT" -> "INTEGER";
                case "INT", "INTEGER" -> "BIGINT";
                case "BIGINT" -> "DECIMAL(20,0)";
                default -> mapped;
            };
        }
        if (targetFamily == TypeFamily.INFORMIX) {
            return switch (base) {
                case "TINYINT" -> "SMALLINT";
                case "SMALLINT", "MEDIUMINT" -> "INTEGER";
                case "INT", "INTEGER" -> "BIGINT";
                case "BIGINT" -> "DECIMAL(20,0)";
                default -> mapped;
            };
        }
        return mapped;
    }

    private static String mapDefaultTypeInternal(String sourceDbType, TargetSemantics target,
                                        String sourceProductDbType,
                                        ColumnsInfo column, List<String> warnings) {
        String targetDbType = target.mappingType();
        String targetProductDbType = target.physicalProduct();
        ColumnType sourceColumn = ColumnType.of(column);
        List<String> effectiveWarnings = warnings == null ? new ArrayList<>() : warnings;

        Optional<String> pairOverride = TypeProfileRegistry.resolveTypeOverride(
                sourceProductDbType, sourceDbType, sourceColumn.base(),
                targetProductDbType, targetDbType);
        if (pairOverride.isPresent()) {
            return pairOverride.get();
        }

        boolean gbase8sProduct = targetProductDbType != null
                && "GBASE 8S".equalsIgnoreCase(targetProductDbType.trim());
        String sourceBaseUpper = sourceColumn.base().toUpperCase(Locale.ROOT);
        if (("ENUM".equals(sourceBaseUpper) || "SET".equals(sourceBaseUpper))
                && !"MYSQL".equalsIgnoreCase(targetProductDbType)) {
            return "VARCHAR(255)";
        }
        if (isIntervalColumn(sourceColumn)) {
            if (TypeFamily.of(targetDbType) == TypeFamily.MYSQL) {
                return "VARCHAR(128)";
            }
            if (gbase8sProduct) {
                return isYearMonthInterval(sourceColumn)
                        ? "INTERVAL YEAR(4) TO MONTH" : "INTERVAL DAY(4) TO FRACTION(5)";
            }
            // 达梦/金仓（Oracle 模式）支持原生 Oracle 风格 INTERVAL；GBase 8C 按文本存源间隔字符串避免 PG interval 格式变形
            boolean oracleIntervalSource = TypeFamily.of(sourceDbType) == TypeFamily.ORACLE
                    || TypeFamily.of(sourceProductDbType) == TypeFamily.ORACLE;
            if (oracleIntervalSource && (target.isProductTarget("DAMENG") || target.isProductTarget("KINGBASE"))) {
                return isYearMonthInterval(sourceColumn)
                        ? "INTERVAL YEAR TO MONTH" : "INTERVAL DAY TO SECOND";
            }
            if (target.isProductTarget("GBASE 8C")) {
                return "TEXT";
            }
            String rawIv = sourceColumn.raw() == null ? "" : sourceColumn.raw().toUpperCase(Locale.ROOT);
            boolean oracleNativeTarget = "ORACLE".equalsIgnoreCase(targetDbType)
                    && (targetProductDbType == null || targetProductDbType.isBlank()
                    || "ORACLE".equalsIgnoreCase(targetProductDbType));
            if (oracleNativeTarget && (TypeFamily.of(sourceProductDbType) == TypeFamily.INFORMIX
                    || rawIv.contains("FRACTION") || TypeFamily.of(sourceDbType) != TypeFamily.ORACLE)) {
                return isYearMonthInterval(sourceColumn)
                        ? "INTERVAL YEAR(4) TO MONTH"
                        : "INTERVAL DAY(4) TO SECOND(" + intervalSecondScale(rawIv) + ")";
            }
        }
        if ("BSON".equals(sourceBaseUpper) && (gbase8sProduct
                || TypeFamily.of(targetDbType) == TypeFamily.MYSQL)) {
            return "TEXT";
        } else if ("BSON".equals(sourceBaseUpper)
                && TypeFamily.of(targetDbType) == TypeFamily.ORACLE) {
            return "CLOB";
        }
        if (gbase8sProduct) {
            TypeMapper.GenericType ggt = genericGt(sourceDbType, sourceColumn);
            // GBase RAW 列走 hex 文本语义（setBytes 报 -937 invalid hex number），二进制统一用 VARBINARY
            if (TypeFamily.of(targetDbType) != TypeFamily.MYSQL
                    && ggt == TypeMapper.GenericType.BINARY) {
                return sourceColumn.length() > 0 ? "VARBINARY(" + sourceColumn.length() + ")" : "BYTE";
            }
            String gbase8sType = mapGbase8sTargetType(targetDbType,
                    sourceColumn, ggt, effectiveWarnings);
            if (gbase8sType != null) {
                return gbase8sType;
            }
        }

        TypeProfile profile = TypeProfileRegistry.resolve(targetProductDbType, targetDbType, target.modeId());
        String exact = profile.exactTypeMappings().get(sourceColumn.base());
        if (exact != null) {
            return exact;
        }

        String informixDecimal = informixOracleZeroScaleNumeric(
                sourceColumn, targetProductDbType, targetDbType);
        if (informixDecimal != null) {
            return informixDecimal;
        }

        String fractionDatetime = informixFractionDatetime(
                sourceColumn, targetProductDbType, targetDbType);
        if (fractionDatetime != null) {
            return fractionDatetime;
        }

        String postgresOracleFloat = postgresOracleFloat(
                sourceColumn, sourceDbType, targetProductDbType, targetDbType);
        if (postgresOracleFloat != null) {
            return postgresOracleFloat;
        }

        String plainDatetimeFraction = plainDatetimeFractionType(
                sourceColumn, targetDbType, targetProductDbType);
        if (plainDatetimeFraction != null) {
            return plainDatetimeFraction;
        }

        TypeMapper.GenericType genericType =
                normalize(TypeFamily.of(sourceDbType), sourceColumn);
        String gbaseDecimal = gbase8sDecimal(
                sourceColumn, genericType, sourceDbType, targetProductDbType, effectiveWarnings);
        if (gbaseDecimal != null) {
            return gbaseDecimal;
        }
        if (TypeFamily.of(sourceDbType) == TypeFamily.ORACLE
                && !("JSON".equals(sourceColumn.base()) && "ORACLE".equalsIgnoreCase(targetProductDbType))
                && profile.passthroughTypes().contains(sourceColumn.base())) {
            String sameType = oracleSameType(sourceColumn);
            if (sameType != null) {
                return sameType;
            }
        }

        String familyOverride = profile.familyOverrides().get(genericType);
        if (familyOverride != null) {
            return familyOverride;
        }
        boolean physicalSourceType =
                isPhysicalSourceType(sourceDbType, sourceProductDbType, sourceColumn);
        if (!physicalSourceType && profile.passthroughUnmappedOracleTypes()) {
            String original = oracleOriginalType(sourceDbType, sourceColumn,
                    targetProductDbType, targetDbType, sourceProductDbType);
            if (original != null) {
                return original;
            }
        }
        String renderType = physicalSourceType
                && TypeFamily.of(profile.targetMappingType()) == TypeFamily.ORACLE
                && targetProductDbType != null && !targetProductDbType.isBlank()
                ? targetProductDbType
                : profile.targetMappingType();
        return renderTarget(renderType, genericType,
                sourceColumn, effectiveWarnings);
    }

    /**
     * A GBase 8s / Informix connection in Oracle SQLMODE can expose both
     * Oracle names and its own physical names (DATETIME YEAR TO SECOND,
     * LVARCHAR, BYTE, SMALLFLOAT, ...). Physical names must not use Oracle
     * passthrough; they are normalized and rendered by the target product.
     */
    private static boolean isPhysicalSourceType(String sourceDbType,
                                                String sourceProductDbType,
                                                ColumnType column) {
        return column != null
                && TypeFamily.of(sourceDbType) == TypeFamily.ORACLE
                && sourceProductDbType != null && !sourceProductDbType.isBlank()
                && TypeFamily.of(sourceProductDbType) != TypeFamily.ORACLE
                && !isOracleTypeName(column.base());
    }

    private static boolean isOracleTypeName(String base) {
        return ORACLE_TYPE_NAMES.contains(base) || base.startsWith("INTERVAL ");
    }

    /**
     * GBase 8s Oracle mode uses Oracle syntax but stores numeric values with
     * GBase/Informix physical types. NUMBER without fractional digits must be
     * normalized to the smallest suitable integer type; explicit DECIMAL /
     * NUMERIC declarations keep their type and receive a zero scale.
     */
    private static String informixOracleZeroScaleNumeric(ColumnType column,
                                                         String targetProductDbType,
                                                         String targetMappingType) {
        String targetProduct = targetProductDbType == null
                || targetProductDbType.isBlank() ? targetMappingType : targetProductDbType;
        if (TypeFamily.of(targetProduct) != TypeFamily.INFORMIX
                || TypeFamily.of(targetMappingType) != TypeFamily.ORACLE) {
            return null;
        }
        String base = column.base();
        if (column.precision() <= 0 || column.scale() != 0) {
            return null;
        }
        if (base.equals("NUMBER")) {
            TypeMapper.GenericType normalized =
                    normalize(TypeFamily.ORACLE, column);
            return switch (normalized) {
                case SMALLINT -> "SMALLINT";
                case INTEGER -> "INTEGER";
                case BIGINT -> "BIGINT";
                case DECIMAL -> "DECIMAL(" + column.precision() + ",0)";
                default -> null;
            };
        }
        if (!base.equals("DECIMAL") && !base.equals("NUMERIC")) {
            return null;
        }
        return "DECIMAL(" + column.precision() + ",0)";
    }

    private static final java.util.regex.Pattern FRACTION_PRECISION_PATTERN =
            java.util.regex.Pattern.compile("FRACTION\\s*\\(\\s*(\\d+)\\s*\\)",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    /** Informix/GBase 8s DATETIME ... TO FRACTION(n) 含小数秒，映射 Oracle 族目标需用 TIMESTAMP(n) 而非 DATE。 */
    private static String informixFractionDatetime(ColumnType column,
                                                   String targetProductDbType,
                                                   String targetMappingType) {
        if (column == null) {
            return null;
        }
        String raw = column.raw().trim().toUpperCase(Locale.ROOT);
        if (!raw.startsWith("DATETIME ") || !raw.contains("FRACTION")) {
            return null;
        }
        String targetProduct = targetProductDbType == null || targetProductDbType.isBlank()
                ? targetMappingType : targetProductDbType;
        if (TypeFamily.of(targetMappingType) != TypeFamily.ORACLE
                || TypeFamily.of(targetProduct) == TypeFamily.INFORMIX) {
            return null;
        }
        int precision = 3;
        java.util.regex.Matcher m = FRACTION_PRECISION_PATTERN.matcher(raw);
        if (m.find()) {
            try {
                precision = Integer.parseInt(m.group(1));
            } catch (NumberFormatException ignored) {
                precision = 3;
            }
        }
        if (TypeFamily.of(targetProduct) == TypeFamily.POSTGRESQL) {
            return "TIMESTAMP";
        }
        int maxScale = "ORACLE".equalsIgnoreCase(targetProduct) ? 9 : 6;
        precision = Math.max(0, Math.min(maxScale, precision));
        return "TIMESTAMP(" + precision + ")";
    }

    /** Plain DM DATETIME(n) keeps fractional seconds on Oracle-family targets instead of degrading to DATE. */
    private static String plainDatetimeFractionType(ColumnType column, String targetMappingType,
                                                    String targetProductDbType) {
        if (column == null || !"DATETIME".equals(column.base()) || column.scale() <= 0) {
            return null;
        }
        if (TypeFamily.of(targetMappingType) != TypeFamily.ORACLE) {
            return null;
        }
        String targetProduct = targetProductDbType == null || targetProductDbType.isBlank()
                ? targetMappingType : targetProductDbType;
        int maxScale = "DAMENG".equalsIgnoreCase(targetProduct) ? 6 : 9;
        int scale = Math.min(maxScale, column.scale());
        return "TIMESTAMP(" + scale + ")";
    }

    /**
     * Oracle FLOAT(p) uses binary precision 1..126. PostgreSQL-family Oracle
     * compatibility targets only accept FLOAT(p) up to 53, so larger or
     * unspecified precision must use DOUBLE PRECISION.
     */
    private static String postgresOracleFloat(ColumnType column, String sourceDbType,
                                              String targetProductDbType,
                                              String targetMappingType) {
        if (TypeFamily.of(sourceDbType) != TypeFamily.ORACLE
                || TypeFamily.of(targetProductDbType) != TypeFamily.POSTGRESQL
                || TypeFamily.of(targetMappingType) != TypeFamily.ORACLE
                || !"FLOAT".equals(column.base())) {
            return null;
        }
        int precision = column.precision();
        return precision > 0 && precision <= 24 ? "REAL" : "DOUBLE PRECISION";
    }

    /**
     * GBase 8s physically supports DECIMAL up to precision 126 in every SQLMODE.
     * Oracle NUMBER keeps Oracle passthrough semantics.
     */
    private static String gbase8sDecimal(ColumnType column,
                                         TypeMapper.GenericType genericType,
                                         String sourceDbType,
                                         String targetProductDbType,
                                         List<String> warnings) {
        if (genericType != TypeMapper.GenericType.DECIMAL
                || targetProductDbType == null
                || !"GBASE 8S".equalsIgnoreCase(targetProductDbType.trim())
                || TypeFamily.of(sourceDbType) == TypeFamily.ORACLE) {
            return null;
        }
        int precision = column.precision();
        if (precision <= 0) {
            return "DECIMAL";
        }
        int effectivePrecision = Math.min(precision, 126);
        int effectiveScale = Math.min(Math.max(column.scale(), 0),
                Math.min(30, effectivePrecision));
        if (effectivePrecision != precision
                || effectiveScale != Math.max(column.scale(), 0)) {
            warnings.add("目标平台 GBASE 8S 的 DECIMAL 精度/小数位超限，列 " + column.name()
                    + " 已改为 DECIMAL(" + effectivePrecision + ","
                    + effectiveScale + ")");
        }
        return "DECIMAL(" + effectivePrecision + "," + effectiveScale + ")";
    }

    public static String toTargetType(String targetDbType,
                                      TypeMapper.GenericType type,
                                      ColumnsInfo column,
                                      List<String> warnings) {
        List<String> effectiveWarnings = warnings == null ? new ArrayList<>() : warnings;
        return renderTarget(targetDbType, type, ColumnType.of(column), effectiveWarnings);
    }

    /** 小数秒精度：优先元数据 scale，再解析类型文本中的 FRACTION(n) 或 DATETIME/TIMESTAMP/TIME(n)。 */
    static int fractionScale(ColumnType column) {
        if (column == null) return 0;
        if (column.scale() > 0) return column.scale();
        String raw = column.raw();
        if (raw == null) return 0;
        Matcher m = Pattern.compile("FRACTION\\s*\\(\\s*(\\d+)\\s*\\)", Pattern.CASE_INSENSITIVE).matcher(raw);
        if (m.find()) return Integer.parseInt(m.group(1));
        Matcher m2 = Pattern.compile("^(?:DATETIME|TIMESTAMP|TIME)\\s*\\(\\s*(\\d+)\\s*\\)",
                Pattern.CASE_INSENSITIVE).matcher(raw.trim());
        if (m2.find()) return Integer.parseInt(m2.group(1));
        return 0;
    }

    private static int intervalSecondScale(String rawUpper) {
        Matcher m = Pattern.compile("FRACTION\\s*\\(\\s*(\\d+)\\s*\\)").matcher(rawUpper);
        if (!m.find()) m = Pattern.compile("SECOND\\s*\\(\\s*(\\d+)\\s*\\)").matcher(rawUpper);
        int n = 3;
        if (m.find()) n = Integer.parseInt(m.group(1));
        return Math.max(0, Math.min(9, n));
    }

    private static TypeMapper.GenericType genericGt(String sourceDbType, ColumnType column) {
        return normalize(TypeFamily.of(sourceDbType), column);
    }

    private static boolean isIntervalColumn(ColumnType column) {
        return column != null && column.base() != null
                && column.base().toUpperCase(Locale.ROOT).startsWith("INTERVAL");
    }

    private static boolean isYearMonthInterval(ColumnType column) {
        String raw = column.raw() == null ? "" : column.raw().toUpperCase(Locale.ROOT);
        if (!raw.contains("YEAR") && !raw.contains("MONTH")) return false;
        return !raw.startsWith("INTERVAL DAY") && !raw.startsWith("INTERVAL HOUR")
                && !raw.startsWith("INTERVAL MINUTE");
    }

    /**
     * GBase 8s Oracle 模式下现有 profile 会透传的少数 Oracle 声明在 GBase 8s 实测不支持，
     * 这里只拦截这些例外；其余列交给既有 GBase 8s profile（NUMBER/VARCHAR2/RAW/TIMESTAMP(6) 等可透传）。
     */
    private static String mapGbase8sTargetType(String targetMappingType,
                                              ColumnType column, TypeMapper.GenericType gt,
                                              List<String> warnings) {
        if (!"ORACLE".equalsIgnoreCase(targetMappingType)) {
            return null;
        }
        String rawUpper = column.raw() == null ? "" : column.raw().toUpperCase(Locale.ROOT);
        if (rawUpper.contains("WITH LOCAL TIME ZONE")) {
            return "DATETIME YEAR TO FRACTION(5)";
        }
        if (rawUpper.startsWith("TIMESTAMP") && column.scale() > 6) {
            return "TIMESTAMP(6)" + (rawUpper.contains("WITH TIME ZONE") ? " WITH TIME ZONE" : "");
        }
        if (gt == TypeMapper.GenericType.DATETIME && fractionScale(column) > 0) {
            return "DATETIME YEAR TO FRACTION(" + Math.min(fractionScale(column), 5) + ")";
        }
        if ((gt == TypeMapper.GenericType.DECIMAL || "NUMBER".equals(column.base()))
                && column.scale() > 30) {
            int effP = Math.min(column.precision() > 0 ? column.precision() : 38, 126);
            return "DECIMAL(" + effP + ",30)";
        }
        return null;
    }

    private static String renderTarget(String targetType, TypeMapper.GenericType type,
                                       ColumnType column, List<String> warnings) {
        return TargetTypeRenderers.forType(targetType)
                .render(type, column, targetType, warnings);
    }

    private static String oracleSameType(ColumnType column) {
        int length = column.length();
        return switch (column.base()) {
            case "NCHAR" -> "NCHAR(" + (length > 0 ? length : 1) + ")";
            case "NVARCHAR2", "NVARCHAR", "NCHAR VARYING" ->
                    column.base() + "(" + (length > 0 ? length : 255) + ")";
            case "JSON" -> "JSON";
            default -> null;
        };
    }

    /**
     * GBase 8s Oracle mode accepts Oracle source types directly. Build the
     * target declaration from the original type and metadata parameters.
     */
    private static String oracleOriginalType(String sourceDbType, ColumnType column,
                                            String targetProductDbType, String targetDbType,
                                            String sourceProductDbType) {
        if (column == null || column.isEmpty()
                || TypeFamily.of(sourceDbType) != TypeFamily.ORACLE) {
            return null;
        }
        boolean oracleTarget = "ORACLE".equalsIgnoreCase(targetProductDbType)
                || "ORACLE".equalsIgnoreCase(targetDbType);
        String type = column.raw().toUpperCase(Locale.ROOT);
        String base = column.base();
        boolean damengTarget = "DAMENG".equalsIgnoreCase(targetProductDbType)
                || "DAMENG".equalsIgnoreCase(targetDbType);
        if (damengTarget && "LONG RAW".equals(base)) {
            return "BLOB";
        }
        if (damengTarget && type.startsWith("TIMESTAMP")) {
            int dmScale = Math.min(Math.max(column.scale(), 0), 6);
            String suffix = "";
            int closeParen = type.indexOf(')');
            if (type.startsWith("TIMESTAMP(") && closeParen > 0) suffix = type.substring(closeParen + 1).trim();
            else if (type.length() > 9) suffix = type.substring(9).trim();
            String suffixPart = suffix.isEmpty() ? "" : " " + suffix;
            return dmScale > 0 ? "TIMESTAMP(" + dmScale + ")" + suffixPart : "TIMESTAMP" + suffixPart;
        }
        boolean physicalOracle = sourceProductDbType == null || sourceProductDbType.isBlank()
                || "ORACLE".equalsIgnoreCase(sourceProductDbType);
        boolean oracleSafeBase = physicalOracle || switch (base) {
            case "NUMBER", "NUMERIC", "DECIMAL", "INTEGER", "INT", "SMALLINT", "FLOAT",
                 "BINARY_FLOAT", "BINARY_DOUBLE", "DOUBLE PRECISION", "REAL", "DATE",
                 "TIMESTAMP", "TIMESTAMP WITH TIME ZONE",
                 "TIMESTAMP WITH LOCAL TIME ZONE", "BLOB", "CLOB", "NCLOB" -> true;
            case "VARCHAR2", "NVARCHAR2", "CHAR", "NCHAR", "VARCHAR", "NVARCHAR", "RAW" ->
                    column.length() > 0 || type.indexOf('(') >= 0;
            default -> base.startsWith("INTERVAL ");
        };
        if (!oracleSafeBase) return null;
        if (type.indexOf('(') >= 0) {
            if (oracleTarget) {
                return type.replaceFirst("(?i)^NVARCHAR\\s*\\(", "NVARCHAR2(")
                        .replaceFirst("(?i)^VARCHAR\\s*\\(", "VARCHAR2(");
            }
            return type;
        }
        int length = column.length();
        int precision = column.precision();
        int scale = column.scale();
        return switch (type) {
            case "NUMBER" -> {
                if (precision > 0) {
                    yield "NUMBER(" + precision + "," + Math.max(scale, 0) + ")";
                }
                yield "NUMBER";
            }
            case "DECIMAL", "NUMERIC" -> {
                if (precision > 0) {
                    yield "NUMBER(" + precision + "," + Math.max(scale, 0) + ")";
                }
                boolean oracleProductTarget = targetProductDbType == null || targetProductDbType.isBlank()
                        || "ORACLE".equalsIgnoreCase(targetProductDbType);
                yield oracleProductTarget ? "NUMBER" : type;
            }
            case "NVARCHAR" -> {
                String name = oracleTarget ? "NVARCHAR2" : type;
                yield length > 0 ? name + "(" + length + ")" : name;
            }
            case "CHAR", "NCHAR", "VARCHAR", "VARCHAR2", "NVARCHAR2", "RAW" -> {
                String name = oracleTarget && "VARCHAR".equals(type) ? "VARCHAR2" : type;
                yield length > 0 ? name + "(" + length + ")" : name;
            }
            case "FLOAT" -> precision > 0 ? "FLOAT(" + precision + ")" : "FLOAT";
            default -> {
                if (type.startsWith("TIMESTAMP") && scale > 0) {
                    yield "TIMESTAMP(" + scale + ")"
                            + type.substring("TIMESTAMP".length());
                }
                yield type;
            }
        };
    }
}
