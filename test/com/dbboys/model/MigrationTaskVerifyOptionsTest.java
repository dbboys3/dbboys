package com.dbboys.model;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class MigrationTaskVerifyOptionsTest {

    @Test
    public void defaultsRowVerifyOnAndDataVerifyOff() {
        MigrationTask task = new MigrationTask("t");
        Assert.assertTrue(task.isVerifyRows(), "row count verification defaults to checked");
        Assert.assertFalse(task.isVerifyData(), "data verification defaults to unchecked");
    }

    @Test
    public void optionsRoundTripAndLegacyDefaults() {
        MigrationTask saved = new MigrationTask("t");
        saved.setVerifyRows(false);
        saved.setVerifyData(true);
        String json = saved.encodeOptions();

        MigrationTask loaded = new MigrationTask("t");
        loaded.decodeOptions(json);
        Assert.assertFalse(loaded.isVerifyRows(), "verifyRows=false persisted in c_options");
        Assert.assertTrue(loaded.isVerifyData(), "verifyData=true persisted in c_options");

        MigrationTask legacy = new MigrationTask("legacy");
        legacy.decodeOptions("{\"ddl\":1,\"data\":1}");
        Assert.assertTrue(legacy.isVerifyRows(), "legacy options without verifyRows keep default true");
        Assert.assertFalse(legacy.isVerifyData(), "legacy options without verifyData keep default false");

        MigrationTask copy = loaded.copyForPersistence();
        Assert.assertFalse(copy.isVerifyRows(), "copyForPersistence copies verifyRows");
        Assert.assertTrue(copy.isVerifyData(), "copyForPersistence copies verifyData");
    }
}
