package com.dbboys.dialect.mysql;

import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * MySQL parsing: DELIMITER directives, BEGIN...END routines, triggers, and
 * backtick-quoted identifiers.
 */
public class MysqlSqlParserTest {

    private MysqlSqlParser parser;

    public void setUp() {
        parser = new MysqlSqlParser();
    }

    @Test
    public void delimiterScriptCountsProcedureAndFollowingSelect() {
        String sqlText = "DELIMITER $$\n"
                + "CREATE PROCEDURE p()\n"
                + "BEGIN\n"
                + "  SELECT 1;\n"
                + "END$$\n"
                + "DELIMITER ;\n"
                + "SELECT 2;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText), "procedure plus select");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "delimiter script is not single statement");
    }

    @Test
    public void delimiterDirectiveAfterLeadingCommentIsRecognizedAndRemoved() {
        String sqlText = "-- 修改分隔符为 $$\n"
                + "DELIMITER $$\n"
                + "CREATE PROCEDURE proc_get_user(IN p_id INT)\n"
                + "BEGIN\n"
                + "  SELECT id, name, age FROM user WHERE id = p_id;\n"
                + "END $$\n"
                + "DELIMITER ;\n"
                + "SELECT 2;";

        Assert.assertEquals(2, SqlParserUtil.split(sqlText).size(),
                "directive after a leading comment starts the delimiter block");
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "procedure plus following select");

