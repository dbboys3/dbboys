package com.dbboys.model;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/** User-defined type refs must survive migration-task JSON persistence. */
public class MigrationObjectRefTypeTest {

    @Test
    public void typeKindRoundTripsThroughJson() {
        MigrationObjectRef ref = new MigrationObjectRef(
                "app", null, MigrationObjectRef.Kind.TYPE, "address_type");

        MigrationObjectRef parsed = MigrationObjectRef.parseJsonArray(
                MigrationObjectRef.toJsonArray(java.util.List.of(ref))).get(0);

        Assert.assertEquals(MigrationObjectRef.Kind.TYPE, parsed.kind(), "type kind retained");
        Assert.assertEquals("address_type", parsed.name(), "type name retained");
    }
}
