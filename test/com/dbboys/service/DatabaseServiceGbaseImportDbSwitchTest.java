package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.gbase8s.Gbase8sDialect;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class DatabaseServiceGbaseImportDbSwitchTest {

    @Test
    public void databaseCommandDetectionAndScope() {
        Assert.assertTrue(DatabaseService.supportsScriptDatabaseCommand(dbConnect("GBASE 8S")),
                "GBase 8S enables script database command handling");
        Assert.assertTrue(DatabaseService.supportsScriptDatabaseCommand(dbConnect("informix")),
                "Informix enables script database command handling");
        Assert.assertFalse(DatabaseService.supportsScriptDatabaseCommand(dbConnect("MYSQL")),
                "MySQL unchanged");
        Assert.assertFalse(DatabaseService.supportsScriptDatabaseCommand(null), "null connect safe");

        Assert.assertEquals("gbasedb", DatabaseService.scriptCreateDatabaseTarget(
                "-- DB_LOCALE=zh_CN.UTF8\ncreate database gbasedb in datadbs01 with log;"),
                "leading export comment before create database parsed for target name");
        Assert.assertEquals("MyDB", DatabaseService.scriptCreateDatabaseTarget(
                "/* header */ create database \"MyDB\" in datadbs01;"),
                "quoted database name unquoted");
        Assert.assertNull(DatabaseService.scriptCreateDatabaseTarget("create table t (id int);"),
                "create table is not create database");
        Assert.assertEquals("header_db", DatabaseService.findScriptCreateDatabaseTarget(
                        "-- header\ncreate database header_db in datadbs01;\ncreate table t (id int);"),
                "create database in header parsed before table statements");

        String lineTwentiethAndLater = "select 1;\n".repeat(19)
                + "create database db20;\ncreate database db21;\n";
        Assert.assertEquals("db20", DatabaseService.findScriptCreateDatabaseTarget(
                        DatabaseService.scriptHeader(lineTwentiethAndLater, 20)),
                "line 20 is included in bootstrap header scan");
        String onlyFromLineTwentyOne = "select 1;\n".repeat(20)
                + "create database db21;\n";
        Assert.assertNull(DatabaseService.findScriptCreateDatabaseTarget(
                        DatabaseService.scriptHeader(onlyFromLineTwentyOne, 20)),
                "bootstrap header scan stops after 20 lines");

        Assert.assertEquals("gbasedb", DatabaseService.explicitDatabaseCommandTarget("database gbasedb;"),
                "database db; command extracted");
        Assert.assertNull(DatabaseService.explicitDatabaseCommandTarget("create database gbasedb;"),
                "create database not treated as database switch command");
        Assert.assertNull(DatabaseService.explicitDatabaseCommandTarget("insert into database_t values (1);"),
                "table named database_t not matched");

        Assert.assertEquals("zh_CN.UTF8", DatabaseService.scriptDbLocale(
                "-- DB_LOCALE=zh_CN.UTF8\r\ncreate database gbasedb;"),
                "DB_LOCALE export comment parsed");
        Assert.assertEquals("GB18030-2000", DatabaseService.scriptDbLocale(
                "  -- db_locale = 'GB18030-2000'\ncreate database gbasedb;"),
                "quoted, case-insensitive DB_LOCALE comment parsed");
        Assert.assertEquals("", DatabaseService.scriptDbLocale(
                "-- ordinary comment\ncreate database gbasedb;"),
                "missing DB_LOCALE comment yields empty locale");
    }

    @Test
    public void scriptCreateDatabaseLandsSubsequentTablesInNewDatabaseOnSingleConnection() throws Exception {
        Path dir = Files.createTempDirectory("dbboys-gb-createdb-test");
        Path rightDbFile = dir.resolve("right_db.db");
        Path otherDbFile = dir.resolve("otherdb.db");
        Map<String, Path> dbFiles = new HashMap<>();
        dbFiles.put("right_db", rightDbFile);
        dbFiles.put("otherdb", otherDbFile);
        Path scriptFile = dir.resolve("script.sql");
        try {
            createTableT(rightDbFile);
            createTableT(otherDbFile);

            StringBuilder script = new StringBuilder();
            script.append("-- DB_LOCALE=zh_CN.UTF8\ncreate database newdb in datadbs01 with log;\n\n");
            script.append("-- ### START: output table.\n");
            script.append("create table t (id integer primary key, name varchar(20));\n");
            for (int i = 1; i <= 550; i++) {
                script.append("insert into t values (").append(i).append(", 'v").append(i).append("');\n");
            }
            script.append("database otherdb;\n");
            script.append("insert into t values (1001, 'after-switch');\n");
            Files.writeString(scriptFile, script.toString(), StandardCharsets.UTF_8);

            List<Connection> openedConnections = new ArrayList<>();
            List<Connect> openedConnectConfigs = new ArrayList<>();
            List<String> databaseCommandVia = new ArrayList<>();
            SimSession session = new SimSession(dbFiles, "sysmaster", dir, databaseCommandVia);
            DatabaseService service = newService(session, openedConnections, openedConnectConfigs);

            Connect rightClickConnect = dbConnect("GBASE 8S");
            rightClickConnect.setCatalog("right_db");
            rightClickConnect.setSessionCatalog("right_db");

            BackgroundSqlTask task = new BackgroundSqlTask();
            service.importSqlScriptSync(rightClickConnect, scriptFile.toFile(), task);

            Assert.assertEquals(1, openedConnections.size(),
                    "entire script executed on ONE JDBC connection without reconnecting");
            Assert.assertEquals(1, openedConnectConfigs.size(),
                    "bootstrap connection opened against sysmaster");
            Connect bootstrapConnect = openedConnectConfigs.get(0);
            Assert.assertEquals("sysmaster", bootstrapConnect.getCatalog(),
                    "CREATE DATABASE script starts in sysmaster");
            Assert.assertEquals("sysmaster", bootstrapConnect.getSessionCatalog(),
                    "sysmaster is the JDBC session catalog");
            Assert.assertEquals("zh_CN.57372", bootstrapConnect.getPropByName("DB_LOCALE"),
                    "parsed DB_LOCALE is normalized and attached to bootstrap connection");
            Assert.assertTrue(!databaseCommandVia.isEmpty()
                            && databaseCommandVia.stream().allMatch("Statement"::equals),
                    "all session database switches executed via Statement, not prepareStatement: " + databaseCommandVia);
            Assert.assertEquals(0L, queryLong(rightDbFile, "SELECT COUNT(*) FROM t"),
                    "right-clicked database received zero rows");
            Assert.assertEquals(550L, queryLong(dbFiles.get("newdb"), "SELECT COUNT(*) FROM t"),
                    "all 550 INSERTs landed in newly created newdb");
            Assert.assertEquals(1L, queryLong(otherDbFile, "SELECT COUNT(*) FROM t"),
                    "explicit database otherdb; switched following INSERT into otherdb");
            Assert.assertEquals(0L, queryLong(dbFiles.get("newdb"), "SELECT COUNT(*) FROM t WHERE id = 1001"),
                    "post-switch INSERT did not stay in newdb");
            Assert.assertEquals("otherdb", task.getDatabaseName(),
                    "task database name follows current script session database");
            Assert.assertEquals("right_db", rightClickConnect.getCatalog(),
                    "caller's Connect catalog remains unchanged");
            Assert.assertEquals("", rightClickConnect.getPropByName("DB_LOCALE"),
                    "caller's DB_LOCALE remains unchanged");
        } finally {
            try (var s = Files.list(dir)) {
                for (Path p : s.toList()) Files.deleteIfExists(p);
            }
            Files.deleteIfExists(dir);
        }
    }

    @Test
    public void scriptWithoutCreateDatabaseUsesRightClickedDatabaseConnection() throws Exception {
        Path dir = Files.createTempDirectory("dbboys-gb-existingdb-test");
        Path rightDbFile = dir.resolve("right_db.db");
        Path scriptFile = dir.resolve("script.sql");
        try {
            createTableT(rightDbFile);
            Files.writeString(scriptFile,
                    "-- DB_LOCALE=GB18030-2000\ninsert into t values (1, 'existing-db');\n",
                    StandardCharsets.UTF_8);

            Map<String, Path> dbFiles = new HashMap<>();
            dbFiles.put("right_db", rightDbFile);
            List<Connection> openedConnections = new ArrayList<>();
            List<Connect> openedConnectConfigs = new ArrayList<>();
            SimSession session = new SimSession(
                    dbFiles, "right_db", dir, new ArrayList<>());
            DatabaseService service = newService(session, openedConnections, openedConnectConfigs);

            Connect rightClickConnect = dbConnect("GBASE 8S");
            rightClickConnect.setCatalog("right_db");
            rightClickConnect.setSessionCatalog("right_db");
            rightClickConnect.setProps(new Gbase8sDialect().modifyProps(
                    rightClickConnect, "DB_LOCALE", "en_US.819"));

            service.importSqlScriptSync(
                    rightClickConnect, scriptFile.toFile(), new BackgroundSqlTask());

            Assert.assertEquals(1, openedConnections.size(),
                    "script without CREATE DATABASE still uses one connection");
            Assert.assertEquals(1, openedConnectConfigs.size(),
                    "existing-database import opened one session connection");
            Assert.assertTrue(openedConnectConfigs.get(0) == rightClickConnect,
                    "existing-database import uses the right-clicked database Connect unchanged");
            Assert.assertEquals("right_db", rightClickConnect.getCatalog(),
                    "right-clicked catalog retained");
            Assert.assertEquals("en_US.819", rightClickConnect.getPropByName("DB_LOCALE"),
                    "script DB_LOCALE comment does not override connection when no database is created");
            Assert.assertEquals(1L, queryLong(rightDbFile, "SELECT COUNT(*) FROM t"),
                    "rows import into the right-clicked database");
        } finally {
            try (var s = Files.list(dir)) {
                for (Path p : s.toList()) Files.deleteIfExists(p);
            }
            Files.deleteIfExists(dir);
        }
    }

    private static Connect dbConnect(String dbtype) {
        Connect c = new Connect();
        c.setDbtype(dbtype);
        c.setProps("[]");
        return c;
    }

    private static void createTableT(Path dbFile) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        }
    }

    private static long queryLong(Path dbFile, String sql) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    private static DatabaseService newService(SimSession sim,
                                              List<Connection> openedConnections,
                                              List<Connect> openedConnectConfigs) {
        Gbase8sDialect platform = new Gbase8sDialect();
        ConnectionService connectionService = (ConnectionService) Proxy.newProxyInstance(
                ConnectionService.class.getClassLoader(),
                new Class<?>[]{ConnectionService.class},
                (p, method, args) -> {
                    if ("getConnectionWithSessionInit".equals(method.getName())) {
                        openedConnectConfigs.add((Connect) args[0]);
                        openedConnections.add(sim.proxy);
                        return sim.proxy;
                    }
                    if ("modifyProps".equals(method.getName())) {
                        return platform.connection().modifyProps(
                                (Connect) args[0], (String) args[1], (String) args[2]);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        DatabasePlatformResolver resolver = new DatabasePlatformResolver() {
            @Override public MetadataRepository metadata(Connect connect) { return platform.metadata(); }
            @Override public SqlexeRepository sqlexe(Connect connect) { return platform.sql(); }
            @Override public DdlRepository ddl(Connect connect) { return platform.ddl(); }
            @Override public InstanceAdminRepository admin(Connect connect) { return platform.admin(); }
            @Override public Collection<DatabasePlatform> allPlatforms() { return List.of(platform); }
            @Override public DatabasePlatform getPlatform(String dbType) { return platform; }
            @Override public DatabasePlatform requirePlatform(Connect connect) { return platform; }
            @Override public DatabasePlatform requirePlatform(String dbType) { return platform; }
        };
        return new DatabaseService(connectionService, null, resolver);
    }

    /**
     * Simulates the real GBase 8s server quirk verified on .111:
     * PREPARE/EXECUTE of `create database X` creates X on server WITHOUT switching server session DB;
     * `database X` via Statement.executeUpdate switches session DB on the same connection.
     */
    private static final class SimSession {
        private final Map<String, Path> dbFiles;
        private final Path dir;
        private final List<String> databaseCommandVia;
        private String currentDb;
        private boolean autoCommit = true;
        private boolean closed = false;
        final Connection proxy;

        SimSession(Map<String, Path> dbFiles, String initialDb, Path dir, List<String> databaseCommandVia) {
            this.dbFiles = dbFiles;
            this.currentDb = initialDb;
            this.dir = dir;
            this.databaseCommandVia = databaseCommandVia;
            this.proxy = (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "createStatement" -> stmtProxy(false, null);
                        case "prepareStatement" -> stmtProxy(true, (String) args[0]);
                        case "getAutoCommit" -> autoCommit;
                        case "setAutoCommit" -> { autoCommit = (Boolean) args[0]; yield null; }
                        case "commit", "rollback" -> null;
                        case "close" -> { closed = true; yield null; }
                        case "isClosed" -> closed;
                        case "getCatalog" -> currentDb;
                        default -> defaultValue(m.getReturnType());
                    });
        }

        private Object stmtProxy(boolean prepared, String prepSql) {
            List<String> batch = new ArrayList<>();
            final String[] lastSql = {prepSql};
            final int[] lastCount = {0};
            return Proxy.newProxyInstance(
                    Statement.class.getClassLoader(),
                    new Class<?>[]{prepared ? java.sql.PreparedStatement.class : Statement.class},
                    (p, m, args) -> switch (m.getName()) {
                        case "addBatch" -> {
                            batch.add(prepared ? lastSql[0] : (String) args[0]);
                            yield null;
                        }
                        case "clearBatch" -> { batch.clear(); yield null; }
                        case "executeBatch" -> {
                            int[] counts = new int[batch.size()];
                            int idx = 0;
                            for (String sql : batch) {
                                counts[idx++] = (int) runSql(sql, "Statement");
                            }
                            batch.clear();
                            yield counts;
                        }
                        case "execute" -> {
                            String sql = args != null && args.length > 0 && args[0] instanceof String s ? s : lastSql[0];
                            lastCount[0] = (int) runSql(sql, prepared ? "PS" : "Statement");
                            yield false;
                        }
                        case "executeUpdate" -> {
                            String sql = args != null && args.length > 0 && args[0] instanceof String s ? s : lastSql[0];
                            long n = runSql(sql, "Statement");
                            lastCount[0] = (int) n;
                            yield (int) n;
                        }
                        case "getUpdateCount" -> lastCount[0];
                        case "close" -> null;
                        default -> defaultValue(m.getReturnType());
                    });
        }

        private long runSql(String rawSql, String via) throws Exception {
            String sql = rawSql == null ? "" : rawSql.strip();
            while (sql.startsWith("--") || sql.startsWith("/*")) {
                int nl = sql.indexOf('\n');
                if (sql.startsWith("--") && nl >= 0) sql = sql.substring(nl + 1).stripLeading();
                else if (sql.startsWith("/*") && sql.contains("*/")) sql = sql.substring(sql.indexOf("*/") + 2).stripLeading();
                else break;
            }
            if (sql.endsWith(";")) sql = sql.substring(0, sql.length() - 1).strip();
            String lower = sql.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith("create database ")) {
                String name = sql.substring("create database".length()).trim().split("\\s+")[0].replace("\"", "");
                Path newFile = dbFiles.computeIfAbsent(name, k -> dir.resolve(k + ".db"));
                try (Connection ignored = DriverManager.getConnection("jdbc:sqlite:" + newFile)) {
                    // create file
                }
                // GBase quirk: server session currentDb does NOT switch on create database.
                return 0;
            }
            if (lower.startsWith("database ")) {
                databaseCommandVia.add(via);
                if ("Statement".equals(via)) {
                    currentDb = sql.substring("database".length()).trim().replaceAll("^\"|\"$", "");
                }
                return 0;
            }
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFiles.get(currentDb));
                 Statement st = c.createStatement()) {
                return st.executeUpdate(sql);
            }
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) return false;
            if (type == long.class) return 0L;
            if (type == int.class) return 0;
            return null;
        }
    }
}
