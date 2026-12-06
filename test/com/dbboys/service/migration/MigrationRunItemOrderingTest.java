package com.dbboys.service.migration;

import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.MigrationRunItem;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;

public class MigrationRunItemOrderingTest {

    @Test
    public void typeItemsAreMovedToTopWithStableOrder() {
        List<MigrationRunItem> items = new ArrayList<>(List.of(
                new MigrationRunItem(MigrationObjectRef.Kind.TABLE, "T1"),
                new MigrationRunItem(MigrationObjectRef.Kind.TYPE, "TYPE_A"),
                new MigrationRunItem(MigrationObjectRef.Kind.INDEX, "IDX_T1"),
                new MigrationRunItem(MigrationObjectRef.Kind.TYPE, "TYPE_B"),
                new MigrationRunItem(MigrationObjectRef.Kind.TRIGGER, "TRG_T1")
        ));

        MigrationTaskRunner.moveTypeItemsToTop(items);

        Assert.assertListEquals(
                List.of("TYPE_A", "TYPE_B", "T1", "IDX_T1", "TRG_T1"),
                items.stream().map(MigrationRunItem::getName).toList(),
                "types first, other rows keep their order");
    }
}
