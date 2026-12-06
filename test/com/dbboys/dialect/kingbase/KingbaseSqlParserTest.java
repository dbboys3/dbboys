package com.dbboys.dialect.kingbase;

import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * KingbaseES SQL parsing. KingbaseES is PostgreSQL-compatible, so the parser
 * inherits the PostgreSqlFamily behavior; these tests pin that parity down:
 * dollar-quoted bodies, DO blocks, plpgsql functions/procedures, triggers,
 * rules, and LANGUAGE SQL BEGIN ATOMIC bodies must stay single statements.
 */
public class KingbaseSqlParserTest {

    private KingbaseSqlParser parser;

    public void setUp() {
        parser = new KingbaseSqlParser();
    }

    @Test
    public void doDollarQuoteBlockIsOneStatement() {
        String sqlText = "DO $$ BEGIN RAISE NOTICE 'x'; END $$;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("CALL_BLOCK", sql.getSqlType(), "DO block type");
        Assert.assertTrue(sql.getSqlEnd(), "DO block ends at $$;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one DO block");
    }

    @Test
    public void doTaggedDollarBlockIsOneStatement() {
        String sqlText = "DO $body$ BEGIN RAISE NOTICE 'x'; END $body$;";
        Assert.assertEquals("CALL_BLOCK", parser.modifySql(new Sql(), sqlText).getSqlType(),
                "tagged DO block type");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one tagged DO block");
    }

    @Test
    public void plpgsqlFunctionWithDollarQuotedBodyIsOneStatement() {
        String sqlText = "CREATE FUNCTION f() RETURNS integer AS $$\n"
                + "BEGIN\n"
                + "  PERFORM 1;\n"
                + "  PERFORM 2;\n"
                + "  RETURN 1;\n"
                + "END;\n"
                + "$$ LANGUAGE plpgsql;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at $$ LANGUAGE");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "internal semicolons stay inside dollar quote");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "function is single statement");
    }

    @Test
    public void plpgsqlProcedureWithDollarQuotedBodyIsOneStatement() {
        String sqlText = "CREATE PROCEDURE p(a int) LANGUAGE plpgsql AS $proc$\n"
                + "BEGIN\n"
                + "  INSERT INTO t VALUES (a);\n"
                + "  INSERT INTO t2 VALUES (a);\n"
                + "END;\n"
                + "$proc$;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one plpgsql procedure");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void singleQuotedBodyStillCountsAsOneStatement() {
        String sqlText = "CREATE FUNCTION f() RETURNS integer AS 'SELECT 1' LANGUAGE plpgsql;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "single-quoted body");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "single-quoted body is one statement");
    }

    @Test
    public void sqlStandardBodyBeginAtomicIsOneStatement() {
        String sqlText = "CREATE PROCEDURE p(a int) LANGUAGE SQL\n"
                + "BEGIN ATOMIC\n"
                + "  INSERT INTO t VALUES (a);\n"
                + "  INSERT INTO t2 VALUES (a);\n"
                + "END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "procedure type");
        Assert.assertTrue(sql.getSqlEnd(), "procedure ends at END;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one LANGUAGE SQL procedure with BEGIN ATOMIC");
    }

    @Test
    public void executeFunctionTriggerIsPlainSingleStatement() {
        String sqlText = "CREATE TRIGGER check_update\n"
                + "  BEFORE UPDATE ON accounts\n"
                + "  FOR EACH ROW\n"
                + "  WHEN (OLD.balance IS DISTINCT FROM NEW.balance)\n"
                + "  EXECUTE FUNCTION check_account_update();";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertTrue(sql.getSqlEnd(), "trigger ends immediately");
        Assert.assertEquals("", sql.getSqlType(), "EXECUTE FUNCTION trigger is plain statement");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one trigger");
    }

    @Test
    public void beginEndTriggerIsOneMultiLineStatement() {
        String sqlText = "CREATE TRIGGER trg BEFORE INSERT ON t "
                + "FOR EACH ROW BEGIN NEW.x = 1; END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "BEGIN...END trigger type");
        Assert.assertTrue(sql.getSqlEnd(), "trigger ends at END;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one trigger");
    }

    @Test
    public void multiActionRuleIsOneStatement() {
        String sqlText = "CREATE RULE multi AS ON UPDATE TO mytable DO INSTEAD\n"
                + "(\n"
                + "  INSERT INTO t1 VALUES (1);\n"
                + "  INSERT INTO t2 VALUES (2);\n"
                + ");";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one rule with multiple parenthesized actions");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "rule is single statement");
    }

    @Test
    public void createTypeEnumCountsAsOneStatement() {
        String sqlText = "CREATE TYPE mood AS ENUM ('sad', 'ok');";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "CREATE TYPE ENUM");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "CREATE TYPE ENUM is single statement");
    }

    @Test
    public void scriptWithFunctionAndSelectCountsTwo() {
        String sqlText = "CREATE FUNCTION f() RETURNS integer AS $$ BEGIN RETURN 1; END; $$ LANGUAGE plpgsql;\n"
                + "SELECT f();";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText), "function plus select");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "script is not single statement");
    }

    @Test
    public void dollarQuotedBodyProtectsSemicolonsAcrossStatements() {
        String sqlText = "CREATE FUNCTION f() RETURNS void AS $fn$\n"
                + "BEGIN\n"
                + "  PERFORM 1;\n"
                + "END;\n"
                + "$fn$ LANGUAGE plpgsql;\n"
                + "CREATE FUNCTION g() RETURNS void AS $fn$\n"
                + "BEGIN\n"
                + "  PERFORM 2;\n"
                + "END;\n"
                + "$fn$ LANGUAGE plpgsql;";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText),
                "two functions, semicolons inside bodies not split");
    }

    @Test
    public void lowerAndMixedCaseKeywordsAreParsed() {
        String sqlText = "create function f() returns integer as $$\n"
                + "begin\n"
                + "  return 1;\n"
                + "end;\n"
                + "$$ language plpgsql;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "lowercase function is one statement");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "lowercase function is single");
    }
}
