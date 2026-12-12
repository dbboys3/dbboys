import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.dialect.dameng.DamengDialect;
import com.dbboys.dialect.dameng.DamengDdlRepository;
import com.dbboys.dialect.dameng.DamengMetadataRepository;
import com.dbboys.model.Connect;
import com.dbboys.service.ddl.TableDdlConverter;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Dameng counterpart of {@code OracleTableStructureTimingLiveTest}: times the
 * table-structure fetch path (copy/paste + migration) on
 * {@code db.dameng.connection}. Creates a small fixture and drops it at the end.
 */
public final class DamengTableStructureTimingLiveTest {

    private static final String PARENT = "TEST_TIMING_PARENT";
    private static final String TABLE = "TEST_TIMING_TABLE";
    private static final String INDEX = "IDX_TEST_TIMING_PARENT";
    private static final String TRIGGER = "TRG_TEST_TIMING_BI";

    private DamengTableStructureTimingLiveTest() {
    }

    private interface TimedCall {
        Object run() throws Exception;
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        Connect source = new Connect(LiveTestConfig.savedConnection("dameng"));

        long t0 = System.nanoTime();
        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
            time("open connection + sessionInit", t0);
            conn.setAutoCommit(true);
            cleanup(conn);
            setup(conn);
            try {
                String schema = conn.getSchema();
                System.out.println("[INFO] schema=" + schema + ", table=" + TABLE);
                DamengDialect platform = new DamengDialect();
                DamengDdlRepository ddl = new DamengDdlRepository();
                DamengMetadataRepository meta = new DamengMetadataRepository();

                section("entry points");
                time("ddl.printTableWithDependencies",
                        () -> ddl.printTableWithDependencies(conn, TABLE).length());
                time("ddl.printTableForMigration",
                        () -> ddl.printTableForMigration(conn, TABLE).length());
                time("TableDdlConverter.convert (native replay)",
                        () -> TableDdlConverter.convert(conn, platform,
                                schema, "DAMENG", "DAMENG", "DAMENG", true,
                                TABLE, TABLE + "_C", false).script().length());
                time("meta.getIndexes (schema-wide, old buildIndexDdl)",
                        () -> meta.getIndexes(conn, schema).size());
                time("meta.getTableIndexes (per-table, new buildIndexDdl)",
                        () -> meta.getTableIndexes(conn, schema, TABLE).size());
                time("meta.getColumns", () -> meta.getColumns(conn, TABLE).size());
                time("meta.getTableConstraints", () -> meta.getTableConstraints(conn, TABLE).size());
                time("meta.getTableForeignKeys", () -> meta.getTableForeignKeys(conn, TABLE).size());
                time("meta.getPrimaryKeyColumns", () -> meta.getPrimaryKeyColumns(conn, TABLE).size());
                time("meta.getTableComment", () -> meta.getTableComment(conn, TABLE));

                section("transform roundtrips: current per-param vs batched");
                time("6x setTransformParam (current style)", () -> {
                    for (String p : new String[]{"STORAGE", "TABLESPACE", "SEGMENT_ATTRIBUTES",
                            "SQLTERMINATOR", "CONSTRAINTS", "REF_CONSTRAINTS"}) {
                        exec(conn, "BEGIN DBMS_METADATA.SET_TRANSFORM_PARAM("
                                + "DBMS_METADATA.SESSION_TRANSFORM,'" + p + "',FALSE); END;");
                    }
                    return null;
                });
                time("1x batched transform block", () -> {
                    exec(conn, "BEGIN "
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'STORAGE',FALSE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'TABLESPACE',FALSE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'SEGMENT_ATTRIBUTES',FALSE);"
                            + "DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'SQLTERMINATOR',TRUE);"
                            + "END;");
                    return null;
                });

                section("paste flow simulation");
                time("TOTAL old style (3 connections + schema-wide indexes)", () -> {
                    try (Connection c1 = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
                        platform.ddl().printTableWithDependencies(c1, TABLE);
                    }
                    try (Connection c2 = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
                        TableDdlConverter.convert(c2, platform, c2.getSchema(),
                                "DAMENG", "DAMENG", "DAMENG", true, TABLE, TABLE + "_C", false);
                    }
                    try (Connection c3 = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
                        DamengMetadataRepository m = new DamengMetadataRepository();
                        m.getIndexes(c3, c3.getSchema());
                        m.getPrimaryKeyColumns(c3, TABLE);
                    }
                    return null;
                });
                time("TOTAL new style (1 connection + per-table indexes)", () -> {
                    try (Connection c = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
                        DamengMetadataRepository m = new DamengMetadataRepository();
                        platform.ddl().printTableWithDependencies(c, TABLE);
                        TableDdlConverter.convert(c, platform, c.getSchema(),
                                "DAMENG", "DAMENG", "DAMENG", true, TABLE, TABLE + "_C", false);
                        m.getTableIndexes(c, c.getSchema(), TABLE);
                        m.getPrimaryKeyColumns(c, TABLE);
                    }
                    return null;
                });
                System.out.println("[DONE]");
            } finally {
                cleanup(conn);
            }
        }
    }

    private static void setup(Connection conn) throws SQLException {
        exec(conn, "CREATE TABLE " + PARENT
                + " (ID INT PRIMARY KEY, P_NAME VARCHAR(32) NOT NULL)");
        exec(conn, "CREATE TABLE " + TABLE + " ("
                + "ID INT, T_NUM DECIMAL(18,4) DEFAULT 99999.9999,"
                + " T_VARCHAR VARCHAR(64) DEFAULT 'def' NOT NULL,"
                + " T_DATE DATE DEFAULT SYSDATE, T_CLOB CLOB,"
                + " UNIQUE_CODE VARCHAR(32) NOT NULL, PARENT_ID INT,"
                + " CONSTRAINT PK_TEST_TIMING PRIMARY KEY (ID),"
                + " CONSTRAINT UQ_TEST_TIMING_CODE UNIQUE (UNIQUE_CODE),"
                + " CONSTRAINT CK_TEST_TIMING_NUM CHECK (T_NUM >= 0),"
                + " CONSTRAINT FK_TEST_TIMING_PARENT FOREIGN KEY (PARENT_ID)"
                + " REFERENCES " + PARENT + "(ID))");
        exec(conn, "CREATE INDEX " + INDEX + " ON " + TABLE + "(PARENT_ID)");
        exec(conn, "COMMENT ON TABLE " + TABLE + " IS 'dm timing fixture'");
        exec(conn, "COMMENT ON COLUMN " + TABLE + ".UNIQUE_CODE IS 'business code'");
        exec(conn, "CREATE OR REPLACE TRIGGER " + TRIGGER
                + " BEFORE INSERT ON " + TABLE + " FOR EACH ROW BEGIN NULL; END;");
    }

    private static void cleanup(Connection conn) {
        drop(conn, "DROP TRIGGER " + TRIGGER);
        drop(conn, "DROP TABLE " + TABLE + " CASCADE");
        drop(conn, "DROP TABLE " + PARENT + " CASCADE");
    }

    private static void drop(Connection conn, String sql) {
        try {
            exec(conn, sql);
        } catch (SQLException ignored) {
        }
    }

    private static void exec(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    @SuppressWarnings("unused")
    private static List<String> queryNames(Connection conn, String sql, String... binds)
            throws SQLException {
        List<String> names = new ArrayList<>();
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

    private static void section(String title) {
        System.out.println("---- " + title + " ----");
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
