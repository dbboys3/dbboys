package com.dbboys.service.migration;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 跨库迁移时把序列 DDL 转换为目标方言。
 *
 * <p>Oracle 的 {@code NOCACHE、NOORDER、NOCYCLE、GLOBAL} 等选项不能直接在
 * PostgreSQL/SQL Server/DB2 上回放，因此从元数据 DDL 提取名称和参数后重新生成。
 * 目标方言以实际数据库产品为准，不把 GBase/openGauss 的 SQLMODE 当成另一种产品；
 * 也不在客户端预判产品是否支持序列，生成 DDL 后交目标数据库校验。</p>
 */
public final class SequenceDdlConverter {

    private static final Pattern SEQUENCE_NAME = Pattern.compile(
            "(?is)\\bCREATE\\s+SEQUENCE\\s+"
                    + "((?:\"(?:[^\"]|\"\")*\"|`(?:[^`]|``)*`|\\[[^\\]]*\\]|[A-Za-z0-9_$#]+)"
                    + "(?:\\s*\\.\\s*(?:\"(?:[^\"]|\"\")*\"|`(?:[^`]|``)*`|\\[[^\\]]*\\]|[A-Za-z0-9_$#]+))*)");
    private static final Pattern START_WITH = Pattern.compile("(?i)\\bSTART\\s+WITH\\s+([+-]?\\d+)");
    private static final Pattern INCREMENT_BY = Pattern.compile("(?i)\\bINCREMENT\\s+BY\\s+([+-]?\\d+)");
    private static final Pattern MIN_VALUE = Pattern.compile("(?i)\\bMINVALUE\\s+([+-]?\\d+)");
    private static final Pattern MAX_VALUE = Pattern.compile("(?i)\\bMAXVALUE\\s+([+-]?\\d+)");
    private static final Pattern CACHE_SIZE = Pattern.compile("(?i)\\bCACHE\\s+(\\d+)");

    private SequenceDdlConverter() {
    }

    /**
     * GBase 8s、openGauss、GBase 8c 的 Oracle 兼容模式统一使用无引号 Oracle 序列语法。
     */
    public static String convertForOracleCompatibility(String sourceDdl, String fallbackName) {
        return convertForOracleCompatibility(sourceDdl, fallbackName, null);
    }

    public static String convertForOracleCompatibility(String sourceDdl, String fallbackName,
                                                       String targetSchema) {
        return convertForOracleCompatibility(sourceDdl, fallbackName, targetSchema, false);
    }

    /** capToBigInt 为 true 时按底层 bigint 范围收敛 MINVALUE/MAXVALUE/START（用于 GBase 8C 等物理序列上限为 bigint 的兼容目标）。 */
    public static String convertForOracleCompatibility(String sourceDdl, String fallbackName,
                                                       String targetSchema, boolean capToBigInt) {
        if (sourceDdl == null || sourceDdl.isBlank()) {
            return sourceDdl;
        }
        SequenceSpec spec = parse(sourceDdl, fallbackName);
        if (spec.name().isBlank()) {
            return sourceDdl;
        }
        if (capToBigInt) spec = capSequenceSpecToBigInt(spec);
        return buildOracleCompatibility(spec, targetSchema);
    }

    private static SequenceSpec capSequenceSpecToBigInt(SequenceSpec spec) {
        java.math.BigInteger cap = java.math.BigInteger.valueOf(Long.MAX_VALUE);
        java.math.BigInteger negCap = cap.negate();
        String min = spec.minValue();
        String max = spec.maxValue();
        String start = spec.start();
        try {
            if (min != null && new java.math.BigInteger(min).compareTo(negCap) < 0) min = negCap.toString();
            if (max != null && new java.math.BigInteger(max).compareTo(cap) > 0) max = cap.toString();
            if (start != null) {
                java.math.BigInteger sv = new java.math.BigInteger(start);
                if (sv.compareTo(cap) > 0) start = cap.toString();
                else if (sv.compareTo(negCap) < 0) start = negCap.toString();
            }
        } catch (NumberFormatException ignored) {}
        return new SequenceSpec(spec.name(), start, spec.increment(), min, max, spec.cache(),
                spec.minSpecified(), spec.maxSpecified(), spec.cacheSpecified(), spec.cycle(), spec.order());
    }

    public static String convert(String sourceDdl, String fallbackName, String targetDbType) {
        return convert(sourceDdl, fallbackName, targetDbType, isOracleFamily(targetDbType));
    }

