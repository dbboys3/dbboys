package com.dbboys.infra.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Locale;
import java.util.Map;


/**
 * Per-user application data locations for portable secrets and tokens.
 */
public final class UserDataPaths {

    private static final String APP_DIR = "dbboys";

    private UserDataPaths() {
    }

    public static Path appDataDir() {
        String override = System.getProperty("dbboys.datadir", "").trim();
        if (!override.isEmpty()) {
            return Path.of(override).toAbsolutePath().normalize();
        }
        return resolveAppDataDir(
                System.getProperty("os.name", ""),
                System.getenv(),
                Path.of(System.getProperty("user.home", ".")));
    }

    static Path resolveAppDataDir(
            String osName, Map<String, String> env, Path userHome) {
        String os = osName == null
                ? "" : osName.toLowerCase(Locale.ROOT);
        Path root;
        if (os.contains("win")) {
            String localAppData = env.get("LOCALAPPDATA");
            root = localAppData == null || localAppData.isBlank()
                    ? userHome.resolve("AppData").resolve("Local")
                    : Path.of(localAppData);
        } else if (os.contains("mac") || os.contains("darwin")) {
            root = userHome.resolve("Library").resolve("Application Support");
        } else {
            String xdgDataHome = env.get("XDG_DATA_HOME");
            if (xdgDataHome != null && !xdgDataHome.isBlank()
                    && Path.of(xdgDataHome).isAbsolute()) {
                root = Path.of(xdgDataHome);
            } else {
                root = userHome.resolve(".local").resolve("share");
            }
        }
        return root.resolve(APP_DIR).toAbsolutePath().normalize();
    }

    public static Path keyFile() {
        String override = System.getProperty("dbboys.keyfile", "").trim();
        if (!override.isEmpty()) {
            return Path.of(override).toAbsolutePath().normalize();
        }
        return appDataDir().resolve("keys").resolve("dbboys.key");
    }

    public static Path tokensDir() {
        return appDataDir().resolve("tokens");
    }

    public static void ensurePrivateDirectory(Path directory) throws IOException {
        Files.createDirectories(directory);
        try {
            Files.setPosixFilePermissions(
                    directory, PosixFilePermissions.fromString("rwx------"));
        } catch (UnsupportedOperationException ignored) {
            // Windows uses inherited user ACLs from LOCALAPPDATA.
        }
    }

    public static void restrictOwnerOnly(Path file) {
        try {
            Files.setPosixFilePermissions(
                    file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows and filesystems without POSIX permissions keep inherited ACLs.
        }
    }
}
