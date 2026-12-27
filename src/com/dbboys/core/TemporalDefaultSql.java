package com.dbboys.core;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normalizes temporal default expressions and renders them in the syntax of a
 * target database product and SQLMODE.
 */
public final class TemporalDefaultSql {

    private static final String DATETIME_QUALIFIER =
            "(?:YEAR|MONTH|DAY|HOUR|MINUTE|SECOND"
                    + "|FRACTION(?:\\s*\\(\\s*[1-5]\\s*\\))?)";
    private static final Pattern QUALIFIED_CURRENT = Pattern.compile(
            "CURRENT YEAR TO (" + DATETIME_QUALIFIER + ")");
    private static final Pattern QUALIFIED_SYSDATE = Pattern.compile(
            "SYSDATE (?:YEAR TO )?" + DATETIME_QUALIFIER);

    private enum Form {
        TODAY, CURRENT_DATE, CURRENT_TIME, CURRENT, CURRENT_TIMESTAMP,
        SYSDATE, SYSTIMESTAMP, LOCALTIMESTAMP, QUALIFIED_CURRENT
    }

    private enum Kind {
        DATE, DATETIME
    }

    private enum Target {
        ORACLE, GBASE_ORACLE, INFORMIX, MYSQL, POSTGRESQL,
        SQLSERVER, SQLITE, ANSI
    }

    private record Parsed(
            Form form, Kind kind, String qualifier) {
    }

    private TemporalDefaultSql() {
    }

    /**
     * Maps a recognized temporal default expression to the target dialect.
     * Returns {@code null} when the expression is not a recognized temporal
     * default, allowing the caller to apply normal expression validation.
     */
    public static String map(String expression, String targetDbType) {
        return map(expression, targetDbType, targetDbType);
    }

    /**
     * @param targetDbType        semantic target SQLMODE or product db type
     * @param targetProductDbType physical target database product
     */
    public static String map(String expression, String targetDbType,
                             String targetProductDbType) {
        Parsed parsed = parse(expression);
        if (parsed == null) {
            return null;
        }
        return render(parsed, target(targetDbType, targetProductDbType));
    }

    private static Parsed parse(String expression) {
        if (expression == null) {
            return null;
        }
        String normalized = stripOuterParentheses(
                expression.replace("\u0000", "").trim());
        normalized = normalized.toUpperCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .trim();
        if (normalized.isEmpty()) {
            return null;
        }
        if ("TODAY".equals(normalized)) {
            return new Parsed(Form.TODAY, Kind.DATE, "");
        }
        if ("CURRENT_DATE".equals(normalized)
                || "CURRENT DATE".equals(normalized)
                || "CURRENT_DATE()".equals(normalized)
                || "CURDATE()".equals(normalized)) {
            return new Parsed(Form.CURRENT_DATE, Kind.DATE, "");
        }
        if ("CURRENT_TIME".equals(normalized)
                || "CURRENT TIME".equals(normalized)
                || "CURRENT_TIME()".equals(normalized)
                || "CURTIME()".equals(normalized)) {
            return new Parsed(Form.CURRENT_TIME, Kind.DATETIME, "");
        }
        if ("'NOW'".equals(normalized)
                || normalized.matches("NOW\\s*\\(\\s*\\d*\\s*\\)")
                || "PG_SYSTIMESTAMP()".equals(normalized)
                || "CLOCK_TIMESTAMP()".equals(normalized)) {
            return new Parsed(Form.CURRENT_TIMESTAMP, Kind.DATETIME, "");
        }
        if ("CURRENT_TIMESTAMP".equals(normalized)
                || "CURRENT TIMESTAMP".equals(normalized)
                || "CURRENT_TIMESTAMP()".equals(normalized)
                || normalized.matches("CURRENT_TIMESTAMP\\s*\\(\\s*\\d+\\s*\\)")) {
            return new Parsed(Form.CURRENT_TIMESTAMP, Kind.DATETIME, "");
        }
        if ("SYSDATE".equals(normalized) || "SYSDATE()".equals(normalized)
                || QUALIFIED_SYSDATE.matcher(normalized).matches()) {
            return new Parsed(Form.SYSDATE, Kind.DATETIME, "");
        }
        if ("SYSTIMESTAMP".equals(normalized)) {
            return new Parsed(Form.SYSTIMESTAMP, Kind.DATETIME, "");
        }
        if ("LOCALTIMESTAMP".equals(normalized)
                || "LOCALTIME".equals(normalized)) {
            return new Parsed(Form.LOCALTIMESTAMP, Kind.DATETIME, "");
        }
        if ("CURRENT".equals(normalized)) {
            return new Parsed(Form.CURRENT, Kind.DATETIME, "");
        }
        Matcher qualified = QUALIFIED_CURRENT.matcher(normalized);
        if (qualified.matches()) {
            String qualifier = qualified.group(1).replaceAll("\\s+", "");
            return new Parsed(Form.QUALIFIED_CURRENT,
                    Kind.DATETIME, qualifier);
        }
        return null;
    }

