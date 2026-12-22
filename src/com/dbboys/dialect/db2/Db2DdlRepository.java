package com.dbboys.dialect.db2;

import com.dbboys.core.DdlRepository;
import com.dbboys.infra.db.SqlRunner;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * Db2 DDL export built from SYSCAT catalog views.
 * Views/routines/triggers carry their original text in the catalog;
 * tables/indexes/sequences are reconstructed from column and constraint metadata.
 */
public final class Db2DdlRepository implements DdlRepository {
    private static final Logger log = LogManager.getLogger(Db2DdlRepository.class);

    private static final int QUERY_TIMEOUT_SECONDS = 300;

    private static final String SQL_VIEW_TEXT = """
            SELECT TEXT
            FROM SYSCAT.VIEWS
            WHERE VIEWSCHEMA = ?
              AND VIEWNAME = ?
            """;

    private static final String SQL_ROUTINE_TEXT = """
            SELECT TEXT
            FROM SYSCAT.ROUTINES
            WHERE ROUTINESCHEMA = ?
              AND ROUTINENAME = ?
              AND ROUTINETYPE = ?
            ORDER BY SPECIFICNAME
            FETCH FIRST 1 ROW ONLY
            """;

    private static final String SQL_TRIGGER_TEXT = """
            SELECT TEXT
            FROM SYSCAT.TRIGGERS
            WHERE TRIGSCHEMA = ?
              AND TRIGNAME = ?
            """;

    private static final String SQL_SYNONYM_BASE = """
            SELECT BASE_TABSCHEMA AS BASETABSCHEMA, BASE_TABNAME AS BASETABNAME
            FROM SYSCAT.TABLES
            WHERE TABSCHEMA = ?
              AND TABNAME = ?
              AND TYPE = 'A'
            """;

    private static final String SQL_SEQUENCE_DETAIL = """
            SELECT MINVALUE, MAXVALUE, INCREMENT, START, CACHE, CYCLE, "ORDER"
            FROM SYSCAT.SEQUENCES
            WHERE SEQSCHEMA = ?
              AND SEQNAME = ?
            """;

    private static final String SQL_COLUMNS = """
            SELECT COLNAME, TYPENAME, LENGTH, SCALE, NULLS, DEFAULT, IDENTITY, HIDDEN
            FROM SYSCAT.COLUMNS
            WHERE TABSCHEMA = ?
              AND TABNAME = ?
            ORDER BY COLNO
            """;

    private static final String SQL_PRIMARY_KEY = """
            SELECT c.CONSTNAME, k.COLNAME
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
            SELECT CONSTNAME, TEXT
            FROM SYSCAT.CHECKS
            WHERE TABSCHEMA = ?
              AND TABNAME = ?
            ORDER BY CONSTNAME
            """;

    private static final String SQL_INDEXES_OF_TABLE = """
            SELECT i.INDSCHEMA, i.INDNAME, i.UNIQUERULE, i.INDEXTYPE
            FROM SYSCAT.INDEXES i
            WHERE i.TABSCHEMA = ?
              AND i.TABNAME = ?
              AND i.SYSTEM_REQUIRED = 'N'
            ORDER BY i.INDNAME
            """;

    private static final String SQL_INDEX_COLUMNS = """
            SELECT COLNAME, COLORDER
            FROM SYSCAT.INDEXCOLUSE
            WHERE INDSCHEMA = ?
              AND INDNAME = ?
            ORDER BY COLSEQ
            """;

    private static final String SQL_INDEX_TABLE = """
            SELECT TABSCHEMA, TABNAME, UNIQUERULE
            FROM SYSCAT.INDEXES
            WHERE INDSCHEMA = ?
              AND INDNAME = ?
            """;

    private static final String SQL_TABLE_NAMES = """
            SELECT TABNAME
            FROM SYSCAT.TABLES
            WHERE TABSCHEMA = ?
              AND TYPE IN ('T', 'S', 'N', 'H', 'U')
            ORDER BY TABNAME
            """;

    private static final String SQL_VIEW_NAMES = """
            SELECT VIEWNAME
            FROM SYSCAT.VIEWS
            WHERE VIEWSCHEMA = ?
            ORDER BY VIEWNAME
            """;

    private static final String SQL_SEQUENCE_NAMES = """
            SELECT SEQNAME
            FROM SYSCAT.SEQUENCES
            WHERE SEQSCHEMA = ?
              AND SEQTYPE = 'S'
            ORDER BY SEQNAME
            """;

