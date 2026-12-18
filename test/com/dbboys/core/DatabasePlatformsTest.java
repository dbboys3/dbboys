package com.dbboys.core;

import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;
import java.util.Optional;

/**
 * Tests for {@link DatabasePlatforms}: platform registration, case-insensitive
 * lookup, required lookup, repository accessors, and capability resolution.
 */
public class DatabasePlatformsTest {

    private interface TestCapability {
    }

    private static final class TestPlatform implements DatabasePlatform, TestCapability {
        private final String dbType;
        private final ConnectionSupport connectionSupport;
        private final List<String> columnTypes;
        private final boolean sqlModeSupported;

        TestPlatform(String dbType, ConnectionSupport connectionSupport) {
            this(dbType, connectionSupport, List.of(), false);
        }

        TestPlatform(String dbType, ConnectionSupport connectionSupport,
                     List<String> columnTypes, boolean sqlModeSupported) {
            this.dbType = dbType;
            this.connectionSupport = connectionSupport;
            this.columnTypes = columnTypes;
            this.sqlModeSupported = sqlModeSupported;
        }

        @Override
        public String getDbType() {
            return dbType;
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

        @Override
        public List<String> getColumnTypes() {
            return columnTypes;
        }

        @Override
        public java.util.Set<com.dbboys.core.PlatformCapability> capabilities() {
            if (!sqlModeSupported) {
                return DatabasePlatform.super.capabilities();
            }
            java.util.Set<com.dbboys.core.PlatformCapability> caps =
                    new java.util.HashSet<>(DatabasePlatform.super.capabilities());
            caps.add(com.dbboys.core.PlatformCapability.SUPPORTS_SQL_MODE);
            return caps;
        }
    }

    @Test
    public void registerAndLookupByExactAndCaseInsensitiveDbType() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        DatabasePlatform platform = new TestPlatform("oracle", null);
        platforms.register(platform);

        Assert.assertEquals(platform, platforms.getPlatform("oracle"), "exact lookup");
        Assert.assertEquals(platform, platforms.getPlatform("ORACLE"), "case-insensitive lookup");
        Assert.assertEquals(platform, platforms.getPlatform("Oracle"), "mixed case lookup");
    }

    @Test
    public void registerWithExplicitDbTypeOverrides() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        DatabasePlatform first = new TestPlatform("mysql", null);
        DatabasePlatform second = new TestPlatform("other", null);
        platforms.register("mysql", first);
        platforms.register("mysql", second);

        Assert.assertEquals(second, platforms.getPlatform("mysql"), "later registration wins");
    }

    @Test
    public void registerRejectsInvalidArguments() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        try {
            platforms.register((DatabasePlatform) null);
            Assert.fail("null platform should be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        try {
            platforms.register("", new TestPlatform("x", null));
            Assert.fail("blank dbType should be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        try {
            platforms.register("mysql", null);
            Assert.fail("null platform with explicit dbType should be rejected");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    @Test
    public void unknownAndNullLookupReturnNull() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        platforms.register(new TestPlatform("oracle", null));
        Assert.assertNull(platforms.getPlatform("unknown"), "unknown dbType");
        Assert.assertNull(platforms.getPlatform(null), "null dbType");
    }

    @Test
    public void requirePlatformWorksAndThrowsForUnknown() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        DatabasePlatform platform = new TestPlatform("oracle", null);
        platforms.register(platform);

        Connect connect = new Connect();
        connect.setDbtype("oracle");
        Assert.assertEquals(platform, platforms.requirePlatform(connect), "require by connect");
        Assert.assertEquals(platform, platforms.requirePlatform("oracle"), "require by string");

        try {
            platforms.requirePlatform("unknown");
            Assert.fail("unknown dbType should throw");
        } catch (IllegalArgumentException expected) {
            // expected
        }
        try {
            platforms.requirePlatform((Connect) null);
            Assert.fail("null connect should throw");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    @Test
    public void allPlatformsContainsRegisteredPlatforms() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        DatabasePlatform oracle = new TestPlatform("oracle", null);
        DatabasePlatform mysql = new TestPlatform("mysql", null);
        platforms.register(oracle);
        platforms.register(mysql);

        Assert.assertEquals(2, platforms.allPlatforms().size(), "two platforms");
        Assert.assertTrue(platforms.allPlatforms().contains(oracle), "oracle registered");
        Assert.assertTrue(platforms.allPlatforms().contains(mysql), "mysql registered");
    }

    @Test
    public void repositoryAccessorsResolvePlatform() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        DatabasePlatform platform = new TestPlatform("oracle", null);
        platforms.register(platform);

        Connect connect = new Connect();
        connect.setDbtype("oracle");
        Assert.assertNull(platforms.metadata(connect), "metadata accessor");
        Assert.assertNull(platforms.sqlexe(connect), "sqlexe accessor");
        Assert.assertNull(platforms.ddl(connect), "ddl accessor");
        Assert.assertNull(platforms.admin(connect), "admin accessor");
    }

    @Test
    public void capabilityResolutionUsesPlatformInstance() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        DatabasePlatform platform = new TestPlatform("oracle", null);
        platforms.register(platform);

        Optional<TestCapability> capability = platforms.capability("oracle", TestCapability.class);
        Assert.assertTrue(capability.isPresent(), "platform exposes TestCapability");
        Assert.assertEquals(platform, capability.get(), "capability is the platform itself");
        Assert.assertFalse(platform.statisticsNeedsIndexColumns(null),
                "non-GBase platforms do not query indexed columns by default");

        Optional<String> unsupported = platforms.capability("oracle", String.class);
        Assert.assertTrue(unsupported.isEmpty(), "unsupported capability is empty");
        Assert.assertTrue(platforms.capability("unknown", TestCapability.class).isEmpty(),
                "unknown dbType capability is empty");
    }

    @Test
    public void sqlModeColumnTypesAreUnionedAndDeduplicated() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        platforms.register(new TestPlatform("GBASE 8S", null,
                List.of("VARCHAR", "TEXT", "JSON"), true));
        platforms.register(new TestPlatform("MYSQL", null,
                List.of("varchar", "LONGTEXT", "ENUM"), false));

        Assert.assertEquals(
                List.of("VARCHAR", "TEXT", "JSON", "LONGTEXT", "ENUM"),
                platforms.columnTypes("GBASE 8S", "sqlmode=mysql"),
                "GBase 8s MySQL mode unions native and MySQL types");
        Assert.assertEquals(
                List.of("VARCHAR", "TEXT", "JSON"),
                platforms.columnTypes("GBASE 8S", "sqlmode=gbase"),
                "same-platform mode does not duplicate entries");
    }
}
