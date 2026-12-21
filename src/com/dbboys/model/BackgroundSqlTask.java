package com.dbboys.model;

import java.sql.Connection;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public class BackgroundSqlTask {
    private static final Logger log = LogManager.getLogger(BackgroundSqlTask.class);
    private static final ExecutorService CANCEL_EXECUTOR = com.dbboys.app.AppExecutor.getPool();

    private String id;
    private String beginTime;
    private String connectName;
    private String databaseName;
    private final StringProperty sql = new SimpleStringProperty("");
    private final StringProperty progress = new SimpleStringProperty("");
    private volatile String failedSql;
    private String operate;
    private Connect connect;
    private volatile Connection connection;
    private volatile Statement stmt;
    private volatile Future<?> future;
    private volatile Runnable cancelAction;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean cancelActionInvoked = new AtomicBoolean();
    public BackgroundSqlTask(){
        id= UUID.randomUUID().toString();
    }
    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getBeginTime() {
        return beginTime;
    }

    public void setBeginTime(String beginTime) {
        this.beginTime = beginTime;
    }

    public String getConnectName() {
        return connectName;
    }

    public void setConnectName(String connectName) {
        this.connectName = connectName;
    }

    public String getDatabaseName() {
        return databaseName;
    }

    public void setDatabaseName(String databaseName) {
        this.databaseName = databaseName;
    }

    public Connect getConnect() {
        return connect;
    }

    public void setConnect(Connect connect) {
        this.connect = connect;
    }



    public String getSql() {
        return sql.get();
    }

    public void setSql(String value) {
        sql.set(value == null ? "" : value);
    }

    public StringProperty sqlProperty() {
        return sql;
    }

    /** 后台执行线程记录的最近/失败 SQL 原文（不占用界面任务标题 sql 属性）。 */
    public String getFailedSql() {
        return failedSql;
    }

    public void setFailedSql(String failedSql) {
        this.failedSql = failedSql;
    }

    public String getOperate() {
        return operate;
    }

    public void setOperate(String operate) {
        this.operate = operate;
    }

    public String getProgress() {
        return progress.get();
    }

    public void setProgress(String progress) {
        this.progress.set(progress == null ? "" : progress);
    }

    public StringProperty progressProperty() {
        return progress;
    }

    public Statement getStmt() {
        return stmt;
    }

    public void setStmt(Statement stmt) {
        this.stmt = stmt;
        if (stmt != null && cancelled.get()) {
            cancelStatementAsync(stmt);
        }
    }

    public Connection getConnection() {
        return connection;
    }

    public void setConnection(Connection connection) {
        this.connection = connection;
        if (connection != null && cancelled.get()) {
            cancelConnectionAsync(connection);
        }
    }

    public Future<?> getFuture() {
        return future;
    }

    public void setFuture(Future<?> future) {
        this.future = future;
        if (future != null && cancelled.get()) {
            future.cancel(true);
        }
    }

    public void setCancelAction(Runnable cancelAction) {
        this.cancelAction = cancelAction;
        cancelActionIfRequested();
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public void cancel() {
        cancelled.set(true);
        Future<?> activeFuture = future;
        if (activeFuture != null) {
            activeFuture.cancel(true);
        }
        cancelActionIfRequested();
        Statement activeStatement = stmt;
        if (activeStatement != null) {
            cancelStatementAsync(activeStatement);
        }
        Connection activeConnection = connection;
        if (activeConnection != null) {
            cancelConnectionAsync(activeConnection);
        }
    }

    private void cancelActionIfRequested() {
        Runnable action = cancelAction;
        if (!cancelled.get() || action == null
                || !cancelActionInvoked.compareAndSet(false, true)) {
            return;
        }
        try {
            action.run();
        } catch (Exception e) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
            // Cancellation is best-effort; the worker also checks the flag.
        }
    }

    private static void cancelStatementAsync(Statement statement) {
        CANCEL_EXECUTOR.execute(() -> {
            try {
                statement.cancel();
            } catch (Exception e) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
                // ignore
            }
        });
    }

    private static void cancelConnectionAsync(Connection connection) {
        CANCEL_EXECUTOR.execute(() -> {
            try {
                // Let the driver perform the hard close on this executor. GBase
                // 8s' Oracle-mode Connection.close() commits before closing,
                // so close is used only when abort is unsupported/fails.
                connection.abort(CANCEL_EXECUTOR);
            } catch (Exception e) {
                log.error("Exception caught and handled by fallback (no rethrow)", e);
                try {
                    connection.close();
                } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    // ignore
                }
            }
        });
    }
}