    private static final String SQL_ROUTINE_NAMES = """
            SELECT ROUTINENAME
            FROM SYSCAT.ROUTINES
            WHERE ROUTINESCHEMA = ?
              AND ROUTINETYPE = ?
            ORDER BY ROUTINENAME, SPECIFICNAME
            """;

    private static final String SQL_TRIGGER_NAMES = """
            SELECT TRIGNAME
            FROM SYSCAT.TRIGGERS
            WHERE TRIGSCHEMA = ?
            ORDER BY TRIGNAME
            """;

    private static final String SQL_TABLE_TRIGGERS = """
            SELECT TRIGSCHEMA, TRIGNAME
            FROM SYSCAT.TRIGGERS
            WHERE TABSCHEMA = ? AND TABNAME = ?
            ORDER BY TRIGSCHEMA, TRIGNAME
            """;

    private static final String SQL_TABLE_COMMENT = """
            SELECT COALESCE(REMARKS, '')
            FROM SYSCAT.TABLES
            WHERE TABSCHEMA = ? AND TABNAME = ?
            """;

    private static final String SQL_COLUMN_COMMENTS = """
            SELECT COLNAME, COALESCE(REMARKS, '') AS REMARKS
            FROM SYSCAT.COLUMNS
            WHERE TABSCHEMA = ? AND TABNAME = ?
              AND REMARKS IS NOT NULL AND REMARKS <> ''
            ORDER BY COLNO
            """;

    // ==================================================================

    @Override
    public String printTable(Connection conn, String objectName) throws Exception {
        String[] parts = splitQualified(objectName, currentSchema(conn));
        String schema = parts[0];
        String table = parts[1];

        StringBuilder ddl = new StringBuilder();
        ddl.append("CREATE TABLE ").append(qualified(schema, table)).append(" (\n");

        SqlRunner runner = runner(conn);
        List<String> columnDefs = runner.query(SQL_COLUMNS, List.of(schema, table), rs -> {
            StringBuilder col = new StringBuilder("  ");
            col.append(quote(rs.getString("COLNAME").trim())).append(' ');
            String typeName = rs.getString("TYPENAME").trim();
            col.append(formatType(typeName, rs.getInt("LENGTH"), rs.getInt("SCALE")));
            if ("Y".equalsIgnoreCase(rs.getString("IDENTITY"))) {
                col.append(" GENERATED BY DEFAULT AS IDENTITY");
            }
            String defaultValue = rs.getString("DEFAULT");
            if (defaultValue != null && !defaultValue.isBlank()) {
                col.append(" DEFAULT ").append(defaultValue.trim());
            }
            if (!"Y".equalsIgnoreCase(rs.getString("NULLS"))) {
                col.append(" NOT NULL");
            }
            if ("Y".equalsIgnoreCase(rs.getString("HIDDEN"))) {
                col.append(" IMPLICITLY HIDDEN");
            }
            return col.toString();
        });
        ddl.append(String.join(",\n", columnDefs));

        List<String[]> pk = runner.query(SQL_PRIMARY_KEY, List.of(schema, table),
                rs -> new String[]{rs.getString("CONSTNAME").trim(), rs.getString("COLNAME").trim()});
        if (!pk.isEmpty()) {
            String constraintName = pk.get(0)[0];
            List<String> cols = new ArrayList<>();
            for (String[] row : pk) {
                cols.add(quote(row[1]));
            }
            ddl.append(",\n  CONSTRAINT ").append(quote(constraintName))
                    .append(" PRIMARY KEY (").append(String.join(", ", cols)).append(")");
        }
        LinkedHashMap<String, List<String>> uniqueColumns = new LinkedHashMap<>();
        runner.query(SQL_UNIQUE_CONSTRAINTS, List.of(schema, table), rs -> {
            uniqueColumns.computeIfAbsent(rs.getString(1), ignored -> new ArrayList<>())
                    .add(rs.getString(2));
            return null;
        });
        for (var entry : uniqueColumns.entrySet()) {
            List<String> cols = entry.getValue().stream().map(Db2DdlRepository::quote).toList();
            ddl.append(",\n  CONSTRAINT ").append(quote(entry.getKey()))
                    .append(" UNIQUE (").append(String.join(", ", cols)).append(")");
        }
        List<String[]> checks = runner.query(SQL_CHECK_CONSTRAINTS, List.of(schema, table),
                rs -> new String[]{rs.getString(1), rs.getString(2)});
        for (String[] check : checks) {
            String definition = check[1] == null ? "" : check[1].trim();
            if (!definition.regionMatches(true, 0, "CHECK", 0, 5)) {
                definition = "CHECK (" + definition + ")";
            }
            ddl.append(",\n  CONSTRAINT ").append(quote(check[0]))
                    .append(' ').append(definition);
        }
        ddl.append("\n);");
        appendComments(runner, ddl, schema, table);
        return ddl.toString();
    }

