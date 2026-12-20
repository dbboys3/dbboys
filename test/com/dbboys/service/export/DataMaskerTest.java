package com.dbboys.service.export;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.sql.ResultSetMetaData;

public class DataMaskerTest {

    @Test
    public void everyRuleReplacesHiddenCharactersOneToOneWithAsterisksAndKeepsNull() {
        Assert.assertEquals("a****f", DataMasker.applyMask("abcdef", new DataMaskSpec(DataMaskRule.PARTIAL, "1,1")), "partial 1,1 replaces 4 middle chars with 4 stars");
        Assert.assertEquals("138****5678", DataMasker.applyMask("13812345678", new DataMaskSpec(DataMaskRule.PARTIAL, "3,4")), "partial 3,4 keeps 3+4 and replaces middle 4 with 4 stars");
        Assert.assertEquals("a*", DataMasker.applyMask("ab", new DataMaskSpec(DataMaskRule.PARTIAL, "3,4")), "short value replaces removed char with single star");
        Assert.assertEquals("*", DataMasker.applyMask("a", new DataMaskSpec(DataMaskRule.PARTIAL, "1,1")), "single char hidden replaced by one star");
        Assert.assertEquals("***", DataMasker.applyMask("123", new DataMaskSpec(DataMaskRule.PARTIAL, "0,0")), "explicit 0,0 replaces each char with one star");
        Assert.assertEquals("张*", DataMasker.applyMask("张三", new DataMaskSpec(DataMaskRule.NAME, "")), "two-char name replaces given name with star");
        Assert.assertEquals("孟*", DataMasker.applyMask("孟娟", new DataMaskSpec(DataMaskRule.NAME, "")), "two-char name Meng replaces second char with star");
        Assert.assertEquals("李*光", DataMasker.applyMask("李四光", new DataMaskSpec(DataMaskRule.NAME, "")), "three-char name replaces middle char with star");
        Assert.assertEquals("曾*刚", DataMasker.applyMask("曾桐刚", new DataMaskSpec(DataMaskRule.NAME, "")), "three-char name Zeng replaces middle char with star");
        Assert.assertEquals("138****5678", DataMasker.applyMask("13812345678", new DataMaskSpec(DataMaskRule.PHONE, "")), "phone replaces middle 4 digits with 4 stars");
        Assert.assertEquals("123**", DataMasker.applyMask("12345", new DataMaskSpec(DataMaskRule.PHONE, "")), "short number replaces 2 removed digits with 2 stars");
        Assert.assertEquals("110101" + "*".repeat(8) + "1234", DataMasker.applyMask("110101199003071234", new DataMaskSpec(DataMaskRule.ID_CARD, "")), "id card replaces 8 birth digits with 8 stars");
        Assert.assertEquals("610102" + "*".repeat(8) + "6183", DataMasker.applyMask("610102196201076183            ", new DataMaskSpec(DataMaskRule.ID_CARD, "")), "padded char id card strips trailing spaces then replaces birth with 8 stars");
        Assert.assertEquals("z" + "*".repeat(7) + "@example.com", DataMasker.applyMask("zhangsan@example.com", new DataMaskSpec(DataMaskRule.EMAIL, "")), "email replaces each removed local char with a star");
        Assert.assertEquals("a****f", DataMasker.applyMask("abcdef", new DataMaskSpec(DataMaskRule.EMAIL, "")), "non-email text falls back to window star replacement");
        Assert.assertEquals("浙江省杭州市" + "*".repeat(10), DataMasker.applyMask("浙江省杭州市西湖区文三路128号", new DataMaskSpec(DataMaskRule.ADDRESS, "")), "address replaces 10 detail chars with 10 stars");
        Assert.assertEquals("杭州市西**", DataMasker.applyMask("杭州市西湖区", new DataMaskSpec(DataMaskRule.ADDRESS, "")), "short address replaces 2 hidden chars with 2 stars");
        Assert.assertEquals("622202" + "*".repeat(9) + "0123", DataMasker.applyMask("6222021234567890123", new DataMaskSpec(DataMaskRule.CARD, "")), "bank card replaces 9 middle digits with 9 stars");
        Assert.assertEquals("plain", DataMasker.applyMask("plain", DataMaskSpec.none()), "none keeps value unchanged");

        for (DataMaskRule rule : DataMaskRule.values()) {
            Assert.assertNull(DataMasker.applyMask(null, new DataMaskSpec(rule, "x")), "NULL input stays NULL for " + rule);
        }
        for (String sample : new String[]{"ab", "12345", "13812345678", "110101199003071234", "张三", "李四光", "abcdefgh"}) {
            int inputLen = sample.codePointCount(0, sample.length());
            for (DataMaskRule rule : DataMaskRule.values()) {
                if (rule == DataMaskRule.NONE) continue;
                String masked = DataMasker.applyMask(sample, new DataMaskSpec(rule, "1,1"));
                int outLen = masked.codePointCount(0, masked.length());
                Assert.assertEquals(inputLen, outLen, "one star per replaced char preserves length: " + rule + " on " + sample);
                Assert.assertTrue(masked.contains("*") && masked.chars().anyMatch(ch -> ch != '*'),
                        "rule replaces only part of chars with stars: " + rule + " on " + sample + " -> " + masked);
            }
        }
    }

    @Test
    public void fullMaskAndFixedReplaceRulesAreNotOffered() {
        for (DataMaskRule rule : DataMaskRule.values()) {
            Assert.assertTrue(rule != DataMaskRule.NONE || rule.paramKind() == DataMaskRule.ParamKind.NONE, "rule enum clean");
            Assert.assertNotEquals("******", rule.label(), "no rule labelled as fixed asterisks");
        }
        Assert.assertEquals(8, DataMaskRule.values().length, "only none plus 7 partial-hide rules are offered");
    }

