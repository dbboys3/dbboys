package com.dbboys.dialect.common;

import com.dbboys.core.DdlRepository;
import com.dbboys.infra.db.SqlRunner;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.LongConsumer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * Shared DDL export implementation for the PostgreSQL family of dialects.
 * Uses {@code pg_get_*} functions and {@code information_schema} reconstruction for DDL generation.
 * Dialect differences are isolated behind the hook methods below.
 */
public abstract class PostgreSqlFamilyDdlRepository implements DdlRepository {
    private static final Logger log = LogManager.getLogger(PostgreSqlFamilyDdlRepository.class);

    protected static final int QUERY_TIMEOUT = 300;

    private static final String SQL_TABLE_STANDALONE_INDEXES = """
            SELECT i.relname
            FROM pg_catalog.pg_index x
            JOIN pg_catalog.pg_class i ON i.oid = x.indexrelid
            JOIN pg_catalog.pg_class t ON t.oid = x.indrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
            WHERE n.nspname = ?
              AND t.relname = ?
              AND NOT x.indisprimary
              AND NOT EXISTS (
                  SELECT 1 FROM pg_catalog.pg_constraint c
                  WHERE c.conindid = x.indexrelid
                    AND c.contype IN ('p','u'))
            ORDER BY i.relname
            """;

    private static final String SQL_TABLE_CONSTRAINTS = """
            SELECT c.conname, pg_catalog.pg_get_constraintdef(c.oid) AS def
            FROM pg_catalog.pg_constraint c
            JOIN pg_catalog.pg_class t ON t.oid = c.conrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
            WHERE n.nspname = ?
              AND t.relname = ?
              AND c.contype IN ('u','c','f','x')
            ORDER BY c.conname
            """;

    /** 表内约束（不含外键）：整库导出时外键剥离到数据后的独立分节。 */
    private static final String SQL_TABLE_CONSTRAINTS_NO_FK = """
            SELECT c.conname, pg_catalog.pg_get_constraintdef(c.oid) AS def
            FROM pg_catalog.pg_constraint c
            JOIN pg_catalog.pg_class t ON t.oid = c.conrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
            WHERE n.nspname = ?
              AND t.relname = ?
              AND c.contype IN ('u','c','x')
            ORDER BY c.conname
            """;

    /** 表的外键约束：整库导出时在数据后单独成节（索引之后、触发器之前）。 */
    private static final String SQL_TABLE_FK_CONSTRAINTS = """
            SELECT c.conname, pg_catalog.pg_get_constraintdef(c.oid) AS def
            FROM pg_catalog.pg_constraint c
            JOIN pg_catalog.pg_class t ON t.oid = c.conrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
            WHERE n.nspname = ?
              AND t.relname = ?
              AND c.contype = 'f'
            ORDER BY c.conname
            """;

    private static final String SQL_TABLE_TRIGGERS = """
            SELECT t.tgname
            FROM pg_catalog.pg_trigger t
            JOIN pg_catalog.pg_class c ON c.oid = t.tgrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = ?
              AND c.relname = ?
              AND NOT t.tgisinternal
            ORDER BY t.tgname
            """;

    private static final String SQL_SEQUENCE_DDL = """
            SELECT
                sequence_name,
                data_type,
                start_value::text AS start_value,
                minimum_value::text AS min_value,
                maximum_value::text AS max_value,
                increment::text AS increment,
                CASE WHEN cycle_option = 'YES' THEN 'CYCLE' ELSE 'NO CYCLE' END AS cycle_option,
                COALESCE(ps.seqcache::text, '1') AS cache_size
            FROM information_schema.sequences s
            LEFT JOIN pg_catalog.pg_class c ON c.relname = s.sequence_name AND c.relkind = 'S'
            LEFT JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace AND n.nspname = s.sequence_schema
            LEFT JOIN pg_catalog.pg_sequence ps ON ps.seqrelid = c.oid
            WHERE s.sequence_schema = ? AND s.sequence_name = ?
            """;

    // ------------------------------------------------------------------
    // Dialect hooks
    // ------------------------------------------------------------------

    /** Default schema name when the connection does not report one. */
    protected abstract String defaultSchemaName();

    /** Sequence metadata query. openGauss products override this because they lack pg_sequence. */
    protected String sequenceDdlSql() {
        return SQL_SEQUENCE_DDL;
    }

    /** Whether a routine is part of the user-facing metadata list and should be exported. */
    protected boolean includeRoutineInExport(String routineName, String routineType) {
        return true;
    }

    protected boolean includeRoutineInExport(String routineName, String routineType,
                                             List<String> triggerNames) {
        return includeRoutineInExport(routineName, routineType);
    }

    /** PostgreSQL creates non-default schemas explicitly; public already exists. */
    protected String schemaBootstrapSql(String schema) {
        if (schema == null || schema.isBlank() || defaultSchemaName().equalsIgnoreCase(schema)) {
            return "";
        }
        return "CREATE SCHEMA " + quoteIdentifier(schema) + ";\n\n";
    }