    /** 表注释与列注释，以 COMMENT ON 语句追加。 */
    private static void appendComments(SqlRunner runner, StringBuilder ddl,
                                       String schema, String table) throws SQLException {
        String tableComment = runner.queryOne(SQL_TABLE_COMMENT, List.of(schema, table), rs -> rs.getString(1));
        List<String[]> columnComments = runner.query(SQL_COLUMN_COMMENTS, List.of(schema, table),
                rs -> new String[]{rs.getString("COLNAME").trim(), rs.getString("REMARKS")});
        boolean hasTableComment = tableComment != null && !tableComment.isBlank();
        if (!hasTableComment && columnComments.isEmpty()) {
            return;
        }
        ddl.append("\n\n");
        if (hasTableComment) {
            ddl.append("COMMENT ON TABLE ").append(qualified(schema, table))
                    .append(" IS '").append(tableComment.replace("'", "''")).append("';\n");
        }
        for (String[] row : columnComments) {
            ddl.append("COMMENT ON COLUMN ").append(qualified(schema, table)).append('.')
                    .append(quote(row[0])).append(" IS '")
                    .append(row[1].replace("'", "''")).append("';\n");
        }
    }

    @Override
    public String printTableWithDependencies(Connection conn, String objectName) throws Exception {
        StringBuilder ddl = new StringBuilder(printTable(conn, objectName));
        String[] parts = splitQualified(objectName, currentSchema(conn));
        SqlRunner runner = runner(conn);
        List<String[]> indexes = queryTableIndexes(runner, parts[0], parts[1]);
        for (String[] index : indexes) {
            if ("P".equals(index[2])) {
                continue; // primary key index already covered by the constraint clause
            }
            ddl.append("\n\n").append(buildIndexDdl(conn, index[0], index[1], parts[0], parts[1], "U".equals(index[2])));
        }
        appendForeignKeys(conn, ddl, parts[0], parts[1]);
        return ddl.toString();
    }

    /** 单表导出 SQL 脚本：前段为建表主体，后段按 索引 → 外键 → 触发器 排列，与库级共用构建函数和 objectSink 规则。 */
    @Override
    public TableDdlParts printTableDdlParts(Connection conn, String objectName) throws Exception {
        String[] parts = splitQualified(objectName, currentSchema(conn));
        String schema = parts[0];
        String table = parts[1];
        SqlRunner runner = runner(conn);

        StringBuilder preBuilder = new StringBuilder();
        com.dbboys.core.DdlSink preSink = objectSink(com.dbboys.core.DdlSink.of(preBuilder));
        preSink.append(printTable(conn, qualified(schema, table)));

        StringBuilder postBuilder = new StringBuilder();
        com.dbboys.core.DdlSink postSink = objectSink(com.dbboys.core.DdlSink.of(postBuilder));
        StringBuilder indexDdl = new StringBuilder();
        for (String[] index : queryTableIndexes(runner, schema, table)) {
            if ("P".equals(index[2])) {
                continue;
            }
            indexDdl.append("\n\n").append(buildIndexDdl(
                    conn, index[0], index[1], schema, table, "U".equals(index[2])));
        }
        if (indexDdl.length() > 0) {
            postSink.append(indexDdl.toString());
        }

        StringBuilder fkDdl = new StringBuilder();
        appendForeignKeys(conn, fkDdl, schema, table);
        if (fkDdl.length() > 0) {
            postSink.append(fkDdl.toString());
        }

        List<String[]> triggers = runner.query(SQL_TABLE_TRIGGERS, List.of(schema, table),
                rs -> new String[]{rs.getString(1).trim(), rs.getString(2).trim()});
        for (String[] trigger : triggers) {
            postSink.append(printTrigger(conn, qualified(trigger[0], trigger[1])));
        }
        return new TableDdlParts(preBuilder.toString(), postBuilder.toString());
    }

