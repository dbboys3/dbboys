package com.dbboys.infra.util;

import com.dbboys.model.Connect;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Quotes table identifiers for data export SQL using the target dialect rules. */
public final class SqlIdentifierUtil {

    private SqlIdentifierUtil() {
    }

    public static String qualifiedTable(Connect connect, String owner, String table) {
        String tableName = table == null ? "" : table.trim();
        String ownerName = owner == null ? "" : owner.trim();
        if (ownerName.isBlank()) {
            return quoteQualifiedPath(connect, tableName);
        }
        return quoteIdentifier(connect, ownerName) + "." + quoteIdentifier(connect, tableName);
    }

    public static String quoteIdentifier(Connect connect, String identifier) {
        if (connect == null) {
            return quotePath(identifier, "", "");
        }
        return quoteIdentifier(identifier, connect.getDbtype(), connect.getSqlmode());
    }

    public static String quotePath(String qualifiedName, String dbType, String sqlMode) {
        String value = qualifiedName == null ? "" : qualifiedName.trim();
        if (value.isBlank()) {
            return "";
        }
        String product = dbType == null ? "" : dbType.trim().toUpperCase(Locale.ROOT);
        String mode = sqlMode == null ? "" : sqlMode.trim().toUpperCase(Locale.ROOT);
        if ("INFORMIX".equals(product) || ("GBASE 8S".equals(product) && !mode.contains("MYSQL"))) {
            return value;
        }
        List<String> quoted = new ArrayList<>();
        for (String part : splitQualifiedName(value)) {
            quoted.add(quoteIdentifier(part.trim(), product, mode));
        }
        return String.join(".", quoted);
    }

    private static String quoteIdentifier(String identifier, String dbType, String sqlMode) {
        String value = identifier == null ? "" : identifier.trim();
        if (value.isEmpty() || alreadyQuoted(value)) {
            return value;
        }
        String product = dbType == null ? "" : dbType.trim().toUpperCase(Locale.ROOT);
        String mode = sqlMode == null ? "" : sqlMode.trim().toUpperCase(Locale.ROOT);
        if ("MYSQL".equals(product)
                || ("GBASE 8S".equals(product) && mode.contains("MYSQL"))) {
            return "`" + value.replace("`", "``") + "`";
        }
        if ("SQLSERVER".equals(product)) {
            return "[" + value.replace("]", "]]") + "]";
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    /** Oracle-family metadata object path, always using double-quoted identifiers. */
    public static String quoteOraclePath(String qualifiedName) {
        String value = qualifiedName == null ? "" : qualifiedName.trim();
        if (value.isBlank()) {
            return "";
        }
        List<String> quoted = new ArrayList<>();
        for (String part : splitQualifiedName(value)) {
            String segment = part.trim();
            if (segment.isEmpty() || alreadyQuoted(segment)) {
                quoted.add(segment);
            } else {
                quoted.add("\"" + segment.replace("\"", "\"\"") + "\"");
            }
        }
        return String.join(".", quoted);
    }

    private static String quoteQualifiedPath(Connect connect, String name) {
        if (name.isBlank()) {
            return "";
        }
        List<String> parts = splitQualifiedName(name);
        List<String> quoted = new ArrayList<>(parts.size());
        for (String part : parts) {
            quoted.add(quoteIdentifier(connect, part));
        }
        return String.join(".", quoted);
    }

    private static List<String> splitQualifiedName(String name) {
        List<String> parts = new ArrayList<>();
        StringBuilder part = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (quote == 0 && (ch == '"' || ch == '`')) {
                quote = ch;
                part.append(ch);
            } else if (quote == '[' && ch == ']') {
                quote = 0;
                part.append(ch);
            } else if (quote == '[' && ch == '[' && i + 1 < name.length()
                    && name.charAt(i + 1) == '[') {
                part.append(ch).append(name.charAt(++i));
            } else if (quote != 0 && ch == quote) {
                part.append(ch);
                if (i + 1 < name.length() && name.charAt(i + 1) == quote) {
                    part.append(name.charAt(++i));
                } else {
                    quote = 0;
                }
            } else if (quote == 0 && ch == '[') {
                quote = '[';
                part.append(ch);
            } else if (quote == 0 && ch == '.') {
                parts.add(part.toString().trim());
                part.setLength(0);
            } else {
                part.append(ch);
            }
        }
        parts.add(part.toString().trim());
        return parts;
    }

    private static boolean alreadyQuoted(String value) {
        if (value.length() < 2) {
            return false;
        }
        char first = value.charAt(0);
        char last = value.charAt(value.length() - 1);
        return (first == '"' && last == '"')
                || (first == '`' && last == '`')
                || (first == '[' && last == ']');
    }
}
