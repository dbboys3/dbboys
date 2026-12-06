package com.dbboys.dialect.informix;

import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * Informix SPL parsing: CREATE PROCEDURE/FUNCTION terminated by
 * END PROCEDURE / END FUNCTION, and anonymous blocks.
 */
public class InformixSqlParserTest {

    private InformixSqlParser parser;

    public void setUp() {
        parser = new InformixSqlParser();
    }

    @Test
    public void createProcedureEndProcedureIsOneStatement() {
        String sqlText = "CREATE PROCEDURE p() AS BEGIN LET x = 1; END PROCEDURE;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at END PROCEDURE;");
        Assert.assertEquals("p", sql.getBlockName(), "procedure block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
    }

    @Test
    public void createFunctionEndFunctionIsOneStatement() {
        String sqlText = "CREATE FUNCTION f() RETURNING INT AS BEGIN RETURN 1; END FUNCTION;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at END FUNCTION;");
        Assert.assertEquals("f", sql.getBlockName(), "function block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one function");
    }

    @Test
    public void splWithInternalControlFlowIsOneStatement() {
        String sqlText = "CREATE PROCEDURE p() AS\n"
                + "  DEFINE x INT;\n"
                + "  LET x = 1;\n"
                + "  IF x > 0 THEN\n"
                + "    LET x = x + 1;\n"
                + "  END IF;\n"
                + "END PROCEDURE;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one SPL procedure with internal statements");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "SPL procedure is single statement");
    }

    @Test
    public void anonymousBeginBlockIsOneStatement() {
        String sqlText = "BEGIN LET x = 1; END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("CALL_BLOCK", sql.getSqlType(), "anonymous block type");
        Assert.assertTrue(sql.getSqlEnd(), "anonymous block ends");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one anonymous block");
    }

    @Test
    public void slashAfterProcedureIsNotCounted() {
        String sqlText = "CREATE PROCEDURE p() AS BEGIN LET x = 1; END PROCEDURE;\n/";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "slash is not a statement");
    }

    @Test
    public void scriptWithProcedureAndSelectCountsTwo() {
        String sqlText = "CREATE PROCEDURE p() AS BEGIN LET x = 1; END PROCEDURE;\n"
                + "SELECT * FROM t;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText), "procedure plus select");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "script is not single statement");
    }

    @Test
    public void splProcedureWithDefineLetAndWhile() {
        String sqlText = "CREATE PROCEDURE simp_while()\n"
                + "DEFINE i INT;\n"
                + "WHILE EXISTS (SELECT fname FROM customer WHERE customer_num > 400)\n"
                + "  DELETE FROM customer WHERE id_2 = 2;\n"
                + "END WHILE;\n"
                + "LET i = 1;\n"
                + "WHILE i < 10\n"
                + "  INSERT INTO tab_2 VALUES (i);\n"
                + "  LET i = i + 1;\n"
                + "END WHILE;\n"
                + "END PROCEDURE;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at END PROCEDURE");
        Assert.assertEquals("simp_while", sql.getBlockName(), "procedure block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void splProcedureWithForContinueAndExitLoops() {
        String sqlText = "CREATE PROCEDURE ex_cont_ex()\n"
                + "DEFINE i,s,j INT;\n"
                + "FOR j = 1 TO 20\n"
                + "  IF j > 10 THEN\n"
                + "    CONTINUE FOR;\n"
                + "  END IF\n"
                + "  LET i,s = j,0;\n"
                + "  WHILE i > 0\n"
                + "    LET i = i - 1;\n"
                + "    IF i = 5 THEN\n"
                + "      EXIT FOR;\n"
                + "    END IF\n"
                + "  END WHILE\n"
                + "END FOR\n"
                + "END PROCEDURE;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one procedure with FOR/WHILE/CONTINUE/EXIT");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void splProcedureWithForeachCursors() {
        String sqlText = "CREATE PROCEDURE foreach_ex()\n"
                + "DEFINE i, j INT;\n"
                + "FOREACH SELECT c1 INTO i FROM tab ORDER BY 1\n"
                + "  INSERT INTO tab2 VALUES (i);\n"
                + "END FOREACH\n"
                + "FOREACH cur1 FOR SELECT c2, c3 INTO i, j FROM tab\n"
                + "  IF j > 100 THEN\n"
                + "    DELETE FROM tab WHERE CURRENT OF cur1;\n"
                + "    CONTINUE FOREACH;\n"
                + "  END IF\n"
                + "  UPDATE tab SET c2 = c2 + 10 WHERE CURRENT OF cur1;\n"
                + "END FOREACH\n"
                + "FOREACH EXECUTE PROCEDURE bar(10,20) INTO i\n"
                + "  INSERT INTO tab2 VALUES (i);\n"
                + "END FOREACH\n"
                + "END PROCEDURE;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one procedure with FOREACH loops");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void splFunctionWithCaseStatement() {
        String sqlText = "CREATE PROCEDURE case_proc()\n"
                + "RETURNING CHAR(1);\n"
                + "DEFINE grade CHAR(1);\n"
                + "LET grade = 'D';\n"
                + "CASE grade\n"
                + "  WHEN 'A' THEN LET grade = 'a';\n"
                + "  WHEN 'B' THEN LET grade = 'b';\n"
                + "  WHEN 'C' THEN LET grade = 'c';\n"
                + "  WHEN NULL THEN LET grade = '?';\n"
                + "  ELSE LET grade = 'd';\n"
                + "END CASE;\n"
                + "RETURN grade;\n"
                + "END PROCEDURE;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one routine with CASE statement");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "routine is single statement");
    }

    @Test
    public void splFunctionWithOnExceptionHandler() {
        String sqlText = "CREATE FUNCTION add_salesperson(last CHAR(15), first CHAR(15))\n"
                + "RETURNING INT;\n"
                + "DEFINE x INT;\n"
                + "ON EXCEPTION IN (-206)\n"
                + "  CREATE TABLE emp_list (lname CHAR(15), fname CHAR(15), tele CHAR(12));\n"
                + "  INSERT INTO emp_list VALUES (last, first, '800-555-1234');\n"
                + "END EXCEPTION WITH RESUME;\n"
                + "INSERT INTO emp_list VALUES (last, first, '800-555-1234');\n"
                + "SELECT count(*) INTO x FROM emp_list;\n"
                + "RETURN x;\n"
                + "END FUNCTION;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at END FUNCTION");
        Assert.assertEquals("add_salesperson", sql.getBlockName(), "function block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one function");
    }

    @Test
    public void splFunctionWithReturnWithResume() {
        String sqlText = "CREATE FUNCTION series (limit INT, backwards INT) RETURNING INT;\n"
                + "DEFINE i INT;\n"
                + "FOR i IN (1 TO limit)\n"
                + "  RETURN i WITH RESUME;\n"
                + "END FOR;\n"
                + "IF backwards = 0 THEN\n"
                + "  RETURN;\n"
                + "END IF;\n"
                + "FOR i IN (limit TO 1 STEP -1)\n"
                + "  RETURN i WITH RESUME;\n"
                + "END FOR;\n"
                + "END FUNCTION;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one cursor function with RETURN WITH RESUME");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "function is single statement");
    }

    @Test
    public void splProcedureWithSystemAndTrace() {
        String sqlText = "CREATE PROCEDURE testproc()\n"
                + "DEFINE i INT;\n"
                + "SET DEBUG FILE TO 'c:\\tmp\\test.trace';\n"
                + "TRACE OFF;\n"
                + "TRACE 'Entering foo';\n"
                + "TRACE PROCEDURE;\n"
                + "LET i = test2();\n"
                + "TRACE ON;\n"
                + "LET i = i + 1;\n"
                + "TRACE OFF;\n"
                + "TRACE 'i+1 = ' || i+1;\n"
                + "TRACE 'Exiting testproc';\n"
                + "SET DEBUG FILE TO 'c:\\tmp\\test2.trace';\n"
                + "END PROCEDURE;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one procedure with SYSTEM/TRACE statements");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void dbaProcedureWithIfNotExistsAndSpecificName() {
        String dbaSql = "CREATE DBA PROCEDURE IF NOT EXISTS shapes()\n"
                + "DEFINE vertexes SET(point NOT NULL);\n"
                + "END PROCEDURE;";
        Sql sql = parser.modifySql(new Sql(), dbaSql);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "DBA procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "DBA procedure ends");
        Assert.assertEquals("shapes", sql.getBlockName(), "DBA procedure block name");
        Assert.assertEquals(1, parser.countExecutableStatements(dbaSql), "one DBA procedure");

        String specificSql = "CREATE PROCEDURE raise_prices ( per_cent INT ) SPECIFIC raise_prices_all\n"
                + "UPDATE stock SET unit_price = unit_price + (unit_price * (per_cent/100) );\n"
                + "END PROCEDURE";
        Sql specific = parser.modifySql(new Sql(), specificSql);
        Assert.assertEquals("raise_prices", specific.getBlockName(), "specific-name procedure block name");
        Assert.assertEquals(1, parser.countExecutableStatements(specificSql), "one specific-name procedure");
    }

    @Test
    public void externalCRoutineWithEndProcedureIsOneStatement() {
        String sqlText = "CREATE PROCEDURE check_owner ( owner lvarchar )\n"
                + "EXTERNAL NAME \"/usr/lib/ext_lib/genlib.so(unix_owner)\"\n"
                + "LANGUAGE C\n"
                + "END PROCEDURE;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertTrue(sql.getSqlEnd(), "external C procedure ends at END PROCEDURE");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one external C procedure");
    }

    @Test
    public void externalJavaRoutineWithoutEndProcedureIsOneStatement() {
        String sqlText = "CREATE PROCEDURE showusers()\n"
                + "WITH (CLASS = \"jvp\") EXTERNAL NAME 'admin_jar:admin.showusers'\n"
                + "LANGUAGE JAVA;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one external Java procedure without END PROCEDURE");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "external procedure is single statement");
    }

    @Test
    public void externalJavaRoutineDoesNotMergeWithNextStatement() {
        String sqlText = "CREATE PROCEDURE showusers()\n"
                + "WITH (CLASS = \"jvp\") EXTERNAL NAME 'admin_jar:admin.showusers'\n"
                + "LANGUAGE JAVA;\n"
                + "SELECT 1;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "external Java procedure plus select");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "script is not single statement");
    }

    @Test
    public void triggerWithReferencingNewIsOneStatement() {
        String sqlText = "CREATE TRIGGER ins_tr INSERT ON newtab\n"
                + "REFERENCING new AS post_ins\n"
                + "FOR EACH ROW(EXECUTE PROCEDURE nt_pct (post_ins.mc));";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one INSERT trigger with REFERENCING NEW");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void updateTriggerWithWhenAndOldNewIsOneStatement() {
        String sqlText = "CREATE TRIGGER up_price\n"
                + "UPDATE OF unit_price ON stock\n"
                + "REFERENCING OLD AS pre NEW AS post\n"
                + "FOR EACH ROW WHEN(post.unit_price > pre.unit_price * 2)\n"
                + "(INSERT INTO warn_tab VALUES(pre.stock_num, pre.order_num,\n"
                + "  pre.unit_price, post.unit_price, CURRENT));";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one UPDATE trigger with WHEN clause");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void multiActionTriggerWithSemicolonSeparatedActionsIsOneStatement() {
        String sqlText = "CREATE TRIGGER multi_act\n"
                + "INSERT ON t REFERENCING NEW AS n\n"
                + "FOR EACH ROW\n"
                + "(\n"
                + "  INSERT INTO log_tab VALUES (n.id);\n"
                + "  UPDATE t SET touched = CURRENT;\n"
                + ");";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one trigger with multiple actions inside parentheses");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void insteadOfTriggerOnViewIsOneStatement() {
        String sqlText = "CREATE TRIGGER manager_info_insert\n"
                + "INSTEAD OF INSERT ON manager_info\n"
                + "REFERENCING NEW AS n\n"
                + "FOR EACH ROW\n"
                + "(EXECUTE PROCEDURE instab(n.deptno, n.empno));";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one INSTEAD OF trigger on a view");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void triggerRoutineWithReferencingAndForIsOneStatement() {
        String sqlText = "CREATE PROCEDURE trg_proc()\n"
                + "REFERENCING OLD AS pre NEW AS post FOR items\n"
                + "IF inserting THEN\n"
                + "  LET post.unit_price = pre.unit_price * 2;\n"
                + "END IF;\n"
                + "END PROCEDURE;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "trigger routine type");
        Assert.assertTrue(sql.getSqlEnd(), "trigger routine ends");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one trigger routine");
    }

    @Test
    public void splCommentsInAllStylesStayInsideRoutine() {
        String sqlText = "CREATE PROCEDURE commented()\n"
                + "DEFINE i INT;\n"
                + "{ Informix brace comment }\n"
                + "LET i = 1; -- line comment;\n"
                + "/* C-style comment ; */\n"
                + "LET i = i + 1;\n"
                + "END PROCEDURE;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "comments with semicolons stay inside the routine");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "routine is single statement");
    }

    @Test
    public void documentedPlainStatementsCountIndividually() {
        String sqlText = "CREATE SEQUENCE seq_1 INCREMENT BY 1 START WITH 1;\n"
                + "CREATE SYNONYM mysum FOR payables:jean.summary;\n"
                + "CREATE VIEW manager_info AS\n"
                + "  SELECT d.deptno, d.deptname, e.empno, e.empname\n"
                + "  FROM emp e, dept d WHERE e.empno = d.manager_num;\n"
                + "DROP TRIGGER items_pct;\n"
                + "EXECUTE FUNCTION equal(arg1, arg2);\n"
                + "EXECUTE PROCEDURE calc_totpr(1, 2, 3) INTO total_price;\n"
                + "GRANT SELECT ON customer TO PUBLIC;\n"
                + "REVOKE SELECT ON customer FROM PUBLIC;\n"
                + "DROP TRUSTED CONTEXT cntx1;";
        Assert.assertEquals(9, parser.countExecutableStatements(sqlText),
                "documented plain statements");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "script is not single statement");
    }
}
