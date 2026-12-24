package com.dbboys.ui.component;

import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.ui.util.SnapshotUtil;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.concurrent.WorkerStateEvent;
import javafx.geometry.Pos;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.scene.transform.Transform;
import javafx.util.Duration;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.GenericStyledArea;



public class CustomInfoStackPane extends StackPane {
    private static final Logger log = LogManager.getLogger(CustomInfoStackPane.class);
    private static final double SNAPSHOT_SCALE = 2.0;
    private static final double SNAPSHOT_BUTTON_ICON_SCALE = 0.35;
    private static final int NOTICE_MAX_WIDTH = 360;
    private static final int NOTICE_MAX_HEIGHT = 25;
    private static final int SNAPSHOT_BUTTON_MARGIN_TOP = 0;
    private static final int SNAPSHOT_BUTTON_MARGIN_RIGHT = 15;
    private static final int SNAPSHOT_BUTTON_MARGIN_BOTTOM = 20;
    private static final int SNAPSHOT_BUTTON_MARGIN_LEFT = 20;
    private static final int SCROLL_PREPASS_SLEEP_MS = 50;
    private static final int SCROLL_SETTLE_DELAY_MS = 150;
    private static final int PAGE_CAPTURE_DELAY_MS = 150;
    private static final long MAX_SNAPSHOT_PIXELS = 32_000_000L;
    private static final double MAX_SNAPSHOT_WIDTH_PX = 3200.0;

    public final GenericStyledArea codeArea;
    public final VirtualizedScrollPane codeAreaScrollPane;
    public final Button codeAreaSnapshotButton = new Button();
    public final StackPane noticePane = new StackPane();
    private volatile boolean snapshotInProgress = false;
    private volatile boolean disposed = false;
    public boolean showNoticeInMain = true;

    @Deprecated public final VirtualizedScrollPane codearea_scollpane;
    @Deprecated public final Button codearea_snap_button;
    @Deprecated public final StackPane notice_pane;

    public CustomInfoStackPane(GenericStyledArea styledTextArea) {
        super();
        codeArea = styledTextArea;
        codeArea.setWrapText(true);
        codeAreaScrollPane = new VirtualizedScrollPane(codeArea);
        codearea_scollpane = codeAreaScrollPane;
        codearea_snap_button = codeAreaSnapshotButton;
        notice_pane = noticePane;
        getChildren().add(codeAreaScrollPane);

        noticePane.getStyleClass().add("notice-pane");
        noticePane.setMaxWidth(NOTICE_MAX_WIDTH);
        noticePane.setMaxHeight(NOTICE_MAX_HEIGHT);
        noticePane.setVisible(false);

        codeAreaSnapshotButton.setGraphic(IconFactory.group(IconPaths.MAIN_SNAPSHOT, SNAPSHOT_BUTTON_ICON_SCALE));
        codeAreaSnapshotButton.setFocusTraversable(false);
        codeAreaSnapshotButton.setId("codearea-camera-button");
        Tooltip snapshotTooltip = new Tooltip();
        snapshotTooltip.textProperty().bind(I18n.bind("main.tooltip.snapshot_to_clipboard"));
        codeAreaSnapshotButton.setTooltip(snapshotTooltip);

        getChildren().add(codeAreaSnapshotButton);
        setAlignment(codeAreaSnapshotButton, Pos.TOP_RIGHT);
        getChildren().add(noticePane);
        setAlignment(noticePane, Pos.CENTER);
        setMargin(codeAreaSnapshotButton, new javafx.geometry.Insets(
                SNAPSHOT_BUTTON_MARGIN_TOP,
                SNAPSHOT_BUTTON_MARGIN_RIGHT,
                SNAPSHOT_BUTTON_MARGIN_BOTTOM,
                SNAPSHOT_BUTTON_MARGIN_LEFT
        ));
        codeAreaSnapshotButton.setOnAction(e -> startSnapshot());

    }

