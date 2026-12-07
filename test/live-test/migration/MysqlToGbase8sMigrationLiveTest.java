import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.core.SqlErrorPosition;
import com.dbboys.dialect.common.ErrorPositionSupport;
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

/** One migration case driven by one properties file and external source SQL files. */
public final class MysqlToGbase8sMigrationLiveTest {

    private static final Path CONFIG = Path.of(
            "test", "live-test", "migration", "mysql_to_gbase8s_mysql.properties");
    private static final String PARENT = "test_parent";
    private static final String TABLE = "test_all_type";

    private MysqlToGbase8sMigrationLiveTest() {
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
        target.setSessionCatalog(targetDatabase);

        try (Connection sourceConn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(source)) {
            sourceConn.setAutoCommit(true);
            cleanup(sourceConn);
            for (Path sqlFile : sourceSqlFiles) {
                executeNamed(sourceConn, "source SQL " + sqlFile, read(sqlFile));
            }
            execute(sourceConn, "INSERT INTO " + PARENT + "(p_name) VALUES ('p1'), ('p2')");
            execute(sourceConn, "INSERT INTO " + TABLE
                    + " (unique_code, parent_id, t_varchar) "
                    + "SELECT 'u1', id, 'abc' FROM " + PARENT + " ORDER BY id LIMIT 1");
        }

        try (Connection targetConn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(target)) {
            targetConn.setAutoCommit(true);
            execute(targetConn, "SET ENVIRONMENT SQLMODE 'mysql'");
            cleanup(targetConn);

            TableMigrationService.MigrationRequest request =
                    new TableMigrationService.MigrationRequest(
                            source, target, targetDatabase, null,
                            List.of(sourceRef(source, PARENT), sourceRef(source, TABLE)),
                            true, true, true, false, 1, 1, Map.of());
            TableMigrationService.MigrationSummary summary =
                    invokeExecuteMigration(new TableMigrationService(), request);
            for (TableMigrationService.ItemResult result : summary.results()) {
                System.out.println("[MIGRATE] " + result.status() + " "
                        + result.object().displayName() + " rows=" + result.rowsCopied()
                        + (result.message() == null ? "" : " " + result.message())
                        + (result.errorSql() == null ? "" : " SQL=" + abbreviate(result.errorSql())));
                if (result.status() != TableMigrationService.ItemStatus.SUCCESS) {
                    diagnoseTargetSql(targetConn, result.errorSql());
                    throw new SQLException("migration failed: " + result.object().displayName()
                            + " " + result.message());
                }
            }
            verifyFullTable(targetConn);
        } finally {
            cleanup(target);
            cleanup(source);
        }
    }

    private static void verifyFullTable(Connection conn) throws SQLException {
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + PARENT)) {
            checkValue("parent data migrated", rs.next() ? rs.getInt(1) : -1, 2);
        }
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT t_int, t_smallint, t_sum, t_upper_name, t_decimal, "
                             + "t_boolean, CASE WHEN t_json IS NULL THEN 0 ELSE 1 END AS json_present, "
                             + "t_date, t_time, t_datetime, t_datetime_ntz, "
                             + "t_timestamp, t_year, create_at FROM " + TABLE
                             + " WHERE unique_code='u1'")) {
            if (!rs.next()) {
                throw new SQLException("default/generated row not found");
            }
            checkValue("default int", 1000, rs.getInt("t_int"));
            checkValue("default smallint", 32767, rs.getInt("t_smallint"));
            checkValue("stored generated column", 33767, rs.getInt("t_sum"));
            checkValue("virtual generated column", "ABC", rs.getString("t_upper_name"));
            BigDecimal decimal = rs.getBigDecimal("t_decimal");
            checkValue("decimal default", "99999.9999",
                    decimal == null ? null : decimal.stripTrailingZeros().toPlainString());
            checkValue("boolean default", true, rs.getBoolean("t_boolean"));
            checkValue("json data migrated", 1, rs.getInt("json_present"));
            for (String column : List.of(
                    "t_date", "t_time", "t_datetime", "t_datetime_ntz",
                    "t_timestamp", "t_year", "create_at")) {
                checkValue(column + " default", true, rs.getObject(column) != null);
            }
        }

        execute(conn, "INSERT INTO " + TABLE
                + " (unique_code, t_varchar) VALUES ('defaults', 'def')");
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT CASE WHEN t_json IS NULL THEN 0 ELSE 1 END AS json_present, "
                             + "t_sum, t_upper_name FROM " + TABLE
                             + " WHERE unique_code='defaults'")) {
            if (!rs.next()) {
                throw new SQLException("target default row not found");
            }
            checkValue("target json default", 1, rs.getInt("json_present"));
            checkValue("target stored generated default", 33767, rs.getInt("t_sum"));
            checkValue("target virtual generated default", "DEF", rs.getString("t_upper_name"));
        }
        expectFailure(conn, "check rejection",
                "INSERT INTO " + TABLE
                        + " (unique_code, t_decimal) VALUES ('bad-check', -1)");
        expectFailure(conn, "foreign key rejection",
                "INSERT INTO " + TABLE
                        + " (unique_code, parent_id) VALUES ('bad-fk', 999999)");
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

    private static void diagnoseTargetSql(Connection conn, String sql) {
        if (sql == null || sql.isBlank()) {
            return;
        }
        try {
            execute(conn, sql);
        } catch (SQLException e) {
            SqlErrorPosition position = ErrorPositionSupport.locateInformixFamily(
                    conn, e, sql, e.getMessage());
            if (position == null) {
                System.out.println("[DIAG] target SQL failed without position: " + e.getMessage());
                return;
            }
            int offset = position.offset();
            int start = Math.max(0, offset - 80);
            int end = Math.min(sql.length(), offset + 120);
            System.out.println("[DIAG] target SQL offset=" + offset
                    + " near=" + sql.substring(start, end).replaceAll("\\s+", " "));
        }
    }

    private static MigrationObjectRef sourceRef(Connect source, String table) {
        boolean schemaModel = isSchemaModel(source);
        String catalog = schemaModel ? null : catalogOf(source);
        String schema = schemaModel ? source.getUsername() : null;
        return new MigrationObjectRef(
                catalog, schema, MigrationObjectRef.Kind.TABLE, table, null);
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
        dropQuietly(conn, TABLE);
        dropQuietly(conn, PARENT);
    }

    private static void dropQuietly(Connection conn, String table) {
        try {
            execute(conn, "DROP TABLE IF EXISTS " + table);
        } catch (SQLException ignored) {
        }
    }

    private static void executeNamed(Connection conn, String label, String sql) throws SQLException {
        try {
            execute(conn, sql);
        } catch (SQLException e) {
            throw new SQLException(label + " failed: " + abbreviate(sql)
                    + " [" + e.getSQLState() + ", " + e.getErrorCode()
                    + ", " + e.getMessage() + "]", e);
        }
    }

    private static void execute(Connection conn, String sql) throws SQLException {
        try (Statement statement = conn.createStatement()) {
            statement.execute(sql);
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
