package com.dbboys.dialect.oracle;

import com.dbboys.core.DdlRepository;
import com.dbboys.core.DdlSink;
import com.dbboys.dialect.common.OracleFamilyDdlRepository;
import com.dbboys.infra.db.SqlRunner;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.LongConsumer;

/** Oracle DDL export; shared logic lives in {@link OracleFamilyDdlRepository}. */
public final class OracleDdlRepository extends OracleFamilyDdlRepository {

    private static final String SQL_TABLE_INDEX_NAMES = """
            SELECT ai.index_name
            FROM all_indexes ai
            WHERE ai.owner = ?
              AND ai.table_owner = ?
              AND ai.table_name = ?
              AND ai.generated = 'N'
            ORDER BY ai.index_name
            """;

    private static final String SQL_TABLE_CONSTRAINT_INDEX_NAMES = """
            SELECT c.index_name
            FROM all_constraints c
            WHERE c.owner = ?
              AND c.table_name = ?
              AND c.constraint_type IN ('P', 'U')
              AND c.index_name IS NOT NULL
            ORDER BY c.index_name
            """;

    private static final String SQL_TABLE_CONSTRAINTS_R = """
            SELECT constraint_name
            FROM all_constraints
            WHERE owner = ?
              AND table_name = ?
              AND constraint_type = 'R'
            ORDER BY constraint_name
            """;

    private static final String SQL_TABLE_TRIGGERS = """
            SELECT trigger_name
            FROM all_triggers
            WHERE owner = ?
              AND table_name = ?
            ORDER BY trigger_name
            """;

    @Override
    protected String defaultSchemaName() {
        return "ORACLE";
    }

    @Override
    protected com.dbboys.core.MetadataRepository metadataRepository() {
        return new OracleMetadataRepository();
    }

    @Override
    protected void configureMetadataTransform(Connection conn) throws SQLException {
        try (var stmt = conn.createStatement()) {
            stmt.execute("BEGIN " +
                    "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'STORAGE',FALSE);" +
                    "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'TABLESPACE',FALSE);" +
                    "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'SEGMENT_ATTRIBUTES',FALSE);" +
                    "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'EMIT_SCHEMA',FALSE);" +
                    "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'SQLTERMINATOR',TRUE);" +
                    "END;");
        }
    }

    @Override
    protected boolean metadataDdlOmitsSchema() {
        return true;
    }

    @Override
    protected void setEmbeddedTableConstraintsInMetadata(
            Connection conn, boolean constraints, boolean referentialConstraints) throws SQLException {
        String c = constraints ? "TRUE" : "FALSE";
        String r = referentialConstraints ? "TRUE" : "FALSE";
        try (var stmt = conn.createStatement()) {
            stmt.execute("BEGIN " +
                    "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'CONSTRAINTS'," + c + ");" +
                    "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'REF_CONSTRAINTS'," + r + ");" +
                    "END;");
        }
    }

    @Override
    public String printTable(Connection conn, String objectName) throws SQLException {
        return buildTableDdl(conn, objectName, null);
    }

    private String buildTableDdl(Connection conn, String objectName, StringBuilder triggerDdlOut) throws SQLException {
        String schema = currentSchema(conn);
        String table = simpleObjectName(objectName).toUpperCase(java.util.Locale.ROOT);
        StringBuilder ddl = new StringBuilder();

        configureMetadataTransform(conn);
        setEmbeddedTableConstraintsInMetadata(conn, true, true);
        ddl.append(getDdl(conn, "TABLE", table, schema)).append("\n\n");
        appendStandaloneIndexesForTable(conn, ddl, schema, table);
        appendTriggersForTable(conn, triggerDdlOut != null ? triggerDdlOut : ddl, schema, table);
        appendSingleTableComments(conn, ddl, schema, table);
        return ddl.toString().stripTrailing();
    }

    @Override
    public String printTableWithDependencies(Connection conn, String objectName) throws SQLException {
        return printTable(conn, objectName);
    }

