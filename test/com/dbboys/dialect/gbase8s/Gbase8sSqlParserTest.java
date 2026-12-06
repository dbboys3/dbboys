package com.dbboys.dialect.gbase8s;

import com.dbboys.core.DatabasePlatforms;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.dialect.common.InformixFamilySqlParser;
import com.dbboys.dialect.oracle.OracleDialect;
import com.dbboys.dialect.oracle.OracleSqlParser;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.Connect;
import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * GBase 8S parsing: Informix SPL routines plus SQLMODE switching.
 */
public class Gbase8sSqlParserTest {

    private Gbase8sSqlParser parser;

    public void setUp() {
        parser = new Gbase8sSqlParser();
    }

    @Test
    public void sqlmodeIsCapturedOnNewStatement() {
        Sql sql = parser.modifySql(new Sql(), "SET ENVIRONMENT SQLMODE 'oracle'");
        Assert.assertEquals("oracle", sql.getSqlmode(), "oracle sqlmode");

        Sql sql2 = parser.modifySql(new Sql(), "SET ENVIRONMENT SQLMODE \"mysql\"");
        Assert.assertEquals("mysql", sql2.getSqlmode(), "mysql sqlmode with double quotes");
    }

    @Test
    public void modeSwitchScriptStillCountsStatements() {
        String sqlText = "SET ENVIRONMENT SQLMODE 'gbase';\n"
                + "SELECT 1;\n"
                + "SET ENVIRONMENT SQLMODE 'oracle';\n"
                + "SELECT 2;";
        Assert.assertEquals(4, parser.countExecutableStatements(sqlText), "four statements");
    }

    @Test
    public void createProcedureEndProcedureIsOneStatement() {
        String sqlText = "CREATE PROCEDURE p() AS BEGIN LET x = 1; END PROCEDURE;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one procedure");
    }

    @Test
    public void packageBodyIsOneStatement() {
        String sqlText = "CREATE OR REPLACE PACKAGE BODY pkg AS\n"
                + "  PROCEDURE p1 IS BEGIN NULL; END;\n"
                + "END;\n"
                + "/";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one package body");
        Assert.assertFalse(parser.hasMoreThanOneStatement(sqlText), "no extra END tokens");
    }

    @Test
    public void splProcedureWithForeachAndCaseIsOneStatement() {
        String sqlText = "CREATE PROCEDURE gbase_foreach()\n"
                + "DEFINE i, grade INT;\n"
                + "FOREACH SELECT c1 INTO i FROM tab ORDER BY 1\n"
                + "  CASE i\n"
                + "    WHEN 1 THEN LET grade = 1;\n"
                + "    ELSE LET grade = 0;\n"
                + "  END CASE;\n"
                + "  INSERT INTO tab2 VALUES (i, grade);\n"
                + "END FOREACH\n"
                + "END PROCEDURE;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one SPL procedure with FOREACH and CASE");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void multiActionTriggerIsOneStatement() {
        String sqlText = "CREATE TRIGGER multi_act\n"
                + "INSERT ON t REFERENCING NEW AS n\n"
                + "FOR EACH ROW\n"
                + "(\n"
                + "  INSERT INTO log_tab VALUES (n.id);\n"
                + "  UPDATE t SET touched = CURRENT;\n"
                + ");";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one GBase trigger with multiple actions");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void triggerWithWhenAndOldNewIsOneStatement() {
        String sqlText = "CREATE TRIGGER up_price\n"
                + "UPDATE OF unit_price ON stock\n"
                + "REFERENCING OLD AS pre NEW AS post\n"
                + "FOR EACH ROW WHEN(post.unit_price > pre.unit_price * 2)\n"
                + "(INSERT INTO warn_tab VALUES(pre.stock_num, pre.unit_price, post.unit_price));";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one GBase UPDATE trigger with WHEN");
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
    public void modeSwitchScriptWithRoutinesCountsAllStatements() {
        String sqlText = "SET ENVIRONMENT SQLMODE 'gbase';\n"
                + "CREATE PROCEDURE p() AS BEGIN LET x = 1; END PROCEDURE;\n"
                + "SET ENVIRONMENT SQLMODE 'oracle';\n"
                + "CREATE OR REPLACE PROCEDURE p2 IS BEGIN NULL; END;";
        Assert.assertEquals(4, parser.countExecutableStatements(sqlText),
                "two mode switches plus two routines");
    }

    /**
     * Mirrors the DatabaseService import loop: after SET ENVIRONMENT SQLMODE
     * executes, subsequent statements are parsed with the switched mode's parser.
     */
    @Test
    public void importStyleLoopSwitchesParserAfterModeChange() {
        DatabasePlatforms platforms = new DatabasePlatforms();
        platforms.register(new Gbase8sDialect());
        platforms.register(new OracleDialect());
        Connect connect = new Connect();
        connect.setDbtype("GBASE 8S");

        String script = "create table t1 (id int);\n"
                + "SET ENVIRONMENT SQLMODE 'oracle';\n"
                + "CREATE OR REPLACE PROCEDURE p2 IS BEGIN NULL; END;\n"
                + "/\n"
                + "select 2;";

        SqlParser activeParser = platforms.requirePlatform(connect).parser();
        String activeSqlMode = null;
        List<String> statements = new ArrayList<>();
        Sql currentSql = new Sql();
        for (SqlParserUtil.Segment segment : SqlParserUtil.split(script)) {
            String chunk = segment.getText();
            while (chunk != null && !chunk.isBlank()) {
                currentSql = activeParser.modifySql(currentSql, chunk);
                if (!currentSql.getSqlEnd()) {
                    break;
                }
                String statement = currentSql.getSqlstr();
                if (SqlParserUtil.isExecutableStatement(statement)) {
                    statements.add(statement.trim());
                    String detected = InformixFamilySqlParser.detectGbaseSqlmodeChange(statement);
                    if (detected != null && !detected.equalsIgnoreCase(activeSqlMode)) {
                        activeSqlMode = detected;
                        activeParser = SqlParserSelector.resolve(platforms, connect, detected);
                    }
                }
                chunk = currentSql.getSqlRemainder();
                currentSql = new Sql();
            }
        }
        if (SqlParserUtil.isExecutableStatement(currentSql.getSqlstr())) {
            statements.add(currentSql.getSqlstr().trim());
        }

        Assert.assertTrue(activeParser instanceof OracleSqlParser, "parser switched to oracle mode");
        Assert.assertEquals(4, statements.size(), "four statements parsed");
        Assert.assertTrue(statements.get(2).toLowerCase().startsWith("create or replace procedure"),
                "oracle procedure parsed as one statement");
        Assert.assertTrue(statements.get(3).toLowerCase().startsWith("select"),
                "trailing select after slash terminator");
    }
}
