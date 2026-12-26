package com.dbboys.dialect.db2;

import com.dbboys.core.MetadataRepository;
import com.dbboys.infra.db.SqlRunner;
import com.dbboys.model.*;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * Db2 metadata repository backed by the SYSCAT catalog views.
 * Tree level 1 lists schemas (SCHEMA catalog model, like Oracle).
 */
public final class Db2MetadataRepository implements MetadataRepository {
    private static final Logger log = LogManager.getLogger(Db2MetadataRepository.class);

    /** SQLState thrown to request a reconnect-based database switch. */
    public static final String RECONNECT_REQUIRED_STATE = "25P01";

    private static final int QUERY_TIMEOUT_SECONDS = 300;

    private static final String SQL_SCHEMAS = """
            SELECT SCHEMANAME, OWNER, CREATE_TIME
            FROM SYSCAT.SCHEMATA
            ORDER BY SCHEMANAME
            """;

    private static final String SQL_SCHEMA_INFO = """
            SELECT SCHEMANAME, OWNER, CREATE_TIME
            FROM SYSCAT.SCHEMATA
            WHERE SCHEMANAME = ?
            """;

    private static final String SQL_SCHEMA_SIZES = """
            SELECT t.TABSCHEMA,
                   SUM(CASE WHEN t.NPAGES < 0 OR ts.PAGESIZE IS NULL THEN 0
                            ELSE t.NPAGES * ts.PAGESIZE END) AS TOTAL_BYTES
            FROM SYSCAT.TABLES t
            LEFT JOIN SYSCAT.TABLESPACES ts ON ts.TBSPACE = t.TBSPACE
            WHERE t.TYPE IN ('T', 'S', 'N', 'H', 'U')
            GROUP BY t.TABSCHEMA
            """;

    private static final String SQL_TABLES = """
            SELECT t.TABNAME, t.TABSCHEMA, t.CREATE_TIME,
                   COALESCE(t.REMARKS, '') AS TAB_COMMENT,
                   CASE WHEN t.CARD < 0 THEN 0 ELSE t.CARD END AS NUM_ROWS,
                   CASE WHEN t.NPAGES < 0 OR ts.PAGESIZE IS NULL THEN NULL
                        ELSE t.NPAGES * ts.PAGESIZE END AS TOTAL_BYTES
            FROM SYSCAT.TABLES t
            LEFT JOIN SYSCAT.TABLESPACES ts ON ts.TBSPACE = t.TBSPACE
            WHERE t.TABSCHEMA = ?
              AND t.TYPE IN ('T', 'S', 'N', 'H', 'U')
            ORDER BY t.TABNAME
            """;

    private static final String SQL_TABLE_DETAIL = """
            SELECT t.TABNAME, t.TABSCHEMA, t.CREATE_TIME,
                   COALESCE(t.REMARKS, '') AS TAB_COMMENT,
                   CASE WHEN t.CARD < 0 THEN 0 ELSE t.CARD END AS NUM_ROWS,
                   CASE WHEN t.NPAGES < 0 OR ts.PAGESIZE IS NULL THEN NULL
                        ELSE t.NPAGES * ts.PAGESIZE END AS TOTAL_BYTES
            FROM SYSCAT.TABLES t
            LEFT JOIN SYSCAT.TABLESPACES ts ON ts.TBSPACE = t.TBSPACE
            WHERE t.TABSCHEMA = ?
              AND t.TABNAME = ?
            """;

    private static final String SQL_TABLES_SIZE = """
            SELECT SUM(CASE WHEN t.NPAGES < 0 OR ts.PAGESIZE IS NULL THEN 0
                            ELSE t.NPAGES * ts.PAGESIZE END)
            FROM SYSCAT.TABLES t
            LEFT JOIN SYSCAT.TABLESPACES ts ON ts.TBSPACE = t.TBSPACE
            WHERE t.TABSCHEMA = ?
              AND t.TYPE IN ('T', 'S', 'N', 'H', 'U')
            """;

    private static final String SQL_TABLES_COUNT = """
            SELECT COUNT(*)
            FROM SYSCAT.TABLES
            WHERE TABSCHEMA = ?
              AND TYPE IN ('T', 'S', 'N', 'H', 'U')
            """;

    private static final String SQL_TABLE_COMMENT = """
            SELECT COALESCE(REMARKS, '')
            FROM SYSCAT.TABLES
            WHERE TABSCHEMA = ?
              AND TABNAME = ?
            """;

    private static final String SQL_COLUMNS = """
            SELECT COLNAME, TYPENAME, LENGTH, SCALE, NULLS, DEFAULT, REMARKS,
                   IDENTITY, GENERATED, TEXT, COLNO
            FROM SYSCAT.COLUMNS
            WHERE TABSCHEMA = ?
              AND TABNAME = ?
              AND HIDDEN = ''
            ORDER BY COLNO
            """;

    private static final String SQL_PK_COLUMNS = """
            SELECT k.COLNAME
            FROM SYSCAT.TABCONST c
            JOIN SYSCAT.KEYCOLUSE k
              ON k.CONSTNAME = c.CONSTNAME
             AND k.TABSCHEMA = c.TABSCHEMA
             AND k.TABNAME = c.TABNAME
            WHERE c.TABSCHEMA = ?
              AND c.TABNAME = ?
              AND c.TYPE = 'P'
            ORDER BY k.COLSEQ
            """;

