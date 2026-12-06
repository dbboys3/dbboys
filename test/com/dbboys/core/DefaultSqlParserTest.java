package com.dbboys.core;

import com.dbboys.model.Sql;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * Tests for {@link DefaultSqlParser}: plain single-statement SQL parsing,
 * statement counting, and classification of SELECT/CALL/DATABASE statements.
 */
public class DefaultSqlParserTest {

    private SqlParser parser;

    public void setUp() {
        parser = new DefaultSqlParser();
    }

    @Test
    public void singleSelectEndsImmediately() {
        Sql sql = parser.modifySql(new Sql(), "SELECT * FROM users");
        Assert.assertTrue(sql.getSqlEnd(), "plain SELECT should end immediately");
        Assert.assertEquals("SELECT", sql.getSqlType(), "SELECT type");
        Assert.assertEquals("SELECT * FROM users", sql.getSqlstr(), "statement text");
    }

    @Test
    public void withClauseClassifiedAsSelect() {
        Sql sql = parser.modifySql(new Sql(), "WITH cte AS (SELECT 1) SELECT * FROM cte");
        Assert.assertTrue(sql.getSqlEnd(), "WITH query should end immediately");
        Assert.assertEquals("SELECT", sql.getSqlType(), "WITH query type");
    }

    @Test
    public void selectIntoClassifiedAsSelectInto() {
        Sql sql = parser.modifySql(new Sql(), "SELECT a INTO b FROM t");
        Assert.assertTrue(sql.getSqlEnd(), "SELECT INTO should end immediately");
        Assert.assertEquals("SELECT_INTO", sql.getSqlType(), "SELECT INTO type");
    }

    @Test
    public void callAndExecuteClassifiedAsCall() {
        Sql call = parser.modifySql(new Sql(), "CALL refresh_all()");
        Assert.assertEquals("CALL", call.getSqlType(), "CALL type");

        Sql execute = parser.modifySql(new Sql(), "EXECUTE proc(1)");
        Assert.assertEquals("CALL", execute.getSqlType(), "EXECUTE type");
    }

    @Test
    public void createTableIsPlainStatement() {
        Sql sql = parser.modifySql(new Sql(), "CREATE TABLE t (id INT)");
        Assert.assertTrue(sql.getSqlEnd(), "CREATE TABLE should end immediately");
        Assert.assertEquals("", sql.getSqlType(), "no special type for CREATE TABLE");
    }

    @Test
    public void databaseWordInsideColumnNameDoesNotTriggerDatabaseType() {
        String sqlText = "CREATE TABLE IF NOT EXISTS t_migration_task (\n"
                + "c_target_database VARCHAR(200));";
        Sql sql = parser.modifySql(new Sql(), sqlText);
        Assert.assertTrue(sql.getSqlEnd(), "CREATE TABLE should end immediately");
        Assert.assertEquals("", sql.getSqlType(), "column name containing database must not classify as DATABASE");
        Assert.assertEquals(1, parser.countExecutableStatements(sqlText), "one statement");
    }

    @Test
    public void createDatabaseClassifiedWithName() {
        Sql sql = parser.modifySql(new Sql(), "CREATE DATABASE AppDb");
        Assert.assertEquals("DATABASE appdb", sql.getSqlType(), "CREATE DATABASE type");
        Assert.assertTrue(sql.getSqlEnd(), "CREATE DATABASE ends immediately");
    }

    @Test
    public void dropDatabaseIsPlainExecutable() {
        Sql sql = parser.modifySql(new Sql(), "DROP DATABASE appdb");
        Assert.assertTrue(sql.getSqlEnd(), "DROP DATABASE ends immediately");
        Assert.assertEquals(1, parser.countExecutableStatements("DROP DATABASE appdb"),
                "DROP DATABASE counts as one statement");
    }

    @Test
    public void blankInputDoesNotEndStatement() {
        Sql sql = parser.modifySql(new Sql(), "   ");
        Assert.assertFalse(sql.getSqlEnd(), "blank input should not complete a statement");
        Assert.assertEquals("", sql.getSqlstr(), "blank input keeps empty text");
    }

    @Test
    public void commentOnlyIsNotExecutable() {
        String[] comments = {
                "-- line comment",
                "/* block comment */",
                "{ informix comment }",
                "\n\n",
                "/"
        };
        for (String comment : comments) {
            Assert.assertEquals(0, parser.countExecutableStatements(comment),
                    "comment-only text should not count: " + comment);
            Assert.assertFalse(SqlParserUtil.isExecutableStatement(comment),
                    "comment-only text should not be executable: " + comment);
        }
    }

    @Test
    public void multipleStatementsAreCounted() {
        String sql = "SELECT 1; SELECT 2; SELECT 3;";
        Assert.assertEquals(3, parser.countExecutableStatements(sql), "three statements");
        Assert.assertFalse(parser.isSingleStatement(sql), "not single statement");
        Assert.assertTrue(parser.hasMoreStatements("SELECT 2; SELECT 3;"), "remainder has statements");
    }

    @Test
    public void hasMoreThanOneStatementCountsRoutineTerminators() {
        // The implementation counts END-style terminators rather than plain
        // statements; this matches how SqlExecutionHelper uses it per segment.
        Assert.assertFalse(parser.hasMoreThanOneStatement("SELECT 1; SELECT 2;"),
                "plain statements are not counted as terminators");
        Assert.assertTrue(parser.hasMoreThanOneStatement("END;\nEND;"),
                "two END terminators are detected");
        Assert.assertFalse(parser.hasMoreThanOneStatement("END;"),
                "single END terminator is not more than one");
    }

    @Test
    public void statementsSeparatedByCommentsAndBlankLinesAreCounted() {
        String sql = "SELECT 1;\n-- comment\n\nSELECT 2; /* inline */\n";
        Assert.assertEquals(2, parser.countExecutableStatements(sql), "two statements around comments");
    }

    @Test
    public void singleStatementDetection() {
        Assert.assertTrue(parser.isSingleStatement("SELECT 1;"), "one statement is single");
        Assert.assertTrue(parser.isSingleStatement(""), "empty text is single");
        Assert.assertTrue(parser.isSingleStatement("SELECT 'a;b'"), "quoted semicolon does not split");
        Assert.assertFalse(parser.isSingleStatement("SELECT 1; SELECT 2"), "two statements are not single");
    }

    @Test
    public void lowercaseKeywordsAreRecognized() {
        Sql sql = parser.modifySql(new Sql(), "select * from t");
        Assert.assertEquals("SELECT", sql.getSqlType(), "lowercase select type");

        Sql call = parser.modifySql(new Sql(), "call p()");
        Assert.assertEquals("CALL", call.getSqlType(), "lowercase call type");
    }

    @Test
    public void countDoesNotIncludeTrailingSlashOrEmptyDelimiterOnlyText() {
        Assert.assertEquals(1, parser.countExecutableStatements("SELECT 1;\n/\n"), "slash line is not a statement");
        Assert.assertEquals(0, parser.countExecutableStatements("\n/\n"), "slash-only text is not a statement");
    }

}
