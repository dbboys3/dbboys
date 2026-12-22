package com.dbboys.infra.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * 元数据列表读取的硬期限。驱动的 query timeout 是首选取消方式；
 * 看门狗再中断工作线程并取消当前语句，迁移独立连接可由调用方绑定后中止。
 */
public final class MetadataLoadTimeout implements AutoCloseable {
    private static final Logger log = LogManager.getLogger(MetadataLoadTimeout.class);
    public static final int TIMEOUT_SECONDS = 300;

    private static final ScheduledExecutorService WATCHDOG =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "dbboys-metadata-timeout");
                thread.setDaemon(true);
                return thread;
            });

    private static final ThreadLocal<MetadataLoadTimeout> CURRENT = new ThreadLocal<>();

    private final Thread owner = Thread.currentThread();
    private final AtomicBoolean expired = new AtomicBoolean();
    private final long deadlineNanos =
            System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
    private final List<TrackedStatement> statements = new CopyOnWriteArrayList<>();
    private ScheduledFuture<?> scheduled;

    private record TrackedStatement(Statement statement, String sql) {
    }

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

    public boolean isExpired() {
        return expired.get() || System.nanoTime() >= deadlineNanos;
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
                                String sql = switch (method.getName()) {
                                    case "prepareStatement", "prepareCall" ->
                                            args != null && args.length > 0 && args[0] instanceof String s ? s : null;
                                    default -> null;
                                };
                                scope.track(statement, sql);
                            }
                        }
                        return result;
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /** 仅对调用方拥有的连接绑定；共享连接只取消当前 Statement。 */
    void track(Statement statement) {
        track(statement, null);
    }

    void track(Statement statement, String sql) {
        if (statement == null) {
            return;
        }
        try {
            statement.setQueryTimeout(TIMEOUT_SECONDS);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // 部分驱动不支持 query timeout，由看门狗调用 cancel 兜底。
        }
        statements.add(new TrackedStatement(statement, sql));
        if (expired.get()) {
            cancel(statement);
        }
    }

    public void check() throws SQLException {
        if (isExpired() || Thread.currentThread().isInterrupted()) {
            throw timeout();
        }
    }

    private void expire() {
        if (!expired.compareAndSet(false, true)) {
            return;
        }
        owner.interrupt();
        for (TrackedStatement tracked : statements) {
            log.error("Metadata load exceeded {}s, cancelling statement. SQL: {}",
                    TIMEOUT_SECONDS, SqlRunner.abbreviate(tracked.sql()));
            cancel(tracked.statement());
        }
    }

    private static void cancel(Statement statement) {
        try {
            statement.cancel();
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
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
