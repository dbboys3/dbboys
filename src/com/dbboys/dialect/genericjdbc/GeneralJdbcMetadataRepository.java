package com.dbboys.dialect.genericjdbc;

import com.dbboys.core.MetadataRepository;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.Database;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Function;
import com.dbboys.model.Index;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;
import com.dbboys.model.Procedure;
import com.dbboys.model.Sequence;
import com.dbboys.model.Synonym;
import com.dbboys.model.SysTable;
import com.dbboys.model.Table;
import com.dbboys.model.Trigger;
import com.dbboys.model.User;
import com.dbboys.model.View;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class GeneralJdbcMetadataRepository implements MetadataRepository {
    private static final Logger log = LogManager.getLogger(GeneralJdbcMetadataRepository.class);

    @Override
    public List<User> getUsers(Connection conn) {
        return List.of();
    }

    @Override
    public List<Database> getDatabases(Connection conn) throws SQLException {
        LinkedHashMap<String, Database> catalogs = new LinkedHashMap<>();
        if (conn == null) {
            return List.of();
        }
        DatabaseMetaData metaData = conn.getMetaData();
        try (ResultSet rs = metaData.getCatalogs()) {
            while (rs.next()) {
                String name = trimToEmpty(rs.getString(1));
                if (!name.isEmpty()) {
                    catalogs.putIfAbsent(name.toLowerCase(Locale.ROOT), createCatalog(name));
                }
            }
        } catch (SQLException ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // fall through
        }
        if (catalogs.isEmpty()) {
            try (ResultSet rs = metaData.getSchemas()) {
                while (rs.next()) {
                    String schema = trimToEmpty(rs.getString("TABLE_SCHEM"));
                    if (!schema.isEmpty()) {
                        catalogs.putIfAbsent(schema.toLowerCase(Locale.ROOT), createCatalog(schema));
                    }
                }
            } catch (SQLException ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                // fall through
            }
        }
        if (catalogs.isEmpty()) {
            String currentCatalog = trimToEmpty(conn.getCatalog());
            if (currentCatalog.isEmpty()) {
                try {
                    currentCatalog = trimToEmpty(conn.getSchema());
                } catch (Throwable ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    // ignore
                }
            }
            if (currentCatalog.isEmpty()) {
                currentCatalog = "DEFAULT";
            }
            catalogs.put(currentCatalog.toLowerCase(Locale.ROOT), createCatalog(currentCatalog));
        }
        return new ArrayList<>(catalogs.values());
    }

    @Override
    public CatalogNode getDatabaseInfo(Connection conn, String databaseName) {
        return createCatalog(blankToFallback(databaseName, "DEFAULT"));
    }

    @Override
    public int getUserTablesCount(Connection conn) throws SQLException {
        return getUserTablesCount(conn, null);
    }

    @Override
    public int getUserTablesCount(Connection conn, String databaseName) throws SQLException {
        return getObjectReferences(conn, databaseName, MetadataObjectKind.TABLE).size();
    }

    @Override
    public String getUserTablesSize(Connection conn, String databaseName) {
        return "";
    }

    @Override
    public int getSystemTablesCount(Connection conn) {
        return 0;
    }

    @Override
    public String getSystemTablesSize(Connection conn, String databaseName) {
        return "";
    }

    @Override
    public List<SysTable> getSystemTables(Connection conn, String databaseName) {
        return List.of();
    }

    @Override
    public List<Table> getUserTables(Connection conn, String databaseName) throws SQLException {
        ArrayList<Table> tables = new ArrayList<>();
        Scope scope = resolveScope(conn, databaseName);
        for (Map<String, String> row : queryTableRows(conn.getMetaData(), scope, "TABLE")) {
            Table table = new Table(row.get("TABLE_NAME"));
            table.setTableCatalog(firstNonBlank(row.get("TABLE_CAT"), scope.catalog(), scope.schemaDisplay()));
            table.setTableOwner(firstNonBlank(row.get("TABLE_SCHEM"), scope.schemaDisplay()));
            table.setTableTypeCode(trimToEmpty(row.get("TABLE_TYPE")));
            table.setTableComm(trimToEmpty(row.get("REMARKS")));
            tables.add(table);
        }
        return tables;
    }

    @Override
    public List<MetadataObjectRef> getObjectReferences(Connection conn, String databaseName,
                                                        MetadataObjectKind kind) throws SQLException {
        if (kind == null) {
            return List.of();
        }
        return switch (kind) {
            case TABLE -> jdbcTableReferences(conn, databaseName, "TABLE");
            case VIEW -> jdbcTableReferences(conn, databaseName, "VIEW");
            case INDEX -> jdbcIndexReferences(conn, databaseName);
            case FUNCTION -> jdbcRoutineReferences(conn, databaseName, true);
            case PROCEDURE -> jdbcRoutineReferences(conn, databaseName, false);
            case FOREIGN_KEY -> jdbcForeignKeyReferences(conn, databaseName);
            case SYSTEM_TABLE, SEQUENCE, SYNONYM, TRIGGER, PACKAGE,
                    TYPE, QUEUE, JOB, RECYCLE_BIN -> List.of();
        };
    }

    private List<MetadataObjectRef> jdbcTableReferences(Connection conn, String databaseName,
                                                         String tableType) throws SQLException {
        Scope scope = resolveScope(conn, databaseName);
        List<MetadataObjectRef> result = new ArrayList<>();
        for (Map<String, String> row : queryTableRows(conn.getMetaData(), scope, tableType)) {
            String name = trimToEmpty(row.get("TABLE_NAME"));
            if (!name.isEmpty()) {
                result.add(new MetadataObjectRef(name));
            }
        }
        return result;
    }

    private List<MetadataObjectRef> jdbcRoutineReferences(Connection conn, String databaseName,
                                                           boolean function) throws SQLException {
        Scope scope = resolveScope(conn, databaseName);
        LinkedHashSet<MetadataObjectRef> result = new LinkedHashSet<>();
        String column = function ? "FUNCTION_NAME" : "PROCEDURE_NAME";
        for (Map<String, String> row : queryRoutineRows(conn.getMetaData(), scope, function)) {
            String name = trimToEmpty(row.get(column));
            if (!name.isEmpty()) {
                result.add(new MetadataObjectRef(name));
            }
        }
        return new ArrayList<>(result);
    }

    private List<MetadataObjectRef> jdbcIndexReferences(Connection conn, String databaseName)
            throws SQLException {
        DatabaseMetaData metaData = conn.getMetaData();
        Scope scope = resolveScope(conn, databaseName);
        LinkedHashSet<MetadataObjectRef> result = new LinkedHashSet<>();
        for (MetadataObjectRef table : jdbcTableReferences(conn, databaseName, "TABLE")) {
            for (Map<String, String> row : queryIndexRows(metaData, scope, table.name())) {
                String name = trimToEmpty(row.get("INDEX_NAME"));
                if (!name.isEmpty()) {
                    result.add(new MetadataObjectRef(name, table.name()));
                }
            }
        }
        return new ArrayList<>(result);
    }

    private List<MetadataObjectRef> jdbcForeignKeyReferences(Connection conn,
                                                              String databaseName)
            throws SQLException {
        DatabaseMetaData metaData = conn.getMetaData();
        Scope scope = resolveScope(conn, databaseName);
        LinkedHashSet<MetadataObjectRef> result = new LinkedHashSet<>();
        for (MetadataObjectRef table : jdbcTableReferences(conn, databaseName, "TABLE")) {
            for (Map<String, String> row : queryMetaRows(scope, true,
                    (cat, sch) -> metaData.getImportedKeys(cat, sch, table.name()))) {
                String name = trimToEmpty(row.get("FK_NAME"));
                if (!name.isEmpty()) {
                    String parent = trimToEmpty(row.get("FKTABLE_NAME"));
                    result.add(new MetadataObjectRef(
                            name, parent.isEmpty() ? table.name() : parent));
                }
            }
        }
        return new ArrayList<>(result);
    }

    private List<Map<String, String>> queryTableRows(DatabaseMetaData metaData, Scope scope,
                                                      String... types) throws SQLException {
        List<Map<String, String>> rows = queryMetaRows(scope, false,
                (cat, sch) -> metaData.getTables(cat, sch, "%", types));
        if (rows.isEmpty() && scope.catalog() != null) {
            String target = scope.catalog();
            rows = rows.stream()
                    .filter(r -> target.equalsIgnoreCase(trimToEmpty(r.get("TABLE_CAT")))
                            || target.equalsIgnoreCase(trimToEmpty(r.get("TABLE_SCHEM"))))
                    .toList();
        }
        return rows;
    }

    private List<Map<String, String>> queryRoutineRows(DatabaseMetaData metaData, Scope scope,
                                                        boolean function) throws SQLException {
        String nameCol = function ? "FUNCTION_NAME" : "PROCEDURE_NAME";
        List<Map<String, String>> rows = queryMetaRows(scope, true,
                (cat, sch) -> function
                        ? metaData.getFunctions(cat, sch, "%")
                        : metaData.getProcedures(cat, sch, "%"));
        rows.removeIf(r -> trimToEmpty(r.get(nameCol)).isEmpty());
        return rows;
    }

    private List<Map<String, String>> queryIndexRows(DatabaseMetaData metaData, Scope scope,
                                                      String tableName) throws SQLException {
        return queryMetaRows(scope, true,
                (cat, sch) -> metaData.getIndexInfo(cat, sch, tableName, false, false));
    }

    @FunctionalInterface
    private interface MetaDataCall {
        ResultSet run(String catalog, String schemaPattern) throws SQLException;
    }

    private List<Map<String, String>> queryMetaRows(Scope scope, boolean tolerateErrors,
                                                    MetaDataCall call) throws SQLException {
        List<Map<String, String>> rows = invokeMetaRows(scope.catalog(), scope.schemaPattern(), call, tolerateErrors);
        if (rows.isEmpty() && scope.catalog() != null) {
            rows = invokeMetaRows(null, scope.catalog(), call, true);
        }
        return rows;
    }

    private List<Map<String, String>> invokeMetaRows(String catalog, String schemaPattern,
                                                     MetaDataCall call, boolean tolerateErrors) throws SQLException {
        List<Map<String, String>> rows = new ArrayList<>();
        try (ResultSet rs = call.run(catalog, schemaPattern)) {
            java.sql.ResultSetMetaData md = rs.getMetaData();
            int cols = md.getColumnCount();
            while (rs.next()) {
                Map<String, String> row = new LinkedHashMap<>();
                for (int i = 1; i <= cols; i++) {
                    row.put(md.getColumnLabel(i).toUpperCase(Locale.ROOT), rs.getString(i));
                }
                rows.add(row);
            }
        } catch (SQLException e) {
            if (!tolerateErrors) {
                throw e;
            }
            log.warn("JDBC metadata query skipped: {}", e.getMessage());
        }
        return rows;
    }

    @Override
    public Table getTable(Connection conn, String databaseName, String tableName) throws SQLException {
        Scope scope = resolveScope(conn, databaseName);
        NameParts parts = parseName(tableName);
        DatabaseMetaData metaData = conn.getMetaData();
        try (ResultSet rs = metaData.getTables(
                firstNonBlank(scope.catalog(), parts.catalog()),
                firstNonBlank(parts.schema(), scope.schemaPattern()),
                parts.objectName(),
                new String[]{"TABLE"})) {
            if (rs.next()) {
                Table table = new Table(trimToEmpty(rs.getString("TABLE_NAME")));
                table.setTableCatalog(firstNonBlank(rs.getString("TABLE_CAT"), scope.catalog(), scope.schemaDisplay()));
                table.setTableOwner(firstNonBlank(rs.getString("TABLE_SCHEM"), scope.schemaDisplay()));
                table.setTableTypeCode(trimToEmpty(rs.getString("TABLE_TYPE")));
                table.setTableComm(trimToEmpty(rs.getString("REMARKS")));
                return table;
            }
        }
        return new Table(blankToFallback(parts.objectName(), blankToFallback(tableName, "")));
    }

    @Override
    public String getTableComment(Connection conn, String tableName) throws SQLException {
        NameParts parts = parseName(tableName);
        DatabaseMetaData metaData = conn.getMetaData();
        try (ResultSet rs = metaData.getTables(parts.catalog(), parts.schema(), parts.objectName(), null)) {
            if (rs.next()) {
                return trimToEmpty(rs.getString("REMARKS"));
            }
        }
        return "";
    }

    @Override
    public ArrayList<ColumnsInfo> getColumns(Connection conn, String tableName) throws SQLException {
        ArrayList<ColumnsInfo> columns = new ArrayList<>();
        if (conn == null || tableName == null || tableName.isBlank()) {
            return columns;
        }
        DatabaseMetaData metaData = conn.getMetaData();
        NameParts parts = parseName(tableName);
        Set<String> primaryKeys = loadPrimaryKeys(metaData, parts);
        int ordinal = 1;
        try (ResultSet rs = metaData.getColumns(parts.catalog(), parts.schema(), parts.objectName(), null)) {
            while (rs.next()) {
                ColumnsInfo column = new ColumnsInfo();
                String name = trimToEmpty(rs.getString("COLUMN_NAME"));
                column.setColNo(rs.getInt("ORDINAL_POSITION") > 0 ? rs.getInt("ORDINAL_POSITION") : ordinal++);
                column.setColName(name);
                String typeName = trimToEmpty(rs.getString("TYPE_NAME"));
                column.setColType(typeName);
                int columnSize = rs.getInt("COLUMN_SIZE");
                column.setColLength(columnSize);
                column.setTypeP(columnSize);
                column.setTypeS(rs.getInt("DECIMAL_DIGITS"));
                column.setIsNullable(DatabaseMetaData.columnNullable == rs.getInt("NULLABLE"));
                column.setIsPK(primaryKeys.contains(name.toLowerCase(Locale.ROOT)));
                column.setColDef(rs.getString("COLUMN_DEF"));
                column.setColComm(trimToEmpty(rs.getString("REMARKS")));
                String autoIncrement = trimToEmpty(safeGetString(rs, "IS_AUTOINCREMENT"));
                column.setIsAutoincrement("YES".equalsIgnoreCase(autoIncrement));
                String isGenerated = trimToEmpty(safeGetString(rs, "IS_GENERATEDCOLUMN"));
                column.setGeneratedColumn("YES".equalsIgnoreCase(isGenerated));
                columns.add(column);
            }
        }
        return columns;
    }

    @Override
    public List<Index> getIndexes(Connection conn, String databaseName) throws SQLException {
        ArrayList<Index> indexes = new ArrayList<>();
        DatabaseMetaData metaData = conn.getMetaData();
        Scope scope = resolveScope(conn, databaseName);
        for (MetadataObjectRef table : jdbcTableReferences(conn, databaseName, "TABLE")) {
            Map<String, List<String>> indexColumns = new LinkedHashMap<>();
            Map<String, Boolean> nonUniqueByIndex = new LinkedHashMap<>();
            for (Map<String, String> row : queryIndexRows(metaData, scope, table.name())) {
                String indexName = trimToEmpty(row.get("INDEX_NAME"));
                if (indexName.isEmpty()) {
                    continue;
                }
                String columnName = trimToEmpty(row.get("COLUMN_NAME"));
                indexColumns.computeIfAbsent(indexName, key -> new ArrayList<>());
                if (!columnName.isEmpty()) {
                    indexColumns.get(indexName).add(columnName);
                }
                nonUniqueByIndex.putIfAbsent(indexName, "true".equalsIgnoreCase(row.get("NON_UNIQUE")));
            }
            for (Map.Entry<String, List<String>> entry : indexColumns.entrySet()) {
                Index index = new Index(entry.getKey());
                index.setDatabase(blankToFallback(databaseName, firstNonBlank(scope.catalog(), scope.schemaDisplay(), "DEFAULT")));
                index.setTabname(table.name());
                index.setCols(String.join(", ", entry.getValue()));
                index.setIdxtype(Boolean.TRUE.equals(nonUniqueByIndex.get(entry.getKey())) ? "NONUNIQUE" : "UNIQUE");
                indexes.add(index);
            }
        }
        return indexes;
    }

    @Override
    public int getIndexCount(Connection conn) throws SQLException {
        return getIndexCount(conn, null);
    }

    @Override
    public int getIndexCount(Connection conn, String databaseName) throws SQLException {
        return getObjectReferences(conn, databaseName, MetadataObjectKind.INDEX).size();
    }

    @Override
    public String getIndexSize(Connection conn) {
        return "";
    }

    @Override
    public Index getIndex(Connection conn, String databaseName, String indexName) throws SQLException {
        for (Index index : getIndexes(conn, databaseName)) {
            if (index.getName().equalsIgnoreCase(indexName)) {
                return index;
            }
        }
        return new Index(indexName);
    }

    @Override
    public int getSequenceCount(Connection conn) {
        return 0;
    }

    @Override
    public List<Sequence> getSequences(Connection conn, String databaseName) {
        return List.of();
    }

    @Override
    public int getSynonymCount(Connection conn) {
        return 0;
    }

    @Override
    public List<Synonym> getSynonyms(Connection conn, String databaseName) {
        return List.of();
    }

    @Override
    public int getTriggerCount(Connection conn) {
        return 0;
    }

    @Override
    public List<Trigger> getTriggers(Connection conn, String databaseName) {
        return List.of();
    }

    @Override
    public Trigger getTrigger(Connection conn, String databaseName, String triggerName) {
        return new Trigger(triggerName);
    }

    @Override
    public int getViewCount(Connection conn) throws SQLException {
        return getViewCount(conn, null);
    }

    @Override
    public int getViewCount(Connection conn, String databaseName) throws SQLException {
        return getObjectReferences(conn, databaseName, MetadataObjectKind.VIEW).size();
    }

    @Override
    public List<View> getViews(Connection conn, String databaseName) throws SQLException {
        ArrayList<View> views = new ArrayList<>();
        Scope scope = resolveScope(conn, databaseName);
        for (Map<String, String> row : queryTableRows(conn.getMetaData(), scope, "VIEW")) {
            View view = new View(row.get("TABLE_NAME"));
            view.setDbname(firstNonBlank(row.get("TABLE_CAT"), scope.catalog(), scope.schemaDisplay(), databaseName));
            view.setOwner(trimToEmpty(row.get("TABLE_SCHEM")));
            view.setCreateTime("");
            views.add(view);
        }
        return views;
    }

    @Override
    public int getSystemDualTabId(Connection conn) {
        return 0;
    }

    @Override
    public boolean hasSysProcTypeColumn(Connection conn) {
        return false;
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType) throws SQLException {
        return getFunctionCount(conn, filterType, null);
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType, String databaseName) throws SQLException {
        return getObjectReferences(conn, databaseName, MetadataObjectKind.FUNCTION).size();
    }

    @Override
    public List<Function> getFunctions(Connection conn, String databaseName, boolean filterType) throws SQLException {
        ArrayList<Function> functions = new ArrayList<>();
        Scope scope = resolveScope(conn, databaseName);
        for (Map<String, String> row : queryRoutineRows(conn.getMetaData(), scope, true)) {
            Function function = new Function(trimToEmpty(row.get("FUNCTION_NAME")));
            function.setDatabase(firstNonBlank(scope.catalog(), scope.schemaDisplay(), databaseName));
            function.setOwner(trimToEmpty(row.get("FUNCTION_SCHEM")));
            functions.add(function);
        }
        return functions;
    }

    @Override
    public int getProcedureCount(Connection conn, boolean filterType) throws SQLException {
        return getProcedureCount(conn, filterType, null);
    }

    @Override
    public int getProcedureCount(Connection conn, boolean filterType, String databaseName) throws SQLException {
        return getObjectReferences(conn, databaseName, MetadataObjectKind.PROCEDURE).size();
    }

    @Override
    public List<Procedure> getProcedures(Connection conn, String databaseName, boolean filterType) throws SQLException {
        ArrayList<Procedure> procedures = new ArrayList<>();
        Scope scope = resolveScope(conn, databaseName);
        for (Map<String, String> row : queryRoutineRows(conn.getMetaData(), scope, false)) {
            Procedure procedure = new Procedure(trimToEmpty(row.get("PROCEDURE_NAME")));
            procedure.setDatabase(firstNonBlank(scope.catalog(), scope.schemaDisplay(), databaseName));
            procedure.setOwner(trimToEmpty(row.get("PROCEDURE_SCHEM")));
            procedures.add(procedure);
        }
        return procedures;
    }

    @Override
    public int getPackageCount(Connection conn) {
        return 0;
    }

    @Override
    public List<com.dbboys.model.DBPackage> getPackages(Connection conn, String databaseName) {
        return List.of();
    }

    @Override
    public List<String> getStorageSpacesForCreateDatabase(Connection conn) {
        return List.of();
    }

    @Override
    public void changeDatabase(Connection conn, String databaseName) throws SQLException {
        setDatabase(conn, databaseName);
    }

    @Override
    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        if (conn == null || databaseName == null || databaseName.isBlank()) {
            return;
        }
        try {
            conn.setCatalog(databaseName);
            return;
        } catch (SQLException ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // fall through
        }
        try {
            conn.setSchema(databaseName);
        } catch (Throwable ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // best effort only
        }
    }

    @Override
    public List<String> getIndexColumnsForTable(Connection conn, String tableName) throws SQLException {
        ArrayList<String> columns = new ArrayList<>();
        DatabaseMetaData metaData = conn.getMetaData();
        NameParts parts = parseName(tableName);
        try (ResultSet rs = metaData.getIndexInfo(parts.catalog(), parts.schema(), parts.objectName(), false, false)) {
            while (rs.next()) {
                String columnName = trimToEmpty(rs.getString("COLUMN_NAME"));
                if (!columnName.isEmpty() && !columns.contains(columnName)) {
                    columns.add(columnName);
                }
            }
        }
        return columns;
    }

    private Set<String> loadPrimaryKeys(DatabaseMetaData metaData, NameParts parts) throws SQLException {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        try (ResultSet rs = metaData.getPrimaryKeys(parts.catalog(), parts.schema(), parts.objectName())) {
            while (rs.next()) {
                String columnName = trimToEmpty(rs.getString("COLUMN_NAME"));
                if (!columnName.isEmpty()) {
                    keys.add(columnName.toLowerCase(Locale.ROOT));
                }
            }
        }
        return keys;
    }

    private Scope resolveScope(Connection conn, String databaseName) throws SQLException {
        String currentCatalog = trimToEmpty(conn == null ? null : conn.getCatalog());
        String currentSchema = "";
        if (conn != null) {
            try {
                currentSchema = trimToEmpty(conn.getSchema());
            } catch (Throwable ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                currentSchema = "";
            }
        }
        String schemaPattern = currentSchema.isEmpty() ? null : currentSchema;
        String database = trimToEmpty(databaseName);
        if (database.isEmpty()) {
            return new Scope(currentCatalog, schemaPattern, currentSchema);
        }
        if (!currentCatalog.isEmpty() && database.equalsIgnoreCase(currentCatalog)) {
            return new Scope(currentCatalog, schemaPattern, database);
        }
        if (!currentSchema.isEmpty() && database.equalsIgnoreCase(currentSchema)) {
            return new Scope(currentCatalog, schemaPattern, database);
        }
        if (currentCatalog.isEmpty()) {
            return new Scope(null, database, database);
        }
        return new Scope(database, null, database);
    }

    private Database createCatalog(String name) {
        Database catalog = new Database(name);
        catalog.setDbOwner("");
        catalog.setDbLog("");
        catalog.setDbSpace("");
        catalog.setDbSize("");
        catalog.setDbCreated("");
        catalog.setDbLocale("");
        catalog.setDbUseGLU("");
        return catalog;
    }

    private NameParts parseName(String rawName) {
        if (rawName == null) {
            return new NameParts(null, null, "");
        }
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < rawName.length(); i++) {
            char ch = rawName.charAt(i);
            if (ch == '"') {
                inQuotes = !inQuotes;
            }
            if (ch == '.' && !inQuotes) {
                parts.add(unquote(current.toString()));
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        parts.add(unquote(current.toString()));
        if (parts.size() >= 3) {
            return new NameParts(parts.get(parts.size() - 3), parts.get(parts.size() - 2), parts.get(parts.size() - 1));
        }
        if (parts.size() == 2) {
            return new NameParts(null, parts.get(0), parts.get(1));
        }
        return new NameParts(null, null, parts.get(0));
    }

    private static String unquote(String value) {
        String text = trimToEmpty(value);
        if ((text.startsWith("\"") && text.endsWith("\"")) || (text.startsWith("`") && text.endsWith("`"))) {
            return text.substring(1, text.length() - 1);
        }
        return text;
    }

    private static String safeGetString(ResultSet rs, String columnLabel) {
        try {
            return rs.getString(columnLabel);
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return "";
        }
    }

    private static String trimToEmpty(String text) {
        return text == null ? "" : text.trim();
    }

    private static String blankToFallback(String text, String fallback) {
        String trimmed = trimToEmpty(text);
        return trimmed.isEmpty() ? fallback : trimmed;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private record Scope(String catalog, String schemaPattern, String schemaDisplay) {
    }

    private record NameParts(String catalog, String schema, String objectName) {
    }
}