    private List<String[]> queryTableIndexes(SqlRunner runner, String schema, String table) throws SQLException {
        return runner.query(SQL_INDEXES_OF_TABLE, List.of(schema, table),
                rs -> new String[]{
                        rs.getString("INDSCHEMA").trim(),
                        rs.getString("INDNAME").trim(),
                        rs.getString("UNIQUERULE").trim()});
    }

    private static void appendForeignKeys(Connection conn, StringBuilder ddl,
                                          String schema, String table) throws SQLException {
        DatabaseMetaData metaData = conn.getMetaData();
        LinkedHashMap<String, ForeignKeyRows> foreignKeys = new LinkedHashMap<>();
        try (ResultSet rs = metaData.getImportedKeys(conn.getCatalog(), schema, table)) {
            while (rs.next()) {
                String name = rs.getString("FK_NAME");
                if (name == null || name.isBlank()) {
                    continue;
                }
                ForeignKeyRows rows = foreignKeys.computeIfAbsent(name, ignored -> new ForeignKeyRows());
                short sequence = rs.getShort("KEY_SEQ");
                rows.columns.putIfAbsent(sequence, rs.getString("FKCOLUMN_NAME"));
                rows.refColumns.putIfAbsent(sequence, rs.getString("PKCOLUMN_NAME"));
                rows.refSchema = rs.getString("PKTABLE_SCHEM");
                rows.refTable = rs.getString("PKTABLE_NAME");
                rows.deleteRule = rs.getShort("DELETE_RULE");
                rows.updateRule = rs.getShort("UPDATE_RULE");
            }
        }
        for (var entry : foreignKeys.entrySet()) {
            ForeignKeyRows fk = entry.getValue();
            if (fk.refTable == null || fk.refTable.isBlank()
                    || fk.columns.isEmpty() || fk.refColumns.isEmpty()) {
                continue;
            }
            String refSchema = fk.refSchema == null || fk.refSchema.isBlank() ? schema : fk.refSchema;
            // 跨模式父表必须保留模式限定；同模式引用与导出整体口径一致，不带模式名
            String refTableName = schema.equalsIgnoreCase(refSchema)
                    ? quote(fk.refTable) : refSchema + "." + quote(fk.refTable);
            ddl.append("\n\nALTER TABLE ").append(qualified(schema, table))
                    .append(" ADD CONSTRAINT ").append(quote(entry.getKey()))
                    .append(" FOREIGN KEY (")
                    .append(String.join(", ", fk.columns.values().stream()
                            .map(Db2DdlRepository::quote).toList()))
                    .append(") REFERENCES ").append(refTableName)
                    .append(" (")
                    .append(String.join(", ", fk.refColumns.values().stream()
                            .map(Db2DdlRepository::quote).toList()))
                    .append(')');
            appendRule(ddl, "DELETE", fk.deleteRule);
            appendRule(ddl, "UPDATE", fk.updateRule);
            ddl.append(';');
        }
    }

    private static void appendRule(StringBuilder ddl, String event, short rule) {
        String action = switch (rule) {
            case DatabaseMetaData.importedKeyCascade -> "CASCADE";
            case DatabaseMetaData.importedKeySetNull -> "SET NULL";
            case DatabaseMetaData.importedKeySetDefault -> "SET DEFAULT";
            case DatabaseMetaData.importedKeyRestrict -> "RESTRICT";
            default -> null;
        };
        if (action != null) {
            ddl.append(" ON ").append(event).append(' ').append(action);
        }
    }

    private static final class ForeignKeyRows {
        private final TreeMap<Short, String> columns = new TreeMap<>();
        private final TreeMap<Short, String> refColumns = new TreeMap<>();
        private String refSchema;
        private String refTable;
        private short deleteRule;
        private short updateRule;
    }

    @Override
    public String printView(Connection conn, String objectName) throws Exception {
        String[] parts = splitQualified(objectName, currentSchema(conn));
        String text = runner(conn).queryOne(SQL_VIEW_TEXT, List.of(parts[0], parts[1]), rs -> rs.getString(1));
        return text == null ? "-- view " + objectName
                : com.dbboys.service.ddl.DdlTextSupport.stripSchemaQualifier(text.strip(), parts[0]);
    }