    /** 单表导出 SQL 脚本：PK/UNIQUE/CHECK 随表内联，独立索引、外键、触发器按库级规则放在数据后。 */
    @Override
    public TableDdlParts printTableDdlParts(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        String table = simpleObjectName(objectName).toUpperCase(java.util.Locale.ROOT);

        String tableFragment;
        try {
            configureMetadataTransform(conn);
            setEmbeddedTableConstraintsInMetadata(conn, true, false);
            tableFragment = formatSchemaObjectDdl("TABLE", getDdlSafe(conn, "TABLE", table, schema));
        } finally {
            setEmbeddedTableConstraintsInMetadata(conn, true, true);
        }
        StringBuilder pre = new StringBuilder(tableFragment.strip());
        appendSingleTableComments(conn, pre, schema, table);

        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        StringBuilder post = new StringBuilder();
        List<String> indexNames = listTableStandaloneIndexes(conn, schema, table);
        for (String name : indexNames) {
            post.append(formatSchemaObjectDdl("INDEX", getDdlSafe(conn, "INDEX", name, schema)));
        }
        List<String> fkNames = runner.query(SQL_TABLE_CONSTRAINTS_R,
                List.of(schema, table), rs -> rs.getString(1));
        for (String name : fkNames) {
            post.append(formatSchemaObjectDdl("REF_CONSTRAINT",
                    getDdlSafe(conn, "REF_CONSTRAINT", name, schema)));
        }
        List<String> triggerNames = runner.query(SQL_TABLE_TRIGGERS,
                List.of(schema, table), rs -> rs.getString(1));
        for (String name : triggerNames) {
            post.append(formatSchemaObjectDdl("TRIGGER", getDdlSafe(conn, "TRIGGER", name, schema)));
        }
        return new TableDdlParts(pre.toString().strip(), post.toString().strip());
    }

    /** DBMS_METADATA.SESSION_TRANSFORM 是连接级会话状态，迁移用 transform 每个连接只设置一次即可。 */
    private static final java.util.Set<Connection> MIGRATION_TRANSFORM_READY =
            java.util.Collections.synchronizedSet(
                    java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    void ensureMigrationTableTransform(Connection conn) throws SQLException {
        if (MIGRATION_TRANSFORM_READY.add(conn)) {
            try {
                setEmbeddedTableConstraintsInMetadata(conn, true, false);
                configureMetadataTransform(conn);
            } catch (SQLException e) {
                MIGRATION_TRANSFORM_READY.remove(conn);
                throw e;
            }
        }
    }

    /** 迁移用建表 DDL：PK/UNIQUE/CHECK 内联，外键/索引/触发器由独立迁移对象后置。 */
    @Override
    public String printTableForMigration(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        String table = simpleObjectName(objectName).toUpperCase(java.util.Locale.ROOT);
        ensureMigrationTableTransform(conn);
        StringBuilder ddl = new StringBuilder(getDdl(conn, "TABLE", table, schema));
        appendSingleTableComments(conn, ddl, schema, table);
        return ddl.toString().stripTrailing();
    }

    private void appendStandaloneIndexesForTable(Connection conn, StringBuilder ddl,
                                                 String schema, String table) throws SQLException {
        List<String> names = listTableStandaloneIndexes(conn, schema, table);
        if (names.isEmpty()) {
            return;
        }
        for (String name : names) {
            String objDdl = getDdlSafe(conn, "INDEX", name, schema).trim();
            if (!objDdl.isEmpty()) {
                ddl.append(objDdl);
                if (!objDdl.endsWith(";")) {
                    ddl.append(";");
                }
                ddl.append("\n\n");
            }
        }
    }

    private List<String> listTableStandaloneIndexes(Connection conn, String schema, String table)
            throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        List<String> indexes = runner.query(SQL_TABLE_INDEX_NAMES,
                List.of(schema, schema, table), rs -> rs.getString(1));
        if (indexes.isEmpty()) {
            return List.of();
        }
        Set<String> constraintIndexes = new HashSet<>(runner.query(
                SQL_TABLE_CONSTRAINT_INDEX_NAMES, List.of(schema, table),
                rs -> rs.getString(1).toUpperCase(Locale.ROOT)));
        List<String> result = new ArrayList<>(indexes.size());
        for (String index : indexes) {
            if (index != null && !index.isBlank()
                    && !constraintIndexes.contains(index.toUpperCase(Locale.ROOT))) {
                result.add(index);
            }
        }
        return result;
    }

