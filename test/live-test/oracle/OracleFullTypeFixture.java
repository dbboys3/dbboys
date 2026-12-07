import com.dbboys.service.ddl.TableDdlConverter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Shared fixture for Oracle create/export and migration live tests. */
final class OracleFullTypeFixture {

    static final String PARENT = "TEST_PARENT";
    static final String TABLE = "TEST_ALL_TYPE";
    static final String TABLE_COPY = "TEST_ALL_TYPE_COPY";

    private OracleFullTypeFixture() {
    }

    static String parentDdl() {
        return read("parent.ddl.sql");
    }

    static String tableDdl() {
        return read("full_type.ddl.sql");
    }

    static void setupSource(Connection conn) throws SQLException {
        cleanup(conn);
        executeScript(conn, parentDdl());
        executeScript(conn, tableDdl());
        execute(conn, "INSERT INTO " + PARENT + "(ID, P_NAME) VALUES (1, 'p1')");
        execute(conn, "INSERT INTO " + PARENT + "(ID, P_NAME) VALUES (2, 'p2')");
        execute(conn, "INSERT INTO " + TABLE
                + " (ID, UNIQUE_CODE, PARENT_ID, T_VARCHAR) "
                + "VALUES (1, 'u1', 1, 'abc')");
    }

    static void cleanup(Connection conn) {
        dropQuietly(conn, TABLE_COPY);
        dropQuietly(conn, TABLE);
        dropQuietly(conn, PARENT);
    }

    static void dropQuietly(Connection conn, String table) {
        try {
            execute(conn, "DROP TABLE " + table + " CASCADE CONSTRAINTS");
        } catch (SQLException ignored) {
        }
    }

    static void executeScript(Connection conn, String script) throws SQLException {
        for (String statement : TableDdlConverter.executableStatements(script)) {
            execute(conn, withoutTerminator(statement));
        }
    }

    static void execute(Connection conn, String sql) throws SQLException {
        try (Statement statement = conn.createStatement()) {
            statement.execute(withoutTerminator(sql));
        }
    }

    private static String withoutTerminator(String sql) {
        String text = sql == null ? "" : sql.trim();
        while (text.endsWith(";")) {
            text = text.substring(0, text.length() - 1).stripTrailing();
        }
        return text;
    }

    static String abbreviate(String sql) {
        String text = sql == null ? "" : sql.replaceAll("\\s+", " ").trim();
        return text.length() <= 4000 ? text : text.substring(0, 4000) + "...";
    }

    private static String read(String fileName) {
        Path path = Path.of("test", "live-test", "oracle", "config", fileName);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read Oracle live DDL: " + path, e);
        }
    }
}
