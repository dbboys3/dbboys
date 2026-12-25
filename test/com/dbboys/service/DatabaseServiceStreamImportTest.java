package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.sqlite.SqliteSqlParser;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Collection;
import java.util.List;

public class DatabaseServiceStreamImportTest {

    @Test
    public void largeScriptAboveThresholdStreamsWithBomAndChinese() throws Exception {
        Path dir = Files.createTempDirectory("dbboys-stream-import-e2e");
        Path dbFile = dir.resolve("target.db");
        Path scriptFile = dir.resolve("large.sql");
        try {
            try (Connection setup = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
                 Statement st = setup.createStatement()) {
                st.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, name VARCHAR(100))");
            }

            String pad = "数据填充padding".repeat(800);
            int total = 5000;
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                    Files.newOutputStream(scriptFile), StandardCharsets.UTF_8), 65536)) {
                writer.write("\uFEFF");
                writer.write("-- DB_LOCALE=en_US.utf8\n");
                for (int i = 1; i <= total; i++) {
                    writer.write("insert into t values (" + i + ", 'v" + i + "'); -- " + pad + "\n");
                }
            }
            Assert.assertTrue(Files.size(scriptFile) > DatabaseService.SCRIPT_STREAM_THRESHOLD_BYTES,
                    "script exceeds streaming threshold");

            DatabaseService service = newService(dbFile);
            Connect connect = new Connect();
            connect.setDbtype("SQLITE");

            int affected = service.importSqlScriptSync(connect, scriptFile.toFile(), new BackgroundSqlTask());

            Assert.assertEquals(total, affected, "all rows imported via streaming path");
            Assert.assertEquals((long) total, queryCount(dbFile), "all rows persisted in sqlite");
        } finally {
            Files.deleteIfExists(scriptFile);
            Files.deleteIfExists(dbFile);
            Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-wal"));
            Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-shm"));
            Files.deleteIfExists(dir);
        }
    }

    private static DatabaseService newService(Path dbFile) {
        ConnectionService connectionService = (ConnectionService) Proxy.newProxyInstance(
                ConnectionService.class.getClassLoader(),
                new Class<?>[]{ConnectionService.class},
                (p, method, args) -> {
                    if ("getConnectionWithSessionInit".equals(method.getName())) {
                        return DriverManager.getConnection("jdbc:sqlite:" + dbFile);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });

        DatabasePlatform platform = (DatabasePlatform) Proxy.newProxyInstance(
                DatabasePlatform.class.getClassLoader(),
                new Class<?>[]{DatabasePlatform.class},
                (p, method, args) -> {
                    if ("parser".equals(method.getName())) {
                        return new SqliteSqlParser();
                    }
                    if ("getDbType".equals(method.getName())) {
                        return "SQLITE";
                    }
                    return null;
                });

        DatabasePlatformResolver resolver = new DatabasePlatformResolver() {
            @Override
            public MetadataRepository metadata(Connect connect) { return null; }
            @Override
            public SqlexeRepository sqlexe(Connect connect) { return null; }
            @Override
            public DdlRepository ddl(Connect connect) { return null; }
            @Override
            public InstanceAdminRepository admin(Connect connect) { return null; }
            @Override
            public Collection<DatabasePlatform> allPlatforms() { return List.of(platform); }
            @Override
            public DatabasePlatform getPlatform(String dbType) { return platform; }
            @Override
            public DatabasePlatform requirePlatform(Connect connect) { return platform; }
            @Override
            public DatabasePlatform requirePlatform(String dbType) { return platform; }
        };
        return new DatabaseService(connectionService, null, resolver);
    }

    private static long queryCount(Path dbFile) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM t")) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }
}
