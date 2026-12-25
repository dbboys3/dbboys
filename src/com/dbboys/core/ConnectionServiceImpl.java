package com.dbboys.core;

import com.dbboys.core.ChangeDatabaseFailureKind;
import com.dbboys.core.ConnectionService;
import com.dbboys.core.ConnectionSupport;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.NamedServerConnectionCapability;
import com.dbboys.core.ReconnectFallbackCapability;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.MD5Util;
import com.dbboys.infra.ssh.SshTunnel;
import com.dbboys.infra.ssh.SshTunnelUtil;
import com.dbboys.infra.ssh.SshUtil;
import com.dbboys.infra.ssh.SshConnectionWrapper;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.db.MetadataLoadTimeout;
import com.dbboys.model.*;

import java.nio.file.Files;
import java.net.URL;
import java.net.URLClassLoader;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.client.session.forward.ExplicitPortForwardingTracker;
import org.apache.sshd.common.util.net.SshdSocketAddress;
import org.apache.sshd.core.CoreModuleProperties;
import org.json.JSONArray;
import org.json.JSONObject;

public class ConnectionServiceImpl implements ConnectionService {
    private static final Logger log = LogManager.getLogger(ConnectionServiceImpl.class);
    private static final String PROP_DB_LOCALE = "DB_LOCALE";
    private static final String PROP_IFX_ISOLATION_LEVEL = "IFX_ISOLATION_LEVEL";
    private static final String PROP_IFX_TRIMTRAILINGSPACES = "IFX_TRIMTRAILINGSPACES";
    private static final Map<String, Driver> DRIVER_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, URLClassLoader> LOADER_CACHE = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ClientSession> sshSessionCache = new ConcurrentHashMap<>();
    private final DatabasePlatformResolver platformResolver;

    public ConnectionServiceImpl() {
        this(PlatformResolvers.get());
    }

    public ConnectionServiceImpl(DatabasePlatformResolver platformResolver) {
        this.platformResolver = platformResolver != null ? platformResolver : PlatformResolvers.get();
    }

    private ClientSession getOrCreateSshSession(Connect connect) throws Exception {
        // Remove disconnected sessions from cache
        sshSessionCache.values().removeIf(s -> !s.isOpen());
        String cacheKey = buildSshCacheKey(connect);
        ClientSession session = sshSessionCache.get(cacheKey);
        if (session != null && session.isOpen()) {
            return session;
        }
        int sshPort = connect.getSshPort() != null && !connect.getSshPort().isBlank()
                ? Integer.parseInt(connect.getSshPort().trim()) : 22;
        if (connect.isSshAuthKey()) {
            session = SshUtil.getKeySession(connect.getSshUser(), connect.getSshHost(), sshPort,
                    connect.getSshKeyPath(), connect.getSshKeyPassphrase(), 20000);
        } else {
            session = SshUtil.getPasswordSession(connect.getSshUser(), connect.getSshHost(), sshPort,
                    connect.getSshPassword(), 20000);
        }
        // 保活：30 秒一次心跳，连续 5 次无响应视为断开（与原 JSch 配置一致）
        CoreModuleProperties.HEARTBEAT_INTERVAL.set(session, Duration.ofSeconds(30));
        CoreModuleProperties.HEARTBEAT_NO_REPLY_MAX.set(session, 5);
        sshSessionCache.put(cacheKey, session);
        log.info("SSH session created (cached): {}@{}:{}",
                connect.getSshUser(), connect.getSshHost(), sshPort);
        return session;
    }

    @Override
    public void invalidateSshSession(Connect connect) {
        String cacheKey = buildSshCacheKey(connect);
        ClientSession session = sshSessionCache.remove(cacheKey);
        if (session != null && session.isOpen()) {
            session.close(false);
        }
    }

    /** Build a cache key from all SSH connection parameters.
     *  Changing any parameter (password, key path, passphrase, auth type, etc.)
     *  produces a different key and forces a new SSH session. */
    private static String buildSshCacheKey(Connect connect) {
        String user = connect.getSshUser() != null ? connect.getSshUser() : "";
        String host = connect.getSshHost() != null ? connect.getSshHost() : "";
        String sshPort = connect.getSshPort() != null && !connect.getSshPort().isBlank()
                ? connect.getSshPort().trim() : "22";
        String password = connect.getSshPassword() != null ? connect.getSshPassword() : "";
        String authType = connect.getSshAuthType() != null ? connect.getSshAuthType() : "password";
        String keyPath = connect.getSshKeyPath() != null ? connect.getSshKeyPath() : "";
        String passphrase = connect.getSshKeyPassphrase() != null ? connect.getSshKeyPassphrase() : "";
        return String.format("%s@%s:%s:%s:%s:%s:%s",
                user, host, sshPort, password, keyPath, passphrase, authType);
    }

