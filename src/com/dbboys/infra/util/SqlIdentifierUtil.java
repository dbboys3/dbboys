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
        String value = identifier == null ? "" : identifier.trim();
        if (value.isEmpty() || alreadyQuoted(value)) {
            return value;
        }
        String dbType = connect == null || connect.getDbtype() == null
                ? "" : connect.getDbtype().trim().toUpperCase(Locale.ROOT);
        String sqlMode = connect == null || connect.getSqlmode() == null
                ? "" : connect.getSqlmode().toUpperCase(Locale.ROOT);
        if ("MYSQL".equals(dbType)
                || (("GBASE 8S".equals(dbType) || "INFORMIX".equals(dbType))
                && sqlMode.contains("MYSQL"))) {
            return "`" + value.replace("`", "``") + "`";
        }
        if ("SQLSERVER".equals(dbType)) {
            return "[" + value.replace("]", "]]") + "]";
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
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