    private static final String SQL_UNIQUE_CONSTRAINTS = """
            SELECT c.CONSTNAME, k.COLNAME
            FROM SYSCAT.TABCONST c
            JOIN SYSCAT.KEYCOLUSE k
              ON k.CONSTNAME = c.CONSTNAME
             AND k.TABSCHEMA = c.TABSCHEMA
             AND k.TABNAME = c.TABNAME
            WHERE c.TABSCHEMA = ?
              AND c.TABNAME = ?
              AND c.TYPE = 'U'
            ORDER BY c.CONSTNAME, k.COLSEQ
            """;

    private static final String SQL_CHECK_CONSTRAINTS = """
            SELECT c.CONSTNAME, ch.TEXT
            FROM SYSCAT.TABCONST c
            JOIN SYSCAT.CHECKS ch
              ON ch.CONSTNAME = c.CONSTNAME
             AND ch.TABSCHEMA = c.TABSCHEMA
             AND ch.TABNAME = c.TABNAME
            WHERE c.TABSCHEMA = ?
              AND c.TABNAME = ?
              AND c.TYPE = 'C'
            ORDER BY c.CONSTNAME
            """;

    private static final String SQL_INDEXES = """
            SELECT i.INDNAME, i.TABNAME, i.INDEXTYPE, i.UNIQUERULE,
                   COALESCE(i.REMARKS, '') AS IDX_COMMENT
            FROM SYSCAT.INDEXES i
            WHERE i.TABSCHEMA = ?
            ORDER BY i.INDNAME
            """;

    private static final String SQL_INDEX_DETAIL = """
            SELECT i.INDNAME, i.TABNAME, i.INDEXTYPE, i.UNIQUERULE
            FROM SYSCAT.INDEXES i
            WHERE i.INDSCHEMA = ?
              AND i.INDNAME = ?
            """;

    private static final String SQL_INDEX_COUNT = """
            SELECT COUNT(*)
            FROM SYSCAT.INDEXES
            WHERE TABSCHEMA = ?
            """;

    private static final String SQL_INDEX_COLUMNS = """
            SELECT c.COLNAME, c.COLORDER
            FROM SYSCAT.INDEXCOLUSE c
            JOIN SYSCAT.INDEXES i
              ON i.INDSCHEMA = c.INDSCHEMA
             AND i.INDNAME = c.INDNAME
            WHERE i.TABSCHEMA = ?
              AND i.TABNAME = ?
            ORDER BY c.INDNAME, c.COLSEQ
            """;

    private static final String SQL_INDEX_COLUMNS_OF = """
            SELECT c.COLNAME, c.COLORDER
            FROM SYSCAT.INDEXCOLUSE c
            WHERE c.INDSCHEMA = ?
              AND c.INDNAME = ?
            ORDER BY c.COLSEQ
            """;

    private static final String SQL_VIEWS = """
            SELECT TABNAME AS VIEWNAME, TABSCHEMA, CREATE_TIME
            FROM SYSCAT.TABLES
            WHERE TABSCHEMA = ?
              AND TYPE = 'V'
            ORDER BY TABNAME
            """;

    private static final String SQL_VIEW_COUNT = """
            SELECT COUNT(*)
            FROM SYSCAT.TABLES
            WHERE TABSCHEMA = ?
              AND TYPE = 'V'
            """;

    private static final String SQL_SEQUENCES = """
            SELECT SEQNAME, MINVALUE, MAXVALUE, INCREMENT, CACHE, NEXTCACHEFIRSTVALUE
            FROM SYSCAT.SEQUENCES
            WHERE SEQSCHEMA = ?
              AND SEQTYPE = 'S'
            ORDER BY SEQNAME
            """;

    private static final String SQL_SEQUENCE_COUNT = """
            SELECT COUNT(*)
            FROM SYSCAT.SEQUENCES
            WHERE SEQSCHEMA = ?
              AND SEQTYPE = 'S'
            """;

    private static final String SQL_SYNONYMS = """
            SELECT TABNAME AS SYNNAME, BASE_TABSCHEMA AS BASETABSCHEMA, BASE_TABNAME AS BASETABNAME, CREATE_TIME
            FROM SYSCAT.TABLES
            WHERE TABSCHEMA = ?
              AND TYPE = 'A'
            ORDER BY TABNAME
            """;

    private static final String SQL_SYNONYM_COUNT = """
            SELECT COUNT(*)
            FROM SYSCAT.TABLES
            WHERE TABSCHEMA = ?
              AND TYPE = 'A'
            """;

    private static final String SQL_TRIGGERS = """
            SELECT TRIGNAME, TABNAME, TRIGEVENT, TRIGTIME, CREATE_TIME
            FROM SYSCAT.TRIGGERS
            WHERE TRIGSCHEMA = ?
            ORDER BY TRIGNAME
            """;

    private static final String SQL_TRIGGER_DETAIL = """
            SELECT TRIGNAME, TABNAME, TRIGEVENT, TRIGTIME
            FROM SYSCAT.TRIGGERS
            WHERE TRIGSCHEMA = ?
              AND TRIGNAME = ?
            """;

    private static final String SQL_TRIGGER_COUNT = """
            SELECT COUNT(*)
            FROM SYSCAT.TRIGGERS
            WHERE TRIGSCHEMA = ?
            """;