    @Override
    public Connection createConnection(Connect connect) throws Exception {
        return createConnection(connect, false);
    }

    @Override
    public Connection createConnectionWithoutTrimTrailingSpaces(Connect connect) throws Exception {
        return createConnection(connect, true);
    }

    private Connection createConnection(Connect connect, boolean ignoreTrimTrailingSpaces) throws Exception {
        SshTunnel tunnel = null;
        String originalIp = null;
        String originalPort = null;
        try {
            if (connect.getSshEnabled() != null && connect.getSshEnabled()) {
                originalIp = connect.getIp();
                originalPort = connect.getPort();
                int sshPort = connect.getSshPort() != null && !connect.getSshPort().isBlank()
                        ? Integer.parseInt(connect.getSshPort().trim()) : 22;
                int remotePort = originalPort != null && !originalPort.isBlank()
                        ? Integer.parseInt(originalPort.trim()) : 0;
                ClientSession sharedSession = getOrCreateSshSession(connect);
                ExplicitPortForwardingTracker tracker = sharedSession.createLocalPortForwardingTracker(
                        new SshdSocketAddress("127.0.0.1", 0), new SshdSocketAddress(originalIp, remotePort));
                tunnel = new SshTunnel(sharedSession, tracker, true);
                // Point JDBC to local tunnel endpoint
                connect.setIp("127.0.0.1");
                connect.setPort(String.valueOf(tunnel.getLocalPort()));
            }
            DatabasePlatform dialect = platformResolver.requirePlatform(connect);
            ConnectionSupport.ConnectionParams params = dialect.connection().getConnectionParams(connect);
            Driver driver = getOrLoadDriver(params.getDriverClassName(), params.getJarFilePath(), params.getExtraJarPaths());
            Properties info = buildConnectionProperties(connect, ignoreTrimTrailingSpaces);
            dialect.connection().customizeConnectionProperties(connect, info);
            Connection conn = driver.connect(params.getUrl(), info);
            if (conn == null) {
                throw new SQLException(buildDriverRejectedUrlMessage(params, driver));
            }
            if (tunnel != null) {
                conn = new SshConnectionWrapper(conn, tunnel, false);
            }
            connect.setConnectionTester(dialect.connection()::testConnection);
            return conn;
        } catch (Exception e) {
            if (tunnel != null) {
                SshTunnelUtil.closeTunnel(tunnel);
            }
            throw e;
        } finally {
            // Restore original ip/port on the Connect object
            if (originalIp != null) {
                connect.setIp(originalIp);
            }
            if (originalPort != null) {
                connect.setPort(originalPort);
            }
        }
    }

    static Properties buildConnectionProperties(Connect connect, boolean ignoreTrimTrailingSpaces) {
        Properties info = new Properties();
        info.setProperty("user", connect.getUsername());
        info.setProperty("password", connect.getPassword());
        JSONArray jsonArray = new JSONArray(connect.getProps());
        for (int i = 0; i < jsonArray.length(); i++) {
            JSONObject jsonObject = jsonArray.getJSONObject(i);
            String propName = jsonObject.getString("propName");
            String propValue = jsonObject.getString("propValue");
            if (ignoreTrimTrailingSpaces && PROP_IFX_TRIMTRAILINGSPACES.equalsIgnoreCase(propName)) {
                continue;
            }
            if (propValue != null && (!propValue.equals(""))) {
                info.setProperty(propName, propValue);
            }
        }
        return info;
    }

