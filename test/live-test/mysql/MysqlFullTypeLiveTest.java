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

/**
 * MySQL-specific live test for the full type/default/constraint/generated-column
 * table fixture.
 */
public final class MysqlFullTypeLiveTest {

    private static final String PARENT = "test_parent";
    private static final String TABLE = "test_all_type";
    private static final String TABLE_COPY = "test_all_type_copy";

    private static final String PARENT_DDL = """
            CREATE TABLE test_parent (
              id INT PRIMARY KEY AUTO_INCREMENT,
              p_name VARCHAR(32) NOT NULL
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT '外键父表'
            """;

    private static final String TABLE_DDL = """
            CREATE TABLE test_all_type (
              id BIGINT AUTO_INCREMENT COMMENT '主键自增',
              t_tinyint TINYINT NOT NULL DEFAULT 0 COMMENT 'tinyint -128~127',
              t_utinyint TINYINT UNSIGNED DEFAULT 255 COMMENT '无符号tinyint',
              t_smallint SMALLINT DEFAULT 32767,
              t_usmallint SMALLINT UNSIGNED DEFAULT 65535,
              t_mediumint MEDIUMINT DEFAULT 8388607,
              t_int INT DEFAULT 1000,
              t_uint INT UNSIGNED DEFAULT 4294967295,
              t_bigint BIGINT DEFAULT 9223372036854775807,
              t_ubigint BIGINT UNSIGNED DEFAULT 18446744073709551615,
              t_float FLOAT DEFAULT 3.14,
              t_double DOUBLE DEFAULT 2.71828,
              t_decimal DECIMAL(18,4) DEFAULT 99999.9999 COMMENT '定点小数',
              t_boolean BOOLEAN DEFAULT TRUE COMMENT '布尔，底层是tinyint(1)',
              t_char CHAR(10) DEFAULT 'abc' COMMENT '定长字符',
              t_varchar VARCHAR(64) NOT NULL DEFAULT '' COMMENT '变长字符，空串默认值',
              t_binary BINARY(8) DEFAULT 'bin1',
              t_varbinary VARBINARY(32),
              t_text TEXT COMMENT '大文本',
              t_tinytext TINYTEXT,
              t_mediumtext MEDIUMTEXT,
              t_longtext LONGTEXT,
              t_blob BLOB,
              t_tinyblob TINYBLOB,
              t_mediumblob MEDIUMBLOB,
              t_longblob LONGBLOB,
              t_date DATE DEFAULT (CURDATE()),
              t_time TIME DEFAULT (CURTIME()),
              t_datetime DATETIME DEFAULT (CURRENT_TIMESTAMP),
              t_datetime_ntz DATETIME(3) DEFAULT NOW(3),
              t_timestamp TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
              t_year YEAR DEFAULT 2026,
              t_json JSON DEFAULT ('{"name":"test"}'),
              unique_code VARCHAR(32) UNIQUE NOT NULL,
              parent_id INT NULL,
              CHECK (t_decimal >= 0),
              CHECK (t_tinyint BETWEEN -128 AND 127),
              CHECK (unique_code <> ''),
              FOREIGN KEY (parent_id) REFERENCES test_parent(id)
                ON DELETE SET NULL
                ON UPDATE CASCADE,
              t_sum INT GENERATED ALWAYS AS (t_int + t_smallint) STORED,
              t_upper_name VARCHAR(64) GENERATED ALWAYS AS (UPPER(t_varchar)) VIRTUAL,
              create_at DATETIME DEFAULT (CURRENT_TIMESTAMP) COMMENT '创建时间'
            ) ENGINE=InnoDB
              DEFAULT CHARSET=utf8mb4
              COLLATE=utf8mb4_unicode_ci
              COMMENT 'MySQL 全类型+默认值+约束测试表'
            """;

