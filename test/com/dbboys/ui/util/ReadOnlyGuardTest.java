package com.dbboys.ui.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class ReadOnlyGuardTest {

    @Test
    public void allowsCommonReadQueries() {
        Assert.assertTrue(ReadOnlyGuard.isReadOnlySql("SELECT * FROM t"), "plain select allowed");
        Assert.assertTrue(ReadOnlyGuard.isReadOnlySql("SELECT 'for update' FROM t"),
                "for update inside string literal does not trigger lock block");
        Assert.assertTrue(ReadOnlyGuard.isReadOnlySql("WITH \"update\" AS (SELECT 1) SELECT * FROM \"update\""),
                "quoted identifier matching keyword in WITH allowed");
        Assert.assertTrue(ReadOnlyGuard.isReadOnlySql("EXPLAIN SELECT * FROM t"), "explain select allowed");
        Assert.assertTrue(ReadOnlyGuard.isReadOnlySql("EXPLAIN (FORMAT JSON) SELECT * FROM t"),
                "explain with format options allowed");
        Assert.assertTrue(ReadOnlyGuard.isReadOnlySql("EXPLAIN ANALYZE SELECT * FROM t"),
                "explain analyze select allowed");
        Assert.assertTrue(ReadOnlyGuard.isReadOnlySql("SHOW variables"), "show allowed");
        Assert.assertTrue(ReadOnlyGuard.isReadOnlySql("DESC t"), "desc allowed");
        Assert.assertTrue(ReadOnlyGuard.isReadOnlySql("DESCRIBE t"), "describe allowed");
        Assert.assertTrue(ReadOnlyGuard.isReadOnlySql("VALUES (1), (2)"), "values allowed");
    }

    @Test
    public void blocksLockingAndFileExportAndWrites() {
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("SELECT * FROM t FOR UPDATE"), "for update blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("SELECT * FROM t FOR NO KEY UPDATE"),
                "postgres for no key update blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("SELECT * FROM t FOR SHARE"), "for share blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("SELECT * FROM t LOCK IN SHARE MODE"),
                "lock in share mode blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("WITH a AS (SELECT 1) SELECT * FROM a FOR UPDATE"),
                "for update after WITH blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("SELECT * INTO OUTFILE '/tmp/x' FROM t"),
                "into outfile blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("SELECT * INTO DUMPFILE '/tmp/x' FROM t"),
                "into dumpfile blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("EXPLAIN DELETE FROM t"), "explain delete blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("EXPLAIN INSERT INTO t VALUES (1)"),
                "explain insert blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("EXPLAIN SELECT * FROM t FOR UPDATE"),
                "explain for update blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("UPDATE t SET a=1"), "update blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("CALL p()"), "call blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql("WITH a AS (DELETE FROM t RETURNING *) SELECT * FROM a"),
                "with write blocked");
        Assert.assertFalse(ReadOnlyGuard.isReadOnlySql(null), "null sql not allowed");
    }
}
