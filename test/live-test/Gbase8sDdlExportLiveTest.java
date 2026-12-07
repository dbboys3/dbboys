import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.dialect.gbase8s.Gbase8sDdlRepository;
import com.dbboys.dialect.gbase8s.Gbase8sSqlexeRepository;
import com.dbboys.model.Connect;
import com.dbboys.service.ddl.TableDdlConverter;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Live DDL-export matrix for GBase 8s in GBase (Informix), MySQL, and Oracle
 * SQLMODE.
 *
 * <p>Each scenario creates real mode-specific table objects, exports each
 * table through the production {@link Gbase8sDdlRepository}, checks expected
 * mode syntax, replays the exported DDL under a new table name, and compares
 * JDBC schema metadata and re-exported DDL between the original and replay.</p>
 */
public final class Gbase8sDdlExportLiveTest {

    private static final String TABLE_PREFIX = "D8_LT_DDL_";
    private static final List<ModeCase> CASES = List.of(
            new ModeCase(
                    "gbase8s",
                    "gbase",
                    "GBase",
                    List.of(
                            scenario("GBASE_BASIC",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_GBASE_BASIC (
                                              ID SERIAL PRIMARY KEY,
                                              NAME VARCHAR(40) NOT NULL,
                                              AMOUNT DECIMAL(10,2) DEFAULT 0.00,
                                              CREATED DATETIME YEAR TO SECOND,
                                              NOTE LVARCHAR(200)
                                            )
                                            """),
                                    "ID SERIAL",
                                    "NAME VARCHAR(40) NOT NULL",
                                    "AMOUNT DECIMAL(10,2) DEFAULT 0.00",
                                    "CREATED DATETIME YEAR TO SECOND"),
                            scenario("GBASE_CONSTRAINTS",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_GBASE_CONSTRAINTS (
                                              ID INTEGER NOT NULL,
                                              CODE VARCHAR(20) NOT NULL,
                                              QTY INTEGER DEFAULT 1,
                                              STATUS CHAR(1) DEFAULT 'A',
                                              PRIMARY KEY (ID),
                                              UNIQUE (CODE),
                                              CHECK (QTY >= 0)
                                            )
                                            """,
                                            "CREATE INDEX IX_D8_LT_DDL_GBASE_CONSTRAINTS_QTY "
                                                    + "ON D8_LT_DDL_GBASE_CONSTRAINTS (QTY)",
                                            "COMMENT ON TABLE D8_LT_DDL_GBASE_CONSTRAINTS "
                                                    + "IS 'constraint table comment'",
                                            "COMMENT ON COLUMN D8_LT_DDL_GBASE_CONSTRAINTS.CODE "
                                                    + "IS 'business code'"),
                                    "PRIMARY KEY",
                                    "UNIQUE",
                                    "CHECK",
                                    "CREATE INDEX",
                                    "COMMENT ON TABLE",
                                    "COMMENT ON COLUMN",
                                    "'business code'"),
                            scenario("GBASE_CHILD",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_GBASE_PARENT (
                                              ID INTEGER PRIMARY KEY,
                                              CODE VARCHAR(20) NOT NULL
                                            )
                                            """,
                                            """
                                            CREATE TABLE D8_LT_DDL_GBASE_CHILD (
                                              ID INTEGER PRIMARY KEY,
                                              PARENT_ID INTEGER NOT NULL,
                                              NOTE VARCHAR(40),
                                              FOREIGN KEY (PARENT_ID)
                                                REFERENCES D8_LT_DDL_GBASE_PARENT(ID)
                                                ON DELETE CASCADE
                                            )
                                            """),
                                    "FOREIGN KEY",
                                    "REFERENCES",
                                    "ON DELETE CASCADE"),
                            scenario("GBASE_TYPES",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_GBASE_TYPES (
                                              ID SERIAL8,
                                              CODE VARCHAR(16) DEFAULT 'seed' NOT NULL,
                                              QTY SMALLINT DEFAULT 7,
                                              PRICE DECIMAL(12,2) DEFAULT 0,
                                              CREATED DATETIME YEAR TO FRACTION(3)
                                            )
                                            """),
                                    "SERIAL8",
                                    "SMALLINT",
                                    "DECIMAL(12,2)",
                                    "DATETIME YEAR TO FRACTION(3)")),
                    List.of(
                            "D8_LT_DDL_GBASE_BASIC",
                            "D8_LT_DDL_GBASE_CONSTRAINTS",
                            "D8_LT_DDL_GBASE_CHILD",
                            "D8_LT_DDL_GBASE_PARENT",
                            "D8_LT_DDL_GBASE_TYPES")),
            new ModeCase(
                    "gbase8s.mysql",
                    "mysql",
                    "MySQL",
                    List.of(
                            scenario("MYSQL_BASIC",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_MYSQL_BASIC (
                                              ID INT NOT NULL PRIMARY KEY,
                                              NAME VARCHAR(40) NOT NULL,
                                              AMOUNT DECIMAL(10,2) DEFAULT 0.00,
                                              CREATED DATETIME,
                                              NOTE TEXT
                                            )
                                            """),
                                    "INT",
                                    "VARCHAR(40) NOT NULL",
                                    "DECIMAL(10,2) DEFAULT 0.",
                                    "DATETIME",
                                    "VARCHAR2(65535)"),
                            scenario("MYSQL_CONSTRAINTS",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_MYSQL_CONSTRAINTS (
                                              ID INT NOT NULL,
                                              CODE VARCHAR(20) NOT NULL COMMENT 'business code',
                                              QTY INT DEFAULT 1,
                                              STATUS CHAR(1) DEFAULT 'A',
                                              PRIMARY KEY (ID),
                                              UNIQUE KEY UQ_D8_LT_DDL_MYSQL_CONSTRAINTS_CODE (CODE),
                                              KEY IX_D8_LT_DDL_MYSQL_CONSTRAINTS_QTY (QTY),
                                              CONSTRAINT CK_D8_LT_DDL_MYSQL_CONSTRAINTS_QTY CHECK (QTY >= 0)
                                            ) COMMENT='constraint table comment'
                                            """),
                                    "PRIMARY KEY",
                                    "UNIQUE KEY",
                                    "CHECK",
                                    "COMMENT 'business code'",
                                    "COMMENT 'constraint table comment'"),
                            scenario("MYSQL_CHILD",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_MYSQL_PARENT (
                                              ID INT NOT NULL PRIMARY KEY,
                                              CODE VARCHAR(20) NOT NULL
                                            )
                                            """,
                                            """
                                            CREATE TABLE D8_LT_DDL_MYSQL_CHILD (
                                              ID INT NOT NULL PRIMARY KEY,
                                              PARENT_ID INT NOT NULL,
                                              NOTE VARCHAR(40),
                                              CONSTRAINT FK_D8_LT_DDL_MYSQL_CHILD_PARENT
                                                FOREIGN KEY (PARENT_ID)
                                                REFERENCES D8_LT_DDL_MYSQL_PARENT(ID)
                                                ON DELETE CASCADE
                                                ON UPDATE CASCADE
                                            )
                                            """),
                                    "FOREIGN KEY",
                                    "REFERENCES",
                                    "ON DELETE CASCADE",
                                    "ON UPDATE CASCADE"),
                            scenarioWithoutReplay("MYSQL_AUTO_INCREMENT",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_MYSQL_AUTO_INCREMENT (
                                              ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                                              TOKEN VARCHAR(32) NOT NULL DEFAULT 'seed',
                                              QTY TINYINT DEFAULT 7,
                                              CREATED TIMESTAMP
                                            )
                                            """),
                                    "AUTO_INCREMENT",
                                    "BIGSERIAL",
                                    "TINYINT",
                                    "TIMESTAMP")),
                    List.of(
                            "D8_LT_DDL_MYSQL_BASIC",
                            "D8_LT_DDL_MYSQL_CONSTRAINTS",
                            "D8_LT_DDL_MYSQL_CHILD",
                            "D8_LT_DDL_MYSQL_PARENT",
                            "D8_LT_DDL_MYSQL_AUTO_INCREMENT")),
            new ModeCase(
                    "gbase8s.oracle",
                    "oracle",
                    "Oracle",
                    List.of(
                            scenario("ORACLE_BASIC",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_ORACLE_BASIC (
                                              ID NUMBER(10) NOT NULL PRIMARY KEY,
                                              NAME VARCHAR2(40) NOT NULL,
                                              AMOUNT NUMBER(10,2) DEFAULT 0,
                                              CREATED DATE,
                                              NOTE CLOB
                                            )
                                            """),
                                    "DECIMAL(10)",
                                    "VARCHAR2(40) NOT NULL",
                                    "DECIMAL(10,2)",
                                    "DATE",
                                    "CLOB"),
                            scenario("ORACLE_CONSTRAINTS",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_ORACLE_CONSTRAINTS (
                                              ID NUMBER(10) NOT NULL,
                                              CODE VARCHAR2(20) NOT NULL,
                                              QTY NUMBER(6) DEFAULT 1,
                                              STATUS CHAR(1) DEFAULT 'A',
                                              CONSTRAINT PK_D8_LT_DDL_ORACLE_CONSTRAINTS PRIMARY KEY (ID),
                                              CONSTRAINT UQ_D8_LT_DDL_ORACLE_CONSTRAINTS_CODE UNIQUE (CODE),
                                              CONSTRAINT CK_D8_LT_DDL_ORACLE_CONSTRAINTS_QTY CHECK (QTY >= 0)
                                            )
                                            """,
                                            "CREATE INDEX IX_D8_LT_DDL_ORACLE_CONSTRAINTS_QTY "
                                                    + "ON D8_LT_DDL_ORACLE_CONSTRAINTS (QTY)",
                                            "COMMENT ON TABLE D8_LT_DDL_ORACLE_CONSTRAINTS "
                                                    + "IS 'constraint table comment'",
                                            "COMMENT ON COLUMN D8_LT_DDL_ORACLE_CONSTRAINTS.CODE "
                                                    + "IS 'business code'"),
                                    "PRIMARY KEY",
                                    "UNIQUE",
                                    "CHECK",
                                    "CREATE INDEX",
                                    "COMMENT ON TABLE",
                                    "COMMENT ON COLUMN",
                                    "'business code'"),
                            scenario("ORACLE_CHILD",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_ORACLE_PARENT (
                                              ID NUMBER(10) NOT NULL PRIMARY KEY,
                                              CODE VARCHAR2(20) NOT NULL
                                            )
                                            """,
                                            """
                                            CREATE TABLE D8_LT_DDL_ORACLE_CHILD (
                                              ID NUMBER(10) NOT NULL PRIMARY KEY,
                                              PARENT_ID NUMBER(10) NOT NULL,
                                              NOTE VARCHAR2(40),
                                              CONSTRAINT FK_D8_LT_DDL_ORACLE_CHILD_PARENT
                                                FOREIGN KEY (PARENT_ID)
                                                REFERENCES D8_LT_DDL_ORACLE_PARENT (ID)
                                                ON DELETE CASCADE
                                            )
                                            """),
                                    "FOREIGN KEY",
                                    "REFERENCES",
                                    "ON DELETE CASCADE"),
                            scenario("ORACLE_SPECIAL",
                                    List.of("""
                                            CREATE TABLE D8_LT_DDL_ORACLE_SPECIAL (
                                              ID NUMBER(10),
                                              TOKEN VARCHAR2(32) DEFAULT 'seed' NOT NULL,
                                              QTY NUMBER(6) DEFAULT 7,
                                              CREATED TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                                              PRIMARY KEY (ID)
                                            )
                                            """),
                                    "DECIMAL(10)",
                                    "VARCHAR2(32)",
                                    "DATETIME YEAR TO FRACTION(5)",
                                    "CURRENT YEAR TO FRACTION(5)")),
                    List.of(
                            "D8_LT_DDL_ORACLE_BASIC",
                            "D8_LT_DDL_ORACLE_CONSTRAINTS",
                            "D8_LT_DDL_ORACLE_CHILD",
                            "D8_LT_DDL_ORACLE_PARENT",
                            "D8_LT_DDL_ORACLE_SPECIAL")));

    private static int checks;
    private static int failures;

    private Gbase8sDdlExportLiveTest() {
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
        System.out.println("DDL export checks: " + checks + ", failures: " + failures);
        if (failures > 0) {
            System.exit(1);
        }
    }

    private static void runMode(ModeCase modeCase, String database) throws Exception {
        cleanup(modeCase);
        Connect saved = LiveTestConfig.savedConnection(modeCase.profileName());
        Connect session = new Connect(saved);
        session.setCatalog(database);
        session.setSessionCatalog(database);

        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(session)) {
            conn.setAutoCommit(true);
            forceMode(conn, modeCase);
            check(modeCase.profileName() + " current sqlmode",
                    modeCase.sqlMode().equals(currentSqlMode(conn)),
                    "expected=" + modeCase.sqlMode());

            for (Scenario scenario : modeCase.scenarios()) {
                try {
                    runScenario(conn, modeCase, scenario);
                } catch (Throwable t) {
                    fail(scenario.label() + " aborted", t);
                }
            }
        } finally {
            cleanup(modeCase);
        }
    }

    private static void runScenario(Connection conn, ModeCase modeCase, Scenario scenario)
            throws Exception {
        String table = scenario.primaryTable();
        String replayTable = table + "_COPY";
        Gbase8sDdlRepository repository = new Gbase8sDdlRepository();

        try {
            for (int i = 0; i < scenario.setupSql().size(); i++) {
                String sql = scenario.setupSql().get(i);
                try {
                    execute(conn, sql);
                } catch (SQLException e) {
                    throw new SQLException("setup statement " + (i + 1) + " failed: "
                            + oneLine(sql) + " [" + describe(e) + "]", e);
                }
            }

            String storedTable = storedTableName(conn, table);
            String exported = printTableDdl(conn, repository, storedTable, modeCase);
            check(scenario.label() + " exported", !isBlankDdl(exported), "empty DDL");
            if (isBlankDdl(exported)) {
                return;
            }

            String oneLine = oneLine(exported).toUpperCase(Locale.ROOT);
            check(scenario.label() + " export contains SQLMODE",
                    oneLine.contains("SET ENVIRONMENT SQLMODE '" + modeCase.exportMode().toUpperCase(Locale.ROOT) + "'"),
                    oneLine(exported));
            for (String fragment : scenario.expectedFragments()) {
                check(scenario.label() + " export contains " + fragment,
                        oneLine.contains(oneLine(fragment).toUpperCase(Locale.ROOT)),
                        exported);
            }
            if (!scenario.replayDdl()) {
                return;
            }

            String replayDdl = retargetObjectNames(
                    retargetTable(exported, storedTable, replayTable), replayTable);
            List<String> replayStatements = TableDdlConverter.executableStatements(replayDdl);
            check(scenario.label() + " export has executable statements",
                    !replayStatements.isEmpty(), replayDdl);
            for (int i = 0; i < replayStatements.size(); i++) {
                String statement = replayStatements.get(i);
                try {
                    execute(conn, statement);
                } catch (SQLException e) {
                    throw new SQLException("replay statement " + (i + 1) + " failed: "
                            + oneLine(statement) + " [" + describe(e) + "]", e);
                }
            }
            check(scenario.label() + " exported DDL replay creates table",
                    tableExists(conn, replayTable), replayDdl);

            String storedReplayTable = storedTableName(conn, replayTable);
            String originalSignature = schemaSignature(conn, storedTable);
            String replaySignature = schemaSignature(conn, storedReplayTable);
            check(scenario.label() + " original/replay JDBC schema match",
                    originalSignature.equals(replaySignature),
                    "original=" + originalSignature + "\nreplay=" + replaySignature);

            String replayExport = printTableDdl(
                    conn, repository, storedReplayTable, modeCase);
            check(scenario.label() + " replay re-export", !isBlankDdl(replayExport),
                    "empty re-export");
            if (!isBlankDdl(replayExport)) {
                String expectedCanonical = canonicalExport(exported, storedTable, modeCase);
                String actualCanonical = canonicalExport(
                        replayExport, storedReplayTable, modeCase);
                check(scenario.label() + " original/replay DDL match",
                        expectedCanonical.equals(actualCanonical),
                        "original=" + expectedCanonical + "\nreplay=" + actualCanonical);
            }
        } finally {
            dropQuietly(conn, replayTable);
            dropQuietly(conn, table);
            for (String setupTable : scenario.cleanupTables()) {
                if (!setupTable.equalsIgnoreCase(table)) {
                    dropQuietly(conn, setupTable);
                }
            }
        }
    }

    private static void forceMode(Connection conn, ModeCase modeCase) throws SQLException {
        String sql = switch (modeCase.sqlMode()) {
            case "oracle" -> Gbase8sSqlexeRepository.SQLMODE_ORACLE;
            case "mysql" -> Gbase8sSqlexeRepository.SQLMODE_MYSQL;
            default -> Gbase8sSqlexeRepository.SQLMODE_GBASE;
        };
        execute(conn, sql);
    }

    private static String printTableDdl(Connection conn,
                                        Gbase8sDdlRepository repository,
                                        String table,
                                        ModeCase modeCase) throws Exception {
        execute(conn, Gbase8sSqlexeRepository.SQLMODE_GBASE);
        try {
            return repository.printTable(conn, table);
        } finally {
            forceMode(conn, modeCase);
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

    private static String schemaSignature(Connection conn, String table) throws SQLException {
        DatabaseMetaData meta = conn.getMetaData();
        List<String> parts = new ArrayList<>();

        List<String> columns = new ArrayList<>();
        try (ResultSet rs = meta.getColumns(null, null, table, "%")) {
            while (rs.next()) {
                columns.add(String.join("|",
                        value(rs.getString("COLUMN_NAME")),
                        value(rs.getString("TYPE_NAME")),
                        String.valueOf(rs.getInt("COLUMN_SIZE")),
                        String.valueOf(rs.getInt("DECIMAL_DIGITS")),
                        String.valueOf(rs.getInt("NULLABLE")),
                        value(rs.getString("COLUMN_DEF"))));
            }
        }
        columns.sort(String.CASE_INSENSITIVE_ORDER);
        parts.add("COLUMNS=" + columns);

        List<String> primaryKeys = new ArrayList<>();
        try (ResultSet rs = meta.getPrimaryKeys(null, null, table)) {
            while (rs.next()) {
                primaryKeys.add(value(rs.getString("COLUMN_NAME")) + "|"
                        + rs.getShort("KEY_SEQ"));
            }
        }
        primaryKeys.sort(String.CASE_INSENSITIVE_ORDER);
        parts.add("PRIMARY_KEYS=" + primaryKeys);

        List<String> indexes = new ArrayList<>();
        try (ResultSet rs = meta.getIndexInfo(null, null, table, false, true)) {
            while (rs.next()) {
                if (rs.getShort("TYPE") == DatabaseMetaData.tableIndexStatistic) {
                    continue;
                }
                String column = rs.getString("COLUMN_NAME");
                if (column != null) {
                    indexes.add(value(column) + "|" + rs.getBoolean("NON_UNIQUE") + "|"
                            + rs.getShort("ORDINAL_POSITION"));
                }
            }
        }
        indexes.sort(String.CASE_INSENSITIVE_ORDER);
        parts.add("INDEXES=" + indexes);

        List<String> foreignKeys = new ArrayList<>();
        try (ResultSet rs = meta.getImportedKeys(null, null, table)) {
            while (rs.next()) {
                foreignKeys.add(value(rs.getString("FKCOLUMN_NAME")) + "|"
                        + value(rs.getString("PKTABLE_NAME")) + "|"
                        + value(rs.getString("PKCOLUMN_NAME")) + "|"
                        + rs.getShort("DELETE_RULE") + "|"
                        + rs.getShort("UPDATE_RULE"));
            }
        } catch (SQLException ignored) {
            // Some GBase drivers do not expose imported keys for every SQLMODE.
        }
        foreignKeys.sort(String.CASE_INSENSITIVE_ORDER);
        parts.add("FOREIGN_KEYS=" + foreignKeys);

        return String.join("\n", parts);
    }

    private static String canonicalExport(String ddl, String table, ModeCase modeCase) {
        String canonical = ddl.replace("\r\n", "\n").replace('\r', '\n');
        canonical = canonical.replaceAll(
                "(?im)^\\s*SET ENVIRONMENT SQLMODE\\s+'[^']+';\\s*\\n?", "");
        canonical = canonical.replaceAll(
                "(?i)(CREATE\\s+(?:UNIQUE\\s+|CLUSTER\\s+)?INDEX\\s+)(\"[^\"]+\"|`[^`]+`|\\S+)",
                "$1<INDEX>");
        canonical = canonical.replaceAll(
                "(?i)(CONSTRAINT\\s+)(\"[^\"]+\"|`[^`]+`|\\S+)",
                "$1<CONSTRAINT>");
        canonical = replaceIdentifier(canonical, table, "<TABLE>");
        canonical = oneLine(canonical).toUpperCase(Locale.ROOT);

        if ("mysql".equals(modeCase.sqlMode())) {
            canonical = canonical.replace("<INDEX>", "<IDX>");
            canonical = canonical.replace("<CONSTRAINT>", "<CON>");
        }
        canonical = canonical.replaceAll("\\b[UC]\\d+_\\d+\\b", "<GENERATED>");
        return canonical;
    }

    private static String retargetTable(String ddl, String oldTable, String newTable) {
        return replaceIdentifier(ddl, oldTable, newTable);
    }

    private static String retargetObjectNames(String ddl, String table) {
        String result = renameNamedObjects(ddl, Pattern.compile(
                        "(?i)(CREATE\\s+(?:UNIQUE\\s+|CLUSTER\\s+)?INDEX\\s+)"
                                + "(\"[^\"]+\"|`[^`]+`|\\S+)"),
                table + "_IX_");
        return renameNamedObjects(result, Pattern.compile(
                        "(?i)(CONSTRAINT\\s+)"
                                + "(?!(?:PRIMARY|UNIQUE|FOREIGN|CHECK)\\b)"
                                + "(\"[^\"]+\"|`[^`]+`|\\S+)"),
                table + "_CON_");
    }

    private static String renameNamedObjects(String sql, Pattern pattern, String prefix) {
        Matcher matcher = pattern.matcher(sql);
        StringBuilder result = new StringBuilder();
        int counter = 0;
        while (matcher.find()) {
            matcher.appendReplacement(result,
                    Matcher.quoteReplacement(matcher.group(1) + prefix + (++counter)));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static String replaceIdentifier(String sql, String oldName, String newName) {
        return Pattern.compile(
                        "(?i)(?<![A-Za-z0-9_$])" + Pattern.quote(oldName) + "(?![A-Za-z0-9_$])")
                .matcher(sql)
                .replaceAll(java.util.regex.Matcher.quoteReplacement(newName));
    }

    private static void cleanup(ModeCase modeCase) {
        for (String table : modeCase.cleanupTables()) {
            try (Connection conn = new ConnectionServiceImpl().createConnection(connectionCopy(
                    LiveTestConfig.savedConnection(modeCase.profileName()), database()))) {
                conn.setAutoCommit(true);
                forceMode(conn, modeCase);
                dropQuietly(conn, table + "_COPY");
                dropQuietly(conn, table);
            } catch (Exception ignored) {
            }
        }
    }

    private static String database() {
        return LiveTestConfig.required("gbase8s.database");
    }

    private static Connect connectionCopy(Connect saved, String database) {
        Connect connect = new Connect(saved);
        connect.setCatalog(database);
        connect.setSessionCatalog(database);
        return connect;
    }

    private static boolean tableExists(Connection conn, String table) throws SQLException {
        try (ResultSet rs = conn.getMetaData().getTables(null, null, table, null)) {
            return rs.next();
        }
    }

    private static String storedTableName(Connection conn, String table) throws SQLException {
        try (ResultSet rs = conn.getMetaData().getTables(null, null, table, null)) {
            if (rs.next()) {
                return rs.getString("TABLE_NAME");
            }
        }
        throw new SQLException("Table metadata not found: " + table);
    }

    private static void execute(Connection conn, String sql) throws SQLException {
        try (Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
        if (!conn.getAutoCommit()) {
            conn.commit();
        }
    }

    private static void dropQuietly(Connection conn, String table) {
        try {
            execute(conn, "DROP TABLE " + table);
        } catch (SQLException ignored) {
        }
    }

    private static boolean isBlankDdl(String ddl) {
        return ddl == null || ddl.isBlank() || ddl.trim().equals("--");
    }

    private static String oneLine(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").trim();
    }

    private static String value(String value) {
        return value == null ? "<null>" : value.trim();
    }

    private static String describe(SQLException error) {
        return "state=" + error.getSQLState() + ", code=" + error.getErrorCode();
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
        System.out.println("[FAIL] " + label + " :: "
                + error.getClass().getSimpleName() + ": " + error.getMessage());
    }

    private static Scenario scenario(String suffix,
                                     List<String> setupSql,
                                     String... expectedFragments) {
        return scenario(suffix, setupSql, true, expectedFragments);
    }

    private static Scenario scenarioWithoutReplay(String suffix,
                                                  List<String> setupSql,
                                                  String... expectedFragments) {
        return scenario(suffix, setupSql, false, expectedFragments);
    }

    private static Scenario scenario(String suffix,
                                     List<String> setupSql,
                                     boolean replayDdl,
                                     String... expectedFragments) {
        String table = TABLE_PREFIX + suffix;
        List<String> fragments = new ArrayList<>();
        fragments.add("CREATE TABLE");
        fragments.addAll(List.of(expectedFragments));
        return new Scenario(table, table + " | " + suffix, setupSql,
                fragments, List.of(table, table + "_COPY"), replayDdl);
    }

    private record ModeCase(
            String profileName,
            String sqlMode,
            String exportMode,
            List<Scenario> scenarios,
            List<String> cleanupTables) {
    }

    private record Scenario(
            String primaryTable,
            String label,
            List<String> setupSql,
            List<String> expectedFragments,
            List<String> cleanupTables,
            boolean replayDdl) {
    }
}