        Sql current = new Sql();
        int completed = 0;
        for (SqlParserUtil.Segment segment : SqlParserUtil.split(sqlText)) {
            current = parser.modifySql(current, segment.getText());
            if (current.getSqlEnd()) {
                if (completed == 0) {
                    Assert.assertFalse(current.getSqlstr().contains("DELIMITER"),
                            "delimiter directive is not executable SQL");
                    Assert.assertFalse(current.getSqlstr().contains("$$"),
                            "custom closing delimiter is stripped before execution");
                    Assert.assertTrue(current.getSqlstr().trim().endsWith("END"),
                            "procedure ends at END");
                }
                completed++;
                current = new Sql();
            }
        }
        Assert.assertEquals(2, completed, "both statements complete");
    }

    @Test
    public void directDelimiterBlockStripsEndDelimiter() {
        Sql sql = parser.modifySql(new Sql(),
                "DELIMITER $$\nCREATE PROCEDURE p() BEGIN SELECT 1; END $$");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at END $$");
        Assert.assertFalse(sql.getSqlstr().contains("$$"),
                "custom closing delimiter is stripped");
        Assert.assertTrue(sql.getSqlstr().trim().endsWith("END"),
                "procedure source ends at END");
    }

    @Test
    public void procedureWithoutDelimiterIsOneStatement() {
        String sqlText = "CREATE PROCEDURE p() BEGIN SELECT 1; END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at END;");
        Assert.assertEquals("p", sql.getBlockName(), "procedure block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
    }

    @Test
    public void functionReturnsIsOneStatement() {
        String sqlText = "CREATE FUNCTION f(x INT) RETURNS INT BEGIN RETURN x; END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at END;");
        Assert.assertEquals("f", sql.getBlockName(), "function block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one function");
    }

    @Test
    public void triggerIsOneStatement() {
        String sqlText = "CREATE TRIGGER trg BEFORE INSERT ON t "
                + "FOR EACH ROW BEGIN SET NEW.x = 1; END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "trigger type");
        Assert.assertTrue(sql.getSqlEnd(), "trigger ends at END;");
        Assert.assertEquals("trg", sql.getBlockName(), "trigger block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one trigger");
    }

    @Test
    public void procedureWithInternalControlFlowIsOneStatement() {
        String sqlText = "CREATE PROCEDURE p()\n"
                + "BEGIN\n"
                + "  IF x > 0 THEN\n"
                + "    SELECT 1;\n"
                + "  ELSE\n"
                + "    SELECT 2;\n"
                + "  END IF;\n"
                + "  WHILE x < 10 DO\n"
                + "    SET x = x + 1;\n"
                + "  END WHILE;\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one procedure with internal statements");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void multipleRoutinesWithDelimiterCountIndividually() {
        String sqlText = "DELIMITER $$\n"
                + "CREATE PROCEDURE p1()\n"
                + "BEGIN\n"
                + "  SELECT 1;\n"
                + "END$$\n"
                + "CREATE PROCEDURE p2()\n"
                + "BEGIN\n"
                + "  SELECT 2;\n"
                + "END$$\n"
                + "DELIMITER ;\n"
                + "SELECT 3;";
        Assert.assertEquals(3, parser.countExecutableStatements(sqlText),
                "two procedures plus select");
    }

    @Test
    public void backtickQuotedSemicolonDoesNotSplit() {
        String sqlText = "SELECT `a;b` FROM t; SELECT 2;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "backtick semicolon is inside identifier");
    }

    @Test
    public void delimiterDirectiveIsNotCounted() {
        String sqlText = "DELIMITER $$\nCREATE PROCEDURE p() BEGIN SELECT 1; END$$\nDELIMITER ;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "only the procedure counts");
    }

    @Test
    public void chunksThroughSegmenterCompleteProcedure() {
        String sqlText = "CREATE PROCEDURE p() BEGIN SELECT 1; END; SELECT 2;";
        Sql current = new Sql();
        int completed = 0;
        for (SqlParserUtil.Segment segment : SqlParserUtil.split(sqlText)) {
            current = parser.modifySql(current, segment.getText());
            if (current.getSqlEnd()) {
                completed++;
                current = new Sql();
            }
        }
        Assert.assertEquals(2, completed, "both statements complete via chunks");
    }

    @Test
    public void documentedDorepeatProcedureWithDelimiterIsOneStatement() {
        String sqlText = "DELIMITER //\n"
                + "CREATE PROCEDURE dorepeat(p1 INT)\n"
                + "BEGIN\n"
                + "  SET @x = 0;\n"
                + "  REPEAT SET @x = @x + 1; UNTIL @x > p1 END REPEAT;\n"
                + "END//\n"
                + "DELIMITER ;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one REPEAT-loop procedure");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void documentedDoiterateProcedureWithLabeledLoopIsOneStatement() {
        String sqlText = "CREATE PROCEDURE doiterate(p1 INT)\n"
                + "BEGIN\n"
                + "  label1: LOOP\n"
                + "    SET p1 = p1 + 1;\n"
                + "    IF p1 < 10 THEN ITERATE label1; END IF;\n"
                + "    LEAVE label1;\n"
                + "  END LOOP label1;\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one labeled LOOP procedure");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void documentedHelloFunctionIsOneStatement() {
        String sqlText = "CREATE FUNCTION hello (s CHAR(20))\n"
                + "RETURNS CHAR(50) DETERMINISTIC\n"
                + "RETURN CONCAT('Hello, ', s, '!');";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertEquals("hello", sql.getBlockName(), "function block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one function");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "function is single statement");
    }

    @Test
    public void documentedCursorProcedureIsOneStatement() {
        String sqlText = "CREATE PROCEDURE curdemo()\n"
                + "BEGIN\n"
                + "  DECLARE done TINYINT DEFAULT 0;\n"
                + "  DECLARE cur1 CURSOR FOR SELECT xname, id FROM table1;\n"
                + "  DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = 1;\n"
                + "  OPEN cur1;\n"
                + "  read_loop: LOOP\n"
                + "    FETCH FROM cur1 INTO newname, xid;\n"
                + "    IF done THEN LEAVE read_loop; END IF;\n"
                + "    SELECT newname;\n"
                + "  END LOOP;\n"
                + "  CLOSE cur1;\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one cursor procedure with DECLARE HANDLER");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void documentedUpdCheckTriggerWithDelimiterIsOneStatement() {
        String sqlText = "DELIMITER //\n"
                + "CREATE TRIGGER upd_check BEFORE UPDATE ON account\n"
                + "FOR EACH ROW\n"
                + "BEGIN\n"
                + "  IF NEW.amount < 0 THEN\n"
                + "    SET NEW.amount = 0;\n"
                + "  ELSEIF NEW.amount > 100 THEN\n"
                + "    SET NEW.amount = 100;\n"
                + "  END IF;\n"
                + "END//\n"
                + "DELIMITER ;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one IF/ELSEIF trigger with DELIMITER");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void documentedTriggerWithPrecedesIsOneStatement() {
        String sqlText = "CREATE TRIGGER ins_transaction BEFORE INSERT ON account\n"
                + "FOR EACH ROW PRECEDES ins_sum\n"
                + "SET\n"
                + "  @deposits = @deposits + IF(NEW.amount>0, NEW.amount, 0),\n"
                + "  @withdrawals = @withdrawals + IF(NEW.amount<0, -NEW.amount, 0);";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one PRECEDES trigger");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void documentedSimpleEventIsOneStatement() {
        String sqlText = "CREATE EVENT e_store_ts\n"
                + "ON SCHEDULE\n"
                + "  EVERY 10 SECOND\n"
                + "DO\n"
                + "  INSERT INTO myschema.mytable VALUES (UNIX_TIMESTAMP());";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one event");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "event is single statement");
    }

    @Test
    public void singleStatementRoutineBodiesSplitIntoThreeStatements() {
        String sqlText = "-- 函数（单语句 RETURN）\n"
                + "CREATE FUNCTION test_func(p_code VARCHAR(32)) RETURNS INT DETERMINISTIC\n"
                + "RETURN LENGTH(p_code);\n\n"
                + "-- 存储过程（OUT 参数，SELECT INTO 单语句体）\n"
                + "CREATE PROCEDURE test_proc(OUT p_count INT)\n"
                + "SELECT COUNT(*) INTO p_count FROM test_all_type;\n\n"
                + "-- 触发器（AFTER INSERT，NEW 引用写日志）\n"
                + "CREATE TRIGGER test_trg AFTER DELETE ON test_parent\n"
                + "FOR EACH ROW INSERT INTO test_log(msg) VALUES (NEW.p_name);\n";

        Assert.assertEquals(3, parser.countExecutableStatements(sqlText),
                "single-statement function, procedure and trigger count as three statements");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "script contains three statements");
        Assert.assertListEquals(List.of(
                        "CREATE FUNCTION",
                        "CREATE PROCEDURE",
                        "CREATE TRIGGER"),
                collectExecutedHeads(sqlText),
                "each routine/trigger executes as its own statement without swallowing the next one");
    }

    @Test
    public void singleStatementTriggerAndProcedureFollowedBySelectSplit() {
        String triggerThenSelect = "CREATE TRIGGER trg AFTER INSERT ON t "
                + "FOR EACH ROW INSERT INTO log_t(msg) VALUES ('a;b'); SELECT * FROM t;";
        Assert.assertEquals(2, parser.countExecutableStatements(triggerThenSelect),
                "single-statement trigger with semicolon in string plus select count as two");
        Assert.assertListEquals(List.of("CREATE TRIGGER", "SELECT"),
                collectExecutedHeads(triggerThenSelect),
                "single-statement trigger completes at its own terminator");

        String procThenSelect = "CREATE PROCEDURE p(OUT c INT) SELECT COUNT(*) INTO c FROM t; SELECT 1;";
        Assert.assertEquals(2, parser.countExecutableStatements(procThenSelect),
                "single-statement SELECT INTO procedure plus select count as two");
        Assert.assertListEquals(List.of("CREATE PROCEDURE", "SELECT"),
                collectExecutedHeads(procThenSelect),
                "single-statement procedure completes at its own terminator");
    }

    @Test
    public void functionWithCharacteristicsAndNonBeginBodyFollowedBySelectSplits() {
        String sqlText = "CREATE FUNCTION f(a VARCHAR(10)) RETURNS INT NO SQL SQL SECURITY INVOKER "
                + "COMMENT 'demo' DETERMINISTIC RETURN CHAR_LENGTH(a); SELECT 1;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "function with routine characteristics and single-statement RETURN splits from select");
        Assert.assertListEquals(List.of("CREATE FUNCTION", "SELECT"),
                collectExecutedHeads(sqlText),
                "characteristics skipped to locate non-BEGIN body");
    }

    @Test
    public void beginBodyRoutineStillWaitsForEndBeforeFollowingSelect() {
        String sqlText = "CREATE FUNCTION f(a INT) RETURNS INT DETERMINISTIC "
                + "BEGIN DECLARE x INT DEFAULT 1; RETURN a + x; END; SELECT 1;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "BEGIN...END function plus select count as two");
        StringBuilder firstStatement = new StringBuilder();
        for (String statement : collectExecutedStatements(sqlText)) {
            if (statement.contains("CREATE FUNCTION")) {
                firstStatement = new StringBuilder(statement);
                break;
            }
        }
        Assert.assertTrue(firstStatement.toString().contains("END"),
                "BEGIN...END function still executes as one statement ending at END");
        Assert.assertNotContains(firstStatement.toString(), "SELECT 1",
                "BEGIN...END function does not swallow following select");
    }

    private static List<String> collectExecutedHeads(String sqlText) {
        List<String> heads = new ArrayList<>();
        for (String statement : collectExecutedStatements(sqlText)) {
            String cleaned = statement.replaceAll("(?m)^\\s*--[^\\n]*", " ").trim();
            String upper = cleaned.toUpperCase(java.util.Locale.ROOT);
            if (upper.startsWith("CREATE FUNCTION")) {
                heads.add("CREATE FUNCTION");
            } else if (upper.startsWith("CREATE PROCEDURE")) {
                heads.add("CREATE PROCEDURE");
            } else if (upper.startsWith("CREATE TRIGGER")) {
                heads.add("CREATE TRIGGER");
            } else {
                heads.add(upper.split("\\s+")[0]);
            }
        }
        return heads;
    }

    private static List<String> collectExecutedStatements(String sqlText) {
        MysqlSqlParser walkerParser = new MysqlSqlParser();
        Sql current = new Sql();
        List<String> executed = new ArrayList<>();
        for (SqlParserUtil.Segment segment : SqlParserUtil.split(sqlText)) {
            String sqlChunk = segment.getText();
            do {
                current = walkerParser.modifySql(current, sqlChunk);
                if (current.getSqlEnd()) {
                    if (SqlParserUtil.isExecutableStatement(current.getSqlstr())) {
                        executed.add(current.getSqlstr());
                    }
                    String remainder = current.getSqlRemainder();
                    current.setSqlStr("");
                    current.setSqlEnd(false);
                    current.setSqlType("");
                    sqlChunk = remainder == null ? "" : remainder;
                } else {
                    sqlChunk = "";
                }
            } while (!sqlChunk.isBlank() && walkerParser.hasMoreStatements(sqlChunk));
        }
        if (SqlParserUtil.isExecutableStatement(current.getSqlstr())) {
            executed.add(current.getSqlstr());
        }
        return executed;
    }

    @Test
    public void documentedCompoundEventWithDelimiterIsOneStatement() {
        String sqlText = "DELIMITER |\n"
                + "CREATE EVENT e_compound\n"
                + "ON SCHEDULE EVERY 10 SECOND\n"
                + "DO\n"
                + "BEGIN\n"
                + "  DECLARE v INTEGER;\n"
                + "  DECLARE CONTINUE HANDLER FOR SQLEXCEPTION BEGIN END;\n"
                + "  SET v = 0;\n"
                + "  WHILE v < 5 DO\n"
                + "    INSERT INTO t1 VALUES (0);\n"
                + "    SET v = v + 1;\n"
                + "  END WHILE;\n"
                + "END|\n"
                + "DELIMITER ;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one compound event with WHILE loop");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "event is single statement");
    }
}