    private Driver getOrLoadDriver(String className, String jarFilePath, java.util.List<String> extraJarPaths) throws Exception {
        if (className == null || jarFilePath == null) {
            throw new IllegalArgumentException("className/jarFilePath is null");
        }
        String extraSuffix = extraJarPaths == null || extraJarPaths.isEmpty() ? "" : "|" + String.join(",", extraJarPaths);
        String key = className + "|" + jarFilePath + extraSuffix;
        Driver cached = DRIVER_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        String loaderKey = jarFilePath + extraSuffix;
        synchronized (DRIVER_CACHE) {
            cached = DRIVER_CACHE.get(key);
            if (cached != null) {
                return cached;
            }
            URLClassLoader loader = LOADER_CACHE.get(loaderKey);
            if (loader == null) {
                int extraCount = extraJarPaths == null ? 0 : extraJarPaths.size();
                URL[] urls = new URL[1 + extraCount];
                urls[0] = new URL(jarFilePath);
                for (int i = 0; i < extraCount; i++) {
                    urls[i + 1] = new URL(extraJarPaths.get(i));
                }
                loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
                LOADER_CACHE.put(loaderKey, loader);
            }
            Driver driver = (Driver) Class.forName(className, true, loader).getDeclaredConstructor().newInstance();
            DRIVER_CACHE.put(key, driver);
            return driver;
        }
    }
    public Connection getConnectionWithSessionInit(Connect connect) throws Exception {
        SshTunnel tunnel = null;
        String originalIp = null;
        String originalPort = null;
        try {
            if (connect.getSshEnabled() != null && connect.getSshEnabled()) {
                originalIp = connect.getIp();
                originalPort = connect.getPort();
                int sshPort = connect.getSshPort() != null && !connect.getSshPort().isBlank()
                        ? Integer.parseInt(connect.getSshPort().trim()) : 22;
                int remotePort = originalPort != null && !originalPort.isBlank()
                        ? Integer.parseInt(originalPort.trim()) : 0;
                ClientSession sharedSession = getOrCreateSshSession(connect);
                ExplicitPortForwardingTracker tracker = sharedSession.createLocalPortForwardingTracker(
                        new SshdSocketAddress("127.0.0.1", 0), new SshdSocketAddress(originalIp, remotePort));
                tunnel = new SshTunnel(sharedSession, tracker, true);
                connect.setIp("127.0.0.1");
                connect.setPort(String.valueOf(tunnel.getLocalPort()));
            }
            DatabasePlatform dialect = platformResolver.requirePlatform(connect);
            ConnectionSupport.ConnectionParams params = dialect.connection().getConnectionParams(connect);
            Driver driver = getOrLoadDriver(params.getDriverClassName(), params.getJarFilePath(), params.getExtraJarPaths());
            Properties info = buildConnectionProperties(connect, shouldIgnoreTrimTrailingSpaces(connect));
            dialect.connection().customizeConnectionProperties(connect, info);
            Connection conn = driver.connect(params.getUrl(), info);
            if (conn == null) {
                throw new SQLException(buildDriverRejectedUrlMessage(params, driver));
            }
            if (tunnel != null) {
                conn = new SshConnectionWrapper(conn, tunnel, false);
            }
            // Read the fresh session's SQLMODE before applying any dialect
            // database/schema context initialization.
            probeSqlMode(connect, conn);
            initializeSessionIfSupported(connect, conn);
            ConnectionService.applyJdbcReadOnly(conn, connect);
            connect.setConnectionTester(dialect.connection()::testConnection);
            return conn;
        } catch (Exception e) {
            if (tunnel != null) {
                SshTunnelUtil.closeTunnel(tunnel);
            }
            throw e;
        } finally {
            if (originalIp != null) {
                connect.setIp(originalIp);
            }
            if (originalPort != null) {
                connect.setPort(originalPort);
            }
        }
    }

    private String buildDriverRejectedUrlMessage(ConnectionSupport.ConnectionParams params, Driver driver) {
        String url = params == null ? "" : params.getUrl();
        String driverClass = params == null ? "" : params.getDriverClassName();
        String driverName = driver == null ? driverClass : driver.getClass().getName();
        String lowerDriver = driverName == null ? "" : driverName.toLowerCase();
        String example = jdbcUrlExample(lowerDriver);
        String exampleText = example.isEmpty()
                ? ""
                : "\n" + I18n.t("createconnect.error.jdbc_url_rejected.example", "示例：%s").formatted(example);
        return I18n.t(
                "createconnect.error.jdbc_url_rejected",
                "JDBC URL格式不匹配，当前驱动无法处理该URL。\n驱动：%s\nURL：%s\n请确认已选择正确驱动，并填写完整JDBC URL。%s"
        ).formatted(driverName, url, exampleText);
    }