    @Override
    public String printIndex(Connection conn, String objectName) throws Exception {
        String[] parts = splitQualified(objectName, currentSchema(conn));
        String[] info = runner(conn).queryOne(SQL_INDEX_TABLE, List.of(parts[0], parts[1]),
                rs -> new String[]{rs.getString("TABSCHEMA").trim(), rs.getString("TABNAME").trim(),
                        rs.getString("UNIQUERULE").trim()});
        if (info == null) {
            return "-- index " + objectName;
        }
        return buildIndexDdl(conn, parts[0], parts[1], info[0], info[1], "U".equals(info[2]));
    }

    private String buildIndexDdl(Connection conn, String indSchema, String indName,
                                 String tabSchema, String tabName, boolean unique) throws SQLException {
        List<String> cols = runner(conn).query(SQL_INDEX_COLUMNS, List.of(indSchema, indName), rs -> {
            String name = quote(rs.getString("COLNAME").trim());
            String order = rs.getString("COLORDER");
            if ("D".equals(order)) {
                return name + " DESC";
            }
            if ("R".equals(order)) {
                return name + " RANDOM";
            }
            return name;
        });
        return "CREATE " + (unique ? "UNIQUE " : "") + "INDEX " + qualified(indSchema, indName)
                + " ON " + qualified(tabSchema, tabName) + " (" + String.join(", ", cols) + ");";
    }

    @Override
    public String printSequence(Connection conn, String objectName) throws Exception {
        String[] parts = splitQualified(objectName, currentSchema(conn));
        return runner(conn).queryOne(SQL_SEQUENCE_DETAIL, List.of(parts[0], parts[1]), rs -> {
            StringBuilder ddl = new StringBuilder("CREATE SEQUENCE ").append(qualified(parts[0], parts[1]));
            ddl.append("\n  START WITH ").append(rs.getLong("START"));
            ddl.append("\n  INCREMENT BY ").append(rs.getLong("INCREMENT"));
            ddl.append("\n  MINVALUE ").append(rs.getLong("MINVALUE"));
            ddl.append("\n  MAXVALUE ").append(rs.getLong("MAXVALUE"));
            ddl.append("\n  ").append("Y".equalsIgnoreCase(rs.getString("CYCLE")) ? "CYCLE" : "NO CYCLE");
            ddl.append("\n  CACHE ").append(rs.getLong("CACHE"));
            ddl.append("\n  ").append("Y".equalsIgnoreCase(rs.getString("ORDER")) ? "ORDER" : "NO ORDER");
            return ddl.append(";").toString();
        });
    }

    @Override
    public String printSynonym(Connection conn, String objectName) throws Exception {
        String[] parts = splitQualified(objectName, currentSchema(conn));
        return runner(conn).queryOne(SQL_SYNONYM_BASE, List.of(parts[0], parts[1]), rs -> {
            String baseSchema = rs.getString("BASETABSCHEMA").trim();
            String baseTable = rs.getString("BASETABNAME").trim();
            // 跨模式基表保留模式限定；同模式与导出整体口径一致，不带模式名
            String base = parts[0].equalsIgnoreCase(baseSchema)
                    ? quote(baseTable) : baseSchema + "." + quote(baseTable);
            return "CREATE SYNONYM " + qualified(parts[0], parts[1]) + " FOR " + base + ";";
        });
    }

    @Override
    public String printFunction(Connection conn, String objectName) throws Exception {
        return printRoutine(conn, objectName, "F", "function");
    }

    @Override
    public String printProcedure(Connection conn, String objectName) throws Exception {
        return printRoutine(conn, objectName, "P", "procedure");
    }

    private String printRoutine(Connection conn, String objectName, String routineType, String label) throws Exception {
        String[] parts = splitQualified(objectName, currentSchema(conn));
        String text = runner(conn).queryOne(SQL_ROUTINE_TEXT, List.of(parts[0], parts[1], routineType), rs -> rs.getString(1));
        return text == null ? "-- " + label + " " + objectName
                : com.dbboys.service.ddl.DdlTextSupport.stripSchemaQualifier(text.strip(), parts[0]);
    }

    @Override
    public String printTrigger(Connection conn, String objectName) throws Exception {
        String[] parts = splitQualified(objectName, currentSchema(conn));
        String text = runner(conn).queryOne(SQL_TRIGGER_TEXT, List.of(parts[0], parts[1]), rs -> rs.getString(1));
        return text == null ? "-- trigger " + objectName
                : com.dbboys.service.ddl.DdlTextSupport.stripSchemaQualifier(text.strip(), parts[0]);
    }

