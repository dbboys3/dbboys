package com.dbboys.ui.util;

import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.TableView;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.transform.Transform;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.imageio.ImageIO;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

public class SnapshotUtil {
    private static final Logger log = LogManager.getLogger(SnapshotUtil.class);
    private static final double SNAPSHOT_SCALE = 2.0;
    private static final long MAX_SNAPSHOT_PIXELS = 16_000_000L;
    private static final double MAX_SNAPSHOT_WIDTH_PX = 3200.0;
    private static final int MAX_SESSION_TEMP_FILES = 20;
    private static final double TABLE_HEADER_HEIGHT = 21.0;
    private static final double TABLE_FIXED_CELL_SIZE = 21.0;
    private static final String TEMP_FILE_PREFIX = "dbboys_screenshot_";
    private static final String TEMP_FILE_SUFFIX = ".png";

    /** 截图写剪贴板共用系统剪贴板，全局同一时刻只允许一个截图任务，避免连点叠加内存峰值。 */
    private static final AtomicBoolean SNAPSHOT_IN_PROGRESS = new AtomicBoolean(false);
    private static final Set<File> SESSION_TEMP_FILES = new LinkedHashSet<>();
    private static boolean shutdownHookRegistered = false;

    private SnapshotUtil() {
    }

    public static void copyToClipboard(WritableImage image, StackPane noticePane) {
        if (image == null) {
            return;
        }
        BufferedImage bufferedImage = SwingFXUtils.fromFXImage(image, null);
        copyToClipboardAsync(bufferedImage, noticePane, null);
    }