    private static String render(Parsed parsed, Target target) {
        if (parsed.form() == Form.CURRENT_TIME) {
            return switch (target) {
                case INFORMIX, GBASE_ORACLE -> "CURRENT HOUR TO SECOND";
                case ORACLE -> "TO_CHAR(SYSDATE,'HH24:MI:SS')";
                case POSTGRESQL, MYSQL, SQLITE, ANSI -> "CURRENT_TIME";
                default -> null;
            };
        }
        if (parsed.form() == Form.TODAY
                || parsed.form() == Form.CURRENT_DATE
                || parsed.kind() == Kind.DATE) {
            return renderCurrentDate(target);
        }
        if (parsed.form() == Form.QUALIFIED_CURRENT) {
            if (target == Target.INFORMIX) {
                return "CURRENT YEAR TO " + parsed.qualifier();
            }
            if ("DAY".equals(parsed.qualifier())
                    || "MONTH".equals(parsed.qualifier())) {
                return renderCurrentDate(target);
            }
        }
        return renderCurrentDatetime(parsed.form(), target);
    }

    private static String renderCurrentDate(Target target) {
        return switch (target) {
            case INFORMIX -> "TODAY";
            case SQLSERVER -> "CAST(CURRENT_TIMESTAMP AS DATE)";
            default -> "CURRENT_DATE";
        };
    }

    private static String renderCurrentDatetime(Form form, Target target) {
        return switch (target) {
            case GBASE_ORACLE -> "SYSDATE";
            case ORACLE -> switch (form) {
                case SYSDATE -> "SYSDATE";
                case SYSTIMESTAMP -> "SYSTIMESTAMP";
                case LOCALTIMESTAMP -> "LOCALTIMESTAMP";
                default -> "CURRENT_TIMESTAMP";
            };
            case INFORMIX -> "CURRENT YEAR TO SECOND";
            default -> "CURRENT_TIMESTAMP";
        };
    }

    private static Target target(String targetDbType, String targetProductDbType) {
        String mode = normalize(targetDbType);
        String product = normalize(targetProductDbType);
        if ("GBASE 8S".equals(product) && "ORACLE".equals(mode)) {
            return Target.GBASE_ORACLE;
        }
        return switch (mode) {
            case "ORACLE", "DAMENG" -> Target.ORACLE;
            case "MYSQL" -> Target.MYSQL;
            case "POSTGRESQL", "KINGBASE", "GBASE 8C", "OPENGAUSS" ->
                    Target.POSTGRESQL;
            case "GBASE 8S", "GBASE", "INFORMIX" -> Target.INFORMIX;
            case "SQLSERVER" -> Target.SQLSERVER;
            case "SQLITE" -> Target.SQLITE;
            default -> Target.ANSI;
        };
    }

    private static String stripOuterParentheses(String expression) {
        String normalized = expression;
        while (normalized.startsWith("(") && normalized.endsWith(")")
                && normalized.length() > 2
                && hasMatchingOuterParentheses(normalized)) {
            normalized = normalized.substring(1, normalized.length() - 1).trim();
        }
        return normalized;
    }

    private static boolean hasMatchingOuterParentheses(String expression) {
        int depth = 0;
        for (int i = 0; i < expression.length(); i++) {
            char ch = expression.charAt(i);
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
                if (depth == 0 && i < expression.length() - 1) {
                    return false;
                }
            }
        }
        return depth == 0;
    }

    private static String normalize(String value) {
        return value == null ? ""
                : value.trim().toUpperCase(Locale.ROOT);
    }
}
