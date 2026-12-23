package com.dbboys.service.export;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;
import java.util.Map;

public class ExportPreferencesTest {

    @Test
    public void allowedRulesAreFilteredByCategory() {
        List<DataMaskRule> stringRules = ExportPreferences.allowedRules(MaskColumnCategory.STRING);
        Assert.assertTrue(stringRules.containsAll(List.of(DataMaskRule.NONE, DataMaskRule.PARTIAL,
                        DataMaskRule.PHONE, DataMaskRule.NAME, DataMaskRule.NULL)),
                "string rules include common string mask rules");
        Assert.assertTrue(!stringRules.contains(DataMaskRule.RANDOM_NUMBER)
                        && !stringRules.contains(DataMaskRule.RANDOM_DATE),
                "string rules exclude random number and random date");

        Assert.assertEquals(List.of(DataMaskRule.NONE, DataMaskRule.RANDOM_NUMBER, DataMaskRule.NULL),
                ExportPreferences.allowedRules(MaskColumnCategory.NUMERIC), "numeric allowed rules");
        Assert.assertEquals(List.of(DataMaskRule.NONE, DataMaskRule.RANDOM_DATE, DataMaskRule.NULL),
                ExportPreferences.allowedRules(MaskColumnCategory.TEMPORAL), "temporal allowed rules");
        Assert.assertEquals(List.of(DataMaskRule.NONE, DataMaskRule.NULL),
                ExportPreferences.allowedRules(MaskColumnCategory.LOB), "lob supports NONE and NULL only");
    }

    @Test
    public void parseRulesValidateAndDefaultStringSupportsAuto() {
        Assert.assertEquals("AUTO", ExportPreferences.parseStringRuleValue(null), "null string rule defaults to AUTO");
        Assert.assertEquals("AUTO", ExportPreferences.parseStringRuleValue(" auto "), "AUTO is case-insensitive");
        Assert.assertEquals("PHONE", ExportPreferences.parseStringRuleValue("PHONE"), "explicit string rule kept");
        Assert.assertEquals("NONE", ExportPreferences.parseStringRuleValue("RANDOM_NUMBER"), "numeric rule rejected for string");

        Assert.assertEquals(DataMaskRule.RANDOM_NUMBER,
                ExportPreferences.parseRule("RANDOM_NUMBER", MaskColumnCategory.NUMERIC), "valid numeric rule");
        Assert.assertEquals(DataMaskRule.NULL,
                ExportPreferences.parseRule("NULL", MaskColumnCategory.LOB), "NULL allowed for LOB");
        Assert.assertEquals(DataMaskRule.NONE,
                ExportPreferences.parseRule("PHONE", MaskColumnCategory.LOB), "PHONE rejected for LOB");
    }

    @Test
    public void selectAutoMaskRuleHonorsDefaultsAndAutoDetectForString() {
        List<String> phoneSamples = List.of("13812345678", "13987654321", "13711112222");
        Assert.assertEquals(DataMaskRule.PHONE,
                ExportPreferences.selectAutoMaskRule(MaskColumnCategory.STRING, "AUTO",
                        DataMaskRule.RANDOM_NUMBER, DataMaskRule.RANDOM_DATE, DataMaskRule.NULL, phoneSamples),
                "string AUTO detects phone rule from samples");
        Assert.assertEquals(DataMaskRule.NONE,
                ExportPreferences.selectAutoMaskRule(MaskColumnCategory.STRING, "AUTO",
                        DataMaskRule.RANDOM_NUMBER, DataMaskRule.RANDOM_DATE, DataMaskRule.NULL, List.of("ab", "cd")),
                "string AUTO falls back to NONE when nothing detected");
        Assert.assertEquals(DataMaskRule.EMAIL,
                ExportPreferences.selectAutoMaskRule(MaskColumnCategory.STRING, "EMAIL",
                        DataMaskRule.RANDOM_NUMBER, DataMaskRule.RANDOM_DATE, DataMaskRule.NULL, phoneSamples),
                "explicit string rule overrides auto detect");
        Assert.assertEquals(DataMaskRule.RANDOM_NUMBER,
                ExportPreferences.selectAutoMaskRule(MaskColumnCategory.NUMERIC, "AUTO",
                        DataMaskRule.RANDOM_NUMBER, DataMaskRule.RANDOM_DATE, DataMaskRule.NULL, List.of()),
                "numeric default rule applied");
        Assert.assertEquals(DataMaskRule.RANDOM_DATE,
                ExportPreferences.selectAutoMaskRule(MaskColumnCategory.TEMPORAL, "AUTO",
                        DataMaskRule.NONE, DataMaskRule.RANDOM_DATE, DataMaskRule.NULL, List.of()),
                "temporal default rule applied");
        Assert.assertEquals(DataMaskRule.NULL,
                ExportPreferences.selectAutoMaskRule(MaskColumnCategory.LOB, "AUTO",
                        DataMaskRule.NONE, DataMaskRule.NONE, DataMaskRule.NULL, List.of()),
                "LOB NULL default rule applied");
    }

    @Test
    public void toMaskConfigSkipsNoneAndFillsDefaultParameters() {
        DataMaskConfig config = ExportPreferences.toMaskConfig(Map.of(
                "c_name", DataMaskRule.NULL,
                "c_num", DataMaskRule.RANDOM_NUMBER,
                "c_none", DataMaskRule.NONE));
        Assert.assertEquals(2, config.asMap().size(), "NONE rule excluded from config");
        Assert.assertEquals(DataMaskRule.NULL, config.asMap().get("c_name").rule(), "NULL rule active");
        Assert.assertEquals(DataMasker.defaultParameter(DataMaskRule.RANDOM_NUMBER),
                config.asMap().get("c_num").parameter(), "default parameter filled");
        Assert.assertTrue(!ExportPreferences.toMaskConfig(null).hasActiveRules(), "null map gives empty config");
    }
}
