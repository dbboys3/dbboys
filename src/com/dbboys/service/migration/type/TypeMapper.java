package com.dbboys.service.migration.type;

import com.dbboys.core.TemporalDefaultSql;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.TableConstraint;
import com.dbboys.service.ddl.DdlTextSupport;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;


/**
 * 跨数据库表结构迁移的类型映射器（best-effort 语义）。
 *
 * <p>使用方式：先调用 {@link #normalize(String, ColumnsInfo)} 把源平台的列类型
 * 归一到 {@link GenericType}，再调用 {@link #toTargetType(String, GenericType, ColumnsInfo, List)}
 * 生成目标平台的列类型 DDL 片段；或直接调用
 * {@link #buildCreateTableScript(String, String, List, List, String, List)}
 * 生成目标方言的完整建表脚本。</p>
 *
 * <p>映射以兼容性优先：能精确映射就精确映射，无法精确映射时选择目标平台上
 * 语义最接近的兜底类型，并向调用方传入的 warnings 列表追加一条中文说明，
 * 不抛异常。warnings 风格为一句完整中文，含目标平台、列名与处理方式，
 * 例如「目标平台 ORACLE 不支持 VARCHAR 长度 5000（&gt;4000），列 name 已改为 CLOB」。</p>
 *
 * <p>注意：{@link #buildCreateTableScript} 不感知源平台（契约中没有源平台参数），
 * 其内部归一化按源平台未知处理（如 Oracle DATE 会按普通 DATE 处理）。
 * 若调用方需要精确的源平台语义，请自行先 normalize 再逐列 toTargetType。</p>
 *
 * <p>SQLMODE 的声明式规则位于 {@link TypeProfile}，
 * 目标类型生成由 {@code TargetTypeRenderer} 按类型家族实现；
 * 本类保留为建表脚本生成和旧调用入口，类型选择统一委托给
 * {@link TypeMappingResolver}。</p>
 */
public final class TypeMapper {

    /** 归一化后的通用列类型。 */
    public enum GenericType {
        TINYINT, SMALLINT, INTEGER, BIGINT, DECIMAL, FLOAT, DOUBLE,
        CHAR, VARCHAR, TEXT, CLOB, DATE, TIME, DATETIME, TIMESTAMP,
        BINARY, BLOB, BOOLEAN, JSON, OTHER
    }

    private static final Set<String> MYSQL_CONSTRAINT_KEYWORDS = Set.of(
            "CHECK", "UNIQUE", "CONSTRAINT", "AND", "OR", "NOT", "IS", "NULL",
            "FOREIGN", "KEY", "REFERENCES", "PRIMARY",
            "TRUE", "FALSE", "IN", "BETWEEN", "LIKE", "REGEXP", "RLIKE",
            "ESCAPE", "CASE", "WHEN", "THEN", "ELSE", "END", "CAST", "CONVERT",
            "AS", "COLLATE", "DIV", "MOD", "XOR", "CURRENT_DATE", "CURRENT_TIME",
            "CURRENT_TIMESTAMP", "LOCALTIME", "LOCALTIMESTAMP", "SYSDATE",
            "SYSTIMESTAMP", "USER", "SESSION_USER", "SYSTEM_USER", "SELECT",
            "FROM", "WHERE", "EXISTS", "CHAR", "VARCHAR", "BINARY", "VARBINARY",
            "DECIMAL", "NUMERIC", "SIGNED", "UNSIGNED", "DATE", "TIME",
            "DATETIME", "TIMESTAMP", "YEAR", "MONTH", "DAY", "HOUR", "MINUTE",
            "SECOND", "INTERVAL", "JSON", "BOOL", "BOOLEAN", "REAL", "DOUBLE",
            "FLOAT", "INT", "INTEGER", "BIGINT", "SMALLINT", "TINYINT", "TEXT",
            "BLOB", "CLOB");

    private TypeMapper() {
    }

    // ------------------------------------------------------------------
    // 平台字面量判断（与各方言 DB_TYPE 常量一致，忽略大小写）
    // ------------------------------------------------------------------

    private static boolean is(String dbType, String expected) {
        return dbType != null && dbType.equalsIgnoreCase(expected);
    }

    /** Oracle 系：ORACLE / DAMENG（NUMBER、VARCHAR2、DATE 含时间等语义一致）。 */
    private static boolean isOracleFamily(String dbType) {
        return TypeFamily.of(dbType) == TypeFamily.ORACLE;
    }

    /** PostgreSQL 系：POSTGRESQL / KINGBASE / GBASE 8C / OPENGAUSS（类型语义一致，均兼容 PG）。 */
    private static boolean isPostgresFamily(String dbType) {
        return TypeFamily.of(dbType) == TypeFamily.POSTGRESQL;
    }

    /** Informix 系：GBASE 8S / INFORMIX（LVARCHAR、DATETIME 限定词、BYTE/TEXT 一致）。 */
    private static boolean isInformixFamily(String dbType) {
        return TypeFamily.of(dbType) == TypeFamily.INFORMIX;
    }

    // ------------------------------------------------------------------
    // normalize：源平台类型 -> GenericType
    // ------------------------------------------------------------------

    /**
     * 把源平台的列类型归一到 GenericType（结合 colType/colLength/typeP/typeS）。
     * 类型名大小写不敏感，忽略 (n)/(p,s) 后缀及 UNSIGNED 等修饰词；
     * Informix 的 "DATETIME YEAR TO FRACTION(3)" 这类限定词也能识别。
     *
     * @param sourceDbType 源平台 dbtype 字面量（ORACLE/MYSQL/...），可为 null（按未知平台处理）
     * @param column       源列元数据
     */
    public static GenericType normalize(String sourceDbType, ColumnsInfo column) {
        return TypeMappingResolver.normalize(sourceDbType, column);
    }

    private static String colName(ColumnsInfo column) {
        String name = column == null ? null : column.getColName();
        return (name == null || name.isEmpty()) ? "?" : name;
    }

    /**
     * Calculates the automatic target type from source/target products and
     * their effective SQLMODE profiles.
     */
    public static String mapDefaultType(String sourceDbType, String targetDbType,
                                        String ignoredTargetProductDbType, ColumnsInfo column,
                                        List<String> warnings) {
        return mapDefaultType(sourceDbType, targetDbType, sourceDbType,
                ignoredTargetProductDbType, column, warnings);
    }

    public static String mapDefaultType(String sourceDbType, String targetDbType,
                                        String sourceProductDbType,
                                        String targetProductDbType, ColumnsInfo column,
                                        List<String> warnings) {
        return TypeMappingResolver.mapDefaultType(sourceDbType, targetDbType,
                sourceProductDbType, targetProductDbType, column, warnings);
    }

    /**
     * Default used by the mapping table. GBase 8s mode mappings are type-level
     * rules, so simple type lengths and precision are omitted from the display.
     */
    public static String mapDefaultTypeForMappingTable(String sourceDbType,
                                                       String targetDbType,
                                                       String ignoredTargetProductDbType,
                                                       ColumnsInfo column,
                                                       List<String> warnings) {
        return mapDefaultTypeForMappingTable(sourceDbType, targetDbType, sourceDbType,
                ignoredTargetProductDbType, column, warnings);
    }

    public static String mapDefaultTypeForMappingTable(String sourceDbType,
                                                       String targetDbType,
                                                       String sourceProductDbType,
                                                       String targetProductDbType,
                                                       ColumnsInfo column,
                                                       List<String> warnings) {
        String mapped = mapDefaultType(sourceDbType, targetDbType,
                sourceProductDbType, targetProductDbType, column, warnings);
        return withoutSimpleTypeParameters(mapped);
    }

    private static String withoutSimpleTypeParameters(String mappedType) {
        if (mappedType == null || mappedType.startsWith("DATETIME ")
                || mappedType.startsWith("INTERVAL ")) {
            return mappedType;
        }
        int paren = mappedType.lastIndexOf('(');
        return paren > 0 && mappedType.endsWith(")")
                ? mappedType.substring(0, paren).trim()
                : mappedType;
    }

    /** 列名归一化：去首尾空白与包围引号（" / `）后转小写，用于主键列与列清单的名字比对。 */
    private static String normalizeColumnName(String name) {
        if (name == null) {
            return "";
        }
        String normalized = name.trim();
        if (normalized.length() >= 2
                && ((normalized.startsWith("\"") && normalized.endsWith("\""))
                || (normalized.startsWith("`") && normalized.endsWith("`")))) {
            normalized = normalized.substring(1, normalized.length() - 1).trim();
        }
        return normalized.toLowerCase(Locale.ROOT);
    }

    /**
     * 全局类型覆盖匹配：取列的源类型基名在 globalTypeOverrides 中大小写不敏感查找，
     * 先全串匹配（如 Informix 的 DATETIME YEAR TO SECOND），不匹配再退到第一个词。
     * 命中返回 trim 后的目标类型文本，未命中或覆盖值为空白返回 null。
     */
    private static String globalOverrideFor(Map<String, String> globalTypeOverrides, String colType) {
        if (globalTypeOverrides == null || globalTypeOverrides.isEmpty()) {
            return null;
        }
        String base = baseTypeName(colType);
        if (base.isEmpty()) {
            return null;
        }
        String hit = getIgnoreCase(globalTypeOverrides, base);
        if (hit == null) {
            int space = base.indexOf(' ');
            if (space > 0) {
                hit = getIgnoreCase(globalTypeOverrides, base.substring(0, space));
            }
        }
        return hit == null || hit.isBlank() ? null : hit.trim();
    }

    /** 源类型基名：大写、去 {@code (...)} 括号段、去 UNSIGNED/ZEROFILL/IDENTITY 等修饰词、trim。 */
    private static String baseTypeName(String colType) {
        return ColumnType.baseName(colType);
    }

