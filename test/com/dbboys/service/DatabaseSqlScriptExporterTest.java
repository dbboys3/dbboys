package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.InstanceAdminRepository;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.dameng.DamengDialect;
import com.dbboys.dialect.db2.Db2Dialect;
import com.dbboys.dialect.gbase8c.Gbase8cDialect;
import com.dbboys.dialect.informix.InformixDialect;
import com.dbboys.dialect.kingbase.KingbaseDialect;
import com.dbboys.dialect.mysql.MysqlDialect;
import com.dbboys.dialect.opengauss.OpenGaussDialect;
import com.dbboys.dialect.oracle.OracleDialect;
import com.dbboys.dialect.postgresql.PostgresqlDialect;
import com.dbboys.dialect.sqlite.SqliteDialect;
import com.dbboys.dialect.sqlserver.SqlserverDialect;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.model.Schema;
import com.dbboys.model.Table;
import com.dbboys.service.export.DataMaskConfig;
import com.dbboys.service.export.DatabaseSqlScriptExporter;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import com.dbboys.ui.controller.tree.DatabaseSqlScriptExportHandler;

import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

public class DatabaseSqlScriptExporterTest {

    @Test
    public void generatedColumnTableUsesExplicitInsertColumnsWhileOrdinaryTableStaysUnchanged()
            throws Exception {
        Path dir = Files.createTempDirectory("dbboys-db-sql-generated");
        Path srcDb = dir.resolve("src.db");
        Path dstDb = dir.resolve("dst.db");
        Path scriptFile = dir.resolve("data.sql");
        try {
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + srcDb);
                 Statement st = c.createStatement()) {
                st.execute("CREATE TABLE items (base INTEGER NOT NULL, "
                        + "doubled INTEGER GENERATED ALWAYS AS (base * 2) STORED)");
                st.execute("CREATE TABLE logs (message VARCHAR(20))");
                st.execute("INSERT INTO items(base) VALUES (10)");
                st.execute("INSERT INTO logs VALUES ('ok')");
            }

            SqliteDialect platform = new SqliteDialect();
            DatabaseService sourceService = newSqliteService(platform, srcDb);
            Connect srcConnect = new Connect();
            srcConnect.setDbtype("SQLITE");
            srcConnect.setCatalog("main");
            srcConnect.setProps("[]");
            Database database = new Database("main");

            StringWriter out = new StringWriter();
            try (Connection dataConn = DriverManager.getConnection("jdbc:sqlite:" + srcDb)) {
                long rows = DatabaseSqlScriptExporter.writeScript(
                        out, sourceService, srcConnect, database, "", "", dataConn,
                        null, null, null, () -> false, null,
                        table -> "items".equalsIgnoreCase(table.getName()) ? List.of("base") : null);
                Assert.assertEquals(2L, rows, "both table rows exported");
            }

            String script = out.toString();
            Assert.assertContains(script, "insert into \"items\" (\"base\") values(10);",
                    "generated-column table uses explicit non-generated INSERT column");
            Assert.assertContains(script, "insert into \"logs\" values('ok');",
                    "ordinary table keeps legacy INSERT without column names");
            Files.writeString(scriptFile, script, StandardCharsets.UTF_8);

