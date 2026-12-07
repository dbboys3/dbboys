import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.model.Connect;
import com.dbboys.model.SshConnect;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Shared loader for live-test connection names and installation settings from
 * {@code test/live-test/live-test.properties}.
 *
 * <p>Database and SSH credentials are loaded from {@code data/dbboys.dat}.
 * The committed properties file contains only names and non-sensitive test
 * settings.</p>
 */
final class LiveTestConfig {

    static final int SSH_TIMEOUT_MS = 15_000;
    private static final String CONFIG_PATH_PROPERTY = "dbboys.live.config";
    private static final String CONFIG_PATH_ENV = "DBBOYS_LIVE_TEST_CONFIG";
    private static final Path DEFAULT_CONFIG_PATH = Path.of(
            "test", "live-test", "live-test.properties");
    private static final Properties PROPERTIES = load();

    private LiveTestConfig() {
    }

    static String required(String key) {
        String value = value(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "Missing live-test setting: " + key + " (config: " + configPath() + ")");
        }
        return value.trim();
    }

    static Connect savedConnection(String name) {
        String connectionName = required("db." + name + ".connection");
        for (Connect connect : LocalDbRepository.getConnectLeafs()) {
            if (connectionName.equals(connect.getName())) {
                return connect;
            }
        }
        throw new IllegalStateException(
                "Saved connection not found: " + connectionName
                        + " (configure db." + name + ".connection)");
    }

    static SshConnect savedSsh(String name) {
        String connectionName = required("ssh." + name + ".connection");
        for (SshConnect connect : LocalDbRepository.getAllSsh()) {
            if (connectionName.equals(connect.getName())) {
                return connect;
            }
        }
        throw new IllegalStateException(
                "Saved SSH connection not found: " + connectionName
                        + " (configure ssh." + name + ".connection)");
    }

    static int sshPort(SshConnect connect) {
        String port = connect.getPort();
        if (port == null || port.isBlank()) {
            return 22;
        }
        try {
            return Integer.parseInt(port.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException(
                    "Invalid SSH port for saved connection: " + connect.getName(), e);
        }
    }

    private static String value(String key) {
        return PROPERTIES.getProperty(key);
    }

    private static Path configPath() {
        String override = System.getProperty(CONFIG_PATH_PROPERTY);
        if (override == null || override.isBlank()) {
            override = System.getenv(CONFIG_PATH_ENV);
        }
        return override == null || override.isBlank()
                ? DEFAULT_CONFIG_PATH
                : Path.of(override);
    }

    private static Properties load() {
        Path path = configPath();
        if (!Files.isRegularFile(path)) {
            throw new IllegalStateException(
                    "Live-test config not found: " + path.toAbsolutePath());
        }
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
            return properties;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read live-test config: " + path, e);
        }
    }

}
