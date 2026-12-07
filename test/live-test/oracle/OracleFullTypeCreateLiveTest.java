import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.dialect.oracle.OracleDdlRepository;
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

/** Creates and exports the full Oracle type fixture on db.oracle.connection. */
public final class OracleFullTypeCreateLiveTest {

    private OracleFullTypeCreateLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        Connect source = new Connect(LiveTestConfig.savedConnection("oracle"));
        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(source)) {
            conn.setAutoCommit(true);
            OracleFullTypeFixture.cleanup(conn);
            try {
                OracleFullTypeFixture.setupSource(conn);
                String exported = new OracleDdlRepository()
                        .printTable(conn, OracleFullTypeFixture.TABLE);
                System.out.println("[INFO] exported DDL:");
                System.out.println(exported);
                require(exported, "GENERATED ALWAYS AS");
                require(exported, "CHECK");
                require(exported, "FOREIGN KEY");

                executeScript(conn, "Oracle export replay",
                        retarget(exported, OracleFullTypeFixture.TABLE,
                                OracleFullTypeFixture.TABLE_COPY));
                check("export replay table exists",
                        tableExists(conn, OracleFullTypeFixture.TABLE_COPY));
                verifyTable(conn, OracleFullTypeFixture.TABLE_COPY);
            } finally {
                OracleFullTypeFixture.cleanup(conn);
            }
        }
    }

    private static void verifyTable(Connection conn, String table) throws SQLException {
        execute(conn, "INSERT INTO " + table
                + " (ID, UNIQUE_CODE) VALUES (2, 'defaults')");
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT T_INTEGER, T_NUMBER, T_SUM, T_UPPER_NAME, "
                             + "T_DATE, T_TIMESTAMP, T_TIMESTAMP_TZ FROM " + table
                             + " WHERE UNIQUE_CODE='defaults'")) {
            if (!rs.next()) {
                throw new SQLException("default/generated row not found");
            }
            checkValue("default integer", 1000, rs.getInt("T_INTEGER"));
            BigDecimal number = rs.getBigDecimal("T_NUMBER");
            checkValue("default number", "99999.9999",
                    number == null ? null : number.stripTrailingZeros().toPlainString());
            checkValue("generated sum", 1100, rs.getInt("T_SUM"));
            checkValue("generated upper", "DEF", rs.getString("T_UPPER_NAME"));
            for (String column : List.of("T_DATE", "T_TIMESTAMP", "T_TIMESTAMP_TZ")) {
                checkValue(column + " default", true, rs.getObject(column) != null);
            }
        }
        expectFailure(conn, "check rejection",
                "INSERT INTO " + table
                        + " (UNIQUE_CODE, T_NUMBER) VALUES ('bad-check', -1)");
        expectFailure(conn, "foreign key rejection",
                "INSERT INTO " + table
                        + " (UNIQUE_CODE, PARENT_ID) VALUES ('bad-fk', 999999)");
    }

    private static String retarget(String ddl, String oldTable, String newTable) {
        String result = replaceIdentifier(ddl, oldTable, newTable);
        result = renameNamedObjects(result, Pattern.compile(
                        "(?i)(CREATE\\s+(?:UNIQUE\\s+)?INDEX\\s+)"
                                + "((?:\"[^\"]+\"\\.)?(?:\"[^\"]+\"|\\S+))"),
                newTable + "_IX_");
        return renameNamedObjects(result, Pattern.compile(
                        "(?i)(CONSTRAINT\\s+)"
                                + "((?:\"[^\"]+\"\\.)?(?:\"[^\"]+\"|\\S+))"),
                newTable + "_CON_");
    }

    private static String renameNamedObjects(String sql, Pattern pattern, String prefix) {
        Matcher matcher = pattern.matcher(sql);
        StringBuilder result = new StringBuilder();
        int counter = 0;
        while (matcher.find()) {
            matcher.appendReplacement(result,
                    Matcher.quoteReplacement(matcher.group(1)
                            + "\"" + prefix + (++counter) + "\""));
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
        for (String statement : statements) {
            try {
                execute(conn, statement);
            } catch (SQLException e) {
                throw new SQLException(label + " failed: "
                        + OracleFullTypeFixture.abbreviate(statement)
                        + " [" + e.getErrorCode() + ", " + e.getMessage() + "]", e);
            }
        }
    }

    private static boolean tableExists(Connection conn, String table) throws SQLException {
        try (ResultSet rs = conn.getMetaData().getTables(null, null, table, null)) {
            return rs.next();
        }
    }

    private static void execute(Connection conn, String sql) throws SQLException {
        OracleFullTypeFixture.execute(conn, sql);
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
