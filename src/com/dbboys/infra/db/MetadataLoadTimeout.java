package com.dbboys.infra.db;

import com.dbboys.app.AppExecutor;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 元数据列表读取的硬期限。驱动的 query timeout 是首选取消方式；
 * 看门狗再中断工作线程并取消当前语句，迁移独立连接可由调用方绑定后中止。
 */
public final class MetadataLoadTimeout implements AutoCloseable {
    public static final int TIMEOUT_SECONDS = 30;

    private static final ScheduledExecutorService WATCHDOG =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "dbboys-metadata-timeout");
                thread.setDaemon(true);
                return thread;
            });

    private static final ThreadLocal<MetadataLoadTimeout> CURRENT = new ThreadLocal<>();

    private final Thread owner = Thread.currentThread();
    private final AtomicBoolean expired = new AtomicBoolean();
    private final List<Statement> statements = new CopyOnWriteArrayList<>();
    private volatile Connection connection;
    private ScheduledFuture<?> scheduled;

    private MetadataLoadTimeout() {
    }

    public static MetadataLoadTimeout start() {
        MetadataLoadTimeout scope = new MetadataLoadTimeout();
        CURRENT.set(scope);
        scope.scheduled = WATCHDOG.schedule(scope::expire,
                TIMEOUT_SECONDS, TimeUnit.SECONDS);
        return scope;
    }

    public static MetadataLoadTimeout current() {
        return CURRENT.get();
    }

    /**
     * 为服务层会话包装 Connection，使直接 createStatement/prepareStatement
     * 的方言查询也会登记到当前 30 秒看门狗，而不要求每个仓库重复接入。
     */
    public static Connection manageStatements(Connection delegate) {
        if (delegate == null) {
            return delegate;
        }
        return (Connection) Proxy.newProxyInstance(
                MetadataLoadTimeout.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(delegate, args);
                        if (result instanceof Statement statement) {
                            MetadataLoadTimeout scope = CURRENT.get();
                            if (scope != null) {
                                scope.track(statement);
                            }
                        }
                        return result;
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /** 仅对调用方拥有的连接绑定；共享连接只取消当前 Statement。 */
    public void bind(Connection connection) {
        this.connection = connection;
        if (expired.get()) {
            abort(connection);
        }
    }

    void track(Statement statement) {
        if (statement == null) {
            return;
        }
        try {
            statement.setQueryTimeout(TIMEOUT_SECONDS);
        } catch (Exception ignored) {
            // 部分驱动不支持 query timeout，由看门狗调用 cancel 兜底。
        }
        statements.add(statement);
        if (expired.get()) {
            cancel(statement);
        }
    }

    public void check() throws SQLException {
        if (expired.get() || Thread.currentThread().isInterrupted()) {
            throw timeout();
        }
    }

    private void expire() {
        if (!expired.compareAndSet(false, true)) {
            return;
        }
        owner.interrupt();
        for (Statement statement : statements) {
            cancel(statement);
        }
        Connection currentConnection = connection;
        if (currentConnection != null) {
            AppExecutor.runAsync(() -> abort(currentConnection));
        }
    }

    private static void cancel(Statement statement) {
        try {
            statement.cancel();
        } catch (Exception ignored) {
        }
    }

    private static void abort(Connection connection) {
        try {
            connection.abort(command -> AppExecutor.runAsync(command));
            return;
        } catch (Exception | AbstractMethodError ignored) {
        }
        try {
            connection.close();
        } catch (Exception ignored) {
        }
    }

    private static SQLTimeoutException timeout() {
        return new SQLTimeoutException("metadata load exceeded "
                + TIMEOUT_SECONDS + " seconds and was cancelled",
                "HYT00", 0);
    }

    @Override
    public void close() {
        if (scheduled != null) {
            scheduled.cancel(false);
        }
        CURRENT.remove();
        if (expired.get()) {
            Thread.interrupted();
        } else {
            statements.clear();
        }
    }
}