    // ------------------------------------------------------------------
    // Export helpers
    // ------------------------------------------------------------------

    @Override
    public long countDatabaseExportItems(Connection conn, String databaseName) throws Exception {
        String schema = databaseName != null && !databaseName.isBlank() ? databaseName : currentSchema(conn);
        long typeCount = listUserDefinedTypes(conn, schema).size();
        long tableCount = listSchemaObjects(conn, schema, "BASE TABLE").size();
        long viewCount = listSchemaObjects(conn, schema, "VIEW").size();
        long routineCount = listRoutineOids(conn, schema, "f").size()
                + listRoutineOids(conn, schema, "p").size();
        long indexCount = 0;
        for (String table : listSchemaObjects(conn, schema, "BASE TABLE")) {
            indexCount += listTableIndexes(conn, schema, table).size();
        }
        String sql = """
                SELECT
                    (SELECT COUNT(*) FROM information_schema.sequences WHERE sequence_schema = ?)
                  + (SELECT COUNT(DISTINCT trigger_name) FROM information_schema.triggers WHERE trigger_schema = ?)
                  + (SELECT COUNT(*) FROM pg_catalog.pg_constraint c
                     JOIN pg_catalog.pg_class t ON t.oid = c.conrelid
                     JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
                     WHERE n.nspname = ? AND c.contype = 'f')
                AS cnt
                """;
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        Long cnt = runner.queryOne(sql, List.of(schema, schema, schema), rs -> rs.getLong(1));
        return typeCount + tableCount + viewCount + routineCount + indexCount
                + (cnt == null ? 0 : cnt);
    }

    @Override
    public String printDatabase(Connection conn, String databaseName) throws Exception {
        return printDatabase(conn, databaseName, null);
    }

    @Override
    public String printDatabase(Connection conn, String databaseName, LongConsumer progressCallback) throws Exception {
        DdlRepository.DatabaseDdlParts parts = exportDatabaseDdlParts(conn, databaseName, progressCallback);
        if (parts.getPostDataSql().isBlank()) {
            return parts.getPreDataSql();
        }
        return parts.getPreDataSql() + "\n\n" + parts.getPostDataSql();
    }

    @Override
    public DdlRepository.DatabaseDdlParts exportDatabaseDdlParts(
            Connection conn, String databaseName, LongConsumer progressCallback) throws Exception {
        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        streamDatabaseDdlParts(conn, databaseName,
                com.dbboys.core.DdlSink.of(pre), com.dbboys.core.DdlSink.of(post), progressCallback);
        return new DdlRepository.DatabaseDdlParts(pre.toString(), post.toString());
    }

