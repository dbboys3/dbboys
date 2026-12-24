import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.SqlModeCapability;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.core.TransactionSqlSupport;
import com.dbboys.model.Connect;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Live verification of manual-commit tracking, DDL implicit-commit capabilities,
 * and the button execution path (Statement.execute("commit"/"rollback")).
 *
 * <p>Each scenario cleans up its uniquely named fixture tables. Exits non-zero on failure.</p>
 */
public final class TransactionDdlLiveTest {
    private static int passed;
    private static int failed;
    private static final List<String> failures = new ArrayList<>();

    private TransactionDdlLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 7).toUpperCase();
        ConnectionServiceImpl cs = new ConnectionServiceImpl();

        runConnection(cs, "oracle", suffix + "A", null);
        runConnection(cs, "mysql", suffix + "M", null);
        runConnection(cs, "dameng", suffix + "D", null);
        runConnection(cs, "kingbase", suffix + "K", null);
        runConnection(cs, "gbase8c", suffix + "C", null);
        for (String mode : List.of("gbase", "oracle", "mysql")) {
            runConnection(cs, "gbase8s", suffix + "G" + mode.charAt(0), "sqlmode=" + mode);
        }

        System.out.println("\n========================================");
        System.out.println("Live transaction/DDL checks passed: " + passed + ", failed: " + failed);
        for (String failure : failures) {
            System.out.println("  FAIL: " + failure);
        }
        System.out.println("========================================");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void runConnection(ConnectionServiceImpl cs, String logicalName,
                                      String suffix, String forcedSqlMode) {
        String label = logicalName + (forcedSqlMode != null ? "(" + forcedSqlMode + ")" : "");
        System.out.println("\n########## " + label + " ##########");
        try {
            Connect connect = new Connect(LiveTestConfig.savedConnection(logicalName));
            try (Connection conn = cs.getConnectionWithSessionInit(connect)) {
                SqlexeRepository repo = DatabasePlatformResolver.getInstance().sqlexe(connect);
                if ("GBASE 8S".equalsIgnoreCase(connect.getDbtype())) {
                    try {
                        repo.setDatabase(conn, "gbasedb");
                    } catch (SQLException e) {
                        repo.setDatabase(conn, "testdb");
                    }
                    if (forcedSqlMode != null && repo instanceof SqlModeCapability smc) {
                        smc.changeSqlMode(conn, forcedSqlMode);
                    }
                }
                String sqlMode = null;
                if (repo instanceof SqlModeCapability smc) {
                    try {
                        sqlMode = smc.currentSqlMode(conn);
                    } catch (Exception e) {
                        System.out.println("[INFO] currentSqlMode probe skipped: " + e.getMessage());
                    }
                }
                boolean repoAutoDdl = autoCommitsDdl(repo, sqlMode);
                System.out.println("[INFO] sqlMode=" + sqlMode + ", repoAutoCommitsDdl=" + repoAutoDdl
                        + ", product=" + conn.getMetaData().getDatabaseProductName());

                String baseTable = "BTX" + suffix;
                List<String> extraTables = List.of(
                        baseTable + "M", baseTable + "C", baseTable + "D");
                resetAndDrop(conn, baseTable, extraTables);
                try {
                    execute(conn, "CREATE TABLE " + baseTable + " (id INT NOT NULL PRIMARY KEY, v VARCHAR(32))");
                    execute(conn, "INSERT INTO " + baseTable + " (id, v) VALUES (1, 'base')");
                    execute(conn, "CREATE TABLE " + baseTable + "M (id INT NOT NULL PRIMARY KEY, v VARCHAR(32))");
                    execute(conn, "INSERT INTO " + baseTable + "M (id, v) VALUES (1, 'base')");
                    conn.setAutoCommit(true);

                    boolean allowExplicitBegin = supportsExplicitBeginInAuto(conn, sqlMode);
                    testButtonCommitRollbackSql(conn, baseTable, label, allowExplicitBegin);
                    testDdlCapabilityMatchesReality(conn, baseTable, repoAutoDdl, label, "CREATE");
                    testDdlCapabilityMatchesReality(conn, baseTable, repoAutoDdl, label, "DROP");
                    testDdlCapabilityMatchesReality(conn, baseTable, repoAutoDdl, label, "TRUNCATE");
                    testFailedDdlKeepsRollbackAvailable(conn, baseTable, repoAutoDdl, label);
                    testTrackerVisibilityConsistency(conn, repoAutoDdl, baseTable, label);
                } finally {
                    cleanup(conn, baseTable, extraTables);
                }
            }
        } catch (Exception e) {
            check(label + " connection/suite execution", false, e.toString());
        }
    }

    private static void testButtonCommitRollbackSql(Connection conn, String table,
                                                    String label, boolean allowExplicitBegin) {
        try {
            conn.setAutoCommit(false);
            execute(conn, "INSERT INTO " + table + " (id, v) VALUES (10, 'btn_rb')");
            executeButtonSql(conn, false);
            boolean rbOk = countId(conn, table, 10) == 0 && !conn.getAutoCommit();

            execute(conn, "INSERT INTO " + table + " (id, v) VALUES (11, 'btn_c')");
            executeButtonSql(conn, true);
            boolean cOk = countId(conn, table, 11) == 1 && !conn.getAutoCommit();
            conn.setAutoCommit(true);
            execute(conn, "DELETE FROM " + table + " WHERE id = 11");
            check(label + " manual mode: SQL COMMIT/ROLLBACK button path",
                    rbOk && cOk, "rbOk=" + rbOk + ", cOk=" + cOk);

            if (allowExplicitBegin) {
                conn.setAutoCommit(true);
                String beginSql = isPostgresFamily(conn) ? "BEGIN" : "BEGIN WORK";
                execute(conn, beginSql);
                execute(conn, "INSERT INTO " + table + " (id, v) VALUES (12, 'explicit_rb')");
                executeButtonSql(conn, false);
                boolean explicitRbOk = countId(conn, table, 12) == 0;

                execute(conn, beginSql);
                execute(conn, "INSERT INTO " + table + " (id, v) VALUES (13, 'explicit_c')");
                executeButtonSql(conn, true);
                boolean explicitCOk = countId(conn, table, 13) == 1;
                execute(conn, "DELETE FROM " + table + " WHERE id = 13");
                check(label + " auto-commit explicit transaction: SQL COMMIT/ROLLBACK button path",
                        explicitRbOk && explicitCOk,
                        "rbOk=" + explicitRbOk + ", cOk=" + explicitCOk);
            }
        } catch (Exception e) {
            check(label + " button SQL scenario", false, e.toString());
        } finally {
            restoreAutoCommit(conn);
        }
    }

    private static void testDdlCapabilityMatchesReality(Connection conn, String baseTable,
                                                       boolean expectedAutoDdl, String label, String kind) {
        String markerTable = baseTable + "M";
        String targetTable = kind.equals("DROP") ? baseTable + "D"
                : kind.equals("CREATE") ? baseTable + "C" : baseTable;
        String checkName = label + " " + kind + " autoCommitsDdl=" + expectedAutoDdl + " matches real DB";
        try {
            restoreAutoCommit(conn);
            if (tableExists(conn, targetTable) && !targetTable.equals(baseTable)) {
                execute(conn, "DROP TABLE " + targetTable);
            }
            execute(conn, "DELETE FROM " + markerTable);
            execute(conn, "INSERT INTO " + markerTable + " (id, v) VALUES (1, 'base')");
            execute(conn, "DELETE FROM " + baseTable);
            execute(conn, "INSERT INTO " + baseTable + " (id, v) VALUES (1, 'before_trunc')");
            if ("DROP".equals(kind)) {
                execute(conn, "CREATE TABLE " + targetTable + " (id INT NOT NULL)");
            }
            // Ensure fixture baseline is committed before opening the manual transaction.
            conn.setAutoCommit(true);

            conn.setAutoCommit(false);
            execute(conn, "INSERT INTO " + markerTable + " (id, v) VALUES (2, 'uncommitted_before_ddl')");

            String ddlSql = switch (kind) {
                case "CREATE" -> "CREATE TABLE " + baseTable + "C (id INT NOT NULL)";
                case "DROP" -> "DROP TABLE " + baseTable + "D";
                default -> "TRUNCATE TABLE " + baseTable;
            };
            execute(conn, ddlSql);
            executeButtonSql(conn, false);

            boolean markerRow2Survived = countId(conn, markerTable, 2) == 1;
            boolean priorDmlCommittedByDdl = markerRow2Survived;
            String extraDetail;
            boolean ddlObjectMatches;
            if ("CREATE".equals(kind)) {
                boolean createdTableSurvived = tableExists(conn, baseTable + "C");
                ddlObjectMatches = createdTableSurvived == expectedAutoDdl;
                extraDetail = "createdTableSurvivedRollback=" + createdTableSurvived;
            } else if ("DROP".equals(kind)) {
                boolean droppedTableRestored = tableExists(conn, baseTable + "D");
                ddlObjectMatches = droppedTableRestored != expectedAutoDdl;
                extraDetail = "droppedTableRestoredByRollback=" + droppedTableRestored;
            } else {
                int baseRowsAfterRollback = countId(conn, baseTable, 1);
                ddlObjectMatches = baseRowsAfterRollback == (expectedAutoDdl ? 0 : 1);
                extraDetail = "truncatedRowRestoredByRollback=" + (baseRowsAfterRollback == 1);
            }
            check(checkName, priorDmlCommittedByDdl == expectedAutoDdl && ddlObjectMatches,
                    "priorDmlCommittedByDdl=" + priorDmlCommittedByDdl
                            + " (expected " + expectedAutoDdl + "), " + extraDetail);
        } catch (Exception e) {
            check(checkName, false, "exception: " + e);
        } finally {
            restoreAutoCommit(conn);
            try {
                if (!targetTable.equals(baseTable) && tableExists(conn, targetTable)) {
                    execute(conn, "DROP TABLE " + targetTable);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static void testFailedDdlKeepsRollbackAvailable(Connection conn, String baseTable,
                                                           boolean autoDdl, String label) {
        String[] badDdls = {
            "CREATE TABLE " + baseTable + " (id INT)",
            "CREATE TABLE " + baseTable + " (id INT,,)",
            "DROP TABLE NO_SUCH_TABLE_" + baseTable
        };
        String[] names = {"duplicate-table", "syntax-error", "drop-missing-table"};
        for (int i = 0; i < badDdls.length; i++) {
            int id = 40 + i;
            String checkName = label + " failed DDL (" + names[i] + ") keeps rollback working";
            try {
                restoreAutoCommit(conn);
                execute(conn, "DELETE FROM " + baseTable + " WHERE id >= 40");
                conn.setAutoCommit(false);
                execute(conn, "INSERT INTO " + baseTable + " (id, v) VALUES (" + id + ", 'pre_fail')");
                boolean threw = false;
                try {
                    execute(conn, badDdls[i]);
                } catch (SQLException expected) {
                    threw = true;
                }
                // UI retains pending prompt on failure; user then clicks rollback button.
                String retainedPrompt = "INSERT ... id=" + id + ";\n";
                executeButtonSql(conn, false);
                String promptAfterRollback = TransactionSqlSupport.nextPendingSql(
                        false, autoDdl, retainedPrompt, "rollback");
                int remainingAfterRollback = countId(conn, baseTable, id);
                conn.setAutoCommit(true);
                System.out.println("  [INFO] " + label + " " + names[i]
                        + ": priorDmlCommittedBeforeDdlFailure=" + (remainingAfterRollback == 1));
                check(checkName, threw && promptAfterRollback.isEmpty(),
                        "ddlThrew=" + threw + ", rollbackButtonExecuted=true, buttonsClearedAfterRollback="
                                + promptAfterRollback.isEmpty() + ", priorDmlAlreadyCommitted=" + (remainingAfterRollback == 1));
            } catch (Exception e) {
                check(checkName, false, "exception: " + e);
            }
        }
        restoreAutoCommit(conn);
        try {
            execute(conn, "DELETE FROM " + baseTable + " WHERE id >= 40");
        } catch (Exception ignored) {
        }
    }

    private static void testTrackerVisibilityConsistency(Connection conn, boolean autoDdl,
                                                        String baseTable, String label) {
        try {
            conn.setAutoCommit(false);
            String dml = "INSERT INTO " + baseTable + " (id, v) VALUES (31, 'track')";
            execute(conn, dml);
            String pending = TransactionSqlSupport.nextPendingSql(false, autoDdl, "", dml);
            boolean visibleAfterDml = !pending.isEmpty();
            executeButtonSql(conn, false);
            String afterRollbackText = TransactionSqlSupport.nextPendingSql(
                    false, autoDdl, pending, "rollback");
            boolean rollbackWorked = countId(conn, baseTable, 31) == 0;
            conn.setAutoCommit(true);
            check(label + " UI visibility after manual DML -> buttons visible and rollback hides them",
                    visibleAfterDml && rollbackWorked && afterRollbackText.isEmpty(),
                    "visibleAfterDml=" + visibleAfterDml + ", rollbackWorked=" + rollbackWorked
                            + ", hiddenAfterRollback=" + afterRollbackText.isEmpty());
        } catch (Exception e) {
            check(label + " tracker consistency", false, e.toString());
        } finally {
            restoreAutoCommit(conn);
        }
    }

    private static boolean supportsExplicitBeginInAuto(Connection conn, String sqlMode) throws SQLException {
        if ("sqlmode=oracle".equals(sqlMode)) {
            return false; // GBase 8S Oracle mode rejects BEGIN WORK / START TRANSACTION
        }
        String product = conn.getMetaData().getDatabaseProductName().toLowerCase();
        return !(product.contains("oracle") || product.contains("dameng")
                || product.contains("dm dbms") || product.equals("dm"));
    }

    private static boolean isPostgresFamily(Connection conn) throws SQLException {
        String product = conn.getMetaData().getDatabaseProductName().toLowerCase();
        return product.contains("postgresql") || product.contains("kingbase")
                || product.contains("opengauss") || product.contains("gbase8c")
                || product.contains("postgres");
    }

    private static boolean autoCommitsDdl(SqlexeRepository repo, String sqlMode) {
        if (repo instanceof SqlModeCapability smc) {
            return smc.autoCommitsDdl(sqlMode);
        }
        return repo.autoCommitsDdl();
    }

    private static void executeButtonSql(Connection conn, boolean commit) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(commit ? "commit" : "rollback");
        }
    }

    private static boolean tableExists(Connection conn, String table) {
        try (Statement st = conn.createStatement();
             ResultSet ignored = st.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE 1=0")) {
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    private static int countId(Connection conn, String table, int id) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE id = " + id)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static void execute(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private static void restoreAutoCommit(Connection conn) {
        try {
            if (!conn.getAutoCommit()) {
                try {
                    conn.rollback();
                } catch (Exception ignored) {
                }
            }
            conn.setAutoCommit(true);
        } catch (Exception ignored) {
        }
    }

    private static void resetAndDrop(Connection conn, String table, List<String> others) throws SQLException {
        restoreAutoCommit(conn);
        for (String t : others) {
            if (tableExists(conn, t)) {
                execute(conn, "DROP TABLE " + t);
            }
        }
        if (tableExists(conn, table)) {
            execute(conn, "DROP TABLE " + table);
        }
    }

    private static void cleanup(Connection conn, String baseTable, List<String> others) {
        restoreAutoCommit(conn);
        for (String t : others) {
            try {
                if (tableExists(conn, t)) {
                    execute(conn, "DROP TABLE " + t);
                }
            } catch (Exception e) {
                System.out.println("[WARN] cleanup failed for " + t + ": " + e.getMessage());
            }
        }
        try {
            if (tableExists(conn, baseTable)) {
                execute(conn, "DROP TABLE " + baseTable);
            }
        } catch (Exception e) {
            System.out.println("[WARN] cleanup failed for " + baseTable + ": " + e.getMessage());
        }
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("[PASS] " + name + " | " + detail);
        } else {
            failed++;
            failures.add(name + " (" + detail + ")");
            System.out.println("[FAIL] " + name + " | " + detail);
        }
    }
}
