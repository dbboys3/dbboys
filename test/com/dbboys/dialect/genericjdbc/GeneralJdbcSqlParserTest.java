package com.dbboys.dialect.genericjdbc;

import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * Generic JDBC parsing: standard CREATE PROCEDURE/FUNCTION blocks.
 */
public class GeneralJdbcSqlParserTest {

    private GeneralJdbcSqlParser parser;

    public void setUp() {
        parser = new GeneralJdbcSqlParser();
    }

    @Test
    public void createProcedureAsBeginEndIsOneStatement() {
        String sqlText = "CREATE PROCEDURE p AS BEGIN NULL; END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at END;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
    }

    @Test
    public void createFunctionReturnsAsBeginEndIsOneStatement() {
        String sqlText = "CREATE FUNCTION f() RETURNS INT AS BEGIN RETURN 1; END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at END;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one function");
    }

    @Test
    public void plainStatementsStillParse() {
        Assert.assertEquals(2, parser.countExecutableStatements("SELECT 1; SELECT 2;"),
                "two selects");
        Assert.assertEquals("SELECT", parser.modifySql(new Sql(), "SELECT 1").getSqlType(),
                "SELECT type");
    }
}
