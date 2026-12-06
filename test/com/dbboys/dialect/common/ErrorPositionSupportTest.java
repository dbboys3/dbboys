package com.dbboys.dialect.common;

import com.dbboys.core.SqlErrorPosition;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Tests for {@link ErrorPositionSupport}: driver-introspection probes (Oracle
 * error position, PostgreSQL ServerErrorMessage position, SQL Server error
 * line, Informix SQLCA byte offset) and message-text heuristics. Driver
 * exception types are faked with public classes exposing the same method
 * signatures, since the real drivers load from extlib at runtime.
 */
public class ErrorPositionSupportTest {

    // ------------------------------------------------------------------
    // Fake driver exception types (public: reflection uses getMethod)
    // ------------------------------------------------------------------

    /** Mimics oracle.jdbc.OracleSQLException: 0-based position + original SQL. */
    public static class OracleLikeException extends SQLException {
        private final int errorPosition;
        private final String originalSql;

        public OracleLikeException(String message, int errorPosition, String originalSql) {
            super(message);
            this.errorPosition = errorPosition;
            this.originalSql = originalSql;
        }

        public int getErrorPosition() {
            return errorPosition;
        }

        public String getOriginalSql() {
            return originalSql;
        }
    }

    /** Mimics PSQLException's ServerErrorMessage holder: 1-based char position. */
    public static class PgLikeException extends SQLException {
        private final ServerError error;

        public PgLikeException(String message, int position) {
            super(message);
            this.error = new ServerError(position);
        }

        public ServerError getServerErrorMessage() {
            return error;
        }
    }

    public static class ServerError {
        private final int position;

        public ServerError(int position) {
            this.position = position;
        }

        public int getPosition() {
            return position;
        }
    }

    /** Mimics SQLServerException: error line via getSQLServerError(). */
    public static class SqlServerLikeException extends SQLException {
        private final SqlServerError error;

        public SqlServerLikeException(String message, int lineNumber) {
            super(message);
            this.error = new SqlServerError(lineNumber);
        }

        public SqlServerError getSQLServerError() {
            return error;
        }
    }

    public static class SqlServerError {
        private final int lineNumber;

        public SqlServerError(int lineNumber) {
            this.lineNumber = lineNumber;
        }

        public int getLineNumber() {
            return lineNumber;
        }
    }

    /** Mimics IfmxConnection: SQLCA sqlerrd[4] byte offset of the error. */
    public interface OffsetCapableConnection extends Connection {
        int getSQLStatementOffset();
    }

    private static Connection offsetConnection(int byteOffset) {
        return (OffsetCapableConnection) Proxy.newProxyInstance(
                ErrorPositionSupportTest.class.getClassLoader(),
                new Class<?>[]{OffsetCapableConnection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSQLStatementOffset" -> byteOffset;
                    case "toString" -> "OffsetConnectionStub";
                    default -> null;
                });
    }

    // ------------------------------------------------------------------
    // Oracle
    // ------------------------------------------------------------------

    @Test
    public void oracleDriverPositionUsedWithOriginalSql() {
        String sent = "select * from t";
        OracleLikeException error = new OracleLikeException("ORA-00923", 7, sent);
        SqlErrorPosition position = ErrorPositionSupport.locateOracle(error, sent, error.getMessage());
        Assert.assertNotNull(position, "driver position located");
        Assert.assertEquals(7, position.offset(), "0-based driver position");
        Assert.assertEquals(sent, position.referenceSql(), "offset is relative to driver SQL");
    }

    @Test
    public void oracleQuotedTokenBeatsDriverPosition() {
        String sent = "select idd from t";
        OracleLikeException error = new OracleLikeException(
                "ORA-00904: \"IDD\": invalid identifier", 3, sent);
        SqlErrorPosition position = ErrorPositionSupport.locateOracle(error, sent, error.getMessage());
        Assert.assertEquals(sent.indexOf("idd"), position.offset(),
                "quoted token is more precise (case-insensitive match)");
    }

