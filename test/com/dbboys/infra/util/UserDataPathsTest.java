package com.dbboys.infra.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.nio.file.Path;
import java.util.Map;

public class UserDataPathsTest {

    @Test
    public void resolvesPerUserDirectoriesOnSupportedPlatforms() {
        Path home = Path.of(System.getProperty("user.home"));

        Path windowsRoot = home.resolve("LocalAppData");
        Assert.assertEquals(
                windowsRoot.resolve("dbboys").toAbsolutePath().normalize(),
                UserDataPaths.resolveAppDataDir(
                        "Windows 11", Map.of(
                                "LOCALAPPDATA", windowsRoot.toString()), home),
                "Windows uses LOCALAPPDATA");

        Path macRoot = home.resolve("Library")
                .resolve("Application Support").resolve("dbboys");
        Assert.assertEquals(
                macRoot.toAbsolutePath().normalize(),
                UserDataPaths.resolveAppDataDir(
                        "Mac OS X", Map.of(), home),
                "macOS uses Application Support");

        Path xdgRoot = home.resolve("custom-xdg");
        Assert.assertEquals(
                xdgRoot.resolve("dbboys").toAbsolutePath().normalize(),
                UserDataPaths.resolveAppDataDir(
                        "Linux", Map.of(
                                "XDG_DATA_HOME", xdgRoot.toString()), home),
                "Linux honors XDG_DATA_HOME");
        Assert.assertEquals(
                home.resolve(".local").resolve("share").resolve("dbboys")
                        .toAbsolutePath().normalize(),
                UserDataPaths.resolveAppDataDir(
                        "Linux", Map.of(), home),
                "Linux falls back to ~/.local/share");
    }

    @Test
    public void overrideKeepsSecretsUnderOnePerUserDirectory() {
        String oldDataDir = System.getProperty("dbboys.datadir");
        String oldKeyFile = System.getProperty("dbboys.keyfile");
        Path override = Path.of(System.getProperty("user.home"))
                .resolve("dbboys-user-data-test");
        try {
            System.setProperty("dbboys.datadir", override.toString());
            System.clearProperty("dbboys.keyfile");
            Assert.assertEquals(override.resolve("tokens").toAbsolutePath().normalize(),
                    UserDataPaths.tokensDir(), "tokens live under user data");
            Assert.assertEquals(
                    override.resolve("keys").resolve("dbboys.key")
                            .toAbsolutePath().normalize(),
                    UserDataPaths.keyFile(), "key lives under user data");
        } finally {
            restoreProperty("dbboys.datadir", oldDataDir);
            restoreProperty("dbboys.keyfile", oldKeyFile);
        }
    }

    private static void restoreProperty(String name, String value) {
        if (value == null) {
            System.clearProperty(name);
        } else {
            System.setProperty(name, value);
        }
    }
}
