import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.dialect.oracle.OracleDialect;
import com.dbboys.dialect.oracle.OracleDdlRepository;
import com.dbboys.dialect.oracle.OracleMetadataRepository;
import com.dbboys.model.Connect;
import com.dbboys.service.ddl.TableDdlConverter;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * Times each step of the Oracle "fetch table structure" path used by table
 * copy/paste and migration, on {@code db.oracle.connection}. Run from the
 * project root; read-only probes plus a temporary trigger (dropped at the end).
 */
public final class OracleTableStructureTimingLiveTest {

    private static final String TABLE = OracleFullTypeFixture.TABLE;
    private static final String TRIGGER = "TRG_TEST_ALL_TYPE_TIMING";

    private OracleTableStructureTimingLiveTest() {
    }

    private interface TimedCall {
        Object run() throws Exception;
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        Connect source = new Connect(LiveTestConfig.savedConnection("oracle"));

        // ---- connection cost (paid 3x by the paste flow today) ----
        long t0 = System.nanoTime();
        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
            time("open connection + sessionInit", t0);
            conn.setAutoCommit(true);
            OracleFullTypeFixture.setupSource(conn);
            createTrigger(conn);
            try {
                String schema = conn.getSchema();
                System.out.println("[INFO] schema=" + schema + ", table=" + TABLE);
                OracleDdlRepository ddl = new OracleDdlRepository();
                OracleMetadataRepository meta = new OracleMetadataRepository();

                section("network / roundtrip baseline");
                time("10x SELECT 1 FROM dual", () -> {
                    for (int i = 0; i < 10; i++) {
                        execPlSql(conn, "SELECT 1 FROM dual");
                    }
                    return null;
                });

                // ---- printTable step by step on THIS warm connection ----
                section("printTable step-by-step (warm connection)");
                time("step1 setEmbedded(false,false)", () -> {
                    execPlSql(conn, "BEGIN "
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'CONSTRAINTS',FALSE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'REF_CONSTRAINTS',FALSE);"
                            + "END;");
                    return null;
                });
                time("step2 configureMetadataTransform", () -> {
                    execPlSql(conn, "BEGIN "
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'STORAGE',FALSE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'TABLESPACE',FALSE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'SEGMENT_ATTRIBUTES',FALSE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'SQLTERMINATOR',TRUE);"
                            + "END;");
                    return null;
                });
                time("step3 GET_DDL(TABLE)", () -> getDdlLen(conn, "TABLE", TABLE, schema));
                time("step4 setEmbedded(true,true)", () -> {
                    execPlSql(conn, "BEGIN "
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'CONSTRAINTS',TRUE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'REF_CONSTRAINTS',TRUE);"
                            + "END;");
                    return null;
                });
                time("step5 standalone index names query", () -> queryNames(conn,
                        "SELECT i.object_name FROM all_objects i WHERE i.owner = ? AND i.object_type = 'INDEX' "
                                + "AND i.secondary = 'N' AND EXISTS (SELECT 1 FROM all_indexes ai "
                                + "WHERE ai.owner = i.owner AND ai.index_name = i.object_name "
                                + "AND ai.table_owner = ? AND ai.table_name = ?) "
                                + "AND NOT EXISTS (SELECT 1 FROM all_constraints c WHERE c.owner = i.owner "
                                + "AND c.index_name = i.object_name AND c.index_name IS NOT NULL)",
                        schema, schema, TABLE).size());
                time("step6 GET_DDL per index", () -> {
                    int total = 0;
                    for (String name : queryNames(conn,
                            "SELECT i.object_name FROM all_objects i WHERE i.owner = ? AND i.object_type = 'INDEX' "
                                    + "AND i.secondary = 'N' AND EXISTS (SELECT 1 FROM all_indexes ai "
                                    + "WHERE ai.owner = i.owner AND ai.index_name = i.object_name "
                                    + "AND ai.table_owner = ? AND ai.table_name = ?) "
                                    + "AND NOT EXISTS (SELECT 1 FROM all_constraints c WHERE c.owner = i.owner "
                                    + "AND c.index_name = i.object_name AND c.index_name IS NOT NULL)",
                            schema, schema, TABLE)) {
                        total += getDdlLen(conn, "INDEX", name, schema);
                    }
                    return total;
                });
                time("step7 constraint names (PUC+R)", () -> {
                    queryNames(conn, "SELECT constraint_name FROM all_constraints "
                            + "WHERE owner = ? AND table_name = ? AND constraint_type IN ('P','U','C')", schema, TABLE);
                    return queryNames(conn, "SELECT constraint_name FROM all_constraints "
                            + "WHERE owner = ? AND table_name = ? AND constraint_type = 'R'", schema, TABLE).size();
                });
                time("step8 GET_DDL per constraint (PUC+R)", () -> {
                    int total = 0;
                    for (String name : queryNames(conn,
                            "SELECT constraint_name FROM all_constraints WHERE owner = ? "
                                    + "AND table_name = ? AND constraint_type IN ('P','U','C')", schema, TABLE)) {
                        total += getDdlLen(conn, "CONSTRAINT", name, schema);
                    }
                    for (String name : queryNames(conn,
                            "SELECT constraint_name FROM all_constraints WHERE owner = ? "
                                    + "AND table_name = ? AND constraint_type = 'R'", schema, TABLE)) {
                        total += getDdlLen(conn, "REF_CONSTRAINT", name, schema);
                    }
                    return total;
                });
                time("step9 trigger names query", () -> queryNames(conn,
                        "SELECT trigger_name FROM all_triggers WHERE owner = ? AND table_name = ?",
                        schema, TABLE).size());
                time("step10 GET_DDL per trigger", () -> getDdlLen(conn, "TRIGGER", TRIGGER, schema));
                time("step11 comment queries (tab+col)", () -> {
                    queryNames(conn, "SELECT comments FROM all_tab_comments "
                            + "WHERE owner = ? AND table_name = ? AND comments IS NOT NULL", schema, TABLE);
                    return queryNames(conn, "SELECT column_name FROM all_col_comments "
                            + "WHERE owner = ? AND table_name = ? AND comments IS NOT NULL", schema, TABLE).size();
                });

                // ---- end-to-end entry points used by the paste dialog ----
                section("paste dialog entry points (single shared connection)");
                time("ddl.printTable (= printTableWithDependencies)",
                        () -> ddl.printTable(conn, TABLE));
                time("ddl.printTableForMigration",
                        () -> ddl.printTableForMigration(conn, TABLE));
                time("TableDdlConverter.convert (native replay)",
                        () -> TableDdlConverter.convert(conn, new OracleDialect(),
                                schema, "ORACLE", "ORACLE", "ORACLE", true,
                                TABLE, TABLE + "_C", false));
                time("meta.getIndexes (schema-wide, old buildIndexDdl)",
                        () -> meta.getIndexes(conn, schema).size());
                time("meta.getTableIndexes (per-table, new buildIndexDdl)",
                        () -> meta.getTableIndexes(conn, schema, TABLE).size());
                time("meta.getPrimaryKeyColumns",
                        () -> meta.getPrimaryKeyColumns(conn, TABLE).size());

                // ---- individual metadata queries used by the convert path ----
                section("metadata queries");
                time("meta.getTableForeignKeys", () -> meta.getTableForeignKeys(conn, TABLE).size());
                time("meta.getColumns", () -> meta.getColumns(conn, TABLE).size());
                time("meta.getTableConstraints", () -> meta.getTableConstraints(conn, TABLE).size());
                time("meta.getTableComment", () -> meta.getTableComment(conn, TABLE));
                time("meta.getTriggers (schema-wide)", () -> meta.getTriggers(conn, schema).size());

                // ---- raw DBMS_METADATA probes ----
                section("raw DBMS_METADATA probes");
                time("transform block (SET_TRANSFORM_PARAM x4)", () -> {
                    execPlSql(conn, "BEGIN "
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'STORAGE',FALSE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'TABLESPACE',FALSE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'SEGMENT_ATTRIBUTES',FALSE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'SQLTERMINATOR',TRUE);"
                            + "END;");
                    return null;
                });
                time("constraint flags block (CONSTRAINTS/REF)", () -> {
                    execPlSql(conn, "BEGIN "
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'CONSTRAINTS',FALSE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'REF_CONSTRAINTS',FALSE);"
                            + "END;");
                    return null;
                });
                time("GET_DDL(TABLE) 1st", () -> getDdlLen(conn, "TABLE", TABLE, schema));
                time("GET_DDL(TABLE) 2nd", () -> getDdlLen(conn, "TABLE", TABLE, schema));
                time("GET_DDL(TABLE) 3rd", () -> getDdlLen(conn, "TABLE", TABLE, schema));
                time("GET_DDL(INDEX) x1", () -> getDdlLen(conn, "INDEX", "IDX_TEST_ALL_TYPE_PARENT", schema));
                time("GET_DDL(TRIGGER) x1", () -> getDdlLen(conn, "TRIGGER", TRIGGER, schema));

                // ---- upper() vs exact-match probes (migration/paste hot queries) ----
                section("upper() vs exact match");
                String columnsBase = "SELECT COUNT(*) FROM all_tab_cols c "
                        + "left join all_col_comments cc on cc.owner = c.owner "
                        + "and cc.table_name = c.table_name and cc.column_name = c.column_name "
                        + "left join (select acc.owner, acc.table_name, acc.column_name "
                        + "from all_cons_columns acc join all_constraints ac "
                        + "on ac.owner = acc.owner and ac.table_name = acc.table_name "
                        + "and ac.constraint_name = acc.constraint_name "
                        + "where ac.constraint_type = 'P') pk "
                        + "on pk.owner = c.owner and pk.table_name = c.table_name "
                        + "and pk.column_name = c.column_name ";
                time("columns query upper()", () -> queryNames(conn, columnsBase
                        + "where upper(c.owner) = upper(?) and upper(c.table_name) = upper(?) "
                        + "and c.hidden_column = 'NO'", schema, TABLE).size());
                time("columns query exact", () -> queryNames(conn, columnsBase
                        + "where c.owner = ? and c.table_name = ? "
                        + "and c.hidden_column = 'NO'", schema, TABLE).size());
                String ukBase = "select c.constraint_name, cc.column_name, cc.position "
                        + "from all_constraints c left join all_cons_columns cc "
                        + "on cc.owner = c.owner and cc.constraint_name = c.constraint_name ";
                time("unique constraints upper()", () -> queryNames(conn, ukBase
                        + "where upper(c.owner) = upper(?) and upper(c.table_name) = upper(?) "
                        + "and c.constraint_type = 'U'", schema, TABLE).size());
                time("unique constraints exact", () -> queryNames(conn, ukBase
                        + "where c.owner = ? and c.table_name = ? "
                        + "and c.constraint_type = 'U'", schema, TABLE).size());
                String fkBase = "select c.constraint_name from all_constraints c "
                        + "join all_constraints r on r.owner = c.r_owner "
                        + "and r.constraint_name = c.r_constraint_name "
                        + "join all_cons_columns cc on cc.owner = c.owner "
                        + "and cc.constraint_name = c.constraint_name "
                        + "join all_cons_columns rcc on rcc.owner = r.owner "
                        + "and rcc.constraint_name = r.constraint_name "
                        + "and rcc.position = cc.position ";
                time("fk query upper()", () -> queryNames(conn, fkBase
                        + "where upper(c.owner) = upper(?) and c.table_name = ? "
                        + "and c.constraint_type = 'R' and c.status = 'ENABLED'", schema, TABLE).size());
                time("fk query exact", () -> queryNames(conn, fkBase
                        + "where c.owner = ? and c.table_name = ? "
                        + "and c.constraint_type = 'R' and c.status = 'ENABLED'", schema, TABLE).size());
                time("index names query current (all_objects)",
                        () -> queryNames(conn,
                                "SELECT i.object_name FROM all_objects i WHERE i.owner = ? "
                                        + "AND i.object_type = 'INDEX' AND i.secondary = 'N' "
                                        + "AND EXISTS (SELECT 1 FROM all_indexes ai "
                                        + "WHERE ai.owner = i.owner AND ai.index_name = i.object_name "
                                        + "AND ai.table_owner = ? AND ai.table_name = ?) "
                                        + "AND NOT EXISTS (SELECT 1 FROM all_constraints c "
                                        + "WHERE c.owner = i.owner AND c.index_name = i.object_name "
                                        + "AND c.index_name IS NOT NULL)",
                                schema, schema, TABLE).size());
                time("index names query new (all_indexes direct)",
                        () -> queryNames(conn,
                                "SELECT i.index_name FROM all_indexes i "
                                        + "WHERE i.table_owner = ? AND i.table_name = ? "
                                        + "AND i.generated = 'N' "
                                        + "AND NOT EXISTS (SELECT 1 FROM all_constraints c "
                                        + "WHERE c.owner = i.owner AND c.index_name = i.index_name "
                                        + "AND c.index_name IS NOT NULL)",
                                schema, TABLE).size());
                time("per-table index list query (buildIndexDdl alt)",
                        () -> queryNames(conn,
                                "SELECT i.index_name FROM all_indexes i "
                                        + "WHERE i.table_owner = ? AND i.table_name = ? "
                                        + "AND i.generated = 'N' "
                                        + "AND NOT EXISTS (SELECT 1 FROM all_objects o "
                                        + "WHERE o.owner = i.owner AND o.object_name = i.index_name "
                                        + "AND o.object_type = 'INDEX' AND o.generated = 'Y') "
                                        + "AND NOT EXISTS (SELECT 1 FROM all_constraints c "
                                        + "WHERE c.owner = i.owner AND c.index_name = i.index_name "
                                        + "AND c.constraint_type IN ('P', 'U'))",
                                schema, TABLE).size());

                section("join-filtered + exact variants");
                time("columns query optimized", () -> queryNames(conn,
                        "SELECT COUNT(*) FROM all_tab_cols c "
                                + "left join all_col_comments cc on cc.owner = c.owner "
                                + "and cc.table_name = c.table_name and cc.column_name = c.column_name "
                                + "left join (select acc.owner, acc.table_name, acc.column_name "
                                + "from all_cons_columns acc join all_constraints ac "
                                + "on ac.owner = acc.owner and ac.table_name = acc.table_name "
                                + "and ac.constraint_name = acc.constraint_name "
                                + "where ac.constraint_type = 'P' "
                                + "and acc.owner = ? and acc.table_name = ?) pk "
                                + "on pk.owner = c.owner and pk.table_name = c.table_name "
                                + "and pk.column_name = c.column_name "
                                + "where c.owner = ? and c.table_name = ? and c.hidden_column = 'NO'",
                        schema, TABLE, schema, TABLE).size());
                time("unique constraints optimized", () -> queryNames(conn,
                        "select c.constraint_name, cc.column_name, cc.position "
                                + "from all_constraints c left join all_cons_columns cc "
                                + "on cc.owner = c.owner and cc.constraint_name = c.constraint_name "
                                + "and cc.table_name = c.table_name "
                                + "where c.owner = ? and c.table_name = ? and c.constraint_type = 'U'",
                        schema, TABLE).size());
                time("fk query optimized", () -> queryNames(conn,
                        "select c.constraint_name from all_constraints c "
                                + "join all_constraints r on r.owner = c.r_owner "
                                + "and r.constraint_name = c.r_constraint_name "
                                + "join all_cons_columns cc on cc.owner = c.owner "
                                + "and cc.constraint_name = c.constraint_name "
                                + "and cc.table_name = c.table_name "
                                + "join all_cons_columns rcc on rcc.owner = r.owner "
                                + "and rcc.constraint_name = r.constraint_name "
                                + "and rcc.table_name = r.table_name "
                                + "and rcc.position = cc.position "
                                + "where c.owner = ? and c.table_name = ? "
                                + "and c.constraint_type = 'R' and c.status = 'ENABLED'",
                        schema, TABLE).size());

                // ---- production-like paste flow: 3 separate connections ----
                section("paste flow simulation (production: 3 connections)");
                OracleDialect platform = new OracleDialect();
                time("TOTAL 3-connection flow", () -> {
                    try (Connection c1 = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
                        time("  conn1 + printTableWithDependencies", () ->
                                platform.ddl().printTableWithDependencies(c1, TABLE));
                    }
                    try (Connection c2 = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
                        time("  conn2 + TableDdlConverter.convert", () ->
                                TableDdlConverter.convert(c2, platform,
                                        c2.getSchema(), "ORACLE", "ORACLE", "ORACLE", true,
                                        TABLE, TABLE + "_C", false));
                    }
                    try (Connection c3 = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
                        time("  conn3 + getTableIndexes + getPrimaryKeyColumns", () -> {
                            OracleMetadataRepository m = new OracleMetadataRepository();
                            return m.getTableIndexes(c3, c3.getSchema(), TABLE).size()
                                    + m.getPrimaryKeyColumns(c3, TABLE).size();
                        });
                    }
                    return null;
                });

                section("single-connection alternative (new production path)");
                time("TOTAL 1-connection flow", () -> {
                    try (Connection c = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
                        OracleMetadataRepository m = new OracleMetadataRepository();
                        platform.ddl().printTableWithDependencies(c, TABLE);
                        TableDdlConverter.convert(c, platform, c.getSchema(),
                                "ORACLE", "ORACLE", "ORACLE", true, TABLE, TABLE + "_C", false);
                        return m.getTableIndexes(c, c.getSchema(), TABLE).size()
                                + m.getPrimaryKeyColumns(c, TABLE).size();
                    }
                });
                System.out.println("[DONE]");
            } finally {
                dropTrigger(conn);
                OracleFullTypeFixture.cleanup(conn);
            }
        }
    }

    private static void section(String title) {
        System.out.println("---- " + title + " ----");
    }

    private static void createTrigger(Connection conn) throws SQLException {
        OracleFullTypeFixture.execute(conn,
                "CREATE OR REPLACE TRIGGER " + TRIGGER
                        + " BEFORE INSERT ON " + TABLE + " FOR EACH ROW BEGIN NULL; END;");
    }

    private static void dropTrigger(Connection conn) {
        try {
            OracleFullTypeFixture.execute(conn, "DROP TRIGGER " + TRIGGER);
        } catch (SQLException ignored) {
        }
    }

    private static void execPlSql(Connection conn, String sql) throws SQLException {
        try (var stmt = conn.createStatement()) {
            stmt.execute(sql);
        }
    }

    private static int getDdlLen(Connection conn, String type, String name, String schema)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT DBMS_METADATA.GET_DDL(?, ?, ?) FROM dual")) {
            ps.setString(1, type);
            ps.setString(2, name);
            ps.setString(3, schema);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return 0;
                }
                String s = rs.getString(1);
                return s == null ? 0 : s.length();
            }
        }
    }

    private static List<String> queryNames(Connection conn, String sql, String... binds)
            throws SQLException {
        List<String> names = new java.util.ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < binds.length; i++) {
                ps.setString(i + 1, binds[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
        }
        return names;
    }

    private static Object time(String label, TimedCall call) {
        long start = System.nanoTime();
        try {
            Object result = call.run();
            System.out.printf("[TIME] %-52s %9.1f ms%n", label, (System.nanoTime() - start) / 1e6);
            return result;
        } catch (Exception e) {
            System.out.printf("[FAIL] %-52s %9.1f ms  %s%n", label,
                    (System.nanoTime() - start) / 1e6, e.getMessage());
            return null;
        }
    }

    private static void time(String label, long startNanos) {
        System.out.printf("[TIME] %-52s %9.1f ms%n", label, (System.nanoTime() - startNanos) / 1e6);
    }
}
