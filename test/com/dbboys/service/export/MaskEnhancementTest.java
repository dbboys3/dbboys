package com.dbboys.service.export;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import java.util.Map;

public class MaskEnhancementTest {

    @Test
    public void precisionNumberRangeFitsDecimalPrecisionAndScale() {
        String intRange = DataMasker.numberRangeForPrecisionScale(5, 0);
        Assert.assertNotNull(intRange, "int precision 5 gives range");
        Assert.assertNull(DataMasker.validateParameter(DataMaskRule.RANDOM_NUMBER, intRange), "int range valid");
        BigDecimal maxInt = new BigDecimal(intRange.split(",")[1]);
        Assert.assertTrue(maxInt.compareTo(new BigDecimal("99999")) <= 0 && maxInt.compareTo(BigDecimal.ONE) > 0,
                "int range max within 5 digits");

        String decRange = DataMasker.numberRangeForPrecisionScale(5, 2);
        Assert.assertNull(DataMasker.validateParameter(DataMaskRule.RANDOM_NUMBER, decRange), "decimal range valid");
        BigDecimal maxDec = new BigDecimal(decRange.split(",")[1]);
        Assert.assertEquals(2, maxDec.scale(), "scale 2 preserved");
        Assert.assertTrue(maxDec.compareTo(new BigDecimal("999")) <= 0, "3 integer digits max fits DECIMAL(5,2)");

        Assert.assertNull(DataMasker.numberRangeForPrecisionScale(0, 0), "unknown precision returns null");
        Assert.assertNull(DataMasker.numberRangeForPrecisionScale(3, 3), "zero integer digits returns null");
    }

    @Test
    public void preparedMaskCompilesParamsOnceAndSupportsConsistentMode() {
        DataMaskSpec partial = new DataMaskSpec(DataMaskRule.PARTIAL, "3,4");
        Assert.assertEquals("138****5678", DataMasker.compile(partial).apply("13812345678"),
                "prepared PARTIAL matches legacy output");

        DataMaskSpec randNum = new DataMaskSpec(DataMaskRule.RANDOM_NUMBER, "10,20");
        DataMasker.PreparedMask c1 = DataMasker.compile(randNum);
        DataMasker.PreparedMask c2 = DataMasker.compile(randNum);
        Object v1 = c1.apply("order-42");
        Object v2 = c2.apply("order-42");
        Assert.assertEquals(v1, v2, "consistent random number maps same input to same output across instances/tables");
        Assert.assertTrue(v1 instanceof BigDecimal, "random number returns BigDecimal directly");
        BigDecimal num = (BigDecimal) v1;
        Assert.assertTrue(num.compareTo(new BigDecimal("10")) >= 0 && num.compareTo(new BigDecimal("20")) <= 0,
                "consistent number stays in range");

        DataMaskSpec randDate = new DataMaskSpec(DataMaskRule.RANDOM_DATE, "2024-01-01,2024-12-31");
        Object d1 = DataMasker.compile(randDate).apply("user-1");
        Object d2 = DataMasker.compile(randDate).apply("user-1");
        Assert.assertEquals(d1, d2, "consistent random date maps same input to same date");
        Assert.assertTrue(d1.toString().startsWith("2024-"), "date stays inside 2024 range");

        DataMaskSpec nullSpec = new DataMaskSpec(DataMaskRule.NULL, "");
        Assert.assertNull(DataMasker.compile(nullSpec).apply("abc"), "NULL prepared mask clears value");
        Assert.assertNull(DataMasker.compile(randNum).apply(null), "null input stays null");
    }

    @Test
    public void unifiedClassifierMatchesDataMaskerCategories() {
        ResultSetMetaData varcharMeta = metaWith(Types.VARCHAR, "VARCHAR", 20, 0, true);
        Assert.assertEquals(MaskColumnCategory.STRING, MaskColumnClassifier.fromMetaData(varcharMeta, 1),
                "VARCHAR classified as STRING");
        Assert.assertEquals(DataMasker.columnCategory(varcharMeta, 1), MaskColumnClassifier.fromMetaData(varcharMeta, 1),
                "DataMasker delegates to unified classifier");
        Assert.assertEquals(MaskColumnCategory.NUMERIC,
                MaskColumnClassifier.fromMetaData(metaWith(Types.DECIMAL, "DECIMAL", 10, 2, true), 1), "DECIMAL numeric");
        Assert.assertEquals(MaskColumnCategory.TEMPORAL,
                MaskColumnClassifier.fromMetaData(metaWith(Types.TIMESTAMP, "TIMESTAMP", 19, 0, true), 1), "TIMESTAMP temporal");
        Assert.assertEquals(MaskColumnCategory.LOB,
                MaskColumnClassifier.fromMetaData(metaWith(Types.CLOB, "CLOB", 0, 0, true), 1), "CLOB large object");
        Assert.assertEquals(MaskColumnCategory.STRING, MaskColumnClassifier.fromTypeName("varchar"), "varchar typeName string");
    }

