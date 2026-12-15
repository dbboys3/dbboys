import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.TimeUnit;

/**
 * Measures the real local migration-detail table against a database copy.
 * The measured delete/insert transaction is rolled back.
 */
public final class MigrationLocalDbTimingLiveTest {
    private MigrationLocalDbTimingLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1 || args.length > 2) {
            throw new IllegalArgumentException("database path is required");
        }
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + args[0])) {
            try (Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery("PRAGMA journal_mode")) {
                if (rs.next()) {
                    System.out.println("SQLite journal_mode=" + rs.getString(1));
                }
            }
            try (Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery("PRAGMA synchronous")) {
                if (rs.next()) {
                    System.out.println("SQLite synchronous=" + rs.getInt(1));
                }
            }
            int total;
            int taskCount;
            try (Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery("""
                         SELECT COUNT(*), COUNT(DISTINCT c_task_id)
                         FROM t_migration_task_run_item
                         """)) {
                rs.next();
                total = rs.getInt(1);
                taskCount = rs.getInt(2);
            }

            int largestTaskId = -1;
            int largestCount = 0;
            try (Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery("""
                         SELECT c_task_id, COUNT(*) AS item_count
                         FROM t_migration_task_run_item
                         GROUP BY c_task_id
                         ORDER BY item_count DESC
                         LIMIT 1
                         """)) {
                if (rs.next()) {
                    largestTaskId = rs.getInt(1);
                    largestCount = rs.getInt(2);
                }
            }
            System.out.printf("Local detail table: total=%,d, tasks=%,d, largest=%,d (taskId=%d)%n",
                    total, taskCount, largestCount, largestTaskId);
            if (largestCount == 0) {
                return;
            }

            try (Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery(
                         "EXPLAIN QUERY PLAN DELETE FROM t_migration_task_run_item "
                                 + "WHERE c_task_id=" + largestTaskId)) {
                while (rs.next()) {
                    System.out.println("Delete plan: " + rs.getString("detail"));
                }
            }

            conn.setAutoCommit(false);
            long start = System.nanoTime();
            try (PreparedStatement delete = conn.prepareStatement(
                    "DELETE FROM t_migration_task_run_item WHERE c_task_id=?")) {
                delete.setInt(1, largestTaskId);
                delete.executeUpdate();
            }
            double deleteMs = elapsed(start);

            start = System.nanoTime();
            String sql = "INSERT INTO t_migration_task_run_item (c_task_id, c_kind, c_name, c_status, "
                    + "c_start_time, c_end_time, c_source_rows, c_target_rows, c_speed, c_elapsed, c_progress, "
                    + "c_error, c_error_sql, c_checksum, c_info) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < largestCount; i++) {
                    ps.setInt(1, largestTaskId);
                    ps.setString(2, "TABLE");
                    ps.setString(3, "OBJECT_" + i);
                    ps.setString(4, "PENDING");
                    ps.setString(5, null);
                    ps.setString(6, null);
                    ps.setLong(7, -1);
                    ps.setLong(8, -1);
                    ps.setLong(9, -1);
                    ps.setLong(10, -1);
                    ps.setDouble(11, -1);
                    ps.setString(12, null);
                    ps.setString(13, null);
                    ps.setString(14, null);
                    ps.setString(15, "{}");
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            double insertMs = elapsed(start);
            conn.rollback();
            conn.setAutoCommit(true);
            System.out.printf("Replace in one transaction: delete=%.1f ms, insert=%.1f ms%n",
                    deleteMs, insertMs);

            int autoCommitRows = args.length > 1 ? Integer.parseInt(args[1]) : 100;
            start = System.nanoTime();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < autoCommitRows; i++) {
                    ps.setInt(1, Integer.MAX_VALUE);
                    ps.setString(2, "TABLE");
                    ps.setString(3, "AUTOCOMMIT_" + i);
                    ps.setString(4, "PENDING");
                    ps.setString(5, null);
                    ps.setString(6, null);
                    ps.setLong(7, -1);
                    ps.setLong(8, -1);
                    ps.setLong(9, -1);
                    ps.setLong(10, -1);
                    ps.setDouble(11, -1);
                    ps.setString(12, null);
                    ps.setString(13, null);
                    ps.setString(14, null);
                    ps.setString(15, "{}");
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            double autoCommitMs = elapsed(start);
            System.out.printf("Auto-commit insert: %,d rows in %.1f ms (%.2f ms/row)%n",
                    autoCommitRows, autoCommitMs, autoCommitMs / autoCommitRows);
            try (PreparedStatement delete = conn.prepareStatement(
                    "DELETE FROM t_migration_task_run_item WHERE c_task_id=?")) {
                delete.setInt(1, Integer.MAX_VALUE);
                delete.executeUpdate();
            }
        }
    }

    private static double elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start) / 1_000.0;
    }
}
