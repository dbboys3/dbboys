package com.dbboys.ui.controller.tree;

import com.dbboys.app.AppErrorHandler;
import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.icon.IconFactory;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.WindowEvent;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** 导出 SQL 前“正在检查是否包含大对象...”进度对话框：后台执行检查任务、可取消，各导出入口共用。 */
final class SqlExportLobCheckSupport {
    private SqlExportLobCheckSupport() {
    }

    /**
     * 显示 LOB 检查进度对话框并启动任务。
     *
     * @param onSuccess 检查成功后在 FX 线程回调，任务结果由 {@code task.getValue()} 获取
     * @param onSettled 成功/失败/取消结束后在 FX 线程执行的清理（如复位树节点 running），可为 null
     * @param onCancel  用户取消时的额外动作（如关闭检查专用连接），可为 null
     */
    static <T> void run(String title,
                        String checkingMessage,
                        Task<T> checkTask,
                        Consumer<Task<T>> onSuccess,
                        Runnable onSettled,
                        Runnable onCancel) {
        Label messageLabel = new Label(checkingMessage);
        messageLabel.setWrapText(true);
        messageLabel.getStyleClass().add("alert-message-label");
        checkTask.messageProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null && !newVal.isBlank()) {
                messageLabel.setText(newVal);
            }
        });
        ImageView loadingIcon = IconFactory.loadingImageView(0.8);
        HBox header = new HBox(10, loadingIcon, messageLabel);
        header.setAlignment(Pos.CENTER_LEFT);
        VBox content = new VBox(12, header);
        content.setAlignment(Pos.CENTER_LEFT);

        ButtonType cancelType = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                title, content, 400, Region.USE_COMPUTED_SIZE, AppState.getWindow(), cancelType);
        AtomicBoolean proceed = new AtomicBoolean(false);
        Runnable cancelAction = () -> {
            checkTask.cancel(true);
            if (onCancel != null) {
                onCancel.run();
            }
            closeDialogQuietly(dialog);
        };
        Button cancelButton = dialog.getButton(cancelType);
        if (cancelButton != null) {
            cancelButton.setOnAction(event -> cancelAction.run());
        }
        if (dialog.getFrame() != null && dialog.getFrame().closeButton != null) {
            dialog.getFrame().closeButton.setOnAction(event -> cancelAction.run());
        }
        dialog.getStage().addEventHandler(WindowEvent.WINDOW_HIDDEN, event -> {
            if (!proceed.get()) {
                checkTask.cancel(true);
                if (onCancel != null) {
                    onCancel.run();
                }
            }
        });

        checkTask.setOnSucceeded(event -> {
            proceed.set(true);
            closeDialogQuietly(dialog);
            settle(onSettled);
            onSuccess.accept(checkTask);
        });
        checkTask.setOnFailed(event -> {
            proceed.set(true);
            closeDialogQuietly(dialog);
            settle(onSettled);
            Throwable error = checkTask.getException();
            if (!(error instanceof CancellationException)) {
                AppErrorHandler.handle(error != null ? error : new IOException("LOB check failed"));
            }
        });
        checkTask.setOnCancelled(event -> {
            closeDialogQuietly(dialog);
            settle(onSettled);
        });

        dialog.getStage().show();
        AppExecutor.runTask(checkTask);
    }

    private static void settle(Runnable onSettled) {
        if (onSettled != null) {
            onSettled.run();
        }
    }

    private static void closeDialogQuietly(AlertUtil.ContentDialog dialog) {
        if (dialog != null && dialog.getStage() != null && dialog.getStage().isShowing()) {
            dialog.getStage().close();
        }
    }
}
