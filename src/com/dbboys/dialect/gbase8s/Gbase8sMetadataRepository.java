package com.dbboys.dialect.gbase8s;

import com.dbboys.core.MetadataRepository;
import com.dbboys.dialect.common.InformixFamilyMetadataRepository;
import com.dbboys.infra.db.SqlRunner;
import com.dbboys.model.*;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * GBase 8s metadata repository. All shared logic lives in {@link InformixFamilyMetadataRepository};
 * only GBase-specific SQL text and capability overrides remain here.
 */
public class Gbase8sMetadataRepository extends InformixFamilyMetadataRepository {
    private static final Logger log = LogManager.getLogger(Gbase8sMetadataRepository.class);

    private static final String SQL_TABLE_COMMENT = """
            select max(c.comments)
            from systables t
            left join syscomments c on t.tabname = c.tabname
            where t.tabtype in ('T','E') and t.tabname=?
            """;

    private static final String SQL_XTDTYPE_COUNT = """
            select count(*) from type$
            """;

    private static final String SQL_XTDTYPES = """
            select %s, trim(typ_name) as type_name
            from type$
            """;

    @Override
    protected String systemOwnerName() {
        return "gbasedbt";
    }

    @Override
    protected String idxFirstChar(String column) {
        return "LEFT(" + column + ",1)";
    }

