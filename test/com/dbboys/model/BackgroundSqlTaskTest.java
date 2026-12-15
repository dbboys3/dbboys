package com.dbboys.model;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Cancellation must stay responsive even when the JDBC driver blocks in
 * {@link Statement#cancel()}.
 */
public class BackgroundSqlTaskTest {

    @Test
    public void cancelDoesNotWaitForBlockingStatementCancel() throws Exception {
        CountDownLatch cancelStarted = new CountDownLatch(1);
        CountDownLatch releaseCancel = new CountDownLatch(1);
        Statement blockingStatement = (Statement) Proxy.newProxyInstance(
                Statement.class.getClassLoader(),
                new Class<?>[]{Statement.class},
                (proxy, method, args) -> {
                    if ("cancel".equals(method.getName())) {
                        cancelStarted.countDown();
                        releaseCancel.await(5, TimeUnit.SECONDS);
                    }
                    return null;
                }
        );

        BackgroundSqlTask task = new BackgroundSqlTask();
        task.setStmt(blockingStatement);
        long started = System.nanoTime();
        try {
            task.cancel();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            Assert.assertTrue(elapsedMs < 500, "cancel returns without waiting for JDBC");
            Assert.assertTrue(cancelStarted.await(1, TimeUnit.SECONDS),
                    "statement.cancel is dispatched asynchronously");
        } finally {
            releaseCancel.countDown();
        }
    }

    @Test
    public void statementRegisteredAfterCancelIsCancelledImmediately() throws Exception {
        CountDownLatch cancelStarted = new CountDownLatch(1);
        Statement statement = (Statement) Proxy.newProxyInstance(
                Statement.class.getClassLoader(),
                new Class<?>[]{Statement.class},
                (proxy, method, args) -> {
                    if ("cancel".equals(method.getName())) {
                        cancelStarted.countDown();
                    }
                    return null;
                }
        );

        BackgroundSqlTask task = new BackgroundSqlTask();
        task.cancel();
        task.setStmt(statement);

        Assert.assertTrue(cancelStarted.await(1, TimeUnit.SECONDS),
                "late statement registration is cancelled");
    }

    @Test
    public void connectionAbortUsesExecutorAndDoesNotFallBackToClose() throws Exception {
        CountDownLatch abortActionRan = new CountDownLatch(1);
        CountDownLatch closeCalled = new CountDownLatch(1);
        Connection abortableConnection = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("abort".equals(method.getName())) {
                        ((java.util.concurrent.Executor) args[0]).execute(abortActionRan::countDown);
                    } else if ("close".equals(method.getName())) {
                        closeCalled.countDown();
                    }
                    return null;
                }
        );

        BackgroundSqlTask task = new BackgroundSqlTask();
        task.setConnection(abortableConnection);
        task.cancel();

        Assert.assertTrue(abortActionRan.await(1, TimeUnit.SECONDS),
                "connection.abort runs through the cancellation executor");
        Assert.assertFalse(closeCalled.await(200, TimeUnit.MILLISECONDS),
                "successful abort does not call Oracle-mode committing close");
    }
}
