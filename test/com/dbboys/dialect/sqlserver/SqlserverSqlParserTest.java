package com.dbboys.dialect.sqlserver;

import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * SQL Server (T-SQL) parsing: GO batch separators, CREATE PROC/FUNCTION/TRIGGER
 * bodies ending with a bare END, anonymous blocks, and BEGIN TRAN exclusion.
 */
public class SqlserverSqlParserTest {

    private SqlserverSqlParser parser;

    public void setUp() {
        parser = new SqlserverSqlParser();
    }

    // ------------------------------------------------------------------
    // Routine bodies (BEGIN ... END)
    // ------------------------------------------------------------------

    @Test
    public void procedureBodyIsOneStatement() {
        String sqlText = "CREATE PROCEDURE p AS\n"
                + "BEGIN\n"
                + "  SELECT 1;\n"
                + "  SELECT 2;\n"
                + "END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at END;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void createOrAlterProcedureIsOneStatement() {
        String sqlText = "CREATE OR ALTER PROC p @a int AS\n"
                + "BEGIN\n"
                + "  INSERT INTO t VALUES (@a);\n"
                + "END";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "CREATE OR ALTER PROC is one statement");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "single statement");
    }

    @Test
    public void functionBodyIsOneStatement() {
        String sqlText = "CREATE FUNCTION f(@a int) RETURNS int AS\n"
                + "BEGIN\n"
                + "  RETURN @a + 1;\n"
                + "END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at END;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one function");
    }

    @Test
    public void triggerBodyIsOneStatement() {
        String sqlText = "CREATE TRIGGER trg ON t AFTER INSERT AS\n"
                + "BEGIN\n"
                + "  UPDATE s SET x = 1;\n"
                + "  INSERT INTO audit VALUES (1);\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one trigger");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void nestedBeginEndBlocksStayInsideProcedure() {
        String sqlText = "CREATE PROC p AS\n"
                + "BEGIN\n"
                + "  IF EXISTS (SELECT 1 FROM t)\n"
                + "  BEGIN\n"
                + "    DELETE FROM t;\n"
                + "  END\n"
                + "  ELSE\n"
                + "  BEGIN\n"
                + "    INSERT INTO t VALUES (1);\n"
                + "  END\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "nested BEGIN/END blocks are not split");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void anonymousBlockIsCallBlock() {
        String sqlText = "BEGIN\n"
                + "  SELECT 1;\n"
                + "END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("CALL_BLOCK", sql.getSqlType(), "anonymous block type");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one anonymous block");
    }

    @Test
    public void beginTranIsNotAnonymousBlock() {
        String sqlText = "BEGIN TRAN;\nUPDATE t SET x = 1;\nCOMMIT;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertNotEquals("CALL_BLOCK", sql.getSqlType(), "BEGIN TRAN is not a block");
        Assert.assertEquals(3, parser.countExecutableStatements(sqlText),
                "transaction statements counted separately");
    }

    // ------------------------------------------------------------------
    // GO batch separator
    // ------------------------------------------------------------------

    @Test
    public void goSeparatesBatches() {
        String sqlText = "SELECT 1;\nGO\nSELECT 2;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "GO splits two batches");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "not a single statement");
    }

    @Test
    public void goTerminatesRoutineWithoutSemicolon() {
        String sqlText = "CREATE PROC p AS\nBEGIN\n  SELECT 1;\nEND\nGO\nSELECT 2;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "bare END plus GO completes the procedure");
    }

    @Test
    public void goWithRepeatCountIsSeparator() {
        String sqlText = "INSERT INTO t VALUES (1);\nGO 5\nSELECT 1;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "GO <count> is still a separator");
    }

    @Test
    public void goIsCaseInsensitiveAndAllowsWhitespace() {
        String sqlText = "SELECT 1;\n  go  \nSELECT 2;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "indented lowercase go is a separator");

        String upper = "SELECT 1;\nGo\nSELECT 2;";
        Assert.assertEquals(2, parser.countExecutableStatements(upper), "mixed case Go");
    }

    @Test
    public void leadingGoIsSkipped() {
        String sqlText = "GO\nSELECT 1;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "leading GO produces no statement");
    }

    @Test
    public void goInsideStringIsNotSeparator() {
        String sqlText = "SELECT 'x\nGO\ny';";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "GO inside a string literal is not a separator");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "single statement");
    }

    @Test
    public void goInsideCommentIsNotSeparator() {
        String sqlText = "CREATE PROC p AS\n"
                + "BEGIN\n"
                + "  /*\n"
                + "GO\n"
                + "  */\n"
                + "  SELECT 1;\n"
                + "END\n"
                + "GO";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "GO inside a block comment must not split the procedure");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void routinePlusGoPlusRoutineCountsTwo() {
        String sqlText = "CREATE PROC a AS BEGIN SELECT 1; END\nGO\n"
                + "CREATE PROC b AS BEGIN SELECT 2; END\nGO";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "two procedures separated by GO");
    }

    @Test
    public void plainStatementsWithoutGoSplitOnSemicolons() {
        String sqlText = "SELECT 1;\nSELECT 2;\nSELECT 3;";
        Assert.assertEquals(3, parser.countExecutableStatements(sqlText),
                "semicolon splitting still works");
    }
}
