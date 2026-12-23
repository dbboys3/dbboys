package com.dbboys.service.migration;

import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.MigrationRunItem;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;

public class MigrationRunItemOrderingTest {

    @Test
    public void runItemsFollowActualMigrationPhaseOrderWithViewsLast() {
        List<MigrationRunItem> items = new ArrayList<>(List.of(
                new MigrationRunItem(MigrationObjectRef.Kind.VIEW, "V1"),
                new MigrationRunItem(MigrationObjectRef.Kind.TABLE, "T1"),
                new MigrationRunItem(MigrationObjectRef.Kind.TRIGGER, "TRG_T1"),
                new MigrationRunItem(MigrationObjectRef.Kind.TYPE, "TYPE_A"),
                new MigrationRunItem(MigrationObjectRef.Kind.VIEW, "V2"),
                new MigrationRunItem(MigrationObjectRef.Kind.INDEX, "IDX_T1"),
                new MigrationRunItem(MigrationObjectRef.Kind.TABLE, "T2"),
                new MigrationRunItem(MigrationObjectRef.Kind.FUNCTION, "FN_1")
        ));

        MigrationTaskRunner.orderRunItemsByPhase(items);

        Assert.assertListEquals(
                List.of("TYPE_A", "T1", "T2", "TRG_T1", "IDX_T1", "FN_1", "V1", "V2"),
                items.stream().map(MigrationRunItem::getName).toList(),
                "type -> table -> other non-view objects in stable order -> views last");
    }
}
