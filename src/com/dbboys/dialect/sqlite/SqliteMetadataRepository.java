package com.dbboys.dialect.sqlite;

import com.dbboys.core.MetadataRepository;
import com.dbboys.model.*;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class SqliteMetadataRepository implements MetadataRepository {
    private static final Logger log = LogManager.getLogger(SqliteMetadataRepository.class);
    private static final Pattern SQLITE_NAMED_FOREIGN_KEY = Pattern.compile(
            "(?is)\\bCONSTRAINT\\s+(\"(?:[^\"]|\"\")+\"|`[^`]+`|\\[[^]]+]|[^\\s,(]+)"
                    + "\\s+FOREIGN\\s+KEY\\s*\\(");

    @Override public List<User> getUsers(Connection conn) { return List.of(); }

    @Override public List<Database> getDatabases(Connection conn) {
        Database main = new Database(); main.setName("main"); main.setDbSize("");
        return List.of(main);
    }

    @Override public CatalogNode getDatabaseInfo(Connection conn, String databaseName) {
        Database info = new Database(); info.setName("main"); info.setDbSize("");
        return info;
    }

    @Override public int getUserTablesCount(Connection conn) throws SQLException {
        return getUserTablesCount(conn, null);
    }

    @Override public int getUserTablesCount(Connection conn, String databaseName) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT count(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%%'")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    @Override public String getUserTablesSize(Connection conn, String databaseName) { return null; }

    @Override public int getSystemTablesCount(Connection conn) throws SQLException {
        return getSystemTablesCount(conn, null);
    }

    @Override public int getSystemTablesCount(Connection conn, String databaseName) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT count(*) FROM sqlite_master WHERE type='table' AND name LIKE 'sqlite_%%'")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    @Override public String getSystemTablesSize(Connection conn, String databaseName) { return null; }

    @Override public List<SysTable> getSystemTables(Connection conn, String databaseName) throws SQLException {
        List<SysTable> tables = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type='table' AND name LIKE 'sqlite_%%' ORDER BY name")) {
            while (rs.next()) {
                SysTable t = new SysTable(); t.setName(rs.getString(1)); tables.add(t);
            }
        }
        return tables;
    }

    @Override public List<Table> getUserTables(Connection conn, String databaseName) throws SQLException {
        List<Table> tables = new ArrayList<>();
        List<String> names = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%%' ORDER BY name")) {
            while (rs.next()) {
                String name = rs.getString(1);
                names.add(name);
                Table t = new Table(); t.setName(name); t.setTableTypeCode("TABLE"); tables.add(t);
            }
        }
        for (int i = 0; i < names.size(); i++) {
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT COUNT(*) FROM \"" + names.get(i).replace("\"", "\"\"") + "\"")) {
                if (rs.next()) { tables.get(i).setNrows(rs.getInt(1)); }
            } catch (SQLException ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
             tables.get(i).setNrows(-1); }
        }
        return tables;
    }

    @Override
    public List<MetadataObjectRef> getObjectReferences(Connection conn, String databaseName,
                                                        MetadataObjectKind kind) throws SQLException {
        return switch (kind) {
            case SYSTEM_TABLE -> sqliteMasterReferences(conn,
                    "SELECT name FROM sqlite_master WHERE type = 'table' "
                            + "AND name LIKE 'sqlite_%' ORDER BY name", false);
            case TABLE -> sqliteMasterReferences(conn,
                    "SELECT name FROM sqlite_master WHERE type = 'table' "
                            + "AND name NOT LIKE 'sqlite_%' ORDER BY name", false);
            case VIEW -> sqliteMasterReferences(conn,
                    "SELECT name FROM sqlite_master WHERE type = 'view' ORDER BY name", false);
            case TRIGGER -> sqliteMasterReferences(conn,
                    "SELECT name, tbl_name FROM sqlite_master "
                            + "WHERE type = 'trigger' ORDER BY tbl_name, name", true);
            case INDEX -> sqliteMasterReferences(conn,
                    "SELECT name, tbl_name FROM sqlite_master "
                            + "WHERE type = 'index' AND name NOT LIKE 'sqlite_%' "
                            + "ORDER BY tbl_name, name", true);
            case FOREIGN_KEY -> getForeignKeyReferences(conn, databaseName);
            case SEQUENCE, SYNONYM, FUNCTION, PROCEDURE, PACKAGE,
                    TYPE, QUEUE, JOB, RECYCLE_BIN -> List.of();
        };
    }

    private static List<MetadataObjectRef> sqliteMasterReferences(Connection conn, String sql,
                                                                   boolean hasParent)
            throws SQLException {
        List<MetadataObjectRef> result = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                result.add(new MetadataObjectRef(
                        rs.getString(1),
                        hasParent && rs.getString(2) != null ? rs.getString(2) : ""));
            }
        }
        return result;
    }

    @Override
    public List<MetadataObjectRef> getForeignKeyReferences(Connection conn, String databaseName)
            throws SQLException {
        LinkedHashSet<MetadataObjectRef> result = new LinkedHashSet<>();
        String sql = """
                SELECT name, sql
                FROM sqlite_master
                WHERE type = 'table'
                  AND name NOT LIKE 'sqlite_%'
                  AND sql LIKE '%FOREIGN KEY%'
                ORDER BY name
                """;
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                String tableName = rs.getString("name");
                String ddl = rs.getString("sql");
                if (tableName == null || ddl == null) {
                    continue;
                }
                Matcher matcher = SQLITE_NAMED_FOREIGN_KEY.matcher(ddl);
                while (matcher.find()) {
                    String name = unquoteSqliteIdentifier(matcher.group(1));
                    if (!name.isBlank()) {
                        result.add(new MetadataObjectRef(name, tableName));
                    }
                }
            }
        }
        return new ArrayList<>(result);
    }

    private static String unquoteSqliteIdentifier(String value) {
        String identifier = value == null ? "" : value.trim();
        if (identifier.length() >= 2) {
            char first = identifier.charAt(0);
            char last = identifier.charAt(identifier.length() - 1);
            if ((first == '"' && last == '"')
                    || (first == '`' && last == '`')
                    || (first == '[' && last == ']')) {
                identifier = identifier.substring(1, identifier.length() - 1);
            }
        }
        return identifier.replace("\"\"", "\"").replace("``", "`").trim();
    }

    @Override public Table getTable(Connection conn, String databaseName, String tableName) {
        Table t = new Table(); t.setName(tableName); t.setTableTypeCode("TABLE");
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT COUNT(*) FROM \"" + tableName.replace("\"", "\"\"") + "\"")) {
            if (rs.next()) { t.setNrows(rs.getInt(1)); }
        } catch (SQLException ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
         t.setNrows(-1); }
        return t;
    }

    @Override
    public List<Table> getUserTableDetails(Connection conn, String databaseName) throws SQLException {
        List<Table> tables = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%%' ORDER BY name")) {
            while (rs.next()) {
                Table t = new Table();
                t.setName(rs.getString(1));
                t.setTableTypeCode("TABLE");
                t.setNrows(-1);
                tables.add(t);
            }
        }
        return tables;
    }

    @Override public String getTableComment(Connection conn, String tableName) { return ""; }

    @Override     public ArrayList<ColumnsInfo> getColumns(Connection conn, String tableName) throws SQLException {
        ArrayList<ColumnsInfo> columns = new ArrayList<>();
        try (Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("PRAGMA table_xinfo(" + tableName + ")")) {
                while (rs.next()) {
                    int hidden = rs.getInt("hidden");
                    if (hidden == 1) {
                        continue;
                    }
                    ColumnsInfo col = new ColumnsInfo();
                    col.setColName(rs.getString("name"));
                    parseAndSetType(col, rs.getString("type"));
                    col.setIsNullable(rs.getInt("notnull") == 0);
                    col.setColDef(rs.getString("dflt_value"));
                    if (hidden == 2 || hidden == 3) {
                        col.setGeneratedColumn(true);
                        col.setGenerationStorage(hidden == 2 ? "VIRTUAL" : "STORED");
                    }
                    columns.add(col);
                }
                if (columns.stream().anyMatch(ColumnsInfo::isGeneratedColumn)) {
                    applySqliteGenerationExpressions(stmt, tableName, columns);
                }
            } catch (SQLException e) {
                columns.clear();
                try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + tableName + ")")) {
                    while (rs.next()) {
                        ColumnsInfo col = new ColumnsInfo();
                        col.setColName(rs.getString("name"));
                        parseAndSetType(col, rs.getString("type"));
                        col.setIsNullable(rs.getInt("notnull") == 0);
                        col.setColDef(rs.getString("dflt_value"));
                        columns.add(col);
                    }
                }
            }
        }
        return columns;
    }

    private static void applySqliteGenerationExpressions(
            Statement stmt, String tableName, ArrayList<ColumnsInfo> columns) {
        String bare = tableName == null ? "" : tableName.trim();
        int dot = bare.lastIndexOf('.');
        if (dot >= 0) bare = bare.substring(dot + 1).trim();
        if (bare.startsWith("\"") && bare.endsWith("\"") && bare.length() >= 2) {
            bare = bare.substring(1, bare.length() - 1).replace("\"\"", "\"");
        } else if (bare.startsWith("`") && bare.endsWith("`") && bare.length() >= 2) {
            bare = bare.substring(1, bare.length() - 1);
        }
        try (ResultSet rs = stmt.executeQuery(
                "SELECT sql FROM sqlite_master WHERE type='table' AND name='"
                        + bare.replace("'", "''") + "'")) {
            if (!rs.next()) return;
            String ddl = rs.getString(1);
            for (String item : splitTopLevelTableItems(ddl)) {
                for (ColumnsInfo col : columns) {
                    if (!col.isGeneratedColumn() || item == null) continue;
                    String trimmed = item.trim();
                    String firstIdent = firstIdentifierOf(trimmed);
                    if (!col.getColName().equalsIgnoreCase(firstIdent)) continue;
                    String expr = extractAsExpression(trimmed);
                    if (expr != null && !expr.isBlank()) {
                        col.setGenerationExpression(expr.trim());
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static java.util.List<String> splitTopLevelTableItems(String ddl) {
        java.util.List<String> items = new ArrayList<>();
        if (ddl == null) return items;
        int open = ddl.indexOf('(');
        if (open < 0) return items;
        int depth = 0, start = open + 1;
        char quote = 0;
        for (int i = open; i < ddl.length(); i++) {
            char ch = ddl.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    if (i + 1 < ddl.length() && ddl.charAt(i + 1) == quote) i++;
                    else quote = 0;
                }
                continue;
            }
            if (ch == '\'' || ch == '"' || ch == '`') { quote = ch; continue; }
            if (ch == '(') depth++;
            else if (ch == ')') {
                depth--;
                if (depth == 0) { items.add(ddl.substring(start, i)); break; }
            } else if (ch == ',' && depth == 1) {
                items.add(ddl.substring(start, i));
                start = i + 1;
            }
        }
        return items;
    }

    private static String firstIdentifierOf(String def) {
        String t = def.stripLeading();
        if (t.isEmpty()) return "";
        char c = t.charAt(0);
        if (c == '"' || c == '`' || c == '[') {
            char close = c == '[' ? ']' : c;
            int end = t.indexOf(close, 1);
            return end > 1 ? t.substring(1, end) : t.substring(1);
        }
        int end = 0;
        while (end < t.length() && (Character.isLetterOrDigit(t.charAt(end)) || t.charAt(end) == '_')) end++;
        return t.substring(0, end);
    }

    private static String extractAsExpression(String colDef) {
        char quote = 0;
        for (int i = 0; i < colDef.length(); i++) {
            char ch = colDef.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    if (i + 1 < colDef.length() && colDef.charAt(i + 1) == quote) i++;
                    else quote = 0;
                }
                continue;
            }
            if (ch == '\'' || ch == '"' || ch == '`') { quote = ch; continue; }
            if ((ch == 'a' || ch == 'A') && i + 2 < colDef.length()
                    && (colDef.charAt(i + 1) == 's' || colDef.charAt(i + 1) == 'S')
                    && (i == 0 || (!Character.isLetterOrDigit(colDef.charAt(i - 1)) && colDef.charAt(i - 1) != '_'))
                    && !Character.isLetterOrDigit(colDef.charAt(i + 2)) && colDef.charAt(i + 2) != '_') {
                int open = i + 2;
                while (open < colDef.length() && Character.isWhitespace(colDef.charAt(open))) open++;
                if (open >= colDef.length() || colDef.charAt(open) != '(') continue;
                int depth = 0;
                for (int j = open; j < colDef.length(); j++) {
                    char c = colDef.charAt(j);
                    if (c == '\'' || c == '"') {
                        j = skipQuoted(colDef, j, c) - 1;
                        continue;
                    }
                    if (c == '(') depth++;
                    else if (c == ')' && --depth == 0) return colDef.substring(open + 1, j).trim();
                }
                return null;
            }
        }
        return null;
    }

    private static int skipQuoted(String text, int start, char q) {
        for (int i = start + 1; i < text.length(); i++) {
            if (text.charAt(i) == q) {
                if (i + 1 < text.length() && text.charAt(i + 1) == q) i++;
                else return i + 1;
            }
        }
        return text.length();
    }

    private static void parseAndSetType(ColumnsInfo col, String rawType) {
        if (rawType == null || rawType.isBlank()) {
            col.setColType("TEXT");
            return;
        }
        String trimmed = rawType.trim();
        int parenIdx = trimmed.indexOf('(');
        if (parenIdx < 0) {
            // Plain type like TEXT, INTEGER — no length/scale
            col.setColType(trimmed);
            return;
        }
        // Extract base type
        String baseType = trimmed.substring(0, parenIdx).trim();
        col.setColType(baseType);
        // Extract length and optional scale from parentheses
        String params = trimmed.substring(parenIdx + 1, trimmed.lastIndexOf(')'));
        String[] parts = params.split(",");
        try {
            int len = Integer.parseInt(parts[0].trim());
            col.setTypeP(len);
            if (parts.length > 1) {
                int scale = Integer.parseInt(parts[1].trim());
                col.setTypeS(scale);
            }
        } catch (NumberFormatException e) {
            // Fall back to keeping the original raw type string if parsing fails
            col.setColType(trimmed);
            col.setTypeP(0);
            col.setTypeS(0);
        }
    }

    @Override
    public java.util.List<String> getPrimaryKeyColumns(java.sql.Connection conn, String tableName) throws java.sql.SQLException {
        java.util.List<String> pkColumns = new java.util.ArrayList<>();
        String sql = "SELECT name FROM pragma_table_info('" + tableName.replace("'", "''") + "') WHERE pk > 0 ORDER BY pk";
        try (var stmt = conn.createStatement();
             var rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                pkColumns.add(rs.getString("name"));
            }
        }
        return pkColumns;
    }

    @Override
    public List<TableConstraint> getTableConstraints(Connection conn, String tableName)
            throws SQLException {
        if (conn == null || tableName == null || tableName.isBlank()) {
            return List.of();
        }
        String table = tableName.trim();
        int dot = table.lastIndexOf('.');
        if (dot >= 0 && dot < table.length() - 1) {
            table = table.substring(dot + 1);
        }
        List<TableConstraint> result = new ArrayList<>();
        List<String> uniqueSignatures = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet indexes = stmt.executeQuery(
                     "PRAGMA index_list(" + quoteSqliteIdentifier(table) + ")")) {
            while (indexes.next()) {
                if (indexes.getInt("unique") == 0) {
                    continue;
                }
                String indexName = indexes.getString("name");
                String origin = hasColumn(indexes, "origin") ? indexes.getString("origin") : null;
                boolean uniqueConstraint = "u".equalsIgnoreCase(origin)
                        || (origin == null && indexName != null
                        && indexName.startsWith("sqlite_autoindex_"));
                if (!uniqueConstraint || indexName == null || indexName.isBlank()) {
                    continue;
                }
                List<String> columns = readIndexColumns(conn, indexName);
                if (columns.isEmpty()) {
                    continue;
                }
                String signature = String.join("\u0000", columns).toLowerCase(java.util.Locale.ROOT);
                if (!uniqueSignatures.contains(signature)) {
                    uniqueSignatures.add(signature);
                    result.add(new TableConstraint(null, columns,
                            "UNIQUE (" + String.join(", ", columns) + ")"));
                }
            }
        }
        try (java.sql.PreparedStatement ps = conn.prepareStatement(
                "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    collectCheckConstraints(rs.getString(1), result);
                }
            }
        }
        return result;
    }

    private static List<String> readIndexColumns(Connection conn, String indexName)
            throws SQLException {
        List<String> columns = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "PRAGMA index_info(" + quoteSqliteIdentifier(indexName) + ")")) {
            while (rs.next()) {
                String column = rs.getString("name");
                if (column != null && !column.isBlank()) {
                    columns.add(column);
                }
            }
        }
        return columns;
    }

    /** SQLite 没有 CHECK 字典视图，从 sqlite_master 的建表 SQL 中提取括号内的表达式。 */
    private static void collectCheckConstraints(String ddl, List<TableConstraint> result) {
        if (ddl == null || ddl.isBlank()) {
            return;
        }
        char quote = 0;
        boolean lineComment = false;
        boolean blockComment = false;
        for (int i = 0; i < ddl.length(); i++) {
            char ch = ddl.charAt(i);
            char next = i + 1 < ddl.length() ? ddl.charAt(i + 1) : 0;
            if (lineComment) {
                if (ch == '\n' || ch == '\r') {
                    lineComment = false;
                }
                continue;
            }
            if (blockComment) {
                if (ch == '*' && next == '/') {
                    blockComment = false;
                    i++;
                }
                continue;
            }
            if (quote != 0) {
                if (ch == quote) {
                    if (next == quote) {
                        i++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }
            if (ch == '-' && next == '-') {
                lineComment = true;
                i++;
                continue;
            }
            if (ch == '/' && next == '*') {
                blockComment = true;
                i++;
                continue;
            }
            if (ch == '\'' || ch == '"' || ch == '`') {
                quote = ch;
                continue;
            }
            if (!ddl.regionMatches(true, i, "CHECK", 0, 5)
                    || (i > 0 && Character.isJavaIdentifierPart(ddl.charAt(i - 1)))
                    || (i + 5 < ddl.length()
                    && Character.isJavaIdentifierPart(ddl.charAt(i + 5)))) {
                continue;
            }
            int open = i + 5;
            while (open < ddl.length() && Character.isWhitespace(ddl.charAt(open))) {
                open++;
            }
            if (open >= ddl.length() || ddl.charAt(open) != '(') {
                continue;
            }
            int close = matchingParen(ddl, open);
            if (close < 0) {
                return;
            }
            String condition = ddl.substring(open + 1, close).trim();
            if (!condition.isEmpty()) {
                result.add(new TableConstraint(null, List.of(), "CHECK (" + condition + ")"));
            }
            i = close;
        }
    }

    private static int matchingParen(String value, int open) {
        int depth = 0;
        char quote = 0;
        for (int i = open; i < value.length(); i++) {
            char ch = value.charAt(i);
            char next = i + 1 < value.length() ? value.charAt(i + 1) : 0;
            if (quote != 0) {
                if (ch == quote) {
                    if (next == quote) {
                        i++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }
            if (ch == '\'' || ch == '"' || ch == '`') {
                quote = ch;
            } else if (ch == '(') {
                depth++;
            } else if (ch == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static boolean hasColumn(ResultSet rs, String column) {
        try {
            java.sql.ResultSetMetaData metadata = rs.getMetaData();
            for (int i = 1; i <= metadata.getColumnCount(); i++) {
                if (column.equalsIgnoreCase(metadata.getColumnLabel(i))) {
                    return true;
                }
            }
        } catch (SQLException ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        return false;
    }

    private static String quoteSqliteIdentifier(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    @Override public List<Index> getIndexes(Connection conn, String databaseName) throws SQLException {
        List<Index> indexes = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT name, tbl_name FROM sqlite_master WHERE type='index' AND name NOT LIKE 'sqlite_%%' ORDER BY name")) {
            while (rs.next()) {
                Index idx = new Index(); idx.setName(rs.getString(1)); idx.setTabname(rs.getString("tbl_name")); indexes.add(idx);
            }
        }
        return indexes;
    }

    @Override public int getIndexCount(Connection conn) throws SQLException {
        return getIndexCount(conn, null);
    }

    @Override public int getIndexCount(Connection conn, String databaseName) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT count(*) FROM sqlite_master WHERE type='index' AND name NOT LIKE 'sqlite_%%'")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    @Override public String getIndexSize(Connection conn) { return null; }

    @Override public Index getIndex(Connection conn, String databaseName, String indexName) {
        Index idx = new Index(); idx.setName(indexName);
        try (Statement stmt = conn.createStatement()) {
            String escaped = indexName.replace("'", "''");
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT tbl_name, sql FROM sqlite_master WHERE type='index' AND name='" + escaped + "'")) {
                if (rs.next()) {
                    idx.setTabname(rs.getString("tbl_name"));
                    idx.setTableName(rs.getString("tbl_name"));
                    String sql = rs.getString("sql");
                    idx.setUnique(sql != null && sql.toUpperCase(java.util.Locale.ROOT).contains("CREATE UNIQUE INDEX"));
                    idx.setIdxtype(idx.isUnique() ? "UNIQUE" : "NONUNIQUE");
                }
            }
            StringBuilder cols = new StringBuilder();
            try (ResultSet irs = stmt.executeQuery("PRAGMA index_info('" + escaped + "')")) {
                while (irs.next()) {
                    String cn = irs.getString("name");
                    if (cn != null) {
                        if (cols.length() > 0) cols.append(", ");
                        cols.append(cn);
                    }
                }
            }
            idx.setCols(cols.toString());
        } catch (SQLException ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        return idx;
    }

    @Override public int getSequenceCount(Connection conn) { return 0; }
    @Override public List<Sequence> getSequences(Connection conn, String databaseName) { return List.of(); }
    @Override public int getSynonymCount(Connection conn) { return 0; }
    @Override public List<Synonym> getSynonyms(Connection conn, String databaseName) { return List.of(); }

    @Override public int getTriggerCount(Connection conn) throws SQLException {
        return getTriggerCount(conn, null);
    }

    @Override public int getTriggerCount(Connection conn, String databaseName) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT count(*) FROM sqlite_master WHERE type='trigger'")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    @Override public List<Trigger> getTriggers(Connection conn, String databaseName) throws SQLException {
        List<Trigger> triggers = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT name, tbl_name FROM sqlite_master WHERE type='trigger' ORDER BY name")) {
            while (rs.next()) {
                Trigger t = new Trigger();
                t.setName(rs.getString(1));
                t.setTableName(rs.getString(2));
                triggers.add(t);
            }
        }
        return triggers;
    }

    @Override public Trigger getTrigger(Connection conn, String databaseName, String triggerName) {
        Trigger t = new Trigger(); t.setName(triggerName); return t;
    }

    @Override public int getViewCount(Connection conn) throws SQLException {
        return getViewCount(conn, null);
    }

    @Override public int getViewCount(Connection conn, String databaseName) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT count(*) FROM sqlite_master WHERE type='view'")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    @Override public List<View> getViews(Connection conn, String databaseName) throws SQLException {
        List<View> views = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT name FROM sqlite_master WHERE type='view' ORDER BY name")) {
            while (rs.next()) {
                View v = new View(); v.setName(rs.getString(1)); views.add(v);
            }
        }
        return views;
    }

    @Override public int getSystemDualTabId(Connection conn) { return -1; }
    @Override public boolean hasSysProcTypeColumn(Connection conn) { return false; }

    @Override public int getFunctionCount(Connection conn, boolean filterType) { return 0; }
    @Override public List<Function> getFunctions(Connection conn, String databaseName, boolean filterType) { return List.of(); }
    @Override public int getProcedureCount(Connection conn, boolean filterType) { return 0; }
    @Override public List<Procedure> getProcedures(Connection conn, String databaseName, boolean filterType) { return List.of(); }
    @Override public int getPackageCount(Connection conn) { return 0; }
    @Override public List<DBPackage> getPackages(Connection conn, String databaseName) { return List.of(); }
    @Override public List<String> getStorageSpacesForCreateDatabase(Connection conn) { return List.of(); }
    @Override public void changeDatabase(Connection conn, String databaseName) {}
    @Override public void setDatabase(Connection conn, String databaseName) {}
    @Override public List<String> getIndexColumnsForTable(Connection conn, String tableName) { return List.of(); }
}
