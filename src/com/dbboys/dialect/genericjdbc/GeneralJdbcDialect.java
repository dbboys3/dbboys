package com.dbboys.dialect.genericjdbc;

import com.dbboys.core.PlatformCapability;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.core.ConnectionAddressType;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.model.Connect;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLDecoder;
import java.sql.Driver;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class GeneralJdbcDialect implements DatabasePlatform, ConnectionSupport {
    private static final Logger log = LogManager.getLogger(GeneralJdbcDialect.class);
    private static final String DB_TYPE = "GENERAL JDBC";
    private static final Pattern ORACLE_THIN_HOST_PORT = Pattern.compile(
            "(?i)jdbc:oracle:thin:@(//)?([^:/;\\s]+):(\\d+)");
    private static final Pattern JDBC_USER_PARAM = Pattern.compile(
            "(?i)[?;&](user|username|UID)=([^;&?#]+)");

    private final MetadataRepository metadataRepository = new GeneralJdbcMetadataRepository();
    private final SqlexeRepository sqlexeRepository = new GeneralJdbcSqlexeRepository();
    private final DdlRepository ddlRepository = new GeneralJdbcDdlRepository();
    private final InstanceAdminRepository instanceAdminRepository = new GeneralJdbcInstanceAdminRepository();

    private static final java.util.Set<PlatformCapability> CAPABILITIES = java.util.Set.of(
            PlatformCapability.CAN_DROP_DATABASE,
            PlatformCapability.CREATE_SCHEMA_WITH_PASSWORD,
            PlatformCapability.SUPPORTS_CREATE_DATABASE_CHARSET,
            PlatformCapability.SUPPORTS_CREATE_DATABASE_STORAGE_SPACE,
            PlatformCapability.SUPPORTS_DATABASE_EXPORT,
            PlatformCapability.SUPPORTS_DATABASE_IMPORT,
            PlatformCapability.SUPPORTS_FUNCTIONS_FOLDER,
            PlatformCapability.SUPPORTS_PROCEDURES_FOLDER,
            PlatformCapability.SUPPORTS_RENAME_DATABASE_NODE,
            PlatformCapability.SUPPORTS_SCHEMA_EXPORT,
            PlatformCapability.SUPPORTS_SCHEMA_IMPORT_SCRIPT,
            PlatformCapability.SUPPORTS_SEQUENCES_FOLDER,
            PlatformCapability.SUPPORTS_SYNONYMS_FOLDER);

    @Override
    public java.util.Set<PlatformCapability> capabilities() {
        return CAPABILITIES;
    }

    @Override
    public String getDbType() {
        return DB_TYPE;
    }

    @Override
    public IconInfo iconInfo() {
        return new IconInfo(IconPaths.GENERAL_DATABASE_LOGO, 0.02805, 0.02805, "#005EC4");
    }

    @Override
    public ConnectionSupport connection() {
        return this;
    }

    @Override
    public ConnectionAddressType connectionAddressType() {
        return ConnectionAddressType.JDBC_URL;
    }

    @Override
    public ConnectionParams getConnectionParams(Connect connect) throws Exception {
        String url = connect == null ? "" : trimToEmpty(connect.getIp());
        if (url.isEmpty()) {
            throw new IllegalArgumentException("JDBC URL is empty");
        }
        String driverName = connect == null ? "" : trimToEmpty(connect.getDriver());
        if (driverName.isEmpty()) {
            throw new IllegalArgumentException("JDBC driver jar is not selected");
        }
        String jarFilePath = Path.of("extlib", DB_TYPE, driverName).toUri().toString();
        return new ConnectionParams(url, resolveDriverClassName(driverName), jarFilePath);
    }

    @Override
    public void sessionInit(java.sql.Connection conn, Connect connect) {
        // General JDBC does not require dialect-specific session initialization.
    }

    @Override
    public boolean supportsSessionInit() {
        return false;
    }

    @Override
    public String defaultConnectionProps() {
        return "[]";
    }

    @Override
    public String testConnectionSql() {
        return "SELECT 1";
    }

    @Override
    public boolean testConnection(Connection conn) {
        if (conn == null) {
            return false;
        }
        try {
            if (conn.isValid(3)) {
                return true;
            }
        } catch (SQLException ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            // Some general JDBC drivers do not implement isValid reliably; try SQL below.
        }
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(testConnectionSql())) {
            return rs.next();
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return false;
        }
    }








    @Override
    public MetadataRepository metadata() {
        return metadataRepository;
    }

    @Override
    public SqlexeRepository sql() {
        return sqlexeRepository;
    }

    @Override
    public DdlRepository ddl() {
        return ddlRepository;
    }

    @Override
    public InstanceAdminRepository admin() {
        return instanceAdminRepository;
    }

    @Override
    public SqlParser parser() {
        return new GeneralJdbcSqlParser();
    }

    private String resolveDriverClassName(String driverJarName) throws IOException {
        Path jarPath = Path.of("extlib", DB_TYPE, driverJarName);
        try (JarFile jarFile = new JarFile(jarPath.toFile())) {
            var serviceEntry = jarFile.getJarEntry("META-INF/services/java.sql.Driver");
            if (serviceEntry != null) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        jarFile.getInputStream(serviceEntry), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String className = trimToEmpty(stripComment(line));
                        if (!className.isEmpty()) {
                            return className;
                        }
                    }
                }
            }
            String fallback = findDriverClassByScanningJar(jarFile, jarPath);
            if (!fallback.isEmpty()) {
                return fallback;
            }
        }
        throw new IllegalArgumentException("No JDBC driver class found in " + driverJarName);
    }

    private String findDriverClassByScanningJar(JarFile jarFile, Path jarPath) throws IOException {
        List<String> candidates = new ArrayList<>();
        Enumeration<JarEntry> entries = jarFile.entries();
        while (entries.hasMoreElements()) {
            JarEntry entry = entries.nextElement();
            if (entry.isDirectory()) {
                continue;
            }
            String entryName = entry.getName();
            String lowerName = entryName.toLowerCase(Locale.ROOT);
            if (!entryName.endsWith(".class") || lowerName.contains("$")) {
                continue;
            }
            if (!lowerName.endsWith("driver.class")) {
                continue;
            }
            candidates.add(entryName.substring(0, entryName.length() - 6).replace('/', '.'));
        }
        if (candidates.isEmpty()) {
            return "";
        }
        try (URLClassLoader loader = new URLClassLoader(
                new URL[]{jarPath.toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            for (String candidate : candidates) {
                try {
                    Class<?> clazz = Class.forName(candidate, false, loader);
                    if (Driver.class.isAssignableFrom(clazz)) {
                        return candidate;
                    }
                } catch (Throwable ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    // try next candidate
                }
            }
        }
        return "";
    }

    private static String stripComment(String line) {
        if (line == null) {
            return "";
        }
        int idx = line.indexOf('#');
        return idx >= 0 ? line.substring(0, idx) : line;
    }

    private static String trimToEmpty(String text) {
        return text == null ? "" : text.trim();
    }

    /**
     * Best-effort host (and port if present) from a JDBC URL for default connection labels,
     * e.g. {@code jdbc:postgresql://127.0.0.1:5432/db} → {@code 127.0.0.1_5432}.
     * Returns {@code null} when no server endpoint can be inferred.
     */
    public static String suggestedHostPortLabelFromJdbcUrl(String jdbcUrl) {
        String u = trimToEmpty(jdbcUrl);
        if (u.isEmpty()) {
            return null;
        }
        int schemeSep = u.indexOf("://");
        if (schemeSep >= 0) {
            int authStart = schemeSep + 3;
            int authEnd = authorityEnd(u, authStart);
            if (authStart < authEnd) {
                String label = hostPortFromAuthority(u.substring(authStart, authEnd));
                if (label != null && !label.isEmpty()) {
                    return label;
                }
            }
        }
        Matcher om = ORACLE_THIN_HOST_PORT.matcher(u);
        if (om.find()) {
            return om.group(2) + "_" + om.group(3);
        }
        return null;
    }

    /**
     * Reads {@code user}, {@code username}, or {@code UID} from JDBC URL query / property segments.
     */
    public static String suggestedUsernameFromJdbcUrl(String jdbcUrl) {
        String u = trimToEmpty(jdbcUrl);
        if (u.isEmpty()) {
            return null;
        }
        Matcher m = JDBC_USER_PARAM.matcher(u);
        if (!m.find()) {
            return null;
        }
        String raw = m.group(2).trim();
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return raw;
        }
    }

    /**
     * Extract the database name from a JDBC URL (the path segment after the last "/").
     * e.g. jdbc:postgresql://127.0.0.1:5432/mydb -> mydb.
     * Also handles SQL Server "databaseName" parameter syntax.
     * Returns null when no database name can be inferred.
     */
    public static String suggestedDatabaseFromJdbcUrl(String jdbcUrl) {
        String u = trimToEmpty(jdbcUrl);
        if (u.isEmpty()) {
            return null;
        }
        // Try SQL Server style: ;databaseName=xxx or ;Database=xxx
        java.util.regex.Matcher ssMatcher = java.util.regex.Pattern.compile(
                "(?i);\\s*(database|db|databasename)\\s*=\\s*([^;&?#]+)").matcher(u);
        if (ssMatcher.find()) {
            String db = ssMatcher.group(2).trim();
            return db.isEmpty() ? null : db;
        }
        // Common format: .../databaseName[?param][;param]
        int slash = u.lastIndexOf('/');
        if (slash < 0 || slash == u.length() - 1) {
            return null;
        }
        int end = u.length();
        for (int k = slash + 1; k < u.length(); k++) {
            char c = u.charAt(k);
            if (c == '?' || c == ';' || c == '#') {
                end = k;
                break;
            }
        }
        String db = u.substring(slash + 1, end).trim();
        return db.isEmpty() ? null : db;
    }

    private static int authorityEnd(String u, int start) {
        for (int k = start; k < u.length(); k++) {
            char c = u.charAt(k);
            if (c == '/' || c == ';' || c == '?') {
                return k;
            }
        }
        return u.length();
    }

    private static String hostPortFromAuthority(String auth) {
        if (auth.isEmpty()) {
            return null;
        }
        if (auth.charAt(0) == '[') {
            int close = auth.indexOf(']');
            if (close <= 1) {
                return null;
            }
            String host = auth.substring(1, close);
            if (close + 1 < auth.length() && auth.charAt(close + 1) == ':') {
                String port = leadingDigits(auth.substring(close + 2));
                if (!port.isEmpty()) {
                    return host + "_" + port;
                }
            }
            return host;
        }
        int colon = auth.lastIndexOf(':');
        if (colon > 0) {
            String maybePort = auth.substring(colon + 1);
            if (maybePort.matches("\\d+")) {
                return auth.substring(0, colon) + "_" + maybePort;
            }
        }
        return auth;
    }

    private static String leadingDigits(String s) {
        int i = 0;
        while (i < s.length() && Character.isDigit(s.charAt(i))) {
            i++;
        }
        return i > 0 ? s.substring(0, i) : "";
    }
}
