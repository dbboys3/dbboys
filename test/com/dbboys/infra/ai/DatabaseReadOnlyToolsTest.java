package com.dbboys.infra.ai;

import com.dbboys.core.DefaultSqlParser;
import com.dbboys.core.SqlParser;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class DatabaseReadOnlyToolsTest {
    private final SqlParser parser = new DefaultSqlParser();

    @Test
    public void allowsPlainSelectAndReadOnlyWith() {
        Assert.assertTrue(DatabaseReadOnlyTools.isAllowedReadOnlySql("SELECT * FROM t LIMIT 10", parser),
                "plain select allowed");
        Assert.assertTrue(DatabaseReadOnlyTools.isAllowedReadOnlySql(
                "WITH x AS (SELECT a FROM t) SELECT * FROM x", parser), "read-only CTE allowed");
        Assert.assertTrue(DatabaseReadOnlyTools.isAllowedReadOnlySql("select 1;", parser),
                "trailing semicolon still single statement");
    }

    @Test
    public void rejectsWritesMultiStatementsForUpdateAndFileExport() {
        Assert.assertFalse(DatabaseReadOnlyTools.isAllowedReadOnlySql("DELETE FROM t", parser), "delete blocked");
        Assert.assertFalse(DatabaseReadOnlyTools.isAllowedReadOnlySql("UPDATE t SET a=1", parser), "update blocked");
        Assert.assertFalse(DatabaseReadOnlyTools.isAllowedReadOnlySql("DROP TABLE t", parser), "drop blocked");
        Assert.assertFalse(DatabaseReadOnlyTools.isAllowedReadOnlySql(
                "WITH x AS (DELETE FROM t RETURNING a) SELECT * FROM x", parser), "cte mutation blocked");
        Assert.assertFalse(DatabaseReadOnlyTools.isAllowedReadOnlySql(
                "SELECT 1; DROP TABLE t", parser), "multiple statements blocked");
        Assert.assertFalse(DatabaseReadOnlyTools.isAllowedReadOnlySql(
                "SELECT * FROM t FOR UPDATE", parser), "for update locks blocked");
        Assert.assertFalse(DatabaseReadOnlyTools.isAllowedReadOnlySql(
                "SELECT * FROM t INTO OUTFILE '/tmp/x'", parser), "outfile export blocked");
        Assert.assertFalse(DatabaseReadOnlyTools.isAllowedReadOnlySql(null, parser), "null blocked");
    }
}
