package com.dbboys.service.migration;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.TableConstraint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
 */
public final class TypeMapper {

    /** 归一化后的通用列类型。 */
    public enum GenericType {
        TINYINT, SMALLINT, INTEGER, BIGINT, DECIMAL, FLOAT, DOUBLE,
        CHAR, VARCHAR, TEXT, CLOB, DATE, TIME, DATETIME, TIMESTAMP,
        BINARY, BLOB, BOOLEAN, JSON, OTHER
    }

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
        return is(dbType, "ORACLE") || is(dbType, "DAMENG");
    }

    /** PostgreSQL 系：POSTGRESQL / KINGBASE / GBASE 8C / OPENGAUSS（类型语义一致，均兼容 PG）。 */
    private static boolean isPostgresFamily(String dbType) {
        return is(dbType, "POSTGRESQL") || is(dbType, "KINGBASE") || is(dbType, "GBASE 8C")
                || is(dbType, "OPENGAUSS");
    }

    /** Informix 系：GBASE 8S / INFORMIX（LVARCHAR、DATETIME 限定词、BYTE/TEXT 一致）。 */
    private static boolean isInformixFamily(String dbType) {
        return is(dbType, "GBASE 8S") || is(dbType, "INFORMIX");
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
        String raw = column == null ? null : column.getColType();
        if (raw == null || raw.trim().isEmpty()) {
            return GenericType.OTHER;
        }
        String t = raw.trim().toUpperCase(Locale.ROOT);
        // 去掉 (n) / (p,s) 后缀
        int paren = t.indexOf('(');
        if (paren >= 0) {
            t = t.substring(0, paren).trim();
        }
        // 去掉 MySQL 的 UNSIGNED / ZEROFILL 修饰
        t = t.replace(" UNSIGNED", "").replace(" ZEROFILL", "").trim();

        // 带限定词的类型先按前缀判断（如 DATETIME YEAR TO SECOND、TIMESTAMP WITH TIME ZONE）
        if (t.startsWith("DATETIME")) {
            return GenericType.DATETIME;
        }
        if (t.startsWith("TIMESTAMP")) {
            return GenericType.TIMESTAMP;
        }
        if (t.startsWith("TIME")) {
            return GenericType.TIME; // 含 TIME WITH TIME ZONE / TIMETZ
        }
        if (t.startsWith("INTERVAL")) {
            return GenericType.OTHER;
        }
        // 多词类型名
        if (t.equals("CHARACTER VARYING")) {
            return GenericType.VARCHAR;
        }
        if (t.equals("DOUBLE PRECISION")) {
            return GenericType.DOUBLE;
        }

        int p = column.getTypeP();
        int s = column.getTypeS();

        switch (t) {
            // ---- 整型 ----
            case "TINYINT":
                return GenericType.TINYINT;
            case "SMALLINT":
            case "INT2":
            case "YEAR":
                return GenericType.SMALLINT;
            case "INT":
            case "INTEGER":
            case "INT4":
            case "MEDIUMINT":
            case "SERIAL":
                return GenericType.INTEGER;
            case "BIGINT":
            case "INT8":
            case "BIGSERIAL":
            case "SERIAL8":
                return GenericType.BIGINT;
            case "NUMBER":
                // Oracle/Dameng NUMBER：按精度/小数位推断整数级别
                if (s > 0) {
                    return GenericType.DECIMAL;
                }
                if (p > 0 && p <= 4) {
                    return GenericType.SMALLINT;
                }
                if (p > 0 && p <= 9) {
                    return GenericType.INTEGER;
                }
                if (p > 0 && p <= 18) {
                    return GenericType.BIGINT;
                }
                return GenericType.DECIMAL; // 更大或精度未知(0)时按 DECIMAL 兜底
            case "DECIMAL":
            case "NUMERIC":
            case "MONEY":
                return GenericType.DECIMAL;
            // ---- 浮点 ----
            case "REAL":
            case "SMALLFLOAT":
            case "FLOAT4":
            case "BINARY_FLOAT":
                return GenericType.FLOAT;
            case "FLOAT":
            case "DOUBLE":
            case "FLOAT8":
            case "BINARY_DOUBLE":
                return GenericType.DOUBLE;
            // ---- 字符 ----
            case "CHAR":
            case "NCHAR":
            case "BPCHAR":
            case "CHARACTER":
                return GenericType.CHAR;
            case "VARCHAR":
            case "VARCHAR2":
            case "NVARCHAR":
            case "NVARCHAR2":
            case "LVARCHAR":
                return GenericType.VARCHAR;
            case "TEXT": // 含 Informix TEXT
            case "TINYTEXT":
            case "MEDIUMTEXT":
            case "LONGTEXT":
                return GenericType.TEXT;
            case "CLOB":
            case "NCLOB":
            case "LONG":
                return GenericType.CLOB;
            // ---- 日期时间 ----
            case "DATE":
                // Oracle/Dameng 的 DATE 含时分秒，归一为 DATETIME
                return isOracleFamily(sourceDbType) ? GenericType.DATETIME : GenericType.DATE;
            // ---- 二进制 ----
            case "BINARY":
            case "VARBINARY":
            case "RAW":
                return GenericType.BINARY;
            case "BLOB":
            case "BYTEA":
            case "BFILE":
            case "TINYBLOB":
            case "MEDIUMBLOB":
            case "LONGBLOB":
            case "BYTE": // Informix BYTE 大对象
                return GenericType.BLOB;
            // ---- 布尔 ----
            case "BIT":
                // MySQL BIT(n) n>1 是位串而非布尔
                if (is(sourceDbType, "MYSQL") && column.getColLength() > 1) {
                    return GenericType.BINARY;
                }
                return GenericType.BOOLEAN;
            case "BOOLEAN":
            case "BOOL":
                return GenericType.BOOLEAN;
            // ---- JSON ----
            case "JSON":
            case "JSONB":
                return GenericType.JSON;
            default:
                return GenericType.OTHER; // ENUM、SET、数组等
        }
    }

    // ------------------------------------------------------------------
    // toTargetType：GenericType -> 目标平台类型 DDL 片段
    // ------------------------------------------------------------------

    /** 取列名用于 warning 文案，空则返回占位符。 */
    private static String colName(ColumnsInfo column) {
        String name = column == null ? null : column.getColName();
        return (name == null || name.isEmpty()) ? "?" : name;
    }

    /** Oracle 系之间保留 NCHAR/NVARCHAR2，避免归一化成普通 VARCHAR 后丢失国家字符集语义。 */
    private static String preserveOracleNationalType(String sourceDbType, String targetDbType,
                                                     ColumnsInfo column) {
        if (column == null || !isOracleFamily(sourceDbType) || !isOracleFamily(targetDbType)) {
            return null;
        }
        String raw = column.getColType();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String type = raw.trim().toUpperCase(Locale.ROOT);
        int paren = type.indexOf('(');
        if (paren >= 0) {
            type = type.substring(0, paren).trim();
        }
        int length = charLen(column);
        if ("NCHAR".equals(type)) {
            return "NCHAR(" + (length > 0 ? length : 1) + ")";
        }
        if ("NVARCHAR".equals(type) || "NVARCHAR2".equals(type)
                || "NCHAR VARYING".equals(type)) {
            return "NVARCHAR2(" + (length > 0 ? length : 255) + ")";
        }
        return null;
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
        if (colType == null) {
            return "";
        }
        String base = colType.trim().toUpperCase(Locale.ROOT);
        int paren = base.indexOf('(');
        if (paren >= 0) {
            base = base.substring(0, paren).trim();
        }
        StringBuilder sb = new StringBuilder();
        for (String word : base.split("\\s+")) {
            if (word.equals("UNSIGNED") || word.equals("ZEROFILL")
                    || word.equals("IDENTITY") || word.equals("AUTO_INCREMENT")) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(word);
        }
        return sb.toString();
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
        int p = column == null ? 0 : column.getTypeP();
        return p > 0 ? p : (column == null ? 0 : column.getColLength());
    }

    /**
     * 按迁移任务设置调整 CHAR/VARCHAR 类列长度。支持 *N、/N（向上取整）、+N、-N、
     * 直接输入正整数作为固定长度；N/A、空值或无法识别的值保持原长度。
     */
    public static void applyCharacterLengthChange(String sourceDbType,
                                                  List<ColumnsInfo> columns,
                                                  String change) {
        applyCharacterLengthChange(sourceDbType, columns, change, "N/A");
    }

    /**
     * 调整字符列长度并应用最大长度上限。最大长度仅接受 N/A 或正整数。
     */
    public static void applyCharacterLengthChange(String sourceDbType,
                                                  List<ColumnsInfo> columns,
                                                  String change,
                                                  String maxLength) {
        applyCharacterLengthChange(sourceDbType, columns, change, maxLength,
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
        if (columns == null || columns.isEmpty()) {
            return Map.of();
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
            return Map.of();
        }
        Map<String, String> overrides = new LinkedHashMap<>();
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
                    overrides.put(colName(column), rule.overflowType()
                            + (rule.includeLength() ? "(" + adjusted + ")" : ""));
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
        if (overflow.isEmpty() || "N/A".equalsIgnoreCase(overflow)) {
            return new CharacterLengthRule(0, "", includeLength);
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
        int n = charLen(column);
        int p = column == null ? 0 : column.getTypeP();
        int s = column == null ? 0 : column.getTypeS();
        String col = colName(column);
        String target = targetDbType == null ? "" : targetDbType.toUpperCase(Locale.ROOT);

        if (isOracleFamily(targetDbType)) {
            switch (type) {
                case TINYINT:
                    return "NUMBER(3)";
                case SMALLINT:
                    return "NUMBER(5)";
                case INTEGER:
                    return "NUMBER(10)";
                case BIGINT:
                    return "NUMBER(19)";
                case DECIMAL:
                    if (p > 0 && s > 0) {
                        return "NUMBER(" + p + "," + s + ")";
                    }
                    if (p > 0) {
                        return "NUMBER(" + p + ")";
                    }
                    return "NUMBER"; // 无精度时不限定
                case FLOAT:
                    return "BINARY_FLOAT";
                case DOUBLE:
                    return "BINARY_DOUBLE";
                case CHAR:
                    return "CHAR(" + (n > 0 ? n : 1) + ")";
                case VARCHAR:
                    if (n <= 0) {
                        return "VARCHAR2(255)";
                    }
                    if (n > 4000) {
                        warnings.add("目标平台 " + target + " 不支持 VARCHAR 长度 " + n
                                + "（>4000），列 " + col + " 已改为 CLOB");
                        return "CLOB";
                    }
                    return "VARCHAR2(" + n + ")";
                case TEXT:
                case CLOB:
                    return "CLOB";
                case JSON:
                    warnings.add("目标平台 " + target + " 无原生 JSON 类型，列 " + col + " 已改为 CLOB");
                    return "CLOB";
                case DATE:
                    return "DATE";
                case TIME:
                    warnings.add("目标平台 " + target + " 无独立 TIME 类型，列 " + col
                            + " 已改为 VARCHAR2(8)（HH24:MI:SS 文本）");
                    return "VARCHAR2(8)";
                case DATETIME:
                    // Oracle DATE 含时分秒，可覆盖 DATETIME；带小数秒的源列也可改用 TIMESTAMP
                    return "DATE";
                case TIMESTAMP:
                    return "TIMESTAMP";
                case BINARY:
                    if (n > 0 && n <= 2000) {
                        return "RAW(" + n + ")";
                    }
                    warnings.add("目标平台 " + target + " 的 RAW 最长 2000 字节，列 " + col
                            + " 已改为 BLOB");
                    return "BLOB";
                case BLOB:
                    return "BLOB";
                case BOOLEAN:
                    warnings.add("目标平台 " + target + " 无原生布尔类型，列 " + col
                            + " 已改为 NUMBER(1)（1/0）");
                    return "NUMBER(1)";
                default:
                    warnings.add("列 " + col + " 的源类型无法映射到 " + target
                            + "，已兜底为 VARCHAR2(255)");
                    return "VARCHAR2(255)";
            }
        }

        if (is(targetDbType, "MYSQL")) {
            switch (type) {
                case TINYINT:
                    return "TINYINT";
                case SMALLINT:
                    return "SMALLINT";
                case INTEGER:
                    return "INT";
                case BIGINT:
                    return "BIGINT";
                case DECIMAL:
                    if (p > 0) {
                        return "DECIMAL(" + p + "," + Math.max(s, 0) + ")";
                    }
                    return "DECIMAL";
                case FLOAT:
                    return "FLOAT";
                case DOUBLE:
                    return "DOUBLE";
                case CHAR:
                    return "CHAR(" + (n > 0 ? n : 1) + ")";
                case VARCHAR:
                    if (n <= 0) {
                        return "VARCHAR(255)";
                    }
                    if (n > 16383) {
                        warnings.add("目标平台 MYSQL 的 VARCHAR 长度 " + n
                                + " 超限（>16383），列 " + col + " 已改为 TEXT");
                        return "TEXT";
                    }
                    return "VARCHAR(" + n + ")";
                case TEXT:
                    return "TEXT";
                case CLOB:
                    return "LONGTEXT";
                case DATE:
                    return "DATE";
                case TIME:
                    return "TIME";
                case DATETIME:
                    return "DATETIME";
                case TIMESTAMP:
                    return "TIMESTAMP";
                case BINARY:
                    if (n <= 0) {
                        return "VARBINARY(255)";
                    }
                    if (n > 65535) {
                        warnings.add("目标平台 MYSQL 的 VARBINARY 长度 " + n
                                + " 超限（>65535），列 " + col + " 已改为 BLOB");
                        return "BLOB";
                    }
                    return "VARBINARY(" + n + ")";
                case BLOB:
                    return "LONGBLOB";
                case BOOLEAN:
                    return "TINYINT(1)";
                case JSON:
                    return "JSON";
                default:
                    warnings.add("列 " + col + " 的源类型无法映射到 MYSQL，已兜底为 VARCHAR(255)");
                    return "VARCHAR(255)";
            }
        }

        if (isPostgresFamily(targetDbType)) {
            switch (type) {
                case TINYINT: // PG 无 TINYINT，SMALLINT 完全覆盖其范围
                case SMALLINT:
                    return "SMALLINT";
                case INTEGER:
                    return "INTEGER";
                case BIGINT:
                    return "BIGINT";
                case DECIMAL:
                    if (p > 0) {
                        return "NUMERIC(" + p + "," + Math.max(s, 0) + ")";
                    }
                    return "NUMERIC";
                case FLOAT:
                    return "REAL";
                case DOUBLE:
                    return "DOUBLE PRECISION";
                case CHAR:
                    return "CHAR(" + (n > 0 ? n : 1) + ")";
                case VARCHAR:
                    if (n <= 0 || n > 10485760) {
                        return "TEXT"; // PG 的 TEXT 无长度限制，直接兼容
                    }
                    return "VARCHAR(" + n + ")";
                case TEXT:
                case CLOB:
                    return "TEXT";
                case DATE:
                    return "DATE";
                case TIME:
                    return "TIME";
                case DATETIME:
                case TIMESTAMP:
                    return "TIMESTAMP";
                case BINARY:
                case BLOB:
                    return "BYTEA";
                case BOOLEAN:
                    return "BOOLEAN";
                case JSON:
                    return "JSON";
                default:
                    warnings.add("列 " + col + " 的源类型无法映射到 "
                            + targetDbType.toUpperCase(Locale.ROOT) + "，已兜底为 TEXT");
                    return "TEXT";
            }
        }

        if (is(targetDbType, "SQLSERVER")) {
            switch (type) {
                case TINYINT:
                    return "TINYINT";
                case SMALLINT:
                    return "SMALLINT";
                case INTEGER:
                    return "INT";
                case BIGINT:
                    return "BIGINT";
                case DECIMAL:
                    if (p > 0) {
                        return "DECIMAL(" + p + "," + Math.max(s, 0) + ")";
                    }
                    warnings.add("目标平台 SQLSERVER 未提供 DECIMAL 精度，列 " + col
                            + " 已使用 DECIMAL(38,10)");
                    return "DECIMAL(38,10)";
                case FLOAT:
                    return "REAL";
                case DOUBLE:
                    return "FLOAT";
                case CHAR:
                    return n > 4000
                            ? "NVARCHAR(MAX)"
                            : "NCHAR(" + (n > 0 ? n : 1) + ")";
                case VARCHAR:
                    if (n <= 0) {
                        return "NVARCHAR(255)";
                    }
                    return n > 4000 ? "NVARCHAR(MAX)" : "NVARCHAR(" + n + ")";
                case TEXT:
                case CLOB:
                case JSON:
                    return "NVARCHAR(MAX)";
                case DATE:
                    return "DATE";
                case TIME:
                    return "TIME";
                case DATETIME:
                case TIMESTAMP:
                    return "DATETIME";
                case BINARY:
                    if (n <= 0) {
                        return "VARBINARY(255)";
                    }
                    return n > 8000 ? "VARBINARY(MAX)" : "VARBINARY(" + n + ")";
                case BLOB:
                    return "VARBINARY(MAX)";
                case BOOLEAN:
                    return "BIT";
                default:
                    warnings.add("列 " + col + " 的源类型无法精确映射到 SQLSERVER，已兜底为 NVARCHAR(255)");
                    return "NVARCHAR(255)";
            }
        }

        if (isInformixFamily(targetDbType)) {
            switch (type) {
                case TINYINT: // Informix 系无 TINYINT
                case SMALLINT:
                    return "SMALLINT";
                case INTEGER:
                    return "INTEGER";
                case BIGINT:
                    return "BIGINT";
                case DECIMAL:
                    if (p > 0 && s > 0) {
                        return "DECIMAL(" + p + "," + s + ")";
                    }
                    if (p > 0) {
                        return "DECIMAL(" + p + ")";
                    }
                    return "DECIMAL";
                case FLOAT:
                    return "SMALLFLOAT";
                case DOUBLE:
                    return "FLOAT";
                case CHAR:
                    return "CHAR(" + (n > 0 ? n : 1) + ")";
                case VARCHAR:
                    if (n <= 0) {
                        return "VARCHAR(255)";
                    }
                    if (n > 32739) {
                        warnings.add("目标平台 " + target + " 的 LVARCHAR 长度 " + n
                                + " 超限（>32739），列 " + col + " 已改为 TEXT");
                        return "TEXT";
                    }
                    if (n > 255) {
                        return "LVARCHAR(" + n + ")";
                    }
                    return "VARCHAR(" + n + ")";
                case TEXT:
                case CLOB:
                    return "TEXT";
                case DATE:
                    return "DATE";
                case TIME:
                    warnings.add("目标平台 " + target + " 无独立 TIME 类型，列 " + col
                            + " 已改为 DATETIME HOUR TO SECOND");
                    return "DATETIME HOUR TO SECOND";
                case DATETIME:
                    return "DATETIME YEAR TO SECOND";
                case TIMESTAMP:
                    return "DATETIME YEAR TO FRACTION(3)";
                case BINARY:
                case BLOB:
                    return "BYTE";
                case BOOLEAN:
                    return "BOOLEAN";
                case JSON:
                    warnings.add("目标平台 " + target + " 无原生 JSON 类型，列 " + col + " 已改为 TEXT");
                    return "TEXT";
                default:
                    warnings.add("列 " + col + " 的源类型无法映射到 " + target
                            + "，已兜底为 VARCHAR(255)");
                    return "VARCHAR(255)";
            }
        }

        if (is(targetDbType, "SQLITE")) {
            // SQLite 采用动态类型，只按亲和性归并
            switch (type) {
                case TINYINT:
                case SMALLINT:
                case INTEGER:
                case BIGINT:
                    return "INTEGER";
                case DECIMAL:
                case FLOAT:
                case DOUBLE:
                    return "REAL";
                case BINARY:
                case BLOB:
                    return "BLOB";
                default:
                    return "TEXT";
            }
        }

        // GENERAL JDBC 或未知目标：ANSI 近似，不确定项加 warning
        switch (type) {
            case TINYINT:
                warnings.add("目标平台 " + (target.isEmpty() ? "?" : target)
                        + " 按 ANSI 近似映射，列 " + col + " 的 TINYINT 已改为 SMALLINT");
                return "SMALLINT";
            case SMALLINT:
                return "SMALLINT";
            case INTEGER:
                return "INTEGER";
            case BIGINT:
                return "BIGINT";
            case DECIMAL:
                if (p > 0) {
                    return "DECIMAL(" + p + "," + Math.max(s, 0) + ")";
                }
                return "DECIMAL";
            case FLOAT:
                return "FLOAT";
            case DOUBLE:
                return "DOUBLE PRECISION";
            case CHAR:
                return "CHAR(" + (n > 0 ? n : 1) + ")";
            case VARCHAR:
                return "VARCHAR(" + (n > 0 ? n : 255) + ")";
            case TEXT:
            case CLOB:
                return "CLOB";
            case DATE:
                return "DATE";
            case TIME:
                return "TIME";
            case DATETIME:
                warnings.add("目标平台 " + (target.isEmpty() ? "?" : target)
                        + " 按 ANSI 近似映射，列 " + col + " 的 DATETIME 已改为 TIMESTAMP");
                return "TIMESTAMP";
            case TIMESTAMP:
                return "TIMESTAMP";
            case BINARY:
                warnings.add("目标平台 " + (target.isEmpty() ? "?" : target)
                        + " 按 ANSI 近似映射，列 " + col + " 的二进制类型已改为 BLOB");
                return "BLOB";
            case BLOB:
                return "BLOB";
            case BOOLEAN:
                warnings.add("目标平台 " + (target.isEmpty() ? "?" : target)
                        + " 按 ANSI 近似映射，列 " + col + " 使用 BOOLEAN，具体支持取决于驱动");
                return "BOOLEAN";
            case JSON:
                warnings.add("目标平台 " + (target.isEmpty() ? "?" : target)
                        + " 按 ANSI 近似映射，列 " + col + " 的 JSON 已改为 CLOB");
                return "CLOB";
            default:
                warnings.add("列 " + col + " 的源类型无法映射，已兜底为 VARCHAR(255)");
                return "VARCHAR(255)";
        }
    }

    // ------------------------------------------------------------------
    // buildCreateTableScript：生成目标方言建表脚本
    // ------------------------------------------------------------------

    /** 转义 SQL 字符串字面量中的单引号。 */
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
            String col, List<String> warnings) {
        if (def == null) {
            return null;
        }
        String d = def.replace("\\'", "'").trim()
                .replaceAll("(?i)^_(?:utf8mb4|utf8mb3|utf8|binary)(?=\\s*')", "");
        if (d.isEmpty()) {
            return null;
        }
        // 纯数字（含负数、小数）
        if (d.matches("-?\\d+(\\.\\d+)?")) {
            return d;
        }
        // 单引号字符串字面量：源元数据里已是合法 SQL 字面量（内部 '' 已转义），原样保留
        if (d.length() >= 2 && d.startsWith("'") && d.endsWith("'")) {
            return d;
        }
        String upper = d.toUpperCase(Locale.ROOT);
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
            case "CURRENT_TIMESTAMP":
            case "CURRENT_DATE":
            case "SYSTIMESTAMP":
            case "LOCALTIMESTAMP":
            case "CURRENT":
            case "TODAY":
                return upper;
            case "SYSDATE":
                // SYSDATE 仅 Oracle 系可用，其他目标改为 CURRENT_TIMESTAMP
                return isOracleFamily(targetDbType) ? "SYSDATE" : "CURRENT_TIMESTAMP";
            default:
                if (isSafeDefaultExpression(d)) {
                    if (!sameDefaultDialectFamily(sourceDbType, targetDbType)) {
                        warnings.add("列 " + col + " 的默认值表达式 '" + def
                                + "' 已保留，请确认目标数据库支持");
                    }
                    if (is(targetDbType, "MYSQL")
                            && d.matches("(?is)^[A-Z_][A-Z0-9_$#.]*\\s*\\(.*\\)$")) {
                        return "(" + d + ")";
                    }
                    return d;
                }
                warnings.add("列 " + col + " 的默认值 '" + def + "' 不是简单字面量，已丢弃");
                return null;
        }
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
     * 源平台感知 + 自定义数据映射版本：{@code mapping} 非空时，
     * 排除列不生成（同时从主键剔除，主键变空则不生成 PRIMARY KEY）；
     * 覆盖列的目标类型文本原样使用（跳过归一化/类型映射，并向 warnings 追加中文说明）。
     * 排除后无任何列时抛 {@link IllegalArgumentException}（"all columns excluded"）。
     *
     * @param mapping 自定义数据映射，可为 null（等同无映射）
     */
    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings, TableMapping mapping) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, mapping, null);
    }

    /**
     * 源平台感知 + 逐表映射 + 全局类型映射版本。逐列决定类型文本的优先级：
     * per-table 覆盖（{@code mapping.overrideType}）&gt; 全局类型覆盖
     * （{@code globalTypeOverrides}，按源类型基名大小写不敏感匹配）&gt; 默认归一化/映射。
     * 全局命中同样跳过归一化/类型映射（含 SERIAL 替换），warnings 追加
     * 「列 x 使用全局自定义目标类型 …」。
     *
     * @param globalTypeOverrides 全局类型映射（源类型基名 → 目标类型文本），可为 null/空
     */
    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings, TableMapping mapping,
            Map<String, String> globalTypeOverrides) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, mapping, globalTypeOverrides, false);
    }

    /**
     * 完整版本。{@code mysqlQuoteIdentifiers} 仅在目标为 MYSQL 时生效：
     * 表名/列名/主键列名统一转小写并用反引号包裹，供 GBase 8S mysql 模式等
     * MySQL 方言目标的粘贴建表转换使用。
     */
    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings, TableMapping mapping,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, mapping, globalTypeOverrides,
                mysqlQuoteIdentifiers, is(targetDbType, "ORACLE"));
    }

    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings, TableMapping mapping,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers) {
        return buildCreateTableScript(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, mapping, globalTypeOverrides,
                mysqlQuoteIdentifiers, oracleQuoteIdentifiers, List.of());
    }

    public static String buildCreateTableScript(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings, TableMapping mapping,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers, List<TableConstraint> tableConstraints) {
        // 多语句用 ";\n" 分隔，整体以 ";" 结尾
        return String.join(";\n", buildStatements(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, mapping, globalTypeOverrides,
                mysqlQuoteIdentifiers, oracleQuoteIdentifiers,
                true, new ArrayList<>(), tableConstraints)) + ";";
    }

    /**
     * 拆分版本：供"结构→数据→约束→…→注释"分阶段迁移使用。返回裸建表语句
     * （主键不内联），主键 ALTER 放入 constraintStatements（数据装载后执行），
     * 注释语句放入 commentStatements（最后执行）。
     * SQLITE 目标不支持 ALTER 加主键，仍内联到建表语句（constraintStatements 为空）。
     */
    public static DecomposedTableDdl buildCreateTableScriptDecomposed(String sourceDbType, String targetDbType,
            String tableName, List<ColumnsInfo> columns, List<String> primaryKeyColumns,
            String tableComment, List<String> warnings, TableMapping mapping,
            Map<String, String> globalTypeOverrides) {
        List<String> pkStatements = new ArrayList<>();
        List<String> statements = buildStatements(sourceDbType, targetDbType, tableName, columns,
                primaryKeyColumns, tableComment, warnings, mapping, globalTypeOverrides,
                false, is(targetDbType, "ORACLE"), false, pkStatements, List.of());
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
            String tableComment, List<String> warnings, TableMapping mapping,
            Map<String, String> globalTypeOverrides, boolean mysqlQuoteIdentifiers,
            boolean oracleQuoteIdentifiers, boolean inlinePrimaryKey, List<String> pkOut,
            List<TableConstraint> tableConstraints) {
        boolean mysql = is(targetDbType, "MYSQL");
        boolean pg = isPostgresFamily(targetDbType);
        boolean oracleFamily = isOracleFamily(targetDbType);
        boolean informixFamily = isInformixFamily(targetDbType);
        boolean sqlite = is(targetDbType, "SQLITE");
        boolean ansi = !(mysql || pg || oracleFamily || informixFamily || sqlite);
        boolean quoteMysqlIdentifiers = mysql && mysqlQuoteIdentifiers;
        boolean oracleTarget = is(targetDbType, "ORACLE");
        boolean quoteOracleIdentifiers = oracleQuoteIdentifiers && oracleTarget;
        String outputTableName = oracleTarget
                ? (quoteOracleIdentifiers ? quoteOracleName(tableName) : unquotedOracleName(tableName))
                : quoteMysqlIdentifiers ? quoteMysqlName(tableName) : tableName;
        if (ansi && !is(targetDbType, "GENERAL JDBC")) {
            warnings.add("未知目标平台 " + targetDbType + "，按 ANSI 近似语法生成建表脚本");
        }

        // 应用列级排除；同时从主键列表剔除被排除的列
        if (mapping != null && !mapping.isEmpty()) {
            List<ColumnsInfo> kept = new ArrayList<>();
            for (ColumnsInfo column : columns) {
                if (!mapping.isExcluded(colName(column))) {
                    kept.add(column);
                }
            }
            if (kept.isEmpty()) {
                throw new IllegalArgumentException("all columns excluded");
            }
            columns = kept;
            if (primaryKeyColumns != null) {
                List<String> keptPk = new ArrayList<>();
                for (String pkColumn : primaryKeyColumns) {
                    if (!mapping.isExcluded(pkColumn)) {
                        keptPk.add(pkColumn);
                    }
                }
                primaryKeyColumns = keptPk;
            }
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
                boolean excluded = mapping != null && mapping.isEmpty() == false
                        && constraint.columns().stream().anyMatch(mapping::isExcluded);
                if (!excluded) {
                    effectiveConstraints.add(constraint);
                }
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
                    : quoteMysqlIdentifiers ? quoteMysqlName(col) : col;
            GenericType gt = normalize(sourceDbType, column);
            boolean auto = column.isIsAutoincrement();
            String override = mapping == null ? null : mapping.overrideType(col);
            String globalOverride = override == null || override.isBlank()
                    ? globalOverrideFor(globalTypeOverrides, column.getColType())
                    : null;

            // 自增列的类型替换（PG / Informix 系用 SERIAL 系列类型表达自增）
            String typeSql;
            boolean autoHandledByType = false;
            if (override != null && !override.isBlank()) {
                // 逐表自定义目标类型：原样使用，跳过归一化/类型映射（含 SERIAL 替换）
                typeSql = override.trim();
                warnings.add("列 " + col + " 使用自定义目标类型 " + typeSql);
            } else if (globalOverride != null) {
                // 全局自定义目标类型：原样使用，跳过归一化/类型映射（含 SERIAL 替换）
                typeSql = globalOverride;
                warnings.add("列 " + col + " 使用全局自定义目标类型 " + typeSql);
            } else if (auto && (pg || informixFamily)) {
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
                String preservedOracleNationalType =
                        preserveOracleNationalType(sourceDbType, targetDbType, column);
                typeSql = preservedOracleNationalType != null
                        ? preservedOracleNationalType
                        : toTargetType(targetDbType, gt, column, warnings);
            }
            if (mysql && typeSql != null
                    && !typeSql.toUpperCase(Locale.ROOT).contains("UNSIGNED")
                    && sourceColumnIsUnsigned(column)) {
                typeSql = typeSql + " UNSIGNED";
            }

            StringBuilder line = new StringBuilder("  " + outputCol + " " + typeSql);
            String generationExpression = column.getGenerationExpression();
            boolean generated = generationExpression != null
                    && !generationExpression.isBlank();
            if (generated) {
                line.append(" GENERATED ALWAYS AS (").append(generationExpression.trim()).append(")");
                String storage = column.getGenerationStorage();
                if ("STORED".equalsIgnoreCase(storage)
                        || "VIRTUAL".equalsIgnoreCase(storage)) {
                    line.append(' ').append(storage.toUpperCase(Locale.ROOT));
                }
            } else {
                String def = mapDefault(column.getColDef(), sourceDbType, targetDbType, col, warnings);
                if (def != null) {
                    line.append(" DEFAULT ").append(def);
                }
            }

            // 自增子句（类型替换已处理的除外）。Oracle 系的 IDENTITY 是列定义子句，
            // 语法上必须位于 NOT NULL 约束之前（NOT NULL 在前会报 ORA-00922），故提前拼接
            boolean oracleIdentity = !generated && auto && !autoHandledByType && oracleFamily;
            if (oracleIdentity) {
                // Oracle 12c+ 标准写法；Dameng 也可用 IDENTITY(1,1)，此处统一用前者
                line.append(" GENERATED BY DEFAULT ON NULL AS IDENTITY");
            }
            if (!column.isIsNullable()) {
                line.append(" NOT NULL");
            }
            if (!generated && auto && !autoHandledByType && !oracleIdentity) {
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
                    : primaryKeyColumns;
            // SQLITE 不支持 ALTER 加主键，只能内联
            if (inlinePrimaryKey || sqlite) {
                lines.add("  PRIMARY KEY (" + String.join(", ", outputPk) + ")");
            } else {
                pkOut.add(buildAddPrimaryKeySql(targetDbType, outputTableName, outputPk));
            }
        }

        for (TableConstraint constraint : effectiveConstraints) {
            String definition = rewriteConstraintDefinitionForTarget(
                    constraint.definition(), sourceDbType, targetDbType);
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

    /** 数据装载后补主键的 ALTER 语句：Informix 系需要 ADD CONSTRAINT 前缀，其余按标准 ADD PRIMARY KEY。 */
    private static String buildAddPrimaryKeySql(String targetDbType, String tableName, List<String> pkColumns) {
        String cols = String.join(", ", pkColumns);
        if (isInformixFamily(targetDbType)) {
            return "ALTER TABLE " + tableName + " ADD CONSTRAINT PRIMARY KEY (" + cols + ")";
        }
        return "ALTER TABLE " + tableName + " ADD PRIMARY KEY (" + cols + ")";
    }

    /**
     * Oracle 系 CHECK 表达式中的双引号是标识符。目标为 MySQL/MySQL 模式时
     * 转换为小写反引号；目标为 GBase 8s/Informix 时去掉双引号并保留原大小写。
     */
    private static String rewriteConstraintDefinitionForTarget(
            String definition, String sourceDbType, String targetDbType) {
        boolean mysqlTarget = is(targetDbType, "MYSQL");
        boolean gbaseTarget = isInformixFamily(targetDbType);
        if (definition == null || definition.isBlank()
                || (!mysqlTarget && !gbaseTarget)
                || (mysqlTarget && is(sourceDbType, "MYSQL"))
                || (gbaseTarget && isInformixFamily(sourceDbType))) {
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
