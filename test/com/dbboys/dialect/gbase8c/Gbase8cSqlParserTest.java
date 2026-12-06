package com.dbboys.dialect.gbase8c;

import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * GBase 8c SQL parsing: openGauss is PostgreSQL-compatible, so the parser
 * inherits the PostgreSqlFamily behavior; these tests pin down the parity
 * for dollar-quoted bodies, DO blocks, and triggers.
 */
public class Gbase8cSqlParserTest {

    private Gbase8cSqlParser parser;

    public void setUp() {
        parser = new Gbase8cSqlParser();
    }

    @Test
    public void plpgsqlFunctionWithDollarQuotedBodyIsOneStatement() {
        String sqlText = "CREATE FUNCTION f() RETURNS integer AS $$\n"
                + "BEGIN\n"
                + "  PERFORM 1;\n"
                + "  RETURN 1;\n"
                + "END;\n"
                + "$$ LANGUAGE plpgsql;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "function type");
        Assert.assertTrue(sql.getSqlEnd(), "function ends at $$ LANGUAGE");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one function");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "function is single statement");
    }

    @Test
    public void doBlockIsOneStatement() {
        String sqlText = "DO $$ BEGIN RAISE NOTICE 'x'; END $$;";
        Assert.assertEquals("CALL_BLOCK", parser.modifySql(new Sql(), sqlText).getSqlType(),
                "DO block type");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one DO block");
    }

    @Test
    public void executeFunctionTriggerIsOneStatement() {
        String sqlText = "CREATE TRIGGER trg AFTER INSERT ON t "
                + "FOR EACH ROW EXECUTE FUNCTION audit_func();";
        Assert.assertTrue(parser.modifySql(new Sql(), sqlText).getSqlEnd(),
                "EXECUTE FUNCTION trigger ends immediately");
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
    public void compositeTypeDoesNotConsumeFollowingStatements() {
        String sqlText = "CREATE TYPE \"public\".\"objecttab\" AS (\n"
                + "    \"ownname\" character varying(30),\n"
                + "    \"objname\" character varying(30)\n"
                + ");\n"
                + "CREATE SEQUENCE \"public\".\"seq\" START WITH 1;\n"
                + "CREATE TABLE \"public\".\"t\" (id numeric(19,0));";

        Assert.assertEquals(3, parser.countExecutableStatements(sqlText),
                "composite type, sequence, and table are separate statements");
        Assert.assertFalse(parser.isSingleStatement(sqlText),
                "composite type must not consume the import script");
    }
}