    @Test
    public void sqlLiteralEscapesQuotesAndNull() {
        Assert.assertEquals("'a''b'", DataMasker.toSqlLiteral("a'b"), "single quote doubled in SQL literal");
        Assert.assertEquals("'1385678'", DataMasker.toSqlLiteral("1385678"), "masked text quoted for SQL");
        Assert.assertEquals("NULL", DataMasker.toSqlLiteral(null), "null literal is SQL NULL keyword");
    }

    @Test
    public void configMatchesLabelOrNameCaseInsensitivelyAndIgnoresInactiveSpecs() {
        Map<String, DataMaskSpec> map = new HashMap<>();
        map.put("USER_NAME", new DataMaskSpec(DataMaskRule.NAME, ""));
        map.put("phone_no", new DataMaskSpec(DataMaskRule.PHONE, ""));
        map.put("remark", DataMaskSpec.none());
        DataMaskConfig config = new DataMaskConfig(map);

        Assert.assertTrue(config.hasActiveRules(), "config has active rules");
        Assert.assertEquals(new DataMaskSpec(DataMaskRule.NAME, ""), config.findSpec("user_name", "USER_NAME"), "label case-insensitive match");
        Assert.assertEquals(new DataMaskSpec(DataMaskRule.PHONE, ""), config.findSpec("PHONE_NO", "phone_no"), "name match case-insensitive");
        Assert.assertNull(config.findSpec("remark", "remark"), "NONE rule not active");
        Assert.assertNull(config.findSpec("other", "other"), "unconfigured column not masked");
        Assert.assertFalse(DataMaskConfig.none().hasActiveRules(), "none config inactive");

        DataMaskConfig onlyNone = new DataMaskConfig(Map.of("a", DataMaskSpec.none()));
        Assert.assertFalse(onlyNone.hasActiveRules(), "all-NONE map considered inactive");
    }

    @Test
    public void parameterValidationWorks() {
        Assert.assertNull(DataMasker.validateParameter(DataMaskRule.PARTIAL, "3,4"), "valid partial param");
        Assert.assertNotNull(DataMasker.validateParameter(DataMaskRule.PARTIAL, "a,4"), "non numeric invalid");
        Assert.assertNotNull(DataMasker.validateParameter(DataMaskRule.PARTIAL, "-1,4"), "negative keep invalid");
        Assert.assertNotNull(DataMasker.validateParameter(DataMaskRule.PARTIAL, "3"), "single number invalid");
        Assert.assertNull(DataMasker.validateParameter(DataMaskRule.PHONE, ""), "no-param rule needs no validation");
        Assert.assertEquals("3,4", DataMasker.defaultParameter(DataMaskRule.PARTIAL), "default partial keep is 3,4");
        Assert.assertEquals("", DataMasker.defaultParameter(DataMaskRule.PHONE), "phone has empty default param");
    }

    @Test
    public void activeSpecAtNeverMasksLargeObjectColumnsEvenWhenConfigured() throws Exception {
        Map<String, DataMaskSpec> map = new HashMap<>();
        map.put("photo", new DataMaskSpec(DataMaskRule.PHONE, ""));
        map.put("doc_text", new DataMaskSpec(DataMaskRule.NAME, ""));
        map.put("note", new DataMaskSpec(DataMaskRule.ID_CARD, ""));
        map.put("blob_name", new DataMaskSpec(DataMaskRule.PHONE, ""));
        DataMaskConfig config = new DataMaskConfig(map);

        String[] labels = {"photo", "doc_text", "note", "blob_name"};
        int[] jdbcTypes = {java.sql.Types.BLOB, java.sql.Types.CLOB, java.sql.Types.VARCHAR, java.sql.Types.VARBINARY};
        String[] typeNames = {"BLOB", "CLOB", "VARCHAR2", "BYTE"};
        ResultSetMetaData meta = (ResultSetMetaData) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSetMetaData.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getColumnCount" -> labels.length;
                    case "getColumnLabel", "getColumnName" -> labels[(int) a[0] - 1];
                    case "getColumnType" -> jdbcTypes[(int) a[0] - 1];
                    case "getColumnTypeName" -> typeNames[(int) a[0] - 1];
                    default -> m.getReturnType().isPrimitive() ? 0 : null;
                });

        Assert.assertTrue(DataMasker.isLargeObjectColumn(meta, 1), "BLOB column detected as LOB");
        Assert.assertTrue(DataMasker.isLargeObjectColumn(meta, 2), "CLOB column detected as LOB");
        Assert.assertTrue(DataMasker.isLargeObjectColumn(meta, 4), "BYTE type name detected as LOB");
        Assert.assertFalse(DataMasker.isLargeObjectColumn(meta, 3), "VARCHAR column not LOB");

        Assert.assertNull(DataMasker.activeSpecAt(config, meta, 1), "BLOB column never gets mask rule");
        Assert.assertNull(DataMasker.activeSpecAt(config, meta, 2), "CLOB column never gets mask rule");
        Assert.assertNull(DataMasker.activeSpecAt(config, meta, 4), "BYTE column never gets mask rule");
        Assert.assertNotNull(DataMasker.activeSpecAt(config, meta, 3), "non-LOB column still gets configured mask");
    }

    @Test
    public void ruleLabelsResolveInEnglishAndChinese() {
        Locale original = I18n.getLocale();
        try {
            I18n.setLocale(Locale.CHINA);
            Assert.assertEquals("不脱敏", DataMaskRule.NONE.label(), "Chinese rule label resolves from bundle");
            for (DataMaskRule rule : DataMaskRule.values()) {
                Assert.assertFalse(rule.label().isBlank(), "non blank label for " + rule);
            }
        } finally {
            I18n.setLocale(original);
        }
    }

}
