package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.sqlite.SqliteDialect;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.LogCapture;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Collection;
import java.util.List;

public class DatabaseServiceImportEncodingTest {

    @Test
    public void utf16LeBomScriptImportsChineseRows() throws Exception {
        runScriptImportTest(StandardCharsets.UTF_16LE, new byte[]{(byte) 0xFF, (byte) 0xFE}, "UTF16LE_BOM");
    }

    @Test
    public void utf16BeBomScriptImportsChineseRows() throws Exception {
        runScriptImportTest(StandardCharsets.UTF_16BE, new byte[]{(byte) 0xFE, (byte) 0xFF}, "UTF16BE_BOM");
    }

    @Test
    public void gbkWithoutBomScriptImportsAndDoesNotLogProbeErrors() throws Exception {
        Path dir = Files.createTempDirectory("dbboys-import-gbk");
        Path dbFile = dir.resolve("target.db");
        Path scriptFile = dir.resolve("gbk.sql");
        try {
            createTargetTable(dbFile);
            String script = "-- 编码注释\ninsert into t values (1, '中文测试');\ninsert into t values (2, '研发部');\n";
            byte[] body = script.getBytes(Charset.forName("GBK"));
            Files.write(scriptFile, body);

            DatabaseService service = newSqliteService(dbFile);
            Connect connect = new Connect();
            connect.setDbtype("SQLITE");
            connect.setProps("[]");

            try (LogCapture decoderLogs = LogCapture.start("com.dbboys.infra.util.TextFileDecoder")) {
                int affected = service.importSqlScriptSync(
                        connect, scriptFile.toFile(), new BackgroundSqlTask());
                Assert.assertEquals(2, affected, "GBK script inserts two rows");
                Assert.assertEquals(0, decoderLogs.errorEvents().size(),
                        "UTF-8 probe fallback during charset detection does not emit ERROR logs");
            }
            assertChineseRows(dbFile, 2);
        } finally {
            cleanup(dir, dbFile, scriptFile);
        }
    }

    @Test
    public void utf8WithBomAndWithoutBomStillImport() throws Exception {
        Path dir = Files.createTempDirectory("dbboys-import-utf8");
        Path dbFile = dir.resolve("target.db");
        Path bomFile = dir.resolve("bom.sql");
        Path plainFile = dir.resolve("plain.sql");
        try {
            createTargetTable(dbFile);
            String bomBody = "insert into t values (1, '中文测试');\ninsert into t values (2, '研发部');\n";
            String plainBody = "insert into t values (3, '中文测试');\ninsert into t values (4, '研发部');\n";
            byte[] utf8 = bomBody.getBytes(StandardCharsets.UTF_8);
            byte[] plainUtf8 = plainBody.getBytes(StandardCharsets.UTF_8);
            byte[] withBom = new byte[utf8.length + 3];
            withBom[0] = (byte) 0xEF;
            withBom[1] = (byte) 0xBB;
            withBom[2] = (byte) 0xBF;
            System.arraycopy(utf8, 0, withBom, 3, utf8.length);
            Files.write(bomFile, withBom);
            Files.write(plainFile, plainUtf8);

            DatabaseService service = newSqliteService(dbFile);
            Connect connect = new Connect();
            connect.setDbtype("SQLITE");
            connect.setProps("[]");

            Assert.assertEquals(2, service.importSqlScriptSync(connect, bomFile.toFile(), new BackgroundSqlTask()),
                    "UTF-8 BOM file imports");
            Assert.assertEquals(2, service.importSqlScriptSync(connect, plainFile.toFile(), new BackgroundSqlTask()),
                    "plain UTF-8 file imports");
            assertChineseRows(dbFile, 4);
        } finally {
            cleanup(dir, dbFile, bomFile, plainFile);
        }
    }

    private static void runScriptImportTest(java.nio.charset.Charset charset, byte[] bom, String label) throws Exception {
        Path dir = Files.createTempDirectory("dbboys-import-" + label);
        Path dbFile = dir.resolve("target.db");
        Path scriptFile = dir.resolve("script.sql");
        try {
            createTargetTable(dbFile);
            String script = "-- 编码注释\r\ninsert into t values (1, '中文测试');\r\ninsert into t values (2, '研发部');\r\n";
            byte[] body = script.getBytes(charset);
            byte[] bytes = new byte[bom.length + body.length];
            System.arraycopy(bom, 0, bytes, 0, bom.length);
            System.arraycopy(body, 0, bytes, bom.length, body.length);
            Files.write(scriptFile, bytes);

            DatabaseService service = newSqliteService(dbFile);
            Connect connect = new Connect();
            connect.setDbtype("SQLITE");
            connect.setProps("[]");

            int affected = service.importSqlScriptSync(connect, scriptFile.toFile(), new BackgroundSqlTask());
            Assert.assertEquals(2, affected, label + " script imports 2 statements");
            assertChineseRows(dbFile, 2);
        } finally {
            cleanup(dir, dbFile, scriptFile);
        }
    }

    private static void createTargetTable(Path dbFile) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, name VARCHAR(50))");
        }
    }

    private static void assertChineseRows(Path dbFile, long expectedTotalRows) throws Exception {
        long perValue = expectedTotalRows / 2;
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement st = c.createStatement()) {
            Assert.assertEquals(expectedTotalRows, queryLong(st, "SELECT COUNT(*) FROM t"),
                    "all rows present");
            Assert.assertEquals(perValue, queryLong(st, "SELECT COUNT(*) FROM t WHERE name='中文测试'"),
                    "Chinese value 1 decoded without mojibake or BOM residue");
            Assert.assertEquals(perValue, queryLong(st, "SELECT COUNT(*) FROM t WHERE name='研发部'"),
                    "Chinese value 2 decoded without mojibake or BOM residue");
        }
    }

    private static long queryLong(Statement st, String sql) throws Exception {
        try (ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    private static DatabaseService newSqliteService(Path dbFile) {
        SqliteDialect platform = new SqliteDialect();
        ConnectionService connectionService = (ConnectionService) Proxy.newProxyInstance(
                ConnectionService.class.getClassLoader(),
                new Class<?>[]{ConnectionService.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getConnectionWithSessionInit", "createConnection" ->
                            DriverManager.getConnection("jdbc:sqlite:" + dbFile);
                    case "modifyProps" -> ((Connect) args[0]).getProps();
                    default -> throw new UnsupportedOperationException(method.getName());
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

    private static void cleanup(Path dir, Path... files) throws Exception {
        for (Path file : files) {
            if (file == null) continue;
            Files.deleteIfExists(file);
            Files.deleteIfExists(Path.of(file.toString() + "-wal"));
            Files.deleteIfExists(Path.of(file.toString() + "-shm"));
        }
        Files.deleteIfExists(dir);
    }
}
