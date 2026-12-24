package com.dbboys.core;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class TransactionSqlSupportTest {

    @Test
    public void commitDetectionHandlesCommentsAndWorkVariants() {
        Assert.assertTrue(TransactionSqlSupport.isCommit("commit"), "plain commit");
        Assert.assertTrue(TransactionSqlSupport.isCommit("  COMMIT WORK;\n"), "commit work");
        Assert.assertTrue(TransactionSqlSupport.isCommit("-- hint\n/* block */ COMMIT AND CHAIN;"),
                "leading comments before commit");
        Assert.assertFalse(TransactionSqlSupport.isCommit("commit_work"), "identifier prefix is not commit");
        Assert.assertFalse(TransactionSqlSupport.isCommit("commit_something"), "commit prefix in identifier");
    }

    @Test
    public void rollbackToSavepointKeepsTransactionOpen() {
        Assert.assertTrue(TransactionSqlSupport.isTransactionEndingRollback("ROLLBACK"),
                "plain rollback ends transaction");
        Assert.assertTrue(TransactionSqlSupport.isTransactionEndingRollback("/* c */ rollback work;"),
                "rollback work ends transaction");
        Assert.assertFalse(TransactionSqlSupport.isTransactionEndingRollback("ROLLBACK TO SAVEPOINT sp1"),
                "rollback to savepoint keeps transaction open");
        Assert.assertFalse(TransactionSqlSupport.isTransactionEndingRollback("rollback work to sp1"),
                "rollback work to savepoint keeps transaction open");
        Assert.assertFalse(TransactionSqlSupport.isTransactionEndingRollback("ROLLBACK_TRANSACTION"),
                "rollback identifier prefix is not rollback");
    }

    @Test
    public void transactionBeginDoesNotMatchPlSqlBlocks() {
        Assert.assertTrue(TransactionSqlSupport.isTransactionBegin("begin"), "bare begin");
        Assert.assertTrue(TransactionSqlSupport.isTransactionBegin("BEGIN WORK;"), "begin work");
        Assert.assertTrue(TransactionSqlSupport.isTransactionBegin("START TRANSACTION READ WRITE"),
                "start transaction with options");
        Assert.assertFalse(TransactionSqlSupport.isTransactionBegin("BEGIN UPDATE t SET a=1; END;"),
                "anonymous pl/sql block is not transaction begin");
        Assert.assertFalse(TransactionSqlSupport.isTransactionBegin("BEGIN TRANSACTIONAL;"),
                "begin transactional identifier is not transaction begin");
    }

    @Test
    public void ddlClassificationCoversKeywordsBoundariesAndComments() {
        Assert.assertTrue(TransactionSqlSupport.isDdl("/* lead */ -- line\n ALTER TABLE t ADD c INT"),
                "alter with leading comments");
        Assert.assertTrue(TransactionSqlSupport.isDdl("RENAME TABLE a TO b"), "rename table");
        Assert.assertTrue(TransactionSqlSupport.isDdl("COMMENT ON TABLE t IS 'x'"), "comment on");
        Assert.assertTrue(TransactionSqlSupport.isDdl("GRANT SELECT ON t TO u"), "grant");
        Assert.assertTrue(TransactionSqlSupport.isDdl("REVOKE SELECT ON t FROM u"), "revoke");
        Assert.assertFalse(TransactionSqlSupport.isDdl("SELECT 'create' FROM dual"), "select is not ddl");
        Assert.assertFalse(TransactionSqlSupport.isDdl("INSERT INTO create_log VALUES (1)"),
                "insert is not ddl even with table named create_log");
    }

    @Test
    public void manualCommitOnTransactionalDdlDialectKeepsDdlPending() {
        String pending = TransactionSqlSupport.nextPendingSql(
                false, false, "", "INSERT INTO t VALUES (1)");
        Assert.assertEquals("INSERT INTO t VALUES (1);\n", pending, "manual insert pending");
        pending = TransactionSqlSupport.nextPendingSql(
                false, false, pending, "CREATE TABLE t2 (id INT)");
        Assert.assertEquals("INSERT INTO t VALUES (1);\nCREATE TABLE t2 (id INT);\n", pending,
                "pg-style ddl stays pending and can be rolled back");
        String afterSavepointRollback = TransactionSqlSupport.nextPendingSql(
                false, false, pending, "ROLLBACK TO SAVEPOINT sp");
        Assert.assertTrue(afterSavepointRollback.contains("ROLLBACK TO SAVEPOINT sp"),
                "rollback to savepoint does not clear pending sql");
        Assert.assertEquals("", TransactionSqlSupport.nextPendingSql(
                        false, false, afterSavepointRollback, "ROLLBACK"),
                "full rollback clears pending sql");
    }

    @Test
    public void manualCommitOnImplicitCommitDdlDialectClearsPendingOnlyWhenDdlTracked() {
        String pending = "UPDATE t SET a = 1;\n";
        Assert.assertEquals("", TransactionSqlSupport.nextPendingSql(
                        false, true, pending, "TRUNCATE TABLE t"),
                "successful truncate on oracle/mysql commits prior transaction");
        Assert.assertEquals(pending + "TRUNCATE TABLE t;\n", TransactionSqlSupport.nextPendingSql(
                        false, false, pending, "TRUNCATE TABLE t"),
                "truncate on transactional-ddl database does not clear pending transaction");
    }

    @Test
    public void autoCommitModeTracksExplicitBeginAndClearsOnDdlOrCommit() {
        String pending = TransactionSqlSupport.nextPendingSql(
                true, true, "", "START TRANSACTION");
        Assert.assertEquals("START TRANSACTION;\n", pending, "explicit begin tracked in auto commit");
        pending = TransactionSqlSupport.nextPendingSql(
                true, true, pending, "UPDATE t SET a = 2");
        Assert.assertEquals("START TRANSACTION;\nUPDATE t SET a = 2;\n", pending,
                "dml appended inside explicit transaction");
        Assert.assertEquals("", TransactionSqlSupport.nextPendingSql(
                        true, true, pending, "ALTER TABLE x ADD c INT"),
                "auto-commit ddl ends explicit transaction in mysql/oracle");
        Assert.assertEquals("", TransactionSqlSupport.nextPendingSql(
                        true, true, pending, "COMMIT"),
                "commit clears explicit transaction");
    }
}