    public static String convert(String sourceDdl, String fallbackName, String targetDbType,
                                 boolean quoteOracleIdentifiers) {
        return convert(sourceDdl, fallbackName, targetDbType, null, quoteOracleIdentifiers);
    }

    public static String convert(String sourceDdl, String fallbackName, String targetDbType,
                                 String targetSchema, boolean quoteOracleIdentifiers) {
        if (sourceDdl == null || sourceDdl.isBlank()) {
            return sourceDdl;
        }
        String target = targetDbType == null ? "" : targetDbType.trim().toUpperCase(Locale.ROOT);
        if (is(target, "MYSQL")) {
            return sourceDdl;
        }

        SequenceSpec spec = parse(sourceDdl, fallbackName);
        if (spec.name().isBlank()) {
            return sourceDdl;
        }
        if (isPostgresFamily(target)) {
            return buildPostgres(spec, targetSchema);
        }
        if (isOracleFamily(target)) {
            return buildOracle(spec, targetSchema, quoteOracleIdentifiers);
        }
        if (is(target, "SQLSERVER")) {
            return buildSqlServer(spec, targetSchema);
        }
        if (is(target, "DB2")) {
            return buildDb2(spec, targetSchema);
        }
        if (isInformixFamily(target)) {
            return buildInformixFamily(spec);
        }
        return buildGeneric(spec, target, targetSchema, quoteOracleIdentifiers);
    }

    private static String buildOracle(SequenceSpec spec, String targetSchema,
                                      boolean quoteIdentifiers) {
        StringBuilder ddl = new StringBuilder("CREATE SEQUENCE ")
                .append(targetName(spec.name(), "ORACLE", targetSchema, quoteIdentifiers));
        if (spec.minValue() != null) {
            ddl.append(" MINVALUE ").append(spec.minValue());
        } else if (Boolean.FALSE.equals(spec.minSpecified())) {
            ddl.append(" NOMINVALUE");
        }
        if (spec.maxValue() != null) {
            ddl.append(" MAXVALUE ").append(spec.maxValue());
        } else if (Boolean.FALSE.equals(spec.maxSpecified())) {
            ddl.append(" NOMAXVALUE");
        }
        if (spec.increment() != null) {
            ddl.append(" INCREMENT BY ").append(spec.increment());
        }
        if (spec.start() != null) {
            ddl.append(" START WITH ").append(spec.start());
        }
        if (Boolean.TRUE.equals(spec.cacheSpecified())) {
            if (isCacheAtMostOne(spec)) ddl.append(" NOCACHE");
            else ddl.append(" CACHE ").append(spec.cache());
        } else if (Boolean.FALSE.equals(spec.cacheSpecified())) {
            ddl.append(" NOCACHE");
        }
        ddl.append(spec.order() ? " ORDER" : " NOORDER");
        ddl.append(spec.cycle() ? " CYCLE" : " NOCYCLE");
        return ddl.append(';').toString();
    }

    private static String buildOracleCompatibility(SequenceSpec spec, String targetSchema) {
        StringBuilder ddl = new StringBuilder("CREATE SEQUENCE ")
                .append(targetName(spec.name(), "ORACLE", targetSchema, false));
        if (spec.minValue() != null) {
            ddl.append(" MINVALUE ").append(spec.minValue());
        } else if (Boolean.FALSE.equals(spec.minSpecified())) {
            ddl.append(" NOMINVALUE");
        }
        if (spec.maxValue() != null) {
            ddl.append(" MAXVALUE ").append(spec.maxValue());
        } else if (Boolean.FALSE.equals(spec.maxSpecified())) {
            ddl.append(" NOMAXVALUE");
        }
        if (spec.increment() != null) {
            ddl.append(" INCREMENT BY ").append(spec.increment());
        }
        if (spec.start() != null) {
            ddl.append(" START WITH ").append(spec.start());
        }
        if (Boolean.TRUE.equals(spec.cacheSpecified())) {
            if (isCacheAtMostOne(spec)) ddl.append(" NOCACHE");
            else ddl.append(" CACHE ").append(spec.cache());
        }
        return ddl.append(';').toString();
    }