    @Override
    public String printPackage(Connection conn, String objectName) {
        return "--";
    }

    @Override
    public String printDatabase(Connection conn, String databaseName) throws Exception {
        DdlRepository.DatabaseDdlParts parts = exportDatabaseDdlParts(conn, databaseName, null);
        if (parts.getPostDataSql().isBlank()) {
            return parts.getPreDataSql();
        }
        return parts.getPreDataSql() + "\n\n" + parts.getPostDataSql();
    }

    @Override
    public DdlRepository.DatabaseDdlParts exportDatabaseDdlParts(
            Connection conn, String databaseName, java.util.function.LongConsumer progressCallback)
            throws Exception {
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        streamDatabaseDdlParts(conn, databaseName,
                com.dbboys.core.DdlSink.of(pre), com.dbboys.core.DdlSink.of(post), progressCallback);
        return new DdlRepository.DatabaseDdlParts(pre.toString(), post.toString());
    }

    /** 流式版：逐对象写 sink，内存峰值降为单对象 DDL；全程复用传入的同一个连接。 */
    @Override
    public void streamDatabaseDdlParts(Connection conn, String databaseName,
                                       com.dbboys.core.DdlSink preSink,
                                       com.dbboys.core.DdlSink postSink,
                                       java.util.function.LongConsumer progressCallback)
            throws Exception {
        String schema = databaseName == null ? "" : databaseName.trim();
        com.dbboys.core.DdlSink pre = objectSink(preSink);
        com.dbboys.core.DdlSink post = objectSink(postSink);
        SqlRunner runner = runner(conn);

        if (!schema.isBlank()) {
            // 导入脚本先创建目标模式，再切换 CURRENT SCHEMA，避免后续未限定对象落到默认模式。
            pre.append("CREATE SCHEMA " + quote(schema));
            pre.append("SET CURRENT SCHEMA " + quote(schema));
        }

        // 第一个 SQL：表 → 视图 → 序列 → 函数 → 存储过程
        // （分节说明直接写原始 sink，避免 objectSink 给注释补分号）
        List<String> tables = runner.query(SQL_TABLE_NAMES, List.of(schema), rs -> rs.getString(1).trim());
        if (!tables.isEmpty()) {
            preSink.append(DdlRepository.sectionStart(DdlRepository.SECTION_TABLE));
            for (String name : tables) {
                pre.append(printTable(conn, qualified(schema, name)));
            }
            preSink.append(DdlRepository.sectionEnd(DdlRepository.SECTION_TABLE));
        }
        List<String> sequences = runner.query(SQL_SEQUENCE_NAMES, List.of(schema), rs -> rs.getString(1).trim());
        if (!sequences.isEmpty()) {
            preSink.append(DdlRepository.sectionStart(DdlRepository.SECTION_SEQUENCE));
            for (String name : sequences) {
                pre.append(printSequence(conn, qualified(schema, name)));
            }
            preSink.append(DdlRepository.sectionEnd(DdlRepository.SECTION_SEQUENCE));
        }
        List<String> functions = runner.query(SQL_ROUTINE_NAMES, List.of(schema, "F"), rs -> rs.getString(1).trim());
        if (!functions.isEmpty()) {
            preSink.append(DdlRepository.sectionStart(DdlRepository.SECTION_FUNCTION));
            for (String name : functions) {
                pre.append(printFunction(conn, qualified(schema, name)));
            }
            preSink.append(DdlRepository.sectionEnd(DdlRepository.SECTION_FUNCTION));
        }
        List<String> procedures = runner.query(SQL_ROUTINE_NAMES, List.of(schema, "P"), rs -> rs.getString(1).trim());
        if (!procedures.isEmpty()) {
            preSink.append(DdlRepository.sectionStart(DdlRepository.SECTION_PROCEDURE));
            for (String name : procedures) {
                pre.append(printProcedure(conn, qualified(schema, name)));
            }
            preSink.append(DdlRepository.sectionEnd(DdlRepository.SECTION_PROCEDURE));
        }
        List<String> views = runner.query(SQL_VIEW_NAMES, List.of(schema), rs -> rs.getString(1).trim());
        if (!views.isEmpty()) {
            preSink.append(DdlRepository.sectionStart(DdlRepository.SECTION_VIEW));
            for (String name : views) {
                pre.append(printView(conn, qualified(schema, name)));
            }
            preSink.append(DdlRepository.sectionEnd(DdlRepository.SECTION_VIEW));
        }

        // 第二个 SQL：索引 → 外键 → 触发器
        StringBuilder indexDdl = new StringBuilder();
        for (String name : tables) {
            List<String[]> indexes = queryTableIndexes(runner, schema, name);
            for (String[] index : indexes) {
                if ("P".equals(index[2])) {
                    continue; // primary key index already covered by the constraint clause
                }
                indexDdl.append("\n\n").append(buildIndexDdl(conn, index[0], index[1], schema, name, "U".equals(index[2])));
            }
        }
        if (!indexDdl.isEmpty()) {
            postSink.append(DdlRepository.sectionStart(DdlRepository.SECTION_INDEX));
            post.append(indexDdl.toString());
            postSink.append(DdlRepository.sectionEnd(DdlRepository.SECTION_INDEX));
        }
        StringBuilder fkDdl = new StringBuilder();
        for (String name : tables) {
            appendForeignKeys(conn, fkDdl, schema, name);
        }
        if (!fkDdl.isEmpty()) {
            postSink.append(DdlRepository.sectionStart(DdlRepository.SECTION_FOREIGN_KEY));
            post.append(fkDdl.toString());
            postSink.append(DdlRepository.sectionEnd(DdlRepository.SECTION_FOREIGN_KEY));
        }
        List<String> triggers = runner.query(SQL_TRIGGER_NAMES, List.of(schema), rs -> rs.getString(1).trim());
        if (!triggers.isEmpty()) {
            postSink.append(DdlRepository.sectionStart(DdlRepository.SECTION_TRIGGER));
            for (String name : triggers) {
                post.append(printTrigger(conn, qualified(schema, name)));
            }
            postSink.append(DdlRepository.sectionEnd(DdlRepository.SECTION_TRIGGER));
        }
    }

