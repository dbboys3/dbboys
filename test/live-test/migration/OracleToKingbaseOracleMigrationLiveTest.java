import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.model.Connect;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.service.migration.TableMigrationService;

import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/** Oracle 全对象 fixture 迁移到 db.kingbase.connection（跨族，TypeMapper 重建建表 DDL）。 */
public final class OracleToKingbaseOracleMigrationLiveTest {

    private static final Path CONFIG = Path.of(
            "test", "live-test", "migration", "oracle_to_kingbase_oracle.properties");
    private static final String PARENT = "TEST_PARENT";
    private static final String TABLE = "TEST_ALL_TYPE";

    private OracleToKingbaseOracleMigrationLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        Properties config = loadConfig();
        String sourceProfile = required(config, "source.connection");
        String targetProfile = required(config, "target.connection");
        String targetDatabase = required(config, "target.database");
        List<Path> sourceSqlFiles = sourceSqlFiles(required(config, "source.sql"));

        Connect source = new Connect(LiveTestConfig.savedConnection(sourceProfile));
        Connect target = new Connect(LiveTestConfig.savedConnection(targetProfile));
        target.setCatalog(targetDatabase);
        // Kingbase live connection is shared with PG mode; this suite explicitly
        // exercises Kingbase Oracle compatibility mode.
        target.setSqlmode("sqlmode=oracle");
        System.out.println("[INFO] source dbtype=" + source.getDbtype()
                + ", target dbtype=" + target.getDbtype()
                + ", target sqlmode=" + target.getSqlmode());

        try (Connection sourceConn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(source)) {
            sourceConn.setAutoCommit(true);
            cleanup(sourceConn);
            for (Path sqlFile : sourceSqlFiles) {
                OracleFullTypeFixture.executeScript(sourceConn, read(sqlFile));
            }
            execute(sourceConn, "INSERT INTO " + PARENT + "(ID, P_NAME) VALUES (1, 'p1')");
            execute(sourceConn, "INSERT INTO " + PARENT + "(ID, P_NAME) VALUES (2, 'p2')");
            execute(sourceConn, "INSERT INTO " + TABLE
                    + " (ID, UNIQUE_CODE, PARENT_ID, T_VARCHAR) "
                    + "VALUES (1, 'u1', 1, 'abc')");
        }

