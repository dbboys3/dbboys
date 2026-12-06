package com.dbboys.dialect.sqlite;

import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * SQLite parsing: plain statements terminated by semicolons.
 */
public class SqliteSqlParserTest {

    private SqliteSqlParser parser;

    public void setUp() {
        parser = new SqliteSqlParser();
    }

    @Test
    public void selectEndsImmediately() {
        Sql sql = parser.modifySql(new Sql(), "SELECT 1");
        Assert.assertTrue(sql.getSqlEnd(), "SELECT ends immediately");
        Assert.assertEquals("SELECT", sql.getSqlType(), "SELECT type");
    }

    @Test
    public void createTableIsOneStatement() {
        String sqlText = "CREATE TABLE t (a TEXT, b TEXT);";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one CREATE TABLE");
    }

    @Test
    public void triggerIsOneStatement() {
        String sqlText = "CREATE TRIGGER trg AFTER INSERT ON t BEGIN SELECT 1; END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one trigger");
    }

    @Test
    public void multipleStatementsCount() {
        String sqlText = "CREATE TABLE a (id INT);\nINSERT INTO a VALUES (1);\nSELECT * FROM a;";
        Assert.assertEquals(3, parser.countExecutableStatements(sqlText), "three statements");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "not single statement");
    }

    @Test
    public void commentsAreIgnored() {
        String sqlText = "-- header\nSELECT 1; /* tail */";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one statement");
    }

    @Test
    public void documentedUpdateTriggerIsOneStatement() {
        String sqlText = "CREATE TRIGGER update_customer_address UPDATE OF address ON customers\n"
                + "BEGIN\n"
                + "  UPDATE orders SET address = new.address WHERE customer_name = old.name;\n"
                + "END;";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertEquals("MULTI_LINE_SQL", sql.getSqlType(), "trigger type");
        Assert.assertTrue(sql.getSqlEnd(), "trigger ends at END;");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one trigger");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void documentedInsteadOfTriggerOnViewIsOneStatement() {
        String sqlText = "CREATE TRIGGER cust_addr_chng\n"
                + "INSTEAD OF UPDATE OF cust_addr ON customer_address\n"
                + "BEGIN\n"
                + "  UPDATE customer SET cust_addr=NEW.cust_addr\n"
                + "   WHERE cust_id=NEW.cust_id;\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one INSTEAD OF trigger on a view");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void tempTriggerWithSchemaQualifiedTableIsOneStatement() {
        String sqlText = "CREATE TEMP TRIGGER ex1 AFTER INSERT ON main.tab1\n"
                + "BEGIN\n"
                + "  INSERT INTO log_tab VALUES (new.id);\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one TEMP trigger on schema-qualified table");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void multiActionTriggerIsOneStatement() {
        String sqlText = "CREATE TRIGGER multi AFTER INSERT ON t\n"
                + "BEGIN\n"
                + "  INSERT INTO log_tab VALUES (new.id);\n"
                + "  UPDATE t2 SET touched = CURRENT_TIMESTAMP;\n"
                + "  SELECT RAISE(ABORT, 'too many rows');\n"
                + "END;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText),
                "one trigger with multiple BEGIN...END statements");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "trigger is single statement");
    }

    @Test
    public void documentedCreateTableWithConstraintsIsOneStatement() {
        String sqlText = "CREATE TABLE customer(\n"
                + "  cust_id INTEGER PRIMARY KEY,\n"
                + "  cust_name TEXT NOT NULL,\n"
                + "  cust_addr TEXT UNIQUE,\n"
                + "  CHECK (length(cust_name) > 0)\n"
                + ");";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one CREATE TABLE");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "CREATE TABLE is single statement");
    }

    @Test
    public void createTableAsSelectIsOneStatement() {
        String sqlText = "CREATE TABLE backup AS SELECT * FROM customer;";
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one CREATE TABLE AS SELECT");
        Assert.assertTrue(parser.isSingleStatement(sqlText), "statement is single");
    }

    @Test
    public void documentedViewAndIndexAreOneStatementEach() {
        String sqlText = "CREATE VIEW customer_address AS\n"
                + "  SELECT cust_id, cust_addr FROM customer;\n"
                + "CREATE INDEX cust_addr_idx ON customer(cust_addr);\n"
                + "CREATE INDEX partial_idx ON customer(cust_name) WHERE cust_addr IS NOT NULL;";
        Assert.assertEquals(3, parser.countExecutableStatements(sqlText),
                "view plus two indexes");
        Assert.assertFalse(parser.isSingleStatement(sqlText), "script is not single statement");
    }
}