    private static final String SQL_ROUTINES = """
            SELECT ROUTINENAME, OWNER, CREATE_TIME
            FROM SYSCAT.ROUTINES
            WHERE ROUTINESCHEMA = ?
              AND ROUTINETYPE = ?
            ORDER BY ROUTINENAME, SPECIFICNAME
            """;

    private static final String SQL_ROUTINE_COUNT = """
            SELECT COUNT(DISTINCT ROUTINENAME)
            FROM SYSCAT.ROUTINES
            WHERE ROUTINESCHEMA = ?
              AND ROUTINETYPE = ?
            """;

    private static final String SQL_SYSTEM_TABLES = """
            SELECT TABNAME, COALESCE(REMARKS, '') AS TAB_COMMENT
            FROM SYSCAT.TABLES
            WHERE TABSCHEMA = 'SYSCAT'
            ORDER BY TABNAME
            """;

    private static final String SQL_SYSTEM_TABLES_COUNT = """
            SELECT COUNT(*)
            FROM SYSCAT.TABLES
            WHERE TABSCHEMA = 'SYSCAT'
            """;

    // ==================================================================

    @Override
    public List<User> getUsers(Connection conn) {
        return List.of();
    }

    @Override
    public List<Database> getDatabases(Connection conn) throws SQLException {
        // 兼容旧的“库列表”消费链路（如 SQL 页签下拉框）：SCHEMA 模型下把模式节点
        // 适配为 Database 视图返回；规范入口是 getMetadataDatabases（CatalogNode/Schema）。
        List<Database> databases = new ArrayList<>();
        for (CatalogNode node : getMetadataDatabases(conn)) {
            Database database = new Database(node.getName());
            database.setDbOwner(node.getDbOwner());
            database.setDbCreated(node.getDbCreated());
            database.setDbSpace(node.getDbSpace());
            database.setDbLog(node.getDbLog());
            database.setDbUseGLU(node.getDbUseGLU());
            database.setDbLocale(node.getDbLocale());
            database.setDbSize(node.getDbSize());
            databases.add(database);
        }
        return databases;
    }

    @Override
    public List<CatalogNode> getMetadataDatabases(Connection conn) throws SQLException {
        SqlRunner runner = runner(conn);
        List<CatalogNode> schemas = new ArrayList<>();
        schemas.addAll(runner.query(SQL_SCHEMAS, null, rs -> {
            Schema schema = new Schema(rs.getString("SCHEMANAME").trim());
            schema.setDbOwner(blank(rs.getString("OWNER")));
            schema.setDbCreated(formatTimestamp(rs.getString("CREATE_TIME")));
            schema.setDbLog("");
            schema.setDbSpace("");
            schema.setDbSize("");
            schema.setDbLocale("");
            schema.setDbUseGLU("");
            return schema;
        }));
        try {
            java.util.Map<String, String> sizesBySchema = new java.util.HashMap<>();
            for (Schema row : runner.query(SQL_SCHEMA_SIZES, null, rs -> {
                Schema s = new Schema(rs.getString("TABSCHEMA").trim());
                s.setDbSize(formatBytes(rs.getLong("TOTAL_BYTES")));
                return s;
            })) {
                sizesBySchema.put(row.getName(), row.getDbSize());
            }
            for (CatalogNode node : schemas) {
                if (node instanceof Schema schema) {
                    schema.setDbSize(sizesBySchema.getOrDefault(schema.getName(), formatBytes(0)));
                }
            }
        } catch (SQLException e) {
            log.warn("DB2 schema sizes load failed: {}", e.getMessage());
        }
        return schemas;
    }

    @Override
    public CatalogNode getDatabaseInfo(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        // 两层模型下本方法查询的是模式信息，必须返回 Schema（保持树节点身份）。
        Schema info = runner.queryOne(SQL_SCHEMA_INFO, List.of(schemaName(databaseName)), rs -> {
            Schema schema = new Schema(rs.getString("SCHEMANAME").trim());
            schema.setDbOwner(blank(rs.getString("OWNER")));
            schema.setDbCreated(formatTimestamp(rs.getString("CREATE_TIME")));
            schema.setDbLog("");
            schema.setDbSpace("");
            schema.setDbSize("");
            schema.setDbLocale("");
            schema.setDbUseGLU("");
            return schema;
        });
        if (info != null) {
            String size = getUserTablesSize(conn, info.getName());
            info.setDbSize(size != null ? size : formatBytes(0));
            return info;
        }
        Schema fallback = new Schema(databaseName == null ? "" : databaseName.trim());
        fallback.setDbSize("");
        return fallback;
    }

    @Override
    public int getUserTablesCount(Connection conn) throws SQLException {
        return getUserTablesCount(conn, null);
    }