    private MysqlFullTypeLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        String profile = System.getProperty("dbboys.mysql.live.profile", "mysql");
        Connect saved = LiveTestConfig.savedConnection(profile);
        Connect session = new Connect(saved);

        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(session)) {
            conn.setAutoCommit(true);
            cleanup(conn);
            try {
                executeNamed(conn, "parent setup", PARENT_DDL);
                executeNamed(conn, "full table setup", TABLE_DDL);
                execute(conn, "INSERT INTO test_parent(p_name) VALUES ('p1'), ('p2')");

                String exported = new MysqlDdlRepository().printTable(conn, TABLE);
                System.out.println("[INFO] exported DDL:");
                System.out.println(exported);

                executeScript(conn, "full table replay",
                        retarget(exported, TABLE, TABLE_COPY));
                check("replay table exists", tableExists(conn, TABLE_COPY));
                verifyFullTable(conn);
            } finally {
                cleanup(conn);
            }
        }
    }

    private static void verifyFullTable(Connection conn) throws SQLException {
        execute(conn, "INSERT INTO " + TABLE_COPY
                + " (unique_code, parent_id) "
                + "SELECT 'u1', id FROM test_parent ORDER BY id LIMIT 1");
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT t_int, t_smallint, t_sum, t_upper_name, t_decimal, "
                             + "t_boolean, t_json, t_date, t_time, t_datetime, "
                             + "t_datetime_ntz, t_timestamp, t_year, create_at "
                             + "FROM " + TABLE_COPY + " WHERE unique_code='u1'")) {
            if (!rs.next()) {
                throw new SQLException("default/generated row not found");
            }
            checkValue("default int", 1000, rs.getInt("t_int"));
            checkValue("default smallint", 32767, rs.getInt("t_smallint"));
            checkValue("stored generated column", 33767, rs.getInt("t_sum"));
            checkValue("virtual generated column", "", rs.getString("t_upper_name"));
            BigDecimal decimal = rs.getBigDecimal("t_decimal");
            checkValue("decimal default", "99999.9999",
                    decimal == null ? null : decimal.stripTrailingZeros().toPlainString());
            checkValue("boolean default", true, rs.getBoolean("t_boolean"));
            checkValue("json default", true,
                    rs.getString("t_json").contains("\"name\":\"test\""));
            for (String column : List.of(
                    "t_date", "t_time", "t_datetime", "t_datetime_ntz",
                    "t_timestamp", "t_year", "create_at")) {
                checkValue(column + " default", true, rs.getObject(column) != null);
            }
        }
        expectFailure(conn, "check rejection",
                "INSERT INTO " + TABLE_COPY
                        + " (unique_code, t_decimal) VALUES ('bad-check', -1)");
        expectFailure(conn, "foreign key rejection",
                "INSERT INTO " + TABLE_COPY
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
        for (int i = 0; i < statements.size(); i++) {
            try {
                execute(conn, statements.get(i));
            } catch (SQLException e) {
                throw new SQLException(label + " statement " + (i + 1) + " failed: "
                        + abbreviate(statements.get(i)) + " [state=" + e.getSQLState()
                        + ", code=" + e.getErrorCode() + ", message=" + e.getMessage() + "]", e);
            }
        }
    }

    private static void executeNamed(Connection conn, String label, String sql) throws SQLException {
        try {
            execute(conn, sql);
        } catch (SQLException e) {
            throw new SQLException(label + " failed: " + abbreviate(sql)
                    + " [state=" + e.getSQLState() + ", code=" + e.getErrorCode()
                    + ", message=" + e.getMessage() + "]", e);
        }
    }

    private static boolean tableExists(Connection conn, String table) throws SQLException {
        try (ResultSet rs = conn.getMetaData().getTables(null, null, table, null)) {
            return rs.next();
        }
    }

    private static void cleanup(Connection conn) {
        dropQuietly(conn, TABLE_COPY);
        dropQuietly(conn, TABLE);
        dropQuietly(conn, PARENT);
    }

    private static void dropQuietly(Connection conn, String table) {
        try {
            execute(conn, "DROP TABLE IF EXISTS " + table);
        } catch (SQLException ignored) {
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
        return text.length() <= 500 ? text : text.substring(0, 500) + "...";
    }
}
