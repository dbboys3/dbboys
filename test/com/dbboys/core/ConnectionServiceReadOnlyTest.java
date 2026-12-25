package com.dbboys.core;

import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class ConnectionServiceReadOnlyTest {

    private static Connection fakeConnection(AtomicBoolean readOnly, AtomicInteger setCalls, boolean failOnSet) {
        return (Connection) Proxy.newProxyInstance(
                ConnectionServiceReadOnlyTest.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("isReadOnly".equals(method.getName())) {
                        return readOnly.get();
                    }
                    if ("setReadOnly".equals(method.getName())) {
                        setCalls.incrementAndGet();
                        if (failOnSet) {
                            throw new SQLException("driver does not support read only");
                        }
                        readOnly.set((Boolean) args[0]);
                        return null;
                    }
                    if ("toString".equals(method.getName())) {
                        return "FakeReadOnlyConnection";
                    }
                    return null;
                });
    }

    @Test
    public void readonlyFlagSetsJdbcReadOnlyOnce() {
        AtomicBoolean readOnly = new AtomicBoolean(false);
        AtomicInteger setCalls = new AtomicInteger(0);
        Connection conn = fakeConnection(readOnly, setCalls, false);
        Connect connect = new Connect();
        connect.setReadonly(Boolean.TRUE);

        ConnectionService.applyJdbcReadOnly(conn, connect);
        ConnectionService.applyJdbcReadOnly(conn, connect);

        Assert.assertTrue(readOnly.get(), "readonly connect sets JDBC readOnly");
        Assert.assertEquals(1, setCalls.get(), "second call skips setReadOnly when already readOnly");
    }

    @Test
    public void nonReadonlyConnectDoesNotTouchJdbcReadOnly() {
        AtomicBoolean readOnly = new AtomicBoolean(false);
        AtomicInteger setCalls = new AtomicInteger(0);
        Connection conn = fakeConnection(readOnly, setCalls, false);

        Connect explicitFalse = new Connect();
        explicitFalse.setReadonly(Boolean.FALSE);
        ConnectionService.applyJdbcReadOnly(conn, explicitFalse);
        ConnectionService.applyJdbcReadOnly(conn, new Connect());

        Assert.assertFalse(readOnly.get(), "non-readonly connect stays writable at JDBC level");
        Assert.assertEquals(0, setCalls.get(), "setReadOnly never invoked");
    }

    @Test
    public void unsupportedDriverSetReadOnlyFailureIsIgnored() {
        AtomicBoolean readOnly = new AtomicBoolean(false);
        AtomicInteger setCalls = new AtomicInteger(0);
        Connection conn = fakeConnection(readOnly, setCalls, true);
        Connect connect = new Connect();
        connect.setReadonly(Boolean.TRUE);

        ConnectionService.applyJdbcReadOnly(conn, connect);
        Assert.assertEquals(1, setCalls.get(), "driver exception swallowed");
    }
}
