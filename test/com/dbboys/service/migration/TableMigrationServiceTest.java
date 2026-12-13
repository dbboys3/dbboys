package com.dbboys.service.migration;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class TableMigrationServiceTest {

    @Test
    public void rawParameterDetectionUsesDriverTypeName() {
        Assert.assertTrue(TableMigrationService.isRawParameterType("raw"),
                "GBase RAW parameter");
        Assert.assertTrue(TableMigrationService.isRawParameterType("RAW(16)"),
                "RAW with length");
        Assert.assertFalse(TableMigrationService.isRawParameterType("VARBINARY"),
                "VARBINARY keeps byte binding");
        Assert.assertFalse(TableMigrationService.isRawParameterType(null),
                "missing metadata keeps byte binding");
    }

    @Test
    public void bytesConvertToUppercaseHexForRawBinding() {
        Assert.assertEquals("01020304",
                TableMigrationService.toHex(new byte[]{0x01, 0x02, 0x03, 0x04}),
                "RAW binding uses hex text");
        Assert.assertEquals("ABCDEF",
                TableMigrationService.toHex(new byte[]{(byte) 0xAB, (byte) 0xCD, (byte) 0xEF}),
                "hex digits are uppercase");
    }
}
