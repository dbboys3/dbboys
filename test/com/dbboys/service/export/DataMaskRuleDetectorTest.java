package com.dbboys.service.export;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class DataMaskRuleDetectorTest {

    @Test
    public void detectsPhoneIdCardEmailAddressCardAndChineseNamesByValues() {
        Assert.assertEquals(DataMaskRule.PHONE,
                DataMaskRuleDetector.detect(List.of("13812345678", "18919122010", "15586136381")), "mobile phones detected");
        Assert.assertEquals(DataMaskRule.PHONE,
                DataMaskRuleDetector.detect(List.of(" 13812345678 ", "13900001111")), "padded phone samples detected");

        Assert.assertEquals(DataMaskRule.ID_CARD,
                DataMaskRuleDetector.detect(List.of("110101199003071234", "610102196201076183", "440103200708076637")),
                "18-digit IDs detected");
        Assert.assertEquals(DataMaskRule.ID_CARD,
                DataMaskRuleDetector.detect(List.of("610102196201076183            ")), "char-padded ID detected after strip");

        Assert.assertEquals(DataMaskRule.EMAIL,
                DataMaskRuleDetector.detect(List.of("sundeng178@qq.com", "zhangsan@example.com")), "emails detected");
        Assert.assertEquals(DataMaskRule.ADDRESS,
                DataMaskRuleDetector.detect(List.of("苏州市姑苏区干将东路236号", "北京市朝阳区望京街938号", "南京市玄武区珠江路686号")),
                "addresses detected before name rule");
        Assert.assertEquals(DataMaskRule.CARD,
                DataMaskRuleDetector.detect(List.of("6222021234567890123", "6217001234567890123")),
                "16-19 digit bank card numbers detected");
        Assert.assertEquals(DataMaskRule.NAME,
                DataMaskRuleDetector.detect(List.of("孟娟", "陶晨岚", "曾桐刚")), "real Chinese names detected");
        Assert.assertEquals(DataMaskRule.NAME,
                DataMaskRuleDetector.detect(List.of("欧阳娜", "司马文", "王小明")), "compound and common surnames detected");
    }

    @Test
    public void detectsLicensePlatesByValuesAndColumnNameHint() {
        Assert.assertEquals(DataMaskRule.LICENSE_PLATE,
                DataMaskRuleDetector.detect(List.of("京A12345", "沪AD12345", "粤B88888", "川A123警")),
                "Chinese standard and NEV plates detected");
        Assert.assertEquals(DataMaskRule.LICENSE_PLATE,
                DataMaskRuleDetector.detect(List.of("ABC-1234", "AB12 CDE", "AA-123-AA", "MH12AB1234", "B-AB 1234")),
                "international plates detected");
        Assert.assertEquals(DataMaskRule.LICENSE_PLATE,
                DataMaskRuleDetector.detect(List.of("品川500あ1234", "12가3456", "А123ВС77", "ABC1D23", "AB 1234")),
                "Asian, Russian and Brazilian plates detected");
        Assert.assertEquals(DataMaskRule.LICENSE_PLATE,
                DataMaskRuleDetector.detect("plate_no", List.of("ABC-1234", "XX-123-XX", "misc-text")),
                "column name hint relaxes match ratio for license plates");
        Assert.assertFalse(DataMaskRuleDetector.isLicensePlate("template"), "template is not a plate");
        Assert.assertFalse(DataMaskRuleDetector.isLicensePlate("普通文本"), "plain text is not a plate");
    }

    @Test
    public void detectsPasswordRuleByColumnNameOnly() {
        Assert.assertEquals(DataMaskRule.PASSWORD,
                DataMaskRuleDetector.detect("password", List.of("Abc123!@", "Xyz987#pass", "short")),
                "password column name hint selects password mask");
        Assert.assertEquals(DataMaskRule.PASSWORD,
                DataMaskRuleDetector.detect("login_pwd", List.of("Abc123!@", "Qwe456$", "whatever")),
                "pwd suffix hint selects password mask");
        Assert.assertEquals(DataMaskRule.PASSWORD,
                DataMaskRuleDetector.detect("passwd", List.of("not-a-pattern", "xyz")),
                "passwd hint selects password mask without value format matching");
        Assert.assertEquals(DataMaskRule.PASSWORD,
                DataMaskRuleDetector.detect("用户密码", List.of("Ab#12345", "Qw#67890")),
                "Chinese password column name selects password mask");
        Assert.assertEquals(DataMaskRule.NONE,
                DataMaskRuleDetector.detect(List.of("Abc123!@", "Xyz987#pass", "Qwe456$")),
                "random password-like values alone are not value-detected as password");
        Assert.assertEquals(DataMaskRule.NONE,
                DataMaskRuleDetector.detect("password", List.of("", "   ")),
                "blank password samples are not masked by auto rule");
    }

    @Test
    public void fallsBackToNoneForUnrecognizedBlankOrInsufficientMatches() {
        Assert.assertEquals(DataMaskRule.NONE, DataMaskRuleDetector.detect(null), "null list -> NONE");
        Assert.assertEquals(DataMaskRule.NONE, DataMaskRuleDetector.detect(List.of()), "empty list -> NONE");
        Assert.assertEquals(DataMaskRule.NONE, DataMaskRuleDetector.detect(java.util.Arrays.asList(null, "", "   ")), "blank values -> NONE");
        Assert.assertEquals(DataMaskRule.NONE,
                DataMaskRuleDetector.detect(List.of("aca6da81-d2bc-6faa-459e-65693bdd5b6b", "b0ca84b4-5f6d-2d0b-8f4f-b88df2")),
                "UUIDs not misdetected");
        Assert.assertEquals(DataMaskRule.NONE, DataMaskRuleDetector.detect(List.of("9042", "7529", "0", "31")), "small numbers -> NONE");
        Assert.assertEquals(DataMaskRule.NONE,
                DataMaskRuleDetector.detect(List.of("2024-04-25 19:27:15.0 +08:00", "2024-12-22 07:21:37.0 +08:00")),
                "timestamps -> NONE");
        Assert.assertEquals(DataMaskRule.NONE,
                DataMaskRuleDetector.detect(List.of("010101199913401234", "010101199913401234")),
                "invalid birth month not treated as valid ID date");

        List<String> mixedMostlyPhone = new ArrayList<>(List.of(
                "13812345678", "13912345678", "13712345678", "13612345678", "not-a-phone"));
        Assert.assertEquals(DataMaskRule.PHONE, DataMaskRuleDetector.detect(mixedMostlyPhone), "4/5 match ratio passes threshold");

        List<String> mixedBelowThreshold = new ArrayList<>(List.of(
                "13812345678", "13912345678", "111", "222", "333"));
        Assert.assertEquals(DataMaskRule.NONE, DataMaskRuleDetector.detect(mixedBelowThreshold), "2/5 match ratio below threshold");
    }

    @Test
    public void autoConfigFromSamplesBuildsActiveRulesAndSkipsNoneAndEmpty() {
        Map<String, List<String>> samples = new java.util.LinkedHashMap<>();
        samples.put("user_name", List.of("孟娟", "陶晨岚", "曾桐刚"));
        samples.put("mobile", List.of("13812345678", "18919122010", "15586136381"));
        samples.put("memo", List.of("uuid-1", "abc-def-ghi", "123"));
        samples.put("empty_col", List.of());

        DataMaskConfig config = DataMaskRuleDetector.autoConfigFromSamples(samples);
        Assert.assertTrue(config.hasActiveRules(), "auto config has active rules for matched columns");
        Assert.assertEquals(DataMaskRule.NAME, config.findSpec("user_name", "user_name").rule(), "name column auto rule");
        Assert.assertEquals(DataMaskRule.PHONE, config.findSpec("mobile", "mobile").rule(), "phone column auto rule");
        Assert.assertNull(config.findSpec("memo", "memo"), "unrecognized column has no spec");
        Assert.assertNull(config.findSpec("empty_col", "empty_col"), "empty sample column has no spec");

        Assert.assertEquals("孟*", DataMasker.applyMask("孟娟", config.findSpec("user_name", "user_name")), "auto name rule masks value with star");
        Assert.assertEquals("138****5678", DataMasker.applyMask("13812345678", config.findSpec("mobile", "mobile")), "auto phone rule masks value");
        Assert.assertFalse(DataMaskRuleDetector.autoConfigFromSamples(Map.of()).hasActiveRules(), "empty samples map yields inactive config");
        Assert.assertFalse(DataMaskRuleDetector.autoConfigFromSamples(null).hasActiveRules(), "null samples map yields inactive config");
    }

    @Test
    public void priorityResolvesOverlappingDigitPatterns() {
        Assert.assertEquals(DataMaskRule.ID_CARD,
                DataMaskRuleDetector.detect(List.of("110101199003071234")),
                "18-digit valid ID not swallowed by bank card 16-19 digit pattern");
    }
}