    @Test
    public void oracleZeroPositionFallsBackToMessage() {
        String sent = "select * from missing_tab";
        OracleLikeException error = new OracleLikeException(
                "ORA-00942: table or view does not exist", 0, sent);
        SqlErrorPosition position = ErrorPositionSupport.locateOracle(error, sent,
                "ORA-00942: table or view does not exist \"missing_tab\"");
        Assert.assertNotNull(position, "message fallback");
        Assert.assertEquals(sent.indexOf("missing_tab"), position.offset(), "token offset");
    }

    // ------------------------------------------------------------------
    // PostgreSQL
    // ------------------------------------------------------------------

    @Test
    public void postgresqlPositionIsOneBased() {
        String sent = "select * from t";
        PgLikeException error = new PgLikeException("syntax error", 8);
        SqlErrorPosition position = ErrorPositionSupport.locatePostgresql(error, sent,
                error.getMessage());
        Assert.assertNotNull(position, "driver position located");
        Assert.assertEquals(7, position.offset(), "1-based driver position becomes 0-based");
    }

    @Test
    public void postgresqlWithoutServerMessageFallsBack() {
        String sent = "select * from mytable";
        SqlErrorPosition position = ErrorPositionSupport.locatePostgresql(
                new SQLException("plain"), sent, "ERROR: relation \"mytable\" does not exist");
        Assert.assertEquals(sent.indexOf("mytable"), position.offset(), "message token fallback");
    }

    // ------------------------------------------------------------------
    // SQL Server
    // ------------------------------------------------------------------

    @Test
    public void sqlServerQuotedTokenWins() {
        String sent = "select col1 from t";
        SqlServerLikeException error = new SqlServerLikeException(
                "Invalid column name 'col1'.", 1);
        SqlErrorPosition position = ErrorPositionSupport.locateSqlServer(error, sent,
                error.getMessage());
        Assert.assertEquals(sent.indexOf("col1"), position.offset(), "quoted token wins");
    }

    @Test
    public void sqlServerErrorLineFromDriver() {
        String sent = "select 1\nselect * from\nt";
        SqlServerLikeException error = new SqlServerLikeException("Incorrect syntax near 't'.", 3);
        SqlErrorPosition position = ErrorPositionSupport.locateSqlServer(error, sent,
                "no token here");
        Assert.assertNotNull(position, "driver line located");
        Assert.assertEquals(sent.indexOf("t", sent.indexOf("from") + 1), position.offset(),
                "line 3 start offset");
    }

    @Test
    public void sqlServerLineFromMessage() {
        String sent = "select 1\nselect 2\nselect * from";
        SqlErrorPosition position = ErrorPositionSupport.locateSqlServer(null, sent,
                "Incorrect syntax at line 2");
        Assert.assertNotNull(position, "message line located");
        Assert.assertEquals(sent.indexOf("select 2"), position.offset(), "line 2 start offset");
    }

    @Test
    public void sqlServerReturnsNullWhenNothingMatches() {
        SqlErrorPosition position = ErrorPositionSupport.locateSqlServer(null, "select 1",
                "opaque failure");
        Assert.assertNull(position, "no position for opaque error");
    }

    // ------------------------------------------------------------------
    // SQLite
    // ------------------------------------------------------------------

    @Test
    public void sqliteNearTokenLocatesError() {
        String sent = "select * frm t";
        SqlErrorPosition position = ErrorPositionSupport.locateSqlite(sent,
                "near \"frm\": syntax error");
        Assert.assertNotNull(position, "near token located");
        Assert.assertEquals(sent.indexOf("frm"), position.offset(), "token offset");
    }

    @Test
    public void sqliteNoSuchTableLocatesObject() {
        String sent = "select * from missing_tab";
        SqlErrorPosition position = ErrorPositionSupport.locateSqlite(sent,
                "no such table: missing_tab");
        Assert.assertEquals(sent.indexOf("missing_tab"), position.offset(), "object offset");
    }