    /** 后台编码 PNG 并写入文件剪贴板；完成后释放 BufferedImage 资源并在 FX 线程回调 onComplete。 */
    public static void copyToClipboardAsync(BufferedImage bufferedImage, StackPane noticePane, Runnable onComplete) {
        if (bufferedImage == null) {
            if (onComplete != null) {
                onComplete.run();
            }
            return;
        }
        AppExecutor.runAsync(() -> {
            boolean ok = true;
            String errorMessage = "";
            try {
                File tempFile = Files.createTempFile(TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX).toFile();
                ImageIO.write(bufferedImage, "png", tempFile);
                trackAndCleanTempFiles(tempFile);

                Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
                clipboard.setContents(new FileListTransferable(tempFile), null);
            } catch (Exception e) {
                ok = false;
                errorMessage = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                log.error("Failed to write snapshot image.", e);
            } finally {
                bufferedImage.flush();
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
                        } else {
                            NotificationUtil.showMainNotification(
                                    I18n.t("snapshot.notice.copied", "截图已保存到临时文件并复制到剪切板"));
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
        if (sceneRoot == null || !SNAPSHOT_IN_PROGRESS.compareAndSet(false, true)) {
            return;
        }
        try {
            prepareNodeForSnapshot(sceneRoot);
            double width = sceneRoot.getLayoutBounds().getWidth();
            double height = sceneRoot.getLayoutBounds().getHeight();
            WritableImage image = createSnapshot(sceneRoot, width, height, Color.TRANSPARENT);
            BufferedImage bufferedImage = SwingFXUtils.fromFXImage(image, null);
            copyToClipboardAsync(bufferedImage, AppState.getNoticePane(), SnapshotUtil::endSnapshot);
        } catch (Exception e) {
            endSnapshot();
            log.error("Scene root snapshot failed.", e);
            NotificationUtil.showMainNotification(
                    I18n.t("snapshot.error.write_failed", "截图写入临时文件失败：%s").formatted(e.getMessage()));
        }
    }

    public static void snapshotNode(Node node) {
        snapshotNode(node, AppState.getNoticePane());
    }

    public static void snapshotNode(Node node, StackPane noticePane) {
        snapshotNode(node, noticePane, Color.TRANSPARENT);
    }

    public static void snapshotNode(Node node, StackPane noticePane, Color backgroundColor) {
        if (node == null || !SNAPSHOT_IN_PROGRESS.compareAndSet(false, true)) {
            return;
        }
        try {
            prepareNodeForSnapshot(node);
            double width = node.getLayoutBounds().getWidth();
            double height = node.getLayoutBounds().getHeight();
            if (width <= 0 || height <= 0) {
                endSnapshot();
                return;
            }
            WritableImage image = createSnapshot(node, width, height,
                    backgroundColor != null ? backgroundColor : Color.TRANSPARENT);
            BufferedImage bufferedImage = SwingFXUtils.fromFXImage(image, null);
            copyToClipboardAsync(bufferedImage, noticePane, SnapshotUtil::endSnapshot);
        } catch (Exception e) {
            endSnapshot();
            log.error("Node snapshot failed.", e);
            NotificationUtil.showMainNotification(
                    I18n.t("snapshot.error.write_failed", "截图写入临时文件失败：%s").formatted(e.getMessage()));
        }
    }

    public static void snapshotTableView(TableView<?> tableView) {
        if (tableView == null || !SNAPSHOT_IN_PROGRESS.compareAndSet(false, true)) {
            return;
        }
        tableView.setFixedCellSize(TABLE_FIXED_CELL_SIZE);
        int rowCount = tableView.getItems().size();

        double originalPrefHeight = tableView.getPrefHeight();
        double originalMinHeight = tableView.getMinHeight();
        double originalMaxHeight = tableView.getMaxHeight();

        double newHeight = TABLE_HEADER_HEIGHT + rowCount * tableView.getFixedCellSize();
        BufferedImage bufferedImage = null;
        String errorMessage = "snapshot failed";
        try {
            tableView.setPrefHeight(newHeight);
            tableView.setMinHeight(newHeight);
            tableView.setMaxHeight(newHeight);
            prepareNodeForSnapshot(tableView);

            double width = Math.max(1, tableView.getWidth());
            WritableImage image = createSnapshot(tableView, width, newHeight, Color.TRANSPARENT);
            bufferedImage = SwingFXUtils.fromFXImage(image, null);
        } catch (Exception e) {
            log.error("Table snapshot failed.", e);
            errorMessage = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        } finally {
            tableView.setPrefHeight(originalPrefHeight);
            tableView.setMinHeight(originalMinHeight);
            tableView.setMaxHeight(originalMaxHeight);
            tableView.applyCss();
        }

        if (bufferedImage != null) {
            copyToClipboardAsync(bufferedImage, AppState.getNoticePane(), SnapshotUtil::endSnapshot);
        } else {
            endSnapshot();
            NotificationUtil.showMainNotification(
                    I18n.t("snapshot.error.write_failed", "截图写入临时文件失败：%s").formatted(errorMessage));
        }
    }

    private static void endSnapshot() {
        SNAPSHOT_IN_PROGRESS.set(false);
    }

    private static double computeSnapshotScale(double width, double height) {
        double safeWidth = Math.max(1.0, width);
        double safeHeight = Math.max(1.0, height);
        double scale = Math.min(SNAPSHOT_SCALE, MAX_SNAPSHOT_WIDTH_PX / safeWidth);
        scale = Math.min(scale, Math.sqrt((double) MAX_SNAPSHOT_PIXELS / (safeWidth * safeHeight)));
        return Math.max(0.25, scale);
    }

    private static WritableImage createSnapshot(Node node, double width, double height, Color fillColor) {
        double safeWidth = Math.max(1, width);
        double safeHeight = Math.max(1, height);
        double scale = computeSnapshotScale(safeWidth, safeHeight);

        WritableImage image = new WritableImage(
                Math.max(1, (int) Math.ceil(safeWidth * scale)),
                Math.max(1, (int) Math.ceil(safeHeight * scale))
        );

        SnapshotParameters params = new SnapshotParameters();
        params.setTransform(Transform.scale(scale, scale));
        params.setViewport(new Rectangle2D(0, 0, safeWidth, safeHeight));
        params.setFill(fillColor != null ? fillColor : Color.TRANSPARENT);
        node.snapshot(params, image);
        return image;
    }

    private static void prepareNodeForSnapshot(Node node) {
        node.applyCss();
        if (node instanceof Parent parent) {
            parent.layout();
        }
    }

    private static void trackAndCleanTempFiles(File newFile) {
        List<File> toDelete = new ArrayList<>();
        synchronized (SESSION_TEMP_FILES) {
            SESSION_TEMP_FILES.add(newFile);
            if (!shutdownHookRegistered) {
                shutdownHookRegistered = true;
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    List<File> remaining;
                    synchronized (SESSION_TEMP_FILES) {
                        remaining = new ArrayList<>(SESSION_TEMP_FILES);
                        SESSION_TEMP_FILES.clear();
                    }
                    for (File f : remaining) {
                        f.delete();
                    }
                }, "screenshot-temp-cleanup"));
            }
            Iterator<File> it = SESSION_TEMP_FILES.iterator();
            int excess = SESSION_TEMP_FILES.size() - MAX_SESSION_TEMP_FILES;
            while (excess-- > 0 && it.hasNext()) {
                toDelete.add(it.next());
                it.remove();
            }
        }
        for (File oldFile : toDelete) {
            try {
                Files.deleteIfExists(oldFile.toPath());
            } catch (IOException ignored) {
                // 旧临时文件可能正被外部程序占用，下一轮再清理
            }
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