    @Override
    public <T> T withMetadataReadScope(Connection conn, MetadataReadWork<T> work) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(conn, work::run);
    }

    @Override
    protected String sqlTableComment() {
        return SQL_TABLE_COMMENT;
    }

    @Override
    protected String postSetDatabaseStatement() {
        return null;
    }

    @Override
    public void changeDatabase(Connection conn, String databaseName) throws SQLException {
        Gbase8sSqlexeRepository.executeInGbaseMode(conn, () -> {
            super.changeDatabase(conn, databaseName);
            return null;
        });
    }

    @Override
    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        Gbase8sSqlexeRepository.executeInGbaseMode(conn, () -> {
            super.setDatabase(conn, databaseName);
            return null;
        });
    }

    @Override
    public List<User> getUsers(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getUsers(conn));
    }

    @Override
    public List<Database> getDatabases(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getDatabases(conn));
    }

    @Override
    public CatalogNode getDatabaseInfo(Connection conn, String databaseName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getDatabaseInfo(conn, databaseName));
    }

    @Override
    public int getUserTablesCount(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getUserTablesCount(conn));
    }

    @Override
    public String getUserTablesSize(Connection conn, String databaseName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getUserTablesSize(conn, databaseName));
    }

    @Override
    public TableFolderSizes getTableFolderSizes(Connection conn, String databaseName)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getTableFolderSizes(conn, databaseName));
    }

    @Override
    public int getSystemTablesCount(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getSystemTablesCount(conn));
    }

    @Override
    public String getSystemTablesSize(Connection conn, String databaseName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getSystemTablesSize(conn, databaseName));
    }

    @Override
    public List<SysTable> getSystemTables(Connection conn, String databaseName)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getSystemTables(conn, databaseName));
    }

    @Override
    public List<Table> getUserTables(Connection conn, String databaseName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getUserTables(conn, databaseName));
    }

    @Override
    public Table getTable(Connection conn, String databaseName, String tableName)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getTable(conn, databaseName, tableName));
    }

    @Override
    public ArrayList<ColumnsInfo> getColumns(Connection conn, String tableName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(conn, () -> {
            ArrayList<ColumnsInfo> columns = Gbase8sDdlRepository.getColInfo(conn, tableName);
            applyPrimaryKeyFlags(conn, tableName, columns);
            return columns;
        });
    }

    @Override
    public Map<String, List<ColumnsInfo>> getColumnsForLobCheck(
            Connection conn, String databaseName, List<String> tableNames) throws SQLException {
        if (tableNames == null || tableNames.isEmpty()) {
            return new LinkedHashMap<>();
        }
        return Gbase8sSqlexeRepository.executeInGbaseMode(conn,
                () -> queryTypeOnlyColumns(conn, tableNames));
    }

    private Map<String, List<ColumnsInfo>> queryTypeOnlyColumns(
            Connection conn, List<String> tableNames) throws SQLException {
        Map<String, List<ColumnsInfo>> columnsByBareLower = new HashMap<>();
        List<String> bareNames = new ArrayList<>();
        Set<String> seenBares = new HashSet<>();
        for (String tableName : tableNames) {
            String bare = MetadataRepository.unqualifiedTableName(tableName);
            String lower = bare.toLowerCase(Locale.ROOT);
            columnsByBareLower.computeIfAbsent(lower, k -> new ArrayList<>());
            if (!bare.isEmpty() && seenBares.add(lower)) {
                bareNames.add(bare);
            }
        }
        int dbVersion = Gbase8sDdlRepository.getDataBaseProductVersionNumber(conn);
        final int chunkSize = 200;
        for (int start = 0; start < bareNames.size(); start += chunkSize) {
            List<String> chunk = bareNames.subList(start, Math.min(start + chunkSize, bareNames.size()));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            String sql = "SELECT t.tabname AS tabname, t.flags AS flags, sc.colno AS colno, sc.colname AS colname, "
                    + "sc.coltype AS coltype, sc.collength AS collength, sx.name AS sxname "
                    + "FROM systables t "
                    + "JOIN syscolumns sc ON t.tabid = sc.tabid AND bitand(sc.colattr, 1) = 0 "
                    + "LEFT JOIN sysxtdtypes sx ON (sx.type = sc.coltype OR sx.type = mod(sc.coltype, 256)) "
                    + "AND sx.extended_id = sc.extended_id "
                    + "WHERE t.tabname IN (" + placeholders + ") ORDER BY t.tabname, sc.colno";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < chunk.size(); i++) {
                    ps.setString(i + 1, chunk.get(i));
                }
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        List<ColumnsInfo> list = columnsByBareLower.get(
                                rs.getString("tabname").trim().toLowerCase(Locale.ROOT));
                        if (list == null) {
                            continue;
                        }
                        int collength = rs.getInt("collength");
                        String typeName = Gbase8sDdlRepository.getColTypeName(
                                rs.getInt("coltype"), collength, 0, 0, rs.getString("sxname"),
                                Gbase8sDdlRepository.getTableSqlModeByFlags(rs.getInt("flags")));
                        ColumnsInfo ci = new ColumnsInfo();
                        ci.setColNo(rs.getInt("colno"));
                        ci.setColName(rs.getString("colname"));
                        Gbase8sDdlRepository.applyColumnTypeInfo(ci, typeName, collength, dbVersion);
                        list.add(ci);
                    }
                }
            }
        }
        Map<String, List<ColumnsInfo>> result = new LinkedHashMap<>();
        for (String tableName : tableNames) {
            String key = MetadataRepository.unqualifiedTableName(tableName).toLowerCase(Locale.ROOT);
            result.put(tableName, columnsByBareLower.getOrDefault(key, List.of()));
        }
        return result;
    }

    @Override
    public List<String> getPrimaryKeyColumns(Connection conn, String tableName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getPrimaryKeyColumns(conn, tableName));
    }

    @Override
    public List<Table> getUserTableDetails(Connection conn, String databaseName) throws SQLException {
        List<Table> tables = getUserTables(conn, databaseName);
        if (tables == null || tables.isEmpty()) {
            return tables;
        }
        try {
            Map<String, String> comments = withMetadataReadScope(conn, () -> {
                SqlRunner runner = new SqlRunner(conn, 30);
                Map<String, String> m = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                List<String[]> pairs = runner.query(
                        "select trim(tabname), comments from syscomments where tabtype = 'T'",
                        null, rs -> new String[]{rs.getString(1), rs.getString(2)});
                for (String[] p : pairs) {
                    if (p[0] != null && p[1] != null && !p[1].isBlank()) m.put(p[0].trim(), p[1]);
                }
                return m;
            });
            if (comments != null && !comments.isEmpty()) {
                for (Table t : tables) {
                    if (t == null || t.getName() == null) continue;
                    String cm = comments.get(t.getName().trim());
                    if (cm != null && !cm.isBlank()) t.setTableComm(cm);
                }
            }
        } catch (Exception e) {
            log.debug("GBase 8s table comments batch query skipped: {}", e.getMessage());
        }
        return tables;
    }

    public String getTableComment(Connection conn, String tableName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getTableComment(conn, tableName));
    }

    @Override
    public List<Index> getIndexes(Connection conn, String databaseName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getIndexes(conn, databaseName));
    }

    @Override
    public Index getIndex(Connection conn, String databaseName, String indexName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getIndex(conn, databaseName, indexName));
    }

    @Override
    public List<String> getIndexColumnsForTable(Connection conn, String tableName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getIndexColumnsForTable(conn, tableName));
    }

    @Override
    public List<ForeignKey> getTableForeignKeys(Connection conn, String tableName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getTableForeignKeys(conn, tableName));
    }

    @Override
    public List<TableConstraint> getTableConstraints(Connection conn, String tableName)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> Gbase8sDdlRepository.getTableConstraintsForMigration(conn, tableName));
    }

    @Override
    public int getIndexCount(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getIndexCount(conn));
    }

    @Override
    public String getIndexSize(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getIndexSize(conn));
    }

    @Override
    public String getIndexSize(Connection conn, String databaseName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getIndexSize(conn, databaseName));
    }

    @Override
    public int getSequenceCount(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getSequenceCount(conn));
    }

    @Override
    public List<Sequence> getSequences(Connection conn, String databaseName)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getSequences(conn, databaseName));
    }

    @Override
    public List<Sequence> getSequences(Connection conn, Database database)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getSequences(conn, database));
    }

    @Override
    public int getSynonymCount(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getSynonymCount(conn));
    }

    @Override
    public List<Synonym> getSynonyms(Connection conn, String databaseName)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getSynonyms(conn, databaseName));
    }

    @Override
    public int getTriggerCount(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getTriggerCount(conn));
    }

    @Override
    public List<Trigger> getTriggers(Connection conn, String databaseName)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getTriggers(conn, databaseName));
    }

    @Override
    public Trigger getTrigger(Connection conn, String databaseName, String triggerName)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getTrigger(conn, databaseName, triggerName));
    }

    @Override
    public int getViewCount(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getViewCount(conn));
    }

    @Override
    public List<View> getViews(Connection conn, String databaseName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getViews(conn, databaseName));
    }

    @Override
    public int getSystemDualTabId(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getSystemDualTabId(conn));
    }

    @Override
    public boolean hasSysProcTypeColumn(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.hasSysProcTypeColumn(conn));
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getFunctionCount(conn, filterType));
    }

    @Override
    public List<Function> getFunctions(Connection conn, String databaseName, boolean filterType)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getFunctions(conn, databaseName, filterType));
    }

    @Override
    public int getProcedureCount(Connection conn, boolean filterType) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getProcedureCount(conn, filterType));
    }

    @Override
    public List<Procedure> getProcedures(Connection conn, String databaseName, boolean filterType)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getProcedures(conn, databaseName, filterType));
    }

    @Override
    public int getPackageCount(Connection conn) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getPackageCount(conn));
    }

    @Override
    public List<DBPackage> getPackages(Connection conn, String databaseName)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getPackages(conn, databaseName));
    }

    @Override
    public List<String> getStorageSpacesForCreateDatabase(Connection conn)
            throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getStorageSpacesForCreateDatabase(conn));
    }

    @Override
    public List<MetadataObjectRef> getForeignKeyReferences(
            Connection conn, String databaseName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getForeignKeyReferences(conn, databaseName));
    }

    @Override
    public String getTableSqlMode(Connection conn, String tableName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getTableSqlMode(conn, tableName));
    }

    @Override
    public int getObjectTypeCount(Connection conn, String databaseName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(conn, () -> {
            try {
                SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
                Integer value = runner.queryOne(SQL_XTDTYPE_COUNT, null, rs -> rs.getInt(1));
                return value == null ? 0 : value;
            } catch (SQLException e) {
                log.error("Exception caught and handled by fallback (no rethrow)", e);
                return 0;
            }
        });
    }

    @Override
    public List<Type> getObjectTypes(Connection conn, String databaseName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(conn, () -> {
            try {
                SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
                String dbLit = toSqlStringLiteral(databaseName);
                String sql = SQL_XTDTYPES.formatted(dbLit);
                return runner.query(sql, null, rs -> {
                    Type row = new Type(rs.getString(2));
                    row.setDatabase(rs.getString(1));
                    //row.setTypeKind(gbaseXtdTypeKind(rs.getInt(3)));
                    return row;
                });
            } catch (SQLException e) {
                log.error("Exception caught and handled by fallback (no rethrow)", e);
                return List.of();
            }
        });
    }

    @Override
    public List<MetadataObjectRef> getObjectReferences(Connection conn, String databaseName,
                                                        MetadataObjectKind kind) throws SQLException {
        if (kind != MetadataObjectKind.TYPE) {
            return Gbase8sSqlexeRepository.executeInGbaseMode(
                    conn, () -> super.getObjectReferences(conn, databaseName, kind));
        }
        return Gbase8sSqlexeRepository.executeInGbaseMode(conn, () -> {
            try {
                String sql = SQL_XTDTYPES.formatted(toSqlStringLiteral(databaseName));
                return new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS)
                        .query(sql, null, rs -> new MetadataObjectRef(rs.getString(2)));
            } catch (SQLException e) {
                log.error("Exception caught and handled by fallback (no rethrow)", e);
                return List.of();
            }
        });
    }

    @Override
    public int getQueueCount(Connection conn, String databaseName) throws SQLException {
        return 0;
    }

    @Override
    public List<Queue> getQueues(Connection conn, String databaseName) throws SQLException {
        return List.of();
    }
}