    @Test
    public void autoDetectReturnsNoneWhenNoPatternMatches() {
        List<String> nonSensitive = List.of("hello world value", "another generic text entry");
        Assert.assertEquals(DataMaskRule.NONE,
                ExportPreferences.selectAutoMaskRule(MaskColumnCategory.STRING, "AUTO",
                        DataMaskRule.NONE, DataMaskRule.NONE, DataMaskRule.NONE, nonSensitive),
                "AUTO unmatched defaults to NONE (no masking)");
        Assert.assertEquals(DataMaskRule.NONE,
                ExportPreferences.selectAutoMaskRule(MaskColumnCategory.STRING, "AUTO",
                        DataMaskRule.NONE, DataMaskRule.NONE, DataMaskRule.NONE, nonSensitive, "note_col"),
                "7-arg overload with columnName also returns NONE when nothing detected");
    }

    @Test
    public void englishSensitivePatternsDetected() {
        Assert.assertEquals(DataMaskRule.NAME,
                DataMaskRuleDetector.detect(List.of("John Smith", "Emily Davis", "Michael Brown")),
                "common English full names detected as NAME");
        String maskedName = DataMasker.applyMask("John Smith", new DataMaskSpec(DataMaskRule.NAME, ""));
        Assert.assertEquals("John Smith".length(), maskedName.length(), "English name mask keeps length");
        Assert.assertTrue(maskedName.contains("*"), "English name mask hides part with star");
        Assert.assertEquals(DataMaskRule.NONE,
                DataMaskRuleDetector.detect(List.of("hello world", "open file")),
                "ordinary lowercase English phrases not mistaken as names");
        Assert.assertEquals(DataMaskRule.PHONE,
                DataMaskRuleDetector.detect(List.of("+1-202-555-0173", "+1-303-555-0144")),
                "international phone with + country code detected as PHONE");
        Assert.assertEquals(DataMaskRule.PHONE,
                DataMaskRuleDetector.detect(List.of("202-555-0173", "303-555-0144")),
                "US xxx-xxx-xxxx phone format detected as PHONE");
        Assert.assertEquals(DataMaskRule.ADDRESS,
                DataMaskRuleDetector.detect(List.of("123 Main Street, Apt 4", "45 Baker Street London")),
                "English street address detected as ADDRESS");
    }

    @Test
    public void detectorUsesColumnNamePriorAndPhoneSeparators() {
        Assert.assertEquals(DataMaskRule.PHONE, DataMaskRuleDetector.detect("mobile_no", List.of("13812345678", "not-a-phone")),
                "column name prior boosts 50 percent phone match");
        Assert.assertEquals(DataMaskRule.NONE, DataMaskRuleDetector.detect("remark_note", List.of("13812345678", "not-a-phone")),
                "unrelated column without hint keeps strict 0.6 threshold");
        Assert.assertEquals(DataMaskRule.PHONE, DataMaskRuleDetector.detect(List.of("138-1234-5678", "139-0000-1111")),
                "phone separators ignored in pattern match");
    }

    @Test
    public void fromSamplesGuardsNotNullColumnsAndFitsNumericRange() {
        ResultSetMetaData notNullVarchar = metaWith(Types.VARCHAR, "VARCHAR", 10, 0, false);
        DataMaskConfig nullOnNotNull = DefaultMaskConfigBuilder.fromSamples(notNullVarchar, Map.of(),
                new DefaultMaskConfigBuilder.RuleSet("NULL", DataMaskRule.NONE, DataMaskRule.NONE, DataMaskRule.NONE), List.of());
        Assert.assertTrue(!nullOnNotNull.hasActiveRules(),
                "NULL rule on NOT NULL string column with empty replacements leaves column unmasked");

        ResultSetMetaData nullableVarchar = metaWith(Types.VARCHAR, "VARCHAR", 10, 0, true);
        DataMaskConfig nullOnNullable = DefaultMaskConfigBuilder.fromSamples(nullableVarchar, Map.of(),
                new DefaultMaskConfigBuilder.RuleSet("NULL", DataMaskRule.NONE, DataMaskRule.NONE, DataMaskRule.NONE), List.of());
        Assert.assertEquals(DataMaskRule.NULL, nullOnNullable.asMap().get("col1").rule(),
                "NULL rule on nullable string column stays NULL");

        ResultSetMetaData notNullNumeric = metaWith(Types.INTEGER, "INTEGER", 10, 0, false);
        DataMaskConfig nullOnNotNullNum = DefaultMaskConfigBuilder.fromSamples(notNullNumeric, Map.of(),
                new DefaultMaskConfigBuilder.RuleSet("NONE", DataMaskRule.NULL, DataMaskRule.NONE, DataMaskRule.NONE), List.of());
        Assert.assertTrue(!nullOnNotNullNum.hasActiveRules(), "NULL rule on NOT NULL numeric column skips NULL mask");

        ResultSetMetaData num5 = metaWith(Types.DECIMAL, "DECIMAL", 5, 0, true);
        DataMaskConfig fittedNum = DefaultMaskConfigBuilder.fromSamples(num5, Map.of(),
                new DefaultMaskConfigBuilder.RuleSet("NONE", DataMaskRule.RANDOM_NUMBER, DataMaskRule.NONE, DataMaskRule.NONE), List.of());
        Assert.assertEquals("1,99999", fittedNum.asMap().get("col1").parameter(),
                "RANDOM_NUMBER default parameter fitted to DECIMAL(5,0)");
    }

