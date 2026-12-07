import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.dialect.mysql.MysqlDdlRepository;
import com.dbboys.model.Connect;
import com.dbboys.service.ddl.TableDdlConverter;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Creates and exports the full MySQL type fixture on db.mysql.connection. */
public final class MysqlFullTypeCreateLiveTest {

    private MysqlFullTypeCreateLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        String profile = System.getProperty("dbboys.mysql.live.profile", "mysql");
        Connect source = new Connect(LiveTestConfig.savedConnection(profile));

        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
            conn.setAutoCommit(true);
            MysqlFullTypeFixture.cleanup(conn);
            try {
                MysqlFullTypeFixture.setupSource(conn);
                String exported = new MysqlDdlRepository()
                        .printTable(conn, MysqlFullTypeFixture.TABLE);
                System.out.println("[INFO] exported DDL:");
                System.out.println(exported);

                require(exported, "GENERATED ALWAYS AS");
                require(exported, "CHECK");
                require(exported, "FOREIGN KEY");
                require(exported, "ON UPDATE CURRENT_TIMESTAMP");

                executeScript(conn, "MySQL export replay",
                        retarget(exported, MysqlFullTypeFixture.TABLE,
                                MysqlFullTypeFixture.TABLE_COPY));
                check("export replay table exists",
                        tableExists(conn, MysqlFullTypeFixture.TABLE_COPY));
                verifyTable(conn, MysqlFullTypeFixture.TABLE_COPY);
            } finally {
                MysqlFullTypeFixture.cleanup(conn);
            }
        }
    }

    private static void verifyTable(Connection conn, String table) throws SQLException {
        execute(conn, "INSERT INTO " + table
                + " (unique_code, t_varchar) VALUES ('defaults', 'def')");
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT t_int, t_smallint, t_sum, t_upper_name, t_decimal, "
                             + "t_boolean, CASE WHEN t_json IS NULL THEN 0 ELSE 1 END AS json_present, "
                             + "t_date, t_time, t_datetime, t_datetime_ntz, "
                             + "t_timestamp, t_year, create_at FROM " + table
                             + " WHERE unique_code='defaults'")) {
            if (!rs.next()) {
                throw new SQLException("default/generated row not found");
            }
            checkValue("default int", 1000, rs.getInt("t_int"));
            checkValue("default smallint", 32767, rs.getInt("t_smallint"));
            checkValue("stored generated column", 33767, rs.getInt("t_sum"));
            checkValue("virtual generated column", "DEF", rs.getString("t_upper_name"));
            BigDecimal decimal = rs.getBigDecimal("t_decimal");
            checkValue("decimal default", "99999.9999",
                    decimal == null ? null : decimal.stripTrailingZeros().toPlainString());
            checkValue("boolean default", true, rs.getBoolean("t_boolean"));
            checkValue("json default", 1, rs.getInt("json_present"));
            for (String column : List.of(
                    "t_date", "t_time", "t_datetime", "t_datetime_ntz",
                    "t_timestamp", "t_year", "create_at")) {
                checkValue(column + " default", true, rs.getObject(column) != null);
            }
        }
        expectFailure(conn, "check rejection",
                "INSERT INTO " + table
                        + " (unique_code, t_decimal) VALUES ('bad-check', -1)");
        expectFailure(conn, "foreign key rejection",
                "INSERT INTO " + table
                        + " (unique_code, parent_id) VALUES ('bad-fk', 999999)");
    }

    private static String retarget(String ddl, String oldTable, String newTable) {
        String result = replaceIdentifier(ddl, oldTable, newTable);
        result = renameNamedObjects(result, Pattern.compile(
                        "(?i)((?:UNIQUE\\s+)?KEY\\s+)(`[^`]+`)"),
                "`" + newTable + "_IX_", "`");
        return renameNamedObjects(result, Pattern.compile(
                        "(?i)(CONSTRAINT\\s+)(`[^`]+`)"),
                "`" + newTable + "_CON_", "`");
    }

    private static String renameNamedObjects(String sql, Pattern pattern,
                                             String prefix, String suffix) {
        Matcher matcher = pattern.matcher(sql);
        StringBuilder result = new StringBuilder();
        int counter = 0;
        while (matcher.find()) {
            matcher.appendReplacement(result,
                    Matcher.quoteReplacement(matcher.group(1)
                            + prefix + (++counter) + suffix));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static String replaceIdentifier(String sql, String oldName, String newName) {
        return Pattern.compile(
                        "(?i)(?<![A-Za-z0-9_$])" + Pattern.quote(oldName) + "(?![A-Za-z0-9_$])")
                .matcher(sql)
                .replaceAll(Matcher.quoteReplacement(newName));
    }

    private static void executeScript(Connection conn, String label, String script)
            throws SQLException {
        List<String> statements = TableDdlConverter.executableStatements(script);
        if (statements.isEmpty()) {
            throw new SQLException(label + " has no executable statements");
        }
        for (String statement : statements) {
            try {
                execute(conn, statement);
            } catch (SQLException e) {
                throw new SQLException(label + " failed: "
                        + MysqlFullTypeFixture.abbreviate(statement)
                        + " [" + e.getSQLState() + ", " + e.getErrorCode()
                        + ", " + e.getMessage() + "]", e);
            }
        }
    }

    private static boolean tableExists(Connection conn, String table) throws SQLException {
        try (ResultSet rs = conn.getMetaData().getTables(null, null, table, null)) {
            return rs.next();
        }
    }

    private static void execute(Connection conn, String sql) throws SQLException {
        MysqlFullTypeFixture.execute(conn, sql);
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

    private static void require(String text, String fragment) {
        if (!text.toUpperCase().contains(fragment.toUpperCase())) {
            throw new IllegalStateException("DDL missing " + fragment);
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
}