    private static SequenceSpec parse(String ddl, String fallbackName) {
        Matcher nameMatcher = SEQUENCE_NAME.matcher(ddl);
        String qualifiedName = nameMatcher.find()
                ? nameMatcher.group(1).replaceAll("\\s+", "")
                : fallbackName;
        String name = lastIdentifier(qualifiedName);
        String upper = ddl.toUpperCase(Locale.ROOT);
        String start = requireSignedInteger(value(START_WITH, ddl), "START WITH");
        String increment = requireSignedInteger(value(INCREMENT_BY, ddl), "INCREMENT BY");
        String minValue = signedIntegerOrNull(value(MIN_VALUE, ddl));
        String maxValue = signedIntegerOrNull(value(MAX_VALUE, ddl));
        String cache = nonNegativeIntegerOrNull(value(CACHE_SIZE, ddl));
        boolean noCycle = upper.contains("NOCYCLE") || hasPhrase(upper, "NO CYCLE");
        boolean noOrder = upper.contains("NOORDER") || hasPhrase(upper, "NO ORDER");
        boolean noCache = upper.contains("NOCACHE") || hasPhrase(upper, "NO CACHE");
        return new SequenceSpec(
                name,
                start,
                increment,
                minValue,
                maxValue,
                cache,
                upper.contains("NOMINVALUE") ? Boolean.FALSE
                        : minValue == null ? Boolean.FALSE : Boolean.TRUE,
                upper.contains("NOMAXVALUE") ? Boolean.FALSE
                        : maxValue == null ? Boolean.FALSE : Boolean.TRUE,
                noCache ? Boolean.FALSE
                        : cache == null ? null : Boolean.TRUE,
                hasStandaloneWord(upper, "CYCLE") && !noCycle,
                hasStandaloneWord(upper, "ORDER") && !noOrder);
    }

    private static String buildPostgres(SequenceSpec spec, String targetSchema) {
        List<String> lines = new ArrayList<>();
        lines.add("CREATE SEQUENCE " + targetName(
                spec.name(), "POSTGRESQL", targetSchema, false));
        appendBigIntNumberOptions(lines, spec, "NO MINVALUE", "NO MAXVALUE");
        if (Boolean.TRUE.equals(spec.cacheSpecified())) {
            lines.add("CACHE " + spec.cache());
        } else if (Boolean.FALSE.equals(spec.cacheSpecified())) {
            lines.add("CACHE 1");
        }
        lines.add(spec.cycle() ? "CYCLE" : "NO CYCLE");
        return String.join("\n    ", lines) + ";";
    }

