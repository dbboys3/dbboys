package com.dbboys.dialect.db2;

import com.dbboys.core.SqlErrorPosition;
import com.dbboys.dialect.common.ErrorPositionSupport;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * Tests for {@link ErrorPositionSupport#locateDb2}: DB2 JCC messages carry the
 * offending token unquoted in SQLERRMC (semicolon-separated), so the generic
 * quoted-token/line-number heuristics cannot locate the error line.
 */
public class Db2ErrorPositionTest {

    @Test
    public void syntaxErrorTokenFromSqlErrmcLocatesTheErrorLine() {
        String sql = "select *\nfrm t";
        String message = "[-104]DB2 SQL Error: SQLCODE=-104, SQLSTATE=42601, "
                + "SQLERRMC=FRM;select * frm t;FROM, DRIVER=4.31.5";
        SqlErrorPosition position = ErrorPositionSupport.locateDb2(sql, message);
        Assert.assertNotNull(position, "SQLERRMC token locates a position");
        Assert.assertEquals(9, position.offset(), "token FRM maps to line 2 of the statement");
    }

    @Test
    public void endOfStatementTokenPointsAtTheLastLine() {
        String sql = "select *\nfrom t\nwhere";
        String message = "[-104]DB2 SQL Error: SQLCODE=-104, SQLSTATE=42601, "
                + "SQLERRMC=END-OF-STATEMENT;select * from t where;JOIN, DRIVER=4.31.5";
        SqlErrorPosition position = ErrorPositionSupport.locateDb2(sql, message);
        Assert.assertNotNull(position, "END-OF-STATEMENT locates a position");
        Assert.assertEquals(16, position.offset(), "END-OF-STATEMENT maps to the last line");
    }

    @Test
    public void qualifiedObjectNameFromSqlErrmcLocatesTheObject() {
        String sql = "select * from missing_tab";
        String message = "[-204]DB2 SQL Error: SQLCODE=-204, SQLSTATE=42704, "
                + "SQLERRMC=ADMIN.MISSING_TAB, DRIVER=4.31.5";
        SqlErrorPosition position = ErrorPositionSupport.locateDb2(sql, message);
        Assert.assertNotNull(position, "SQLERRMC object locates a position");
        Assert.assertEquals(14, position.offset(), "qualified name maps to its last part");
    }

    @Test
    public void numericSqlErrmcDoesNotMatchAnArbitraryDigit() {
        String sql = "insert into emp values (1, 'x')";
        String message = "[-803]DB2 SQL Error: SQLCODE=-803, SQLSTATE=23505, "
                + "SQLERRMC=1;ADMIN.EMP_PK, DRIVER=4.31.5";
        SqlErrorPosition position = ErrorPositionSupport.locateDb2(sql, message);
        Assert.assertNull(position, "numeric SQLERRMC token is not mapped into the SQL");
    }

    @Test
    public void quotedTokenFallbackStillWorksWithoutSqlErrmc() {
        String sql = "sel from t";
        String message = "[-104]An unexpected token \"FROM\" was found following \"SEL\".";
        SqlErrorPosition position = ErrorPositionSupport.locateDb2(sql, message);
        Assert.assertNotNull(position, "quoted token fallback locates a position");
        Assert.assertEquals(4, position.offset(), "quoted token maps back to the statement");
    }

    @Test
    public void messageWithoutLocatableTokenReturnsNull() {
        String sql = "select * from admin.emp";
        String message = "[-551]DB2 SQL Error: SQLCODE=-551, SQLSTATE=42501, "
                + "SQLERRMC=USER2;SELECT;ADMIN.ORDERS, DRIVER=4.31.5";
        SqlErrorPosition position = ErrorPositionSupport.locateDb2(sql, message);
        Assert.assertNull(position, "unresolvable SQLERRMC token yields no position");
    }
}
