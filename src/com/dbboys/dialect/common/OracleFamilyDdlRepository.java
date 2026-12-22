package com.dbboys.dialect.common;

import com.dbboys.core.DdlRepository;
import com.dbboys.core.DdlSink;
import com.dbboys.core.MetadataRepository;
import com.dbboys.infra.db.SqlRunner;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;

import java.io.IOException;
import java.io.Reader;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.LongConsumer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Shared DDL export implementation for the Oracle family of dialects (Oracle, Dameng).
 * Dialect differences are isolated behind the hook methods below; everything else is verbatim shared.
 */
public abstract class OracleFamilyDdlRepository implements DdlRepository {

    private static final Logger log = LogManager.getLogger(OracleFamilyDdlRepository.class);
    protected static final int QUERY_TIMEOUT = 300;

    // ------------------------------------------------------------------
    // Dialect hooks
    // ------------------------------------------------------------------

    /** Fallback schema name when the connection does not report one (e.g. {@code "ORACLE"} / {@code "DAMENG"}). */
    protected abstract String defaultSchemaName();

    /** 导出统计复用的轻量元数据仓库（与元数据树对象列表同一实现）。 */
    protected abstract MetadataRepository metadataRepository();

    /** Session-level {@code DBMS_METADATA} transform setup. */
    protected abstract void configureMetadataTransform(Connection conn) throws SQLException;

    /** True when the dialect's DBMS_METADATA transform already omits the owner from generated DDL. */
    protected boolean metadataDdlOmitsSchema() {
        return false;
    }

    /**
     * Controls DBMS_METADATA table constraints. PK/UNIQUE/CHECK use the first flag,
     * foreign keys use the second; data-import export keeps only foreign keys deferred.
     */
    protected abstract void setEmbeddedTableConstraintsInMetadata(
            Connection conn, boolean constraints, boolean referentialConstraints) throws SQLException;

    /** Maps a logical object type to the dialect's {@code DBMS_METADATA.GET_DDL} type name. */
    protected String mapGetDdlObjectType(String objectType) {
        return objectType;
    }

    /**
     * Called when the {@code DBMS_METADATA.GET_DDL} query fails. Default rethrows; dialects may return
     * fallback DDL (or an empty string) instead.
     */
    protected String getDdlQueryFallback(Connection conn, String objectType, String objectName, String schema,
                                         SQLException error) throws SQLException {
        throw error;
    }

    /** Queue export (pre-data phase); dialects without queue support return {@code completed} unchanged. */
    protected abstract long appendQueuesDdl(Connection conn, DdlSink ddl, String schema,
                                            long completed, LongConsumer progressCallback) throws SQLException;

    /** Scheduler job export (pre-data phase); dialects without scheduler support return {@code completed} unchanged. */
    protected abstract long appendSchedulerJobsDdl(Connection conn, DdlSink ddl, String schema,
                                                   long completed, LongConsumer progressCallback) throws SQLException;

    @Override
    public abstract String printType(Connection conn, String objectName) throws SQLException;

    // ------------------------------------------------------------------
    // Shared implementation
    // ------------------------------------------------------------------

    private static final String SQL_COMMENTS = """
            SELECT table_name, column_name, comments FROM all_col_comments
            WHERE owner = ? AND comments IS NOT NULL
            ORDER BY table_name, column_name
            """;

    private static final String SQL_TABLE_COMMENTS = """
            SELECT table_name, comments FROM all_tab_comments
            WHERE owner = ? AND comments IS NOT NULL AND table_type = 'TABLE'
            ORDER BY table_name
            """;

    private static final String SQL_SINGLE_TABLE_COMMENT = """
            SELECT comments FROM all_tab_comments
            WHERE owner = ? AND table_name = ? AND comments IS NOT NULL
            """;

    private static final String SQL_SINGLE_TABLE_COLUMN_COMMENTS = """
            SELECT column_name, comments FROM all_col_comments
            WHERE owner = ? AND table_name = ? AND comments IS NOT NULL
            ORDER BY column_name
            """;

