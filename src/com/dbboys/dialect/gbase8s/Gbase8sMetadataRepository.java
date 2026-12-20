package com.dbboys.dialect.gbase8s;

import com.dbboys.dialect.common.InformixFamilyMetadataRepository;
import com.dbboys.infra.db.SqlRunner;
import com.dbboys.model.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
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
    public List<String> getPrimaryKeyColumns(Connection conn, String tableName) throws SQLException {
        return Gbase8sSqlexeRepository.executeInGbaseMode(
                conn, () -> super.getPrimaryKeyColumns(conn, tableName));
    }

    @Override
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
