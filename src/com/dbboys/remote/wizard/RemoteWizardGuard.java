package com.dbboys.remote.wizard;

import javafx.application.Platform;
import javafx.stage.Stage;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 安装/卸载向导的全局占用锁：两个向导均以静态状态实现，同一时间只允许打开
 * 一个安装或卸载面板；面板关闭（onHidden）时释放。
 */
final class RemoteWizardGuard {
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final AtomicReference<Stage> ACTIVE_DIALOG = new AtomicReference<>();

    private RemoteWizardGuard() {
    }

    static boolean tryAcquire() {
        if (RUNNING.compareAndSet(false, true)) {
            return true;
        }
        focusActiveDialog();
        return false;
    }

    static void activate(Stage dialog) {
        if (dialog != null) {
            ACTIVE_DIALOG.set(dialog);
        }
    }

    static void release(Stage dialog) {
        if (dialog == null || ACTIVE_DIALOG.compareAndSet(dialog, null)) {
            RUNNING.set(false);
        }
    }

    static void release() {
        ACTIVE_DIALOG.set(null);
        RUNNING.set(false);
    }

    private static void focusActiveDialog() {
        Stage dialog = ACTIVE_DIALOG.get();
        if (dialog == null) {
            return;
        }
        Runnable restore = () -> {
            if (!dialog.isShowing()) {
                dialog.show();
            }
            if (dialog.isIconified()) {
                dialog.setIconified(false);
            }
            dialog.toFront();
            dialog.requestFocus();
        };
        if (Platform.isFxApplicationThread()) {
            restore.run();
        } else {
            Platform.runLater(restore);
        }
    }
}