    private String jdbcUrlExample(String lowerDriver) {
        if (lowerDriver == null) {
            return "";
        }
        if (lowerDriver.contains("mysql")) {
            return "jdbc:mysql://127.0.0.1:3306/database";
        }
        if (lowerDriver.contains("postgresql")) {
            return "jdbc:postgresql://127.0.0.1:5432/database";
        }
        if (lowerDriver.contains("oracle")) {
            return "jdbc:oracle:thin:@//127.0.0.1:1521/service";
        }
        if (lowerDriver.contains("sqlserver")) {
            return "jdbc:sqlserver://127.0.0.1:1433;databaseName=database";
        }
        if (lowerDriver.contains("sqlite")) {
            return "jdbc:sqlite:/path/to/database.db";
        }
        return "";
    }

    private boolean shouldIgnoreTrimTrailingSpaces(Connect connect) {
        return supportsConnectionProperty(connect, PROP_IFX_TRIMTRAILINGSPACES);
    }

    public void changeCommitMode(Connection conn, int commitChoiceBoxIndex) throws SQLException {
        if (commitChoiceBoxIndex == 0) {
            conn.setAutoCommit(true);
        } else if (commitChoiceBoxIndex == 1) {
            conn.setAutoCommit(false);
        }
    }

    private void initializeSessionIfSupported(Connect connect, Connection conn) {
        if (connect == null || conn == null) {
            return;
        }
        DatabasePlatform dialect = platformResolver.getPlatform(connect.getDbtype());
        if (dialect != null && dialect.connection().supportsSessionInit()) {
            try {
                dialect.connection().sessionInit(conn, connect);
            } catch (Exception e) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
                // ignore
            }
        }
    }

    public ChangeDefaultDatabaseResult changeDefaultDatabase(Connect connect, CatalogNode database, boolean sessionInitOnReconnect) {
        return changeDatabase(connect, database, sessionInitOnReconnect, true);
    }

    public ChangeDefaultDatabaseResult changeSessionDatabase(Connect connect, CatalogNode database, boolean sessionInitOnReconnect) {
        return changeDatabase(connect, database, sessionInitOnReconnect, false);
    }

    private ChangeDefaultDatabaseResult changeDatabase(Connect connect,
                                                       CatalogNode database,
                                                       boolean sessionInitOnReconnect,
                                                       boolean persistDefaultDatabase) {
        ChangeDefaultDatabaseResult result = new ChangeDefaultDatabaseResult();
        if (connect == null || database == null) {
            result.setSuccess(false);
            return result;
        }
        DatabasePlatform dialect = platformResolver.getPlatform(connect.getDbtype());
        if (dialect == null) {
            result.setSuccess(false);
            return result;
        }
        String previousDatabase = connect.getCatalog();
        String previousSessionDatabase = connect.getSessionCatalog();
        if (requiresDatabaseLocaleReconnect(connect, database, dialect)) {
            return reconnectDatabase(connect, database, dialect,
                    sessionInitOnReconnect, persistDefaultDatabase,
                    previousDatabase, previousSessionDatabase, result);
        }
        try {
            platformResolver.metadata(connect).changeDatabase(connect.getConn(), database.getName());
            applyTargetDatabase(dialect, connect, database, persistDefaultDatabase);
            if (!dialect.isSystemDatabase(database.getName())) {
                applySupportedConnectionProperty(connect, PROP_DB_LOCALE, database.getDbLocale());
            }
            adjustDefaultDatabaseIsolationLevel(connect, database, persistDefaultDatabase);
            if (persistDefaultDatabase) {
                LocalDbRepository.updateConnect(connect);
            }
            result.setSuccess(true);
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            ChangeDatabaseFailureKind kind = dialect.connection().classifyChangeDatabaseFailure(e);
            if (kind == ChangeDatabaseFailureKind.DISCONNECTED) {
                result.setDisconnected(true);
            } else if (kind == ChangeDatabaseFailureKind.RETRY_WITH_NEW_CONNECTION) {
                reconnectDatabase(connect, database, dialect,
                        sessionInitOnReconnect, persistDefaultDatabase,
                        previousDatabase, previousSessionDatabase, result);
            } else {
                recoverFailedChangeDatabaseSession(connect, dialect, previousSessionDatabase, previousDatabase);
                result.setErrorCode(e.getErrorCode());
                result.setErrorMessage(e.getMessage());
            }
        }
        return result;
    }

    private boolean requiresDatabaseLocaleReconnect(Connect connect, CatalogNode database,
                                                    DatabasePlatform dialect) {
        if (connect == null || database == null || dialect == null
                || dialect.isSystemDatabase(database.getName())) {
            return false;
        }
        ConnectionSupport connectionSupport = dialect.connection();
        if (!connectionSupport.reconnectWhenConnectionPropertyChanges(PROP_DB_LOCALE)) {
            return false;
        }
        String desired = connectionSupport.normalizeConnectionPropertyValue(
                PROP_DB_LOCALE, database.getDbLocale());
        if (desired == null || desired.isBlank()) {
            return false;
        }
        String current = connectionSupport.normalizeConnectionPropertyValue(
                PROP_DB_LOCALE, connect.getPropByName(PROP_DB_LOCALE));
        return current == null || current.isBlank() || !current.equalsIgnoreCase(desired);
    }

    /**
     * GBase 8s DB_LOCALE is fixed when the JDBC connection is created. Switching
     * directly avoids waiting for a locale-mismatch error and a second attempt.
     */
    private ChangeDefaultDatabaseResult reconnectDatabase(
            Connect connect, CatalogNode database, DatabasePlatform dialect,
            boolean sessionInitOnReconnect, boolean persistDefaultDatabase,
            String previousDatabase, String previousSessionDatabase,
            ChangeDefaultDatabaseResult result) {
        Connection oldConn = connect.getConn();
        String previousProps = connect.getProps();
        try {
            applyTargetDatabase(dialect, connect, database, persistDefaultDatabase);
            if (!dialect.isSystemDatabase(database.getName())) {
                applySupportedConnectionProperty(connect, PROP_DB_LOCALE, database.getDbLocale());
            }
            adjustDefaultDatabaseIsolationLevel(connect, database, persistDefaultDatabase);
            Connect reconnectConnect = new Connect(connect);
            if (shouldIgnoreIsolationLevel(database)) {
                applySupportedConnectionProperty(reconnectConnect, PROP_IFX_ISOLATION_LEVEL, "");
            }
            Connection newConn = sessionInitOnReconnect
                    ? getConnectionWithSessionInit(reconnectConnect)
                    : createConnection(reconnectConnect);
            connect.setConnPreserveKeepAlive(newConn);
            closeConnectionQuietly(oldConn);
            if (persistDefaultDatabase) {
                LocalDbRepository.updateConnect(connect);
            }
            result.setSuccess(true);
            result.setReconnected(true);
        } catch (Exception ex) {
            log.error("Exception caught and handled by fallback (no rethrow)", ex);
            connect.setConnPreserveKeepAlive(oldConn);
            connect.setCatalog(previousDatabase);
            connect.setSessionCatalog(previousSessionDatabase);
            connect.setProps(previousProps);
            recoverFailedChangeDatabaseSession(
                    connect, dialect, previousSessionDatabase, previousDatabase);
            applyReconnectFailure(result, ex);
        }
        return result;
    }

    public String modifyProps(Connect connect, String propName, String propValue) {
        if (connect == null) {
            return null;
        }
        return platformResolver.requirePlatform(connect).connection().modifyProps(connect, propName, propValue);
    }

    private void adjustDefaultDatabaseIsolationLevel(Connect connect,
                                                     CatalogNode database,
                                                     boolean persistDefaultDatabase) {
        if (!persistDefaultDatabase || !supportsConnectionProperty(connect, PROP_IFX_ISOLATION_LEVEL)) {
            return;
        }
        if (shouldIgnoreIsolationLevel(database)) {
            applySupportedConnectionProperty(connect, PROP_IFX_ISOLATION_LEVEL, "");
            return;
        }
        String isolationLevel = connect.getPropByName(PROP_IFX_ISOLATION_LEVEL);
        if (isolationLevel == null || isolationLevel.trim().isEmpty()) {
            //applySupportedConnectionProperty(connect, PROP_IFX_ISOLATION_LEVEL, "5");
        }
    }

    public String setConnectInfo(Connect connect) throws Exception {
        DatabasePlatform dialect = platformResolver.requirePlatform(connect);
        try (Connection connection = getConnectionWithSessionInit(connect)) {
            String primaryInstance = dialect.populateConnectInfo(connection, connect);
            if (connect.getDriver() != null && !connect.getDriver().isEmpty()) {
                try {
                    connect.setDrivermd5(MD5Util.getMD5Checksum(
                            Paths.get("extlib/" + connect.getDbtype() + "/" + connect.getDriver()).toFile().getAbsolutePath()));
                } catch (Exception e) {
                    log.debug("Driver md5 skipped", e);
                }
            }
            return primaryInstance;
        }
    }

    @Override
    public String refreshRuntimeConnectInfo(Connect connect) throws Exception {
        String primaryInstance = setConnectInfo(connect);
        populateNamedServerAddressInfo(connect, primaryInstance);
        return primaryInstance;
    }

    /** 探测支持兼容模式平台的当前 sqlmode，写入连接的运行时属性供界面展示；不支持/失败置空。 */
    private void probeSqlMode(Connect connect, Connection probeConnection) {
        // 显式配置优先：连接属性中配置了 SQLMODE 时直接使用，不再探测
        String sqlmode = SqlModeCapability.sqlModeFromProps(connect);
        if (sqlmode != null) {
            connect.setSqlmode(sqlmode);
            return;
        }
        sqlmode = "";
        try {
            if (probeConnection != null
                    && platformResolver.sqlexe(connect) instanceof SqlModeCapability capability) {
                String currentMode = capability.currentSqlMode(probeConnection);
                sqlmode = currentMode == null ? "" : currentMode;
            }
        } catch (Exception e) {
            log.debug("sqlmode probe skipped", e);
        }
        connect.setSqlmode(sqlmode);
    }

    private void populateNamedServerAddressInfo(Connect connect, String primaryInstance) {
        if (connect == null) {
            return;
        }
        String namedServerProp = platformResolver.capability(connect, NamedServerConnectionCapability.class)
                .map(NamedServerConnectionCapability::namedServerPropertyName)
                .orElse("");
        if (namedServerProp.isEmpty()) {
            return;
        }
        String groupName = connect.getPropByName(namedServerProp);
        if (groupName == null || groupName.isBlank()) {
            return;
        }
        if (primaryInstance == null || primaryInstance.isBlank()) {
            return;
        }
        try {
            String sqlhostsContent = Files.readString(Paths.get("extlib", connect.getDbtype(), "sqlhosts"));
            String normalizedInstance = primaryInstance.trim();
            String normalizedGroup = groupName.trim();
            for (String line : sqlhostsContent.split("\\R")) {
                if (line == null || line.isBlank()) {
                    continue;
                }
                String trimmed = line.trim();
                if (trimmed.startsWith("#")) {
                    continue;
                }
                String[] parts = trimmed.split("\\s+");
                if (parts.length < 5) {
                    continue;
                }
                if (!normalizedInstance.equals(parts[0])) {
                    continue;
                }
                boolean inGroup = false;
                for (int i = 4; i < parts.length; i++) {
                    if (("g=" + normalizedGroup).equalsIgnoreCase(parts[i])) {
                        inGroup = true;
                        break;
                    }
                }
                if (!inGroup) {
                    continue;
                }
                connect.setIp(parts[2].trim());
                connect.setPort(parts[3].trim());
                connect.setInfo(replaceInfoValue(connect.getInfo(), namedServerProp, normalizedInstance));
                return;
            }
        } catch (Exception e) {
            log.debug("Populate named-server address info skipped", e);
        }
    }

    private String replaceInfoValue(String info, String key, String value) {
        if (info == null || info.isBlank() || key == null || key.isBlank()) {
            return info;
        }
        Pattern pattern = Pattern.compile("(?m)^(" + Pattern.quote(key) + "\\s+)\\S+\\s*$");
        Matcher matcher = pattern.matcher(info);
        if (matcher.find()) {
            return matcher.replaceAll("$1" + Matcher.quoteReplacement(value == null ? "" : value));
        }
        String suffix = info.endsWith("\n") ? "" : "\n";
        return info + suffix + String.format("%-30s", key) + (value == null ? "" : value) + "\n";
    }

    public Boolean testConn(Connect connect) {
        if (connect.getConn() == null) {
            return false;
        }
        DatabasePlatform dialect = platformResolver.getPlatform(connect.getDbtype());
        if (dialect == null) {
            return false;
        }
        try {
            return dialect.connection().testConnection(connect.getConn());
        } catch (Exception e) {
            log.error("Operation failed", e);
            return false;
        }
    }

    private static class ConnectionLease {
        private final Connection conn;
        private final boolean shouldClose;

        private ConnectionLease(Connection conn, boolean shouldClose) {
            this.conn = conn;
            this.shouldClose = shouldClose;
        }
    }

    private ConnectionLease acquireConnection(Connect connect, CatalogNode database) throws Exception {
        Connection conn = connect.getConn();
        var repo = platformResolver.metadata(connect);
        // 三层目录模型（库-模式-表）：模式节点先落到所属库的连接（必要时重连），再切模式
        String parentDb = (database instanceof com.dbboys.model.Schema s) ? s.getParentDb() : null;
        if (parentDb != null && !parentDb.isBlank()) {
            ConnectionLease dbLease = acquireConnection(connect, new Database(parentDb));
            try {
                repo.setDatabase(dbLease.conn, database.getName());
                return new ConnectionLease(dbLease.conn, dbLease.shouldClose);
            } catch (Exception e) {
                if (dbLease.shouldClose) {
                    closeConnectionQuietly(dbLease.conn);
                }
                throw e;
            }
        }
        try {
            repo.setDatabase(conn, database.getName());
            return new ConnectionLease(conn, false);
        } catch (SQLException e) {
            log.debug("Cross-database switch fallback to reconnect: {}", e.getMessage());
            DatabasePlatform dialect = platformResolver.getPlatform(connect.getDbtype());
            String fallback = resolveReconnectFallbackDatabase(dialect, connect);
            if (dialect != null
                    && dialect.connection().classifyChangeDatabaseFailure(e) == ChangeDatabaseFailureKind.RETRY_WITH_NEW_CONNECTION
                    && fallback != null) {
                repo.setDatabase(connect.getConn(), fallback);
                Connect connect1 = new Connect(connect);
                dialect.connection().setSessionCatalog(connect1, database.getName());
                applySupportedConnectionProperty(connect1, PROP_DB_LOCALE, database.getDbLocale());
                if (shouldIgnoreIsolationLevel(database)) {  // 如果数据库日志为nolog，则不设置隔离级别，否则连接报错-256
                    applySupportedConnectionProperty(connect1, PROP_IFX_ISOLATION_LEVEL, "");
                }
                Connection newConn = getConnectionWithSessionInit(connect1);
                if (!dialect.connection().supportsSessionInit()) {
                    repo.setDatabase(newConn, database.getName());
                }
                return new ConnectionLease(newConn, true);
            }
            throw e;
        }
    }

    private void applyTargetDatabase(DatabasePlatform dialect,
                                     Connect connect,
                                     CatalogNode database,
                                     boolean persistDefaultDatabase) {
        if (dialect == null || connect == null || database == null) {
            return;
        }
        // 三层目录模型：模式节点的目标库 = catalog 记所属库、sessionCatalog 记模式
        String parentDb = (database instanceof com.dbboys.model.Schema s) ? s.getParentDb() : null;
        if (parentDb != null && !parentDb.isBlank()) {
            connect.setCatalog(parentDb);
            connect.setSessionCatalog(database.getName());
            return;
        }
        if (persistDefaultDatabase) {
            connect.setCatalog(database.getName());
            if ("ORACLE".equalsIgnoreCase(dialect.getDbType())) {
                connect.setSessionCatalog("");
            } else {
                connect.setSessionCatalog(database.getName());
            }
            return;
        }
        dialect.connection().setSessionCatalog(connect, database.getName());
    }

    public <T> T withMetaSession(Connect connect, CatalogNode database, SqlWork<T> action) throws Exception {
        if (connect == null) {
            return null;
        }
        if (database == null) {
            return action.apply(connect.getConn());
        }
        ConnectionLease lease = acquireConnection(connect, database);
        try {
            return action.apply(lease.conn);
        } finally {
            if (lease.shouldClose) {
                lease.conn.close();
            }
        }
    }

    @Override
    public <T> T withDedicatedMetaSession(Connect connect, CatalogNode database,
                                          SqlWork<T> action) throws Exception {
        if (connect == null) {
            return null;
        }
        Connect session = buildDedicatedSessionConnect(connect, database);
        try (Connection conn = getConnectionWithSessionInit(session)) {
            MetadataLoadTimeout timeout = MetadataLoadTimeout.current();
            if (timeout != null) {
            }
            return action.apply(conn);
        }
    }

    Connect buildDedicatedSessionConnect(Connect connect, CatalogNode database) {
        Connect session = new Connect(connect);
        if (database != null) {
            DatabasePlatform dialect = platformResolver.requirePlatform(session);
            String parentDb = database instanceof com.dbboys.model.Schema schema
                    ? schema.getParentDb() : null;
            if (parentDb != null && !parentDb.isBlank()) {
                session.setCatalog(parentDb);
                session.setSessionCatalog(database.getName());
            } else {
                dialect.connection().setSessionCatalog(session, database.getName());
            }
            applySupportedConnectionProperty(session, PROP_DB_LOCALE, database.getDbLocale());
            if (shouldIgnoreIsolationLevel(database)) {
                applySupportedConnectionProperty(session, PROP_IFX_ISOLATION_LEVEL, "");
            }
        }
        return session;
    }

    private void closeConnectionQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException e) {
            log.warn("Close old connection failed during reconnect", e);
        }
    }

    private boolean shouldIgnoreIsolationLevel(CatalogNode database) {
        return database != null
                && database.getDbLog() != null
                && "nolog".equalsIgnoreCase(database.getDbLog().trim());
    }

    private void applySupportedConnectionProperty(Connect connect, String propName, String propValue) {
        if (supportsConnectionProperty(connect, propName)) {
            connect.setProps(modifyProps(connect, propName, propValue));
        }
    }

    private boolean supportsConnectionProperty(Connect connect, String propName) {
        if (connect == null || propName == null || propName.isBlank()) {
            return false;
        }
        if (containsConnectionProperty(connect.getProps(), propName)) {
            return true;
        }
        DatabasePlatform platform = platformResolver.getPlatform(connect.getDbtype());
        return platform != null && containsConnectionProperty(platform.connection().defaultConnectionProps(), propName);
    }

    private boolean containsConnectionProperty(String propsJson, String propName) {
        if (propsJson == null || propsJson.isBlank()) {
            return false;
        }
        try {
            JSONArray jsonArray = new JSONArray(propsJson);
            for (int i = 0; i < jsonArray.length(); i++) {
                JSONObject jsonObject = jsonArray.getJSONObject(i);
                if (propName.equalsIgnoreCase(jsonObject.optString("propName"))) {
                    return true;
                }
            }
        } catch (Exception e) {
            log.debug("Unable to inspect connection properties", e);
        }
        return false;
    }

    private String resolveReconnectFallbackDatabase(DatabasePlatform dialect, Connect connect) {
        if (dialect == null) {
            return null;
        }
        return dialect.capability(ReconnectFallbackCapability.class)
                .map(cap -> cap.reconnectFallbackDatabaseName(connect))
                .orElse(null);
    }

    private void recoverFailedChangeDatabaseSession(Connect connect,
                                                    DatabasePlatform dialect,
                                                    String previousSessionDatabase,
                                                    String previousDatabase) {
        if (connect == null || connect.getConn() == null || dialect == null) {
            return;
        }
        String recoveryDatabase = previousSessionDatabase;
        if (recoveryDatabase == null || recoveryDatabase.isBlank()) {
            recoveryDatabase = previousDatabase;
        }
        if (recoveryDatabase == null || recoveryDatabase.isBlank()) {
            recoveryDatabase = resolveReconnectFallbackDatabase(dialect, connect);
        }
        if (recoveryDatabase == null || recoveryDatabase.isBlank()) {
            return;
        }
        try {
            platformResolver.metadata(connect).changeDatabase(connect.getConn(), recoveryDatabase);
        } catch (Exception recoveryEx) {
            log.warn("Recover session database after failed changeDatabase failed: {}", connect.getName(), recoveryEx);
        }
    }

    private void applyReconnectFailure(ChangeDefaultDatabaseResult result, Exception ex) {
        if (ex instanceof SQLException sqlException) {
            result.setErrorCode(sqlException.getErrorCode());
            result.setErrorMessage(sqlException.getMessage());
            return;
        }
        Throwable cause = ex.getCause();
        if (cause instanceof SQLException sqlException) {
            result.setErrorCode(sqlException.getErrorCode());
            result.setErrorMessage(sqlException.getMessage());
            return;
        }
        result.setErrorMessage(ex.getMessage());
    }
}
