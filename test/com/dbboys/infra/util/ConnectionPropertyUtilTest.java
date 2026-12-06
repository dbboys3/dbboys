package com.dbboys.infra.util;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatforms;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;

/**
 * Tests for {@link ConnectionPropertyUtil}: property support detection from
 * connection props and platform defaults, plus property application.
 */
public class ConnectionPropertyUtilTest {

    private static final String DEFAULT_PROPS =
            "[{\"propName\":\"connectTimeout\",\"propValue\":\"300\"}]";

    private static final class TestConnectionSupport implements ConnectionSupport {
        @Override
        public ConnectionParams getConnectionParams(Connect connect) {
            throw new UnsupportedOperationException("not needed for property tests");
        }

        @Override
        public void sessionInit(java.sql.Connection conn, Connect connect) {
            throw new UnsupportedOperationException("not needed for property tests");
        }

        @Override
        public String defaultConnectionProps() {
            return DEFAULT_PROPS;
        }
    }

    private static final class TestPlatform implements DatabasePlatform {
        private final ConnectionSupport connectionSupport;

        TestPlatform(ConnectionSupport connectionSupport) {
            this.connectionSupport = connectionSupport;
        }

        @Override
        public String getDbType() {
            return "fake";
        }

        @Override
        public ConnectionSupport connection() {
            return connectionSupport;
        }

        @Override
        public MetadataRepository metadata() {
            return null;
        }

        @Override
        public SqlexeRepository sql() {
            return null;
        }

        @Override
        public DdlRepository ddl() {
            return null;
        }

        @Override
        public InstanceAdminRepository admin() {
            return null;
        }
    }

    private static Connect fakeConnect() {
        Connect connect = new Connect();
        connect.setDbtype("fake");
        connect.setProps("[]");
        return connect;
    }

    @Test
    public void supportsPropertyFromPlatformDefaults() {
        DatabasePlatforms resolver = new DatabasePlatforms();
        resolver.register(new TestPlatform(new TestConnectionSupport()));
        Connect connect = fakeConnect();

        Assert.assertTrue(ConnectionPropertyUtil.supportsConnectionProperty(
                resolver, connect, "connectTimeout"), "default property supported");
        Assert.assertTrue(ConnectionPropertyUtil.supportsConnectionProperty(
                resolver, connect, "CONNECTTIMEOUT"), "case-insensitive property");
        Assert.assertFalse(ConnectionPropertyUtil.supportsConnectionProperty(
                resolver, connect, "unknownProp"), "unknown property unsupported");
    }

    @Test
    public void supportsPropertyFromConnectPropsOverridesPlatform() {
        DatabasePlatforms resolver = new DatabasePlatforms();
        resolver.register(new TestPlatform(new TestConnectionSupport()));
        Connect connect = fakeConnect();
        connect.setProps("[{\"propName\":\"autoCommit\",\"propValue\":\"true\"}]");

        Assert.assertTrue(ConnectionPropertyUtil.supportsConnectionProperty(
                resolver, connect, "autocommit"), "connect prop supported");
    }

    @Test
    public void malformedConnectPropsFallBackToPlatformDefaults() {
        DatabasePlatforms resolver = new DatabasePlatforms();
        resolver.register(new TestPlatform(new TestConnectionSupport()));
        Connect connect = fakeConnect();
        connect.setProps("not-json");
        Assert.assertTrue(ConnectionPropertyUtil.supportsConnectionProperty(
                resolver, connect, "connectTimeout"), "malformed props fall back to defaults");
        Assert.assertFalse(ConnectionPropertyUtil.supportsConnectionProperty(
                resolver, connect, "unknownProp"), "malformed props do not invent properties");

        Connect empty = fakeConnect();
        empty.setProps(null);
        Assert.assertTrue(ConnectionPropertyUtil.supportsConnectionProperty(
                resolver, empty, "connectTimeout"), "null props fall back to defaults");
    }

    @Test
    public void nullArgumentsAreRejected() {
        Assert.assertFalse(ConnectionPropertyUtil.supportsConnectionProperty(
                null, fakeConnect(), "x"), "null resolver");
        Assert.assertFalse(ConnectionPropertyUtil.supportsConnectionProperty(
                new DatabasePlatforms(), null, "x"), "null connect");
        Assert.assertFalse(ConnectionPropertyUtil.supportsConnectionProperty(
                new DatabasePlatforms(), fakeConnect(), null), "null property name");
        Assert.assertFalse(ConnectionPropertyUtil.supportsConnectionProperty(
                new DatabasePlatforms(), fakeConnect(), "  "), "blank property name");
    }

    @Test
    public void applySupportedPropertyUpdatesConnectProps() {
        DatabasePlatforms resolver = new DatabasePlatforms();
        resolver.register(new TestPlatform(new TestConnectionSupport()));
        Connect connect = fakeConnect();
        connect.setProps("[{\"propName\":\"autoCommit\",\"propValue\":\"true\"}]");

        ConnectionService connectionService = (ConnectionService) Proxy.newProxyInstance(
                ConnectionService.class.getClassLoader(),
                new Class<?>[]{ConnectionService.class},
                (proxy, method, args) -> {
                    if ("modifyProps".equals(method.getName())) {
                        return "[{\"propName\":\"autoCommit\",\"propValue\":\"false\"}]";
                    }
                    throw new UnsupportedOperationException(method.getName());
                });

        ConnectionPropertyUtil.applySupportedConnectionProperty(
                connectionService, resolver, connect, "autoCommit", "false");
        Assert.assertEquals("[{\"propName\":\"autoCommit\",\"propValue\":\"false\"}]",
                connect.getProps(), "supported property applied");

        String unchanged = connect.getProps();
        ConnectionPropertyUtil.applySupportedConnectionProperty(
                connectionService, resolver, connect, "unknownProp", "1");
        Assert.assertEquals(unchanged, connect.getProps(), "unsupported property not applied");
    }

    @Test
    public void applySupportedPropertyWithNullArgumentsIsNoOp() {
        DatabasePlatforms resolver = new DatabasePlatforms();
        resolver.register(new TestPlatform(new TestConnectionSupport()));
        Connect connect = fakeConnect();
        ConnectionService connectionService = null;

        ConnectionPropertyUtil.applySupportedConnectionProperty(
                connectionService, resolver, connect, "autoCommit", "false");
        Assert.assertEquals("[]", connect.getProps(), "null service is a no-op");
    }
}