    /** 流式版：逐对象写 sink，内存峰值降为单对象 DDL；全程复用传入的同一个连接。 */
    @Override
    public void streamDatabaseDdlParts(Connection conn, String databaseName,
                                       com.dbboys.core.DdlSink pre, com.dbboys.core.DdlSink post,
                                       LongConsumer progressCallback) throws Exception {
        String schema = databaseName != null && !databaseName.isBlank() ? databaseName : currentSchema(conn);
        long completed = 0;

        pre.append("-- ============================================================\n");
        pre.append("-- PostgreSQL Schema DDL Export: " + schema + "\n");
        pre.append("-- ============================================================\n\n");

        pre.append(schemaBootstrapSql(schema));

        // 第一个 SQL：类型 → 表 → 视图 → 序列 → 函数 → 存储过程 → 包
        // （同义词 PostgreSQL 族不支持，不输出）
        // User-defined types first: table columns may reference enums/composites/domains
        List<String> types = listUserDefinedTypes(conn, schema);
        if (!types.isEmpty()) {
            pre.append(DdlRepository.sectionStart(DdlRepository.SECTION_TYPE));
            pre.append("\n");
            for (String type : types) {
                pre.append(printType(conn, plainQualified(schema, type)));
                pre.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            pre.append(DdlRepository.sectionEnd(DdlRepository.SECTION_TYPE));
        }
        // Tables（外键剥离到数据后分节）
        List<String> tables = listSchemaObjects(conn, schema, "BASE TABLE");
        if (!tables.isEmpty()) {
            pre.append(DdlRepository.sectionStart(DdlRepository.SECTION_TABLE));
            pre.append("\n");
            for (String table : tables) {
                pre.append(printTable(conn, plainQualified(schema, table), false));
                pre.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            pre.append(DdlRepository.sectionEnd(DdlRepository.SECTION_TABLE));
        }
        // Sequences
        List<String> sequences = listSequenceNames(conn, schema);
        if (!sequences.isEmpty()) {
            pre.append(DdlRepository.sectionStart(DdlRepository.SECTION_SEQUENCE));
            pre.append("\n");
            for (String seq : sequences) {
                pre.append(printSequence(conn, plainQualified(schema, seq)));
                pre.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            pre.append(DdlRepository.sectionEnd(DdlRepository.SECTION_SEQUENCE));
        }
        // Functions then procedures, by oid so every overload is exported
        completed = appendRoutineSections(conn, schema, pre, completed, progressCallback);
        // Packages（仅支持包的方言，如 KingbaseES）
        List<String> packages = listPackageNames(conn, schema);
        if (!packages.isEmpty()) {
            pre.append(DdlRepository.sectionStart(DdlRepository.SECTION_PACKAGE));
            pre.append("\n");
            for (String pkg : packages) {
                pre.append(printPackage(conn, plainQualified(schema, pkg)));
                pre.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            pre.append(DdlRepository.sectionEnd(DdlRepository.SECTION_PACKAGE));
        }
        // Views last among pre-data objects: they may reference routines and packages.
        List<String> views = listSchemaObjects(conn, schema, "VIEW");
        if (!views.isEmpty()) {
            pre.append(DdlRepository.sectionStart(DdlRepository.SECTION_VIEW));
            pre.append("\n");
            for (String view : views) {
                pre.append(printView(conn, plainQualified(schema, view)));
                pre.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            pre.append(DdlRepository.sectionEnd(DdlRepository.SECTION_VIEW));
        }

        // 第二个 SQL：索引 → 外键 → 触发器
        // Indexes
        List<String> indexNames = new ArrayList<>();
        for (String table : tables) {
            indexNames.addAll(listTableIndexes(conn, schema, table));
        }
        if (!indexNames.isEmpty()) {
            post.append(DdlRepository.sectionStart(DdlRepository.SECTION_INDEX));
            post.append("\n");
            for (String index : indexNames) {
                post.append(printIndex(conn, plainQualified(schema, index)));
                post.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            post.append(DdlRepository.sectionEnd(DdlRepository.SECTION_INDEX));
        }
        // Foreign keys
        List<String[]> fkRows = new ArrayList<>();
        for (String table : tables) {
            for (String[] fk : listTableForeignKeys(conn, schema, table)) {
                fkRows.add(new String[]{table, fk[0], fk[1]});
            }
        }
        if (!fkRows.isEmpty()) {
            post.append(DdlRepository.sectionStart(DdlRepository.SECTION_FOREIGN_KEY));
            post.append("\n");
            for (String[] fk : fkRows) {
                post.append(buildForeignKeyDdl(schema, fk[0], fk[1], fk[2]));
                post.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            post.append(DdlRepository.sectionEnd(DdlRepository.SECTION_FOREIGN_KEY));
        }
        // Triggers
        List<String> triggers = listTriggerNames(conn, schema);
        if (!triggers.isEmpty()) {
            post.append(DdlRepository.sectionStart(DdlRepository.SECTION_TRIGGER));
            post.append("\n");
            for (String trigger : triggers) {
                post.append(printTrigger(conn, plainQualified(schema, trigger)));
                post.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            post.append(DdlRepository.sectionEnd(DdlRepository.SECTION_TRIGGER));
        }
    }

    /** 函数、存储过程分节输出（按 prokind 分开，函数在前）。 */
    private long appendRoutineSections(Connection conn, String schema,
                                       com.dbboys.core.DdlSink pre,
                                       long completed, LongConsumer progressCallback) throws SQLException {
        String[] kinds = {"f", "p"};
        String[] sections = {DdlRepository.SECTION_FUNCTION, DdlRepository.SECTION_PROCEDURE};
        for (int i = 0; i < kinds.length; i++) {
            List<Long> routineOids = listRoutineOids(conn, schema, kinds[i]);
            if (routineOids.isEmpty()) {
                continue;
            }
            pre.append(DdlRepository.sectionStart(sections[i]));
            pre.append("\n");
            for (Long oid : routineOids) {
                pre.append(printRoutineDefByOid(conn, oid));
                pre.append("\n\n");
                completed = notifyProgress(progressCallback, completed);
            }
            pre.append(DdlRepository.sectionEnd(sections[i]));
        }
        return completed;
    }

    @Override
    public String printTable(Connection conn, String objectName) throws Exception {
        return printTable(conn, objectName, true);
    }

    /**
     * @param includeForeignKeys 单表查看为 true（外键随表定义）；
     *                           整库导出为 false（外键剥离到数据后的外键分节）
     */
    protected String printTable(Connection conn, String objectName, boolean includeForeignKeys) throws Exception {
        String schema = parseSchema(objectName, conn);
        String table = parseObjectName(objectName);
        StringBuilder ddl = new StringBuilder();

        // Columns: pg_attribute + format_type gives the exact type text
        // (varchar without length, plain numeric, arrays, domains all come out right)
        String colSql = """
                SELECT
                    a.attname AS column_name,
                    pg_catalog.format_type(a.atttypid, a.atttypmod) AS data_type,
                    a.attnotnull AS not_null,
                    COALESCE(pg_catalog.pg_get_expr(d.adbin, d.adrelid), '') AS column_default
                FROM pg_catalog.pg_attribute a
                JOIN pg_catalog.pg_class c ON c.oid = a.attrelid
                JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                LEFT JOIN pg_catalog.pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum
                WHERE n.nspname = ?
                  AND c.relname = ?
                  AND c.relkind IN ('r', 'p')
                  AND a.attnum > 0
                  AND NOT a.attisdropped
                ORDER BY a.attnum
                """;

        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        List<String> colDefs = new ArrayList<>();
        runner.query(colSql, List.of(schema, table), rs -> {
            StringBuilder colDef = new StringBuilder();
            colDef.append("    ").append(quoteIdentifier(rs.getString("column_name")));
            colDef.append(" ").append(rs.getString("data_type"));
            if (rs.getBoolean("not_null")) {
                colDef.append(" NOT NULL");
            }
            String defaults = rs.getString("column_default");
            if (defaults != null && !defaults.isBlank()) {
                colDef.append(" DEFAULT ").append(defaults);
            }
            colDefs.add(colDef.toString());
            return null;
        });

        ddl.append("CREATE TABLE ").append(qualifyName(schema, table)).append(" (\n");
        ddl.append(String.join(",\n", colDefs));

        // Primary key: real constraint name, columns in key order
        String pkSql = """
                SELECT con.conname, a.attname AS column_name
                FROM pg_catalog.pg_constraint con
                JOIN pg_catalog.pg_class c ON c.oid = con.conrelid
                JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid AND a.attnum = ANY(con.conkey)
                WHERE con.contype = 'p'
                  AND n.nspname = ?
                  AND c.relname = ?
                ORDER BY array_position(con.conkey, a.attnum)
                """;

        String[] pkNameHolder = new String[1];
        List<String> pkCols = runner.query(pkSql, List.of(schema, table), rs -> {
            pkNameHolder[0] = rs.getString("conname");
            return rs.getString("column_name");
        });
        String pkName = pkNameHolder[0] != null ? pkNameHolder[0] : table + "_pkey";
        if (!pkCols.isEmpty()) {
            ddl.append(",\n    CONSTRAINT ").append(quoteIdentifier(pkName))
                    .append(" PRIMARY KEY (");
            ddl.append(pkCols.stream().map(this::quoteIdentifier).reduce((a, b) -> a + ", " + b).orElse(""));
            ddl.append(")");
        }

        // UNIQUE/CHECK/EXCLUDE 与外键一起保留在表结构中；整库导出和迁移时只把外键拆到数据后。
        List<String[]> tableConstraints = runner.query(
                includeForeignKeys ? SQL_TABLE_CONSTRAINTS : SQL_TABLE_CONSTRAINTS_NO_FK,
                List.of(schema, table),
                rs -> new String[]{rs.getString(1), rs.getString(2)});
        for (String[] constraint : tableConstraints) {
            ddl.append(",\n    CONSTRAINT ").append(quoteIdentifier(constraint[0]))
                    .append(' ').append(constraint[1]);
        }

        ddl.append("\n);\n");

        // Table comment
        String commentSql = "SELECT COALESCE(pg_catalog.obj_description(c.oid), '') AS comment FROM pg_catalog.pg_class c JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace WHERE c.relname = ? AND n.nspname = ?";
        String comment = runner.queryOne(commentSql, List.of(table, schema), rs -> rs.getString("comment"));
        if (comment != null && !comment.isBlank()) {
            ddl.append("COMMENT ON TABLE ").append(qualifyName(schema, table)).append(" IS '")
                    .append(comment.replace("'", "''")).append("';\n");
        }

        // Column comments
        String colCommentSql = """
                SELECT a.attname AS column_name,
                       COALESCE(pg_catalog.col_description(a.attrelid, a.attnum), '') AS comment
                FROM pg_catalog.pg_attribute a
                JOIN pg_catalog.pg_class c ON c.oid = a.attrelid
                JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ?
                  AND c.relname = ?
                  AND a.attnum > 0
                  AND NOT a.attisdropped
                ORDER BY a.attnum
                """;
        List<String[]> colComments = runner.query(colCommentSql, List.of(schema, table),
                rs -> new String[]{rs.getString("column_name"), rs.getString("comment")});
        for (String[] row : colComments) {
            if (row[1] != null && !row[1].isBlank()) {
                ddl.append("COMMENT ON COLUMN ").append(qualifyName(schema, table)).append('.')
                        .append(quoteIdentifier(row[0])).append(" IS '")
                        .append(row[1].replace("'", "''")).append("';\n");
            }
        }

        return ddl.toString();
    }

    @Override
    public String printTableWithDependencies(Connection conn, String objectName) throws Exception {
        String schema = parseSchema(objectName, conn);
        String table = parseObjectName(objectName);
        StringBuilder ddl = new StringBuilder(printTable(conn, objectName));
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);

        for (String index : listTableIndexes(conn, schema, table)) {
            String indexDdl = printIndex(conn, plainQualified(schema, index));
            if (indexDdl != null && !indexDdl.isBlank()) {
                ddl.append("\n\n").append(indexDdl);
            }
        }

        List<String> triggers = runner.query(SQL_TABLE_TRIGGERS, List.of(schema, table), rs -> rs.getString(1));
        for (String trigger : triggers) {
            String triggerDdl = printTrigger(conn, plainQualified(schema, trigger));
            if (triggerDdl != null && !triggerDdl.isBlank()) {
                ddl.append("\n\n").append(triggerDdl);
            }
        }
        return ddl.toString();
    }

    /** 单表导出 SQL 脚本：前段为不含外键的建表主体，后段按 索引 → 外键 → 触发器 排列，与库级共用生成规则。 */
    @Override
    public TableDdlParts printTableDdlParts(Connection conn, String objectName) throws Exception {
        String schema = parseSchema(objectName, conn);
        String table = parseObjectName(objectName);
        String pre = printTable(conn, plainQualified(schema, table), false);

        List<String> indexDdls = new ArrayList<>();
        for (String index : listTableIndexes(conn, schema, table)) {
            String indexDdl = printIndex(conn, plainQualified(schema, index));
            if (indexDdl != null && !indexDdl.isBlank()) {
                indexDdls.add(indexDdl);
            }
        }

        List<String> fkDdls = new ArrayList<>();
        for (String[] fk : listTableForeignKeys(conn, schema, table)) {
            fkDdls.add(buildForeignKeyDdl(schema, table, fk[0], fk[1]));
        }

        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        List<String> triggerNames = runner.query(SQL_TABLE_TRIGGERS, List.of(schema, table), rs -> rs.getString(1));
        List<String> triggerDdls = new ArrayList<>();
        for (String trigger : triggerNames) {
            String triggerDdl = printTrigger(conn, plainQualified(schema, trigger));
            if (triggerDdl != null && !triggerDdl.isBlank()) {
                triggerDdls.add(triggerDdl);
            }
        }

        StringBuilder post = new StringBuilder();
        for (List<String> group : List.of(indexDdls, fkDdls, triggerDdls)) {
            for (String ddl : group) {
                if (post.length() > 0) {
                    post.append("\n\n");
                }
                post.append(ddl);
            }
        }
        return new TableDdlParts(pre, post.toString());
    }

    private String buildForeignKeyDdl(String schema, String tableName, String constraintName, String definition) {
        return "ALTER TABLE " + qualifyName(schema, tableName)
                + " ADD CONSTRAINT " + quoteIdentifier(constraintName) + " "
                + com.dbboys.service.ddl.DdlTextSupport.stripSchemaQualifier(definition, schema) + ";";
    }

    @Override
    public String printView(Connection conn, String objectName) throws Exception {
        String schema = parseSchema(objectName, conn);
        String view = parseObjectName(objectName);

        String sql = """
                SELECT pg_catalog.pg_get_viewdef(c.oid, true) AS viewdef
                FROM pg_catalog.pg_class c
                JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                WHERE c.relname = ? AND n.nspname = ?
                """;

        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        String viewDef = runner.queryOne(sql, List.of(view, schema), rs -> rs.getString("viewdef"));
        if (viewDef == null || viewDef.isBlank()) {
            return "-- View " + qualifyName(schema, view) + " not found";
        }
        return "CREATE OR REPLACE VIEW " + qualifyName(schema, view) + " AS\n"
                + com.dbboys.service.ddl.DdlTextSupport.stripSchemaQualifier(viewDef, schema) + ";";
    }

    @Override
    public String printIndex(Connection conn, String objectName) throws Exception {
        String schema = parseSchema(objectName, conn);
        String index = parseObjectName(objectName);

        String sql = """
                SELECT pg_catalog.pg_get_indexdef(i.indexrelid) AS indexdef
                FROM pg_catalog.pg_index i
                JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid
                JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                WHERE c.relname = ? AND n.nspname = ?
                """;

        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        String indexDef = runner.queryOne(sql, List.of(index, schema), rs -> rs.getString("indexdef"));
        if (indexDef == null || indexDef.isBlank()) {
            return "-- Index " + qualifyName(schema, index) + " not found";
        }
        return com.dbboys.service.ddl.DdlTextSupport.stripSchemaQualifier(indexDef, schema) + ";";
    }

    @Override
    public String printSequence(Connection conn, String objectName) throws Exception {
        String schema = parseSchema(objectName, conn);
        String sequence = parseObjectName(objectName);

        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        return runner.queryOne(sequenceDdlSql(), List.of(schema, sequence), rs -> {
            StringBuilder ddl = new StringBuilder();
            ddl.append("CREATE SEQUENCE ").append(qualifyName(schema, rs.getString("sequence_name")));
            ddl.append("\n    START WITH ").append(rs.getString("start_value"));
            ddl.append("\n    INCREMENT BY ").append(rs.getString("increment"));
            ddl.append("\n    MINVALUE ").append(rs.getString("min_value"));
            ddl.append("\n    MAXVALUE ").append(rs.getString("max_value"));
            ddl.append("\n    CACHE ").append(rs.getString("cache_size"));
            ddl.append("\n    ").append(rs.getString("cycle_option"));
            ddl.append(";\n");
            return ddl.toString();
        });
    }

    @Override
    public String printFunction(Connection conn, String objectName) throws Exception {
        String schema = parseSchema(objectName, conn);
        String func = parseObjectName(objectName);

        String sql = """
                SELECT pg_catalog.pg_get_functiondef(p.oid)::text AS funcdef
                FROM pg_catalog.pg_proc p
                JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
                WHERE p.proname = ? AND n.nspname = ?
                ORDER BY p.oid
                LIMIT 1
                """;

        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        String funcDef = runner.queryOne(sql, List.of(func, schema), rs -> rs.getString("funcdef"));
        if (funcDef == null || funcDef.isBlank()) {
            return "-- Function " + qualifyName(schema, func) + " not found";
        }
        return terminateRoutineDdl(com.dbboys.service.ddl.DdlTextSupport.stripSchemaQualifier(
                normalizeFunctionDefinition(funcDef), schema));
    }

    @Override
    public String printType(Connection conn, String objectName) throws Exception {
        String schema = parseSchema(objectName, conn);
        String type = parseObjectName(objectName);

        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        String typtype = runner.queryOne("""
                SELECT t.typtype
                FROM pg_catalog.pg_type t
                JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
                WHERE n.nspname = ? AND t.typname = ?
                """, List.of(schema, type), rs -> rs.getString(1));
        if (typtype == null) {
            return "-- Type " + qualifyName(schema, type) + " not found";
        }
        return switch (typtype) {
            case "e" -> printEnumType(conn, schema, type);
            case "c" -> printCompositeType(conn, schema, type);
            case "d" -> printDomainType(conn, schema, type);
            default -> "-- Type " + qualifyName(schema, type)
                    + " (typtype=" + typtype + ") not exported";
        };
    }

    private String printEnumType(Connection conn, String schema, String type) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        List<String> labels = runner.query("""
                SELECT e.enumlabel
                FROM pg_catalog.pg_enum e
                JOIN pg_catalog.pg_type t ON t.oid = e.enumtypid
                JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
                WHERE n.nspname = ? AND t.typname = ?
                ORDER BY e.enumsortorder
                """, List.of(schema, type), rs -> rs.getString("enumlabel"));
        StringBuilder ddl = new StringBuilder("CREATE TYPE ").append(qualifyName(schema, type)).append(" AS ENUM (");
        ddl.append(labels.stream()
                .map(label -> "'" + label.replace("'", "''") + "'")
                .reduce((a, b) -> a + ", " + b)
                .orElse(""));
        ddl.append(");");
        return ddl.toString();
    }

    private String printCompositeType(Connection conn, String schema, String type) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        List<String> fields = runner.query("""
                SELECT a.attname, pg_catalog.format_type(a.atttypid, a.atttypmod) AS data_type
                FROM pg_catalog.pg_attribute a
            JOIN pg_catalog.pg_class c ON c.oid = a.attrelid
            JOIN pg_catalog.pg_type t ON t.typrelid = c.oid
                JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
                WHERE n.nspname = ? AND t.typname = ?
                  AND a.attnum > 0 AND NOT a.attisdropped
                ORDER BY a.attnum
                """, List.of(schema, type),
                rs -> quoteIdentifier(rs.getString("attname")) + " " + rs.getString("data_type"));
        if (fields.isEmpty()) {
            return "-- Type " + qualifyName(schema, type) + " not found";
        }
        StringBuilder ddl = new StringBuilder("CREATE TYPE ").append(qualifyName(schema, type)).append(" AS (\n");
        ddl.append(fields.stream().map(f -> "    " + f).reduce((a, b) -> a + ",\n" + b).orElse(""));
        ddl.append("\n);");
        return ddl.toString();
    }

    private String printDomainType(Connection conn, String schema, String type) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        String[] domainInfo = runner.queryOne("""
                SELECT pg_catalog.format_type(t.typbasetype, t.typtypmod) AS base_type,
                       t.typnotnull AS not_null,
                       COALESCE(pg_catalog.pg_get_expr(t.typdefaultbin, 0), t.typdefault) AS default_value
                FROM pg_catalog.pg_type t
                JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
                WHERE n.nspname = ? AND t.typname = ?
                """, List.of(schema, type), rs -> new String[]{
                rs.getString("base_type"),
                rs.getBoolean("not_null") ? "true" : "false",
                rs.getString("default_value")
        });
        if (domainInfo == null) {
            return "-- Type " + qualifyName(schema, type) + " not found";
        }

        StringBuilder ddl = new StringBuilder("CREATE DOMAIN ")
                .append(qualifyName(schema, type))
                .append(" AS ")
                .append(domainInfo[0]);
        String defaultValue = domainInfo[2];
        if (defaultValue != null && !defaultValue.isBlank()) {
            ddl.append(" DEFAULT ").append(defaultValue);
        }
        if ("true".equals(domainInfo[1])) {
            ddl.append(" NOT NULL");
        }

        List<String> constraints = runner.query("""
                SELECT con.conname, pg_catalog.pg_get_constraintdef(con.oid) AS def
                FROM pg_catalog.pg_constraint con
                JOIN pg_catalog.pg_type t ON t.oid = con.contypid
                JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
                WHERE n.nspname = ? AND t.typname = ? AND con.contype = 'c'
                ORDER BY con.conname
                """, List.of(schema, type),
                rs -> "CONSTRAINT " + quoteIdentifier(rs.getString("conname")) + " " + rs.getString("def"));
        for (String constraint : constraints) {
            ddl.append("\n    ").append(com.dbboys.service.ddl.DdlTextSupport
                    .stripSchemaQualifier(constraint, schema));
        }
        ddl.append(";");
        return ddl.toString();
    }

    protected List<String> listUserDefinedTypes(Connection conn, String schema) throws SQLException {
        String sql = """
                SELECT t.typname
                FROM pg_catalog.pg_type t
                JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
                WHERE n.nspname = ?
                  AND t.typtype IN ('e', 'c', 'd')
                  AND NOT EXISTS (
                      SELECT 1 FROM pg_catalog.pg_class c
                      WHERE c.oid = t.typrelid AND c.relkind IN ('r','p','v','m','f','S','z')
                  )
                ORDER BY t.typname
                """;
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        return runner.query(sql, List.of(schema), rs -> rs.getString("typname"));
    }

    @Override
    public String printProcedure(Connection conn, String objectName) throws Exception {
        // In PostgreSQL, procedures are similar to functions; use the same approach
        return printFunction(conn, objectName);
    }

    @Override
    public String printSynonym(Connection conn, String objectName) {
        return "-- PostgreSQL does not support synonyms";
    }

    @Override
    public String printTrigger(Connection conn, String objectName) throws Exception {
        String schema = parseSchema(objectName, conn);
        String trigger = parseObjectName(objectName);

        // pg_get_triggerdef returns the complete CREATE TRIGGER statement,
        // correct for multi-event triggers and any action statement form
        String sql = """
                SELECT pg_catalog.pg_get_triggerdef(t.oid) AS def
                FROM pg_catalog.pg_trigger t
                JOIN pg_catalog.pg_class c ON c.oid = t.tgrelid
                JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                WHERE t.tgname = ? AND n.nspname = ? AND NOT t.tgisinternal
                LIMIT 1
                """;

        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        String def = runner.queryOne(sql, List.of(trigger, schema), rs -> rs.getString("def"));
        if (def == null || def.isBlank()) {
            return "-- Trigger " + qualifyName(schema, trigger) + " not found";
        }
        def = com.dbboys.service.ddl.DdlTextSupport.stripSchemaQualifier(def, schema);
        return def.endsWith(";") ? def : def + ";";
    }

    @Override
    public String printPackage(Connection conn, String objectName) {
        return "-- PostgreSQL does not support packages";
    }

    // ==================================================================
    // Helpers
    // ==================================================================

    protected String currentSchema(Connection conn) throws SQLException {
        try {
            String schema = conn.getSchema();
            if (schema != null && !schema.isBlank()) {
                return schema;
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        String schema = runner.queryOne("SELECT current_schema()", null, rs -> rs.getString(1));
        return schema != null && !schema.isBlank() ? schema : defaultSchemaName();
    }

    protected String parseSchema(String objectName, Connection conn) throws SQLException {
        if (objectName == null || !objectName.contains(".")) {
            return currentSchema(conn);
        }
        return objectName.substring(0, objectName.lastIndexOf('.'));
    }

    protected String parseObjectName(String objectName) {
        if (objectName == null) {
            return "";
        }
        int dot = objectName.lastIndexOf('.');
        return dot >= 0 ? objectName.substring(dot + 1) : objectName;
    }

    /** 导出 DDL 的对象名不带模式限定：导入由目标会话 search_path 定位，跨模式引用在生成处另行保留。 */
    protected String qualifyName(String schema, String object) {
        return quoteIdentifier(object);
    }

    /** Unquoted schema.object for the print* methods, which parse names back apart. */
    private static String plainQualified(String schema, String object) {
        return schema == null || schema.isBlank() ? object : schema + "." + object;
    }

    protected String quoteIdentifier(String identifier) {
        if (identifier == null) {
            return "\"\"";
        }
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    protected long notifyProgress(LongConsumer callback, long completed) {
        if (callback != null) {
            callback.accept(completed + 1);
        }
        return completed + 1;
    }

    protected List<String> listSchemaObjects(Connection conn, String schema, String tableType) throws SQLException {
        String sql = """
                SELECT table_name
                FROM information_schema.tables
                WHERE table_schema = ? AND table_type = ?
                ORDER BY table_name
                """;
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        return runner.query(sql, List.of(schema, tableType), rs -> rs.getString("table_name"));
    }

    protected List<String> listTableIndexes(Connection conn, String schema, String table) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        return runner.query(SQL_TABLE_STANDALONE_INDEXES, List.of(schema, table), rs -> rs.getString(1));
    }

    private List<String> listSequenceNames(Connection conn, String schema) throws SQLException {
        String sql = """
                SELECT sequence_name
                FROM information_schema.sequences
                WHERE sequence_schema = ?
                ORDER BY sequence_name
                """;
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        return runner.query(sql, List.of(schema), rs -> rs.getString("sequence_name"));
    }

    private List<Long> listRoutineOids(Connection conn, String schema, String prokind) throws SQLException {
        List<String> triggerNames = listTriggerNames(conn, schema);
        String sql = """
                SELECT p.oid, p.proname, p.prokind
                FROM pg_catalog.pg_proc p
                JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
                WHERE n.nspname = ? AND p.prokind = '%s'
                ORDER BY p.proname, p.oid
                """.formatted(prokind);
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        return runner.query(sql, List.of(schema),
                        rs -> new RoutineExportRef(rs.getLong("oid"),
                                rs.getString("proname"), rs.getString("prokind")))
                .stream()
                .filter(routine -> includeRoutineInExport(routine.name(), routine.type(), triggerNames))
                .map(RoutineExportRef::oid)
                .toList();
    }

    /** 表的外键约束（conname + 定义文本），整库导出时在数据后单独成节。 */
    private List<String[]> listTableForeignKeys(Connection conn, String schema, String table) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        return runner.query(SQL_TABLE_FK_CONSTRAINTS, List.of(schema, table),
                rs -> new String[]{rs.getString(1), rs.getString(2)});
    }

    /** 包名列表：仅支持包的方言覆盖（如 KingbaseES），默认无包。 */
    protected List<String> listPackageNames(Connection conn, String schema) throws SQLException {
        return List.of();
    }

    private record RoutineExportRef(long oid, String name, String type) {
    }

    private String printRoutineDefByOid(Connection conn, long oid) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        String funcDef = runner.queryOne(
                "SELECT pg_catalog.pg_get_functiondef(" + oid + ")::text", null,
                rs -> rs.getString(1));
        return funcDef == null || funcDef.isBlank()
                ? "" : terminateRoutineDdl(normalizeFunctionDefinition(funcDef));
    }

    static String normalizeFunctionDefinition(String value) {
        if (value == null || value.isBlank()) {
            return value;
        }
        String trimmed = value.trim();
        String tuple = trimmed.endsWith(";")
                ? trimmed.substring(0, trimmed.length() - 1).trim() : trimmed;
        if (!tuple.startsWith("(") || !tuple.endsWith(")")) {
            return trimmed;
        }
        List<String> fields = parseRecordFields(tuple.substring(1, tuple.length() - 1));
        if (fields.size() < 2) {
            return trimmed;
        }
        String candidate = fields.get(1).trim();
        String upper = candidate.toUpperCase(Locale.ROOT);
        return upper.contains("CREATE") && (upper.contains("FUNCTION")
                || upper.contains("PROCEDURE") || upper.contains("PACKAGE"))
                ? candidate : trimmed;
    }

    private static List<String> parseRecordFields(String record) {
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < record.length(); i++) {
            char ch = record.charAt(i);
            if (quoted) {
                if (ch == '\\' && i + 1 < record.length()) {
                    current.append(record.charAt(++i));
                } else if (ch == '"') {
                    if (i + 1 < record.length() && record.charAt(i + 1) == '"') {
                        current.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    current.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == ',') {
                fields.add(current.toString());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        fields.add(current.toString());
        return fields;
    }

    private static String terminateRoutineDdl(String ddl) {
        String terminated = ddl.stripTrailing();
        return terminated.endsWith(";") || terminated.endsWith("/")
                ? terminated : terminated + ";";
    }

    private List<String> listTriggerNames(Connection conn, String schema) throws SQLException {
        String sql = """
                SELECT DISTINCT trigger_name
                FROM information_schema.triggers
                WHERE trigger_schema = ?
                ORDER BY trigger_name
                """;
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        return runner.query(sql, List.of(schema), rs -> rs.getString("trigger_name"));
    }
}
