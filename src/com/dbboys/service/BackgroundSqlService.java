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
import javafx.collections.ObservableList;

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
            List<BackgroundSqlTask> snapshot = snapshotTasks();
            AppState.getStatusBackSqlStopButton().setDisable(false);
            setBackSqlCountLabelText(
                    I18n.t("backsql.status.running_count", "有%d个后台任务正在运行").formatted(snapshot.size())
            );
            AppState.getStatusBackSqlCountLabel().getStyleClass().remove("status-back-sql-count-muted");
            AppState.getStatusBackSqlCountLabel().getStyleClass().add("status-back-sql-count-active");
            syncSqlTaskTable(snapshot);
        });
    }

    private static List<BackgroundSqlTask> snapshotTasks() {
        synchronized (backSqlTaskList) {
            return new ArrayList<>(backSqlTaskList);
        }
    }

    /**
     * Keeps existing TableView rows in place and only inserts/removes changed
     * tasks. clear()+addAll() briefly emptied the list and caused the background
     * task panel to flicker on every progress transition.
     */
    private static void syncSqlTaskTable(List<BackgroundSqlTask> snapshot) {
        ObservableList<BackgroundSqlTask> items = AppState.getSqlTaskTableView().getItems();
        for (int i = items.size() - 1; i >= 0; i--) {
            if (!containsTask(snapshot, items.get(i))) {
                items.remove(i);
            }
        }
        for (int i = 0; i < snapshot.size(); i++) {
            BackgroundSqlTask task = snapshot.get(i);
            int currentIndex = indexOfTask(items, task);
            if (currentIndex == i) {
                continue;
            }
            if (currentIndex >= 0) {
                items.remove(currentIndex);
            }
            items.add(i, task);
        }
    }

    private static boolean containsTask(List<BackgroundSqlTask> tasks, BackgroundSqlTask target) {
        for (BackgroundSqlTask task : tasks) {
            if (task == target) {
                return true;
            }
        }
        return false;
    }

    private static int indexOfTask(List<BackgroundSqlTask> tasks, BackgroundSqlTask target) {
        for (int i = 0; i < tasks.size(); i++) {
            if (tasks.get(i) == target) {
                return i;
            }
        }
        return -1;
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
        handleBackgroundSqlError(backSqlTask, e, null);
    }

    public static void handleBackgroundSqlError(BackgroundSqlTask backSqlTask, Exception e, String context) {
        if (backSqlTask != null && backSqlTask.isCancelled()) {
            return;
        }
        logBackgroundSqlError(backSqlTask, e, context);
        showBackgroundSqlErrorAlert(backSqlTask, e);
    }

    /** 只显示后台任务错误弹窗（调用方已自行记录错误日志时使用，避免重复打日志）。 */
    public static void showBackgroundSqlErrorAlert(BackgroundSqlTask backSqlTask, Exception e) {
        if (backSqlTask != null && backSqlTask.isCancelled()) {
            return;
        }
        String databaseName = resolveTaskDatabaseName(backSqlTask);
        String displayConnectName = resolveTaskConnectName(backSqlTask);
        String displaySql = resolveFailedSql(backSqlTask);
        runOnFx(() -> {
            if (e instanceof SQLException se) {
                if (se.getErrorCode() != -213) {
                    AppErrorHandler.showErrorAlert(
                            I18n.t("backsql.error.title", "后台任务错误"),
                            I18n.t(
                                    "backsql.error.content",
                                    "连接名称: %s/%s\n执行任务: %s\n错误信息: %s %s"
                            ).formatted(
                                    displayConnectName,
                                    databaseName,
                                    ErrorMessageUtil.truncateForDialog(displaySql),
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

    /** 将后台任务报错 SQL 原文与异常堆栈写入日志（不依赖 FX 线程、不做弹窗截断）。 */
    public static void logBackgroundSqlError(BackgroundSqlTask backSqlTask, Exception e) {
        logBackgroundSqlError(backSqlTask, e, null);
    }

    public static void logBackgroundSqlError(BackgroundSqlTask backSqlTask, Exception e, String context) {
        String sqlState = "";
        int errorCode = 0;
        Throwable current = e;
        while (current != null) {
            if (current instanceof SQLException sqlException) {
                sqlState = sqlException.getSQLState() == null ? "" : sqlException.getSQLState();
                errorCode = sqlException.getErrorCode();
                break;
            }
            current = current.getCause();
        }
        log.error("Background SQL task failed. connection={}, database={}, sqlState={}, errorCode={}, context={}, sql=\n{}\n",
                resolveTaskConnectName(backSqlTask),
                resolveTaskDatabaseName(backSqlTask),
                sqlState,
                errorCode,
                context == null ? "" : context,
                resolveFailedSql(backSqlTask),
                e);
    }

    /** 优先取执行线程记录的最近 SQL 原文，未设置时回退任务 sql 字段（兼容仅设置 task.sql 的调用方）。 */
    public static String resolveFailedSql(BackgroundSqlTask task) {
        if (task == null) {
            return "";
        }
        String failedSql = task.getFailedSql();
        if (failedSql != null && !failedSql.isBlank()) {
            return failedSql;
        }
        return task.getSql() == null ? "" : task.getSql();
    }

    private static String resolveTaskConnectName(BackgroundSqlTask task) {
        if (task == null) {
            return "";
        }
        if (task.getConnect() != null && task.getConnect().getName() != null) {
            return task.getConnect().getName();
        }
        return task.getConnectName() == null ? "" : task.getConnectName();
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
            List<BackgroundSqlTask> snapshot = snapshotTasks();
            if (snapshot.isEmpty()) {
                AppState.getStatusBackSqlStopButton().setDisable(true);
                bindBackSqlCountLabel(
                        "backsql.status.none_running",
                        "没有正在运行的后台任务"
                );
                AppState.getStatusBackSqlCountLabel().getStyleClass().remove("status-back-sql-count-active");
                AppState.getStatusBackSqlCountLabel().getStyleClass().add("status-back-sql-count-muted");
            } else {
                setBackSqlCountLabelText(
                        I18n.t("backsql.status.running_count_short", "有%d个正在运行的后台任务").formatted(snapshot.size())
                );
            }
            syncSqlTaskTable(snapshot);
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