    private void startSnapshot() {
        if (disposed) {
            return;
        }
        if (snapshotInProgress) {
            return;
        }
        snapshotInProgress = true;
        codeAreaSnapshotButton.setDisable(true);
        Task<Void> snapshotTask = createSnapshotTask();
        snapshotTask.addEventHandler(WorkerStateEvent.WORKER_STATE_FAILED, event -> {
            Throwable ex = snapshotTask.getException();
            if (ex != null) {
                log.error("Failed to create info snapshot.", ex);
            }
            finishSnapshot();
        });
        snapshotTask.addEventHandler(WorkerStateEvent.WORKER_STATE_CANCELLED, event -> finishSnapshot());
        try {
            AppExecutor.runTask(snapshotTask);
        } catch (RuntimeException ex) {
            log.error("Unable to schedule info snapshot task.", ex);
            finishSnapshot();
        }
    }

    private void finishSnapshot() {
        snapshotInProgress = false;
        codeAreaSnapshotButton.setDisable(false);
    }

    public Task<Void> createSnapshotTask() {
        final int estimatedTotalHeight = (int) codeArea.getTotalHeightEstimate();
        final double viewportHeight = codeArea.getHeight();
        final int prepassStepPx = Math.max(50, (int) (viewportHeight * 0.8));
        Task<Void> scrollTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                if (estimatedTotalHeight <= 0) {
                    return null;
                }
                // 按视口高度步进一遍让所有懒加载段落测高，避免原先每次 10px 滚上千次
                for (int y = 0; y < estimatedTotalHeight; y += prepassStepPx) {
                    if (isCancelled() || disposed) {
                        return null;
                    }
                    int finalY = y;
                    Platform.runLater(() -> codeArea.scrollYToPixel(finalY));
                    Thread.sleep(SCROLL_PREPASS_SLEEP_MS);
                }

                Platform.runLater(() -> codeArea.scrollYToPixel(Double.MAX_VALUE));
                Thread.sleep(SCROLL_SETTLE_DELAY_MS);
                Platform.runLater(() -> codeArea.scrollYToPixel(Double.MAX_VALUE));
                Thread.sleep(SCROLL_SETTLE_DELAY_MS);
                Platform.runLater(() -> codeArea.scrollYToPixel(0));
                Thread.sleep(SCROLL_SETTLE_DELAY_MS);

                return null;
            }

        };

        scrollTask.setOnSucceeded(event -> {
            if (disposed) {
                finishSnapshot();
                return;
            }
            captureFullCodeArea(codeArea, SNAPSHOT_SCALE);
        });
        return scrollTask;
    }

    @Deprecated
    public Task<Void> createSnapshotInfoCodeAreaTask() {
        return createSnapshotTask();
    }

    /** 逐页截屏并直接写入唯一一张目标 BufferedImage，全程只占一份整图像素缓冲，写盘在后台线程完成。 */
    private void captureFullCodeArea(GenericStyledArea codeArea, double preferredScale) {
        Platform.runLater(() -> {
            StackPane targetNoticePane = showNoticeInMain && AppState.getNoticePane() != null
                    ? AppState.getNoticePane() : noticePane;
            double viewportHeight = codeArea.getHeight();
            double viewportWidth = codeArea.getWidth();
            int totalContentHeight = (int) Math.ceil(codeArea.getTotalHeightEstimate());
            if (disposed || totalContentHeight <= 0 || viewportHeight <= 0 || viewportWidth <= 0) {
                finishSnapshot();
                return;
            }

            double scale = Math.min(preferredScale, MAX_SNAPSHOT_WIDTH_PX / viewportWidth);
            scale = Math.min(scale, Math.sqrt((double) MAX_SNAPSHOT_PIXELS / (viewportWidth * totalContentHeight)));
            scale = Math.max(0.5, scale);

            int targetW = Math.max(1, (int) Math.ceil(viewportWidth * scale));
            long contentPxHeight = Math.max(1, (int) Math.ceil(totalContentHeight * scale));
            long maxHeightByBudget = Math.max(1, MAX_SNAPSHOT_PIXELS / targetW);
            int targetH = (int) Math.min(contentPxHeight, maxHeightByBudget);

            java.awt.image.BufferedImage targetImage =
                    new java.awt.image.BufferedImage(targetW, targetH, java.awt.image.BufferedImage.TYPE_INT_ARGB_PRE);
            int[] targetPixels = ((java.awt.image.DataBufferInt) targetImage.getRaster().getDataBuffer()).getData();

            int pages = Math.max(1, (int) Math.ceil(totalContentHeight / viewportHeight));
            final int[] page = {0};
            final boolean[] readyToSnapshot = {false};
            final WritableImage[] reuseImage = {null};
            final double[] capturedScale = {scale};

            PauseTransition delay = new PauseTransition(Duration.millis(PAGE_CAPTURE_DELAY_MS));
            delay.setOnFinished(e -> {
                if (disposed || page[0] >= pages) {
                    delay.setOnFinished(null);
                    reuseImage[0] = null;
                    if (disposed) {
                        targetImage.flush();
                        finishSnapshot();
                    } else {
                        SnapshotUtil.copyToClipboardAsync(targetImage, targetNoticePane, () -> {
                            targetImage.flush();
                            finishSnapshot();
                            AppExecutor.runAsync(System::gc);
                        });
                    }
                    return;
                }

                if (!readyToSnapshot[0]) {
                    codeArea.scrollYToPixel(page[0] * viewportHeight);
                    readyToSnapshot[0] = true;
                    delay.playFromStart();
                    return;
                }

                try {
                    SnapshotParameters params = new SnapshotParameters();
                    params.setTransform(Transform.scale(capturedScale[0], capturedScale[0]));
                    WritableImage shot = codeArea.snapshot(params, reuseImage[0]);
                    reuseImage[0] = shot;
                    copyPageIntoTarget(shot, page[0], viewportHeight, capturedScale[0],
                            pages, targetW, targetH, targetPixels);
                } catch (Exception ex) {
                    log.error("Page snapshot failed at page {}", page[0], ex);
                }
                page[0]++;
                readyToSnapshot[0] = false;
                delay.playFromStart();
            });
            delay.play();
        });
    }

    private static void copyPageIntoTarget(WritableImage shot, int pageIndex, double viewportHeight,
                                           double scale, int totalPages, int targetW, int targetH,
                                           int[] targetPixels) {
        if (shot == null) {
            return;
        }
        int shotW = (int) shot.getWidth();
        int shotH = (int) shot.getHeight();
        if (shotW <= 0 || shotH <= 0) {
            return;
        }
        int copyW = Math.min(shotW, targetW);
        int destRowStart = (int) Math.round(pageIndex * viewportHeight * scale);
        int destRowEnd = pageIndex == totalPages - 1
                ? targetH
                : (int) Math.round((pageIndex + 1) * viewportHeight * scale);
        destRowStart = Math.max(0, Math.min(destRowStart, targetH));
        destRowEnd = Math.max(destRowStart, Math.min(destRowEnd, targetH));

        int copyHeight = Math.min(shotH, destRowEnd - destRowStart);
        if (copyHeight <= 0) {
            return;
        }
        // 最后一页只取底部剩余部分，与原合并逻辑一致避免重叠
        int srcRowStart = pageIndex == totalPages - 1 ? Math.max(0, shotH - copyHeight) : 0;
        PixelReader reader = shot.getPixelReader();
        javafx.scene.image.WritablePixelFormat<java.nio.IntBuffer> format =
                javafx.scene.image.PixelFormat.getIntArgbPreInstance();
        for (int r = 0; r < copyHeight; r++) {
            reader.getPixels(0, srcRowStart + r, copyW, 1, format,
                    targetPixels, (destRowStart + r) * targetW, targetW);
        }
    }

    public void dispose() {
        disposed = true;
        snapshotInProgress = false;
        codeAreaSnapshotButton.setDisable(true);
    }

}
