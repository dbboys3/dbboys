package com.dbboys.ui.util;

import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import javafx.application.Platform;
import com.dbboys.infra.i18n.I18n;
import javafx.embed.swing.SwingFXUtils;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.scene.Node;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.scene.Parent;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.scene.SnapshotParameters;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.scene.control.TableView;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.scene.image.WritableImage;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.scene.layout.StackPane;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.scene.paint.Color;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.geometry.Rectangle2D;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.scene.transform.Transform;
import com.dbboys.ui.notification.NotificationUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collections;

public class SnapshotUtil {
    private static final Logger log = LogManager.getLogger(SnapshotUtil.class);
    private static final double SNAPSHOT_SCALE = 2.0;
    private static final double TABLE_HEADER_HEIGHT = 21.0;
    private static final double TABLE_FIXED_CELL_SIZE = 21.0;
    private static final String TEMP_FILE_PREFIX = "dbboys_screenshot_";
    private static final String TEMP_FILE_SUFFIX = ".png";

    private SnapshotUtil() {
    }

    public static void copyToClipboard(WritableImage image, StackPane noticePane) {
        try {
            File tempFile = Files.createTempFile(TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX).toFile();
            tempFile.deleteOnExit();

            BufferedImage bufferedImage = SwingFXUtils.fromFXImage(image, null);
            ImageIO.write(bufferedImage, "png", tempFile);

            Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
            clipboard.setContents(new FileListTransferable(tempFile), null);

            NotificationUtil.showNotification(
                    noticePane,
                    I18n.t("snapshot.notice.copied", "截图已保存到临时文件并复制到剪切板")
            );
        } catch (IOException e) {
            log.error("Failed to write snapshot image.", e);
            NotificationUtil.showMainNotification(
                    I18n.t("snapshot.error.write_failed", "截图写入临时文件失败：%s").formatted(e.getMessage())
            );
        }
    }

    /** 后台编码 PNG 并写入文件剪贴板，避免在 FX 线程编码大图卡界面；完成后在 FX 线程执行 onComplete。 */
    public static void copyToClipboardAsync(BufferedImage bufferedImage, StackPane noticePane, Runnable onComplete) {
        AppExecutor.runAsync(() -> {
            boolean ok = true;
            String errorMessage = "";
            try {
                File tempFile = Files.createTempFile(TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX).toFile();
                tempFile.deleteOnExit();
                ImageIO.write(bufferedImage, "png", tempFile);

                Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
                clipboard.setContents(new FileListTransferable(tempFile), null);
            } catch (Exception e) {
                ok = false;
                errorMessage = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                log.error("Failed to write snapshot image.", e);
            }
            boolean success = ok;
            String msg = errorMessage;
            Platform.runLater(() -> {
                try {
                    if (success) {
                        StackPane targetPane = noticePane != null ? noticePane : AppState.getNoticePane();
                        if (targetPane != null) {
                            NotificationUtil.showNotification(
                                    targetPane,
                                    I18n.t("snapshot.notice.copied", "截图已保存到临时文件并复制到剪切板")
                            );
                        }
                    } else {
                        NotificationUtil.showMainNotification(
                                I18n.t("snapshot.error.write_failed", "截图写入临时文件失败：%s").formatted(msg));
                    }
                } finally {
                    if (onComplete != null) {
                        onComplete.run();
                    }
                }
            });
        });
    }

    public static void snapshotRoot() {
        snapshotSceneRoot();
    }

    public static void snapshotSceneRoot() {
        Node sceneRoot = AppState.getSceneRoot();
        if (sceneRoot == null) {
            return;
        }
        prepareNodeForSnapshot(sceneRoot);
        WritableImage image = createSnapshot(
                sceneRoot,
                sceneRoot.getLayoutBounds().getWidth(),
                sceneRoot.getLayoutBounds().getHeight()
        );
        copyToClipboard(image, AppState.getNoticePane());
    }

    public static void snapshotNode(Node node) {
        snapshotNode(node, AppState.getNoticePane());
    }

    public static void snapshotNode(Node node, StackPane noticePane) {
        if (node == null) {
            return;
        }
        prepareNodeForSnapshot(node);
        WritableImage image = createSnapshot(
                node,
                node.getLayoutBounds().getWidth(),
                node.getLayoutBounds().getHeight()
        );
        copyToClipboard(image, noticePane);
    }

    public static void snapshotTableView(TableView<?> tableView) {
        tableView.setFixedCellSize(TABLE_FIXED_CELL_SIZE);
        int rowCount = tableView.getItems().size();

        double originalPrefHeight = tableView.getPrefHeight();
        double originalMinHeight = tableView.getMinHeight();
        double originalMaxHeight = tableView.getMaxHeight();

        double newHeight = TABLE_HEADER_HEIGHT + rowCount * tableView.getFixedCellSize();

        try {
            tableView.setPrefHeight(newHeight);
            tableView.setMinHeight(newHeight);
            tableView.setMaxHeight(newHeight);
            tableView.applyCss();
            tableView.layout();

            WritableImage image = createSnapshot(tableView, tableView.getWidth(), newHeight);
            copyToClipboard(image, AppState.getNoticePane());
        } finally {
            tableView.setPrefHeight(originalPrefHeight);
            tableView.setMinHeight(originalMinHeight);
            tableView.setMaxHeight(originalMaxHeight);
        }
    }

    private static WritableImage createSnapshot(Node node, double width, double height) {
        double safeWidth = Math.max(1, width);
        double safeHeight = Math.max(1, height);

        WritableImage image = new WritableImage(
                Math.max(1, (int) Math.ceil(safeWidth * SNAPSHOT_SCALE)),
                Math.max(1, (int) Math.ceil(safeHeight * SNAPSHOT_SCALE))
        );

        SnapshotParameters params = new SnapshotParameters();
        params.setTransform(Transform.scale(SNAPSHOT_SCALE, SNAPSHOT_SCALE));
        params.setViewport(new Rectangle2D(0, 0, safeWidth, safeHeight));
        params.setFill(Color.TRANSPARENT);
        node.snapshot(params, image);
        return image;
    }

    private static void prepareNodeForSnapshot(Node node) {
        node.applyCss();
        if (node instanceof Parent parent) {
            parent.layout();
        }
    }

    private static final class FileListTransferable implements Transferable {
        private final File file;

        private FileListTransferable(File file) {
            this.file = file;
        }

        @Override
        public DataFlavor[] getTransferDataFlavors() {
            return new DataFlavor[]{DataFlavor.javaFileListFlavor};
        }

        @Override
        public boolean isDataFlavorSupported(DataFlavor flavor) {
            return DataFlavor.javaFileListFlavor.equals(flavor);
        }

        @Override
        public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
            if (DataFlavor.javaFileListFlavor.equals(flavor)) {
                return Collections.singletonList(file);
            }
            throw new UnsupportedFlavorException(flavor);
        }
    }
}