    private static boolean isCacheAtMostOne(SequenceSpec spec) {
        try {
            return new BigInteger(String.valueOf(spec.cache())).compareTo(BigInteger.ONE) <= 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void appendBigIntNumberOptions(List<String> lines, SequenceSpec spec,
                                                  String noMin, String noMax) {
        if (spec.start() != null) lines.add("START WITH " + spec.start());
        if (spec.increment() != null) lines.add("INCREMENT BY " + spec.increment());
        BigInteger maxB = BigInteger.valueOf(Long.MAX_VALUE);
        BigInteger minB = BigInteger.valueOf(Long.MIN_VALUE);
        boolean minInRange = spec.minValue() != null
                && new BigInteger(spec.minValue()).compareTo(minB) >= 0;
        if (minInRange) {
            lines.add("MINVALUE " + spec.minValue());
        } else if (noMin != null && (Boolean.FALSE.equals(spec.minSpecified())
                || (spec.minValue() != null && !minInRange))) {
            lines.add(noMin);
        }
        boolean maxInRange = spec.maxValue() != null
                && new BigInteger(spec.maxValue()).compareTo(maxB) <= 0;
        if (maxInRange) {
            lines.add("MAXVALUE " + spec.maxValue());
        } else if (noMax != null && (Boolean.FALSE.equals(spec.maxSpecified())
                || (spec.maxValue() != null && !maxInRange))) {
            lines.add(noMax);
        }
    }

    private static String buildSqlServer(SequenceSpec spec, String targetSchema) {
        List<String> lines = new ArrayList<>();
        lines.add("CREATE SEQUENCE " + targetName(
                spec.name(), "SQLSERVER", targetSchema, false));
        appendBigIntNumberOptions(lines, spec, null, null);
        if (Boolean.TRUE.equals(spec.cacheSpecified())) {
            lines.add("CACHE " + spec.cache());
        } else if (Boolean.FALSE.equals(spec.cacheSpecified())) {
            lines.add("NO CACHE");
        }
        lines.add(spec.cycle() ? "CYCLE" : "NO CYCLE");
        return String.join("\n    ", lines) + ";";
    }

    private static String buildDb2(SequenceSpec spec, String targetSchema) {
        List<String> lines = new ArrayList<>();
        lines.add("CREATE SEQUENCE " + targetName(
                spec.name(), "DB2", targetSchema, false));
        lines.add("AS BIGINT");
        appendBigIntNumberOptions(lines, spec, "NO MINVALUE", "NO MAXVALUE");
        if (Boolean.TRUE.equals(spec.cacheSpecified())) {
            lines.add(isCacheAtMostOne(spec) ? "NO CACHE" : "CACHE " + spec.cache());
        } else if (Boolean.FALSE.equals(spec.cacheSpecified())) {
            lines.add("NO CACHE");
        }
        lines.add(spec.cycle() ? "CYCLE" : "NO CYCLE");
        return String.join("\n    ", lines) + ";";
    }

    private static String buildInformixFamily(SequenceSpec spec) {
        StringBuilder ddl = new StringBuilder("CREATE SEQUENCE ").append(spec.name());
        if (spec.start() != null) {
            ddl.append(" START WITH ").append(spec.start());
        }
        if (spec.increment() != null) {
            ddl.append(" INCREMENT BY ").append(spec.increment());
        }
        if (spec.maxValue() != null
                && new BigInteger(spec.maxValue()).compareTo(BigInteger.valueOf(Long.MAX_VALUE)) <= 0) {
            ddl.append(" MAXVALUE ").append(spec.maxValue());
        }
        if (spec.minValue() != null
                && new BigInteger(spec.minValue()).compareTo(BigInteger.valueOf(Long.MIN_VALUE)) >= 0) {
            ddl.append(" MINVALUE ").append(spec.minValue());
        }
        ddl.append(spec.cycle() ? " CYCLE" : " NOCYCLE");
        if (Boolean.TRUE.equals(spec.cacheSpecified())) {
            if (isCacheAtMostOne(spec)) ddl.append(" NOCACHE");
            else ddl.append(" CACHE ").append(spec.cache());
        } else if (Boolean.FALSE.equals(spec.cacheSpecified())) {
            ddl.append(" NOCACHE");
        }
        ddl.append(spec.order() ? " ORDER" : " NOORDER");
        return ddl.append(';').toString();
    }

    private static String buildGeneric(SequenceSpec spec, String targetType,
                                       String targetSchema, boolean quoteIdentifiers) {
        List<String> lines = new ArrayList<>();
        lines.add("CREATE SEQUENCE " + targetName(
                spec.name(), targetType, targetSchema, quoteIdentifiers));
        appendCommonNumberOptions(lines, spec, "NO MINVALUE", "NO MAXVALUE");
        if (Boolean.TRUE.equals(spec.cacheSpecified())) {
            lines.add("CACHE " + spec.cache());
        } else if (Boolean.FALSE.equals(spec.cacheSpecified())) {
            lines.add("NO CACHE");
        }
        lines.add(spec.cycle() ? "CYCLE" : "NO CYCLE");
        return String.join("\n    ", lines) + ";";
    }

    private static void appendCommonNumberOptions(List<String> lines, SequenceSpec spec,
                                                  String noMin, String noMax) {
        if (spec.start() != null) {
            lines.add("START WITH " + spec.start());
        }
        if (spec.increment() != null) {
            lines.add("INCREMENT BY " + spec.increment());
        }
        if (spec.minValue() != null) {
            lines.add("MINVALUE " + spec.minValue());
        } else if (Boolean.FALSE.equals(spec.minSpecified()) && noMin != null) {
            lines.add(noMin);
        }
        if (spec.maxValue() != null) {
            lines.add("MAXVALUE " + spec.maxValue());
        } else if (Boolean.FALSE.equals(spec.maxSpecified()) && noMax != null) {
            lines.add(noMax);
        }
    }

    private static String value(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String requireSignedInteger(String value, String option) {
        if (value == null) {
            return null;
        }
        try {
            new BigInteger(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "invalid sequence " + option + " value: " + value, e);
        }
        return value;
    }

    private static String signedIntegerOrNull(String value) {
        if (value == null) {
            return null;
        }
        return requireSignedInteger(value, "numeric option");
    }

    private static String nonNegativeIntegerOrNull(String value) {
        if (value == null) {
            return null;
        }
        BigInteger number = new BigInteger(value);
        if (number.signum() < 0) {
            return null;
        }
        return value;
    }

    private static boolean hasStandaloneWord(String text, String word) {
        return Pattern.compile("(?<![A-Z0-9_])" + Pattern.quote(word) + "(?![A-Z0-9_])")
                .matcher(text).find();
    }

    private static boolean hasPhrase(String text, String phrase) {
        return Pattern.compile("(?<![A-Z0-9_])" + phrase.replace(" ", "\\s+")
                        + "(?![A-Z0-9_])")
                .matcher(text).find();
    }

    private static String lastIdentifier(String qualifiedName) {
        if (qualifiedName == null) {
            return "";
        }
        String value = qualifiedName.trim();
        int split = -1;
        boolean quoted = false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '"') {
                quoted = !quoted;
            } else if (ch == '.' && !quoted) {
                split = i;
            }
        }
        String name = split >= 0 ? value.substring(split + 1) : value;
        name = unquote(name.trim());
        return name.isEmpty() ? "" : name;
    }

    private static String unquote(String identifier) {
        if (identifier.length() >= 2) {
            if ((identifier.startsWith("\"") && identifier.endsWith("\""))
                    || (identifier.startsWith("`") && identifier.endsWith("`"))
                    || (identifier.startsWith("[") && identifier.endsWith("]"))) {
                identifier = identifier.substring(1, identifier.length() - 1);
            }
        }
        return identifier.replace("\"\"", "\"")
                .replace("``", "`")
                .replace("]]", "]");
    }

    private static String targetName(String name, String targetType,
                                     String targetSchema, boolean quoteOracleIdentifiers) {
        String bare = lastIdentifier(name);
        String target = targetType == null ? ""
                : targetType.trim().toUpperCase(Locale.ROOT);
        String schema = targetSchema == null ? "" : targetSchema.trim();
        boolean hasSchema = !schema.isBlank() && !"N/A".equalsIgnoreCase(schema);

        if (isInformixFamily(target)) {
            return unquotedUpper(bare);
        }
        if (is(target, "MYSQL")) {
            return hasSchema
                    ? quoteMysql(unquote(schema)) + "." + quoteMysql(bare)
                    : quoteMysql(bare);
        }
        if (is(target, "SQLSERVER")) {
            return hasSchema
                    ? quoteSqlServer(unquote(schema)) + "." + quoteSqlServer(bare)
                    : quoteSqlServer(bare);
        }
        if (isOracleFamily(target)) {
            String identifier = quoteOracleIdentifiers
                    ? quoteOracle(bare) : unquotedUpper(bare);
            if (!hasSchema) {
                return identifier;
            }
            String schemaIdentifier = quoteOracleIdentifiers
                    ? quoteOracle(unquote(schema)) : unquotedUpper(unquote(schema));
            return schemaIdentifier + "." + identifier;
        }
        String identifier = quoteDouble(bare);
        if (!hasSchema) {
            return identifier;
        }
        return quoteDouble(unquote(schema)) + "." + identifier;
    }

    private static String quoteOracle(String name) {
        return "\"" + name.toUpperCase(Locale.ROOT).replace("\"", "\"\"") + "\"";
    }

    private static String unquotedUpper(String name) {
        return name.toUpperCase(Locale.ROOT);
    }

    private static String quoteDb2(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    private static String quoteSqlServer(String name) {
        return "[" + name.replace("]", "]]") + "]";
    }

    private static String quoteMysql(String name) {
        return "`" + name.replace("`", "``") + "`";
    }

    private static String quoteDouble(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    private static boolean is(String value, String expected) {
        return value != null && value.equalsIgnoreCase(expected);
    }

    private static boolean isPostgresFamily(String target) {
        return is(target, "POSTGRESQL") || is(target, "KINGBASE")
                || is(target, "GBASE 8C") || is(target, "OPENGAUSS");
    }

    private static boolean isOracleFamily(String target) {
        return is(target, "ORACLE") || is(target, "DAMENG");
    }

    private static boolean isInformixFamily(String target) {
        return is(target, "GBASE 8S") || is(target, "INFORMIX");
    }

    private record SequenceSpec(String name,
                                String start,
                                String increment,
                                String minValue,
                                String maxValue,
                                String cache,
                                Boolean minSpecified,
                                Boolean maxSpecified,
                                Boolean cacheSpecified,
                                boolean cycle,
                                boolean order) {
    }
}
