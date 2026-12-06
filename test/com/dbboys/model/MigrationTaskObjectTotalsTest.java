package com.dbboys.model;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.Map;

/** Saved migration object totals use c_run_counts OBJECT_TOTALS and survive run-state reset. */
public class MigrationTaskObjectTotalsTest {

    @Test
    public void objectTotalsSurviveRunPersistenceAndReset() {
        MigrationTask task = new MigrationTask("task");
        task.setObjectTotals(Map.of(
                MigrationObjectRef.Kind.TABLE, 100,
                MigrationObjectRef.Kind.VIEW, 20));

        Assert.assertEquals(100, task.getObjectTotal(MigrationObjectRef.Kind.TABLE),
                "table total saved");
        Assert.assertEquals(20, task.getObjectTotal(MigrationObjectRef.Kind.VIEW),
                "view total saved");

        String runtime = MigrationTask.preserveObjectTotals(
                "{\"TABLE\":{\"s\":7,\"f\":0},\"TOTAL\":{\"s\":7,\"f\":0}}",
                task.getRunCountsJson());
        task.setRunCountsJson(runtime);
        Assert.assertEquals(100, task.getObjectTotal(MigrationObjectRef.Kind.TABLE),
                "runtime persist preserves object totals");

        task.setRunCountsJson(MigrationTask.objectTotalsOnly(task.getRunCountsJson()));
        Assert.assertEquals(100, task.getObjectTotal(MigrationObjectRef.Kind.TABLE),
                "reset preserves object totals");
        Assert.assertNotContains(task.getRunCountsJson(), "\"TOTAL\"",
                "reset removes runtime counts");
    }
}
