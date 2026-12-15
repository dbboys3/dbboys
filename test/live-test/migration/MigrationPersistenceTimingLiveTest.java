import org.json.JSONObject;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.MigrationTask;
import com.dbboys.model.MigrationRunItem;
import javafx.beans.value.ChangeListener;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Measures the synchronous SQLite detail-row write used after the migration
 * dialog closes. The in-memory database avoids touching the application's
 * persisted migration tasks.
 */
public final class MigrationPersistenceTimingLiveTest {
    private MigrationPersistenceTimingLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        int rows = args.length == 0 ? 3528 : Integer.parseInt(args[0]);
        List<MigrationObjectRef> refs = new ArrayList<>(rows);
        for (int i = 0; i < rows; i++) {
            refs.add(new MigrationObjectRef(null, "testdb",
                    i % 7 == 0 ? MigrationObjectRef.Kind.INDEX : MigrationObjectRef.Kind.TABLE,
                    "OBJECT_" + i, null, i % 7 == 0 ? "TABLE_" + (i / 7) : null));
        }
        long jsonStart = System.nanoTime();
        MigrationTask task = new MigrationTask();
        task.setObjectRefs(refs);
        task.setPendingDetailObjects(refs);
        System.out.printf("Migration task JSON: %,d refs, %,d chars in %.1f ms%n",
                rows, task.getObjectsJson().length(),
                TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - jsonStart) / 1_000.0);
        long uiStart = System.nanoTime();
        List<MigrationRunItem> runItems = new ArrayList<>(rows);
        for (MigrationObjectRef ref : refs) {
            runItems.add(new MigrationRunItem(ref));
        }
        System.out.printf("Migration UI row models: %,d items in %.1f ms%n",
                rows, TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - uiStart) / 1_000.0);
        ObservableList<MigrationRunItem> observableItems = FXCollections.observableArrayList();
        ChangeListener<MigrationRunItem.Status> statusListener = (obs, oldStatus, newStatus) -> {
        };
        observableItems.addListener((javafx.collections.ListChangeListener.Change<
                ? extends MigrationRunItem> change) -> {
            while (change.next()) {
                for (MigrationRunItem removed : change.getRemoved()) {
                    removed.statusProperty().removeListener(statusListener);
                }
                for (MigrationRunItem added : change.getAddedSubList()) {
                    added.statusProperty().addListener(statusListener);
                }
            }
        });
        long setAllStart = System.nanoTime();
        observableItems.setAll(runItems);
        System.out.printf("Migration UI setAll + listeners: %,d items in %.1f ms%n",
                rows, TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - setAllStart) / 1_000.0);

        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (var statement = conn.createStatement()) {
                statement.executeUpdate("""
                        CREATE TABLE t_migration_task_run_item(
                          c_id INTEGER PRIMARY KEY AUTOINCREMENT,
                          c_task_id INTEGER,
                          c_kind VARCHAR(20),
                          c_name VARCHAR(500),
                          c_status VARCHAR(20),
                          c_start_time VARCHAR(20),
                          c_end_time VARCHAR(20),
                          c_source_rows INTEGER,
                          c_target_rows INTEGER,
                          c_speed INTEGER,
                          c_elapsed INTEGER,
                          c_progress REAL,
                          c_error VARCHAR(3200),
                          c_error_sql VARCHAR(3200),
                          c_checksum VARCHAR(100),
                          c_info VARCHAR(3200))
                        """);
            }
            String sql = "INSERT INTO t_migration_task_run_item (c_task_id, c_kind, c_name, c_status, "
                    + "c_start_time, c_end_time, c_source_rows, c_target_rows, c_speed, c_elapsed, c_progress, "
                    + "c_error, c_error_sql, c_checksum, c_info) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
            long start = System.nanoTime();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < rows; i++) {
                    ps.setInt(1, 1);
                    ps.setString(2, i % 7 == 0 ? "INDEX" : "TABLE");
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
                    ps.setString(15, new JSONObject().put("parent", "TABLE_" + (i / 7)).toString());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            System.out.printf("SQLite detail persistence: %,d rows in %.1f ms%n",
                    rows, TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start) / 1_000.0);
        }
    }
}
