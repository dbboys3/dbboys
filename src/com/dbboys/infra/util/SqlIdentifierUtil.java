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
        if (isInformixFamilyProduct(connect)) {
            // GBase 8s / Informix owner is not a schema; export runs inside the current database.
            return quoteQualifiedPath(connect, lastIdentifierSegment(tableName));
        }
        if (ownerName.isBlank()) {
            return quoteQualifiedPath(connect, tableName);
        }
        return quoteIdentifier(connect, ownerName) + "." + quoteIdentifier(connect, tableName);
    }

    public static String sqlInsertPrefix(String tableName, String insertColumnsSql) {
        String target = tableName == null || tableName.isBlank() ? "dbboys_resultset_table" : tableName.trim();
        String columns = insertColumnsSql == null ? "" : insertColumnsSql.trim();
        return "insert into " + target + (columns.isEmpty() ? "" : " (" + columns + ")") + " values";
    }

    /** Data exports target the current database/schema without repeating its qualifier. */
    public static String sqlInsertTableName(String dbType, String qualifiedTableName) {
        String value = qualifiedTableName == null ? "" : qualifiedTableName.trim();
        if ("MYSQL".equalsIgnoreCase(dbType) || "MARIADB".equalsIgnoreCase(dbType)
                || "ORACLE".equalsIgnoreCase(dbType) || "DAMENG".equalsIgnoreCase(dbType)) {
            return lastIdentifierSegment(value);
        }
        return value;
    }

    private static boolean isInformixFamilyProduct(Connect connect) {
        if (connect == null || connect.getDbtype() == null) {
            return false;
        }
        String product = connect.getDbtype().trim();
        return "GBASE 8S".equalsIgnoreCase(product)
                || "INFORMIX".equalsIgnoreCase(product);
    }

    private static String lastIdentifierSegment(String name) {
        String value = name == null ? "" : name.trim();
        if (value.isBlank()) {
            return "";
        }
        List<String> parts = splitQualifiedName(value);
        for (int i = parts.size() - 1; i >= 0; i--) {
            String part = parts.get(i).trim();
            if (part.isEmpty()) {
                continue;
            }
            int cut = part.lastIndexOf(':');
            if (cut >= 0) {
                part = part.substring(cut + 1).trim();
            }
            if (!part.isEmpty()) {
                return part;
            }
        }
        return value;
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
        if ("INFORMIX".equals(product) || "GBASE 8S".equals(product)) {
            return value;
        }
        List<String> quoted = new ArrayList<>();
        for (String part : splitQualifiedName(value)) {
            quoted.add(quoteIdentifier(part.trim(), product, mode));
        }
        return String.join(".", quoted);
    }

    /** Quotes one identifier using the supplied product/mode rules. */
    public static String quoteIdentifier(String identifier, String dbType, String sqlMode) {
        String value = identifier == null ? "" : identifier.trim();
        if (value.isEmpty() || alreadyQuoted(value)) {
            return value;
        }
        String product = dbType == null ? "" : dbType.trim().toUpperCase(Locale.ROOT);
        if ("INFORMIX".equals(product) || "GBASE 8S".equals(product)) {
            return value;
        }
        if ("MYSQL".equals(product)) {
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

    /**
     * Identifier used when addressing an existing target object (DROP/TRUNCATE).
     * Applies the target product's default case and quote style so it matches
     * how DDL-created objects are actually stored.
     */
    public static String defaultTargetIdentifier(String qualifiedName,
                                                 String dbType, String sqlMode) {
        String value = qualifiedName == null ? "" : qualifiedName.trim();
        if (value.isBlank()) {
            return value;
        }
        String product = dbType == null ? "" : dbType.trim().toUpperCase(Locale.ROOT);
        if ("SQLITE".equals(product)) {
            return value;
        }
        if ("INFORMIX".equals(product) || "GBASE 8S".equals(product)) {
            return value;
        }
        boolean mysql = "MYSQL".equals(product);
        if (mysql) {
            return mapTargetParts(value, false, true, "`");
        }
        if ("POSTGRESQL".equals(product) || "KINGBASE".equals(product)
                || "OPENGAUSS".equals(product) || "GBASE 8C".equals(product)) {
            return mapTargetParts(value, false, true, "\"");
        }
        if ("ORACLE".equals(product) || "DAMENG".equals(product)
                || "DB2".equals(product)) {
            return mapTargetParts(value, true, false, "\"");
        }
        if ("SQLSERVER".equals(product)) {
            return mapTargetParts(value, false, false, "[");
        }
        return mapTargetParts(value, false, false, "\"");
    }

    private static String mapTargetParts(String qualifiedName, boolean upperCase,
                                         boolean lowerCase, String quote) {
        List<String> parts = splitQualifiedName(qualifiedName);
        List<String> mapped = new ArrayList<>(parts.size());
        for (String part : parts) {
            String value = unquotePart(part);
            if (value.isEmpty()) {
                continue;
            }
            if (upperCase) {
                value = value.toUpperCase(Locale.ROOT);
            } else if (lowerCase) {
                value = value.toLowerCase(Locale.ROOT);
            }
            if ("[".equals(quote)) {
                mapped.add("[" + value.replace("]", "]]") + "]");
            } else {
                mapped.add(quote + value.replace(quote, quote + quote) + quote);
            }
        }
        return String.join(".", mapped);
    }

    private static String unquotePart(String part) {
        String value = part == null ? "" : part.trim();
        if (value.length() < 2) {
            return value;
        }
        char first = value.charAt(0);
        char last = value.charAt(value.length() - 1);
        if (first == '"' && last == '"') {
            return value.substring(1, value.length() - 1).replace("\"\"", "\"");
        }
        if (first == '`' && last == '`') {
            return value.substring(1, value.length() - 1).replace("``", "`");
        }
        if (first == '[' && last == ']') {
            return value.substring(1, value.length() - 1).replace("]]", "]");
        }
        return value;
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