    @Test
    public void fromSamplesWithExplicitReplacementsWorksWhenAutoRuleMisses() {
        ResultSetMetaData stringMeta = metaWith(Types.VARCHAR, "VARCHAR", 20, 0, true);
        List<StringReplacer.Rule> replaceRules = List.of(new StringReplacer.Rule("刘一梁", "已保密姓名"));
        DataMaskConfig config = DefaultMaskConfigBuilder.fromSamples(stringMeta, Map.of(),
                new DefaultMaskConfigBuilder.RuleSet("AUTO", DataMaskRule.NONE, DataMaskRule.NONE, DataMaskRule.NONE),
                replaceRules);
        DataMaskSpec spec = config.findSpec("col1", "col1");
        Assert.assertNotNull(spec, "string column keeps replacement-only spec even when AUTO finds nothing");
        Assert.assertEquals("已保密姓名", DataMasker.applyMask("刘一梁", spec),
                "fromSamples attaches replacements to string specs and DataMasker applies them on NONE rule");
    }

    @Test
    public void jdbcBuildWorksWithClosedResultSetMetaInsideTryAndExplicitRules() throws Exception {
        DefaultMaskConfigBuilder.RuleSet rules = new DefaultMaskConfigBuilder.RuleSet(
                "AUTO", DataMaskRule.NONE, DataMaskRule.NONE, DataMaskRule.NONE);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE m_demo (phone VARCHAR(20), amount INTEGER)");
                st.execute("INSERT INTO m_demo VALUES ('13812345678', 1), ('13911112222', 2)");
            }
            DataMaskConfig config = DefaultMaskConfigBuilder.build(conn, "select * from m_demo", null, rules);
            Assert.assertEquals(1, config.asMap().size(), "only phone column auto-masked");
            Assert.assertEquals(DataMaskRule.PHONE, config.findSpec("phone", "phone").rule(), "phone spec present");
            Assert.assertTrue(!config.hasActiveRules() == false, "config has active rules");
        }
    }

    @Test
    public void stringReplacerJsonRoundTripAndSequentialApply() {
        List<StringReplacer.Rule> rules = List.of(
                new StringReplacer.Rule("abc", "123"),
                new StringReplacer.Rule("123", "XYZ"),
                new StringReplacer.Rule("", "ignored"));
        String json = StringReplacer.toJson(rules);
        Assert.assertTrue(json.startsWith("[") && json.contains("\"from\""), "json array of objects format");
        List<StringReplacer.Rule> parsed = StringReplacer.fromJson(json);
        Assert.assertEquals(2, parsed.size(), "blank from rules skipped on json load");
        Assert.assertEquals("XYZ-OK", StringReplacer.apply("abc-OK", parsed),
                "sequential literal replacement runs in list order (abc->123->XYZ)");
        Assert.assertEquals("", StringReplacer.apply("123", List.of(new StringReplacer.Rule("123", ""))),
                "empty replacement target deletes matched text");
        Assert.assertEquals("raw", StringReplacer.apply("raw", List.of()), "empty rules keep input unchanged");
        Assert.assertTrue(StringReplacer.fromJson("not-json").isEmpty(), "bad json tolerated as empty list");
    }

    @Test
    public void replacementsApplyBeforeCharMaskOnlyInSpecDrivenMask() {
        List<StringReplacer.Rule> rules = List.of(new StringReplacer.Rule("138", "000"));
        DataMaskSpec spec = new DataMaskSpec(DataMaskRule.PARTIAL, "3,4", rules);
        Assert.assertEquals("000****5678", DataMasker.applyMask("13812345678", spec),
                "replaces string first, then applies PARTIAL mask on replaced value");
        DataMaskSpec legacyTwoArg = new DataMaskSpec(DataMaskRule.PARTIAL, "3,4");
        Assert.assertEquals("138****5678", DataMasker.applyMask("13812345678", legacyTwoArg),
                "2-arg DataMaskSpec carries empty replacements so legacy callers unaffected");
        Assert.assertNull(DataMasker.maskValue("13812345678",
                new DataMaskSpec(DataMaskRule.NULL, "", rules)),
                "NULL rule stays NULL rather than replaced text");
    }

    @Test
    public void fromSamplesUsesDefaultPartialParameter() {
        ResultSetMetaData varcharMeta = metaWith(Types.VARCHAR, "VARCHAR", 10, 0, true);
        DataMaskConfig config = DefaultMaskConfigBuilder.fromSamples(varcharMeta, Map.of(),
                new DefaultMaskConfigBuilder.RuleSet("PARTIAL", DataMaskRule.NONE, DataMaskRule.NONE, DataMaskRule.NONE), List.of());
        Assert.assertEquals(DataMasker.defaultParameter(DataMaskRule.PARTIAL), config.asMap().get("col1").parameter(),
                "PARTIAL parameter uses rule default parameter");
    }

    @Test
    public void replacementRunsOnStringEvenWhenMaskRuleIsNone() {
        List<StringReplacer.Rule> rules = List.of(new StringReplacer.Rule("刘一梁", "已保密姓名"));
        DataMaskSpec onlyReplace = new DataMaskSpec(DataMaskRule.NONE, "", rules);
        Assert.assertTrue(onlyReplace.isActive(), "replacement-only NONE spec counts as active config entry");
        DataMaskConfig cfg = new DataMaskConfig(Map.of("name_col", onlyReplace));
        Assert.assertTrue(cfg.hasActiveRules(), "config retains replacement-only spec");
        Assert.assertEquals("叫已保密姓名吧", DataMasker.applyMask("叫刘一梁吧", cfg.findSpec("name_col", null)),
                "string replacement applies even when subsequent mask rule is NONE");
        Object prepOut = DataMasker.compile(onlyReplace).apply("刘一梁来了");
        Assert.assertEquals("已保密姓名来了", prepOut, "migration PreparedMask also replaces on NONE rule");
        DataMaskSpec plainNone = new DataMaskSpec(DataMaskRule.NONE, "");
        Assert.assertTrue(!plainNone.isActive(), "plain 2-arg NONE spec stays inactive as before");
        Assert.assertEquals("原文", DataMasker.applyMask("原文", plainNone), "plain NONE leaves text unchanged");
    }

    @Test
    public void replacementsDoNotAffectRandomOrNullRules() {
        List<StringReplacer.Rule> rules = List.of(new StringReplacer.Rule("42", "99"));
        Assert.assertEquals(new BigDecimal("5"), DataMasker.maskValue("42",
                new DataMaskSpec(DataMaskRule.RANDOM_NUMBER, "5,5", rules)),
                "RANDOM_NUMBER ignores string replacements");
        Assert.assertNull(DataMasker.maskValue("42",
                new DataMaskSpec(DataMaskRule.NULL, "", rules)), "NULL rule ignores replacements");
    }

    @Test
    public void activeRulesSummaryContainsOnlyNamesAndRuleTypes() {


        DataMaskConfig config = new DataMaskConfig(Map.of("secret_col",
                new DataMaskSpec(DataMaskRule.PHONE, "")));
        String summary = DefaultMaskConfigBuilder.activeRulesSummary(config);
        Assert.assertTrue(summary.contains("secret_col") && summary.contains("PHONE"), "summary names column and rule");
        Assert.assertTrue(!summary.contains("138"), "summary contains no sample values");
    }

    private static ResultSetMetaData metaWith(int jdbcType, String typeName, int precision, int scale, boolean nullable) {
        InvocationHandler h = (proxy, method, args) -> switch (method.getName()) {
            case "getColumnType" -> jdbcType;
            case "getColumnTypeName" -> typeName;
            case "getColumnLabel", "getColumnName" -> "col1";
            case "getColumnCount" -> 1;
            case "getPrecision" -> precision;
            case "getScale" -> scale;
            case "isNullable" -> nullable ? ResultSetMetaData.columnNullable : ResultSetMetaData.columnNoNulls;
            case "toString" -> "MetaProxy";
            case "hashCode" -> 1;
            case "equals" -> false;
            default -> defaultValue(method.getReturnType());
        };
        return (ResultSetMetaData) Proxy.newProxyInstance(
                MaskEnhancementTest.class.getClassLoader(), new Class<?>[]{ResultSetMetaData.class}, h);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}
