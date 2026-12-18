package com.dbboys.core;

import com.dbboys.core.PlatformCapability;
import com.dbboys.model.TreeData;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Object names visible in the metadata tree and migration editor. DDL export
 * uses this snapshot so hidden system objects cannot reappear through a
 * dialect-specific export query.
 */
public final class DatabaseObjectVisibility {

    private static final Pattern CREATE_OBJECT = Pattern.compile(
            "(?is)\\bCREATE\\s+(?:OR\\s+REPLACE\\s+)?"
                    + "(?:(?:[A-Za-z_$#][A-Za-z0-9_$#]*|[^\\w\\s])\\s*)*?"
                    + "\\b(TYPE\\s+BODY|PACKAGE\\s+BODY|MATERIALIZED\\s+VIEW|"
                    + "TABLE|VIEW|SEQUENCE|SYNONYM|TYPE|PACKAGE|PROCEDURE|FUNCTION|"
                    + "TRIGGER|INDEX|QUEUE)\\b\\s+");
    private static final Pattern ALTER_TABLE = Pattern.compile(
            "(?is)\\bALTER\\s+TABLE\\s+");
    private static final Pattern COMMENT_ON = Pattern.compile(
            "(?is)\\bCOMMENT\\s+ON\\s+(TABLE|COLUMN|INDEX)\\s+");

    enum Kind {
        TABLE, VIEW, SEQUENCE, SYNONYM, TYPE, PACKAGE, PROCEDURE, FUNCTION,
        TRIGGER, INDEX, QUEUE, SCHEDULER_JOB
    }

    private final Map<Kind, Set<String>> names;

    DatabaseObjectVisibility(Map<Kind, Set<String>> names) {
        this.names = Map.copyOf(names);
    }

    public static DatabaseObjectVisibility capture(MetadataRepository metadata,
                                                   DatabasePlatform platform,
                                                   Connection conn,
                                                   String databaseName) throws SQLException {
        Map<Kind, Set<String>> visible = new HashMap<>();
        visible.put(Kind.TABLE, names(metadata.getUserTables(conn, databaseName), TreeData::getName));
        visible.put(Kind.VIEW, names(metadata.getViews(conn, databaseName), TreeData::getName));
        visible.put(Kind.TRIGGER, names(metadata.getTriggers(conn, databaseName), TreeData::getName));
        visible.put(Kind.INDEX, names(metadata.getIndexes(conn, databaseName), TreeData::getName));
        if (platform == null || platform.has(PlatformCapability.SUPPORTS_SEQUENCES_FOLDER)) {
            visible.put(Kind.SEQUENCE, names(metadata.getSequences(conn, databaseName), TreeData::getName));
        }
        if (platform == null || platform.has(PlatformCapability.SUPPORTS_SYNONYMS_FOLDER)) {
            visible.put(Kind.SYNONYM, names(metadata.getSynonyms(conn, databaseName), TreeData::getName));
        }
        boolean filterProcedureType = metadata.hasSysProcTypeColumn(conn);
        if (platform == null || platform.has(PlatformCapability.SUPPORTS_FUNCTIONS_FOLDER)) {
            visible.put(Kind.FUNCTION,
                    names(metadata.getFunctions(conn, databaseName, filterProcedureType), TreeData::getName));
        }
        if (platform == null || platform.has(PlatformCapability.SUPPORTS_PROCEDURES_FOLDER)) {
            visible.put(Kind.PROCEDURE,
                    names(metadata.getProcedures(conn, databaseName, filterProcedureType), TreeData::getName));
        }
        if (platform == null || platform.has(PlatformCapability.SUPPORTS_PACKAGES)) {
            visible.put(Kind.PACKAGE, names(metadata.getPackages(conn, databaseName), TreeData::getName));
        }
        if (platform == null || platform.has(PlatformCapability.SUPPORTS_OBJECT_TYPES_FOLDER)) {
            visible.put(Kind.TYPE, names(metadata.getObjectTypes(conn, databaseName), TreeData::getName));
        }
        if (platform == null || platform.has(PlatformCapability.SUPPORTS_OBJECT_QUEUES_FOLDER)) {
            visible.put(Kind.QUEUE, names(metadata.getQueues(conn, databaseName), TreeData::getName));
        }
        if (platform == null || platform.has(PlatformCapability.SUPPORTS_SCHEDULER_JOBS_FOLDER)) {
            visible.put(Kind.SCHEDULER_JOB,
                    normalizedStrings(metadata.getSchedulerJobNames(conn, databaseName)));
        }
        return new DatabaseObjectVisibility(visible);
    }

    public DdlSink filter(DdlSink target) {
        if (target == null) {
            return null;
        }
        return new DdlSink() {
            private boolean suppressNextTerminator;

            @Override
            public void append(String text) {
                if (text == null) {
                    return;
                }
                ObjectRef ref = findObjectRef(text);
                if (ref != null && !isVisible(ref)) {
                    suppressNextTerminator = true;
                    return;
                }
                boolean terminatorOnly = isTerminatorOnly(text);
                if (suppressNextTerminator && terminatorOnly) {
                    suppressNextTerminator = false;
                    return;
                }
                if (!terminatorOnly && !text.isBlank()) {
                    suppressNextTerminator = false;
                }
                if (!text.isEmpty()) {
                    target.append(text);
                }
            }
        };
    }

    private boolean isVisible(ObjectRef ref) {
        Set<String> visible = names.get(ref.kind());
        return visible == null || visible.contains(normalize(ref.name()));
    }

