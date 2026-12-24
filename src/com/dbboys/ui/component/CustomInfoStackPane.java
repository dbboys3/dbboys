package com.dbboys.ui.component;

import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.ui.util.SnapshotUtil;
import javafx.animation.PauseTransition;
import javafx.geometry.Pos;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.image.WritablePixelFormat;
import javafx.scene.layout.StackPane;
import javafx.scene.transform.Transform;
import javafx.util.Duration;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.GenericStyledArea;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.IntBuffer;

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
    private static final int PREPASS_DELAY_MS = 110;
    private static final int TOP_SETTLE_DELAY_MS = 180;
    private static final int PAGE_CAPTURE_DELAY_MS = 160;
    private static final long MAX_SNAPSHOT_PIXELS = 32_000_000L;
    private static final double MAX_SNAPSHOT_WIDTH_PX = 3200.0;

    public final GenericStyledArea codeArea;
    public final VirtualizedScrollPane codeAreaScrollPane;
    public final Button codeAreaSnapshotButton = new Button();
    public final StackPane noticePane = new StackPane();
    private volatile boolean snapshotInProgress = false;
    private volatile boolean disposed = false;
    private PauseTransition activeTransition;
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
        if (disposed || snapshotInProgress) {
            return;
        }
        snapshotInProgress = true;
        codeAreaSnapshotButton.setDisable(true);

        double viewportHeight = codeArea.getHeight();
        if (viewportHeight <= 0 || codeArea.getWidth() <= 0) {
            finishSnapshot();
            return;
        }

        // 预滚动全部在 FX 线程按脉冲节奏执行：每步同步 layout，保证所有段落被真实测量后再开始截屏
        double stepPx = Math.max(100, viewportHeight * 0.6);
        double[] targetY = {0};
        int[] phase = {0};
        PauseTransition preDelay = new PauseTransition(Duration.millis(PREPASS_DELAY_MS));
        activeTransition = preDelay;
        preDelay.setOnFinished(e -> {
            if (disposed) {
                stopActiveTransition();
                finishSnapshot();
                return;
            }
            int ph = phase[0];
            if (ph == 0) {
                codeArea.scrollYToPixel(targetY[0]);
                codeArea.layout();
                targetY[0] += stepPx;
                if (targetY[0] >= codeArea.getTotalHeightEstimate()) {
                    phase[0] = 1;
                }
            } else if (ph == 1 || ph == 2) {
                codeArea.scrollYToPixel(Double.MAX_VALUE);
                codeArea.layout();
                phase[0]++;
            } else if (ph == 3 || ph == 4) {
                codeArea.scrollYToPixel(0);
                codeArea.layout();
                phase[0]++;
                if (phase[0] >= 4) {
                    preDelay.setDuration(Duration.millis(TOP_SETTLE_DELAY_MS));
                }
            } else {
                stopActiveTransition();
                startPageCapture(viewportHeight);
                return;
            }
            preDelay.playFromStart();
        });
        preDelay.play();
    }

    private void stopActiveTransition() {
        if (activeTransition != null) {
            activeTransition.stop();
            activeTransition.setOnFinished(null);
            activeTransition = null;
        }
    }

    private void startPageCapture(double viewportHeight) {
        StackPane targetNoticePane = showNoticeInMain && AppState.getNoticePane() != null
                ? AppState.getNoticePane() : noticePane;
        double viewportWidth = codeArea.getWidth();
        int totalContentHeight = (int) Math.ceil(codeArea.getTotalHeightEstimate());
        if (disposed || totalContentHeight <= 0 || viewportHeight <= 0 || viewportWidth <= 0) {
            finishSnapshot();
            return;
        }

        double scale = Math.min(SNAPSHOT_SCALE, MAX_SNAPSHOT_WIDTH_PX / viewportWidth);
        scale = Math.min(scale, Math.sqrt((double) MAX_SNAPSHOT_PIXELS / (viewportWidth * totalContentHeight)));
        scale = Math.max(0.5, scale);

        final double captureScale = scale;
        int targetW = Math.max(1, (int) Math.ceil(viewportWidth * scale));
        long contentPxHeight = Math.max(1, (int) Math.ceil(totalContentHeight * scale));
        long maxHeightByBudget = Math.max(1, MAX_SNAPSHOT_PIXELS / targetW);
        int targetH = (int) Math.min(contentPxHeight, maxHeightByBudget);

        BufferedImage targetImage = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_ARGB_PRE);
        int[] targetPixels = ((DataBufferInt) targetImage.getRaster().getDataBuffer()).getData();
        int pages = Math.max(1, (int) Math.ceil(totalContentHeight / viewportHeight));

        final int[] page = {0};
        final boolean[] readyToSnapshot = {false};
        final WritableImage[] reuseImage = {null};

        PauseTransition delay = new PauseTransition(Duration.millis(PAGE_CAPTURE_DELAY_MS));
        activeTransition = delay;
        delay.setOnFinished(e -> {
            if (disposed || page[0] >= pages) {
                stopActiveTransition();
                reuseImage[0] = null;
                if (disposed) {
                    targetImage.flush();
                    finishSnapshot();
                    return;
                }
                SnapshotUtil.copyToClipboardAsync(targetImage, targetNoticePane, () -> {
                    targetImage.flush();
                    finishSnapshot();
                    AppExecutor.runAsync(System::gc);
                });
                return;
            }

            boolean lastPage = page[0] == pages - 1;
            if (!readyToSnapshot[0]) {
                codeArea.scrollYToPixel(lastPage ? Double.MAX_VALUE : page[0] * viewportHeight);
                codeArea.layout();
                readyToSnapshot[0] = true;
                delay.playFromStart();
                return;
            }

            try {
                SnapshotParameters params = new SnapshotParameters();
                params.setTransform(Transform.scale(captureScale, captureScale));
                WritableImage shot = codeArea.snapshot(params, reuseImage[0]);
                reuseImage[0] = shot;
                copyPageIntoTarget(shot, page[0], pages, viewportHeight, captureScale,
                        targetW, targetH, targetPixels);
            } catch (Exception ex) {
                log.error("Page snapshot failed at page {}", page[0], ex);
            }
            page[0]++;
            readyToSnapshot[0] = false;
            delay.playFromStart();
        });
        delay.play();
    }

    private static void copyPageIntoTarget(WritableImage shot, int pageIndex, int totalPages,
                                           double viewportHeight, double scale,
                                           int targetW, int targetH, int[] targetPixels) {
        if (shot == null) {
            return;
        }
        int shotW = (int) shot.getWidth();
        int shotH = (int) shot.getHeight();
        if (shotW <= 0 || shotH <= 0) {
            return;
        }
        int copyW = Math.min(shotW, targetW);
        int destRowStart;
        int srcRowStart;
        int copyHeight;

        if (pageIndex == totalPages - 1) {
            // 最后一页滚到了真实底部：底边与整图底边对齐，确保文档末尾一定包含且不受估算偏差影响
            copyHeight = Math.min(shotH, targetH);
            destRowStart = Math.max(0, targetH - copyHeight);
            srcRowStart = Math.max(0, shotH - copyHeight);
        } else {
            destRowStart = Math.max(0, Math.min((int) Math.round(pageIndex * viewportHeight * scale), targetH));
            int destRowEnd = Math.max(destRowStart,
                    Math.min((int) Math.round((pageIndex + 1) * viewportHeight * scale), targetH));
            copyHeight = Math.min(shotH, destRowEnd - destRowStart);
            srcRowStart = 0;
        }
        if (copyHeight <= 0) {
            return;
        }

        PixelReader reader = shot.getPixelReader();
        WritablePixelFormat<IntBuffer> format = PixelFormat.getIntArgbPreInstance();
        for (int r = 0; r < copyHeight; r++) {
            reader.getPixels(0, srcRowStart + r, copyW, 1, format,
                    targetPixels, (destRowStart + r) * targetW, targetW);
        }
    }

    private void finishSnapshot() {
        snapshotInProgress = false;
        codeAreaSnapshotButton.setDisable(disposed);
    }

    public void dispose() {
        disposed = true;
        stopActiveTransition();
        snapshotInProgress = false;
        codeAreaSnapshotButton.setDisable(true);
    }
}
