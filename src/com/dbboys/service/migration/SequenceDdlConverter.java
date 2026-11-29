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
 * PostgreSQL/SQL Server/DB2 上回放，因此从元数据 DDL 提取名称和参数后重新生成。</p>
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
        if (sourceDdl == null || sourceDdl.isBlank()) {
            return sourceDdl;
        }
        SequenceSpec spec = parse(sourceDdl, fallbackName);
        if (spec.name().isBlank()) {
            return sourceDdl;
        }
        return buildOracleCompatibility(spec);
    }

    public static String convert(String sourceDdl, String fallbackName, String targetDbType) {
        return convert(sourceDdl, fallbackName, targetDbType, isOracleFamily(targetDbType));
    }

    public static String convert(String sourceDdl, String fallbackName, String targetDbType,
                                 boolean quoteOracleIdentifiers) {
        if (sourceDdl == null || sourceDdl.isBlank()) {
            return sourceDdl;
        }
        String target = targetDbType == null ? "" : targetDbType.trim().toUpperCase(Locale.ROOT);
        if (is(target, "GENERAL JDBC")) {
            return sourceDdl;
        }
        if (is(target, "MYSQL")) {
            return sourceDdl;
        }
        if (is(target, "SQLITE")) {
            throw new IllegalArgumentException("target database does not support sequences: " + targetDbType);
        }

        SequenceSpec spec = parse(sourceDdl, fallbackName);
        if (spec.name().isBlank()) {
            return sourceDdl;
        }
        if (isPostgresFamily(target)) {
            return buildPostgres(spec);
        }
        if (isOracleFamily(target)) {
            return buildOracle(spec, quoteOracleIdentifiers);
        }
        if (is(target, "SQLSERVER")) {
            return buildSqlServer(spec);
        }
        if (is(target, "DB2")) {
            return buildDb2(spec);
        }
        if (isInformixFamily(target)) {
            return buildInformixFamily(spec);
        }
        return sourceDdl;
    }

    private static String buildOracle(SequenceSpec spec, boolean quoteIdentifiers) {
        StringBuilder ddl = new StringBuilder("CREATE SEQUENCE ")
                .append(quoteIdentifiers ? quoteOracle(spec.name()) : unquotedUpper(spec.name()));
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
            ddl.append(" CACHE ").append(spec.cache());
        } else if (Boolean.FALSE.equals(spec.cacheSpecified())) {
            ddl.append(" NOCACHE");
        }
        ddl.append(spec.order() ? " ORDER" : " NOORDER");
        ddl.append(spec.cycle() ? " CYCLE" : " NOCYCLE");
        return ddl.append(';').toString();
    }

    private static String buildOracleCompatibility(SequenceSpec spec) {
        StringBuilder ddl = new StringBuilder("CREATE SEQUENCE ")
                .append(unquotedUpper(spec.name()));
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
            ddl.append(" CACHE ").append(spec.cache());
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
        String start = requireSignedLong(value(START_WITH, ddl), "START WITH");
        String increment = requireSignedLong(value(INCREMENT_BY, ddl), "INCREMENT BY");
        String minValue = signedLongOrNull(value(MIN_VALUE, ddl));
        String maxValue = signedLongOrNull(value(MAX_VALUE, ddl));
        String cache = nonNegativeLongOrNull(value(CACHE_SIZE, ddl));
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

    private static String buildPostgres(SequenceSpec spec) {
        List<String> lines = new ArrayList<>();
        lines.add("CREATE SEQUENCE " + quotePostgres(spec.name()));
        appendCommonNumberOptions(lines, spec, "NO MINVALUE", "NO MAXVALUE");
        if (Boolean.TRUE.equals(spec.cacheSpecified())) {
            lines.add("CACHE " + spec.cache());
        } else if (Boolean.FALSE.equals(spec.cacheSpecified())) {
            lines.add("CACHE 1");
        }
        lines.add(spec.cycle() ? "CYCLE" : "NO CYCLE");
        return String.join("\n    ", lines) + ";";
    }

    private static String buildSqlServer(SequenceSpec spec) {
        List<String> lines = new ArrayList<>();
        lines.add("CREATE SEQUENCE " + quoteSqlServer(spec.name()));
        appendCommonNumberOptions(lines, spec, null, null);
        if (Boolean.TRUE.equals(spec.cacheSpecified())) {
            lines.add("CACHE " + spec.cache());
        } else if (Boolean.FALSE.equals(spec.cacheSpecified())) {
            lines.add("NO CACHE");
        }
        lines.add(spec.cycle() ? "CYCLE" : "NO CYCLE");
        return String.join("\n    ", lines) + ";";
    }

    private static String buildDb2(SequenceSpec spec) {
        List<String> lines = new ArrayList<>();
        lines.add("CREATE SEQUENCE " + quoteDb2(spec.name()));
        lines.add("AS BIGINT");
        appendCommonNumberOptions(lines, spec, "NO MINVALUE", "NO MAXVALUE");
        if (Boolean.TRUE.equals(spec.cacheSpecified())) {
            lines.add("CACHE " + spec.cache());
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
        if (spec.maxValue() != null) {
            ddl.append(" MAXVALUE ").append(spec.maxValue());
        }
        if (spec.minValue() != null) {
            ddl.append(" MINVALUE ").append(spec.minValue());
        }
        ddl.append(spec.cycle() ? " CYCLE" : " NOCYCLE");
        if (Boolean.TRUE.equals(spec.cacheSpecified())) {
            ddl.append(" CACHE ").append(spec.cache());
        } else if (Boolean.FALSE.equals(spec.cacheSpecified())) {
            ddl.append(" NOCACHE");
        }
        ddl.append(spec.order() ? " ORDER" : " NOORDER");
        return ddl.append(';').toString();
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

    private static String requireSignedLong(String value, String option) {
        if (value == null) {
            return null;
        }
        String normalized = signedLongOrNull(value);
        if (normalized == null) {
            throw new IllegalArgumentException(
                    "sequence " + option + " exceeds target BIGINT range: " + value);
        }
        return normalized;
    }

    private static String signedLongOrNull(String value) {
        if (value == null) {
            return null;
        }
        BigInteger number = new BigInteger(value);
        if (number.compareTo(BigInteger.valueOf(Long.MIN_VALUE)) < 0
                || number.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
            return null;
        }
        return value;
    }

    private static String nonNegativeLongOrNull(String value) {
        if (value == null) {
            return null;
        }
        BigInteger number = new BigInteger(value);
        if (number.signum() < 0 || number.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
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

    private static String quotePostgres(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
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