    /** Terminators are emitted separately by some DDL repositories. */
    private static boolean isTerminatorOnly(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        boolean found = false;
        for (String line : text.split("\\R", -1)) {
            String token = line.strip();
            if (token.isEmpty()) {
                continue;
            }
            if (!"/".equals(token) && !";".equals(token)) {
                return false;
            }
            found = true;
        }
        return found;
    }

    private static ObjectRef findObjectRef(String ddl) {
        Matcher create = CREATE_OBJECT.matcher(ddl);
        if (create.find()) {
            Kind kind = kindOf(create.group(1));
            String name = readName(ddl, create.end());
            if (kind != null && !name.isBlank()) {
                return new ObjectRef(kind, name);
            }
        }
        Matcher alter = ALTER_TABLE.matcher(ddl);
        if (alter.find()) {
            String name = readName(ddl, alter.end());
            if (!name.isBlank()) {
                return new ObjectRef(Kind.TABLE, name);
            }
        }
        Matcher comment = COMMENT_ON.matcher(ddl);
        if (comment.find()) {
            String name = readName(ddl, comment.end());
            Kind kind;
            if ("COLUMN".equalsIgnoreCase(comment.group(1))) {
                name = parentTableName(name);
                kind = Kind.TABLE;
            } else {
                kind = kindOf(comment.group(1));
            }
            if (kind != null && !name.isBlank()) {
                return new ObjectRef(kind, name);
            }
        }
        return null;
    }

    private static Kind kindOf(String type) {
        String value = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        return switch (value) {
            case "TABLE" -> Kind.TABLE;
            case "VIEW", "MATERIALIZED VIEW" -> Kind.VIEW;
            case "SEQUENCE" -> Kind.SEQUENCE;
            case "SYNONYM" -> Kind.SYNONYM;
            case "TYPE", "TYPE BODY" -> Kind.TYPE;
            case "PACKAGE", "PACKAGE BODY" -> Kind.PACKAGE;
            case "PROCEDURE" -> Kind.PROCEDURE;
            case "FUNCTION" -> Kind.FUNCTION;
            case "TRIGGER" -> Kind.TRIGGER;
            case "INDEX" -> Kind.INDEX;
            case "QUEUE" -> Kind.QUEUE;
            default -> null;
        };
    }

    private static String readName(String ddl, int start) {
        int index = skipWhitespace(ddl, start);
        if (matchesWord(ddl, index, "IF")) {
            int next = skipWhitespace(ddl, index + 2);
            if (matchesWord(ddl, next, "NOT")) {
                int exists = skipWhitespace(ddl, next + 3);
                if (matchesWord(ddl, exists, "EXISTS")) {
                    index = skipWhitespace(ddl, exists + 6);
                }
            }
        }
        if (matchesWord(ddl, index, "ONLY")) {
            index = skipWhitespace(ddl, index + 4);
        }
        int end = scanQualifiedIdentifier(ddl, index);
        return end > index ? ddl.substring(index, end) : "";
    }

    private static String parentTableName(String qualifiedColumn) {
        int dot = qualifiedColumn.lastIndexOf('.');
        return dot > 0 ? qualifiedColumn.substring(0, dot) : qualifiedColumn;
    }

    private static int scanQualifiedIdentifier(String sql, int start) {
        int i = start;
        while (i < sql.length()) {
            char ch = sql.charAt(i);
            if (ch == '"' || ch == '`') {
                i = scanQuoted(sql, i, ch);
            } else if (ch == '[') {
                int end = sql.indexOf(']', i + 1);
                i = end < 0 ? sql.length() : end + 1;
            } else {
                while (i < sql.length() && !Character.isWhitespace(sql.charAt(i))
                        && ".,();".indexOf(sql.charAt(i)) < 0) {
                    i++;
                }
            }
            if (i < sql.length() && sql.charAt(i) == '.') {
                i++;
                continue;
            }
            break;
        }
        return i;
    }

    private static int scanQuoted(String sql, int start, char quote) {
        int i = start + 1;
        while (i < sql.length()) {
            if (sql.charAt(i) == quote) {
                if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return sql.length();
    }

    private static int skipWhitespace(String sql, int start) {
        int i = start;
        while (i < sql.length() && Character.isWhitespace(sql.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean matchesWord(String sql, int index, String word) {
        if (index < 0 || index + word.length() > sql.length()
                || !sql.regionMatches(true, index, word, 0, word.length())) {
            return false;
        }
        int end = index + word.length();
        return (index == 0 || !Character.isJavaIdentifierPart(sql.charAt(index - 1)))
                && (end == sql.length() || !Character.isJavaIdentifierPart(sql.charAt(end)));
    }

    private static String normalize(String name) {
        String value = name == null ? "" : name.trim();
        int dot = value.lastIndexOf('.');
        if (dot >= 0) {
            value = value.substring(dot + 1).trim();
        }
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"')
                    || (first == '`' && last == '`')
                    || (first == '[' && last == ']')) {
                value = value.substring(1, value.length() - 1)
                        .replace("\"\"", "\"").replace("``", "`").replace("]]", "]");
            }
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static Set<String> normalizedStrings(List<String> values) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        Set<String> result = new HashSet<>();
        for (String value : values) {
            String normalized = normalize(value);
            if (!normalized.isBlank()) {
                result.add(normalized);
            }
        }
        return Set.copyOf(result);
    }

    private static <T> Set<String> names(List<T> values, Function<T, String> name) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        Set<String> result = new HashSet<>();
        for (T value : values) {
            if (value == null) {
                continue;
            }
            String normalized = normalize(name.apply(value));
            if (!normalized.isBlank()) {
                result.add(normalized);
            }
        }
        return Set.copyOf(result);
    }

    private record ObjectRef(Kind kind, String name) {
    }
}
