package com.dbboys.model;

import com.dbboys.service.migration.TableMigrationService;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;
import java.util.Set;

public class MigrationTaskMaskOptionsTest {

    @Test
    public void maskTablesPersistInOptionsAndCopyForPersistence() {
        MigrationTask task = new MigrationTask("maskDemo");
        Assert.assertTrue(task.getMaskTables().isEmpty(), "mask tables default to empty (no mask)");

        task.setMaskTables(Set.of("orders", "customer", " "));
        String encoded = task.encodeOptions();
        Assert.assertTrue(encoded.contains("maskTables"), "options JSON contains maskTables");

        MigrationTask loaded = new MigrationTask("other");
        loaded.setMaskTables(Set.of("stale"));
        loaded.decodeOptions(encoded);
        Assert.assertEquals(task.getMaskTables(), loaded.getMaskTables(), "mask tables survive decode");

        MigrationTask copy = task.copyForPersistence();
        Assert.assertEquals(task.getMaskTables(), copy.getMaskTables(), "copyForPersistence keeps mask tables");
    }

    @Test
    public void migrationRequestNormalizesMaskTablesCaseInsensitive() {
        Connect src = new Connect();
        src.setDbtype("MYSQL");
        TableMigrationService.MigrationRequest req = new TableMigrationService.MigrationRequest(
                src, src, null, null,
                List.of(new MigrationObjectRef("db", null, MigrationObjectRef.Kind.TABLE, "Orders")),
                false, true, false, false, 1, 1, java.util.Map.of(), java.util.Map.of(),
                java.util.Set.of("ORDERS", "Customer"));
        Assert.assertTrue(req.maskTables().contains("orders"), "mask table lookup is case-insensitive");
        Assert.assertTrue(req.maskTables().contains("customer"), "second mask table present");
    }
}
