package com.dbboys.service;

import com.dbboys.app.AppErrorHandler;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;

import com.dbboys.app.AppState;
import com.dbboys.infra.util.ErrorMessageUtil;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.core.ConnectionService;
import com.dbboys.model.BackgroundSqlTask;

import javafx.application.Platform;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
public class BackgroundSqlService {
    private static final Logger log = LogManager.getLogger(BackgroundSqlService.class);

    public static List<BackgroundSqlTask> backSqlTaskList = Collections.synchronizedList(new ArrayList<>());
    private static volatile ConnectionService connectionServiceInstance;
    public final static ExecutorService backSqlExecutor = com.dbboys.app.AppExecutor.getPool();

    /**
     * Cancels one visible task and detaches it immediately. JDBC cancellation is
     * best-effort and may block inside a driver, so task-list cleanup must not
     * depend on the worker reaching finally.
     */
    public static void cancelTask(BackgroundSqlTask task) {
        if (task == null) {
            return;
        }
        task.cancel();
        backSqlTaskList.remove(task);
        updateBackSqlUIOnFinish();
    }

    public static void cancelAllTasks() {
        List<BackgroundSqlTask> snapshot;
        synchronized (backSqlTaskList) {
            snapshot = new ArrayList<>(backSqlTaskList);
        }
        for (BackgroundSqlTask task : snapshot) {
            task.cancel();
        }
        backSqlTaskList.removeAll(snapshot);
        updateBackSqlUIOnFinish();
    }

    /** 由组合根（AppContext）在启动时注入。 */
    public static void initConnectionService(ConnectionService connectionService) {
        connectionServiceInstance = connectionService;
    }

    public static ConnectionService getConnectionService() {
        ConnectionService service = connectionServiceInstance;
        if (service == null) {
            throw new IllegalStateException("ConnectionService not initialized. AppContext.init() must run first.");
        }
        return service;
    }

    public static void updateBackSqlUIOnStart() {
        runOnFx(() -> {
            AppState.getStatusBackSqlStopButton().setDisable(false);
            setBackSqlCountLabelText(
                    I18n.t("backsql.status.running_count", "有%d个后台任务正在运行").formatted(backSqlTaskList.size())
            );
            AppState.getStatusBackSqlCountLabel().getStyleClass().remove("status-back-sql-count-muted");
            AppState.getStatusBackSqlCountLabel().getStyleClass().add("status-back-sql-count-active");
            AppState.getSqlTaskTableView().getItems().clear();
            AppState.getSqlTaskTableView().getItems().addAll(new ArrayList<>(backSqlTaskList));
        });
    }
    private static void setBackSqlCountLabelText(String text) {
        if (AppState.getMainController() == null || AppState.getStatusBackSqlCountLabel() == null) {
            return;
        }
        if (AppState.getStatusBackSqlCountLabel().textProperty().isBound()) {
            AppState.getStatusBackSqlCountLabel().textProperty().unbind();
        }
        AppState.getStatusBackSqlCountLabel().setText(text);
    }

        public static void handleBackgroundSqlError(BackgroundSqlTask backSqlTask, Exception e) {
        if (backSqlTask != null && backSqlTask.isCancelled()) {
            return;
        }
        runOnFx(() -> {
            if (e instanceof SQLException se) {
                if (se.getErrorCode() != -213) {
                    String databaseName = resolveTaskDatabaseName(backSqlTask);
                    AppErrorHandler.showErrorAlert(
                            I18n.t("backsql.error.title", "后台任务错误"),
                            I18n.t(
                                    "backsql.error.content",
                                    "连接名称: %s/%s\n执行任务: %s\n错误信息: %s %s"
                            ).formatted(
                                    backSqlTask.getConnect().getName(),
                                    databaseName,
                                    ErrorMessageUtil.truncateForDialog(backSqlTask.getSql()),
                                    se.getErrorCode(),
                                    ErrorMessageUtil.truncateForDialog(se.getMessage())
                            )
                    );
                }
            } else {
                AppErrorHandler.handle(e);
            }
        });
    }

    /** 后台任务展示“连接名/当前库”；任务记录优先，缺失时回退到会话库。 */
    static String resolveTaskDatabaseName(BackgroundSqlTask task) {
        if (task == null) {
            return "";
        }
        String databaseName = task.getDatabaseName();
        if (databaseName != null && !databaseName.isBlank()) {
            return databaseName;
        }
        return task.getConnect() == null ? "" : task.getConnect().getEffectiveCatalog();
    }

    public static void updateBackSqlUIOnFinish() {
        runOnFx(() -> {
            if (backSqlTaskList.size() == 0) {
                AppState.getStatusBackSqlStopButton().setDisable(true);
                bindBackSqlCountLabel(
                        "backsql.status.none_running",
                        "没有正在运行的后台任务"
                );
                AppState.getStatusBackSqlCountLabel().getStyleClass().remove("status-back-sql-count-active");
                AppState.getStatusBackSqlCountLabel().getStyleClass().add("status-back-sql-count-muted");
            } else {
                setBackSqlCountLabelText(
                        I18n.t("backsql.status.running_count_short", "有%d个正在运行的后台任务").formatted(backSqlTaskList.size())
                );
            }
            AppState.getSqlTaskTableView().getItems().clear();
            AppState.getSqlTaskTableView().getItems().addAll(new ArrayList<>(backSqlTaskList));
        });
    }

    public static void updateTaskProgress(BackgroundSqlTask backSqlTask, String progress) {
        if (backSqlTask == null) {
            return;
        }
        runOnFx(() -> {
            backSqlTask.setProgress(progress);
        });
    }

    private static void bindBackSqlCountLabel(String key, String fallback) {
        if (AppState.getMainController() == null || AppState.getStatusBackSqlCountLabel() == null) {
            return;
        }
        if (AppState.getStatusBackSqlCountLabel().textProperty().isBound()) {
            AppState.getStatusBackSqlCountLabel().textProperty().unbind();
        }
        AppState.getStatusBackSqlCountLabel().textProperty().bind(I18n.bind(key, fallback));
    }

    /** TEMP/headless 兜底：无 FX 工具包时静默跳过 UI 更新。 */
    private static void runOnFx(Runnable runnable) {
        try {
            Platform.runLater(runnable);
        } catch (IllegalStateException toolkitNotReady) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", toolkitNotReady);
            // no JavaFX toolkit (headless/test environment)
        }
    }
}


