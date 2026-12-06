package com.dbboys.dialect.dameng;

import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * Dameng parsing: inherits the Oracle-family PL/SQL behavior.
 */
public class DamengSqlParserTest {

    private DamengSqlParser parser;

    public void setUp() {
        parser = new DamengSqlParser();
    }

    @Test
    public void procedureIsOneMultiLineStatement() {
        String sqlText = "CREATE OR REPLACE PROCEDURE p IS BEGIN NULL; END;\n/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at slash");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
    }

    @Test
    public void packageBodyIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PACKAGE BODY pkg AS\n"
                + "  PROCEDURE p1 IS BEGIN NULL; END;\n"
                + "END;\n"
                + "/";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one package body");
    }

    @Test
    public void anonymousBlockIsOneStatement() {
        String sqlText = "BEGIN NULL; END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("CALL_BLOCK", sql.getSqlType(), "anonymous block type");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one anonymous block");
    }

    @Test
    public void triggerIsOneStatement() {
        String sqlText = "CREATE OR REPLACE TRIGGER trg BEFORE INSERT ON t "
                + "FOR EACH ROW BEGIN NULL; END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one trigger");
    }

    @Test
    public void externalFunctionUsingCIsOneStatement() {
        String sqlText = "CREATE OR REPLACE FUNCTION MY_CONCAT(A VARCHAR, B VARCHAR)\n"
                + "RETURN VARCHAR\n"
                + "EXTERNAL 'd:\\xx\\tt\\newp.dll' C_CONCAT USING C;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "external function type");
        Assert.assertTrue(sql.getSqlEnd(), "external function ends after slash");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one external function");
    }

    @Test
    public void externalFunctionUsingCsAndJavaAreOneStatement() {
        String csSql = "CREATE OR REPLACE FUNCTION MY_CONCAT(A VARCHAR, B VARCHAR)\n"
                + "RETURN VARCHAR\n"
                + "EXTERNAL '/mnt/libtest.so' C_CONCAT USING CS;\n"
                + "/";
        Assert.assertEquals(1, parser.countExecutableStatements(csSql), "one USING CS function");

        String javaSql = "CREATE OR REPLACE FUNCTION MY_chr(s varchar)\n"
                + "RETURN varchar\n"
                + "EXTERNAL '..\\dmdbms\\bin\\external_jar\\test.jar' \"com.test.package1.test.testStr\" USING java;\n"
                + "/";
        Assert.assertEquals(1, parser.countExecutableStatements(javaSql), "one USING java function");
    }

    @Test
    public void externalFunctionDoesNotMergeWithNextStatement() {
        String sqlText = "CREATE OR REPLACE FUNCTION MY_CONCAT(A VARCHAR, B VARCHAR)\n"
                + "RETURN VARCHAR\n"
                + "EXTERNAL 'd:\\xx\\tt\\newp.dll' C_CONCAT USING C;\n"
                + "/\n"
                + "SELECT 1;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "external function plus select");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "script is not single statement");
    }

    @Test
    public void packageBodyWithEncryptionAndNamedEndIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PACKAGE BODY pkg WITH ENCRYPTION AS\n"
                + "  FUNCTION f1 RETURN NUMBER IS BEGIN RETURN 1; END;\n"
                + "  PROCEDURE p1(x NUMBER) IS BEGIN NULL; END;\n"
                + "END pkg;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "package body type");
        Assert.assertTrue(sql.getSqlEnd(), "package body ends at END pkg;");
        Assert.assertEquals("pkg", sql.getBlockName(), "package body block name");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one package body");
    }

    @Test
    public void packageSpecificationFromDmDocsIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PACKAGE pkg AS\n"
                + "  FUNCTION f1(x INT) RETURN INT;\n"
                + "  PROCEDURE p1(x INT);\n"
                + "END pkg;\n"
                + "/";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one package specification");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "package specification is single statement");
    }

    @Test
    public void procedureWithNamedEndIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PROCEDURE p(x INT) AS\n"
                + "BEGIN\n"
                + "  NULL;\n"
                + "END p;\n"
                + "/";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("p", sql.getBlockName(), "procedure block name");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at END p;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
    }
}
