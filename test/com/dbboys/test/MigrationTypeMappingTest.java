package com.dbboys.test;

import com.dbboys.service.migration.MigrationTypeMapping;

import java.util.LinkedHashMap;
import java.util.Map;

public class MigrationTypeMappingTest {

    @Test
    public void roundTripsTaskLevelTypeOverrides() {
        Map<String, String> mappings = new LinkedHashMap<>();
        mappings.put("BLOB", "BYTE");
        mappings.put("DATE", "DATETIME YEAR TO SECOND");

        Map<String, String> parsed = MigrationTypeMapping.fromJson(
                MigrationTypeMapping.toJson(mappings));
        Assert.assertEquals("BYTE", parsed.get("BLOB"), "BLOB override");
        Assert.assertEquals("DATETIME YEAR TO SECOND", parsed.get("DATE"), "DATE override");
        Assert.assertEquals(2, parsed.size(), "only type mappings remain");
    }

    @Test
    public void oldWrappedFormatIsNotRead() {
        String oldJson = "{\"*\":{\"types\":{\"BLOB\":\"BYTE\"}}}";
        Assert.assertTrue(MigrationTypeMapping.fromJson(oldJson).isEmpty(),
                "old wrapped task format is intentionally unsupported");
    }

    @Test
    public void corruptOrEmptyJsonReturnsEmptyMapping() {
        Assert.assertTrue(MigrationTypeMapping.fromJson(null).isEmpty(), "null");
        Assert.assertTrue(MigrationTypeMapping.fromJson("").isEmpty(), "empty");
        Assert.assertTrue(MigrationTypeMapping.fromJson("not json").isEmpty(), "invalid");
        Assert.assertTrue(MigrationTypeMapping.fromJson(
                "{\"T\":{\"types\":{\"C\":\"INT\"}}}").isEmpty(),
                "legacy table-only mapping ignored");
        Assert.assertEquals("{}", MigrationTypeMapping.toJson(null), "null serializes empty");
    }
}