    private void appendTriggersForTable(Connection conn, StringBuilder ddl,
                                        String schema, String table) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        List<String> names = runner.query(SQL_TABLE_TRIGGERS, List.of(schema, table),
                rs -> rs.getString(1));
        if (names.isEmpty()) {
            return;
        }
        for (String name : names) {
            String objDdl = getDdlSafe(conn, "TRIGGER", name, schema);
            if (!objDdl.isEmpty()) {
                ddl.append(objDdl);
                if (!objDdl.endsWith(";")) {
                    ddl.append("\n;");
                }
                ddl.append("\n/\n\n");
            }
        }
    }

    @Override
    public String printType(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        configureMetadataTransform(conn);
        String spec = getDdl(conn, "TYPE", objectName, schema);
        String body;


        StringBuilder sb = new StringBuilder();
        sb.append(spec).append("\n/\n");
        return sb.toString().stripTrailing();
    }

    @Override
    public String printQueue(Connection conn, String objectName) throws SQLException {
        String schema = currentSchema(conn);
        String queueName = simpleObjectName(objectName);
        configureMetadataTransform(conn);
        String queueTable = findQueueTable(conn, schema, queueName);
        StringBuilder ddl = new StringBuilder();
        DdlSink sink = DdlSink.of(ddl);
        appendQueueTableDdl(conn, sink, schema, queueTable);
        appendQueueDdl(conn, sink, schema, queueName);
        return ddl.toString().stripTrailing();
    }

    @Override
    protected long appendQueuesDdl(Connection conn, DdlSink ddl, String schema,
                                   long completed, LongConsumer progressCallback) throws SQLException {
        List<MetadataObjectRef> references = metadataRepository().getObjectReferences(
                conn, schema, MetadataObjectKind.QUEUE);
        List<MetadataObjectRef> queues = new ArrayList<>();
        LinkedHashSet<String> queueTables = new LinkedHashSet<>();
        for (MetadataObjectRef reference : references) {
            if (reference == null || reference.name() == null || reference.name().isBlank()
                    || !includeExportObject(MetadataObjectKind.QUEUE, reference.name())) {
                continue;
            }
            queues.add(reference);
            if (reference.parent() != null && !reference.parent().isBlank()) {
                queueTables.add(reference.parent().trim());
            }
        }
        if (queues.isEmpty()) {
            return completed;
        }
        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_QUEUE));
        ddl.append("\n");
        for (String queueTable : queueTables) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Export cancelled");
            }
            appendQueueTableDdl(conn, ddl, schema, queueTable);
        }
        for (MetadataObjectRef queue : queues) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Export cancelled");
            }
            appendQueueDdl(conn, ddl, schema, queue.name());
            completed++;
            if (progressCallback != null) {
                progressCallback.accept(completed);
            }
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_QUEUE));
        return completed;
    }

    private String findQueueTable(Connection conn, String schema, String queueName) throws SQLException {
        List<MetadataObjectRef> references = metadataRepository().getObjectReferences(
                conn, schema, MetadataObjectKind.QUEUE);
        for (MetadataObjectRef reference : references) {
            if (reference != null && reference.name() != null
                    && reference.name().equalsIgnoreCase(queueName)
                    && reference.parent() != null && !reference.parent().isBlank()) {
                return reference.parent().trim();
            }
        }
        return "";
    }

    private void appendQueueTableDdl(Connection conn, DdlSink ddl, String schema,
                                     String queueTable) throws SQLException {
        if (queueTable == null || queueTable.isBlank()) {
            return;
        }
        appendQueueBlock(ddl, getDdlSafe(conn, "AQ_QUEUE_TABLE", queueTable, schema));
    }

    private void appendQueueDdl(Connection conn, DdlSink ddl, String schema,
                                String queueName) throws SQLException {
        appendQueueBlock(ddl, getDdlSafe(conn, "AQ_QUEUE", queueName, schema));
    }

    private static void appendQueueBlock(DdlSink ddl, String objectDdl) {
        if (objectDdl == null || objectDdl.isBlank()) {
            return;
        }
        String text = objectDdl.strip();
        ddl.append(text);
        if (!text.startsWith("-- ERROR") && !text.endsWith(";")) {
            ddl.append("\n;");
        }
        if (!text.startsWith("-- ERROR")) {
            ddl.append("\n/");
        }
        ddl.append("\n\n");
    }

    @Override
    protected long appendSchedulerJobsDdl(Connection conn, com.dbboys.core.DdlSink ddl, String schema,
                                          long completed, LongConsumer progressCallback) throws SQLException {
        List<String> names = exportObjectNames(conn, schema, com.dbboys.model.MetadataObjectKind.JOB);
        if (names.isEmpty()) {
            return completed;
        }

        ddl.append(DdlRepository.sectionStart(DdlRepository.SECTION_SCHEDULER_JOB));
        ddl.append("\n");
        for (String name : names) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Export cancelled");
            }
            String objDdl = withTrailingSqlPlusSlash(getDdlSafe(conn, "PROCOBJ", name, schema));
            if (!objDdl.isEmpty()) {
                ddl.append(objDdl);
                ddl.append("\n\n");
            }
            completed++;
            if (progressCallback != null) {
                progressCallback.accept(completed);
            }
        }
        ddl.append(DdlRepository.sectionEnd(DdlRepository.SECTION_SCHEDULER_JOB));
        return completed;
    }
}
