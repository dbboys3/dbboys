package com.dbboys.dialect.postgresql;

import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * PostgreSQL parsing: dollar-quoted bodies, DO blocks, LANGUAGE plpgsql, and
 * EXECUTE FUNCTION triggers.
 */
public class PostgresqlSqlParserTest {

    private PostgresqlSqlParser parser;

    public void setUp() {
        parser = new PostgresqlSqlParser();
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
    public void functionWithDollarQuotedBodyIsOneStatement() {
        String sqlText = "CREATE FUNCTION f() RETURNS integer AS $$\n"
                + "BEGIN\n"
                + "  RETURN 1;\n"
                + "END;\n"
                + "$$ LANGUAGE plpgsql;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at $$ LANGUAGE");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one function");
    }

    @Test
    public void dollarQuotedBodyProtectsInternalSemicolons() {
        String sqlText = "CREATE FUNCTION f() RETURNS integer AS $fn$\n"
                + "BEGIN\n"
                + "  PERFORM 1;\n"
                + "  PERFORM 2;\n"
                + "  RETURN 1;\n"
                + "END;\n"
                + "$fn$ LANGUAGE plpgsql;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "internal semicolons stay inside dollar quote");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "function is single statement");
    }

    @Test
    public void singleQuotedBodyStillCountsAsOneStatement() {
        String sqlText = "CREATE FUNCTION f() RETURNS integer AS 'SELECT 1' LANGUAGE plpgsql;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "single-quoted body");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "single-quoted body is one statement");
    }

    @Test
    public void executeFunctionTriggerIsPlainSingleStatement() {
        String sqlText = "CREATE TRIGGER trg AFTER INSERT ON t "
                + "FOR EACH ROW EXECUTE FUNCTION audit_func();";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertTrue(sql.getSqlEnd(), "EXECUTE FUNCTION trigger ends immediately");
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
    public void scriptWithFunctionAndSelectCountsTwo() {
        String sqlText = "CREATE FUNCTION f() RETURNS integer AS $$ BEGIN RETURN 1; END; $$ LANGUAGE plpgsql;\n"
                + "SELECT f();";
        Assert.assertEquals(2, parser.countExecutableStatements(sqlText), "function plus select");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "script is not single statement");
    }

    @Test
    public void createTypeEnumCountsAsOneStatement() {
        String sqlText = "CREATE TYPE mood AS ENUM ('sad', 'ok');";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "CREATE TYPE ENUM");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "CREATE TYPE ENUM is single statement");
    }

    @Test
    public void documentedDoBlockFromDocsIsOneStatement() {
        String sqlText = "DO $$DECLARE r record;\n"
                + "BEGIN\n"
                + "  FOR r IN SELECT table_schema, table_name FROM information_schema.tables\n"
                + "           WHERE table_type = 'VIEW' AND table_schema = 'public'\n"
                + "  LOOP\n"
                + "    EXECUTE 'GRANT ALL ON ' || quote_ident(r.table_schema) || '.'\n"
                + "            || quote_ident(r.table_name) || ' TO webuser';\n"
                + "  END LOOP;\n"
                + "END$$;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("CALL_BLOCK", sql.getSqlType(), "DO block type");
        Assert.assertTrue(sql.getSqlEnd(), "DO block ends at $$;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one DO block");
    }

    @Test
    public void sqlStandardProcedureBodyIsOneStatement() {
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
        Assert.assertTrue(parser.isSingleStatement(sqlText), "procedure is single statement");
    }

    @Test
    public void sqlStandardFunctionBodyWithOutParamsIsOneStatement() {
        String sqlText = "CREATE FUNCTION f(a int, OUT b int) LANGUAGE SQL\n"
                + "BEGIN ATOMIC\n"
                + "  INSERT INTO t VALUES (a);\n"
                + "  SELECT a INTO b;\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one LANGUAGE SQL function with OUT parameter");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "function is single statement");
    }

    @Test
    public void functionReturnsTableIsOneStatement() {
        String sqlText = "CREATE FUNCTION dup(int) RETURNS TABLE(f1 int, f2 text) AS $$\n"
                + "  SELECT $1, CAST('foo' AS text)\n"
                + "$$ LANGUAGE SQL;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at $$ LANGUAGE SQL");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one function");
    }

    @Test
    public void triggerWhenOldNewFromDocsIsOneStatement() {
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
    public void createOrReplaceTriggerUpdateOfFromDocsIsOneStatement() {
        String sqlText = "CREATE OR REPLACE TRIGGER check_update\n"
                + "  BEFORE UPDATE OF balance ON accounts\n"
                + "  FOR EACH ROW\n"
                + "  EXECUTE FUNCTION check_account_update();";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one CREATE OR REPLACE TRIGGER");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void insteadOfTriggerOnViewFromDocsIsOneStatement() {
        String sqlText = "CREATE TRIGGER view_insert\n"
                + "  INSTEAD OF INSERT ON my_view\n"
                + "  FOR EACH ROW\n"
                + "  EXECUTE FUNCTION view_insert_row();";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one INSTEAD OF trigger on a view");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void triggerWithTransitionTablesIsOneStatement() {
        String sqlText = "CREATE TRIGGER log_after_insert\n"
                + "  AFTER INSERT ON t\n"
                + "  REFERENCING OLD TABLE AS old_rows NEW TABLE AS new_rows\n"
                + "  FOR EACH STATEMENT\n"
                + "  EXECUTE FUNCTION log_transition_tables();";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one trigger with transition tables");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void createRuleFromDocsIsOneStatement() {
        String notifySql = "CREATE RULE notify_me AS ON UPDATE TO mytable DO ALSO NOTIFY mytable;";
        Assert.assertEquals(1, parser.countExecutableStatements(notifySql), "one NOTIFY rule");

        String viewSql = "CREATE RULE \"_RETURN\" AS\n"
                + "  ON SELECT TO t1\n"
                + "  DO INSTEAD\n"
                + "    SELECT * FROM t2;";
        Assert.assertEquals(1, parser.countExecutableStatements(viewSql), "one view rule");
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
}
