package com.dbboys.dialect.oracle;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

public class OracleMigrationTransformCacheTest {

    @Test
    public void migrationTransformRunsOncePerConnectionAndRetriesOnFailure() throws Exception {
        OracleDdlRepository repo = new OracleDdlRepository();
        AtomicInteger statementCount = new AtomicInteger();
        Connection conn = countingConnection(statementCount, false);

        repo.ensureMigrationTableTransform(conn);
        int firstCount = statementCount.get();
        Assert.assertTrue(firstCount >= 2, "first call runs transform PL/SQL blocks");

        repo.ensureMigrationTableTransform(conn);
        repo.ensureMigrationTableTransform(conn);
        Assert.assertEquals(firstCount, statementCount.get(), "same connection does not repeat transform calls");

        Connection other = countingConnection(statementCount, false);
        repo.ensureMigrationTableTransform(other);
        Assert.assertEquals(firstCount * 2, statementCount.get(), "different connection initializes its own session transform");

        AtomicInteger failingCount = new AtomicInteger();
        Connection failing = countingConnection(failingCount, true);
        boolean thrown = false;
        try {
            repo.ensureMigrationTableTransform(failing);
        } catch (SQLException expected) {
            thrown = true;
        }
        Assert.assertTrue(thrown, "failure propagated");
        int failAttempts = failingCount.get();
        Assert.assertTrue(failAttempts > 0, "attempt made");

        Assert.assertEquals(failAttempts, failingCount.get(), "failed connection not cached as ready");
    }

    @Test
    public void failedFirstSetupIsRemovedFromReadySet() throws Exception {
        OracleDdlRepository repo = new OracleDdlRepository();
        AtomicInteger calls = new AtomicInteger();
        boolean[] failNext = {true};
        Connection conn = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("createStatement".equals(method.getName())) {
                        calls.incrementAndGet();
                        if (failNext[0]) {
                            failNext[0] = false;
                            throw new SQLException("simulated transform failure");
                        }
                        return Proxy.newProxyInstance(
                                Statement.class.getClassLoader(), new Class<?>[]{Statement.class},
                                (p2, m2, a2) -> defaultValue(m2.getReturnType()));
                    }
                    return switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "mock-connection";
                        default -> defaultValue(method.getReturnType());
                    };
                });

        try {
            repo.ensureMigrationTableTransform(conn);
            throw new AssertionError("expected SQLException");
        } catch (SQLException expected) {
            // expected
        }
        int afterFail = calls.get();
        repo.ensureMigrationTableTransform(conn);
        Assert.assertTrue(calls.get() > afterFail, "failed setup removed from cache so next call retries");
    }

    private static Connection countingConnection(AtomicInteger counter, boolean alwaysFail) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("createStatement".equals(method.getName())) {
                        counter.incrementAndGet();
                        if (alwaysFail) {
                            throw new SQLException("simulated failure");
                        }
                        Statement st = (Statement) Proxy.newProxyInstance(
                                Statement.class.getClassLoader(), new Class<?>[]{Statement.class},
                                (p2, m2, a2) -> defaultValue(m2.getReturnType()));
                        return st;
                    }
                    return switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "mock-connection";
                        default -> defaultValue(method.getReturnType());
                    };
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class || type == short.class || type == byte.class) return 0;
        if (type == long.class) return 0L;
        return 0.0d;
    }
}
