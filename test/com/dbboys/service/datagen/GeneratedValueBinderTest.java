package com.dbboys.service.datagen;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class GeneratedValueBinderTest {

    private static final class Call {
        final String method;
        final Object[] args;

        Call(String method, Object[] args) {
            this.method = method;
            this.args = args;
        }
    }

    private static List<Call> calls(PreparedStatement[] out) {
        List<Call> calls = new ArrayList<>();
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getName().equals("close")) return null;
            calls.add(new Call(method.getName(), args));
            return null;
        };
        out[0] = (PreparedStatement) Proxy.newProxyInstance(
                GeneratedValueBinderTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, handler);
        return calls;
    }

    @Test
    public void bindsStringsNumbersAndNullByTargetType() throws Exception {
        PreparedStatement[] holder = new PreparedStatement[1];
        List<Call> calls = calls(holder);
        PreparedStatement ps = holder[0];

        GeneratedValueBinder.bind(ps, 1, "VARCHAR2", "张三", false);
        GeneratedValueBinder.bind(ps, 2, "NUMBER", "12.50", false);
        GeneratedValueBinder.bind(ps, 3, "VARCHAR2", new BigDecimal("42"), false);
        GeneratedValueBinder.bind(ps, 4, "NUMBER", 7L, false);
        GeneratedValueBinder.bind(ps, 5, "TIMESTAMP", null, false);
        GeneratedValueBinder.bind(ps, 6, "VARCHAR2", null, false);

        Assert.assertEquals(6, calls.size(), "six jdbc calls");
        assertCall(calls.get(0), "setString", 1, "张三");
        assertCall(calls.get(1), "setBigDecimal", 2, new BigDecimal("12.50"));
        assertCall(calls.get(2), "setString", 3, "42");
        assertCall(calls.get(3), "setBigDecimal", 4, new BigDecimal("7"));
        assertCall(calls.get(4), "setNull", 5, Types.TIMESTAMP);
        assertCall(calls.get(5), "setNull", 6, Types.VARCHAR);

        Assert.assertTrue(throwsSqlException(() ->
                GeneratedValueBinder.bind(ps, 1, "INT", "not_number", false)), "invalid numeric string fails early");
    }

    @Test
    public void bindsBooleanBinaryUuidJsonAndTemporalValues() throws Exception {
        PreparedStatement[] holder = new PreparedStatement[1];
        List<Call> calls = calls(holder);
        PreparedStatement ps = holder[0];

        GeneratedValueBinder.bind(ps, 1, "NUMBER(1)", Boolean.TRUE, false);
        GeneratedValueBinder.bind(ps, 2, "BOOLEAN", Boolean.FALSE, false);
        GeneratedValueBinder.bind(ps, 3, "BLOB", new byte[]{1, 2}, false);
        GeneratedValueBinder.bind(ps, 4, "VARBINARY(16)", "base64:AQID", false);
        GeneratedValueBinder.bind(ps, 5, "JSONB", "{\"a\":1}", true);
        GeneratedValueBinder.bind(ps, 6, "JSON", "{\"a\":1}", false);

        UUID uuid = UUID.randomUUID();
        GeneratedValueBinder.bind(ps, 7, "UUID", uuid.toString(), true);
        GeneratedValueBinder.bind(ps, 8, "DATE", "2024-05-06 13:00:00", false);
        GeneratedValueBinder.bind(ps, 9, "TIMESTAMP", "2024-05-06T13:14:15", false);
        GeneratedValueBinder.bind(ps, 10, "TIME", "13:14:15", false);
        GeneratedValueBinder.bind(ps, 11, "TIMESTAMP", new Timestamp(1000L), false);

        assertCall(calls.get(0), "setInt", 1, 1);
        assertCall(calls.get(1), "setBoolean", 2, false);
        Assert.assertEquals("setBytes", calls.get(2).method, "byte array uses setBytes");
        Assert.assertEquals(2, ((byte[]) calls.get(2).args[1]).length, "blob byte length");
        Assert.assertEquals(3, ((byte[]) calls.get(3).args[1]).length, "base64 decoded byte length");
        assertCall(calls.get(4), "setObject", 5, "{\"a\":1}", Types.OTHER);
        assertCall(calls.get(5), "setString", 6, "{\"a\":1}");
        Assert.assertEquals("setObject", calls.get(6).method, "uuid uses setObject");
        Assert.assertTrue(calls.get(6).args[1] instanceof UUID, "uuid argument type UUID");
        Assert.assertEquals("setDate", calls.get(7).method, "date setter used");
        Assert.assertEquals(Date.valueOf("2024-05-06"), calls.get(7).args[1], "date value");
        Assert.assertEquals("setTimestamp", calls.get(8).method, "timestamp setter used");
        Assert.assertEquals("setTime", calls.get(9).method, "time setter used");
        Assert.assertEquals("setTimestamp", calls.get(10).method, "typed timestamp passthrough");
        Assert.assertEquals(new Timestamp(1000L), calls.get(10).args[1], "typed timestamp value");
    }

    @Test
    public void bindsRawAsUppercaseHexWhileOtherBinaryUsesBytes() throws Exception {
        PreparedStatement[] holder = new PreparedStatement[1];
        List<Call> calls = calls(holder);
        PreparedStatement ps = holder[0];
        byte[] raw = new byte[]{0x01, (byte) 0xAB, 0x0F};

        GeneratedValueBinder.bind(ps, 1, "RAW(32)", raw, false);
        GeneratedValueBinder.bind(ps, 2, "RAW(16)", "base64:Ab8=", false);
        GeneratedValueBinder.bind(ps, 3, "VARBINARY(16)", raw, false);

        assertCall(calls.get(0), "setString", 1, "01AB0F");
        assertCall(calls.get(1), "setString", 2, "01BF");
        Assert.assertEquals("setBytes", calls.get(2).method, "non-RAW binary keeps setBytes");
        Assert.assertEquals(raw, calls.get(2).args[1], "non-RAW binary bytes preserved");
    }

    private static void assertCall(Call call, String method, Object... expectedArgs) {
        Assert.assertEquals(method, call.method, "jdbc method");
        Assert.assertEquals(expectedArgs.length, call.args.length, "jdbc arg count");
        for (int i = 0; i < expectedArgs.length; i++) {
            Assert.assertEquals(expectedArgs[i], call.args[i], "jdbc arg " + i);
        }
    }

    private static boolean throwsSqlException(ThrowingCall call) {
        try {
            call.run();
            return false;
        } catch (SQLException e) {
            return true;
        }
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run() throws SQLException;
    }
}
