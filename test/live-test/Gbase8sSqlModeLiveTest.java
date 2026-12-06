import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.dialect.gbase8s.Gbase8sSqlParser;
import com.dbboys.dialect.gbase8s.Gbase8sSqlexeRepository;
import com.dbboys.model.Connect;
import com.dbboys.model.Sql;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Live SQLMODE matrix for GBase 8s.
 *
 * <p>Each saved connection is forced into one SQLMODE, then verified through
 * the production parser selector and real database execution.</p>
 */
public final class Gbase8sSqlModeLiveTest {

    private static final List<ModeCase> CASES = List.of(
            new ModeCase(
                    "gbase8s",
                    "gbase",
                    "DB_LT_MODE_GBASE",
                    "Gbase8sSqlParser",
                    """
                    CREATE PROCEDURE DB_LT_MODE_GBASE()
                    RETURNING INTEGER;
                    DEFINE v INTEGER;
                    LET v = 1;
                    RETURN v;
                    END PROCEDURE;
                    SELECT 1 FROM sysmaster:sysdual;
                    """,
                    "SELECT 1 AS MODE_PROBE FROM sysmaster:sysdual"),
            new ModeCase(
                    "gbase8s.oracle",
                    "oracle",
                    "DB_LT_MODE_ORACLE",
                    "OracleSqlParser",
                    """
                    CREATE OR REPLACE PROCEDURE DB_LT_MODE_ORACLE IS
                    BEGIN
                      NULL;
                    END;
                    /
                    SELECT 1 FROM dual;
                    """,
                    "SELECT 1 AS MODE_PROBE FROM dual"),
            new ModeCase(
                    "gbase8s.mysql",
                    "mysql",
                    "DB_LT_MODE_MYSQL",
                    "MysqlSqlParser",
                    """
                    DELIMITER $$
                    CREATE PROCEDURE DB_LT_MODE_MYSQL()
                    BEGIN
                      SELECT 1;
                    END$$
                    DELIMITER ;
                    SELECT 1;
                    """,
                    "SELECT DISTINCTROW 1 AS MODE_PROBE FROM dual"));

    private static int checks;
    private static int failures;

    private Gbase8sSqlModeLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        String database = LiveTestConfig.required("gbase8s.database");

        for (ModeCase modeCase : CASES) {
            System.out.println();
            System.out.println("=== " + modeCase.profileName() + " / " + modeCase.sqlMode() + " ===");
            try {
                runMode(modeCase, database);
            } catch (Throwable t) {
                fail(modeCase.profileName() + " aborted", t);
            }
        }

        System.out.println();
        System.out.println("SQLMODE checks: " + checks + ", failures: " + failures);
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void runMode(ModeCase modeCase, String database) throws Exception {
        Connect saved = LiveTestConfig.savedConnection(modeCase.profileName());
        Connect session = new Connect(saved);
        session.setCatalog(database);
        session.setSessionCatalog(database);

        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(session)) {
            forceMode(conn, modeCase);
            check(modeCase.profileName() + " live sqlmode",
                    modeCase.sqlMode().equals(currentSqlMode(conn)),
                    "expected=" + modeCase.sqlMode());

            SqlParser parser = SqlParserSelector.resolve(session, modeCase.sqlMode());
            check(modeCase.profileName() + " parser selection",
                    parser.getClass().getSimpleName().equals(modeCase.parserClass()),
                    "expected=" + modeCase.parserClass() + ", actual=" + parser.getClass().getName());

            check(modeCase.profileName() + " routine parser count",
                    parser.countExecutableStatements(modeCase.parserScript()) == 2,
                    modeCase.parserScript());

            Sql routine = parser.modifySql(new Sql(), modeCase.parserScript());
            check(modeCase.profileName() + " routine classified as one block",
                    routine.getSqlEnd() && "MULTI_LINE_SQL".equals(routine.getSqlType()),
                    "type=" + routine.getSqlType() + ", end=" + routine.getSqlEnd());

            executeFeatureQuery(conn, parser, modeCase);
            executeCrudMatrix(conn, parser, modeCase);
        }

