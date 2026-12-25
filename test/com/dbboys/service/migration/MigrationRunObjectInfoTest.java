package com.dbboys.service.migration;

import com.dbboys.model.MigrationObjectRef;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class MigrationRunObjectInfoTest {

    @Test
    public void runItemObjectInfoRoundTripsWhereAndMaskSnapshot() {
        MigrationObjectRef ref = new MigrationObjectRef(
                "testdb", "", MigrationObjectRef.Kind.TABLE, "orders", "status = 1", null);
        String encoded = MigrationTaskRunner.encodeObjectInfo(ref, true);
        MigrationTaskRunner.StoredObjectInfo decoded = MigrationTaskRunner.decodeObjectInfo(encoded);
        Assert.assertTrue(decoded.recorded(), "recorded json");
        Assert.assertEquals("status = 1", decoded.where(), "where persisted");
        Assert.assertEquals(Boolean.TRUE, decoded.mask(), "mask=true persisted");

        String encodedFalse = MigrationTaskRunner.encodeObjectInfo(ref, false);
        Assert.assertEquals(Boolean.FALSE, MigrationTaskRunner.decodeObjectInfo(encodedFalse).mask(),
                "mask=false explicitly persisted");
    }

    @Test
    public void legacyRunItemInfoLeavesMaskFallbackUnset() {
        Assert.assertEquals(null, MigrationTaskRunner.decodeObjectInfo("{}").mask(), "legacy empty json has no mask key");
        MigrationTaskRunner.StoredObjectInfo legacyText = MigrationTaskRunner.decodeObjectInfo("id > 10");
        Assert.assertEquals("id > 10", legacyText.where(), "legacy text treated as where");
        Assert.assertEquals(null, legacyText.mask(), "legacy text has no mask key");
    }
}
