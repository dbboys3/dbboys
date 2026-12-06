package com.dbboys.dialect.db2;

import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * Db2 SQL PL parsing: CREATE PROCEDURE/FUNCTION/TRIGGER bodies are plain
 * BEGIN...END blocks terminated by a bare {@code END;}; anonymous compound
 * statements use BEGIN ATOMIC.
 */
public class Db2SqlParserTest {

    private Db2SqlParser parser;

    public void setUp() {
        parser = new Db2SqlParser();
    }

    @Test
    public void procedureBodyIsOneStatement() {
        String sqlText = "CREATE PROCEDURE p(IN a INT)\n"
                + "BEGIN\n"
                + "  INSERT INTO t VALUES (a);\n"
                + "  INSERT INTO t2 VALUES (a);\n"
                + "END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at END;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void createOrReplaceProcedureIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PROCEDURE p()\n"
                + "BEGIN\n"
                + "  UPDATE t SET x = 1;\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "CREATE OR REPLACE PROCEDURE is one statement");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "single statement");
    }

    @Test
    public void functionWithDeclareAndReturnIsOneStatement() {
        String sqlText = "CREATE FUNCTION f(a INT) RETURNS INT\n"
                + "BEGIN\n"
                + "  DECLARE result INT;\n"
                + "  SET result = a + 1;\n"
                + "  RETURN result;\n"
                + "END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at END;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one function");
    }

    @Test
    public void triggerBodyIsOneStatement() {
        String sqlText = "CREATE TRIGGER trg AFTER INSERT ON t\n"
                + "REFERENCING NEW AS n\n"
                + "FOR EACH ROW\n"
                + "BEGIN ATOMIC\n"
                + "  INSERT INTO audit VALUES (n.id);\n"
                + "  UPDATE s SET cnt = cnt + 1;\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one trigger with BEGIN ATOMIC body");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void nestedBlocksStayInsideProcedure() {
        String sqlText = "CREATE PROCEDURE p()\n"
                + "BEGIN\n"
                + "  IF EXISTS (SELECT 1 FROM t) THEN\n"
                + "    DELETE FROM t;\n"
                + "  END IF;\n"
                + "  WHILE 1 = 1 DO\n"
                + "    LEAVE;\n"
                + "  END WHILE;\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "inner END IF / END WHILE are not the routine terminator");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void anonymousBeginAtomicIsCallBlock() {
        String sqlText = "BEGIN ATOMIC\n"
                + "  DECLARE x INT;\n"
                + "  SET x = 1;\n"
                + "END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("CALL_BLOCK", sql.getSqlType(), "anonymous compound type");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one anonymous block");
    }

    @Test
    public void plainBeginIsNotAnonymousBlock() {
        // 没有 ATOMIC 的裸 BEGIN 不是 Db2 匿名复合语句
        String sqlText = "BEGIN\nSELECT 1;\nEND;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertNotEquals("CALL_BLOCK", sql.getSqlType(), "plain BEGIN is not a block");
    }

    @Test
    public void expressionFunctionWithoutBeginIsPlainStatement() {
        // 无 BEGIN 的单表达式函数体不按多行例程处理
        String sqlText = "CREATE FUNCTION f(a INT) RETURNS INT RETURN a + 1;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "single-expression function");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "single statement");
    }

    @Test
    public void procedureFollowedBySelectCountsTwo() {
        String sqlText = "CREATE PROCEDURE p() BEGIN INSERT INTO t VALUES (1); END;\n"
                + "CALL p();";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "procedure plus call");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "not a single statement");
    }

    @Test
    public void twoProceduresCountTwo() {
        String sqlText = "CREATE PROCEDURE a() BEGIN SELECT 1 FROM sysibm.sysdummy1; END;\n"
                + "CREATE PROCEDURE b() BEGIN SELECT 2 FROM sysibm.sysdummy1; END;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText), "two procedures");
    }

    @Test
    public void lowercaseRoutineIsOneStatement() {
        String sqlText = "create procedure p()\n"
                + "begin\n"
                + "  insert into t values (1);\n"
                + "end;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "lowercase procedure is one statement");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "single statement");
    }

    @Test
    public void plainStatementsSplitOnSemicolons() {
        String sqlText = "SELECT 1 FROM sysibm.sysdummy1;\nSELECT 2 FROM sysibm.sysdummy1;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "semicolon splitting still works");
    }
}