        try (Connection targetConn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(target)) {
            targetConn.setAutoCommit(true);
            cleanupTarget(targetConn);

            TableMigrationService.MigrationRequest request =
                    new TableMigrationService.MigrationRequest(
                            source, target, targetDatabase, null,
                            List.of(
                                    sourceRef(source, MigrationObjectRef.Kind.TABLE, PARENT),
                                    sourceRef(source, MigrationObjectRef.Kind.TABLE, TABLE)),
                            true, true, true, false, 1, 1, defaultTypeMappings());
            TableMigrationService.MigrationSummary summary =
                    invokeExecuteMigration(new TableMigrationService(), request);
            for (TableMigrationService.ItemResult result : summary.results()) {
                System.out.println("[MIGRATE] " + result.status() + " "
                        + result.object().displayName() + " rows=" + result.rowsCopied()
                        + (result.message() == null ? "" : " " + result.message())
                        + (result.errorSql() == null ? "" : " SQL=" + abbreviate(result.errorSql())));
                if (result.status() != TableMigrationService.ItemStatus.SUCCESS) {
                    throw new SQLException("migration failed: " + result.object().displayName()
                            + " " + result.message());
                }
            }
            verifyFullTable(targetConn);
        } finally {
            cleanupTarget(target);
            cleanup(source);
        }
        System.out.println("[DONE] Oracle -> Kingbase migration live test passed");
    }

    private static void verifyFullTable(Connection conn) throws SQLException {
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery("""
                     select a.attname, a.attgenerated,
                            pg_get_expr(d.adbin, d.adrelid) as generation_expression
                     from pg_attribute a
                     join pg_class c on c.oid = a.attrelid
                     left join pg_attrdef d
                       on d.adrelid = a.attrelid and d.adnum = a.attnum
                     where upper(c.relname) = 'TEST_ALL_TYPE'
                       and upper(a.attname) in ('T_SUM', 'T_UPPER_NAME')
                       and a.attnum > 0
                       and not a.attisdropped
                     """)) {
            int generatedColumns = 0;
            while (rs.next()) {
                String kind = rs.getString("attgenerated");
                String expression = rs.getString("generation_expression");
                checkValue(rs.getString("attname") + " generated", true,
                        kind != null && !kind.isBlank());
                checkValue(rs.getString("attname") + " expression", true,
                        expression != null && !expression.isBlank());
                generatedColumns++;
            }
            checkValue("generated column metadata", 2, generatedColumns);
        }
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + PARENT)) {
            checkValue("parent data migrated", rs.next() ? rs.getInt(1) : -1, 2);
        }
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT T_INTEGER, T_NUMBER, T_DATE, T_TIMESTAMP FROM " + TABLE
                             + " WHERE UNIQUE_CODE='u1'")) {
            if (!rs.next()) {
                throw new SQLException("default/generated row not found");
            }
            checkValue("default integer", 1000, rs.getInt("T_INTEGER"));
            BigDecimal number = rs.getBigDecimal("T_NUMBER");
            checkValue("default number", "99999.9999",
                    number == null ? null : number.stripTrailingZeros().toPlainString());
            for (String column : List.of("T_DATE", "T_TIMESTAMP")) {
                checkValue(column + " default", true, rs.getObject(column) != null);
            }
        }

        execute(conn, "INSERT INTO " + TABLE
                + " (ID, UNIQUE_CODE) VALUES (2, 'defaults')");
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT T_INTEGER FROM " + TABLE + " WHERE UNIQUE_CODE='defaults'")) {
            if (!rs.next()) {
                throw new SQLException("target default row not found");
            }
            checkValue("target default integer", 1000, rs.getInt("T_INTEGER"));
        }
        expectFailure(conn, "foreign key rejection",
                "INSERT INTO " + TABLE
                        + " (UNIQUE_CODE, PARENT_ID) VALUES ('bad-fk', 999999)");
    }

    private static Properties loadConfig() throws IOException {
        if (!Files.isRegularFile(CONFIG)) {
            throw new IllegalStateException("Migration config not found: " + CONFIG);
        }
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(CONFIG, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    /** Default Kingbase Oracle mode mappings for Oracle-only physical types. */
    private static Map<String, String> defaultTypeMappings() {
        return Map.of(
                "RAW", "BYTEA",
                "LONG RAW", "BYTEA",
                "BLOB", "BYTEA",
                "CLOB", "TEXT",
                "BINARY_FLOAT", "REAL",
                "BINARY_DOUBLE", "DOUBLE PRECISION");
    }

    private static List<Path> sourceSqlFiles(String value) {
        return java.util.Arrays.stream(value.split("[;,]"))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .map(Path::of)
                .toList();
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read source SQL: " + path, e);
        }
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing migration setting " + key + " in " + CONFIG);
        }
        return value.trim();
    }

    private static MigrationObjectRef sourceRef(Connect source, MigrationObjectRef.Kind kind,
                                                String name) {
        boolean schemaModel = isSchemaModel(source);
        String catalog = schemaModel ? null : catalogOf(source);
        String schema = schemaModel ? source.getUsername() : null;
        return new MigrationObjectRef(catalog, schema, kind, name, null);
    }

    private static boolean isSchemaModel(Connect connect) {
        try {
            return PlatformResolvers.get().requirePlatform(connect).catalogModel()
                    != DatabasePlatform.CatalogModel.DATABASE;
        } catch (Exception e) {
            return false;
        }
    }

    private static String catalogOf(Connect connect) {
        String catalog = connect.getCatalog();
        return catalog == null ? "" : catalog.trim();
    }

    private static TableMigrationService.MigrationSummary invokeExecuteMigration(
            TableMigrationService service,
            TableMigrationService.MigrationRequest request) throws Exception {
        Class<?> sessionHolderClass = null;
        for (Class<?> candidate : TableMigrationService.class.getDeclaredClasses()) {
            if ("SessionHolder".equals(candidate.getSimpleName())) {
                sessionHolderClass = candidate;
                break;
            }
        }
        if (sessionHolderClass == null) {
            throw new IllegalStateException("SessionHolder not found");
        }
        java.lang.reflect.Constructor<?> constructor =
                sessionHolderClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object sessionHolder = constructor.newInstance();
        java.lang.reflect.Method method = TableMigrationService.class.getDeclaredMethod(
                "executeMigration",
                TableMigrationService.MigrationRequest.class,
                TableMigrationService.ProgressListener.class,
                com.dbboys.model.BackgroundSqlTask.class,
                sessionHolderClass);
        method.setAccessible(true);
        try {
            Object result = method.invoke(service, request, null,
                    new com.dbboys.model.BackgroundSqlTask(), sessionHolder);
            return (TableMigrationService.MigrationSummary) result;
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            throw new Exception(cause);
        }
    }

    private static void cleanup(Connect connect) {
        try (Connection conn = new ConnectionServiceImpl().createConnection(new Connect(connect))) {
            cleanup(conn);
        } catch (Exception ignored) {
        }
    }

    private static void cleanup(Connection conn) {
        dropQuietly(conn, "DROP VIEW TEST_VIEW");
        dropQuietly(conn, "DROP SYNONYM TEST_SYN");
        dropQuietly(conn, "DROP TRIGGER TEST_TRG");
        dropQuietly(conn, "DROP FUNCTION TEST_FUNC");
        dropQuietly(conn, "DROP PROCEDURE TEST_PROC");
        dropQuietly(conn, "DROP PACKAGE TEST_PKG");
        dropQuietly(conn, "DROP TYPE TEST_TYPE FORCE");
        dropQuietly(conn, "DROP SEQUENCE TEST_SEQ");
        dropQuietly(conn, "DROP TABLE TEST_LOG CASCADE CONSTRAINTS");
        OracleFullTypeFixture.cleanup(conn);
    }

    private static void cleanupTarget(Connect connect) {
        try (Connection conn = new ConnectionServiceImpl().createConnection(new Connect(connect))) {
            cleanupTarget(conn);
        } catch (Exception ignored) {
        }
    }

    private static void cleanupTarget(Connection conn) {
        dropQuietly(conn, "DROP TABLE " + TABLE + " CASCADE");
        dropQuietly(conn, "DROP TABLE " + PARENT + " CASCADE");
        dropQuietly(conn, "DROP TABLE TEST_LOG CASCADE");
        dropQuietly(conn, "DROP VIEW TEST_VIEW");
        dropQuietly(conn, "DROP SEQUENCE TEST_SEQ");
        dropQuietly(conn, "DROP FUNCTION TEST_FUNC(VARCHAR)");
        dropQuietly(conn, "DROP PROCEDURE TEST_PROC");
        dropQuietly(conn, "DROP PACKAGE TEST_PKG");
        dropQuietly(conn, "DROP TYPE TEST_TYPE CASCADE");
        dropQuietly(conn, "DROP TRIGGER TEST_TRG");
    }

    private static void dropQuietly(Connection conn, String sql) {
        try {
            execute(conn, sql);
        } catch (SQLException ignored) {
        }
    }

    private static void execute(Connection conn, String sql) throws SQLException {
        try (Statement statement = conn.createStatement()) {
            String text = sql == null ? "" : sql.trim();
            while (text.endsWith(";")) {
                text = text.substring(0, text.length() - 1).stripTrailing();
            }
            statement.execute(text);
        }
    }

    private static void expectFailure(Connection conn, String label, String sql)
            throws SQLException {
        try {
            execute(conn, sql);
            throw new IllegalStateException(label + " unexpectedly succeeded");
        } catch (SQLException expected) {
            check(label, true);
        }
    }

    private static void check(String label, boolean passed) {
        if (!passed) {
            throw new IllegalStateException(label);
        }
        System.out.println("[PASS] " + label);
    }

    private static void checkValue(String label, Object expected, Object actual) {
        if (!java.util.Objects.equals(String.valueOf(expected), String.valueOf(actual))) {
            throw new IllegalStateException(label + ": expected=" + expected + ", actual=" + actual);
        }
        System.out.println("[PASS] " + label);
    }

    private static String abbreviate(String sql) {
        String text = sql == null ? "" : sql.replaceAll("\\s+", " ").trim();
        return text.length() <= 4000 ? text : text.substring(0, 4000) + "...";
    }
}