    /** 对象级 sink：空行分隔、补分号（与原 appendObject 同口径）。 */
    private static com.dbboys.core.DdlSink objectSink(com.dbboys.core.DdlSink target) {
        boolean[] empty = {true};
        return objectDdl -> {
            if (objectDdl == null || objectDdl.isBlank()) {
                return;
            }
            if (!empty[0]) {
                target.append("\n\n");
            }
            target.append(objectDdl);
            if (!objectDdl.stripTrailing().endsWith(";")) {
                target.append(";");
            }
            empty[0] = false;
        };
    }

    // ==================================================================
    // Helpers
    // ==================================================================

    static String formatType(String typeName, int length, int scale) {
        String type = typeName == null ? "" : typeName.trim();
        return switch (type) {
            case "CHARACTER", "CHAR" -> "CHAR(" + length + ")";
            case "VARCHAR" -> "VARCHAR(" + length + ")";
            case "LONG VARCHAR" -> "LONG VARCHAR";
            case "GRAPHIC" -> "GRAPHIC(" + length + ")";
            case "VARGRAPHIC" -> "VARGRAPHIC(" + length + ")";
            case "DECIMAL", "NUMERIC" -> "DECIMAL(" + length + ", " + scale + ")";
            case "DECFLOAT" -> "DECFLOAT(" + length + ")";
            case "BINARY" -> "BINARY(" + length + ")";
            case "VARBINARY" -> "VARBINARY(" + length + ")";
            default -> type;
        };
    }

    /** 导出 DDL 的对象名不带模式限定；跨模式引用在生成处另行保留。 */
    static String qualified(String schema, String name) {
        return quote(name);
    }

    static String quote(String identifier) {
        String value = identifier == null ? "" : identifier.trim();
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    static String[] splitQualified(String name, String defaultSchema) {
        String trimmed = name == null ? "" : name.trim();
        int dot = trimmed.lastIndexOf('.');
        if (dot > 0) {
            return new String[]{trimmed.substring(0, dot).replace("\"", ""), trimmed.substring(dot + 1).replace("\"", "")};
        }
        return new String[]{defaultSchema == null ? "" : defaultSchema.trim(), trimmed.replace("\"", "")};
    }

    private static String currentSchema(Connection conn) throws SQLException {
        String schema = runner(conn).queryOne("SELECT CURRENT SCHEMA FROM SYSIBM.SYSDUMMY1", null,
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

    private static SqlRunner runner(Connection conn) {
        return new SqlRunner(conn, QUERY_TIMEOUT_SECONDS);
    }
}