        Sql switchSql = new Gbase8sSqlParser().modifySql(
                new Sql(), "SET ENVIRONMENT SQLMODE 'oracle'");
        check("mode switch captured by GBase parser",
                "oracle".equalsIgnoreCase(switchSql.getSqlmode()),
                "sqlmode=" + switchSql.getSqlmode());
    }

    private static void forceMode(Connection conn, ModeCase modeCase) throws SQLException {
        String sql = switch (modeCase.sqlMode()) {
            case "oracle" -> Gbase8sSqlexeRepository.SQLMODE_ORACLE;
            case "mysql" -> Gbase8sSqlexeRepository.SQLMODE_MYSQL;
            default -> Gbase8sSqlexeRepository.SQLMODE_GBASE;
        };
        try (Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String currentSqlMode(Connection conn) throws SQLException {
        List<String> modes = new Gbase8sSqlexeRepository().getSqlModes(conn);
        if (modes.isEmpty()) {
            return "";
        }
        String first = modes.get(0);
        int separator = first.indexOf('=');
        return separator >= 0 ? first.substring(separator + 1) : first;
    }

    private static void executeFeatureQuery(Connection conn, SqlParser parser, ModeCase modeCase)
            throws SQLException {
        Sql parsed = parseOne(parser, modeCase.featureSql());
        check(modeCase.profileName() + " feature SELECT parsed",
                parsed.getSqlEnd() && "SELECT".equals(parsed.getSqlType()),
                "type=" + parsed.getSqlType() + ", end=" + parsed.getSqlEnd());
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(parsed.getSqlstr())) {
            boolean hasRow = rs.next();
            check(modeCase.profileName() + " feature SELECT returns row", hasRow,
                    modeCase.featureSql());
            if (hasRow) {
                check(modeCase.profileName() + " feature SELECT value",
                        rs.getInt(1) == 1, "value=" + rs.getInt(1));
            }
        }
    }

    private static void executeCrudMatrix(Connection conn, SqlParser parser, ModeCase modeCase)
            throws SQLException {
        String table = modeCase.tableName();
        boolean originalAutoCommit = conn.getAutoCommit();
        try {
            conn.setAutoCommit(true);
            dropQuietly(conn, table);

            executeParsed(conn, parser,
                    "CREATE TABLE " + table
                            + " (ID INTEGER PRIMARY KEY, NAME VARCHAR(50), AMOUNT DECIMAL(10,2))");
            check(modeCase.profileName() + " CREATE TABLE", tableExists(conn, table), table);

            executeParsed(conn, parser,
                    "INSERT INTO " + table + " (ID, NAME, AMOUNT) VALUES (1, 'alice', 10.50)");
            executeParsed(conn, parser,
                    "INSERT INTO " + table + " (ID, NAME, AMOUNT) VALUES (2, 'bob', 20.00)");
            check(modeCase.profileName() + " INSERT rows", countRows(conn, table) == 2,
                    "rows=" + countRows(conn, table));

            Sql aggregate = parseOne(parser,
                    "SELECT COUNT(*), SUM(AMOUNT) FROM " + table);
            try (Statement statement = conn.createStatement();
                 ResultSet rs = statement.executeQuery(aggregate.getSqlstr())) {
                rs.next();
                check(modeCase.profileName() + " aggregate count", rs.getInt(1) == 2,
                        "count=" + rs.getInt(1));
                BigDecimal sum = rs.getBigDecimal(2);
                check(modeCase.profileName() + " aggregate sum",
                        sum != null && sum.compareTo(new BigDecimal("30.50")) == 0,
                        "sum=" + sum);
            }

            executeParsed(conn, parser,
                    "UPDATE " + table + " SET AMOUNT = AMOUNT + 1 WHERE ID = 1");
            check(modeCase.profileName() + " UPDATE value",
                    decimalValue(conn, "SELECT AMOUNT FROM " + table + " WHERE ID = 1")
                            .compareTo(new BigDecimal("11.50")) == 0,
                    "expected=11.50");

            executeParsed(conn, parser,
                    "DELETE FROM " + table + " WHERE ID = 2");
            check(modeCase.profileName() + " DELETE row", countRows(conn, table) == 1,
                    "rows=" + countRows(conn, table));

            conn.setAutoCommit(false);
            executeParsed(conn, parser,
                    "INSERT INTO " + table + " (ID, NAME, AMOUNT) VALUES (3, 'rollback', 99.00)");
            conn.rollback();
            conn.setAutoCommit(true);
            check(modeCase.profileName() + " transaction rollback", countRows(conn, table) == 1,
                    "rows=" + countRows(conn, table));
        } finally {
            try {
                conn.rollback();
            } catch (SQLException ignored) {
            }
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ignored) {
            }
            dropQuietly(conn, table);
            try {
                conn.setAutoCommit(originalAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    private static Sql parseOne(SqlParser parser, String sql) {
        Sql parsed = parser.modifySql(new Sql(), sql);
        if (!parsed.getSqlEnd()) {
            throw new IllegalStateException("Parser did not complete SQL: " + sql);
        }
        return parsed;
    }

    private static void executeParsed(Connection conn, SqlParser parser, String sql)
            throws SQLException {
        Sql parsed = parseOne(parser, sql);
        try (Statement statement = conn.createStatement()) {
            statement.execute(parsed.getSqlstr());
        }
    }

    private static boolean tableExists(Connection conn, String table) throws SQLException {
        try (ResultSet rs = conn.getMetaData().getTables(null, null, table, new String[]{"TABLE"})) {
            return rs.next();
        }
    }

    private static int countRows(Connection conn, String table) throws SQLException {
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private static BigDecimal decimalValue(Connection conn, String sql) throws SQLException {
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getBigDecimal(1) : null;
        }
    }

    private static void dropQuietly(Connection conn, String table) {
        try (Statement statement = conn.createStatement()) {
            statement.execute("DROP TABLE " + table);
        } catch (SQLException ignored) {
        }
    }

    private static void check(String label, boolean passed, String detail) {
        checks++;
        if (!passed) {
            failures++;
        }
        System.out.println((passed ? "[PASS] " : "[FAIL] ") + label
                + (passed ? "" : " :: " + detail));
    }

    private static void fail(String label, Throwable error) {
        checks++;
        failures++;
        System.out.println("[FAIL] " + label + " :: " + error.getClass().getSimpleName()
                + ": " + error.getMessage());
    }

    private record ModeCase(
            String profileName,
            String sqlMode,
            String tableName,
            String parserClass,
            String parserScript,
            String featureSql) {
    }
}
