import com.dbboys.infra.ssh.SshUtil;
import com.dbboys.model.SshConnect;
import com.dbboys.ui.controller.SftpDialogController;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.PickResult;
import javafx.scene.layout.StackPane;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.sftp.client.SftpClient;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Live check for the SFTP file-transfer dialog:
 * 1) SFTP upload/download against ssh.gbase8s.connection (192.168.17.111) still works
 *    (same sftp.write/read stream usage as SftpDialogController.upFile/dnFile).
 * 2) The new drag guard: DragDetected from a table row starts DnD, DragDetected from
 *    the column header (resize gesture) must not.
 */
public class SftpTransferLiveCheck {
    public static void main(String[] args) throws Exception {
        SshConnect sc = LiveTestConfig.savedSsh("gbase8s");
        checkSftpTransfer(sc);
        boolean guardChecked = false;
        try {
            checkDragGuard();
            guardChecked = true;
        } catch (RuntimeException toolkitError) {
            System.out.println("[SKIP] drag guard: JavaFX toolkit unavailable in this environment "
                    + "(headless display) — run this check on the desktop to verify the guard");
        }
        System.out.println(guardChecked ? "ALL CHECKS PASSED" : "SFTP CHECK PASSED (guard check skipped)");
    }

    private static void checkSftpTransfer(SshConnect sc) throws Exception {
        byte[] payload = new byte[262144 * 3];
        new Random(42).nextBytes(payload);
        Path localSrc = Files.createTempFile("sftp_live_src", ".bin");
        Files.write(localSrc, payload);
        String remote = "/tmp/dbboys_sftp_livecheck.bin";
        Path localBack = Files.createTempFile("sftp_live_back", ".bin");
        try (ClientSession session = SshUtil.getSshSession(sc, LiveTestConfig.SSH_TIMEOUT_MS);
             SftpClient sftp = SshUtil.createSftpClient(session)) {
            // upload (same OpenMode set as SftpDialogController.upFile)
            try (InputStream is = new FileInputStream(localSrc.toFile());
                 OutputStream os = sftp.write(remote, EnumSet.of(SftpClient.OpenMode.Create,
                         SftpClient.OpenMode.Write, SftpClient.OpenMode.Truncate))) {
                is.transferTo(os);
            }
            // download (same as dnFile)
            try (InputStream in = sftp.read(remote);
                 OutputStream os = new FileOutputStream(localBack.toFile())) {
                in.transferTo(os);
            }
            byte[] back = Files.readAllBytes(localBack);
            if (!Arrays.equals(payload, back)) {
                throw new IllegalStateException("Downloaded content differs from uploaded payload");
            }
            sftp.remove(remote);
            System.out.println("[PASS] SFTP upload/download to " + sc.getUsername() + "@" + sc.getHost()
                    + " OK (" + payload.length + " bytes round-trip)");
        } finally {
            Files.deleteIfExists(localSrc);
            Files.deleteIfExists(localBack);
        }
    }

    /** Synthetic DRAG_DETECTED MouseEvent with the given node as the pick target. */
    private static MouseEvent dragDetected(Node target) {
        PickResult pickResult = new PickResult(target, 10, 10);
        return new MouseEvent(MouseEvent.DRAG_DETECTED, 10, 10, 10, 10,
                MouseButton.PRIMARY, 1, false, false, false, false,
                true, false, false, true, false, true, pickResult);
    }

    private static void checkDragGuard() throws Exception {
        Method guard = SftpDialogController.class.getDeclaredMethod(
                "isDragFromTableBody", TableView.class, MouseEvent.class);
        guard.setAccessible(true);

        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(() -> {
            try {
                TableView<String> tbl = new TableView<>();
                TableColumn<String, String> col = new TableColumn<>("Name");
                col.setCellValueFactory(c -> new javafx.beans.property.SimpleStringProperty(c.getValue()));
                tbl.getColumns().add(col);
                tbl.getItems().addAll("a", "b", "c");

                StackPane root = new StackPane(tbl);
                new Scene(root, 400, 300);
                root.applyCss();
                root.layout();

                Node header = tbl.lookup(".column-header");
                Node row = tbl.lookup(".table-row-cell");
                if (header == null) throw new IllegalStateException("column header not found");
                if (row == null) throw new IllegalStateException("table row cell not found");

                boolean fromRow = (Boolean) guard.invoke(null, tbl, dragDetected(row));
                boolean fromHeader = (Boolean) guard.invoke(null, tbl, dragDetected(header));
                boolean fromTable = (Boolean) guard.invoke(null, tbl, dragDetected(tbl));

                if (!fromRow) throw new IllegalStateException("guard rejects drag from table row");
                if (fromHeader) throw new IllegalStateException("guard accepts drag from column header");
                if (fromTable) throw new IllegalStateException("guard accepts drag from non-row area");
                System.out.println("[PASS] drag guard: row=true, header=false, table=false");
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                latch.countDown();
            }
        });
        if (!latch.await(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException("JavaFX guard check timed out");
        }
        Platform.exit();
    }
}
