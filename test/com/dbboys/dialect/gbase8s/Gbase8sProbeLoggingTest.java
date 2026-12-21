package com.dbboys.dialect.gbase8s;

import com.dbboys.test.Assert;
import com.dbboys.test.LogCapture;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

public class Gbase8sProbeLoggingTest {

    @Test
    public void expectedProbeFailuresDoNotLogErrorStacks() throws Exception {
        Gbase8sSqlexeRepository repo = new Gbase8sSqlexeRepository();
        Connection mysqlModeConn = probeConnection();
        try (LogCapture capture = LogCapture.start("com.dbboys.dialect.gbase8s.Gbase8sSqlexeRepository")) {
            String currentMode = repo.currentSqlMode(mysqlModeConn);
            List<String> modes = repo.getSqlModes(mysqlModeConn);

            Assert.assertEquals("sqlmode=mysql", currentMode, "probe still detects mysql session mode");
            Assert.assertEquals("sqlmode=mysql", modes.get(0), "getSqlModes puts current mode first");
            Assert.assertEquals(0, capture.errorEvents().size(),
                    "expected SQLMODE probe failures emit zero ERROR stack traces");
        }
    }

    private static Connection probeConnection() {
        return proxy(Connection.class, (p, method, args) -> switch (method.getName()) {
            case "createStatement" -> statement();
            case "close", "setAutoCommit" -> null;
            case "getAutoCommit" -> true;
            case "isClosed" -> false;
            default -> defaultValue(method.getReturnType());
        });
    }

    private static Statement statement() {
        return proxy(Statement.class, (p, method, args) -> switch (method.getName()) {
            case "executeQuery" -> {
                String sql = (String) args[0];
                if (sql.equals(Gbase8sSqlexeRepository.SQL_SYS_DUAL)) {
                    // mysql mode supports group by 1 and DISTINCTROW, but rejects sysmaster: queries
                    throw new SQLException("发生语法错误。", "42000", -201);
                }
                yield proxy(ResultSet.class, (rp, rm, ra) ->
                        "next".equals(rm.getName()) ? false : defaultValue(rm.getReturnType()));
            }
            case "execute" -> {
                String sql = String.valueOf(args[0]).toLowerCase();
                if (sql.contains("'gbase'") || sql.contains("'oracle'")) {
                    throw new SQLException("模式不支持", "42000", -201);
                }
                yield true;
            }
            case "close" -> null;
            default -> defaultValue(method.getReturnType());
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        return null;
    }
}
