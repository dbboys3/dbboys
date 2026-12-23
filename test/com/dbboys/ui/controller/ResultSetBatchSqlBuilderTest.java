package com.dbboys.ui.controller;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class ResultSetBatchSqlBuilderTest {

    private static ResultSetBatchSqlBuilder.RowData row(List<String> cells) {
        return new ResultSetBatchSqlBuilder.RowData(cells, null, Map.of());
    }

    private static ResultSetBatchSqlBuilder.RowData update(List<String> snap, List<String> cur) {
        return new ResultSetBatchSqlBuilder.RowData(cur, snap, Map.of());
    }

    @Test
    public void deleteBatchesRowsOnOneTemplate() throws Exception {
        List<ResultSetBatchSqlBuilder.RowData> deletes = List.of(
                row(List.of("r1", "1", "a")),
                row(List.of("r2", "2", "b")),
                row(List.of("r3", "3", "c")));
        List<ResultSetBatchSqlBuilder.StatementPlan> plans = ResultSetBatchSqlBuilder.buildPlans(
                "t_user", List.of("id", "name"), List.of(0), deletes, List.of(), List.of(), c -> c);
        Assert.assertEquals(1, plans.size(), "all deletes share one plan");
        ResultSetBatchSqlBuilder.StatementPlan p = plans.get(0);
        Assert.assertEquals("DELETE", p.kind, "kind DELETE");
        Assert.assertEquals("delete from t_user where id=?", p.sql, "delete uses simple pk=? template");
        Assert.assertTrue(p.batch, "delete uses addBatch");
        Assert.assertEquals(3, p.sourceRowCount, "source rows = 3");
        Assert.assertEquals(3, p.batches.size(), "one param list per row for addBatch");
        Assert.assertEquals("1", p.batches.get(0).get(0).value, "pk1 bound");
        Assert.assertEquals("2", p.batches.get(1).get(0).value, "pk2 bound");
        Assert.assertEquals("3", p.batches.get(2).get(0).value, "pk3 bound");
    }

    @Test
    public void deleteLargeAndCompositePkStayOneBatchPlan() throws Exception {
        List<ResultSetBatchSqlBuilder.RowData> many = new ArrayList<>();
        for (int i = 0; i < 10000; i++) {
            many.add(row(List.of("r" + i, String.valueOf(i))));
        }
        List<ResultSetBatchSqlBuilder.StatementPlan> plans = ResultSetBatchSqlBuilder.buildPlans(
                "t", List.of("id"), List.of(0), many, List.of(), List.of(), c -> c);
        Assert.assertEquals(1, plans.size(), "10000 single-pk deletes share one template plan");
        Assert.assertEquals("delete from t where id=?", plans.get(0).sql, "single pk delete sql");
        Assert.assertEquals(10000, plans.get(0).batches.size(), "all 10000 rows in batch list");

        List<ResultSetBatchSqlBuilder.RowData> composite = new ArrayList<>();
        for (int i = 0; i < 130; i++) {
            composite.add(row(List.of("r" + i, "a" + i, "b" + i)));
        }
        List<ResultSetBatchSqlBuilder.StatementPlan> cpPlans = ResultSetBatchSqlBuilder.buildPlans(
                "t2", List.of("k1", "k2", "v"), List.of(0, 1), composite, List.of(), List.of(), c -> c);
        Assert.assertEquals(1, cpPlans.size(), "composite pk also one batch plan");
        Assert.assertEquals("delete from t2 where k1=? and k2=?", cpPlans.get(0).sql, "composite pk delete sql");
        Assert.assertEquals(130, cpPlans.get(0).batches.size(), "130 batch entries");
        Assert.assertEquals(2, cpPlans.get(0).batches.get(0).size(), "two pk params per entry");
        Assert.assertEquals("a0", cpPlans.get(0).batches.get(0).get(0).value, "first pk bound");
        Assert.assertEquals("b0", cpPlans.get(0).batches.get(0).get(1).value, "second pk bound");
    }

    @Test
    public void updateGroupsByTemplateAndBindsSetThenPk() throws Exception {
        List<ResultSetBatchSqlBuilder.RowData> updates = List.of(
                update(List.of("r", "1", "oldA", "20"), List.of("r", "1", "newA", "20")),
                update(List.of("r", "2", "oldB", "20"), List.of("r", "2", "newB", "20")),
                update(List.of("r", "3", "same", "20"), List.of("r", "3", "same", "99")),
                update(List.of("r", "4", "same", "20"), List.of("r", "4", "same", "20")));
        List<ResultSetBatchSqlBuilder.StatementPlan> plans = ResultSetBatchSqlBuilder.buildPlans(
                "t_user", List.of("id", "name", "age"), List.of(0), List.of(), updates, List.of(), c -> c);
        Assert.assertEquals(2, plans.size(), "unchanged row skipped, two templates");
        ResultSetBatchSqlBuilder.StatementPlan first = plans.get(0);
        Assert.assertEquals("update t_user set name=? where id=?", first.sql, "first template sql");
        Assert.assertTrue(first.batch, "update uses batch");
        Assert.assertEquals(2, first.batches.size(), "two rows in first group");
        Assert.assertEquals("newA", first.batches.get(0).get(0).value, "set param first");
        Assert.assertEquals("1", first.batches.get(0).get(1).value, "snapshot pk in where");
        Assert.assertEquals("update t_user set age=? where id=?", plans.get(1).sql, "second template sql");
        Assert.assertEquals(1, plans.get(1).sourceRowCount, "second group one row");
    }

    @Test
    public void updateBindsBinaryEditBytes() throws Exception {
        byte[] blob = new byte[]{1, 2, 3};
        ResultSetBatchSqlBuilder.RowData u = new ResultSetBatchSqlBuilder.RowData(
                List.of("r", "1", "[二进制 3 字节, 待保存]"),
                List.of("r", "1", "old"),
                Map.of(2, blob));
        List<ResultSetBatchSqlBuilder.StatementPlan> plans = ResultSetBatchSqlBuilder.buildPlans(
                "t_blob", List.of("id", "data"), List.of(0), List.of(), List.of(u), List.of(), c -> c);
        Assert.assertEquals(1, plans.size(), "one binary update plan");
        ResultSetBatchSqlBuilder.Param p0 = plans.get(0).batches.get(0).get(0);
        Assert.assertEquals(blob, p0.binary, "binary bytes bound");
        Assert.assertNull(p0.value, "binary value null");
    }

    @Test
    public void insertSkipsRowidConvertsBlankAndGroups() throws Exception {
        List<ResultSetBatchSqlBuilder.RowData> inserts = List.of(
                row(List.of("r", "10", "pseudo", "")),
                row(List.of("r", "11", "pseudo", "bob")));
        List<ResultSetBatchSqlBuilder.StatementPlan> plans = ResultSetBatchSqlBuilder.buildPlans(
                "t_user", List.of("id", "ROWID", "name"), List.of(0), List.of(), List.of(), inserts, c -> c);
        Assert.assertEquals(1, plans.size(), "one insert plan");
        ResultSetBatchSqlBuilder.StatementPlan p = plans.get(0);
        Assert.assertEquals("insert into t_user (id, name) values (?, ?)", p.sql, "rowid excluded from insert");
        Assert.assertEquals(2, p.batches.size(), "two insert rows batched");
        Assert.assertEquals("10", p.batches.get(0).get(0).value, "first id");
        Assert.assertNull(p.batches.get(0).get(1).value, "blank cell converted to null");
        Assert.assertEquals("bob", p.batches.get(1).get(1).value, "non blank kept");
    }

    @Test
    public void pkRequiredOnlyForDeleteAndUpdate() throws Exception {
        List<ResultSetBatchSqlBuilder.StatementPlan> insertOnly = ResultSetBatchSqlBuilder.buildPlans(
                "t", List.of("name"), List.of(),
                List.of(), List.of(), List.of(row(List.of("r", "x"))), c -> c);
        Assert.assertEquals(1, insertOnly.size(), "insert without pk allowed");

        boolean threw = false;
        try {
            ResultSetBatchSqlBuilder.buildPlans(
                    "t", List.of("name"), List.of(),
                    List.of(row(List.of("r", "x"))), List.of(), List.of(), c -> c);
        } catch (SQLException expected) {
            threw = true;
        }
        Assert.assertTrue(threw, "delete without pk rejected before connecting");
    }

    @Test
    public void normalizerAndWildcardGuardApplied() throws Exception {
        List<ResultSetBatchSqlBuilder.StatementPlan> plans = ResultSetBatchSqlBuilder.buildPlans(
                "t", List.of("t11.id", "t11.name"), List.of(0), List.of(),
                List.of(update(List.of("r", "1", "a"), List.of("r", "1", "b"))), List.of(),
                c -> c.substring(c.lastIndexOf('.') + 1));
        Assert.assertEquals("update t set name=? where id=?", plans.get(0).sql, "normalizer strips table alias");

        boolean threw = false;
        try {
            ResultSetBatchSqlBuilder.buildPlans(
                    "t", List.of("id", "*"), List.of(0), List.of(),
                    List.of(update(List.of("r", "1", "a"), List.of("r", "1", "b"))), List.of(), c -> c);
        } catch (SQLException expected) {
            threw = true;
        }
        Assert.assertTrue(threw, "wildcard column rejected");
    }

    @Test
    public void sumBatchCountsHandlesNoInfoAndFailure() throws Exception {
        Assert.assertEquals(3, ResultSetBatchSqlBuilder.sumBatchCounts(
                new int[]{1, 1, Statement.SUCCESS_NO_INFO}), "SUCCESS_NO_INFO counted as one row");
        boolean threw = false;
        try {
            ResultSetBatchSqlBuilder.sumBatchCounts(new int[]{1, Statement.EXECUTE_FAILED});
        } catch (SQLException expected) {
            threw = true;
        }
        Assert.assertTrue(threw, "EXECUTE_FAILED throws SQLException");
    }
}