    @Test
    public void sqliteQualifiedObjectMatchesUnqualifiedName() {
        String sent = "select * from missing_tab";
        SqlErrorPosition position = ErrorPositionSupport.locateSqlite(sent,
                "no such table: main.missing_tab");
        Assert.assertEquals(sent.indexOf("missing_tab"), position.offset(),
                "qualified name falls back to the last segment");
    }

    @Test
    public void sqliteIncompleteInputPointsAtLastLine() {
        String sent = "select *\nfrom t\nwhere";
        SqlErrorPosition position = ErrorPositionSupport.locateSqlite(sent, "incomplete input");
        Assert.assertNotNull(position, "incomplete input located");
        Assert.assertEquals(sent.indexOf("where"), position.offset(), "last non-blank line start");
    }

    // ------------------------------------------------------------------
    // Informix / GBase (SQLCA byte offset)
    // ------------------------------------------------------------------

    @Test
    public void informixByteOffsetUsedDirectly() {
        String sent = "select * from t";
        SqlErrorPosition position = ErrorPositionSupport.locateInformixFamily(
                offsetConnection(9), new SQLException("-201"), sent, "-201 syntax error");
        Assert.assertNotNull(position, "driver offset located");
        Assert.assertEquals(9, position.offset(), "byte offset equals char offset for ascii");
    }

    @Test
    public void informixByteOffsetConvertsUtf8() {
        // “表”占 3 字节：字符索引 7 处开始的中文表名，其后的字符偏移应按字节换算
        String sent = "select * from 表x";
        int charIndex = sent.indexOf("x");              // x 的字符索引
        int byteOffset = sent.substring(0, charIndex).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        SqlErrorPosition position = ErrorPositionSupport.locateInformixFamily(
                offsetConnection(byteOffset), new SQLException("-201"), sent, "-201");
        Assert.assertEquals(charIndex, position.offset(), "byte offset converted to char index");
    }

    @Test
    public void informixOutOfRangeOffsetFallsBackToMessage() {
        String sent = "select * from missing_tab";
        SqlErrorPosition position = ErrorPositionSupport.locateInformixFamily(
                offsetConnection(-1), new SQLException("-206"), sent,
                "-206: The specified table (missing_tab) is not in the database");
        // 无引号 token 时按行号/空处理；此处没有可定位信息
        Assert.assertNull(position, "no quoted token and no line number");
    }

    @Test
    public void informixNullErrorUsesMessageOnly() {
        String sent = "select * from missing_tab";
        SqlErrorPosition position = ErrorPositionSupport.locateInformixFamily(
                offsetConnection(5), null, sent, "table \"missing_tab\" not found");
        Assert.assertEquals(sent.indexOf("missing_tab"), position.offset(),
                "null exception skips the driver probe");
    }

    // ------------------------------------------------------------------
    // Generic message heuristics
    // ------------------------------------------------------------------

    @Test
    public void locateByMessageFindsQuotedToken() {
        String sent = "update accountss set x = 1";
        SqlErrorPosition position = ErrorPositionSupport.locateByMessage(sent,
                "relation \"accountss\" does not exist");
        Assert.assertEquals(sent.indexOf("accountss"), position.offset(), "quoted token offset");
    }

    @Test
    public void locateByMessageFindsLineNumber() {
        String sent = "select 1\nselect 2";
        SqlErrorPosition position = ErrorPositionSupport.locateByMessage(sent, "error at line 2");
        Assert.assertEquals(sent.indexOf("select 2"), position.offset(), "line 2 offset");
    }

    @Test
    public void locateByMessageReturnsNullForEmptyInput() {
        Assert.assertNull(ErrorPositionSupport.locateByMessage("", "anything"), "empty sql");
        Assert.assertNull(ErrorPositionSupport.locateByMessage("select 1", null), "null message");
        Assert.assertNull(ErrorPositionSupport.locateByMessage("select 1", "no info"), "no match");
    }
}
