import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Shared fixture for the MySQL full-type create/export and migration live tests. */
final class MysqlFullTypeFixture {

    static final String PARENT = "test_parent";
    static final String TABLE = "test_all_type";
    static final String TABLE_COPY = "test_all_type_copy";

    private MysqlFullTypeFixture() {
    }

    static String parentDdl() {
        return read("parent.ddl.sql");
    }

    static String tableDdl() {
        return read("full_type.ddl.sql");
    }

    static void setupSource(Connection conn) throws SQLException {
        cleanup(conn);
        execute(conn, parentDdl());
        execute(conn, tableDdl());
        execute(conn, "INSERT INTO " + PARENT + "(p_name) VALUES ('p1'), ('p2')");
        execute(conn, "INSERT INTO " + TABLE
                + " (unique_code, parent_id, t_varchar) "
                + "SELECT 'u1', id, 'abc' FROM " + PARENT + " ORDER BY id LIMIT 1");
    }

    static void cleanup(Connection conn) {
        dropQuietly(conn, TABLE_COPY);
        dropQuietly(conn, TABLE);
        dropQuietly(conn, PARENT);
    }

    static void dropQuietly(Connection conn, String table) {
        try {
            execute(conn, "DROP TABLE IF EXISTS " + table);
        } catch (SQLException ignored) {
        }
    }

    static void execute(Connection conn, String sql) throws SQLException {
        try (Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    static String abbreviate(String sql) {
        String text = sql == null ? "" : sql.replaceAll("\\s+", " ").trim();
        return text.length() <= 4000 ? text : text.substring(0, 4000) + "...";
    }

    private static String read(String fileName) {
        Path path = Path.of("test", "live-test", "mysql", "config", fileName);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read MySQL live DDL: " + path, e);
        }
    }
}