    @Override
    public int getUserTablesCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        Integer count = runner.queryOne(SQL_TABLES_COUNT,
                List.of(browsedSchema(conn, databaseName)), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public String getUserTablesSize(Connection conn, String databaseName) {
        try {
            SqlRunner runner = runner(conn);
            long bytes = runner.queryOne(SQL_TABLES_SIZE, List.of(schemaName(databaseName)), rs -> rs.getLong(1));
            return bytes <= 0 ? null : formatBytes(bytes);
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    @Override
    public int getSystemTablesCount(Connection conn) throws SQLException {
        SqlRunner runner = runner(conn);
        Integer count = runner.queryOne(SQL_SYSTEM_TABLES_COUNT, null, rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public String getSystemTablesSize(Connection conn, String databaseName) {
        return null;
    }

    @Override
    public List<SysTable> getSystemTables(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.query(SQL_SYSTEM_TABLES, null, rs -> {
            SysTable table = new SysTable(rs.getString("TABNAME").trim());
            table.setTableCatalog("SYSCAT");
            table.setTableOwner("SYSCAT");
            table.setTableComm(blank(rs.getString("TAB_COMMENT")));
            return table;
        });
    }

    @Override
    public List<Table> getUserTables(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.query(SQL_TABLES, List.of(schemaName(databaseName)), rs -> {
            Table table = mapTable(rs);
            return table;
        });
    }

    @Override
    public Table getTable(Connection conn, String databaseName, String tableName) throws SQLException {
        SqlRunner runner = runner(conn);
        Table table = runner.queryOne(SQL_TABLE_DETAIL,
                List.of(schemaName(databaseName), objectName(tableName)), rs -> mapTable(rs));
        return table != null ? table : new Table(objectName(tableName));
    }

    private static Table mapTable(java.sql.ResultSet rs) throws SQLException {
        Table table = new Table(rs.getString("TABNAME").trim());
        // DB2 的表限定名用 TABSCHEMA（模式），不是 OWNER（创建者）
        table.setTableCatalog(rs.getString("TABSCHEMA") == null ? "" : rs.getString("TABSCHEMA").trim());
        table.setTableOwner(table.getTableCatalog());
        table.setTableComm(blank(rs.getString("TAB_COMMENT")));
        // CARD 为优化器统计行数；无统计（-1）时 SQL 已转为 0 展示
        table.setNrows(rs.getInt("NUM_ROWS"));
        long totalBytes = rs.getLong("TOTAL_BYTES");
        if (!rs.wasNull() && totalBytes > 0) {
            table.setTotalsize(formatBytes(totalBytes));
        }
        table.setCreateTime(formatTimestamp(rs.getString("CREATE_TIME")));
        return table;
    }

    @Override
    public List<MetadataObjectRef> getForeignKeyReferences(Connection conn, String databaseName)
            throws SQLException {
        String sql = """
                SELECT CONSTNAME, TABNAME
                FROM SYSCAT.TABCONST
                WHERE TABSCHEMA = ?
                  AND TYPE = 'F'
                ORDER BY TABNAME, CONSTNAME
                """;
        return runner(conn).query(sql, List.of(browsedSchema(conn, databaseName)),
                rs -> new MetadataObjectRef(
                        rs.getString("CONSTNAME").trim(),
                        rs.getString("TABNAME").trim()));
    }

    private static final String SQL_FOREIGN_KEYS_BY_TABLE = """
            SELECT CONSTNAME, TABSCHEMA, TABNAME, REFTABNAME, FK_COLNAMES, PK_COLNAMES,
                   COLCOUNT, DELETERULE, UPDATERULE
            FROM SYSCAT.REFERENCES
            WHERE TABSCHEMA = ? AND TABNAME = ?
            ORDER BY CONSTNAME
            """;

    private static final String SQL_FOREIGN_KEYS_BY_SCHEMA = """
            SELECT CONSTNAME, TABSCHEMA, TABNAME, REFTABNAME, FK_COLNAMES, PK_COLNAMES,
                   COLCOUNT, DELETERULE, UPDATERULE
            FROM SYSCAT.REFERENCES
            WHERE TABSCHEMA = ?
            ORDER BY TABNAME, CONSTNAME
            """;

    @Override
    public List<ForeignKey> getTableForeignKeys(Connection conn, String tableName) throws SQLException {
        String[] parts = splitQualified(tableName, currentSchema(conn));
        return readCatalogForeignKeys(conn, SQL_FOREIGN_KEYS_BY_TABLE, List.of(parts[0], parts[1]));
    }

    @Override
    public List<ForeignKey> getForeignKeys(Connection conn, String databaseName) throws SQLException {
        return readCatalogForeignKeys(conn, SQL_FOREIGN_KEYS_BY_SCHEMA,
                List.of(browsedSchema(conn, databaseName)));
    }

    private List<ForeignKey> readCatalogForeignKeys(Connection conn, String sql, List<Object> params)
            throws SQLException {
        return runner(conn).query(sql, params, rs -> {
            int count = rs.getInt("COLCOUNT");
            List<String> fkCols = splitDb2FixedColumnList(rs.getString("FK_COLNAMES"), count);
            List<String> pkCols = splitDb2FixedColumnList(rs.getString("PK_COLNAMES"), count);
            ForeignKey fk = new ForeignKey(rs.getString("CONSTNAME").trim());
            fk.setTableName(rs.getString("TABNAME").trim());
            fk.setRefTableName(rs.getString("REFTABNAME").trim());
            fk.setColumns(String.join(", ", fkCols));
            fk.setRefColumns(String.join(", ", pkCols));
            fk.setDeleteRule(db2RuleName(rs.getString("DELETERULE")));
            fk.setUpdateRule(db2RuleName(rs.getString("UPDATERULE")));
            return fk;
        });
    }

    private static List<String> splitDb2FixedColumnList(String text, int count) {
        if (text == null || text.isBlank() || count <= 0) return List.of();
        String raw = text;
        int width = raw.length() / count;
        List<String> parts = new ArrayList<>();
        if (width <= 0) {
            parts.add(raw.trim());
            return parts;
        }
        for (int i = 0; i < count; i++) {
            int from = i * width;
            int to = Math.min(raw.length(), (i + 1) * width);
            if (from >= to) break;
            String part = raw.substring(from, to).trim();
            if (!part.isEmpty()) parts.add(part);
        }
        return parts;
    }

    private static String db2RuleName(String code) {
        if (code == null) return null;
        return switch (code.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "C" -> "CASCADE";
            case "N" -> "SET NULL";
            case "R" -> "RESTRICT";
            case "D" -> "SET DEFAULT";
            default -> null;
        };
    }

    @Override
    public String getTableComment(Connection conn, String tableName) throws SQLException {
        SqlRunner runner = runner(conn);
        String[] parts = splitQualified(tableName, currentSchema(conn));
        String comment = runner.queryOne(SQL_TABLE_COMMENT, List.of(parts[0], parts[1]), rs -> rs.getString(1));
        return comment == null ? "" : comment;
    }

    @Override
    public ArrayList<ColumnsInfo> getColumns(Connection conn, String tableName) throws SQLException {
        SqlRunner runner = runner(conn);
        String[] parts = splitQualified(tableName, currentSchema(conn));
        List<String> pkColumns = runner.query(SQL_PK_COLUMNS, List.of(parts[0], parts[1]),
                rs -> rs.getString("COLNAME").trim());
        List<ColumnsInfo> columns = runner.query(SQL_COLUMNS, List.of(parts[0], parts[1]), rs -> {
            ColumnsInfo column = new ColumnsInfo();
            String name = rs.getString("COLNAME").trim();
            column.setColName(name);
            column.setColNo(rs.getInt("COLNO") + 1);
            String typeName = rs.getString("TYPENAME").trim();
            column.setColType(typeName);
            int length = rs.getInt("LENGTH");
            int scale = rs.getInt("SCALE");
            column.setTypeP(isTextualType(typeName) || "DECIMAL".equals(typeName) || "NUMERIC".equals(typeName)
                    ? length : 0);
            column.setTypeS(scale);
            column.setColLength(length);
            column.setIsNullable("Y".equalsIgnoreCase(rs.getString("NULLS")));
            column.setColDef(rs.getString("DEFAULT"));
            column.setColComm(blank(rs.getString("REMARKS")));
            column.setIsAutoincrement("Y".equalsIgnoreCase(rs.getString("IDENTITY")));
            String generated = rs.getString("GENERATED");
            if (generated != null && "A".equalsIgnoreCase(generated.trim())
                    && !"Y".equalsIgnoreCase(rs.getString("IDENTITY"))) {
                column.setGeneratedColumn(true);
                column.setGenerationExpression(extractGeneratedExpression(rs.getString("TEXT")));
            }
            column.setIsPK(pkColumns.contains(name));
            return column;
        });
        return new ArrayList<>(columns);
    }

    /** SYSCAT.COLUMNS.TEXT 对生成列存的是 "AS (expr)"，抽取内部表达式供跨库生成列重建。 */
    private static String extractGeneratedExpression(String text) {
        if (text == null || text.isBlank()) return "";
        String expr = text.trim();
        if (expr.regionMatches(true, 0, "AS", 0, 2)) {
            expr = expr.substring(2).trim();
        }
        if (expr.startsWith("(") && expr.endsWith(")") && expr.length() >= 2) {
            expr = expr.substring(1, expr.length() - 1).trim();
        }
        return expr;
    }

    @Override
    public List<String> getPrimaryKeyColumns(Connection conn, String tableName) throws SQLException {
        SqlRunner runner = runner(conn);
        String[] parts = splitQualified(tableName, currentSchema(conn));
        return runner.query(SQL_PK_COLUMNS, List.of(parts[0], parts[1]), rs -> rs.getString("COLNAME").trim());
    }

    @Override
    public List<TableConstraint> getTableConstraints(Connection conn, String tableName)
            throws SQLException {
        SqlRunner runner = runner(conn);
        String[] parts = splitQualified(tableName, currentSchema(conn));
        Map<String, List<String>> uniqueColumns = new LinkedHashMap<>();
        runner.query(SQL_UNIQUE_CONSTRAINTS, List.of(parts[0], parts[1]), rs -> {
            String name = rs.getString("CONSTNAME");
            String column = rs.getString("COLNAME");
            if (name != null && column != null && !column.isBlank()) {
                uniqueColumns.computeIfAbsent(name.trim(), ignored -> new ArrayList<>())
                        .add(column.trim());
            }
            return null;
        });
        List<TableConstraint> result = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : uniqueColumns.entrySet()) {
            result.add(new TableConstraint(entry.getKey(), entry.getValue(),
                    "UNIQUE (" + String.join(", ", entry.getValue()) + ")"));
        }
        runner.query(SQL_CHECK_CONSTRAINTS, List.of(parts[0], parts[1]), rs -> {
            String name = rs.getString("CONSTNAME");
            String definition = rs.getString("TEXT");
            if (name != null && definition != null && !definition.isBlank()) {
                String expression = definition.trim();
                result.add(new TableConstraint(name.trim(), List.of(),
                        expression.startsWith("(") ? "CHECK " + expression
                                : "CHECK (" + expression + ")"));
            }
            return null;
        });
        return result;
    }

    @Override
    public List<Index> getIndexes(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.query(SQL_INDEXES, List.of(schemaName(databaseName)), rs -> {
            Index index = new Index(rs.getString("INDNAME").trim());
            index.setDatabase(schemaName(databaseName));
            index.setTabname(rs.getString("TABNAME").trim());
            index.setIdxtype("P".equals(rs.getString("UNIQUERULE")) ? "PRIMARY"
                    : "U".equals(rs.getString("UNIQUERULE")) ? "UNIQUE" : "NONUNIQUE");
            index.setCols(loadIndexColumns(conn, schemaName(databaseName), rs.getString("INDNAME").trim()));
            return index;
        });
    }

    @Override
    public List<MetadataObjectRef> getObjectReferences(Connection conn, String databaseName,
                                                        MetadataObjectKind kind) throws SQLException {
        if (kind != MetadataObjectKind.INDEX) {
            SqlRunner runner = runner(conn);
            String schema = browsedSchema(conn, databaseName);
            return switch (kind) {
                case SYSTEM_TABLE -> runner.query("""
                        SELECT TABNAME
                        FROM SYSCAT.TABLES
                        WHERE TABSCHEMA = 'SYSCAT'
                        ORDER BY TABNAME
                        """, null, rs -> new MetadataObjectRef(rs.getString(1).trim()));
                case TABLE -> runner.query("""
                        SELECT TABNAME
                        FROM SYSCAT.TABLES
                        WHERE TABSCHEMA = ?
                          AND TYPE IN ('T', 'S', 'N', 'H', 'U')
                        ORDER BY TABNAME
                        """, List.of(schema),
                        rs -> new MetadataObjectRef(rs.getString(1).trim()));
                case VIEW -> runner.query("""
                        SELECT TABNAME
                        FROM SYSCAT.TABLES
                        WHERE TABSCHEMA = ?
                          AND TYPE = 'V'
                        ORDER BY TABNAME
                        """, List.of(schema),
                        rs -> new MetadataObjectRef(rs.getString(1).trim()));
                case SEQUENCE -> runner.query("""
                        SELECT SEQNAME
                        FROM SYSCAT.SEQUENCES
                        WHERE SEQSCHEMA = ?
                          AND SEQTYPE = 'S'
                        ORDER BY SEQNAME
                        """, List.of(schema),
                        rs -> new MetadataObjectRef(rs.getString("SEQNAME").trim()));
                case SYNONYM -> runner.query("""
                        SELECT TABNAME
                        FROM SYSCAT.TABLES
                        WHERE TABSCHEMA = ?
                          AND TYPE = 'A'
                        ORDER BY TABNAME
                        """, List.of(schema),
                        rs -> new MetadataObjectRef(rs.getString(1).trim()));
                case TRIGGER -> runner.query("""
                        SELECT TRIGNAME, TABNAME
                        FROM SYSCAT.TRIGGERS
                        WHERE TRIGSCHEMA = ?
                        ORDER BY TRIGNAME
                        """, List.of(schema),
                        rs -> new MetadataObjectRef(
                                rs.getString("TRIGNAME").trim(),
                                rs.getString("TABNAME") == null
                                        ? "" : rs.getString("TABNAME").trim()));
                case FUNCTION -> routineReferences(runner, schema, "F");
                case PROCEDURE -> routineReferences(runner, schema, "P");
                case FOREIGN_KEY -> getForeignKeyReferences(conn, databaseName);
                case PACKAGE, TYPE, QUEUE, JOB, RECYCLE_BIN -> List.of();
                default -> MetadataRepository.super.getObjectReferences(
                        conn, databaseName, kind);
            };
        }
        // 原 getIndexes 会为每个索引再查一次列顺序；列表只需要索引名和宿主表。
        return runner(conn).query(SQL_INDEXES, List.of(browsedSchema(conn, databaseName)),
                rs -> new MetadataObjectRef(
                        rs.getString("INDNAME").trim(),
                        rs.getString("TABNAME").trim()));
    }

    private List<MetadataObjectRef> routineReferences(SqlRunner runner, String schema,
                                                       String routineType) throws SQLException {
        return runner.query("""
                SELECT DISTINCT ROUTINENAME
                FROM SYSCAT.ROUTINES
                WHERE ROUTINESCHEMA = ?
                  AND ROUTINETYPE = ?
                ORDER BY ROUTINENAME
                """, List.of(schema, routineType),
                rs -> new MetadataObjectRef(rs.getString(1).trim()));
    }

    @Override
    public int getIndexCount(Connection conn) throws SQLException {
        return getIndexCount(conn, null);
    }

    @Override
    public int getIndexCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        Integer count = runner.queryOne(SQL_INDEX_COUNT,
                List.of(browsedSchema(conn, databaseName)), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public String getIndexSize(Connection conn) {
        return null;
    }

    @Override
    public Index getIndex(Connection conn, String databaseName, String indexName) throws SQLException {
        SqlRunner runner = runner(conn);
        Index index = runner.queryOne(SQL_INDEX_DETAIL,
                List.of(schemaName(databaseName), objectName(indexName)), rs -> {
                    Index idx = new Index(rs.getString("INDNAME").trim());
                    String tab = rs.getString("TABNAME").trim();
                    idx.setDatabase(schemaName(databaseName));
                    idx.setTabname(tab);
                    idx.setTableName(tab);
                    idx.setIdxtype("P".equals(rs.getString("UNIQUERULE")) ? "PRIMARY"
                            : "U".equals(rs.getString("UNIQUERULE")) ? "UNIQUE" : "NONUNIQUE");
                    idx.setUnique(!"P".equals(rs.getString("UNIQUERULE"))
                            && !"NONUNIQUE".equals(idx.getIdxtype()));
                    return idx;
                });
        if (index != null && (index.getCols() == null || index.getCols().isBlank())) {
            index.setCols(loadIndexColumns(conn, schemaName(databaseName), index.getName()));
        }
        return index != null ? index : new Index(objectName(indexName));
    }

    private String loadIndexColumns(Connection conn, String indSchema, String indName) {
        try {
            SqlRunner runner = runner(conn);
            List<String> cols = runner.query(SQL_INDEX_COLUMNS_OF, List.of(indSchema, indName), rs -> {
                String name = rs.getString("COLNAME").trim();
                return "D".equals(rs.getString("COLORDER")) ? name + " DESC" : name;
            });
            return String.join(", ", cols);
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return "";
        }
    }

    @Override
    public List<String> getIndexColumnsForTable(Connection conn, String tableName) throws SQLException {
        SqlRunner runner = runner(conn);
        String[] parts = splitQualified(tableName, currentSchema(conn));
        return runner.query(SQL_INDEX_COLUMNS, List.of(parts[0], parts[1]), rs -> rs.getString("COLNAME").trim());
    }

    @Override
    public int getSequenceCount(Connection conn) throws SQLException {
        return getSequenceCount(conn, null);
    }

    @Override
    public int getSequenceCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        Integer count = runner.queryOne(SQL_SEQUENCE_COUNT,
                List.of(browsedSchema(conn, databaseName)), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<Sequence> getSequences(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.query(SQL_SEQUENCES, List.of(schemaName(databaseName)), rs -> {
            Sequence sequence = new Sequence(rs.getString("SEQNAME").trim());
            sequence.setDatabase(schemaName(databaseName));
            sequence.setMinValue(toBigInteger(rs.getString("MINVALUE"), BigInteger.ONE));
            sequence.setMaxValue(toBigInteger(rs.getString("MAXVALUE"), new BigInteger("9223372036854775807")));
            sequence.setIncValue(toBigInteger(rs.getString("INCREMENT"), BigInteger.ONE));
            sequence.setCache(rs.getLong("CACHE"));
            sequence.setNextVal(toBigInteger(rs.getString("NEXTCACHEFIRSTVALUE"), BigInteger.ONE));
            return sequence;
        });
    }

    @Override
    public int getSynonymCount(Connection conn) throws SQLException {
        return getSynonymCount(conn, null);
    }

    @Override
    public int getSynonymCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        Integer count = runner.queryOne(SQL_SYNONYM_COUNT,
                List.of(browsedSchema(conn, databaseName)), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<Synonym> getSynonyms(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.query(SQL_SYNONYMS, List.of(schemaName(databaseName)), rs -> {
            Synonym synonym = new Synonym(rs.getString("SYNNAME").trim());
            synonym.setDatabase(schemaName(databaseName));
            String baseSchema = blank(rs.getString("BASETABSCHEMA"));
            String baseName = blank(rs.getString("BASETABNAME"));
            synonym.setSynonymType(baseSchema.isEmpty() ? baseName : baseSchema + "." + baseName);
            synonym.setCreated(formatTimestamp(rs.getString("CREATE_TIME")));
            return synonym;
        });
    }

    @Override
    public int getTriggerCount(Connection conn) throws SQLException {
        return getTriggerCount(conn, null);
    }

    @Override
    public int getTriggerCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        Integer count = runner.queryOne(SQL_TRIGGER_COUNT,
                List.of(browsedSchema(conn, databaseName)), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<Trigger> getTriggers(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.query(SQL_TRIGGERS, List.of(schemaName(databaseName)), rs -> mapTrigger(rs, databaseName));
    }

    @Override
    public Trigger getTrigger(Connection conn, String databaseName, String triggerName) throws SQLException {
        SqlRunner runner = runner(conn);
        Trigger trigger = runner.queryOne(SQL_TRIGGER_DETAIL,
                List.of(schemaName(databaseName), objectName(triggerName)), rs -> mapTrigger(rs, databaseName));
        return trigger != null ? trigger : new Trigger(objectName(triggerName));
    }

    private static Trigger mapTrigger(java.sql.ResultSet rs, String databaseName) throws SQLException {
        Trigger trigger = new Trigger(rs.getString("TRIGNAME").trim());
        trigger.setDatabase(schemaName(databaseName));
        trigger.setTableName(rs.getString("TABNAME") == null ? "" : rs.getString("TABNAME").trim());
        trigger.setTriggerType(triggerTypeText(rs.getString("TRIGTIME"), rs.getString("TRIGEVENT")));
        return trigger;
    }

    private static String triggerTypeText(String trigTime, String trigEvent) {
        String time = switch (trigTime == null ? "" : trigTime.trim()) {
            case "B" -> "BEFORE";
            case "A" -> "AFTER";
            case "I" -> "INSTEAD OF";
            default -> "";
        };
        String event = switch (trigEvent == null ? "" : trigEvent.trim()) {
            case "I" -> "INSERT";
            case "U" -> "UPDATE";
            case "D" -> "DELETE";
            default -> "";
        };
        return (time + " " + event).trim();
    }

    @Override
    public int getViewCount(Connection conn) throws SQLException {
        return getViewCount(conn, null);
    }

    @Override
    public int getViewCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        Integer count = runner.queryOne(SQL_VIEW_COUNT,
                List.of(browsedSchema(conn, databaseName)), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<View> getViews(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.query(SQL_VIEWS, List.of(schemaName(databaseName)), rs -> {
            View view = new View(rs.getString("VIEWNAME").trim());
            String schema = blank(rs.getString("TABSCHEMA"));
            if (schema.isEmpty()) {
                schema = schemaName(databaseName);
            }
            view.setDbname(schema);
            // DB2 catalog views can have SYSIBM as OWNER; the UI owner field
            // represents the view's schema, matching DB2 table metadata.
            view.setOwner(schema);
            view.setCreateTime(formatTimestamp(rs.getString("CREATE_TIME")));
            return view;
        });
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
        SqlRunner runner = runner(conn);
        Integer count = runner.queryOne(SQL_ROUTINE_COUNT,
                List.of(browsedSchema(conn, databaseName), "F"), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<Function> getFunctions(Connection conn, String databaseName, boolean filterType) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.query(SQL_ROUTINES, List.of(schemaName(databaseName), "F"), rs -> {
            Function function = new Function(rs.getString("ROUTINENAME").trim());
            function.setDatabase(schemaName(databaseName));
            function.setOwner(blank(rs.getString("OWNER")));
            return function;
        });
    }

    @Override
    public int getProcedureCount(Connection conn, boolean filterType) throws SQLException {
        return getProcedureCount(conn, filterType, null);
    }

    @Override
    public int getProcedureCount(Connection conn, boolean filterType, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        Integer count = runner.queryOne(SQL_ROUTINE_COUNT,
                List.of(browsedSchema(conn, databaseName), "P"), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<Procedure> getProcedures(Connection conn, String databaseName, boolean filterType) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.query(SQL_ROUTINES, List.of(schemaName(databaseName), "P"), rs -> {
            Procedure procedure = new Procedure(rs.getString("ROUTINENAME").trim());
            procedure.setDatabase(schemaName(databaseName));
            procedure.setOwner(blank(rs.getString("OWNER")));
            return procedure;
        });
    }

    @Override
    public int getPackageCount(Connection conn) {
        return 0;
    }

    @Override
    public List<DBPackage> getPackages(Connection conn, String databaseName) {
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
        String schema = databaseName.trim().replace("\"", "\"\"");
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("SET CURRENT SCHEMA \"" + schema + "\"");
        }
    }

    // ==================================================================
    // Helpers
    // ==================================================================

    private String browsedSchema(Connection conn, String databaseName) throws SQLException {
        return databaseName != null && !databaseName.isBlank()
                ? databaseName.trim() : currentSchema(conn);
    }

    String currentSchema(Connection conn) throws SQLException {
        SqlRunner runner = runner(conn);
        String schema = runner.queryOne("SELECT CURRENT SCHEMA FROM SYSIBM.SYSDUMMY1", null,
                rs -> rs.getString(1));
        if (schema != null && !schema.isBlank()) {
            return schema.trim();
        }
        try {
            schema = conn.getSchema();
            if (schema != null && !schema.isBlank()) {
                return schema.trim();
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        return "";
    }

    private static String schemaName(String databaseName) {
        return databaseName == null ? "" : databaseName.trim();
    }

    private static String objectName(String name) {
        if (name == null) {
            return "";
        }
        String trimmed = name.trim();
        int dot = trimmed.lastIndexOf('.');
        return dot >= 0 ? trimmed.substring(dot + 1).replace("\"", "") : trimmed.replace("\"", "");
    }

    /** Splits "schema.table" into [schema, table]; unqualified names use the given default schema. */
    private static String[] splitQualified(String name, String defaultSchema) {
        String trimmed = name == null ? "" : name.trim();
        int dot = trimmed.lastIndexOf('.');
        if (dot > 0) {
            return new String[]{trimmed.substring(0, dot).replace("\"", ""), trimmed.substring(dot + 1).replace("\"", "")};
        }
        return new String[]{defaultSchema == null ? "" : defaultSchema.trim(), trimmed.replace("\"", "")};
    }

    private static boolean isTextualType(String typeName) {
        return typeName != null && (typeName.contains("CHAR") || typeName.contains("CLOB")
                || typeName.contains("BINARY") || typeName.contains("GRAPHIC"));
    }

    private static BigInteger toBigInteger(String value, BigInteger fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return new BigInteger(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String formatTimestamp(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        int dot = trimmed.indexOf('.');
        return dot > 0 ? trimmed.substring(0, dot) : trimmed;
    }

    private static String formatBytes(long bytes) {
        if (bytes <= 0) {
            return "0 MB";
        }
        double mb = bytes / 1024d / 1024d;
        if (mb < 1024) {
            return String.format(java.util.Locale.ROOT, "%.2f MB", mb);
        }
        return String.format(java.util.Locale.ROOT, "%.2f GB", mb / 1024d);
    }

    private static String blank(String value) {
        return value == null ? "" : value.trim();
    }

    private static SqlRunner runner(Connection conn) {
        return new SqlRunner(conn, QUERY_TIMEOUT_SECONDS);
    }
}
