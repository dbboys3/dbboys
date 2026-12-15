import com.dbboys.app.AppContext;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.MigrationTask;
import com.dbboys.ui.component.CustomMigrationTaskTab;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Measures the actual JavaFX detail-table refresh with thousands of rows.
 * The window is transparent and closes immediately after the measured pulse.
 */
public final class MigrationDetailRefreshFxLiveTest {
    private MigrationDetailRefreshFxLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        int rows = args.length == 0 ? 3528 : Integer.parseInt(args[0]);
        AppContext.init();
        CountDownLatch finished = new CountDownLatch(1);
        Platform.startup(() -> Platform.runLater(() -> {
            MigrationTask task = new MigrationTask();
            task.setId(-1);
            task.setName("refresh-timing");
            task.setSourceDatabase("testdb");
            task.setTargetDatabase("target");
            CustomMigrationTaskTab tab = new CustomMigrationTaskTab(task);
            Stage stage = new Stage();
            stage.setOpacity(0);
            stage.setScene(new Scene(new javafx.scene.layout.StackPane(tab.getContent()), 1000, 600));
            stage.show();

            List<MigrationObjectRef> refs = new ArrayList<>(rows);
            for (int i = 0; i < rows; i++) {
                boolean index = i % 7 == 0;
                refs.add(new MigrationObjectRef("testdb", null,
                        index ? MigrationObjectRef.Kind.INDEX : MigrationObjectRef.Kind.TABLE,
                        "OBJECT_" + i, null, index ? "TABLE_" + (i / 7) : null));
            }
            long started = System.nanoTime();
            tab.refreshAfterEdit(refs);
            double methodMs = elapsedMs(started);
            Platform.runLater(() -> Platform.runLater(() -> {
                double pulseMs = elapsedMs(started);
                System.out.printf("FX refresh %,d rows: method=%.1f ms, through pulse=%.1f ms%n",
                        rows, methodMs, pulseMs);
                stage.close();
                finished.countDown();
            }));
        }));
        if (!finished.await(60, TimeUnit.SECONDS)) {
            throw new IllegalStateException("FX refresh timing timed out");
        }
        Platform.exit();
    }

    private static double elapsedMs(long start) {
        return TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start) / 1_000.0;
    }
}