            Connect dstConnect = new Connect();
            dstConnect.setDbtype("SQLITE");
            dstConnect.setCatalog("main");
            dstConnect.setProps("[]");
            DatabaseService targetService = newSqliteService(platform, dstDb);
            targetService.importSqlScriptSync(dstConnect, scriptFile.toFile(), new BackgroundSqlTask());
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dstDb);
                 Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT base, doubled FROM items")) {
                Assert.assertTrue(rs.next(), "generated-column table row replayed");
                Assert.assertEquals(10, rs.getInt("base"), "base value replayed");
                Assert.assertEquals(20, rs.getInt("doubled"), "target database recomputed generated column");
            }
        } finally {
            cleanupDir(dir);
        }
    }

    @Test
    public void sqliteFullDatabaseScriptStreamsDdlInsertPostDdlAndReplays() throws Exception {
        Path dir = Files.createTempDirectory("dbboys-db-sql-export");
        Path srcDb = dir.resolve("src.db");
        Path dstDb = dir.resolve("dst.db");
        Path scriptFile = dir.resolve("main.sql");
        try {
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + srcDb);
                 Statement st = c.createStatement()) {
                st.execute("CREATE TABLE dept (id INTEGER PRIMARY KEY, name VARCHAR(50))");
                st.execute("CREATE TABLE emp (id INTEGER PRIMARY KEY, dept_id INTEGER, name VARCHAR(50), payload BLOB,"
                        + " CONSTRAINT fk_emp_dept FOREIGN KEY (dept_id) REFERENCES dept(id))");
                st.execute("CREATE TABLE audit_log (emp_id INTEGER)");
                st.execute("INSERT INTO dept VALUES (1, '研发'), (2, '财务')");
                st.execute("INSERT INTO emp VALUES (1, 1, 'Alice', x'0102'), (2, 2, 'O''Brien', NULL), (3, 1, NULL, NULL)");
                st.execute("CREATE INDEX idx_emp_name ON emp(name)");
                st.execute("CREATE TRIGGER trg_emp AFTER INSERT ON emp BEGIN "
                        + "INSERT INTO audit_log(emp_id) VALUES (NEW.id); END;");
            }

            SqliteDialect platform = new SqliteDialect();
            DatabaseService sourceService = newSqliteService(platform, srcDb);
            Connect srcConnect = new Connect();
            srcConnect.setDbtype("SQLITE");
            srcConnect.setCatalog("main");
            srcConnect.setProps("[]");
            Database database = new Database("main");

            Path tmpDir = Path.of(System.getProperty("java.io.tmpdir"));
            int postTempBefore = countTempPostFiles(tmpDir);

            List<Long> ddlProgressTotals = new ArrayList<>();
            List<Integer> rowProgressTables = new ArrayList<>();
            long writtenRows;
            StringWriter scriptWriter = new StringWriter();
            try (Connection dataConn = DriverManager.getConnection("jdbc:sqlite:" + srcDb)) {
                String bootstrap = DatabaseSqlScriptExporter.buildBootstrapSql(srcConnect, database, platform);
                String sessionSql = DatabaseSqlScriptExporter.buildDataSessionSql(srcConnect, database, platform);
                Assert.assertEquals("", bootstrap, "SQLite has no database bootstrap SQL");
                Assert.assertEquals("", sessionSql, "SQLite database needs no extra session switch SQL");

                writtenRows = DatabaseSqlScriptExporter.writeScript(
                        scriptWriter,
                        sourceService,
                        srcConnect,
                        database,
                        bootstrap,
                        sessionSql,
                        dataConn,
                        (conn, selectSql, cancelChecker) -> DataMaskConfig.none(),
                        (tableIndex, totalTables, tableName, doneRows, totalRows) -> {
                            rowProgressTables.add(totalTables);
                        },
                        (completed, total) -> ddlProgressTotals.add(total),
                        () -> false);
                Files.writeString(scriptFile, scriptWriter.toString(), StandardCharsets.UTF_8);
            }

            Assert.assertEquals(5L, writtenRows, "2 dept + 3 emp + 0 audit_log rows written");
            Assert.assertFalse(rowProgressTables.isEmpty(), "row progress callback invoked");
            Assert.assertTrue(rowProgressTables.stream().allMatch(n -> n == 3),
                    "three user tables reported consistently in progress callback");
            Assert.assertFalse(ddlProgressTotals.isEmpty(), "DDL progress callback invoked");
            Assert.assertEquals(postTempBefore, countTempPostFiles(tmpDir),
                    "post-DDL temp file deleted after successful export");

            String script = scriptWriter.toString();
            int firstInsert = script.indexOf("insert into ");
            int lastInsert = script.lastIndexOf("insert into ");
            int indexDdl = script.toLowerCase().indexOf("create index");
            int triggerDdl = script.toLowerCase().indexOf("create trigger");
            Assert.assertTrue(firstInsert > 0, "script contains INSERT statements");
            Assert.assertTrue(indexDdl > lastInsert && indexDdl > 0,
                    "standalone index DDL comes after all INSERT statements");
            Assert.assertTrue(triggerDdl > lastInsert && triggerDdl > 0,
                    "trigger DDL comes after all INSERT statements");

            for (String line : script.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.regionMatches(true, 0, "insert into ", 0, "insert into ".length())) {
                    int valuesIdx = trimmed.toLowerCase().indexOf(" values");
                    String target = trimmed.substring("insert into ".length(), valuesIdx).trim();
                    Assert.assertFalse(target.contains("."),
                            "INSERT target table name has no schema/database qualifier: " + target);
                }
            }
            Assert.assertTrue(script.contains("\"emp\"\"?") || script.contains("O''Brien")
                            || script.contains("'O''Brien'"),
                    "single quote in value escaped in INSERT literal");

            DatabaseService targetService = newSqliteService(platform, dstDb);
            Connect dstConnect = new Connect();
            dstConnect.setDbtype("SQLITE");
            dstConnect.setCatalog("main");
            dstConnect.setProps("[]");

            int affected = targetService.importSqlScriptSync(
                    dstConnect, scriptFile.toFile(), new BackgroundSqlTask());
            Assert.assertTrue(affected > 0, "replaying exported script executes statements");

            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dstDb);
                 Statement st = c.createStatement()) {
                Assert.assertEquals(2L, queryCount(st, "SELECT COUNT(*) FROM dept"), "dept rows replayed");
                Assert.assertEquals(3L, queryCount(st, "SELECT COUNT(*) FROM emp"), "emp rows replayed");
                Assert.assertEquals(0L, queryCount(st, "SELECT COUNT(*) FROM audit_log"),
                        "trigger deferred until after data load so replay inserts do not fire it");
                Assert.assertEquals(1L, queryCount(st,
                        "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='idx_emp_name'"),
                        "standalone index created after data load");
                Assert.assertEquals(1L, queryCount(st,
                        "SELECT COUNT(*) FROM sqlite_master WHERE type='trigger' AND name='trg_emp'"),
                        "trigger created in post-data phase");

                try (ResultSet rs = st.executeQuery("SELECT name FROM emp WHERE id = 2")) {
                    Assert.assertTrue(rs.next(), "emp row 2 exists");
                    Assert.assertEquals("O'Brien", rs.getString(1), "escaped quote value round-trips");
                }

                st.execute("INSERT INTO emp VALUES (99, 1, 'AfterImport', NULL)");
                Assert.assertEquals(1L, queryCount(st, "SELECT COUNT(*) FROM audit_log"),
                        "replayed trigger is active for subsequent inserts");
            }
        } finally {
            cleanupDir(dir);
        }
    }

    @Test
    public void pgSchemaSelectIsSchemaQualifiedWhileInsertTargetOmitsQualifier() {
        Connect pg = new Connect();
        pg.setDbtype("POSTGRESQL");
        PostgresqlDialect platform = new PostgresqlDialect();
        Schema schema = new Schema("app_schema");
        schema.setParentDb("bizdb");
        Table item = new Table("item");
        item.setTableOwner("");

        Assert.assertEquals("select * from \"app_schema\".\"item\"",
                DatabaseSqlScriptExporter.selectSql(pg, schema, item),
                "PG source select qualifies schema explicitly even when tableOwner blank");
        Assert.assertEquals("\"item\"", DatabaseSqlScriptExporter.insertTableName(pg, item),
                "PG INSERT target omits schema qualifier");
        Assert.assertEquals("SET search_path TO \"app_schema\", public;",
                DatabaseSqlScriptExporter.buildDataSessionSql(pg, schema, platform),
                "PG non-public schema data session sets search_path");
        Assert.assertEquals("", DatabaseSqlScriptExporter.buildBootstrapSql(pg, schema, platform),
                "PG schema node does not emit CREATE DATABASE bootstrap");

        Schema publicSchema = new Schema("public");
        publicSchema.setParentDb("bizdb");
        Assert.assertEquals("SET search_path TO \"public\";",
                DatabaseSqlScriptExporter.buildDataSessionSql(pg, publicSchema, platform),
                "public schema search_path does not duplicate public");

        Database pgDatabase = new Database("bizdb");
        Assert.assertFalse(DatabaseSqlScriptExportHandler.showOnDatabaseNode(platform),
                "PG family database node does not show export SQL script menu");
    }

    @Test
    public void sessionSqlAndBootstrapMatchDialectConventions() {
        Connect oracle = new Connect();
        oracle.setDbtype("ORACLE");
        Schema app = new Schema("APP");
        Assert.assertEquals("ALTER SESSION SET CURRENT_SCHEMA = \"APP\";",
                DatabaseSqlScriptExporter.buildDataSessionSql(oracle, app, new OracleDialect()),
                "Oracle schema session SQL");

        Connect dameng = new Connect();
        dameng.setDbtype("DAMENG");
        Assert.assertEquals("SET SCHEMA APP;",
                DatabaseSqlScriptExporter.buildDataSessionSql(dameng, new Schema("APP"), new DamengDialect()),
                "Dameng uses platform buildExportSchemaSessionSql normalized to semicolon");

        Connect db2 = new Connect();
        db2.setDbtype("DB2");
        Assert.assertEquals("SET CURRENT SCHEMA \"APP\";",
                DatabaseSqlScriptExporter.buildDataSessionSql(db2, new Schema("APP"), new Db2Dialect()),
                "DB2 schema session SQL");

        Connect mysql = new Connect();
        mysql.setDbtype("MYSQL");
        MysqlDialect mysqlPlatform = new MysqlDialect();
        Assert.assertEquals("USE `testdb`;",
                DatabaseSqlScriptExporter.buildDataSessionSql(mysql, new Database("testdb"), mysqlPlatform),
                "MySQL database session SQL uses USE");
        Assert.assertTrue(DatabaseSqlScriptExporter.buildBootstrapSql(
                        mysql, new Database("testdb"), mysqlPlatform).contains("USE `testdb`"),
                "MySQL database bootstrap SQL contains USE");

        Connect informix = new Connect();
        informix.setDbtype("INFORMIX");
        Assert.assertEquals("",
                DatabaseSqlScriptExporter.buildDataSessionSql(informix, new Database("testdb"), new InformixDialect()),
                "Informix JDBC database context comes from URL catalog without DATABASE statement");
    }

    @Test
    public void menuPlacementRulesFollowCatalogModelAndPgFamilyRequirement() {
        Assert.assertTrue(DatabaseSqlScriptExportHandler.showOnDatabaseNode(new MysqlDialect()),
                "MySQL export SQL script on database node");
        Assert.assertTrue(DatabaseSqlScriptExportHandler.showOnDatabaseNode(new InformixDialect()),
                "Informix export SQL script on database node");
        Assert.assertTrue(DatabaseSqlScriptExportHandler.showOnDatabaseNode(new SqliteDialect()),
                "SQLite export SQL script on database node");

        Assert.assertFalse(DatabaseSqlScriptExportHandler.showOnDatabaseNode(new PostgresqlDialect()),
                "PostgreSQL export SQL script on schema node instead of database node");
        Assert.assertFalse(DatabaseSqlScriptExportHandler.showOnDatabaseNode(new KingbaseDialect()),
                "Kingbase export SQL script on schema node");
        Assert.assertFalse(DatabaseSqlScriptExportHandler.showOnDatabaseNode(new OpenGaussDialect()),
                "OpenGauss export SQL script on schema node");
        Assert.assertFalse(DatabaseSqlScriptExportHandler.showOnDatabaseNode(new Gbase8cDialect()),
                "GBase 8C export SQL script on schema node");
        Assert.assertFalse(DatabaseSqlScriptExportHandler.showOnDatabaseNode(new SqlserverDialect()),
                "SQLServer three-layer database node omits whole-database script menu");
        Assert.assertTrue(DatabaseSqlScriptExportHandler.showOnDatabaseNode(null),
                "unknown platform defaults to showing on database node");
    }

    @Test
    public void pgSchemaScriptSplitsIntoExpectedStatementsByRealParserAndWalker() throws Exception {
        try (Connection dataConn = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement st = dataConn.createStatement()) {
            st.execute("ATTACH DATABASE ':memory:' AS app_schema");
            st.execute("CREATE TABLE app_schema.parent (id INTEGER PRIMARY KEY, name VARCHAR(50))");
            st.execute("CREATE TABLE app_schema.child (id INTEGER PRIMARY KEY, pid INTEGER, val VARCHAR(50))");
            st.execute("INSERT INTO app_schema.parent VALUES (1, 'p1'), (2, 'p2')");
            st.execute("INSERT INTO app_schema.child VALUES (1, 1, 'c1'), (2, 1, 'c''2'), (3, 2, NULL)");

            Table parent = new Table("parent");
            parent.setTableOwner("");
            parent.setNrows(2);
            Table child = new Table("child");
            child.setTableOwner("");
            child.setNrows(3);

            SqliteDialect sqlitePlatform = new SqliteDialect();
            DatabaseService service = new DatabaseService(
                    (ConnectionService) Proxy.newProxyInstance(
                            ConnectionService.class.getClassLoader(),
                            new Class<?>[]{ConnectionService.class},
                            (p, m, a) -> { throw new UnsupportedOperationException(m.getName()); }),
                    null,
                    new DatabasePlatformResolver() {
                        @Override public MetadataRepository metadata(Connect c) { return sqlitePlatform.metadata(); }
                        @Override public SqlexeRepository sqlexe(Connect c) { return sqlitePlatform.sql(); }
                        @Override public DdlRepository ddl(Connect c) { return sqlitePlatform.ddl(); }
                        @Override public InstanceAdminRepository admin(Connect c) { return sqlitePlatform.admin(); }
                        @Override public Collection<DatabasePlatform> allPlatforms() { return List.of(sqlitePlatform); }
                        @Override public DatabasePlatform getPlatform(String t) { return sqlitePlatform; }
                        @Override public DatabasePlatform requirePlatform(Connect c) { return sqlitePlatform; }
                        @Override public DatabasePlatform requirePlatform(String t) { return sqlitePlatform; }
                    }) {
                @Override
                public List<Table> getUserTablesWithNewConnection(Connect connect, com.dbboys.model.CatalogNode database) {
                    return List.of(parent, child);
                }

                @Override
                public void streamDatabaseDdlParts(Connect connect, com.dbboys.model.CatalogNode database,
                                                   com.dbboys.core.DdlSink preDataSink,
                                                   com.dbboys.core.DdlSink postDataSink,
                                                   java.util.function.BiConsumer<Long, Long> progressListener) {
                    preDataSink.append("CREATE SCHEMA \"app_schema\";\n\n");
                    preDataSink.append("CREATE TABLE \"app_schema\".\"parent\" (\"id\" integer PRIMARY KEY, \"name\" varchar(50));\n\n");
                    preDataSink.append("CREATE TABLE \"app_schema\".\"child\" (\"id\" integer PRIMARY KEY, \"pid\" integer, \"val\" varchar(50));\n\n");
                    preDataSink.append("CREATE FUNCTION \"app_schema\".\"fn_note\"() RETURNS trigger LANGUAGE plpgsql AS $$ "
                            + "BEGIN INSERT INTO \"app_schema\".\"child\" VALUES (999, 1, 'inner; semicolon'); RETURN NEW; END; $$;\n\n");
                    preDataSink.append("CREATE VIEW \"app_schema\".\"v_parent\" AS SELECT id FROM \"app_schema\".\"parent\";\n\n");
                    postDataSink.append("CREATE INDEX \"idx_child_val\" ON \"app_schema\".\"child\" (\"val\");\n\n");
                    postDataSink.append("ALTER TABLE \"app_schema\".\"child\" ADD CONSTRAINT \"fk_c_p\" "
                            + "FOREIGN KEY (\"pid\") REFERENCES \"app_schema\".\"parent\" (\"id\");\n\n");
                    postDataSink.append("CREATE TRIGGER \"trg_c\" AFTER INSERT ON \"app_schema\".\"child\" "
                            + "FOR EACH ROW EXECUTE FUNCTION \"app_schema\".\"fn_note\"();\n\n");
                }
            };
            Connect pg = new Connect();
            pg.setDbtype("POSTGRESQL");
            Schema schema = new Schema("app_schema");
            schema.setParentDb("bizdb");
            PostgresqlDialect pgPlatform = new PostgresqlDialect();
            String sessionSql = DatabaseSqlScriptExporter.buildDataSessionSql(pg, schema, pgPlatform);

            StringWriter out = new StringWriter();
            long rows = DatabaseSqlScriptExporter.writeScript(
                    out, service, pg, schema, "", sessionSql, dataConn,
                    null, null, null, () -> false);
            Assert.assertEquals(5L, rows, "2 parent + 3 child rows written for PG script");

            List<String> statements = new ArrayList<>();
            List<Boolean> multiFlags = new ArrayList<>();
            SqlImportStatementWalker.walk(null, pg, new com.dbboys.dialect.postgresql.PostgresqlSqlParser(),
                    out.toString(), () -> false, (sql, multi) -> {
                        statements.add(sql.strip());
                        multiFlags.add(multi);
                        return 1;
                    });

            int schemaIdx = -1, parentCreateIdx = -1, childCreateIdx = -1, fnIdx = -1;
            int setPathIdx = -1, firstInsertIdx = -1, lastInsertIdx = -1;
            int indexIdx = -1, fkIdx = -1, triggerIdx = -1;
            int insertCount = 0;
            int fnMultiCount = 0;
            for (int i = 0; i < statements.size(); i++) {
                String s = statements.get(i);
                String lower = s.toLowerCase(Locale.ROOT);
                if (lower.startsWith("create schema")) schemaIdx = i;
                else if (lower.startsWith("create table") && s.contains("\"parent\"")) parentCreateIdx = i;
                else if (lower.startsWith("create table") && s.contains("\"child\"")) childCreateIdx = i;
                else if (lower.startsWith("create function")) {
                    fnIdx = i;
                    if (multiFlags.get(i)) fnMultiCount++;
                } else if (lower.startsWith("set search_path")) setPathIdx = i;
                else if (lower.startsWith("insert into")) {
                    if (firstInsertIdx < 0) firstInsertIdx = i;
                    lastInsertIdx = i;
                    insertCount++;
                    int valuesIdx = lower.indexOf(" values");
                    String target = s.substring("insert into ".length(), valuesIdx).trim();
                    Assert.assertFalse(target.contains("."),
                            "parsed PG INSERT target is unqualified: " + target);
                } else if (lower.startsWith("create index")) indexIdx = i;
                else if (lower.startsWith("alter table") && lower.contains("foreign key")) fkIdx = i;
                else if (lower.startsWith("create trigger")) triggerIdx = i;
            }

            Assert.assertEquals(5, insertCount,
                    "exactly 5 INSERT statements parsed (none swallowed into function $$ body)");
            Assert.assertEquals(1, fnMultiCount, "dollar-quoted function parsed as one multi-line statement");
            Assert.assertTrue(schemaIdx >= 0 && schemaIdx < parentCreateIdx, "schema created before tables");
            Assert.assertTrue(parentCreateIdx >= 0 && parentCreateIdx < firstInsertIdx, "tables before INSERTs");
            Assert.assertTrue(childCreateIdx < firstInsertIdx, "child table before INSERTs");
            Assert.assertTrue(fnIdx > parentCreateIdx && fnIdx < setPathIdx,
                    "function pre-DDL stays before session SQL and data");
            Assert.assertTrue(setPathIdx > fnIdx && setPathIdx < firstInsertIdx,
                    "SET search_path executes after pre-DDL and before all INSERTs");
            Assert.assertTrue(lastInsertIdx > firstInsertIdx, "multiple INSERT statements present");
            Assert.assertTrue(indexIdx > lastInsertIdx, "index after all INSERTs");
            Assert.assertTrue(fkIdx > lastInsertIdx, "foreign key after all INSERTs");
            Assert.assertTrue(triggerIdx > fkIdx, "trigger after foreign key in post DDL");
        }
    }

    @Test
    public void menuAndExportKeysLocalizedInAllBundles() {
        Locale original = I18n.getLocale();
        try {
            I18n.setLocale(Locale.CHINA);
            Assert.assertEquals("导出SQL脚本", I18n.t("metadata.menu.export_sql_script"), "zh_CN menu label");
            Assert.assertTrue(I18n.t("metadata.export_sql_script.task_name").formatted("testdb").contains("testdb"),
                    "zh_CN task name key resolves");
            Assert.assertTrue(I18n.t("metadata.export_sql_script.error.table").formatted("t", "err").contains("t"),
                    "zh_CN error key resolves");

            I18n.setLocale(Locale.TRADITIONAL_CHINESE);
            Assert.assertEquals("匯出SQL腳本", I18n.t("metadata.menu.export_sql_script"), "zh_TW menu label");

            I18n.setLocale(Locale.ENGLISH);
            Assert.assertEquals("Export SQL Script", I18n.t("metadata.menu.export_sql_script"), "en menu label");
        } finally {
            I18n.setLocale(original);
        }
    }

    @Test
    public void cancellationThrowsAndCleansTempPostFile() throws Exception {
        Path dir = Files.createTempDirectory("dbboys-db-sql-cancel");
        Path dbFile = dir.resolve("cancel.db");
        try {
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
                 Statement st = c.createStatement()) {
                st.execute("CREATE TABLE t (id INTEGER PRIMARY KEY)");
                for (int i = 1; i <= 50; i++) {
                    st.execute("INSERT INTO t VALUES (" + i + ")");
                }
            }
            SqliteDialect platform = new SqliteDialect();
            DatabaseService service = newSqliteService(platform, dbFile);
            Connect connect = new Connect();
            connect.setDbtype("SQLITE");
            connect.setProps("[]");
            Database database = new Database("main");
            Path tmpDir = Path.of(System.getProperty("java.io.tmpdir"));
            int before = countTempPostFiles(tmpDir);

            AtomicInteger checks = new AtomicInteger();
            boolean cancelled = false;
            try (Connection dataConn = DriverManager.getConnection("jdbc:sqlite:" + dbFile)) {
                DatabaseSqlScriptExporter.writeScript(
                        new StringWriter(), service, connect, database, "", "",
                        dataConn, null, null, null,
                        () -> checks.incrementAndGet() > 8);
            } catch (CancellationException expected) {
                cancelled = true;
            }

            Assert.assertTrue(cancelled, "cancellation propagates as CancellationException");
            Assert.assertEquals(before, countTempPostFiles(tmpDir),
                    "post-DDL temp file cleaned up after cancellation");
        } finally {
            cleanupDir(dir);
        }
    }

    @Test
    public void writeScriptAppliesFixedMaskConfigAndPerTableLobNullColumns() throws Exception {
        Path dir = Files.createTempDirectory("dbboys-db-sql-mask-lob");
        Path srcDb = dir.resolve("src.db");
        Path dstDb = dir.resolve("dst.db");
        Path scriptFile = dir.resolve("masked.sql");
        try {
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + srcDb);
                 Statement st = c.createStatement()) {
                st.execute("CREATE TABLE dept (id INTEGER PRIMARY KEY, name VARCHAR(50), memo VARCHAR(50))");
                st.execute("CREATE TABLE emp (id INTEGER PRIMARY KEY, name VARCHAR(50), payload VARCHAR(50))");
                st.execute("INSERT INTO dept VALUES (1, 'Alice', 'dept-note-1'), (2, 'Bob', 'dept-note-2')");
                st.execute("INSERT INTO emp VALUES (1, 'Carol', 'secret-lob-1'), (2, 'Dave', 'secret-lob-2')");
            }

            SqliteDialect platform = new SqliteDialect();
            DatabaseService sourceService = newSqliteService(platform, srcDb);
            Connect srcConnect = new Connect();
            srcConnect.setDbtype("SQLITE");
            srcConnect.setCatalog("main");
            srcConnect.setProps("[]");
            Database database = new Database("main");

            DataMaskConfig fixedMask = new DataMaskConfig(java.util.Map.of(
                    "name", new com.dbboys.service.export.DataMaskSpec(
                            com.dbboys.service.export.DataMaskRule.NULL, "")));

            StringWriter scriptWriter = new StringWriter();
            long writtenRows;
            try (Connection dataConn = DriverManager.getConnection("jdbc:sqlite:" + srcDb)) {
                writtenRows = DatabaseSqlScriptExporter.writeScript(
                        scriptWriter,
                        sourceService,
                        srcConnect,
                        database,
                        "",
                        "",
                        dataConn,
                        (conn, selectSql, cancelChecker) -> fixedMask,
                        null,
                        null,
                        () -> false,
                        table -> "emp".equalsIgnoreCase(table.getName())
                                ? java.util.Set.of("payload") : java.util.Set.of());
            }
            Assert.assertEquals(4L, writtenRows, "all 4 rows exported with fixed mask and LOB provider");

            String script = scriptWriter.toString();
            Assert.assertNotContains(script, "Alice", "mask rule nulls dept.name");
            Assert.assertNotContains(script, "Carol", "mask rule nulls emp.name too");
            Assert.assertNotContains(script, "secret-lob-1", "LOB provider column nulled even for VARCHAR type");
            Assert.assertContains(script, "dept-note-1", "unmasked column keeps original value");
            Files.writeString(scriptFile, script, StandardCharsets.UTF_8);

            DatabaseService targetService = newSqliteService(platform, dstDb);
            Connect dstConnect = new Connect();
            dstConnect.setDbtype("SQLITE");
            dstConnect.setCatalog("main");
            dstConnect.setProps("[]");
            targetService.importSqlScriptSync(dstConnect, scriptFile.toFile(), new BackgroundSqlTask());

            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dstDb);
                 Statement st = c.createStatement()) {
                Assert.assertEquals(2L, queryCount(st, "SELECT COUNT(*) FROM dept"), "dept rows replayed");
                Assert.assertEquals(2L, queryCount(st, "SELECT COUNT(*) FROM dept WHERE name IS NULL"),
                        "dept.name masked to NULL in both rows");
                Assert.assertEquals(2L, queryCount(st, "SELECT COUNT(*) FROM dept WHERE memo IS NOT NULL"),
                        "dept.memo not masked");
                Assert.assertEquals(2L, queryCount(st, "SELECT COUNT(*) FROM emp"), "emp rows replayed");
                Assert.assertEquals(2L, queryCount(st, "SELECT COUNT(*) FROM emp WHERE name IS NULL"),
                        "emp.name masked to NULL in both rows");
                Assert.assertEquals(2L, queryCount(st, "SELECT COUNT(*) FROM emp WHERE payload IS NULL"),
                        "emp.payload nulled via per-table LOB provider");
            }
        } finally {
            cleanupDir(dir);
        }
    }

    private static DatabaseService newSqliteService(SqliteDialect platform, Path dbFile) {
        ConnectionService connectionService = (ConnectionService) Proxy.newProxyInstance(
                ConnectionService.class.getClassLoader(),
                new Class<?>[]{ConnectionService.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getConnectionWithSessionInit", "createConnection" ->
                            DriverManager.getConnection("jdbc:sqlite:" + dbFile);
                    case "modifyProps" -> args != null && args.length > 0 ? ((Connect) args[0]).getProps() : "[]";
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        DatabasePlatformResolver resolver = new DatabasePlatformResolver() {
            @Override
            public MetadataRepository metadata(Connect connect) {
                return platform.metadata();
            }

            @Override
            public SqlexeRepository sqlexe(Connect connect) {
                return platform.sql();
            }

            @Override
            public DdlRepository ddl(Connect connect) {
                return platform.ddl();
            }

            @Override
            public InstanceAdminRepository admin(Connect connect) {
                return platform.admin();
            }

            @Override
            public Collection<DatabasePlatform> allPlatforms() {
                return List.of(platform);
            }

            @Override
            public DatabasePlatform getPlatform(String dbType) {
                return platform;
            }

            @Override
            public DatabasePlatform requirePlatform(Connect connect) {
                return platform;
            }

            @Override
            public DatabasePlatform requirePlatform(String dbType) {
                return platform;
            }
        };
        return new DatabaseService(connectionService, null, resolver);
    }

    private static int countTempPostFiles(Path tmpDir) throws Exception {
        int count = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(tmpDir, "dbboys-sql-script-post-*.sql")) {
            for (Path ignored : stream) {
                count++;
            }
        }
        return count;
    }

    private static long queryCount(Statement st, String sql) throws Exception {
        try (ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    private static void cleanupDir(Path dir) throws Exception {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.list(dir)) {
            for (Path p : stream.toList()) {
                Files.deleteIfExists(p);
            }
        }
        Files.deleteIfExists(dir);
    }
}
