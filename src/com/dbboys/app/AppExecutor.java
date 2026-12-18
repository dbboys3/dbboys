package com.dbboys.app;

import javafx.concurrent.Task;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Centralized thread pool for background work.
 * All daemon threads — they won't prevent JVM shutdown.
 */
public final class AppExecutor {
    private static final ExecutorService IO_POOL = Executors.newCachedThreadPool(daemonFactory("dbboys-io-"));

    private AppExecutor() {}

    /** 统一的后台线程工厂：daemon + 自增编号命名，便于日志与 jstack 识别。 */
    public static ThreadFactory daemonFactory(String prefix) {
        AtomicInteger seq = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    public static void runAsync(Runnable task) {
        IO_POOL.submit(task);
    }

    public static <T> Future<?> runTask(Task<T> task) {
        return IO_POOL.submit(task);
    }

    public static Future<?> submit(Runnable task) {
        return IO_POOL.submit(task);
    }

    public static void shutdown() {
        IO_POOL.shutdownNow();
    }

    public static ExecutorService getPool() {
        return IO_POOL;
    }
}
