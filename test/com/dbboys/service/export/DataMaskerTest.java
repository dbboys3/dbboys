package com.dbboys.service.export;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.sql.ResultSet;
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
        Assert.assertEquals("京A***45", DataMasker.applyMask("京A12345", new DataMaskSpec(DataMaskRule.LICENSE_PLATE, "")), "plate keeps head 2 and tail 2");
        Assert.assertEquals("京A****45", DataMasker.applyMask("京AD12345", new DataMaskSpec(DataMaskRule.LICENSE_PLATE, "")), "NEV plate keeps head 2 and tail 2");
        Assert.assertEquals("AA*****AA", DataMasker.applyMask("AA-123-AA", new DataMaskSpec(DataMaskRule.LICENSE_PLATE, "")), "French plate mask");
        Assert.assertEquals("京A***45", DataMasker.compile(new DataMaskSpec(DataMaskRule.LICENSE_PLATE, "")).apply("京A12345"),
                "prepared plate mask matches direct mask");
        Assert.assertEquals("******", DataMasker.applyMask("Test@12345", new DataMaskSpec(DataMaskRule.PASSWORD, "")),
                "password mask returns fixed stars regardless of input length");
        Assert.assertEquals("******", DataMasker.applyMask("ab", new DataMaskSpec(DataMaskRule.PASSWORD, "1,1")),
                "password mask does not leak short input length or chars");
        Assert.assertEquals("******", DataMasker.compile(new DataMaskSpec(DataMaskRule.PASSWORD, "")).apply("longer-secret-value"),
                "prepared password mask returns fixed stars");
        Assert.assertFalse(DataMasker.isRuleApplicable(DataMaskRule.PASSWORD, MaskColumnCategory.LOB),
                "password mask unavailable for LOB columns");
        Assert.assertEquals("plain", DataMasker.applyMask("plain", DataMaskSpec.none()), "none keeps value unchanged");

        for (DataMaskRule rule : DataMaskRule.values()) {
            Assert.assertNull(DataMasker.applyMask(null, new DataMaskSpec(rule, "x")), "NULL input stays NULL for " + rule);
        }
        for (String sample : new String[]{"ab", "12345", "13812345678", "110101199003071234", "张三", "李四光", "abcdefgh"}) {
            int inputLen = sample.codePointCount(0, sample.length());
            for (DataMaskRule rule : DataMaskRule.values()) {
                if (rule == DataMaskRule.NONE || rule == DataMaskRule.RANDOM_NUMBER
                        || rule == DataMaskRule.RANDOM_DATE || rule == DataMaskRule.NULL
                        || rule == DataMaskRule.PASSWORD) continue;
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
        Assert.assertEquals(13, DataMaskRule.values().length,
                "none, character masks, random number, random date, and NULL rules are offered");
    }

    @Test
    public void randomNumberRandomDateAndNullRulesProduceTypedValues() {
        Object number = DataMasker.maskValue("42", new DataMaskSpec(DataMaskRule.RANDOM_NUMBER, ""));
        Assert.assertTrue(number instanceof Number, "random number rule yields a numeric value");
        Assert.assertTrue(String.valueOf(number).matches("[1-9]\\d{0,8}"),
                "random number is a positive integer");

        Object date = DataMasker.maskValue("2020-01-01", new DataMaskSpec(DataMaskRule.RANDOM_DATE, ""));
        Assert.assertTrue(date instanceof String, "random date yields an ISO date string");
        Assert.assertTrue(String.valueOf(date).matches("\\d{4}-\\d{2}-\\d{2}"),
                "random date uses yyyy-MM-dd format");

        Assert.assertNull(DataMasker.maskValue("42", new DataMaskSpec(DataMaskRule.NULL, "")),
                "NULL rule clears non-null numeric values");
        Assert.assertNull(DataMasker.maskValue(null, new DataMaskSpec(DataMaskRule.RANDOM_NUMBER, "")),
                "database NULL stays NULL even for random rules");
        Assert.assertEquals("NULL", DataMasker.toSqlLiteralValue(null), "cleared value exports as SQL NULL");
        Assert.assertEquals("12345", DataMasker.toSqlLiteralValue(12345L),
                "random number exports as an unquoted SQL number");
        Assert.assertEquals("'2024-01-02'", DataMasker.toSqlLiteralValue("2024-01-02"),
                "date value exports as a quoted SQL date string");

        Assert.assertEquals(new BigDecimal("5"), DataMasker.maskValue("1",
                        new DataMaskSpec(DataMaskRule.RANDOM_NUMBER, "5,5")),
                "random number respects min,max range");
        Assert.assertEquals("2024-05-06", DataMasker.maskValue("2020-01-01",
                        new DataMaskSpec(DataMaskRule.RANDOM_DATE, "2024-05-06,2024-05-06")),
                "random date respects start,end range");
        Assert.assertNull(DataMasker.validateParameter(DataMaskRule.RANDOM_NUMBER, "1,10"),
                "valid number range accepted");
        Assert.assertNotNull(DataMasker.validateParameter(DataMaskRule.RANDOM_NUMBER, "10,1"),
                "reverse number range rejected");
        Assert.assertNull(DataMasker.validateParameter(
                        DataMaskRule.RANDOM_DATE, "2024-01-01,2024-12-31"),
                "valid date range accepted");
        Assert.assertNotNull(DataMasker.validateParameter(
                        DataMaskRule.RANDOM_DATE, "2024-12-31,2024-01-01"),
                "reverse date range rejected");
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
        Assert.assertEquals("1,1000000", DataMasker.defaultParameter(DataMaskRule.RANDOM_NUMBER),
                "random number default range");
        Assert.assertNotNull(DataMasker.defaultParameter(DataMaskRule.RANDOM_DATE),
                "random date default range is populated");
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

        DataMaskConfig nullConfig = new DataMaskConfig(Map.of(
                "photo", new DataMaskSpec(DataMaskRule.NULL, ""),
                "doc_text", new DataMaskSpec(DataMaskRule.NULL, ""),
                "blob_name", new DataMaskSpec(DataMaskRule.NULL, "")));
        Assert.assertNotNull(DataMasker.activeSpecAt(nullConfig, meta, 1), "BLOB column accepts NULL rule");
        Assert.assertNotNull(DataMasker.activeSpecAt(nullConfig, meta, 2), "CLOB column accepts NULL rule");
        Assert.assertNotNull(DataMasker.activeSpecAt(nullConfig, meta, 4), "BYTE column accepts NULL rule");
    }

    @Test
    public void nullRuleClearsLargeObjectWithoutReadingItsValue() throws Exception {
        ResultSet rs = (ResultSet) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSet.class},
                (p, m, a) -> {
                    if (m.getName().equals("getString")) {
                        throw new AssertionError("NULL mask must not read LOB content");
                    }
                    return m.getReturnType().isPrimitive() ? 0 : null;
                });
        Object masked = DataMasker.readMaskedValue(rs, 1, new DataMaskSpec(DataMaskRule.NULL, ""));
        Assert.assertNull(masked, "NULL rule clears the LOB without materializing it");
    }

    @Test
    public void partialRuleOnlyAppliesToStringColumns() throws Exception {
        Map<String, DataMaskSpec> map = new HashMap<>();
        for (String name : new String[]{"name", "age", "birthday", "code", "created_at", "enabled"}) {
            map.put(name, new DataMaskSpec(DataMaskRule.PARTIAL, "2,2"));
        }
        DataMaskConfig config = new DataMaskConfig(map);
        String[] labels = {"name", "age", "birthday", "code", "created_at", "enabled"};
        int[] jdbcTypes = {
                java.sql.Types.VARCHAR,
                java.sql.Types.NUMERIC,
                java.sql.Types.DATE,
                java.sql.Types.VARCHAR,
                java.sql.Types.TIMESTAMP,
                java.sql.Types.BOOLEAN
        };
        String[] typeNames = {"VARCHAR2", "NUMBER", "DATE", "VARCHAR", "TIMESTAMP", "BOOLEAN"};
        ResultSetMetaData meta = (ResultSetMetaData) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSetMetaData.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getColumnCount" -> labels.length;
                    case "getColumnLabel", "getColumnName" -> labels[(int) a[0] - 1];
                    case "getColumnType" -> jdbcTypes[(int) a[0] - 1];
                    case "getColumnTypeName" -> typeNames[(int) a[0] - 1];
                    default -> m.getReturnType().isPrimitive() ? 0 : null;
                });

        Assert.assertNotNull(DataMasker.activeSpecAt(config, meta, 1), "VARCHAR supports partial mask");
        Assert.assertNull(DataMasker.activeSpecAt(config, meta, 2), "numeric column rejects partial mask");
        Assert.assertNull(DataMasker.activeSpecAt(config, meta, 3), "date column rejects partial mask");
        Assert.assertNotNull(DataMasker.activeSpecAt(config, meta, 4), "second string column supports partial mask");
        Assert.assertNull(DataMasker.activeSpecAt(config, meta, 5), "timestamp column rejects partial mask");
        Assert.assertNull(DataMasker.activeSpecAt(config, meta, 6), "boolean column rejects partial mask");

        Assert.assertTrue(DataMasker.isStringTypeName("NVARCHAR2"), "NVARCHAR2 is a string type");
        Assert.assertFalse(DataMasker.isStringTypeName("NUMBER(18,4)"), "NUMBER is not a string type");
        Assert.assertFalse(DataMasker.isStringTypeName("DATETIME YEAR TO SECOND"), "datetime is not a string type");
        Assert.assertFalse(DataMasker.isStringTypeName("TEXT"), "TEXT is a LOB rather than an ordinary string type");
        Assert.assertFalse(DataMasker.isRuleApplicable(DataMaskRule.PARTIAL, false),
                "partial rule is unavailable for non-string columns");
        Assert.assertTrue(DataMasker.isRuleApplicable(DataMaskRule.PHONE, MaskColumnCategory.NUMERIC),
                "data-detected feature masks remain available for numeric columns");
        Assert.assertTrue(DataMasker.isRuleApplicable(DataMaskRule.PHONE, MaskColumnCategory.STRING),
                "character feature masks remain available for string columns");

        DataMaskConfig typedConfig = new DataMaskConfig(Map.of(
                "age", new DataMaskSpec(DataMaskRule.RANDOM_NUMBER, ""),
                "birthday", new DataMaskSpec(DataMaskRule.RANDOM_DATE, "")));
        Assert.assertNotNull(DataMasker.activeSpecAt(typedConfig, meta, 2),
                "numeric column accepts random number rule");
        Assert.assertNotNull(DataMasker.activeSpecAt(typedConfig, meta, 3),
                "date column accepts random date rule");

        DataMaskConfig mismatchedConfig = new DataMaskConfig(Map.of(
                "age", new DataMaskSpec(DataMaskRule.RANDOM_DATE, ""),
                "birthday", new DataMaskSpec(DataMaskRule.RANDOM_NUMBER, "")));
        Assert.assertNull(DataMasker.activeSpecAt(mismatchedConfig, meta, 2),
                "numeric column rejects random date rule");
        Assert.assertNull(DataMasker.activeSpecAt(mismatchedConfig, meta, 3),
                "date column rejects random number rule");
        Assert.assertTrue(DataMasker.isRuleApplicable(
                        DataMaskRule.RANDOM_NUMBER, MaskColumnCategory.NUMERIC),
                "random number applies to numeric category");
        Assert.assertTrue(DataMasker.isRuleApplicable(
                        DataMaskRule.RANDOM_DATE, MaskColumnCategory.TEMPORAL),
                "random date applies to temporal category");
        Assert.assertTrue(DataMasker.isRuleApplicable(DataMaskRule.NULL, MaskColumnCategory.OTHER),
                "NULL rule applies to every non-LOB column category");
        Assert.assertFalse(DataMasker.isRuleApplicable(DataMaskRule.PHONE, MaskColumnCategory.LOB),
                "data-detected character masks remain unavailable for LOB columns");
        Assert.assertTrue(DataMasker.isRuleApplicable(DataMaskRule.NULL, MaskColumnCategory.LOB),
                "LOB columns accept the NULL rule");
        Assert.assertFalse(DataMasker.isRuleApplicable(DataMaskRule.RANDOM_NUMBER, MaskColumnCategory.LOB),
                "LOB columns reject the random number rule");
        Assert.assertEquals(DataMaskRule.NONE,
                DataMasker.autoRuleForColumn(MaskColumnCategory.NUMERIC, DataMaskRule.PHONE),
                "auto detection ignores numeric columns even when samples look like a phone");
        Assert.assertEquals(DataMaskRule.NONE,
                DataMasker.autoRuleForColumn(MaskColumnCategory.NUMERIC, DataMaskRule.NONE),
                "auto detection does not choose random number for numeric columns");
        Assert.assertEquals(DataMaskRule.NONE,
                DataMasker.autoRuleForColumn(MaskColumnCategory.TEMPORAL, DataMaskRule.NONE),
                "auto detection does not choose random date for temporal columns");
        Assert.assertEquals(DataMaskRule.PHONE,
                DataMasker.autoRuleForColumn(MaskColumnCategory.STRING, DataMaskRule.PHONE),
                "auto detection keeps feature rule for string columns");
        Assert.assertEquals(DataMaskRule.NONE,
                DataMasker.autoRuleForColumn(MaskColumnCategory.LOB, DataMaskRule.PHONE),
                "auto detection leaves LOB columns unmasked");

        DataMaskConfig detectedPhoneConfig = new DataMaskConfig(Map.of(
                "age", new DataMaskSpec(DataMaskRule.PHONE, "")));
        Assert.assertEquals(DataMaskRule.PHONE,
                DataMaskRuleDetector.detect(List.of("13812345678", "18919122010")),
                "auto detection identifies numeric-like phone samples");
        Assert.assertNotNull(DataMasker.activeSpecAt(detectedPhoneConfig, meta, 2),
                "auto-detected feature mask remains active on numeric column");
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

    @Test
    public void maskColumnInfoMergesDisplayedDataTypes() {
        MaskColumnInfo amount = new MaskColumnInfo(
                "amount", false, MaskColumnCategory.NUMERIC, "INTEGER");
        MaskColumnInfo sameType = amount.mergeWith(new MaskColumnInfo(
                "amount", false, MaskColumnCategory.NUMERIC, "integer"));
        Assert.assertEquals("INTEGER", sameType.dataType(), "same data type is not duplicated");
        Assert.assertEquals(MaskColumnCategory.NUMERIC, sameType.category(), "same category preserved");

        MaskColumnInfo mixed = amount.mergeWith(new MaskColumnInfo(
                "amount", false, MaskColumnCategory.NUMERIC, "DECIMAL(18,2)"));
        Assert.assertEquals("INTEGER / DECIMAL(18,2)", mixed.dataType(),
                "different types are shown together for duplicate column names");

        MaskColumnInfo lob = new MaskColumnInfo("content", true, MaskColumnCategory.OTHER, "TEXT");
        Assert.assertEquals("TEXT", lob.dataType(), "LOB data type is retained for display");
        Assert.assertEquals(MaskColumnCategory.LOB, lob.category(), "LOB category is explicit");
    }

    @Test
    public void displayedDataTypeIncludesStringAndDecimalLength() throws Exception {
        String[] typeNames = {"VARCHAR", "NUMBER", "DATE", "INTEGER", "TEXT"};
        int[] jdbcTypes = {
                java.sql.Types.VARCHAR,
                java.sql.Types.NUMERIC,
                java.sql.Types.DATE,
                java.sql.Types.INTEGER,
                java.sql.Types.VARCHAR
        };
        int[] precisions = {64, 18, 10, 10, 0};
        int[] scales = {0, 4, 0, 0, 0};
        int[] displaySizes = {64, 18, 10, 10, 0};
        ResultSetMetaData meta = (ResultSetMetaData) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSetMetaData.class},
                (p, m, a) -> {
                    if (m.getName().equals("getColumnCount")) {
                        return typeNames.length;
                    }
                    int index = (int) a[0] - 1;
                    return switch (m.getName()) {
                        case "getColumnTypeName" -> typeNames[index];
                        case "getColumnType" -> jdbcTypes[index];
                        case "getPrecision" -> precisions[index];
                        case "getScale" -> scales[index];
                        case "getColumnDisplaySize" -> displaySizes[index];
                        default -> m.getReturnType().isPrimitive() ? 0 : null;
                    };
                });

        Assert.assertEquals("VARCHAR(64)", DataMasker.formatColumnType(meta, 1),
                "string type displays length");
        Assert.assertEquals("NUMBER(18,4)", DataMasker.formatColumnType(meta, 2),
                "decimal type displays precision and scale");
        Assert.assertEquals("DATE", DataMasker.formatColumnType(meta, 3),
                "date type does not display storage length");
        Assert.assertEquals("INTEGER", DataMasker.formatColumnType(meta, 4),
                "integer type does not display storage length");
        Assert.assertEquals("TEXT", DataMasker.formatColumnType(meta, 5),
                "LOB type does not display length");
    }

}
