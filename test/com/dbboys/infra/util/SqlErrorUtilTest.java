package com.dbboys.infra.util;

import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.sql.SQLException;

/**
 * Tests for {@link SqlErrorUtil}: disconnect and session-recovery error
 * classification without a registered platform resolver.
 */
public class SqlErrorUtilTest {

    @Test
    public void nullExceptionIsNeverADisconnect() {
        Assert.assertFalse(SqlErrorUtil.isDisconnectError((SQLException) null),
                "null exception is not a disconnect");
        Assert.assertFalse(SqlErrorUtil.isDisconnectError((Connect) null, null),
                "null connect and exception is not a disconnect");
    }

    @Test
    public void knownDisconnectErrorCodesAreDetected() {
        Assert.assertTrue(SqlErrorUtil.isDisconnectError(new SQLException("gone", "", -79716)),
                "error code -79716");
        Assert.assertTrue(SqlErrorUtil.isDisconnectError(new SQLException("gone", "", -79730)),
                "error code -79730");
    }

    @Test
    public void otherErrorsAreNotClassifiedWithoutPlatformResolver() {
        Assert.assertFalse(SqlErrorUtil.isDisconnectError(new SQLException("ORA-03113", "", 0)),
                "unclassified error is not a disconnect");
        Assert.assertFalse(SqlErrorUtil.requiresSessionRecovery(
                        new SQLException("network error", "", 0)),
                "unclassified error does not require session recovery");
    }

    @Test
    public void connectOverloadFallsBackToErrorCodes() {
        Connect connect = new Connect();
        connect.setDbtype("unknown-platform");
        Assert.assertTrue(SqlErrorUtil.isDisconnectError(connect,
                        new SQLException("gone", "", -79716)),
                "connect overload falls back to known code");
        Assert.assertTrue(SqlErrorUtil.isDisconnectError((Connect) null,
                        new SQLException("gone", "", -79730)),
                "null connect falls back to known code");
        Assert.assertFalse(SqlErrorUtil.isDisconnectError(connect,
                        new SQLException("ORA-03113", "", 0)),
                "connect overload does not invent a disconnect");
    }
}