    /** Map 按键大小写不敏感取值。 */
    private static String getIgnoreCase(Map<String, String> map, String key) {
        String exact = map.get(key);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** 字符/二进制列的有效长度：优先 typeP，其次 colLength。 */
    private static int charLen(ColumnsInfo column) {
        return ColumnType.of(column).length();
    }

    /**
     * 按迁移任务设置调整 CHAR/VARCHAR 类列长度。支持 *N、/N（向上取整）、+N、-N、
     * 直接输入正整数作为固定长度；N/A、空值或无法识别的值保持原长度。
     */
    public static Map<String, String> applyCharacterLengthChange(String sourceDbType,
                                                                 List<ColumnsInfo> columns,
                                                                 String change) {
        return applyCharacterLengthChange(sourceDbType, columns, change, "N/A");
    }

    /**
     * 调整字符列长度并应用最大长度上限。最大长度仅接受 N/A 或正整数。
     */
    public static Map<String, String> applyCharacterLengthChange(String sourceDbType,
                                                                 List<ColumnsInfo> columns,
                                                                 String change,
                                                                 String maxLength) {
        return applyCharacterLengthChange(sourceDbType, columns, change, maxLength,
                "N/A", false);
    }

    /**
     * 调整字符列长度并应用最大长度规则。超过最大长度且配置了替代类型时，
     * 返回列名到替代类型 DDL 的覆盖映射；替代类型可附加实际长度。
     */
    public static Map<String, String> applyCharacterLengthChange(
            String sourceDbType, List<ColumnsInfo> columns, String change,
            String maxLength, String overflowType, boolean includeOverflowLength) {
        return applyCharacterLengthChange(sourceDbType, columns, change,
                maxLength, overflowType, includeOverflowLength,
                maxLength, overflowType, includeOverflowLength);
    }

    public static Map<String, String> applyCharacterLengthChange(
            String sourceDbType, List<ColumnsInfo> columns, String change,
            String charMaxLength, String charOverflowType, boolean charIncludeLength,
            String varcharMaxLength, String varcharOverflowType,
            boolean varcharIncludeLength) {
        Map<String, String> overrides = new LinkedHashMap<>();
        if (columns == null || columns.isEmpty()) {
            return overrides;
        }
        String value = change == null ? "N/A" : change.trim().replace('×', '*').replace(" ", "");
        boolean adjustmentActive = !value.isBlank() && !"N/A".equalsIgnoreCase(value);
        char operator = adjustmentActive ? value.charAt(0) : 0;
        boolean multiply = operator == '*';
        boolean divide = operator == '/';
        boolean add = operator == '+';
        boolean subtract = operator == '-';
        String operand = adjustmentActive
                ? (multiply || divide || add || subtract ? value.substring(1) : value)
                : "";
        int number = 0;
        if (adjustmentActive) {
            try {
                number = Integer.parseInt(operand);
            } catch (NumberFormatException ignored) {
                adjustmentActive = false;
            }
            if (number <= 0) {
                adjustmentActive = false;
            }
        }
        CharacterLengthRule charRule =
                characterLengthRule(charMaxLength, charOverflowType, charIncludeLength);
        CharacterLengthRule varcharRule =
                characterLengthRule(varcharMaxLength, varcharOverflowType, varcharIncludeLength);
        if (!adjustmentActive && charRule.maximum() <= 0 && varcharRule.maximum() <= 0) {
            return overrides;
        }
        for (ColumnsInfo column : columns) {
            if (column == null) {
                continue;
            }
            GenericType type = normalize(sourceDbType, column);
            if (type != GenericType.CHAR && type != GenericType.VARCHAR) {
                continue;
            }
            CharacterLengthRule rule = type == GenericType.CHAR ? charRule : varcharRule;
            int current = charLen(column);
            if (current <= 0) {
                continue;
            }
            int adjusted = current;
            if (adjustmentActive) {
                if (multiply) {
                    long multiplied = (long) current * number;
                    adjusted = multiplied > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) multiplied;
                } else if (divide) {
                    adjusted = current / number + (current % number == 0 ? 0 : 1);
                } else if (add) {
                    long added = (long) current + number;
                    adjusted = added > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) added;
                } else if (subtract) {
                    adjusted = Math.max(1, current - number);
                } else {
                    adjusted = number;
                }
            }
            if (rule.maximum() > 0 && adjusted > rule.maximum()) {
                if (!rule.overflowType().isBlank()) {
                    String overrideDdl = rule.overflowType()
                            + (rule.includeLength() && rule.overflowType().indexOf('(') < 0
                            ? "(" + adjusted + ")" : "");
                    overrides.put(column.getColName(), overrideDdl);
                } else {
                    adjusted = rule.maximum();
                }
            }
            column.setTypeP(adjusted);
            column.setColLength(adjusted);
        }
        return overrides;
    }

    private record CharacterLengthRule(int maximum, String overflowType, boolean includeLength) {}

    private static CharacterLengthRule characterLengthRule(
            String maxLength, String overflowType, boolean includeLength) {
        int maximum = 0;
        String overflow = overflowType == null ? "" : overflowType.trim();
        if (overflow.equalsIgnoreCase("N/A")) {
            overflow = "";
        }
        if (maxLength != null && !maxLength.isBlank()
                && !"N/A".equalsIgnoreCase(maxLength.trim())) {
            try {
                maximum = Math.max(0, Integer.parseInt(maxLength.trim()));
            } catch (NumberFormatException ignored) {
                maximum = 0;
            }
        }
        return new CharacterLengthRule(maximum, overflow, includeLength);
    }

    /**
     * 生成目标平台的列类型 DDL 片段（含长度/精度）。
     * 无法精确映射时给出兜底类型并向 warnings 追加中文说明。
     *
     * @param targetDbType 目标平台 dbtype 字面量（ORACLE/MYSQL/...，忽略大小写）
     * @param type         归一化后的通用类型
     * @param column       源列元数据（取长度/精度用）
     * @param warnings     收集中文映射警告，可为空列表
     */
    public static String toTargetType(String targetDbType, GenericType type, ColumnsInfo column,
            List<String> warnings) {
        return TypeMappingResolver.toTargetType(targetDbType, type, column, warnings);
    }

    /**
     * Identifier text for a migration/paste INSERT. It must match the target
     * table DDL: MySQL uses lower-case backticks, real Oracle uses upper-case
     * double quotes, and other targets keep DDL's unquoted form.
     */
    public static String targetIdentifier(String name, String targetDbType,
                                          boolean mysqlQuoteIdentifiers,
                                          boolean oracleQuoteIdentifiers) {
        if (is(targetDbType, "MYSQL") && mysqlQuoteIdentifiers) {
            return quoteMysqlName(name);
        }
        if (is(targetDbType, "ORACLE") && oracleQuoteIdentifiers) {
            return quoteOracleName(name);
        }
        return name;
    }

    private static String escapeQuotes(String text) {
        return text.replace("'", "''");
    }

    /**
     * 处理列默认值：保留简单字面量、常见当前时间关键字和安全的函数/序列表达式。
     * 不安全的表达式（含分号、注释或括号/引号不平衡）会丢弃。
     *
     * @return 可直接拼进 DDL 的字面量文本，或 null 表示不输出 DEFAULT 子句
     */
    private static String mapDefault(String def, String sourceDbType, String targetDbType,
            String targetProductDbType, String sourceProductDbType, String col, GenericType gt,
            List<String> warnings) {
        if (def == null) {
            return null;
        }
        String d = def.replace("\\'", "'").trim()
                .replaceAll("(?i)^_(?:utf8mb4|utf8mb3|utf8|binary)(?=\\s*')", "")
                .replaceFirst("(?i)^(?:RMB|USD|EUR|JPY|HKD|GBP)\\s+(?=-?\\d)", "")
                .trim();
        int fnOpen = d.indexOf('(');
        if (fnOpen > 2 && d.charAt(0) == '"' && d.charAt(fnOpen - 1) == '"') {
            String fnName = d.substring(1, fnOpen - 1).trim().toLowerCase(Locale.ROOT);
            if (Set.of("sysdate", "systimestamp", "getdate", "now", "curdate", "curtime").contains(fnName)) {
                d = fnName + d.substring(fnOpen);
            }
        }
        if (d.isEmpty()) {
            return null;
        }
        if (is(sourceDbType, "SQLSERVER") || is(sourceProductDbType, "SQLSERVER")) {
            // SQLServer sys.default_constraints 文本常带外层括号，如 (1000)、(getdate())
            d = stripOuterDefaultParens(d);
        }
        if (d.matches("(?i)getdate\\s*\\(\\s*\\)")) {
            d = "CURRENT_TIMESTAMP";
        }
        if (gt == GenericType.BOOLEAN) {
            String bl = d.toLowerCase(Locale.ROOT);
            if (Set.of("'t'", "t", "'true'", "true", "'1'", "1").contains(bl)) {
                return isPostgresFamily(targetDbType) ? "TRUE" : "1";
            }
            if (Set.of("'f'", "f", "'false'", "false", "'0'", "0").contains(bl)) {
                return isPostgresFamily(targetDbType) ? "FALSE" : "0";
            }
        }
        if (d.matches("(?is)^\\(*\\s*text_date\\s*\\(.*\\)\\s*\\)*$")) {
            d = gt == GenericType.TIME ? "CURRENT_TIME" : "CURRENT_DATE";
        } else if (d.matches("(?is)^\\(*\\s*date\\s*\\(\\s*'now'\\s*\\)\\s*\\)*$")) {
            d = "CURRENT_DATE";
        } else if (d.matches("(?is)^\\(*\\s*time\\s*\\(\\s*'now'\\s*\\)\\s*\\)*$")) {
            d = "CURRENT_TIME";
        } else if (d.matches("(?is)^\\(*\\s*datetime\\s*\\(\\s*'now'\\s*\\)\\s*\\)*$")) {
            d = "CURRENT_TIMESTAMP";
        } else if (d.toLowerCase(Locale.ROOT).contains("'now'")
                && d.matches("(?is)^\\(*\\s*'now'\\s*(?:::text\\s*)?\\)*\\s*::\\s*time\\b.*$")) {
            d = "CURRENT_TIME";
        } else if (d.contains("::")) {
            d = DdlTextSupport.stripPostgresCasts(d).trim();
            String unwrapped = stripOuterDefaultParens(d).toLowerCase(Locale.ROOT);
            if ("'now'".equals(unwrapped)) {
                d = gt == GenericType.DATE ? "CURRENT_DATE"
                        : gt == GenericType.TIME ? "CURRENT_TIME" : "CURRENT_TIMESTAMP";
            } else {
                d = stripOuterDefaultParens(d);
            }
        }
        if (d.matches("(?i)^b'[01]'$")) {
            return d.endsWith("1'") ? "1" : "0";
        }
        // 纯数字（含负数、小数）
        if (d.matches("-?\\d+(\\.\\d+)?")) {
            return d;
        }
        String numExpr = tryEvaluateNumericDefault(d);
        if (numExpr != null) {
            return numExpr;
        }
        // 单引号字符串字面量：源元数据里已是合法 SQL 字面量（内部 '' 已转义），原样保留
        if (d.length() >= 2 && d.startsWith("'") && d.endsWith("'")) {
            String inner = d.substring(1, d.length() - 1);
            if (gt != null && inner.matches("-?\\d+(\\.\\d+)?")
                    && switch (gt) {
                        case TINYINT, SMALLINT, INTEGER, BIGINT, DECIMAL, FLOAT, DOUBLE -> true;
                        default -> false;
                    }) {
                return inner;
            }
            return d;
        }
        String upper = d.toUpperCase(Locale.ROOT);
        if ((is(targetProductDbType, "ORACLE") || is(targetDbType, "DAMENG"))
                && d.matches("(?i)NOW\\s*\\(\\s*\\d*\\s*\\)")) {
            return "LOCALTIMESTAMP";
        }
        String temporalDefault = TemporalDefaultSql.map(
                upper, targetDbType, targetProductDbType);
        if (temporalDefault != null) {
            return temporalDefault;
        }
        switch (upper) {
            case "NULL":
                return "NULL";
            case "TRUE":
            case "FALSE":
                // 仅 PostgreSQL 原生支持布尔字面量，其余目标映射为 1/0
                if (isPostgresFamily(targetDbType)) {
                    return upper;
                }
                return "TRUE".equals(upper) ? "1" : "0";
            default:
                if ((is(sourceDbType, "MYSQL") || is(sourceProductDbType, "MYSQL")
                        || isInformixFamily(sourceDbType) || isInformixFamily(sourceProductDbType))
                        && d.indexOf('(') < 0 && d.indexOf(')') < 0
                        && !d.matches("(?i).*\\.NEXTVAL$")) {
                    return "'" + d.replace("'", "''") + "'";
                }
                if (isOracleFamily(targetDbType)) {
                    d = DdlTextSupport.normalizeOracleTemporalKeywords(d);
                    if (isInformixFamily(sourceProductDbType) || isInformixFamily(sourceDbType)) {
                        d = DdlTextSupport.rewriteInformixCasts(d, targetDbType);
                    }
                    if (d.contains("(") && !d.matches(
                            "(?i)^(?:CURRENT_TIMESTAMP|SYSTIMESTAMP|LOCALTIMESTAMP)\\s*\\(\\s*\\d*\\s*\\)$")) {
                        warnings.add("列 " + col + " 的默认值 '" + def
                                + "' 含目标 Oracle 系不支持的函数调用，已丢弃");
                        return null;
                    }
                }
                if (!sameDefaultDialectFamily(sourceDbType, targetDbType)
                        && (is(targetDbType, "SQLSERVER") || is(targetDbType, "MYSQL"))
                        && (d.matches("(?is).*\\bSYSDATE\\b.*")
                            || d.matches("(?is).*\\bYEAR\\s+TO\\s+SECOND\\b.*")
                            || d.matches("(?is).*\\bTO_CHAR\\s*\\(.*"))) {
                    warnings.add("列 " + col + " 的默认值 '" + def
                            + "' 含目标平台不支持的日期/转换函数语法，已丢弃默认值");
                    return null;
                }
                if (isSafeDefaultExpression(d)) {
                    if (!sameDefaultDialectFamily(sourceDbType, targetDbType)) {
                        warnings.add("列 " + col + " 的默认值表达式 '" + def
                                + "' 已保留，请确认目标数据库支持");
                    }
                    if ((is(targetDbType, "MYSQL") || is(targetDbType, "SQLITE"))
                            && d.matches("(?is)^[A-Z_][A-Z0-9_$#.]*\\s*\\(.*\\)$")) {
                        return "(" + d + ")";
                    }
                    return d;
                }
                warnings.add("列 " + col + " 的默认值 '" + def + "' 不是简单字面量，已丢弃");
                return null;
        }
    }

    private static String adjustGbase8sDefault(String def, String typeSql, boolean mysqlMode,
                                              String targetMappingType, String col, List<String> warnings) {
        if (def == null || typeSql == null) return def;
        String t = def.trim();
        if (!mysqlMode) {
            // GBase 8S 非 MySQL 模式不接受括号包裹的 DEFAULT 表达式
            t = stripOuterDefaultParens(t);
        }
        java.util.regex.Matcher hexM = java.util.regex.Pattern
                .compile("(?i)^'?0x([0-9a-f]+)'?$").matcher(t);
        if (hexM.matches()) {
            if (mysqlMode) return "X'" + hexM.group(1) + "'";
            warnings.add("列 " + col + " 的二进制默认值 '" + def + "' 在 GBase 8S 非 MySQL 模式不支持，已省略默认值");
            return null;
        }
        if (t.matches("(?i)^X'[0-9a-f]+'$")) {
            if (mysqlMode) return t;
            warnings.add("列 " + col + " 的二进制默认值 '" + def + "' 在 GBase 8S 非 MySQL 模式不支持，已省略默认值");
            return null;
        }
        String bt = typeSql.trim().toUpperCase(Locale.ROOT);
        if (!mysqlMode && bt.startsWith("DATETIME") && t.startsWith("'") && t.endsWith("'")) {
            String inner = t.substring(1, t.length() - 1).trim();
            boolean fullDateTime = inner.matches("\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?");
            boolean timeOnly = inner.matches("\\d{1,2}:\\d{2}:\\d{2}(\\.\\d+)?");
            if (fullDateTime || timeOnly) {
                int fracN = 0;
                java.util.regex.Matcher fm = java.util.regex.Pattern
                        .compile("FRACTION\\s*\\(\\s*(\\d+)\\s*\\)").matcher(bt);
                if (fm.find()) fracN = Integer.parseInt(fm.group(1));
                String body = normalizeFractionDigits(inner, fracN);
                String qualifier = bt.substring("DATETIME".length()).trim();
                if ("ORACLE".equalsIgnoreCase(targetMappingType)) {
                    if (fullDateTime) return "TIMESTAMP '" + body + "'";
                    warnings.add("列 " + col + " 的纯时间字面量默认值 '" + def + "' 在 GBase 8S Oracle 模式 DATETIME 列不支持，已省略默认值");
                    return null;
                }
                return "DATETIME (" + body + ") " + qualifier;
            }
        }
        return t;
    }

    private static String normalizeFractionDigits(String timeText, int fracN) {
        int dot = timeText.indexOf('.');
        if (fracN <= 0) {
            return dot >= 0 ? timeText.substring(0, dot) : timeText;
        }
        String whole = dot >= 0 ? timeText.substring(0, dot) : timeText;
        String digits = dot >= 0 ? timeText.substring(dot + 1) : "";
        StringBuilder sb = new StringBuilder(fracN);
        for (int i = 0; i < fracN; i++) sb.append(i < digits.length() ? digits.charAt(i) : '0');
        return whole + "." + sb;
    }

    private static boolean isConstrainedColumn(String colName, List<String> pkCols,
                                               List<TableConstraint> constraints) {
        if (colName == null) return false;
        String clean = colName.replace("\"", "").replace("`", "").trim();
        if (pkCols != null) {
            for (String pk : pkCols) {
                if (pk != null && pk.replace("\"", "").replace("`", "").trim().equalsIgnoreCase(clean)) return true;
            }
        }
        if (constraints != null) {
            for (TableConstraint tc : constraints) {
                if (tc == null || tc.definition() == null
                        || !tc.definition().trim().toUpperCase(Locale.ROOT).startsWith("UNIQUE")) continue;
                String d = tc.definition();
                int o = d.indexOf('('), c = d.lastIndexOf(')');
                if (o >= 0 && c > o) {
                    for (String part : d.substring(o + 1, c).split(",")) {
                        String pc = part.replace("\"", "").replace("`", "").trim();
                        if (pc.equalsIgnoreCase(clean)) return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean customTypeSqlGuard(boolean preserve, boolean excluded, boolean whitelist,
                                              String lengthOverride, String globalOverride, boolean autoByType) {
        return preserve || excluded || whitelist || autoByType
                || (lengthOverride != null && !lengthOverride.isBlank()) || globalOverride != null;
    }

    private static boolean isPrimaryKeyColumn(String colName, List<String> primaryKeyColumns) {
        if (colName == null || primaryKeyColumns == null) return false;
        String clean = colName.replace("\"", "").replace("`", "").trim();
        for (String pk : primaryKeyColumns) {
            if (pk != null && pk.replace("\"", "").replace("`", "").trim().equalsIgnoreCase(clean)) return true;
        }
        return false;
    }

    private static String adjustOracleRawDefault(String def, String typeSql) {
        if (def == null || typeSql == null
                || !typeSql.trim().toUpperCase(Locale.ROOT).startsWith("RAW")) {
            return def;
        }
        String t = def.trim();
        String inner = t.startsWith("'") && t.endsWith("'") && t.length() >= 2
                ? t.substring(1, t.length() - 1) : t;
        String hex;
        if (inner.matches("(?i)^0x[0-9a-f]*$")) {
            hex = inner.substring(2);
        } else if (inner.matches("(?i)[0-9a-f]+")) {
            hex = inner;
        } else {
            StringBuilder sb = new StringBuilder();
            for (byte b : inner.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
                sb.append(String.format(Locale.ROOT, "%02X", b));
            }
            hex = sb.toString();
        }
        if (hex.isEmpty()) return def;
        if ((hex.length() & 1) != 0) hex = "0" + hex;
        return "'" + hex.toUpperCase(Locale.ROOT) + "'";
    }

    private static String applyMysqlUniquePrefixLengths(String definition, String sourceDbType,
                                                         List<ColumnsInfo> columns) {
        if (definition == null || !definition.trim().toUpperCase(Locale.ROOT).startsWith("UNIQUE")) {
            return definition;
        }
        int open = definition.indexOf('('), close = definition.lastIndexOf(')');
        if (open < 0 || close <= open) return definition;
        String inner = definition.substring(open + 1, close);
        String[] parts = inner.split(",");
        StringBuilder rebuilt = new StringBuilder();
        boolean changed = false;
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            String clean = p.replace("`", "").replace("\"", "").trim();
            String outPart = p;
            if (p.indexOf('(') < 0) {
                for (ColumnsInfo c : columns) {
                    if (c == null || c.getColName() == null || !c.getColName().equalsIgnoreCase(clean)) continue;
                    GenericType gt = normalize(sourceDbType, c);
                    if (gt == GenericType.TEXT || gt == GenericType.CLOB) {
                        outPart = "`" + clean + "`(191)";
                        changed = true;
                    }
                    break;
                }
            }
            if (i > 0) rebuilt.append(", ");
            rebuilt.append(outPart);
        }
        if (!changed) return definition;
        return definition.substring(0, open + 1) + rebuilt + definition.substring(close);
    }

    private static String tryEvaluateNumericDefault(String d) {
        if (d == null || d.length() > 200 || !d.matches("[0-9+\\-*/.()\\s]+")
                || d.chars().noneMatch(c -> c == '+' || c == '*' || c == '/')) {
            return null;
        }
        try {
            int[] idx = {0};
            java.math.BigDecimal val = parseAddSub(d, idx);
            return idx[0] == d.length() ? val.stripTrailingZeros().toPlainString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static java.math.BigDecimal parseAddSub(String s, int[] idx) {
        java.math.BigDecimal v = parseMulDiv(s, idx);
        while (idx[0] < s.length()) {
            skipWs(s, idx);
            if (idx[0] >= s.length()) break;
            char op = s.charAt(idx[0]);
            if (op != '+' && op != '-') break;
            idx[0]++;
            java.math.BigDecimal rhs = parseMulDiv(s, idx);
            v = op == '+' ? v.add(rhs) : v.subtract(rhs);
        }
        return v;
    }

    private static java.math.BigDecimal parseMulDiv(String s, int[] idx) {
        java.math.BigDecimal v = parseUnary(s, idx);
        while (true) {
            skipWs(s, idx);
            if (idx[0] >= s.length()) break;
            char op = s.charAt(idx[0]);
            if (op != '*' && op != '/') break;
            idx[0]++;
            java.math.BigDecimal rhs = parseUnary(s, idx);
            v = op == '*' ? v.multiply(rhs) : v.divide(rhs, 10, java.math.RoundingMode.HALF_UP);
        }
        return v;
    }

    private static java.math.BigDecimal parseUnary(String s, int[] idx) {
        skipWs(s, idx);
        if (idx[0] < s.length() && (s.charAt(idx[0]) == '+' || s.charAt(idx[0]) == '-')) {
            boolean neg = s.charAt(idx[0]++) == '-';
            java.math.BigDecimal v = parseUnary(s, idx);
            return neg ? v.negate() : v;
        }
        if (idx[0] < s.length() && s.charAt(idx[0]) == '(') {
            idx[0]++;
            java.math.BigDecimal v = parseAddSub(s, idx);
            skipWs(s, idx);
            if (idx[0] >= s.length() || s.charAt(idx[0]) != ')') throw new IllegalArgumentException("unbalanced");
            idx[0]++;
            return v;
        }
        int start = idx[0];
        while (idx[0] < s.length() && (Character.isDigit(s.charAt(idx[0])) || s.charAt(idx[0]) == '.')) idx[0]++;
        if (start == idx[0]) throw new IllegalArgumentException("num expected");
        return new java.math.BigDecimal(s.substring(start, idx[0]));
    }

    private static void skipWs(String s, int[] idx) {
        while (idx[0] < s.length() && Character.isWhitespace(s.charAt(idx[0]))) idx[0]++;
    }

    private static String stripOuterDefaultParens(String s) {
        String t = s == null ? "" : s.trim();
        while (t.length() > 2 && t.startsWith("(") && t.endsWith(")")) {
            int depth = 0;
            boolean ok = true;
            for (int i = 0; i < t.length(); i++) {
                char c = t.charAt(i);
                if (c == '(') depth++;
                else if (c == ')' && --depth == 0 && i < t.length() - 1) { ok = false; break; }
            }
            if (!ok || depth != 0) break;
            t = t.substring(1, t.length() - 1).trim();
        }
        return t;
    }

    private static String adjustMysqlDefault(String def, String typeSql) {
        if (def == null || typeSql == null) return def;
        String baseType = typeSql.trim().toUpperCase(Locale.ROOT)
                .replace(" UNSIGNED", "").split("[\\s(]", 2)[0];
        if (def.matches("(?i)CURRENT_DATE|CURRENT_TIME")) {
            return "(" + def + ")";
        }
        if ("DATE".equals(baseType) && def.matches("(?i)CURRENT_TIMESTAMP.*")) {
            return "(CURRENT_DATE)";
        }
        if ("TIME".equals(baseType) && def.matches("(?i)CURRENT_TIMESTAMP.*")) {
            return "(CURRENT_TIME)";
        }
        if (("TIMESTAMP".equals(baseType) || "DATETIME".equals(baseType))
                && def.matches("(?i)CURRENT_TIMESTAMP\\s*(\\(\\s*\\d*\\s*\\))?")) {
            // MySQL 要求 CURRENT_TIMESTAMP 的小数秒精度与 DATETIME(p)/TIMESTAMP(p) 列精度一致
            int colScale = 0;
            int open = typeSql.indexOf('('), close = typeSql.lastIndexOf(')');
            if (open >= 0 && close > open) {
                try { colScale = Integer.parseInt(typeSql.substring(open + 1, close).trim()); }
                catch (NumberFormatException ignored) { }
            }
            colScale = Math.min(Math.max(colScale, 0), 6);
            return colScale > 0 ? "CURRENT_TIMESTAMP(" + colScale + ")" : "CURRENT_TIMESTAMP";
        }
        if (!"TIMESTAMP".equals(baseType) && !"DATETIME".equals(baseType)
                && def.matches("(?i)CURRENT_TIMESTAMP\\s*(\\(\\s*\\d+\\s*\\))?")) {
            String inner = def.matches("(?i).*\\(.*") ? def.replaceAll("\\(\\s*\\d+\\s*\\)", "") : def;
            return "(" + inner.trim() + ")";
        }
        boolean textOrBlob = switch (baseType) {
            case "TINYTEXT", "TEXT", "MEDIUMTEXT", "LONGTEXT", "TINYBLOB", "BLOB",
                    "MEDIUMBLOB", "LONGBLOB", "JSON" -> true;
            default -> false;
        };
        boolean literal = def.startsWith("'") && def.endsWith("'")
                || def.matches("-?\\d+(\\.\\d+)?");
        if (textOrBlob && literal) {
            return "(" + def + ")";
        }
        return def;
    }

    /** 判断是否是可安全拼接到列定义中的函数/序列默认表达式。 */
    private static boolean isSafeDefaultExpression(String expression) {
        if (expression == null || expression.isBlank()
                || expression.contains(";")
                || expression.contains("--")
                || expression.contains("/*")
                || expression.contains("*/")) {
            return false;
        }
        if (expression.matches("(?i)^[A-Z_][A-Z0-9_$#]*(\\.[A-Z_][A-Z0-9_$#]*)*\\.NEXTVAL$")) {
            return true;
        }
        if (expression.matches("(?i)^NEXT\\s+VALUE\\s+FOR\\s+[A-Z_][A-Z0-9_$#.]*$")) {
            return true;
        }
        int depth = 0;
        boolean singleQuoted = false;
        boolean doubleQuoted = false;
        boolean hasParenthesis = false;
        for (int i = 0; i < expression.length(); i++) {
            char ch = expression.charAt(i);
            if (ch == '\'' && !doubleQuoted) {
                if (singleQuoted && i + 1 < expression.length()
                        && expression.charAt(i + 1) == '\'') {
                    i++;
                } else {
                    singleQuoted = !singleQuoted;
                }
                continue;
            }
            if (ch == '"' && !singleQuoted) {
                if (doubleQuoted && i + 1 < expression.length()
                        && expression.charAt(i + 1) == '"') {
                    i++;
                } else {
                    doubleQuoted = !doubleQuoted;
                }
                continue;
            }
            if (singleQuoted || doubleQuoted) {
                continue;
            }
            if (ch == '(') {
                hasParenthesis = true;
                depth++;
            } else if (ch == ')' && --depth < 0) {
                return false;
            }
        }
        return hasParenthesis && !singleQuoted && !doubleQuoted && depth == 0;
    }

    private static boolean sameDefaultDialectFamily(String sourceDbType, String targetDbType) {
        if (is(sourceDbType, targetDbType)) {
            return true;
        }
        return (isOracleFamily(sourceDbType) && isOracleFamily(targetDbType))
                || (isPostgresFamily(sourceDbType) && isPostgresFamily(targetDbType))
                || (isInformixFamily(sourceDbType) && isInformixFamily(targetDbType));
    }

    /**
     * 生成目标方言建表脚本：CREATE TABLE（列、NOT NULL、简单字面量默认值、自增、
     * 内联 PRIMARY KEY）+ 按目标方言语法的表/列注释语句。
     * 多条语句用 ";\n" 分隔、以 ";" 结尾；不支持的特性跳过并向 warnings 追加中文说明。
     *
     * <p>表名/列名按元数据原样输出，不加引号。本方法不感知源平台，
     * 列类型按源平台未知做归一化（见类 Javadoc）。</p>
     *
     * @param targetDbType      目标平台 dbtype 字面量
     * @param tableName         目标表名
     * @param columns           列元数据列表
     * @param primaryKeyColumns 主键列名列表，可为 null/空
     * @param tableComment      表注释，可为 null/空
     * @param warnings          收集中文警告
     */
    public static String buildCreateTableScript(String targetDbType, String tableName,
            List<ColumnsInfo> columns, List<String> primaryKeyColumns, String tableComment,
            List<String> warnings) {
        return buildCreateTableScript(null, targetDbType, tableName, columns, primaryKeyColumns,
                tableComment, warnings);
    }

    /**
     * 源平台感知版本：与 {@link #buildCreateTableScript(String, String, List, List, String, List)}
     * 相同，但列类型归一化使用源平台语义（例如 Oracle/Dameng 的 DATE 含时分秒，
     * 归一为 DATETIME 而非 DATE，避免迁移到仅有日期语义的类型时丢失时间部分）。
     *
     * @param sourceDbType      源平台 dbtype 字面量，可为 null（等同不感知源平台）
     */
    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, null);
    }

    /**
     * 源平台感知的任务级类型映射版本。
     */
    /**
     * 源平台感知 + 任务级类型映射版本。类型文本优先级：
     * 用户类型覆盖（按源类型基名大小写不敏感匹配）&gt; 默认归一化/映射。
     * 全局命中同样跳过归一化/类型映射（含 SERIAL 替换），warnings 追加
     * 「列 x 使用全局自定义目标类型 …」。
     *
     * @param globalTypeOverrides 全局类型映射（源类型基名 → 目标类型文本），可为 null/空
     */
    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides, false);
    }

    /**
     * 完整版本。{@code mysqlQuoteIdentifiers} 仅在目标为 MYSQL 时生效：
     * 表名/列名/主键列名统一转小写并用反引号包裹，供 GBase 8S mysql 模式等
     * MySQL 方言目标的粘贴建表转换使用。
     */
    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides,
                mysqlQuoteIdentifiers, is(targetDbType, "ORACLE"));
    }

    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides,
                mysqlQuoteIdentifiers, oracleQuoteIdentifiers, List.of());
    }

    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers, List<TableConstraint> tableConstraints) {
        // 多语句用 ";\n" 分隔，整体以 ";" 结尾
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides,
                mysqlQuoteIdentifiers, oracleQuoteIdentifiers, tableConstraints,
                sourceDbType, targetDbType);
    }

    /**
     * Product-aware version used when SQLMODE differs from the actual database product.
     * GBase 8s stores large objects as BYTE/TEXT even when Oracle syntax is selected.
     */
    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers, List<TableConstraint> tableConstraints,
            String targetProductDbType) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides,
                mysqlQuoteIdentifiers, oracleQuoteIdentifiers, tableConstraints,
                sourceDbType, targetProductDbType);
    }

    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers, List<TableConstraint> tableConstraints,
            String sourceProductDbType, String targetProductDbType) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides,
                mysqlQuoteIdentifiers, oracleQuoteIdentifiers, tableConstraints,
                sourceProductDbType, targetProductDbType, false);
    }

    /**
     * Same as the product-aware overload, but can preserve the source column
     * type declarations while still generating target DDL syntax and
     * constraints. Used when the migration mapping list is empty.
     */
    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers, List<TableConstraint> tableConstraints,
            String sourceProductDbType, String targetProductDbType,
            boolean preserveSourceTypes) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides,
                mysqlQuoteIdentifiers, oracleQuoteIdentifiers, tableConstraints,
                sourceProductDbType, targetProductDbType, preserveSourceTypes, Set.of());
    }

    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers, List<TableConstraint> tableConstraints,
            String sourceProductDbType, String targetProductDbType,
            boolean preserveSourceTypes, Set<String> excludedSourceTypes) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides,
                mysqlQuoteIdentifiers, oracleQuoteIdentifiers, tableConstraints,
                sourceProductDbType, targetProductDbType, preserveSourceTypes,
                excludedSourceTypes, Map.of());
    }

    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers, List<TableConstraint> tableConstraints,
            String sourceProductDbType, String targetProductDbType,
            boolean preserveSourceTypes, Set<String> excludedSourceTypes,
            Map<String, String> columnTargetTypeOverrides) {
        return String.join(";\n", buildStatements(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides,
                mysqlQuoteIdentifiers, oracleQuoteIdentifiers,
                true, new ArrayList<>(), tableConstraints,
                sourceProductDbType, targetProductDbType, preserveSourceTypes,
                excludedSourceTypes, columnTargetTypeOverrides)) + ";";
    }

    /**
     * 拆分版本：供"结构→数据→约束→…→注释"分阶段迁移使用。返回裸建表语句
     * （主键不内联），主键 ALTER 放入 constraintStatements（数据装载后执行），
     * 注释语句放入 commentStatements（最后执行）。
     * SQLITE 目标不支持 ALTER 加主键，仍内联到建表语句（constraintStatements 为空）。
     */
    public static DecomposedTableDdl buildCreateTableScriptDecomposed(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides) {
        return buildCreateTableScriptDecomposed(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides,
                sourceDbType, targetDbType);
    }

    public static DecomposedTableDdl buildCreateTableScriptDecomposed(String sourceDbType,
            String targetDbType, String tableName, List<ColumnsInfo> columns,
            List<String> primaryKeyColumns, String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides,
            String targetProductDbType) {
        return buildCreateTableScriptDecomposed(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides,
                sourceDbType, targetProductDbType);
    }

    public static DecomposedTableDdl buildCreateTableScriptDecomposed(String sourceDbType,
            String targetDbType, String tableName, List<ColumnsInfo> columns,
            List<String> primaryKeyColumns, String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides,
            String sourceProductDbType, String targetProductDbType) {
        List<String> pkStatements = new ArrayList<>();
        List<String> statements = buildStatements(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, globalTypeOverrides,
                false, is(targetDbType, "ORACLE"), false, pkStatements, List.of(),
                sourceProductDbType, targetProductDbType, false, Set.of(), Map.of());
        String createTable = statements.get(0) + ";";
        List<String> constraintStatements = new ArrayList<>();
        for (String pk : pkStatements) {
            constraintStatements.add(pk + ";");
        }
        List<String> commentStatements = new ArrayList<>();
        for (int i = 1; i < statements.size(); i++) {
            commentStatements.add(statements.get(i) + ";");
        }
        return new DecomposedTableDdl(createTable, constraintStatements, commentStatements);
    }

    /** 拆分后的建表脚本：createTable 为裸表；constraintStatements 为数据装载后补的约束；commentStatements 为最后执行的注释。 */
    public record DecomposedTableDdl(String createTable, List<String> constraintStatements,
                                     List<String> commentStatements) {
    }

    private static List<String> buildStatements(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers, boolean inlinePrimaryKey, List<String> pkOut,
            List<TableConstraint> tableConstraints,
            String sourceProductDbType, String targetProductDbType,
            boolean preserveSourceTypes, Set<String> excludedSourceTypes,
            Map<String, String> columnTargetTypeOverrides) {
        boolean mysql = is(targetDbType, "MYSQL");
        boolean pg = isPostgresFamily(targetDbType);
        boolean postgresProduct = isPostgresFamily(targetProductDbType);
        boolean oracleFamily = isOracleFamily(targetDbType);
        boolean informixFamily = isInformixFamily(targetDbType);
        boolean sqlite = is(targetDbType, "SQLITE");
        boolean ansi = !(mysql || pg || oracleFamily || informixFamily || sqlite);
        boolean sqlserverTarget = is(targetDbType, "SQLSERVER");
        boolean quoteMysqlIdentifiers = mysql && mysqlQuoteIdentifiers;
        boolean oracleTarget = is(targetDbType, "ORACLE");
        boolean quoteOracleIdentifiers = oracleQuoteIdentifiers && oracleTarget;
        String outputTableName = oracleTarget
                ? (quoteOracleIdentifiers ? quoteOracleName(tableName) : unquotedOracleName(tableName))
                : quoteMysqlIdentifiers ? quoteMysqlName(tableName)
                : sqlserverTarget ? quoteSqlServerName(tableName) : tableName;
        if (ansi && !sqlserverTarget && !is(targetDbType, "GENERAL JDBC")) {
            warnings.add("未知目标平台 " + targetDbType + "，按 ANSI 近似语法生成建表脚本");
        }

        // 主键列防御性过滤：仅保留列清单中真实存在的列（大小写/引号不敏感），输出以列清单原名为准；
        // 元数据查询异常时不会生成引用不存在列的非法 PRIMARY KEY
        if (primaryKeyColumns != null && !primaryKeyColumns.isEmpty()) {
            List<String> existingPk = new ArrayList<>();
            for (String pkColumn : primaryKeyColumns) {
                String wanted = normalizeColumnName(pkColumn);
                if (wanted.isEmpty()) {
                    continue;
                }
                for (ColumnsInfo column : columns) {
                    if (column != null && wanted.equals(normalizeColumnName(column.getColName()))) {
                        existingPk.add(column.getColName());
                        break;
                    }
                }
            }
            primaryKeyColumns = existingPk;
        }

        List<TableConstraint> effectiveConstraints = new ArrayList<>();
        if (tableConstraints != null) {
            for (TableConstraint constraint : tableConstraints) {
                if (constraint == null || !constraint.hasDefinition()) {
                    continue;
                }
                if (isRedundantNotNullCheck(
                        constraint.definition(), columns, primaryKeyColumns)) {
                    continue;
                }
                effectiveConstraints.add(constraint);
            }
        }
        effectiveConstraints.sort(java.util.Comparator.comparingInt(
                TypeMapper::tableConstraintOrder));

        List<String> lines = new ArrayList<>();
        List<ColumnsInfo> commentedColumns = new ArrayList<>();
        for (ColumnsInfo column : columns) {
            String col = colName(column);
            String outputCol = oracleTarget
                    ? (quoteOracleIdentifiers ? quoteOracleName(col) : unquotedOracleName(col))
                    : quoteMysqlIdentifiers ? quoteMysqlName(col)
                    : sqlserverTarget ? quoteSqlServerName(col) : col;
            GenericType gt = normalize(sourceDbType, column);
            boolean auto = column.isIsAutoincrement();
            String globalOverride =
                    globalOverrideFor(globalTypeOverrides, column.getColType());

            // 自增列的类型替换（PG / Informix 系用 SERIAL 系列类型；GBase 8S MySQL 模式用 INT/BIGINT AUTO_INCREMENT，
            // 因为该模式的 SERIAL 关键字对应 BIGINT 自增而非 INT 自增）
            String typeSql;
            boolean autoHandledByType = false;
            boolean unmappedInWhitelist = !preserveSourceTypes
                    && globalTypeOverrides != null
                    && !globalTypeOverrides.isEmpty()
                    && globalOverride == null;
            boolean excludedSourceType = excludedSourceTypes != null
                    && excludedSourceTypes.contains(
                    ColumnType.baseName(column.getColType()));
            String lengthOverride = columnTargetTypeOverrides == null
                    ? null : columnTargetTypeOverrides.get(column.getColName());
            if (preserveSourceTypes || excludedSourceType || unmappedInWhitelist) {
                typeSql = sourceTypeDeclaration(column);
            } else if (lengthOverride != null && !lengthOverride.isBlank()) {
                typeSql = lengthOverride;
                warnings.add("列 " + col + " 超出最大长度，按界面规则使用目标类型 " + typeSql);
            } else if (globalOverride != null) {
                // 全局自定义目标类型：原样使用，跳过归一化/类型映射（含 SERIAL 替换）
                typeSql = globalOverride;
                warnings.add("列 " + col + " 使用全局自定义目标类型 " + typeSql);
            } else if (auto && is(targetProductDbType, "GBASE 8S") && mysql) {
                if (gt == GenericType.BIGINT) {
                    typeSql = "BIGINT AUTO_INCREMENT";
                    autoHandledByType = true;
                } else if (gt == GenericType.INTEGER || gt == GenericType.TINYINT
                        || gt == GenericType.SMALLINT) {
                    typeSql = "INT AUTO_INCREMENT";
                    autoHandledByType = true;
                } else {
                    warnings.add("列 " + col + " 标记为自增但不是整型，已按普通列处理");
                    typeSql = mapDefaultType(sourceDbType, targetDbType,
                            sourceProductDbType, targetProductDbType, column, warnings);
                }
            } else if (auto && is(targetProductDbType, "GBASE 8C")) {
                // GBase 8C A 模式不支持 IDENTITY 子句与 AUTO_INCREMENT，用 SERIAL/BIGSERIAL（允许显式值装载）
                if (gt == GenericType.BIGINT) {
                    typeSql = "BIGSERIAL";
                    autoHandledByType = true;
                } else if (gt == GenericType.INTEGER || gt == GenericType.TINYINT
                        || gt == GenericType.SMALLINT) {
                    typeSql = "SERIAL";
                    autoHandledByType = true;
                } else {
                    warnings.add("列 " + col + " 标记为自增但不是整型，已按普通列处理");
                    typeSql = mapDefaultType(sourceDbType, targetDbType,
                            sourceProductDbType, targetProductDbType, column, warnings);
                }
            } else if (auto && (pg || informixFamily || is(targetProductDbType, "GBASE 8S")
                    || is(targetProductDbType, "INFORMIX"))) {
                if (gt == GenericType.INTEGER) {
                    typeSql = "SERIAL";
                    autoHandledByType = true;
                } else if (gt == GenericType.BIGINT) {
                    typeSql = "BIGSERIAL";
                    autoHandledByType = true;
                } else {
                    warnings.add("列 " + col + " 标记为自增但不是整型，"
                            + targetDbType.toUpperCase(Locale.ROOT)
                            + " 仅整型支持 SERIAL，已按普通列处理");
                    typeSql = toTargetType(targetDbType, gt, column, warnings);
                }
            } else {
                typeSql = mapDefaultType(sourceDbType, targetDbType,
                        sourceProductDbType, targetProductDbType, column, warnings);
            }
            if (!customTypeSqlGuard(preserveSourceTypes, excludedSourceType, unmappedInWhitelist,
                    lengthOverride, globalOverride, autoHandledByType)
                    && is(targetDbType, "DB2") && gt == GenericType.BOOLEAN) {
                typeSql = "SMALLINT";
            }
            if (mysql && typeSql != null
                    && !typeSql.toUpperCase(Locale.ROOT).contains("UNSIGNED")
                    && sourceColumnIsUnsigned(column)) {
                typeSql = typeSql + " UNSIGNED";
            }

            String generationExpression = column.getGenerationExpression();
            if ((generationExpression == null || generationExpression.isBlank())
                    && com.dbboys.service.GeneratedColumnPolicy.isGeneratedColumn(column)) {
                generationExpression = column.getColDef();
            }
            boolean generated = generationExpression != null
                    && !generationExpression.isBlank();
            String renderedExpression = null;
            if (generated) {
                renderedExpression = rewriteGenerationExpressionForTarget(
                        generationExpression.trim(), sourceDbType, targetDbType,
                        quoteMysqlIdentifiers, quoteOracleIdentifiers, targetProductDbType,
                        sourceProductDbType);
                if (oracleTarget) {
                    typeSql = widenOracleGeneratedType(typeSql, renderedExpression, col, warnings);
                }
            }
            boolean damengTarget = is(targetDbType, "DAMENG") || is(targetProductDbType, "DAMENG");
            boolean kingbaseTarget = is(targetDbType, "ORACLE") && is(targetProductDbType, "KINGBASE");
            boolean customTypeSql = preserveSourceTypes || excludedSourceType || unmappedInWhitelist
                    || (lengthOverride != null && !lengthOverride.isBlank())
                    || globalOverride != null || autoHandledByType;
            boolean mysqlIntSource = TypeFamily.of(sourceDbType) == TypeFamily.MYSQL
                    || TypeFamily.of(sourceProductDbType) == TypeFamily.MYSQL;
            if (!generated && !customTypeSql && typeSql != null
                    && isConstrainedColumn(column.getColName(), primaryKeyColumns, effectiveConstraints)) {
                String tType = typeSql.trim().toUpperCase(Locale.ROOT);
                if (oracleFamily && tType.startsWith("CLOB")) {
                    typeSql = "VARCHAR2(255)";
                } else if (is(targetDbType, "DB2") && tType.startsWith("CLOB")) {
                    typeSql = "VARCHAR(255)";
                } else if ((isInformixFamily(targetDbType) || is(targetProductDbType, "GBASE 8S"))
                        && !mysql && (tType.startsWith("CLOB") || tType.startsWith("TEXT"))) {
                    typeSql = "VARCHAR(255)";
                }
            }
            if (!generated && !customTypeSql && kingbaseTarget && typeSql != null
                    && typeSql.trim().toUpperCase(Locale.ROOT).startsWith("RAW")) {
                typeSql = "BYTEA";
            }
            if (!generated && !customTypeSql && typeSql != null
                    && is(targetProductDbType, "GBASE 8S") && is(targetDbType, "ORACLE")
                    && !is(sourceProductDbType, "ORACLE") && !is(sourceDbType, "ORACLE")
                    && typeSql.trim().toUpperCase(Locale.ROOT).startsWith("RAW")) {
                String trimmed = typeSql.trim();
                String rest = trimmed.length() > 3 ? trimmed.substring(3).trim() : "";
                typeSql = rest.startsWith("(") ? "VARBINARY" + rest : "VARBINARY(16)";
            }
            if (!generated && typeSql != null) {
                String tt = typeSql.trim().toUpperCase(Locale.ROOT);
                if (damengTarget && (tt.equals("JSON") || tt.equals("JSONB"))) {
                    typeSql = "CLOB";
                } else if ((isInformixFamily(targetDbType) || is(targetProductDbType, "GBASE 8S"))
                        && !is(targetDbType, "MYSQL") && tt.contains("WITH TIME ZONE")) {
                    typeSql = "DATETIME YEAR TO FRACTION(3)";
                }
            }
            boolean nativeIntTarget = damengTarget || kingbaseTarget
                    || is(targetProductDbType, "GBASE 8S");
            String sourceBaseName = ColumnType.baseName(column.getColType());
            boolean integerSourceBase = switch (sourceBaseName) {
                case "TINYINT", "SMALLINT", "MEDIUMINT", "INT", "INTEGER", "BIGINT" -> true;
                default -> false;
            };
            if (!generated && !customTypeSql && !autoHandledByType && nativeIntTarget
                    && (auto || integerSourceBase)) {
                String baseInt = sourceBaseName;
                boolean unsign = mysqlIntSource && sourceColumnIsUnsigned(column);
                switch (gt) {
                    case BIGINT -> typeSql = "BIGINT";
                    case INTEGER -> typeSql = unsign && ("INT".equals(baseInt) || "INTEGER".equals(baseInt))
                            ? "BIGINT" : "INT";
                    case TINYINT, SMALLINT -> typeSql = unsign && "SMALLINT".equals(baseInt)
                            ? "INT" : "SMALLINT";
                    default -> { }
                }
                if (unsign && "BIGINT".equals(baseInt)) {
                    typeSql = is(targetProductDbType, "GBASE 8S") ? "DECIMAL(20,0)" : "NUMBER(20)";
                }
                if (!autoHandledByType && auto && gt != GenericType.BIGINT
                        && gt != GenericType.INTEGER && gt != GenericType.TINYINT && gt != GenericType.SMALLINT) {
                    typeSql = "INT";
                }
            }
            boolean sqlserverGenerated = generated && is(targetDbType, "SQLSERVER");
            StringBuilder line = new StringBuilder("  " + outputCol
                    + (sqlserverGenerated ? "" : " " + typeSql));
            if (generated) {
                if (sqlserverGenerated) {
                    // SQL Server 计算列语法为 name AS (expr)，不允许类型名或 GENERATED ALWAYS/VIRTUAL 关键字
                    line.append(" AS (").append(renderedExpression).append(")");
                    if ("STORED".equalsIgnoreCase(column.getGenerationStorage())) {
                        line.append(" PERSISTED");
                    }
                } else {
                    line.append(" GENERATED ALWAYS AS (").append(renderedExpression).append(")");
                    String storage = column.getGenerationStorage();
                    boolean pgNativeProduct = is(targetProductDbType, "POSTGRESQL")
                            || (targetProductDbType == null && is(targetDbType, "POSTGRESQL"));
                    if (oracleFamily || is(targetDbType, "DB2") || isInformixFamily(targetDbType)) {
                        // Oracle 19c / DB2 / GBase 8s 仅接受不带 STORED 关键字的裸生成列定义
                    } else if (pgNativeProduct) {
                        line.append(" STORED");
                    } else if (!postgresProduct
                            && ("STORED".equalsIgnoreCase(storage) || "VIRTUAL".equalsIgnoreCase(storage))) {
                        line.append(' ').append(storage.toUpperCase(Locale.ROOT));
                    }
                }
            } else if (!auto) {
                String def = mapDefault(column.getColDef(), sourceDbType, targetDbType,
                        targetProductDbType, sourceProductDbType, col, gt, warnings);
                if (def != null && typeSql != null) {
                    String bt = typeSql.trim().toUpperCase(Locale.ROOT);
                    boolean informixTarget = isInformixFamily(targetDbType)
                            || (is(targetProductDbType, "GBASE 8S") && !mysql);
                    if ((informixTarget && (bt.startsWith("BYTE") || bt.startsWith("BLOB") || bt.startsWith("TEXT")))
                            || (is(targetDbType, "DB2") && bt.startsWith("BLOB"))) {
                        warnings.add("列 " + col + " 的 BLOB/TEXT 默认值 '" + def + "' 在目标不支持非空默认值，已丢弃");
                        def = null;
                    } else if (informixTarget && bt.startsWith("BOOLEAN")) {
                        if (def.matches("(?i)'?(1|t|true)'?")) def = "'t'";
                        else if (def.matches("(?i)'?(0|f|false)'?")) def = "'f'";
                    } else if (informixTarget && bt.startsWith("DATETIME")
                            && def.matches("(?i)TODAY|CURRENT_DATE")) {
                        def = "CURRENT YEAR TO SECOND";
                    } else if (informixTarget && bt.startsWith("DATE") && !bt.startsWith("DATETIME")
                            && def.matches("(?i)CURRENT YEAR TO.*")) {
                        def = "TODAY";
                    } else if (is(targetDbType, "DB2") && def.equals("CURRENT_DATE") && bt.startsWith("TIMESTAMP")) {
                        def = "CURRENT_TIMESTAMP";
                    } else if (informixTarget && def.matches("(?i)^'?0x[0-9a-f]+'?$")) {
                        warnings.add("列 " + col + " 的十六进制二进制默认值 '" + def + "' 在目标不兼容，已丢弃");
                        def = null;
                    }
                }
                if (mysql) def = adjustMysqlDefault(def, typeSql);
                if (oracleFamily) def = adjustOracleRawDefault(def, typeSql);
                if (def != null && typeSql != null
                        && typeSql.trim().toUpperCase(Locale.ROOT).startsWith("CLOB")
                        && !(def.startsWith("'") && def.endsWith("'"))) {
                    warnings.add("列 " + col + " 的 CLOB 默认值 '" + def + "' 在目标非字符串默认中不支持，已丢弃");
                    def = null;
                }
                if ((isInformixFamily(targetDbType)
                        || (is(targetProductDbType, "GBASE 8S") && !mysql))
                        && def != null && typeSql != null
                        && def.matches("(?i)CURRENT YEAR TO SECOND")) {
                    java.util.regex.Matcher fm = java.util.regex.Pattern
                            .compile("FRACTION\\s*\\(\\s*(\\d+)\\s*\\)", java.util.regex.Pattern.CASE_INSENSITIVE)
                            .matcher(typeSql);
                    if (fm.find()) def = "CURRENT YEAR TO FRACTION(" + fm.group(1) + ")";
                }
                if (is(targetProductDbType, "GBASE 8S")) {
                    def = adjustGbase8sDefault(def, typeSql, mysql, targetDbType, col, warnings);
                }
                boolean physicalOracle = is(targetProductDbType, "ORACLE")
                        || ((targetProductDbType == null || targetProductDbType.isBlank())
                        && is(targetDbType, "ORACLE"));
                if (physicalOracle && def != null) {
                    String unwrapped = stripOuterDefaultParens(def.trim());
                    String btu = typeSql.trim().toUpperCase(Locale.ROOT);
                    if ((btu.startsWith("DATE") || btu.startsWith("TIMESTAMP"))
                            && unwrapped.matches("'\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}(\\.\\d+)?'")) {
                        def = "TIMESTAMP " + unwrapped;
                    }
                }
                if (def != null) {
                    line.append(" DEFAULT ").append(def);
                }
            }

            // 自增子句（类型替换已处理的除外）。Oracle 系的 IDENTITY 是列定义子句，
            // 语法上必须位于 NOT NULL 约束之前（NOT NULL 在前会报 ORA-00922），故提前拼接
            boolean kingbaseIdentity = !generated && auto && !autoHandledByType && kingbaseTarget;
            boolean oracleIdentity = !generated && auto && !autoHandledByType && oracleFamily
                    && !damengTarget && !kingbaseTarget;
            boolean damengIdentity = !generated && auto && !autoHandledByType && damengTarget;
            if (kingbaseIdentity) {
                line.append(" GENERATED BY DEFAULT AS IDENTITY");
            } else if (damengIdentity) {
                line.append(" IDENTITY(1,1)");
            } else if (oracleIdentity) {
                line.append(" GENERATED BY DEFAULT ON NULL AS IDENTITY");
            }
            if (!column.isIsNullable() || isPrimaryKeyColumn(column.getColName(), primaryKeyColumns)) {
                line.append(" NOT NULL");
            }
            if (!generated && auto && !autoHandledByType && !oracleIdentity
                    && !damengIdentity && !kingbaseIdentity) {
                if (mysql) {
                    line.append(" AUTO_INCREMENT");
                } else if (sqlite) {
                    warnings.add("列 " + col + " 标记为自增，但 SQLITE 仅 INTEGER PRIMARY KEY 列"
                            + " 支持自增，已跳过自增设置");
                } else {
                    warnings.add("列 " + col + " 标记为自增，目标平台 "
                            + (targetDbType == null ? "?" : targetDbType.toUpperCase(Locale.ROOT))
                            + " 不支持/不适用自增子句，已跳过");
                }
            }

            // MySQL 列注释内联
            if (mysql && column.getColComm() != null && !column.getColComm().isEmpty()) {
                line.append(" COMMENT '").append(escapeQuotes(column.getColComm())).append("'");
            }
            if (column.getColComm() != null && !column.getColComm().isEmpty()) {
                commentedColumns.add(column);
            }
            lines.add(line.toString());
        }

        // 主键：内联到建表语句，或输出为独立 ALTER 供数据装载后补建
        if (primaryKeyColumns != null && !primaryKeyColumns.isEmpty()) {
            List<String> outputPk = oracleTarget
                    ? primaryKeyColumns.stream()
                    .map(quoteOracleIdentifiers ? TypeMapper::quoteOracleName
                            : TypeMapper::unquotedOracleName).toList()
                    : quoteMysqlIdentifiers
                    ? primaryKeyColumns.stream().map(TypeMapper::quoteMysqlName).toList()
                    : sqlserverTarget
                    ? primaryKeyColumns.stream().map(TypeMapper::quoteSqlServerName).toList()
                    : primaryKeyColumns;
            // SQLITE 不支持 ALTER 加主键，只能内联
            if (inlinePrimaryKey || sqlite) {
                lines.add("  PRIMARY KEY (" + String.join(", ", outputPk) + ")");
            } else {
                pkOut.add(buildAddPrimaryKeySql(targetDbType, outputTableName, outputPk));
            }
        }

        boolean db2Target = is(targetDbType, "DB2");
        List<String> db2NullableUniqueIndexes = new ArrayList<>();
        int db2UniqueSeq = 0;
        for (TableConstraint constraint : effectiveConstraints) {
            String definition = rewriteConstraintDefinitionForTarget(
                    constraint.definition(), sourceDbType, targetDbType,
                    quoteMysqlIdentifiers, quoteOracleIdentifiers);
            if (is(targetDbType, "GBASE 8S") && definition != null) {
                // GBase 8S GBase 模式表级约束不接受前导 CONSTRAINT name，名称在定义后（此处直接省略非 PK 约束名）
                definition = definition.replaceFirst(
                        "(?i)^\\s*CONSTRAINT\\s+(?:\"[^\"]+\"|`[^`]+`|\\S+)\\s+", "");
            }
            if (mysql) definition = applyMysqlUniquePrefixLengths(definition, sourceDbType, columns);
            if (db2Target && isNullableUniqueDefinition(definition, columns)) {
                // DB2 唯一约束要求列 NOT NULL（否则 SQLCODE=-542）；可空列改用唯一索引表达
                String idxName = constraint.name() != null && !constraint.name().isBlank()
                        ? constraint.name()
                        : "UK_" + db2UniqueSeq + "_" + Math.abs(definition.hashCode() % 100000);
                db2UniqueSeq++;
                int open = definition.indexOf('('), close = definition.lastIndexOf(')');
                String colsSql = open >= 0 && close > open
                        ? definition.substring(open + 1, close).trim() : "";
                db2NullableUniqueIndexes.add("CREATE UNIQUE INDEX "
                        + formatDb2Identifier(idxName) + " ON " + outputTableName
                        + " (" + colsSql + ")");
                continue;
            }
            lines.add("  " + definition);
        }

        StringBuilder create = new StringBuilder();
        create.append("CREATE TABLE ").append(outputTableName).append(" (\n");
        create.append(String.join(",\n", lines));
        create.append("\n)");
        // MySQL 表注释跟在表选项里
        if (mysql && tableComment != null && !tableComment.isEmpty()) {
            create.append(" COMMENT='").append(escapeQuotes(tableComment)).append("'");
        }
        List<String> statements = new ArrayList<>();
        statements.add(create.toString());
        statements.addAll(db2NullableUniqueIndexes);

        boolean hasTableComment = tableComment != null && !tableComment.isEmpty();
        boolean hasAnyComment = hasTableComment || !commentedColumns.isEmpty();
        if (hasAnyComment) {
            // GBase 8S 支持 COMMENT ON TABLE/COLUMN（gbase/oracle 模式）；INFORMIX 不支持
            boolean gbase8s = is(targetDbType, "GBASE 8S");
            if (oracleFamily || pg || gbase8s) {
                // Oracle/Dameng/PostgreSQL/GBase 8S：独立 COMMENT ON 语句
                if (hasTableComment) {
                    statements.add("COMMENT ON TABLE " + outputTableName + " IS '"
                            + escapeQuotes(tableComment) + "'");
                }
                for (ColumnsInfo c : commentedColumns) {
                    statements.add("COMMENT ON COLUMN " + outputTableName + "."
                            + (oracleTarget
                            ? (quoteOracleIdentifiers ? quoteOracleName(c.getColName())
                            : unquotedOracleName(c.getColName()))
                            : quoteMysqlIdentifiers ? quoteMysqlName(c.getColName()) : c.getColName())
                            + " IS '" + escapeQuotes(c.getColComm()) + "'");
                }
            } else if (!mysql) {
                // INFORMIX / SQLITE / GENERAL JDBC 不支持注释语法
                warnings.add("目标平台 "
                        + (targetDbType == null ? "?" : targetDbType.toUpperCase(Locale.ROOT))
                        + " 不支持表/列注释语法，注释已跳过");
            }
        }

        return statements;
    }

    private static boolean sourceColumnIsUnsigned(ColumnsInfo column) {
        String type = column == null ? null : column.getColType();
        return type != null
                && type.toUpperCase(Locale.ROOT).replaceAll("\\s+", " ")
                .contains("UNSIGNED");
    }

    /**
     * Reconstructs the source declaration when the user configured an empty
     * mapping list. Type names stay unchanged; only metadata length/precision
     * parameters are restored.
     */
    private static String sourceTypeDeclaration(ColumnsInfo column) {
        if (column == null || column.getColType() == null
                || column.getColType().isBlank()) {
            return "";
        }
        String raw = column.getColType().trim();
        if (raw.indexOf('(') >= 0) {
            return raw;
        }
        ColumnType type = ColumnType.of(column);
        int length = type.length();
        int precision = type.precision();
        int scale = type.scale();
        return switch (type.base()) {
            case "CHAR", "NCHAR", "VARCHAR", "VARCHAR2", "NVARCHAR", "NVARCHAR2",
                    "LVARCHAR", "RAW", "BINARY", "VARBINARY" ->
                    length > 0 ? raw + "(" + length + ")" : raw;
            case "NUMBER", "DECIMAL", "NUMERIC" ->
                    precision > 0
                            ? raw + "(" + precision + "," + Math.max(scale, 0) + ")"
                            : raw;
            case "FLOAT" -> precision > 0 ? raw + "(" + precision + ")" : raw;
            case "TIMESTAMP" -> scale > 0 ? raw + "(" + scale + ")" : raw;
            default -> raw;
        };
    }

    /** 数据装载后补主键的 ALTER 语句：Informix 系需要 ADD CONSTRAINT 前缀，其余按标准 ADD PRIMARY KEY。 */
    private static String buildAddPrimaryKeySql(String targetDbType, String tableName, List<String> pkColumns) {
        String cols = String.join(", ", pkColumns);
        if (isInformixFamily(targetDbType)) {
            return "ALTER TABLE " + tableName + " ADD CONSTRAINT PRIMARY KEY (" + cols + ")";
        }
        return "ALTER TABLE " + tableName + " ADD PRIMARY KEY (" + cols + ")";
    }

    /** 生成列 CAST 到 VARCHAR2(n) 时，列声明长度不能小于 n，否则 Oracle 建表报 ORA-12899。 */
    static String widenOracleGeneratedType(String typeSql, String renderedExpression,
                                           String colName, List<String> warnings) {
        if (typeSql == null || renderedExpression == null) {
            return typeSql;
        }
        java.util.regex.Matcher typeMatcher = java.util.regex.Pattern
                .compile("(?i)^(CHAR|VARCHAR2)\\s*\\(\\s*(\\d+)\\s*\\)$")
                .matcher(typeSql.trim());
        if (!typeMatcher.matches()) {
            return typeSql;
        }
        int declared = Integer.parseInt(typeMatcher.group(2));
        java.util.regex.Matcher castMatcher = java.util.regex.Pattern
                .compile("(?i)\\bAS\\s+VARCHAR2\\s*\\(\\s*(\\d+)\\s*\\)")
                .matcher(renderedExpression);
        int required = declared;
        while (castMatcher.find()) {
            required = Math.max(required, Integer.parseInt(castMatcher.group(1)));
        }
        int effective = Math.min(required, 4000);
        if (effective <= declared) {
            return typeSql;
        }
        warnings.add("列 " + colName + " 生成表达式长度为 " + effective
                + "，超过声明长度 " + declared + "，已改为 VARCHAR2(" + effective + ")");
        return "VARCHAR2(" + effective + ")";
    }

    /** Converts identifier quoting inside generated expressions to the target dialect. */
    private static String rewriteGenerationExpressionForTarget(
            String expression,
            String sourceDbType,
            String targetDbType,
            boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers,
            String targetProductDbType,
            String sourceProductDbType) {
        if (expression == null || expression.isBlank()) {
            return "";
        }
        boolean mysqlTarget = is(targetDbType, "MYSQL");
        boolean actualMysqlTarget = targetProductDbType == null || targetProductDbType.isBlank()
                ? mysqlTarget : is(targetProductDbType, "MYSQL");
        if (!actualMysqlTarget) {
            // MySQL 元数据返回的表达式含 \' 转义（如 _utf8mb4\'...\'），非 MySQL 目标统一为标准单引号
            expression = expression.replace("\\'", "'");
        }
        boolean oracleTarget = is(targetDbType, "ORACLE");
        boolean sourceMysql = is(sourceDbType, "MYSQL");
        boolean sourceSqlserver = is(sourceDbType, "SQLSERVER");
        StringBuilder result = new StringBuilder(expression.length());
        for (int i = 0; i < expression.length();) {
            char ch = expression.charAt(i);
            if (ch == '\'') {
                int end = scanSqlQuoted(expression, i, '\'');
                result.append(expression, i, end);
                i = end;
                continue;
            }
            if (ch == '-' && i + 1 < expression.length()
                    && expression.charAt(i + 1) == '-') {
                int end = expression.indexOf('\n', i + 2);
                end = end < 0 ? expression.length() : end + 1;
                result.append(expression, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && i + 1 < expression.length()
                    && expression.charAt(i + 1) == '*') {
                int end = expression.indexOf("*/", i + 2);
                end = end < 0 ? expression.length() : end + 2;
                result.append(expression, i, end);
                i = end;
                continue;
            }
            boolean doubleQuotedIdentifier = ch == '"' && !sourceMysql;
            boolean identifierQuote = ch == '`' || doubleQuotedIdentifier
                    || (ch == '[' && sourceSqlserver);
            if (!actualMysqlTarget && ch == '_') {
                // MySQL 字符集前缀 _utf8mb3'...'/_utf8mb4'...'：非 MySQL 目标不支持，去掉前缀保留字符串
                int end = i + 1;
                while (end < expression.length() && Character.isLetterOrDigit(expression.charAt(end))) {
                    end++;
                }
                if (end > i + 1 && end < expression.length() && expression.charAt(end) == '\'') {
                    i = end;
                    continue;
                }
            }
            if (identifierQuote) {
                int end = scanExpressionIdentifier(expression, i, ch);
                if (end > i + 1 && end <= expression.length()
                        && expression.charAt(end - 1) == (ch == '[' ? ']' : ch)) {
                    String identifier = unescapeExpressionIdentifier(
                            expression.substring(i + 1, end - 1), ch);
                    result.append(renderExpressionIdentifier(
                            identifier, mysqlTarget, oracleTarget,
                            mysqlQuoteIdentifiers, oracleQuoteIdentifiers));
                    i = end;
                    continue;
                }
            }
            result.append(ch);
            i++;
        }
        String rewritten = result.toString();
        if (oracleTarget) {
            rewritten = DdlTextSupport.normalizeOracleTemporalKeywords(rewritten);
            if (isInformixFamily(sourceProductDbType) || isInformixFamily(sourceDbType)) {
                rewritten = DdlTextSupport.rewriteInformixCasts(rewritten, targetDbType);
            }
        }
        return rewritten;
    }

    private static int scanExpressionIdentifier(String text, int start, char quote) {
        if (quote == '[') {
            int i = start + 1;
            while (i < text.length()) {
                if (text.charAt(i) == ']') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == ']') {
                        i += 2;
                        continue;
                    }
                    return i + 1;
                }
                i++;
            }
            return text.length();
        }
        return scanSqlQuoted(text, start, quote);
    }

    private static String unescapeExpressionIdentifier(String identifier, char quote) {
        if (quote == '[') {
            return identifier.replace("]]", "]");
        }
        return identifier.replace(String.valueOf(quote) + quote, String.valueOf(quote));
    }

    private static String renderExpressionIdentifier(String identifier,
                                                     boolean mysqlTarget,
                                                     boolean oracleTarget,
                                                     boolean mysqlQuoteIdentifiers,
                                                     boolean oracleQuoteIdentifiers) {
        if (mysqlTarget) {
            return mysqlQuoteIdentifiers ? quoteMysqlName(identifier) : identifier;
        }
        if (oracleTarget) {
            return oracleQuoteIdentifiers
                    ? quoteOracleName(identifier) : unquotedOracleName(identifier);
        }
        return identifier;
    }

    /**
     * Constraint definitions for MySQL always use lower-case backticked
     * identifiers, regardless of the source product. GBase 8s/Informix keep
     * their existing double-quote removal behavior.
     */
    private static boolean isNullableUniqueDefinition(String definition, List<ColumnsInfo> columns) {
        if (definition == null || columns == null) return false;
        String trimmed = definition.trim();
        if (!trimmed.toUpperCase(Locale.ROOT).startsWith("UNIQUE")) return false;
        int open = trimmed.indexOf('('), close = trimmed.lastIndexOf(')');
        if (open < 0 || close <= open) return false;
        for (String part : trimmed.substring(open + 1, close).split(",")) {
            String col = part.replace("`", "").replace("\"", "").replace("[", "").replace("]", "").trim();
            for (ColumnsInfo ci : columns) {
                if (ci != null && ci.getColName() != null && ci.getColName().equalsIgnoreCase(col)) {
                    if (ci.isIsNullable()) return true;
                }
            }
        }
        return false;
    }

    private static String formatDb2Identifier(String name) {
        String v = name == null ? "" : name.trim();
        return v.matches("[A-Za-z_$#][A-Za-z0-9_$#]*") ? v
                : "\"" + v.replace("\"", "\"\"") + "\"";
    }

    private static String rewriteConstraintDefinitionForTarget(
            String definition, String sourceDbType, String targetDbType,
            boolean mysqlQuoteIdentifiers, boolean oracleQuoteIdentifiers) {
        if (definition == null || definition.isBlank()) {
            return definition;
        }
        if (!isPostgresFamily(targetDbType)) {
            definition = DdlTextSupport.stripPostgresCasts(definition);
        }
        boolean mysqlTarget = is(targetDbType, "MYSQL");
        boolean oracleTarget = is(targetDbType, "ORACLE") || is(targetDbType, "DAMENG");
        boolean gbaseTarget = isInformixFamily(targetDbType);
        if (isPostgresFamily(targetDbType)) {
            return definition.indexOf('`') >= 0
                    ? rewriteConstraintIdentifiers(definition, ConstraintIdentifierStyle.PG_BARE)
                    : definition;
        }
        if (is(targetDbType, "DB2")) {
            return rewriteConstraintIdentifiers(definition, ConstraintIdentifierStyle.UNQUOTED);
        }
        if (is(targetDbType, "SQLSERVER")) {
            return rewriteConstraintIdentifiers(definition, ConstraintIdentifierStyle.SQLSERVER_BRACKET);
        }
        if (is(targetDbType, "SQLITE")) {
            return definition.indexOf('`') >= 0 || definition.indexOf('"') >= 0
                    ? rewriteConstraintIdentifiers(definition, ConstraintIdentifierStyle.SQLITE_QUOTED)
                    : definition;
        }
        if (!mysqlTarget && !oracleTarget && !gbaseTarget) {
            return definition;
        }
        if (mysqlTarget) {
            return mysqlQuoteIdentifiers
                    ? rewriteConstraintIdentifiers(
                            definition, ConstraintIdentifierStyle.MYSQL)
                    : definition;
        }
        if (oracleTarget) {
            return rewriteConstraintIdentifiers(
                    definition, oracleQuoteIdentifiers
                            ? ConstraintIdentifierStyle.ORACLE_QUOTED
                            : ConstraintIdentifierStyle.UNQUOTED);
        }
        if (gbaseTarget && definition.indexOf('`') >= 0) {
            return rewriteConstraintIdentifiers(definition, ConstraintIdentifierStyle.PG_BARE);
        }
        if (isInformixFamily(sourceDbType)) {
            return definition;
        }
        StringBuilder result = new StringBuilder(definition.length());
        for (int i = 0; i < definition.length();) {
            char ch = definition.charAt(i);
            if (ch == '\'') {
                int end = i + 1;
                while (end < definition.length()) {
                    if (definition.charAt(end) == '\'') {
                        if (end + 1 < definition.length() && definition.charAt(end + 1) == '\'') {
                            end += 2;
                            continue;
                        }
                        end++;
                        break;
                    }
                    end++;
                }
                result.append(definition, i, end);
                i = end;
                continue;
            }
            if (ch == '"') {
                StringBuilder identifier = new StringBuilder();
                int end = i + 1;
                boolean closed = false;
                while (end < definition.length()) {
                    char current = definition.charAt(end);
                    if (current == '"') {
                        if (end + 1 < definition.length() && definition.charAt(end + 1) == '"') {
                            identifier.append('"');
                            end += 2;
                            continue;
                        }
                        end++;
                        closed = true;
                        break;
                    }
                    identifier.append(current);
                    end++;
                }
                if (closed) {
                    if (mysqlTarget) {
                        result.append('`')
                                .append(identifier.toString().toLowerCase(Locale.ROOT)
                                        .replace("`", "``"))
                                .append('`');
                    } else {
                        result.append(identifier);
                    }
                    i = end;
                    continue;
                }
            }
            result.append(ch);
            i++;
        }
        return result.toString();
    }

    /**
     * Normalizes SQL identifiers inside a constraint definition. MySQL uses
     * lower-case backticks; Oracle-compatible targets use upper-case double
     * quotes. Keywords, function names, literals and operators stay unchanged.
     */
    private enum ConstraintIdentifierStyle {
        MYSQL,
        ORACLE_QUOTED,
        UNQUOTED,
        PG_BARE,
        SQLITE_QUOTED,
        SQLSERVER_BRACKET
    }

    private static String rewriteConstraintIdentifiers(
            String definition, ConstraintIdentifierStyle style) {
        StringBuilder result = new StringBuilder(definition.length());
        for (int i = 0; i < definition.length();) {
            char ch = definition.charAt(i);
            if (ch == '\'') {
                int end = scanSqlQuoted(definition, i, '\'');
                result.append(definition, i, end);
                i = end;
                continue;
            }
            if (ch == '-' && i + 1 < definition.length()
                    && definition.charAt(i + 1) == '-') {
                int end = definition.indexOf('\n', i + 2);
                end = end < 0 ? definition.length() : end + 1;
                result.append(definition, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && i + 1 < definition.length()
                    && definition.charAt(i + 1) == '*') {
                int end = definition.indexOf("*/", i + 2);
                end = end < 0 ? definition.length() : end + 2;
                result.append(definition, i, end);
                i = end;
                continue;
            }
            if (ch == '"' || ch == '`') {
                int end = scanSqlQuoted(definition, i, ch);
                String identifier = definition.substring(
                                i + 1, Math.max(i + 1, end - 1))
                        .replace(ch == '"' ? "\"\"" : "``", String.valueOf(ch));
                result.append(quoteConstraintIdentifier(identifier, style));
                i = end;
                continue;
            }
            if (ch == '[') {
                int end = definition.indexOf(']', i + 1);
                end = end < 0 ? definition.length() : end + 1;
                String identifier = definition.substring(
                                i + 1, Math.max(i + 1, end - 1))
                        .replace("]]", "]");
                result.append(quoteConstraintIdentifier(identifier, style));
                i = end;
                continue;
            }
            if (isSqlIdentifierStart(ch)) {
                int end = scanSqlWord(definition, i);
                String word = definition.substring(i, end);
                int next = skipSqlWhitespace(definition, end);
                if (word.length() == 1 && "NXBnxb".indexOf(word.charAt(0)) >= 0
                        && next < definition.length() && definition.charAt(next) == '\'') {
                    result.append(word);
                    i = end;
                    continue;
                }
                if (next < definition.length() && definition.charAt(next) == '(') {
                    result.append(word);
                    i = end;
                    continue;
                }
                if (MYSQL_CONSTRAINT_KEYWORDS.contains(
                        word.toUpperCase(Locale.ROOT))) {
                    result.append(word);
                    i = end;
                    continue;
                }
                if (next < definition.length() && definition.charAt(next) == '.') {
                    int cursor = next;
                    StringBuilder path = new StringBuilder(word);
                    while (cursor < definition.length()
                            && definition.charAt(cursor) == '.') {
                        int partStart = skipSqlWhitespace(definition, cursor + 1);
                        if (partStart >= definition.length()
                                || !isSqlIdentifierStart(definition.charAt(partStart))) {
                            break;
                        }
                        int partEnd = scanSqlWord(definition, partStart);
                        path.append('.').append(definition, partStart, partEnd);
                        cursor = partEnd;
                        int nextDot = skipSqlWhitespace(definition, cursor);
                        if (nextDot < definition.length()
                                && definition.charAt(nextDot) == '.') {
                            cursor = nextDot;
                            continue;
                        }
                        cursor = partEnd;
                        break;
                    }
                    result.append(quoteConstraintIdentifier(path.toString(), style));
                    i = cursor;
                    continue;
                }
                result.append(quoteConstraintIdentifier(word, style));
                i = end;
                continue;
            }
            result.append(ch);
            i++;
        }
        return result.toString();
    }

    private static String quoteConstraintIdentifier(String identifier,
                                                    ConstraintIdentifierStyle style) {
        return switch (style) {
            case MYSQL -> quoteMysqlName(identifier);
            case ORACLE_QUOTED -> quoteOracleName(identifier);
            case UNQUOTED -> identifier.toUpperCase(Locale.ROOT);
            case PG_BARE -> identifier.toLowerCase(Locale.ROOT);
            case SQLITE_QUOTED -> "\"" + identifier.replace("\"", "\"\"") + "\"";
            case SQLSERVER_BRACKET -> quoteSqlServerName(identifier);
        };
    }

    private static int scanSqlQuoted(String text, int start, char quote) {
        int i = start + 1;
        while (i < text.length()) {
            if (text.charAt(i) == quote) {
                if (i + 1 < text.length() && text.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return text.length();
    }

    private static boolean isSqlIdentifierStart(char ch) {
        return Character.isLetter(ch) || ch == '_' || ch == '$';
    }

    private static int scanSqlWord(String text, int start) {
        int i = start;
        while (i < text.length()) {
            char ch = text.charAt(i);
            if (!Character.isLetterOrDigit(ch) && ch != '_' && ch != '$') {
                break;
            }
            i++;
        }
        return i;
    }

    private static int skipSqlWhitespace(String text, int start) {
        int i = start;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    /** 建表定义中的约束顺序：PRIMARY KEY -> UNIQUE -> CHECK。 */
    private static int tableConstraintOrder(TableConstraint constraint) {
        String definition = constraint == null || constraint.definition() == null
                ? "" : constraint.definition().trim().toUpperCase(Locale.ROOT);
        if (definition.startsWith("PRIMARY")) {
            return 0;
        }
        if (definition.startsWith("UNIQUE")) {
            return 1;
        }
        if (definition.startsWith("CHECK")) {
            return 2;
        }
        return 3;
    }

    private static boolean isRedundantNotNullCheck(String definition,
                                                    List<ColumnsInfo> columns,
                                                    List<String> primaryKeyColumns) {
        String expression = definition == null ? "" : definition.trim();
        if (expression.regionMatches(true, 0, "CHECK", 0, 5)) {
            expression = expression.substring(5).trim();
        }
        while (expression.length() >= 2 && expression.startsWith("(")
                && expression.endsWith(")")) {
            expression = expression.substring(1, expression.length() - 1).trim();
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
                        "(?is)^(.+?)\\s+IS\\s+NOT\\s+NULL$")
                .matcher(expression);
        if (!matcher.matches()) {
            return false;
        }
        String wanted = normalizeConstraintColumn(matcher.group(1));
        if (wanted.isEmpty()) {
            return false;
        }
        if (primaryKeyColumns != null) {
            for (String primaryKey : primaryKeyColumns) {
                if (wanted.equals(normalizeConstraintColumn(primaryKey))) {
                    return true;
                }
            }
        }
        if (columns != null) {
            for (ColumnsInfo column : columns) {
                if (column != null && !column.isIsNullable()
                        && wanted.equals(normalizeConstraintColumn(column.getColName()))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String normalizeConstraintColumn(String column) {
        String value = column == null ? "" : column.trim();
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"')
                    || (first == '`' && last == '`')
                    || (first == '[' && last == ']')) {
                value = value.substring(1, value.length() - 1)
                        .replace("\"\"", "\"").replace("``", "`").replace("]]", "]")
                        .trim();
            }
        }
        int dot = value.lastIndexOf('.');
        if (dot >= 0) {
            value = value.substring(dot + 1).trim();
        }
        return value.toLowerCase(Locale.ROOT);
    }

    /** MySQL 目标标识符：去掉已有引号后整体小写，每个点分段用反引号包裹。 */
    /** SQL Server 方括号引用标识符（自动剥离已有引号并转义右括号）。 */
    public static String quoteSqlServerName(String name) {
        String v = name == null ? "" : name.trim();
        if (v.length() >= 2 && v.startsWith("[") && v.endsWith("]")) {
            return v;
        }
        if (v.length() >= 2 && v.startsWith("`") && v.endsWith("`")) {
            v = v.substring(1, v.length() - 1);
        }
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1).replace("\"\"", "\"");
        }
        return "[" + v.replace("]", "]]") + "]";
    }

    private static String quoteMysqlName(String name) {
        if (name == null || name.isBlank()) {
            return name == null ? "" : name;
        }
        String normalized = name.trim()
                .replace("`", "")
                .replace("\"", "")
                .replace("]", "")
                .replace("[", "");
        String[] parts = normalized.split("\\.");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('.');
            }
            sb.append('`').append(parts[i].toLowerCase(Locale.ROOT)).append('`');
        }
        return sb.toString();
    }

    /** Oracle 目标标识符：保留点分段，统一大写并使用双引号。 */
    private static String quoteOracleName(String name) {
        if (name == null || name.isBlank()) {
            return name == null ? "" : name;
        }
        String normalized = name.trim()
                .replace("`", "")
                .replace("\"", "")
                .replace("]", "")
                .replace("[", "");
        String[] parts = normalized.split("\\.");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('.');
            }
            sb.append('"').append(parts[i].toUpperCase(Locale.ROOT).replace("\"", "\"\""))
                    .append('"');
        }
        return sb.toString();
    }

    private static String unquotedOracleName(String name) {
        if (name == null || name.isBlank()) {
            return name == null ? "" : name;
        }
        return name.trim()
                .replace("`", "")
                .replace("\"", "")
                .replace("]", "")
                .replace("[", "")
                .toUpperCase(Locale.ROOT);
    }
}