    protected String currentSchema(Connection conn) throws SQLException {
        try {
            String schema = conn.getSchema();
            if (schema != null && !schema.isBlank()) {
                return schema.trim();
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        String result = runner.queryOne(
                "SELECT sys_context('USERENV','CURRENT_SCHEMA') FROM dual",
                null, rs -> rs.getString(1));
        return result != null && !result.isBlank() ? result.trim() : defaultSchemaName();
    }

    private static final int CLOB_READ_CHUNK = 32_767;

    /**
     * Reads {@code DBMS_METADATA.GET_DDL} CLOB. Prefers {@link ResultSet#getClob(int)} (more reliable than
     * {@link ResultSet#getObject(int)} with some Oracle drivers), then reads in chunks to avoid single-call
     * {@link Clob#getSubString(long, int)} truncation; falls back to character stream when length is unknown.
     */
    protected static String readDdlClob(ResultSet rs, int columnIndex) throws SQLException {
        Clob clob = rs.getClob(columnIndex);
        if (rs.wasNull() || clob == null) {
            return rs.getString(columnIndex);
        }
        try {
            long len = clob.length();
            if (len > Integer.MAX_VALUE) {
                throw new SQLException("DDL CLOB length exceeds Java string limit");
            }
            if (len > 0) {
                StringBuilder sb = new StringBuilder((int) len);
                long pos = 1;
                while (pos <= len) {
                    int n = (int) Math.min(CLOB_READ_CHUNK, len - pos + 1);
                    sb.append(clob.getSubString(pos, n));
                    pos += n;
                }
                return sb.toString();
            }
            Reader reader = clob.getCharacterStream();
            if (reader == null) {
                return "";
            }
            try {
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[16384];
                int n;
                while ((n = reader.read(buf)) != -1) {
                    sb.append(buf, 0, n);
                }
                return sb.toString();
            } catch (IOException e) {
                throw new SQLException("Failed reading DDL CLOB", e);
            } finally {
                try {
                    reader.close();
                } catch (IOException ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
            }
        } finally {
            try {
                clob.free();
            } catch (SQLException ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        }
    }

    /** Heuristic: package / procedure source normally ends with an {@code END ...;} tail. */
    private static boolean plSqlLooksComplete(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return false;
        }
        return ddl.strip().matches("(?is).*\\bend\\b.*;\\s*$");
    }

    private static boolean startsWithIgnoreCase(String s, String prefix) {
        return s.length() >= prefix.length() && s.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    /** Index of first code token after leading whitespace, line comments, and block comments. */
    private static int skipLeadingSqlCommentsAndWhitespace(String ddl) {
        int i = 0;
        int n = ddl.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(ddl.charAt(i))) {
                i++;
            }
            if (i >= n) {
                break;
            }
            if (i + 1 < n && ddl.charAt(i) == '-' && ddl.charAt(i + 1) == '-') {
                while (i < n && ddl.charAt(i) != '\n' && ddl.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            if (i + 1 < n && ddl.charAt(i) == '/' && ddl.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(ddl.charAt(i) == '*' && ddl.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(n, i + 2);
                continue;
            }
            break;
        }
        return i;
    }

    /**
     * Trim trailing spaces per line, normalize newlines, collapse runs of blank lines (keeps at most one blank line).
     */
    private static String normalizePlSqlInternalWhitespace(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        String t = ddl.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = t.split("\n", -1);
        StringBuilder sb = new StringBuilder(t.length());
        for (int i = 0; i < lines.length; i++) {
            sb.append(lines[i].stripTrailing());
            if (i < lines.length - 1) {
                sb.append('\n');
            }
        }
        t = sb.toString().replaceAll("\n{3,}", "\n\n");
        return t.stripLeading();
    }

    /**
     * {@link #normalizePlSqlInternalWhitespace} does not squeeze spaces <em>between</em> tokens on one line.
     * {@code DBMS_METADATA.GET_DDL} often pads heavily after {@code PACKAGE} / {@code PACKAGE BODY}; procedures
     * and functions are usually tighter, which is why packages looked worse.
     */
    private static String collapseHeaderLineKeywordSpacing(String line) {
        if (line == null || line.isEmpty()) {
            return line;
        }
        String s = line;
        s = s.replaceAll("(?i)(\\bcreate)\\h{2,}(?=or\\b)", "$1 ");
        s = s.replaceAll("(?i)(\\bor)\\h{2,}(?=replace\\b)", "$1 ");
        s = s.replaceAll("(?i)(\\breplace)\\h{2,}(?=editionable\\b|editioning\\b|noneditionable\\b|package\\b|procedure\\b|function\\b|trigger\\b|type\\b)", "$1 ");
        s = s.replaceAll("(?i)(\\beditionable)\\h{2,}(?=package\\b|procedure\\b|function\\b|trigger\\b|type\\b)", "$1 ");
        s = s.replaceAll("(?i)(\\beditioning)\\h{2,}(?=package\\b|procedure\\b|function\\b|trigger\\b|type\\b)", "$1 ");
        s = s.replaceAll("(?i)(\\bnoneditionable)\\h{2,}(?=package\\b|procedure\\b|function\\b|trigger\\b|type\\b)", "$1 ");
        s = s.replaceAll("(?i)(\\bpackage\\s+body)\\h{2,}", "$1 ");
        s = s.replaceAll("(?i)(\\bpackage)\\h{2,}(?!body\\b)", "$1 ");
        s = s.replaceAll("(?i)(\\bprocedure)\\h{2,}", "$1 ");
        s = s.replaceAll("(?i)(\\bfunction)\\h{2,}", "$1 ");
        s = s.replaceAll("(?i)(\\btrigger)\\h{2,}", "$1 ");
        return s;
    }

    /**
     * Apply {@link #collapseHeaderLineKeywordSpacing} only on the opening DDL lines (after leading comments),
     * so we do not rewrite spaces inside arbitrary PL/SQL bodies or string literals below {@code BEGIN}.
     */
    private static String collapseMetadataKeywordSpacing(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        int start = skipLeadingSqlCommentsAndWhitespace(ddl);
        String prefix = ddl.substring(0, start);
        String code = ddl.substring(start);
        if (code.isEmpty()) {
            return ddl;
        }
        String[] lines = code.split("\n", -1);
        int budget = 16;
        for (int i = 0; i < lines.length && budget > 0; i++) {
            String raw = lines[i];
            String t = raw.stripLeading();
            if (t.isEmpty()) {
                continue;
            }
            if (t.startsWith("--")) {
                continue;
            }
            if (t.length() >= 5 && t.regionMatches(true, 0, "BEGIN", 0, 5)
                    && (t.length() == 5 || Character.isWhitespace(t.charAt(5)))) {
                break;
            }
            lines[i] = collapseHeaderLineKeywordSpacing(raw);
            budget--;
        }
        return prefix + String.join("\n", lines);
    }

    /** Removes the exported schema qualifier while preserving string literals and comments. */
    protected static String stripSchemaQualifier(String ddl, String schema) {
        if (ddl == null || ddl.isBlank() || schema == null || schema.isBlank()) {
            return ddl;
        }
        String expected = schema.trim();
        StringBuilder out = new StringBuilder(ddl.length());
        int i = 0;
        while (i < ddl.length()) {
            char ch = ddl.charAt(i);
            if (ch == '\'') {
                int end = quotedLiteralEnd(ddl, i, '\'');
                out.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '-' && i + 1 < ddl.length() && ddl.charAt(i + 1) == '-') {
                int end = i + 2;
                while (end < ddl.length() && ddl.charAt(end) != '\n' && ddl.charAt(end) != '\r') {
                    end++;
                }
                out.append(ddl, i, end);
                i = end;
                continue;
            }
            if (ch == '/' && i + 1 < ddl.length() && ddl.charAt(i + 1) == '*') {
                int close = ddl.indexOf("*/", i + 2);
                int end = close < 0 ? ddl.length() : close + 2;
                out.append(ddl, i, end);
                i = end;
                continue;
            }
            int qualifierEnd = schemaQualifierEnd(ddl, i, expected);
            if (qualifierEnd > i) {
                i = qualifierEnd;
                continue;
            }
            out.append(ch);
            i++;
        }
        return out.toString();
    }

    private static int quotedLiteralEnd(String text, int start, char quote) {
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

    private static int schemaQualifierEnd(String text, int start, String schema) {
        if (start > 0) {
            char previous = text.charAt(start - 1);
            if (previous == '.' || Character.isLetterOrDigit(previous)
                    || previous == '_' || previous == '$' || previous == '#' || previous == '"') {
                return start;
            }
        }
        int cursor = start;
        boolean quoted = text.charAt(cursor) == '"';
        if (quoted) {
            int end = quotedLiteralEnd(text, cursor, '"');
            if (end >= text.length() || text.charAt(end - 1) != '"') {
                return start;
            }
            String identifier = text.substring(cursor + 1, end - 1).replace("\"\"", "\"");
            if (!identifier.equals(schema)) {
                return start;
            }
            cursor = end;
        } else {
            if (!text.regionMatches(true, cursor, schema, 0, schema.length())) {
                return start;
            }
            cursor += schema.length();
            if (cursor < text.length()) {
                char next = text.charAt(cursor);
                if (Character.isLetterOrDigit(next) || next == '_' || next == '$' || next == '#') {
                    return start;
                }
            }
        }
        while (cursor < text.length() && Character.isWhitespace(text.charAt(cursor))) {
            cursor++;
        }
        if (cursor >= text.length() || text.charAt(cursor) != '.') {
            return start;
        }
        cursor++;
        while (cursor < text.length() && (text.charAt(cursor) == ' ' || text.charAt(cursor) == '\t')) {
            cursor++;
        }
        return cursor;
    }

    /**
     * Strip a trailing SQL*Plus {@code /} line, then ensure the unit ends with {@code ;}.
     * Does not append {@code /} (callers add a single {@code /} between exported units).
     */
    private static String ensureTrailingSemicolon(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        String t = ddl.stripTrailing();
        t = t.replaceFirst("(?s)\\n\\s*/\\s*$", "").stripTrailing();
        if (t.isEmpty()) {
            return ddl;
        }
        if (!t.endsWith(";")) {
            t = t + ";";
        }
        return t;
    }

    /** Single-unit DDL for UI: ensure a SQL*Plus {@code /} line after the final {@code ;}. */
    protected static String withTrailingSqlPlusSlash(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        String t = ddl.stripTrailing();
        if (t.endsWith("/")) {
            return t;
        }
        return t + "\n/";
    }

    /** Remove SQL*Plus terminators returned as part of an exported object DDL block. */
    private static String stripTrailingSqlPlusTerminators(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return "";
        }
        String text = ddl.strip();
        while (!text.isEmpty()) {
            int lineStart = text.lastIndexOf('\n') + 1;
            if (!"/".equals(text.substring(lineStart).strip())) {
                break;
            }
            text = text.substring(0, lineStart).stripTrailing();
        }
        return text;
    }

    /**
     * 库级与单表导出 SQL 脚本共用的单个对象 DDL 格式化：去尾部 SQL*Plus 终止行，
     * 非 PL/SQL 对象补分号，PL/SQL 对象补换行斜杠，段尾统一空行。
     */
    protected String formatSchemaObjectDdl(String objectType, String rawObjDdl) {
        String objDdl = stripTrailingSqlPlusTerminators(rawObjDdl);
        if (objDdl.isEmpty()) {
            return "";
        }
        boolean plsqlRoutine = "FUNCTION".equals(objectType) || "PROCEDURE".equals(objectType)
                || "TRIGGER".equals(objectType);
        StringBuilder formatted = new StringBuilder(objDdl.length() + 8);
        formatted.append(objDdl.stripTrailing());
        if (plsqlRoutine) {
            formatted.append(objDdl.startsWith("-- ERROR") ? "\n\n" : "\n/\n\n");
        } else {
            if (!objDdl.endsWith(";")) {
                formatted.append(";");
            }
            formatted.append("\n\n");
        }
        return formatted.toString();
    }

    /**
     * {@code DBMS_METADATA.GET_DDL('TYPE_BODY', …)} sometimes emits the same {@code CREATE TYPE BODY} unit twice
     * (seen with MAP/ORDER member types). When the second copy is identical, keep one.
     */
    private static final Pattern TYPE_BODY_HEADER_START = Pattern.compile(
            "^\\s*create\\s+(?:or\\s+replace\\s+)?(?:editionable\\s+|editioning\\s+|noneditionable\\s+)*type\\s+body\\b",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);

    private static String dedupeRepeatedTypeBody(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        Matcher m = TYPE_BODY_HEADER_START.matcher(ddl);
        if (!m.find()) {
            return ddl;
        }
        int firstStart = m.start();
        if (!m.find()) {
            return ddl;
        }
        int secondStart = m.start();
        String first = ddl.substring(firstStart, secondStart).stripTrailing();
        String second = ddl.substring(secondStart).stripTrailing();
        if (typeBodyComparable(first).equals(typeBodyComparable(second))) {
            if (firstStart > 0) {
                return ddl.substring(0, firstStart) + first;
            }
            return first;
        }
        return ddl;
    }

    private static String typeBodyComparable(String s) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("(?s)/\\*.*?\\*/", " ");
        t = t.replaceAll("(?m)^\\s*--[^\\n\\r]*", " ");
        return t.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    /** Remove {@code ENABLE}/{@code DISABLE} immediately after {@code FOR EACH ROW} (same line or next line). */
    private static String stripForEachRowEnableDisable(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        // Horizontal space only: do not treat the newline after ROW as part of same-line ENABLE/DISABLE.
        String s = ddl.replaceAll("(?i)(\\bfor\\s+each\\s+row)[ \t]+(enable|disable)\\b", "$1");
        return s.replaceAll("(?i)(\\bfor\\s+each\\s+row)([ \t]*\\R[ \t]*)(enable|disable)\\b\\s*", "$1$2");
    }

    private static final Pattern LAST_ALTER_TRIGGER = Pattern.compile("(?is)\\balter\\s+trigger\\b");
    private static final Pattern ALTER_TAIL_DISABLE = Pattern.compile("(?i)\\bdisable\\b");
    private static final Pattern FOR_EACH_ROW_TOKEN = Pattern.compile("(?i)\\bfor\\s+each\\s+row\\b(?!\\s+disable\\b)");

    /**
     * {@code GET_DDL('TRIGGER', …)} often appends {@code ALTER TRIGGER … ENABLE|DISABLE}. Drop that tail; if it was
     * {@code DISABLE}, fold state into {@code FOR EACH ROW DISABLE} on the create text.
     */
    private static String normalizeTriggerAlterAndForEachRow(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        Matcher alterM = LAST_ALTER_TRIGGER.matcher(ddl);
        int cut = -1;
        while (alterM.find()) {
            cut = alterM.start();
        }
        if (cut < 0) {
            return ddl;
        }
        String alterTail = ddl.substring(cut);
        boolean alterWasDisable = ALTER_TAIL_DISABLE.matcher(alterTail).find();
        ddl = ddl.substring(0, cut).stripTrailing();
        ddl = stripForEachRowEnableDisable(ddl);
        if (alterWasDisable) {
            Matcher rowM = FOR_EACH_ROW_TOKEN.matcher(ddl);
            if (rowM.find()) {
                // Same line: FOR EACH ROW DISABLE, then original newline / rest unchanged.
                ddl = ddl.substring(0, rowM.end()) + " DISABLE" + ddl.substring(rowM.end());
            }
        }
        return ddl;
    }

    /**
     * {@code ALL_SOURCE} (and some {@code GET_DDL} forms) may omit {@code CREATE OR REPLACE} before
     * {@code PACKAGE} / {@code PACKAGE BODY}; prepend so exported scripts are runnable. Preserves leading comments.
     */
    private static String ensureCreateOrReplacePackagePrefix(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        int i = skipLeadingSqlCommentsAndWhitespace(ddl);
        String rest = ddl.substring(i);
        if (rest.isEmpty()) {
            return ddl;
        }
        if (startsWithIgnoreCase(rest, "CREATE ")) {
            return ddl;
        }
        if (startsWithIgnoreCase(rest, "ALTER ")) {
            return ddl;
        }
        if (startsWithIgnoreCase(rest, "PACKAGE BODY")) {
            return ddl.substring(0, i) + "CREATE OR REPLACE " + rest;
        }
        if (startsWithIgnoreCase(rest, "PACKAGE") && rest.length() > "PACKAGE".length()
                && Character.isWhitespace(rest.charAt("PACKAGE".length()))) {
            return ddl.substring(0, i) + "CREATE OR REPLACE " + rest;
        }
        return ddl;
    }

    /** {@code ALL_SOURCE} often starts at {@code PROCEDURE}/{@code FUNCTION} without {@code CREATE OR REPLACE}. */
    private static String ensureCreateOrReplaceRoutinePrefix(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        int i = skipLeadingSqlCommentsAndWhitespace(ddl);
        String rest = ddl.substring(i);
        if (rest.isEmpty()) {
            return ddl;
        }
        if (startsWithIgnoreCase(rest, "CREATE ")) {
            return ddl;
        }
        if (startsWithIgnoreCase(rest, "ALTER ")) {
            return ddl;
        }
        if (startsWithIgnoreCase(rest, "PROCEDURE")
                && rest.length() > "PROCEDURE".length()
                && Character.isWhitespace(rest.charAt("PROCEDURE".length()))) {
            return ddl.substring(0, i) + "CREATE OR REPLACE " + rest;
        }
        if (startsWithIgnoreCase(rest, "FUNCTION")
                && rest.length() > "FUNCTION".length()
                && Character.isWhitespace(rest.charAt("FUNCTION".length()))) {
            return ddl.substring(0, i) + "CREATE OR REPLACE " + rest;
        }
        return ddl;
    }

    /**
     * Reconstruct PL/SQL text from the data dictionary when {@code GET_DDL} LOB handling returns a fragment.
     */
    protected static String fetchPlSqlFromAllSource(Connection conn, String owner, String objectName, String allSourceType)
            throws SQLException {
        String sql = "SELECT text FROM all_source WHERE owner = ? AND name = ? AND type = ? ORDER BY line";
        StringBuilder sb = new StringBuilder();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setQueryTimeout(QUERY_TIMEOUT);
            ps.setString(1, owner);
            ps.setString(2, objectName);
            ps.setString(3, allSourceType);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String line = rs.getString(1);
                    if (line != null) {
                        sb.append(line);
                    }
                }
            }
        }
        return sb.toString();
    }

    protected String getDdl(Connection conn, String objectType, String objectName, String schema) throws SQLException {
        String sql = "SELECT DBMS_METADATA.GET_DDL(?, ?, ?) FROM dual";
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        String ddl;
        try {
            ddl = runner.queryOne(sql, List.of(mapGetDdlObjectType(objectType), objectName, schema), rs -> readDdlClob(rs, 1));
            if (ddl != null) {
                ddl = ddl.trim();
            } else {
                ddl = "";
            }
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            ddl = getDdlQueryFallback(conn, objectType, objectName, schema, e);
        }
        if ("PACKAGE_SPEC".equals(objectType) && !plSqlLooksComplete(ddl)) {
            try {
                String fromDict = fetchPlSqlFromAllSource(conn, schema, objectName, "PACKAGE");
                if (!fromDict.isBlank()) {
                    log.debug("PACKAGE_SPEC GET_DDL fragment for {}.{}, using ALL_SOURCE", schema, objectName);
                    ddl = fromDict.trim();
                }
            } catch (SQLException e) {
                log.debug("ALL_SOURCE fallback for PACKAGE_SPEC {}.{}: {}", schema, objectName, e.getMessage());
            }
        } else if ("PACKAGE_BODY".equals(objectType) && !plSqlLooksComplete(ddl)) {
            try {
                String fromDict = fetchPlSqlFromAllSource(conn, schema, objectName, "PACKAGE BODY");
                if (!fromDict.isBlank()) {
                    log.debug("PACKAGE_BODY GET_DDL fragment for {}.{}, using ALL_SOURCE", schema, objectName);
                    ddl = fromDict.trim();
                }
            } catch (SQLException e) {
                log.debug("ALL_SOURCE fallback for PACKAGE_BODY {}.{}: {}", schema, objectName, e.getMessage());
            }
        } else if ("PROCEDURE".equals(objectType) && !plSqlLooksComplete(ddl)) {
            try {
                String fromDict = fetchPlSqlFromAllSource(conn, schema, objectName, "PROCEDURE");
                if (!fromDict.isBlank()) {
                    log.debug("PROCEDURE GET_DDL fragment for {}.{}, using ALL_SOURCE", schema, objectName);
                    ddl = fromDict.trim();
                }
            } catch (SQLException e) {
                log.debug("ALL_SOURCE fallback for PROCEDURE {}.{}: {}", schema, objectName, e.getMessage());
            }
        } else if ("FUNCTION".equals(objectType) && !plSqlLooksComplete(ddl)) {
            try {
                String fromDict = fetchPlSqlFromAllSource(conn, schema, objectName, "FUNCTION");
                if (!fromDict.isBlank()) {
                    log.debug("FUNCTION GET_DDL fragment for {}.{}, using ALL_SOURCE", schema, objectName);
                    ddl = fromDict.trim();
                }
            } catch (SQLException e) {
                log.debug("ALL_SOURCE fallback for FUNCTION {}.{}: {}", schema, objectName, e.getMessage());
            }
        }
        if ("PACKAGE_SPEC".equals(objectType) || "PACKAGE_BODY".equals(objectType)) {
            ddl = ensureCreateOrReplacePackagePrefix(ddl);
            ddl = normalizePlSqlInternalWhitespace(ddl);
            ddl = collapseMetadataKeywordSpacing(ddl);
            ddl = ensureTrailingSemicolon(ddl);
        } else if ("PROCEDURE".equals(objectType) || "FUNCTION".equals(objectType)) {
            ddl = ensureCreateOrReplaceRoutinePrefix(ddl);
            ddl = normalizePlSqlInternalWhitespace(ddl);
            ddl = collapseMetadataKeywordSpacing(ddl);
            ddl = ensureTrailingSemicolon(ddl);
        } else if ("TRIGGER".equals(objectType)) {
            ddl = normalizeTriggerAlterAndForEachRow(ddl);
            ddl = ensureTrailingSemicolon(ddl);
        } else if ("TYPE".equals(objectType) || "AQ_QUEUE".equals(objectType)
                || "AQ_QUEUE_TABLE".equals(objectType)) {
            ddl = normalizePlSqlInternalWhitespace(ddl);
            ddl = collapseMetadataKeywordSpacing(ddl);
            ddl = ensureTrailingSemicolon(ddl);
        } else if ("TYPE_BODY".equals(objectType)) {
            ddl = normalizePlSqlInternalWhitespace(ddl);
            ddl = collapseMetadataKeywordSpacing(ddl);
            ddl = dedupeRepeatedTypeBody(ddl);
            ddl = ensureTrailingSemicolon(ddl);
        }
        return metadataDdlOmitsSchema() ? ddl : stripSchemaQualifier(ddl, schema);
    }

    protected String getDdlSafe(Connection conn, String objectType, String objectName, String schema) {
        try {
            return getDdl(conn, objectType, objectName, schema);
        } catch (Exception e) {
            log.warn("Failed to get DDL for {} {}.{}: {}", objectType, schema, objectName, e.getMessage());
            return "-- ERROR: Failed to get DDL for " + objectType + " " + schema + "." + objectName
                    + "\n-- " + e.getMessage();
        }
    }

    @Override
    public String printTable(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        configureMetadataTransform(conn);
        StringBuilder ddl = new StringBuilder(getDdl(conn, "TABLE", objectName.toUpperCase(), schema));
        appendSingleTableComments(conn, ddl, schema, simpleObjectName(objectName).toUpperCase());
        return ddl.toString().stripTrailing();
    }

    /** 单表注释：表注释 + 列注释，以 COMMENT ON 语句追加到 ddl 末尾。 */
    protected void appendSingleTableComments(Connection conn, StringBuilder ddl,
                                             String schema, String table) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        String tableComment = runner.queryOne(SQL_SINGLE_TABLE_COMMENT,
                List.of(schema, table), rs -> rs.getString(1));
        List<String[]> columnComments = runner.query(SQL_SINGLE_TABLE_COLUMN_COMMENTS,
                List.of(schema, table), rs -> new String[]{rs.getString(1), rs.getString(2)});
        boolean hasTableComment = tableComment != null && !tableComment.isBlank();
        if (!hasTableComment && columnComments.isEmpty()) {
            return;
        }
        ddl.append("\n");
        if (hasTableComment) {
            ddl.append("COMMENT ON TABLE \"").append(table)
                    .append("\" IS '").append(tableComment.replace("'", "''")).append("';\n");
        }
        for (String[] row : columnComments) {
            ddl.append("COMMENT ON COLUMN \"").append(table)
                    .append("\".\"").append(row[0]).append("\" IS '")
                    .append(row[1].replace("'", "''")).append("';\n");
        }
    }

    /** 取限定名的最后一段并去掉包围双引号。 */
    protected static String simpleObjectName(String objectName) {
        String raw = objectName == null ? "" : objectName.trim();
        int dot = raw.lastIndexOf('.');
        String name = dot >= 0 ? raw.substring(dot + 1) : raw;
        String trimmed = name.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    @Override
    public String printView(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        return getDdl(conn, "VIEW", objectName.toUpperCase(), schema);
    }

    @Override
    public String printIndex(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        configureMetadataTransform(conn);
        return getDdl(conn, "INDEX", objectName.toUpperCase(), schema);
    }

    @Override
    public String printSequence(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        return getDdl(conn, "SEQUENCE", objectName.toUpperCase(), schema);
    }

    @Override
    public String printSynonym(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        return getDdl(conn, "SYNONYM", objectName.toUpperCase(), schema);
    }

    @Override
    public String printFunction(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        configureMetadataTransform(conn);
        return withTrailingSqlPlusSlash(getDdl(conn, "FUNCTION", objectName, schema));
    }

    @Override
    public String printProcedure(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        configureMetadataTransform(conn);
        return withTrailingSqlPlusSlash(getDdl(conn, "PROCEDURE", objectName, schema));
    }

    @Override
    public String printTrigger(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        return withTrailingSqlPlusSlash(getDdl(conn, "TRIGGER", objectName.toUpperCase(), schema));
    }

    @Override
    public String printPackage(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        configureMetadataTransform(conn);
        String spec = getDdl(conn, "PACKAGE_SPEC", objectName, schema);
        String body;
        try {
            body = getDdl(conn, "PACKAGE_BODY", objectName, schema);
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            body = "";
        }
        StringBuilder sb = new StringBuilder();
        if (!spec.isEmpty()) {
            sb.append(spec).append("\n/\n");
        }
        if (!body.isEmpty() && !body.startsWith("-- ERROR")) {
            sb.append(body).append("\n/\n");
        }
        return sb.toString().stripTrailing();
    }

    @Override
    public String printQueue(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        configureMetadataTransform(conn);
        return withTrailingSqlPlusSlash(getDdl(conn, "AQ_QUEUE", objectName.toUpperCase(), schema));
    }

    @Override
    public String printSchedulerJob(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        configureMetadataTransform(conn);
        return withTrailingSqlPlusSlash(getDdl(conn, "PROCOBJ", objectName.toUpperCase(), schema));
    }

    private static final List<MetadataObjectKind> EXPORT_OBJECT_KINDS = List.of(
            MetadataObjectKind.TYPE, MetadataObjectKind.SEQUENCE, MetadataObjectKind.TABLE,
            MetadataObjectKind.VIEW, MetadataObjectKind.SYNONYM, MetadataObjectKind.QUEUE,
            MetadataObjectKind.FUNCTION, MetadataObjectKind.PROCEDURE, MetadataObjectKind.PACKAGE,
            MetadataObjectKind.JOB, MetadataObjectKind.INDEX, MetadataObjectKind.FOREIGN_KEY,
            MetadataObjectKind.TRIGGER);

    /** 参与导出统计的对象类型；与导出阶段共用同一份清单，保证进度 completed 不超过 total。 */
    protected List<MetadataObjectKind> exportObjectKinds() {
        return EXPORT_OBJECT_KINDS;
    }

    /** 复用元数据树的轻量对象引用列表统计总数：每类一条简单目录 SQL，避免独立 COUNT 多次扫描字典视图。 */
    @Override
    public long countDatabaseExportItems(Connection conn, String databaseName) throws SQLException {
        MetadataRepository metadata = metadataRepository();
        long total = 0;
        for (MetadataObjectKind kind : exportObjectKinds()) {
            total += metadata.getObjectReferences(conn, databaseName, kind).size();
        }
        return total;
    }

    /** 导出阶段对象名清单：与统计总数共用元数据列表口径，未列出的对象不导出也不计入进度。 */
    protected List<String> exportObjectNames(Connection conn, String schema,
                                             MetadataObjectKind kind) throws SQLException {
        List<MetadataObjectRef> references = metadataRepository().getObjectReferences(conn, schema, kind);
        List<String> names = new ArrayList<>(references.size());
        for (MetadataObjectRef reference : references) {
            if (reference != null && reference.name() != null && !reference.name().isBlank()
                    && includeExportObject(kind, reference.name())) {
                names.add(reference.name());
            }
        }
        return names;
    }

    /** 方言级对象过滤（如 Dameng 排除 SREF_CON_TAB 系统表），默认全部保留。 */
    protected boolean includeExportObject(MetadataObjectKind kind, String objectName) {
        return true;
    }

    private static MetadataObjectKind kindOf(String objectType) {
        return switch (objectType) {
            case "TABLE" -> MetadataObjectKind.TABLE;
            case "SEQUENCE" -> MetadataObjectKind.SEQUENCE;
            case "SYNONYM" -> MetadataObjectKind.SYNONYM;
            case "FUNCTION" -> MetadataObjectKind.FUNCTION;
            case "PROCEDURE" -> MetadataObjectKind.PROCEDURE;
            case "VIEW" -> MetadataObjectKind.VIEW;
            case "TRIGGER" -> MetadataObjectKind.TRIGGER;
            case "TYPE" -> MetadataObjectKind.TYPE;
            case "PACKAGE" -> MetadataObjectKind.PACKAGE;
            case "QUEUE" -> MetadataObjectKind.QUEUE;
            case "JOB" -> MetadataObjectKind.JOB;
            default -> throw new IllegalArgumentException("Unsupported export object type: " + objectType);
        };
    }

    @Override
    public DdlRepository.DatabaseDdlParts exportDatabaseDdlParts(Connection conn,
                                                                 String databaseName,
                                                                 LongConsumer progressCallback) throws SQLException {
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        streamDatabaseDdlParts(conn, databaseName, DdlSink.of(pre), DdlSink.of(post), progressCallback);
        return new DdlRepository.DatabaseDdlParts(pre.toString(), post.toString());
    }

    /** 流式版：逐对象写 sink，内存峰值降为单对象 DDL；全程复用传入的同一个连接。 */
    @Override
    public void streamDatabaseDdlParts(Connection conn, String databaseName,
                                       DdlSink pre, DdlSink post,
                                       LongConsumer progressCallback) throws SQLException {
        String schema = databaseName != null ? databaseName.toUpperCase() : currentSchema(conn).toUpperCase();
        configureMetadataTransform(conn);
        setEmbeddedTableConstraintsInMetadata(conn, true, false);

        long completed = 0;

        // 第一个 SQL：类型 → 表 → 视图 → 序列 → 同义词 → 函数 → 存储过程 → 包 → 队列 → 调度作业
        completed = appendTypesDdl(conn, pre, schema, completed, progressCallback);

        completed = appendObjectsDdl(conn, pre, schema, "TABLE",
                DdlRepository.SECTION_TABLE, completed, progressCallback);
        setEmbeddedTableConstraintsInMetadata(conn, true, true);

        completed = appendObjectsDdl(conn, pre, schema, "SEQUENCE", DdlRepository.SECTION_SEQUENCE, completed, progressCallback);
        completed = appendObjectsDdl(conn, pre, schema, "SYNONYM", DdlRepository.SECTION_SYNONYM, completed, progressCallback);
        completed = appendObjectsDdl(conn, pre, schema, "FUNCTION", DdlRepository.SECTION_FUNCTION, completed, progressCallback);
        completed = appendObjectsDdl(conn, pre, schema, "PROCEDURE", DdlRepository.SECTION_PROCEDURE, completed, progressCallback);
        completed = appendPackagesDdl(conn, pre, schema, completed, progressCallback);
        completed = appendObjectsDdl(conn, pre, schema, "VIEW", DdlRepository.SECTION_VIEW, completed, progressCallback);
        completed = appendQueuesDdl(conn, pre, schema, completed, progressCallback);
        completed = appendSchedulerJobsDdl(conn, pre, schema, completed, progressCallback);
        appendTableComments(conn, pre, schema);
        appendColumnComments(conn, pre, schema);

        // 第二个 SQL：索引 → 外键 → 触发器
        completed = appendStandaloneIndexesDdl(conn, post, schema, completed, progressCallback);
        completed = appendConstraintsDdl(conn, post, schema, completed, progressCallback);
        completed = appendObjectsDdl(conn, post, schema, "TRIGGER", DdlRepository.SECTION_TRIGGER, completed, progressCallback);
    }

    @Override
    public String printDatabase(Connection conn, String databaseName) throws SQLException {
        return printDatabase(conn, databaseName, null);
    }

    @Override
    public String printDatabase(Connection conn, String databaseName, LongConsumer progressCallback) throws SQLException {
        DdlRepository.DatabaseDdlParts parts = exportDatabaseDdlParts(conn, databaseName, progressCallback);
        return parts.getPreDataSql() + parts.getPostDataSql();
    }

    private long appendStandaloneIndexesDdl(Connection conn, DdlSink ddl, String schema,
                                            long completed, LongConsumer progressCallback) throws SQLException {
        List<String> names = standaloneIndexNames(conn, schema);
        if (names.isEmpty()) {
            return completed;
        }
        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_INDEX));
        ddl.append("\n");
        for (String name : names) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Export cancelled");
            }
            ddl.append(formatSchemaObjectDdl("INDEX", getDdlSafe(conn, "INDEX", name, schema)));
            completed++;
            if (progressCallback != null) {
                progressCallback.accept(completed);
            }
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_INDEX));
        return completed;
    }

    /** 独立索引清单：直接复用元数据树同款轻量索引列表（已排除 PK/UK 约束索引），不再关联 all_constraints。 */
    private List<String> standaloneIndexNames(Connection conn, String schema) throws SQLException {
        List<MetadataObjectRef> indexes = metadataRepository()
                .getObjectReferences(conn, schema, MetadataObjectKind.INDEX);
        List<String> names = new ArrayList<>();
        for (MetadataObjectRef index : indexes) {
            if (index != null && index.name() != null && !index.name().isBlank()) {
                names.add(index.name());
            }
        }
        Collections.sort(names);
        return names;
    }

    private long appendConstraintsDdl(Connection conn, DdlSink ddl, String schema,
                                    long completed, LongConsumer progressCallback) throws SQLException {
        List<String> refRows = exportObjectNames(conn, schema, MetadataObjectKind.FOREIGN_KEY);
        int n = refRows.size();
        if (n == 0) {
            return completed;
        }
        boolean sectionStarted = false;
        for (String consName : refRows) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Export cancelled");
            }
            String fragment = formatSchemaObjectDdl("REF_CONSTRAINT",
                    getDdlSafe(conn, "REF_CONSTRAINT", consName, schema));
            if (!fragment.isEmpty()) {
                if (!sectionStarted) {
                    ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_FOREIGN_KEY));
                    ddl.append("\n");
                    sectionStarted = true;
                }
                ddl.append(fragment);
            }
            completed++;
            if (progressCallback != null) {
                progressCallback.accept(completed);
            }
        }
        if (sectionStarted) {
            ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_FOREIGN_KEY));
        }
        return completed;
    }

    private long appendObjectsDdl(Connection conn, DdlSink ddl, String schema,
                                  String objectType, String label,
                                  long completed, LongConsumer progressCallback) throws SQLException {
        List<String> names = exportObjectNames(conn, schema, kindOf(objectType));
        if (names.isEmpty()) {
            return completed;
        }

        ddl.append(DdlRepository.sectionStart(label));
        ddl.append("\n");
        for (String name : names) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Export cancelled");
            }
            ddl.append(formatSchemaObjectDdl(objectType, getDdlSafe(conn, objectType, name, schema)));
            completed++;
            if (progressCallback != null) {
                progressCallback.accept(completed);
            }
        }
        ddl.append(DdlRepository.sectionEnd(label));
        return completed;
    }

    private long appendPackagesDdl(Connection conn, DdlSink ddl, String schema,
                                   long completed, LongConsumer progressCallback) throws SQLException {
        List<String> names = exportObjectNames(conn, schema, MetadataObjectKind.PACKAGE);
        if (names.isEmpty()) {
            return completed;
        }

        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_PACKAGE));
        ddl.append("\n");
        for (String name : names) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Export cancelled");
            }
            String specDdl = stripTrailingSqlPlusTerminators(
                    getDdlSafe(conn, "PACKAGE_SPEC", name, schema));
            if (!specDdl.isEmpty()) {
                ddl.append(specDdl.stripTrailing());
                ddl.append("\n/\n\n");
            }
            String bodyDdl = stripTrailingSqlPlusTerminators(
                    getDdlSafe(conn, "PACKAGE_BODY", name, schema));
            if (!bodyDdl.isEmpty() && !bodyDdl.startsWith("-- ERROR")) {
                ddl.append(bodyDdl.stripTrailing());
                ddl.append("\n/\n\n");
            }
            completed++;
            if (progressCallback != null) {
                progressCallback.accept(completed);
            }
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_PACKAGE));
        return completed;
    }

    /** 类型段：规范 + （存在时）类型体，放在第一个 SQL 最前（表列可能引用类型）。 */
    private long appendTypesDdl(Connection conn, DdlSink ddl, String schema,
                                long completed, LongConsumer progressCallback) throws SQLException {
        List<String> names = exportObjectNames(conn, schema, MetadataObjectKind.TYPE);
        if (names.isEmpty()) {
            return completed;
        }
        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_TYPE));
        ddl.append("\n");
        for (String name : names) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Export cancelled");
            }
            String typeDdl = typeObjectDdl(conn, schema, name);
            if (!typeDdl.isEmpty()) {
                ddl.append(typeDdl.stripTrailing());
                ddl.append("\n\n");
            }
            completed++;
            if (progressCallback != null) {
                progressCallback.accept(completed);
            }
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_TYPE));
        return completed;
    }

    /**
     * 单个类型的导出 DDL。Oracle GET_DDL(TYPE) 已包含存在的类型体；
     * Dameng 因元数据行为不同，在子类中分别重建声明与类型体。
     */
    protected String typeObjectDdl(Connection conn, String schema, String name) throws SQLException {
        String ddl = getDdlSafe(conn, "TYPE", name, schema);
        if (ddl.isEmpty()) {
            return "";
        }
        Matcher bodyMatcher = TYPE_BODY_HEADER_START.matcher(ddl);
        if (!bodyMatcher.find()) {
            return ensureTrailingSemicolon(ddl) + "\n/";
        }
        String spec = ensureTrailingSemicolon(ddl.substring(0, bodyMatcher.start()).stripTrailing());
        String body = ensureTrailingSemicolon(ddl.substring(bodyMatcher.start()).stripTrailing());
        return spec + "\n/\n" + body + "\n/";
    }

    private void appendTableComments(Connection conn, DdlSink ddl, String schema) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        List<String[]> comments = runner.query(SQL_TABLE_COMMENTS, List.of(schema),
                rs -> new String[]{rs.getString("table_name"), rs.getString("comments")});
        if (comments.isEmpty()) {
            return;
        }
        ddl.append("\n\n");
        for (String[] row : comments) {
            String escapedComment = row[1].replace("'", "''");
            ddl.append("COMMENT ON TABLE \"" + row[0]
                    + "\" IS '" + escapedComment + "';\n");
        }
        ddl.append("\n");
    }

    private void appendColumnComments(Connection conn, DdlSink ddl, String schema) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        List<String[]> comments = runner.query(SQL_COMMENTS, List.of(schema),
                rs -> new String[]{rs.getString("table_name"), rs.getString("column_name"), rs.getString("comments")});
        if (comments.isEmpty()) {
            return;
        }
        ddl.append("\n\n");
        for (String[] row : comments) {
            String escapedComment = row[2].replace("'", "''");
            ddl.append("COMMENT ON COLUMN \"" + row[0]
                    + "\".\"" + row[1] + "\" IS '" + escapedComment + "';\n");
        }
        ddl.append("\n");
    }
}
