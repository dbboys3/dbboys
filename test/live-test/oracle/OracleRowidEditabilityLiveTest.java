import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.dialect.oracle.OracleMetadataRepository;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.Connect;

import java.sql.Connection;
import java.util.List;

/**
 * Reproduces the result-set editability chain on {@code db.oracle.connection} for a
 * dragged-style query {@code SELECT ROWID, t.* FROM <table> t}: prints each step
 * (FROM table parse, PK lookup, column lookup, selected-column expansion) and the
 * final editable verdict, so the breaking step is visible. UI swallows these errors.
 */
public final class OracleRowidEditabilityLiveTest {

    private OracleRowidEditabilityLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        Connect source = new Connect(LiveTestConfig.savedConnection("oracle"));
        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
            conn.setAutoCommit(true);
            OracleFullTypeFixture.setupSource(conn);
            try {
                String schema = conn.getSchema();
                System.out.println("[INFO] session schema=" + schema);
                // 无主键表：只有 ROWID 兜底路径
                OracleFullTypeFixture.execute(conn,
                        "CREATE TABLE NOPK_TAB (A NUMBER(10), B VARCHAR2(32))");
                // 跨模式：另一个用户的表，会话模式仍是当前用户
                try {
                    OracleFullTypeFixture.execute(conn,
                            "CREATE USER PROBE_USER IDENTIFIED BY \"probe_1234\" QUOTA UNLIMITED ON USERS");
                } catch (Exception e) {
                    System.out.println("[INFO] create user skipped: " + e.getMessage());
                }
                OracleFullTypeFixture.execute(conn,
                        "CREATE TABLE PROBE_USER.PROBE_TAB (A NUMBER(10), B VARCHAR2(32))");
                probe(conn, "SELECT ROWID, t.* FROM " + OracleFullTypeFixture.TABLE + " t");
                probe(conn, "SELECT ROWID, t.* FROM NOPK_TAB t");
                probe(conn, "SELECT ROWID, t.* FROM \"PROBE_USER\".\"PROBE_TAB\" t");
                probe(conn, "SELECT ROWID, t.* FROM PROBE_USER.PROBE_TAB t");
                probe(conn, "SELECT ROWID, t.* FROM \"NOPK_TAB\" t");
                dropQuietly(conn, "DROP TABLE PROBE_USER.PROBE_TAB");
                dropQuietly(conn, "DROP USER PROBE_USER CASCADE");
                dropQuietly(conn, "DROP TABLE NOPK_TAB");
            } finally {
                OracleFullTypeFixture.cleanup(conn);
            }
        }
        System.out.println("[DONE]");
    }

    private static void probe(Connection conn, String sql) {
        System.out.println("---- " + sql + " ----");
        OracleMetadataRepository repo = new OracleMetadataRepository();
        String fromTable = SqlParserUtil.getFromTable(sql);
        System.out.println("[STEP] getFromTable = " + fromTable);

        List<String> primaryKeys = null;
        try {
            primaryKeys = repo.getPrimaryKeyColumns(conn, fromTable);
            System.out.println("[STEP] primaryKeys = " + primaryKeys);
        } catch (Exception e) {
            System.out.println("[FAIL] getPrimaryKeyColumns threw: " + e);
        }

        List<String> tableColumns = null;
        try {
            tableColumns = repo.getTableColumnNames(conn, fromTable);
            System.out.println("[STEP] tableColumns(" + tableColumns.size() + ") = "
                    + abbreviate(tableColumns));
        } catch (Exception e) {
            System.out.println("[FAIL] getTableColumnNames threw: " + e);
        }

        List<String> selectedCols = SqlParserUtil.getSelectedCols(sql,
                tableColumns == null ? List.of() : tableColumns.stream()
                        .map(OracleRowidEditabilityLiveTest::normalizeIdentifier).toList());
        System.out.println("[STEP] selectedCols = " + abbreviate(selectedCols));

        // replicate applyPrimaryKeyInfo decisions (Oracle dialect path)
        boolean allPkInSelect = primaryKeys != null && !primaryKeys.isEmpty()
                && primaryKeys.stream().allMatch(pk -> findColumn(selectedCols, pk) >= 0);
        int rowidIdx = -1;
        for (int i = 0; i < selectedCols.size(); i++) {
            String bare = bareColumn(selectedCols.get(i));
            if ("ROWID".equalsIgnoreCase(bare) || "IFX_ROW_ID".equalsIgnoreCase(bare)) {
                rowidIdx = i;
                break;
            }
        }
        System.out.println("[STEP] allPkInSelect=" + allPkInSelect + ", rowidIdx=" + rowidIdx);
        System.out.println("[VERDICT] editable=" + (allPkInSelect || rowidIdx >= 0));
    }

    /** Mirrors ResultSetEditHelper.findSelectedColumnIndexMatchingPk (Oracle: bare column). */
    private static int findColumn(List<String> selectedCols, String pkKey) {
        String pkNorm = pkKey.toLowerCase(java.util.Locale.ROOT);
        for (int i = 0; i < selectedCols.size(); i++) {
            if (bareColumn(selectedCols.get(i)).equals(pkNorm)) {
                return i;
            }
        }
        return -1;
    }

    private static String bareColumn(String col) {
        String s = col == null ? "" : col.trim();
        if (s.startsWith("\"")) {
            return s;
        }
        int idx = s.lastIndexOf('.');
        if (idx > 0 && idx < s.length() - 1) {
            s = s.substring(idx + 1);
        }
        return s.toLowerCase(java.util.Locale.ROOT);
    }

    private static String normalizeIdentifier(String identifier) {
        String normalized = identifier == null ? "" : identifier.trim();
        if (normalized.startsWith("\"") && normalized.endsWith("\"") && normalized.length() >= 2) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static void dropQuietly(Connection conn, String sql) {
        try {
            OracleFullTypeFixture.execute(conn, sql);
        } catch (Exception ignored) {
        }
    }

    private static String abbreviate(List<String> values) {        if (values.size() <= 6) {
            return values.toString();
        }
        return values.subList(0, 6) + "...(" + values.size() + " total)";
    }
}
