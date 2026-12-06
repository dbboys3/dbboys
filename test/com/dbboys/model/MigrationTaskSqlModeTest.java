package com.dbboys.model;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/** Migration task SQLMODE values are persisted with the other c_options fields. */
public class MigrationTaskSqlModeTest {

    @Test
    public void sqlModeRoundTripsThroughOptions() {
        MigrationTask task = new MigrationTask("task");
        task.setSourceSqlmode("sqlmode=oracle");
        task.setTargetSqlmode("sqlmode=mysql");

        MigrationTask reloaded = new MigrationTask("reloaded");
        reloaded.decodeOptions(task.encodeOptions());

        Assert.assertEquals("sqlmode=oracle", reloaded.getSourceSqlmode(),
                "source SQLMODE must round-trip through c_options");
        Assert.assertEquals("sqlmode=mysql", reloaded.getTargetSqlmode(),
                "target SQLMODE must round-trip through c_options");
    }

    @Test
    public void missingOptionsSqlModeReadsAsBlank() {
        MigrationTask task = new MigrationTask("legacy");
        task.decodeOptions("{\"ddl\":1,\"data\":1,\"readThreads\":4,\"writeThreads\":2}");

        Assert.assertEquals("", task.getSourceSqlmode(),
                "missing source SQLMODE remains blank");
        Assert.assertEquals("", task.getTargetSqlmode(),
                "missing target SQLMODE remains blank");
    }
}
