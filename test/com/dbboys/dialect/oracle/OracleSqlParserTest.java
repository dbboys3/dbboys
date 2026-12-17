package com.dbboys.dialect.oracle;

import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * Oracle PL/SQL parsing: procedures, functions, packages, triggers, anonymous
 * blocks, and SQL*Plus slash termination.
 */
public class OracleSqlParserTest {

    private OracleSqlParser parser;

    public void setUp() {
        parser = new OracleSqlParser();
    }

    @Test
    public void plainSelectEndsImmediately() {
        Sql sql = parser.modifySql(new Sql(), "SELECT 1 FROM dual");
        Assert.assertTrue(sql.getSqlEnd(), "SELECT ends immediately");
        Assert.assertEquals("SELECT", sql.getSqlType(), "SELECT type");
    }

    @Test
    public void procedureIsOneMultiLineStatement() {
        String sqlText = "CREATE OR REPLACE PROCEDURE p IS BEGIN NULL; END;\n/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at slash");
        Assert.assertEquals("p", sql.getBlockName(), "procedure block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one statement");
    }

    @Test
    public void procedureWithoutEndStaysOpen() {
        Sql sql = parser.modifySql(new Sql(), "CREATE OR REPLACE PROCEDURE p IS BEGIN NULL;");
        Assert.assertFalse(sql.getSqlEnd(), "incomplete procedure is not finished");
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
    }

    @Test
    public void procedureWithUnwrappedAtParametersIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PROCEDURE \"SYSTEM\".fa_rest\n"
                + "  @sLX char(1),\n"
                + "  @gsdm varchar(20),\n"
                + "  @show char(1) = 'Y'\n"
                + "AS\n"
                + "  DECLARE @value int;\n"
                + "  BEGIN\n"
                + "    IF @value = 0\n"
                + "      SELECT @value = 1;\n"
                + "    SELECT @value AS value;\n"
                + "  END;\n"
                + "/";

        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at slash");
        Assert.assertEquals("fa_rest", sql.getBlockName(), "procedure block name");
        Assert.assertContains(sql.getSqlstr(), "SELECT @value AS value",
                "body remains in the same statement");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
    }

    @Test
    public void namedEndProcedureIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PROCEDURE p IS BEGIN NULL; END p;\n/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertTrue(sql.getSqlEnd(), "named END waits for slash");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one statement");
    }

    @Test
    public void functionWithReturnIsOneStatement() {
        String sqlText = "CREATE OR REPLACE FUNCTION f RETURN NUMBER IS BEGIN RETURN 1; END;\n/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at slash");
        Assert.assertEquals("f", sql.getBlockName(), "function block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one statement");
    }

    @Test
    public void anonymousBeginEndBlockIsCallBlock() {
        String sqlText = "BEGIN NULL; END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("CALL_BLOCK", sql.getSqlType(), "anonymous block type");
        Assert.assertTrue(sql.getSqlEnd(), "anonymous block ends at END;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one statement");
    }

    @Test
    public void anonymousBlockWithNestedControlFlowIsOneStatement() {
        String sqlText = "BEGIN\n"
                + "  UPDATE t SET x = 1;\n"
                + "  IF x THEN\n"
                + "    NULL;\n"
                + "  END IF;\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one anonymous block");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "anonymous block is single statement");
    }

    @Test
    public void declareAnonymousBlockIsOneStatement() {
        String sqlText = "DECLARE x INT; BEGIN NULL; END;";
        Assert.assertEquals("CALL_BLOCK", parser.modifySql(new Sql(), sqlText).getSqlType(),
                "DECLARE block type");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one DECLARE block");
    }

    @Test
    public void packageSpecificationIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PACKAGE pkg AS\n"
                + "  FUNCTION f RETURN NUMBER;\n"
                + "  PROCEDURE p1(x NUMBER);\n"
                + "END pkg;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "package type");
        Assert.assertTrue(sql.getSqlEnd(), "package spec ends at END pkg;");
        Assert.assertEquals("pkg", sql.getBlockName(), "package block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one package spec");
    }

    @Test
    public void packageBodyIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PACKAGE BODY pkg AS\n"
                + "  PROCEDURE p1 IS BEGIN NULL; END;\n"
                + "END;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertTrue(sql.getSqlEnd(), "package body ends at outer END;");
        Assert.assertEquals("pkg", sql.getBlockName(), "package body block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one package body");
        Assert.assertFalse(parser.hasMoreThanOneStatement(sqlText), "single package body has no extra END");
    }

    @Test
    public void triggerIsOneStatement() {
        String sqlText = "CREATE OR REPLACE TRIGGER trg BEFORE INSERT ON t "
                + "FOR EACH ROW BEGIN :NEW.created := SYSDATE; END;\n/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "trigger type");
        Assert.assertTrue(sql.getSqlEnd(), "trigger ends at slash");
        Assert.assertEquals("trg", sql.getBlockName(), "trigger block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one trigger");
    }

    @Test
    public void typeObjectUsesSlashTerminator() {
        String sqlText = "CREATE TYPE my_type AS OBJECT (\n"
                + "  id NUMBER,\n"
                + "  MEMBER FUNCTION get_info RETURN VARCHAR2\n"
                + ")\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertTrue(sql.getSqlEnd(), "CREATE TYPE object ends at slash");
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "CREATE TYPE object is multi-line");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one statement");
    }

    @Test
    public void typeSpecificationAndTypeBodyRemainSeparateStatements() {
        String sqlText = "CREATE OR REPLACE TYPE t_emp_obj AS OBJECT (\n"
                + "  emp_id NUMBER,\n"
                + "  MEMBER FUNCTION get_info RETURN VARCHAR2\n"
                + ")\n"
                + "/\n"
                + "CREATE OR REPLACE TYPE BODY t_emp_obj AS\n"
                + "  MEMBER FUNCTION get_info RETURN VARCHAR2 IS\n"
                + "  BEGIN\n"
                + "    RETURN 'ok';\n"
                + "  END;\n"
                + "END;\n"
                + "/";

        Sql first = parser.modifySql(new Sql(), sqlText);
        Assert.assertTrue(first.getSqlEnd(), "type specification completed");
        Assert.assertNotContains(first.getSqlstr(), "TYPE BODY",
                "type body must not be merged into type specification");
        Assert.assertContains(first.getSqlRemainder(), "CREATE OR REPLACE TYPE BODY",
                "type body remains next statement");
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "type specification and type body are two statements");
    }

    @Test
    public void typeBodyIsOneStatement() {
        String sqlText = "CREATE TYPE BODY my_type AS\n"
                + "  MEMBER FUNCTION f RETURN NUMBER IS BEGIN RETURN 1; END;\n"
                + "END;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertTrue(sql.getSqlEnd(), "type body ends at slash");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one type body");
    }

    @Test
    public void typeBodyWaitsForSlashAfterNestedMemberEnds() {
        String body = "CREATE OR REPLACE TYPE BODY t_emp_obj AS\n"
                + "  MEMBER FUNCTION get_info RETURN VARCHAR2 IS\n"
                + "  BEGIN\n"
                + "    RETURN '[' || emp_id || '] ' || emp_name;\n"
                + "  END;\n"
                + "  MEMBER PROCEDURE raise_salary(p_pct IN NUMBER) IS\n"
                + "  BEGIN\n"
                + "    IF p_pct <= 0 THEN\n"
                + "      RAISE_APPLICATION_ERROR(-20010, 'invalid');\n"
                + "    END IF;\n"
                + "    SELF.salary := SELF.salary * (1 + p_pct / 100);\n"
                + "  END;\n"
                + "END;";

        Sql sql = parser.modifySql(new Sql(), body);
        Assert.assertFalse(sql.getSqlEnd(), "outer END; still waits for slash");
        Assert.assertTrue(sql.getSqlstr().contains("MEMBER PROCEDURE raise_salary"),
                "all type body members remain in one statement");

        sql = parser.modifySql(sql, "\n/");
        Assert.assertTrue(sql.getSqlEnd(), "slash completes type body");
        Assert.assertEquals(1, parser.countExecutableStatements(body + "\n/"),
                "type body with multiple members is one statement");
    }

    @Test
    public void scriptWithProcedureAndSelectCountsTwo() {
        String sqlText = "CREATE OR REPLACE PROCEDURE p IS BEGIN NULL; END;\n"
                + "/\n"
                + "SELECT 1 FROM dual;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText), "procedure plus select");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "script is not single statement");
    }

    @Test
    public void oracleSlashLineIsNotCounted() {
        Assert.assertEquals(1, parser.countExecutableStatements(
                "CREATE OR REPLACE PROCEDURE p IS BEGIN NULL; END;\n/"), "slash is not a statement");
        Assert.assertEquals(1, parser.countExecutableStatements("SELECT 1 FROM dual;\n/"),
                "slash after SELECT is not a statement");
    }

    @Test
    public void remainderAfterProcedureContainsNextStatement() {
        Sql sql = parser.modifySql(new Sql(),
                "CREATE OR REPLACE PROCEDURE p IS BEGIN NULL; END;\n/\nSELECT 1 FROM dual;");
        Assert.assertTrue(sql.getSqlEnd(), "procedure completed");
        Assert.assertFalse(sql.getSqlstr().contains("SELECT"), "procedure text excludes following SELECT");
    }

    @Test
    public void caseInsensitiveRoutineKeywordsAreRecognized() {
        String sqlText = "create or replace procedure p is begin null; end;\n/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "lowercase procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "lowercase procedure ends at slash");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one lowercase procedure");
    }

    @Test
    public void documentedProcedureRemoveEmpIsOneStatement() {
        String sqlText = "CREATE PROCEDURE remove_emp (employee_id NUMBER) AS\n"
                + "  tot_emps NUMBER;\n"
                + "BEGIN\n"
                + "  DELETE FROM employees\n"
                + "  WHERE employees.employee_id = remove_emp.employee_id;\n"
                + "  tot_emps := tot_emps - 1;\n"
                + "END;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at END;");
        Assert.assertEquals("remove_emp", sql.getBlockName(), "procedure block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void documentedFunctionGetBalIsOneStatement() {
        String sqlText = "CREATE FUNCTION get_bal(acc_no IN NUMBER)\n"
                + "  RETURN NUMBER\n"
                + "  IS acc_bal NUMBER(11,2);\n"
                + "BEGIN\n"
                + "  SELECT order_total\n"
                + "  INTO acc_bal\n"
                + "  FROM orders\n"
                + "  WHERE customer_id = acc_no;\n"
                + "  RETURN(acc_bal);\n"
                + "END;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at END;");
        Assert.assertEquals("get_bal", sql.getBlockName(), "function block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one function");
    }

    @Test
    public void documentedPackageSpecificationEmpMgmtIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PACKAGE emp_mgmt AS\n"
                + "  FUNCTION hire (last_name VARCHAR2, job_id VARCHAR2) RETURN NUMBER;\n"
                + "  FUNCTION create_dept(department_id NUMBER, location_id NUMBER) RETURN NUMBER;\n"
                + "  PROCEDURE remove_emp(employee_id NUMBER);\n"
                + "  PROCEDURE remove_dept(department_id NUMBER);\n"
                + "  PROCEDURE increase_sal(employee_id NUMBER, salary_incr NUMBER);\n"
                + "  no_comm EXCEPTION;\n"
                + "  no_sal EXCEPTION;\n"
                + "END emp_mgmt;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "package type");
        Assert.assertTrue(sql.getSqlEnd(), "package ends at END emp_mgmt;");
        Assert.assertEquals("emp_mgmt", sql.getBlockName(), "package block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one package specification");
    }

    @Test
    public void documentedPackageBodyEmpMgmtIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PACKAGE BODY emp_mgmt AS\n"
                + "  tot_emps NUMBER;\n"
                + "  tot_depts NUMBER;\n"
                + "  FUNCTION hire(last_name VARCHAR2, job_id VARCHAR2) RETURN NUMBER IS new_empno NUMBER;\n"
                + "  BEGIN\n"
                + "    SELECT employees_seq.NEXTVAL INTO new_empno FROM DUAL;\n"
                + "    tot_emps := tot_emps + 1;\n"
                + "    RETURN(new_empno);\n"
                + "  END;\n"
                + "  PROCEDURE remove_emp(employee_id NUMBER) IS\n"
                + "  BEGIN\n"
                + "    DELETE FROM employees\n"
                + "    WHERE employees.employee_id = remove_emp.employee_id;\n"
                + "    tot_emps := tot_emps - 1;\n"
                + "  END;\n"
                + "END;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertTrue(sql.getSqlEnd(), "package body ends at outer END;");
        Assert.assertEquals("emp_mgmt", sql.getBlockName(), "package body block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one package body");
        Assert.assertFalse(parser.hasMoreThanOneStatement(sqlText), "single package body has no extra END");
    }

    @Test
    public void anonymousBlockWithDeclareAndExceptionIsOneStatement() {
        String sqlText = "DECLARE\n"
                + "  v_id NUMBER := 100;\n"
                + "BEGIN\n"
                + "  SELECT 1 INTO v_id FROM dual;\n"
                + "EXCEPTION\n"
                + "  WHEN NO_DATA_FOUND THEN\n"
                + "    NULL;\n"
                + "END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("CALL_BLOCK", sql.getSqlType(), "anonymous block type");
        Assert.assertTrue(sql.getSqlEnd(), "anonymous block ends at END;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one anonymous block");
    }

    @Test
    public void procedureWithAuthidAndExceptionHandlerIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PROCEDURE p AUTHID CURRENT_USER AS\n"
                + "BEGIN\n"
                + "  NULL;\n"
                + "EXCEPTION\n"
                + "  WHEN OTHERS THEN\n"
                + "    ROLLBACK;\n"
                + "END;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at END;");
        Assert.assertEquals("p", sql.getBlockName(), "procedure block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
    }

    @Test
    public void triggerWithReferencingAndWhenIsOneStatement() {
        String sqlText = "CREATE OR REPLACE TRIGGER trg\n"
                + "  BEFORE UPDATE OF salary ON employees\n"
                + "  FOR EACH ROW\n"
                + "  WHEN (NEW.salary > 10000)\n"
                + "BEGIN\n"
                + "  :NEW.salary := :NEW.salary * 1.1;\n"
                + "END;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "trigger type");
        Assert.assertTrue(sql.getSqlEnd(), "trigger ends at END;");
        Assert.assertEquals("trg", sql.getBlockName(), "trigger block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one trigger");
    }

    @Test
    public void packageSpecificationWithAuthidIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PACKAGE emp_mgmt AUTHID CURRENT_USER AS\n"
                + "  PROCEDURE remove_emp(employee_id NUMBER);\n"
                + "END emp_mgmt;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "package type");
        Assert.assertTrue(sql.getSqlEnd(), "package ends at END emp_mgmt;");
        Assert.assertEquals("emp_mgmt", sql.getBlockName(), "package block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one package specification");
    }

}
