package com.dbboys.service.datagen;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

public class RandomDataGeneratorTest {

    @Test
    public void characterRulesExposeNameIdCardAddressAndOtherGenerators() {
        ColumnsInfo nullable = column("profile", "VARCHAR", 50);
        nullable.setIsNullable(true);
        List<DataGenRule> rules = RandomDataGenerator.rulesForColumn(nullable);
        for (DataGenRule expected : new DataGenRule[]{
                DataGenRule.NAME, DataGenRule.ID_CARD, DataGenRule.BANK_CARD, DataGenRule.LICENSE_PLATE,
                DataGenRule.ADDRESS, DataGenRule.PHONE,
                DataGenRule.EMAIL, DataGenRule.USERNAME, DataGenRule.UUID, DataGenRule.RANDOM_STRING,
                DataGenRule.PASSWORD,
                DataGenRule.FIXED, DataGenRule.SKIP, DataGenRule.NULL}) {
            Assert.assertTrue(rules.contains(expected), "character rule list contains " + expected);
        }

        ColumnsInfo required = column("real_name", "VARCHAR2", 50);
        required.setIsNullable(false);
        List<DataGenRule> requiredRules = RandomDataGenerator.rulesForColumn(required);
        Assert.assertFalse(requiredRules.contains(DataGenRule.NULL), "NOT NULL column excludes NULL rule");
        Assert.assertFalse(requiredRules.contains(DataGenRule.SKIP),
                "NOT NULL column without default excludes SKIP rule");
        Assert.assertTrue(requiredRules.contains(DataGenRule.NAME), "NOT NULL name column supports NAME rule");

        required.setColDef("'guest'");
        Assert.assertTrue(RandomDataGenerator.rulesForColumn(required).contains(DataGenRule.SKIP),
                "NOT NULL column with DB default may be skipped");
    }

    @Test
    public void identityAndComputedColumnsAreSkippedAndLocked() {
        ColumnsInfo autoInc = column("id", "INT", 11);
        autoInc.setIsAutoincrement(true);
        Assert.assertTrue(RandomDataGenerator.isDatabaseGenerated(autoInc), "auto increment detected");
        Assert.assertEquals(List.of(DataGenRule.SKIP), RandomDataGenerator.rulesForColumn(autoInc),
                "auto increment defaults to locked SKIP");

        ColumnsInfo computed = column("total", "INT", 11);
        computed.setGenerationExpression("a + b");
        Assert.assertTrue(RandomDataGenerator.isDatabaseGenerated(computed), "computed column detected");
        Assert.assertEquals(List.of(DataGenRule.SKIP), RandomDataGenerator.rulesForColumn(computed),
                "computed column locked to SKIP");

        ColumnsInfo serial = column("id", "BIGSERIAL", 0);
        Assert.assertEquals(DataGenRule.SKIP, RandomDataGenerator.suggestRule(serial),
                "serial column default rule is SKIP");

        ColumnsInfo pgSeqDefault = column("id", "INTEGER", 0);
        pgSeqDefault.setColDef("nextval('seq'::regclass)");
        Assert.assertEquals(DataGenRule.SKIP, RandomDataGenerator.suggestRule(pgSeqDefault),
                "Postgres nextval default column default rule is SKIP");
    }

    @Test
    public void suggestRuleRecognizesCommonColumnNamesAndTypes() {
        Assert.assertEquals(DataGenRule.NAME, RandomDataGenerator.suggestRule(column("real_name", "VARCHAR", 30)), "real_name");
        Assert.assertEquals(DataGenRule.USERNAME, RandomDataGenerator.suggestRule(column("user_name", "VARCHAR", 30)), "user_name");
        Assert.assertEquals(DataGenRule.ID_CARD, RandomDataGenerator.suggestRule(column("id_card", "VARCHAR", 18)), "id_card");
        Assert.assertEquals(DataGenRule.ID_CARD, RandomDataGenerator.suggestRule(column("cert_no", "VARCHAR", 18)), "cert_no");
        Assert.assertEquals(DataGenRule.BANK_CARD,
                RandomDataGenerator.suggestRule(column("bank_card_no", "VARCHAR", 19)), "bank_card_no");
        Assert.assertEquals(DataGenRule.BANK_CARD,
                RandomDataGenerator.suggestRule(column("card_no", "VARCHAR", 19)), "card_no");
        Assert.assertEquals(DataGenRule.BANK_CARD,
                RandomDataGenerator.suggestRule(column("银行卡号", "VARCHAR", 19)), "银行卡号");
        Assert.assertEquals(DataGenRule.ADDRESS, RandomDataGenerator.suggestRule(column("address", "VARCHAR", 100)), "address");
        Assert.assertEquals(DataGenRule.PHONE, RandomDataGenerator.suggestRule(column("mobile", "VARCHAR", 11)), "mobile");
        Assert.assertEquals(DataGenRule.EMAIL, RandomDataGenerator.suggestRule(column("email", "VARCHAR", 64)), "email");

        ColumnsInfo numericId = column("id", "BIGINT", 20);
        numericId.setIsPK(true);
        Assert.assertEquals(DataGenRule.SEQUENCE, RandomDataGenerator.suggestRule(numericId), "numeric PK id sequence");
        String seqStart = RandomDataGenerator.defaultParameter(DataGenRule.SEQUENCE, numericId, new Random(7));
        Assert.assertNull(RandomDataGenerator.validateParameter(DataGenRule.SEQUENCE, seqStart, numericId),
                "default PK sequence start valid");

        ColumnsInfo stringId = column("id", "VARCHAR", 36);
        stringId.setIsPK(true);
        Assert.assertEquals(DataGenRule.UUID, RandomDataGenerator.suggestRule(stringId), "string PK id uuid");
        Assert.assertEquals(DataGenRule.JSON_OBJECT, RandomDataGenerator.suggestRule(column("ext", "JSONB", 0)), "jsonb");
    }

    @Test
    public void semanticGeneratorsProduceValidFormats() {
        Random random = new Random(20261220L);
        ColumnsInfo text = column("c", "VARCHAR", 100);
        Set<String> addressPlaces = new HashSet<>();
        boolean sawProvinceAddress = false;
        for (int i = 0; i < 1000; i++) {
            String name = (String) RandomDataGenerator.generate(DataGenRule.NAME, text, i + 1, "", random);
            Assert.assertTrue(name.matches("[\\u4e00-\\u9fa5]{2,3}"), "Chinese name format: " + name);

            String id = (String) RandomDataGenerator.generate(DataGenRule.ID_CARD, text, i + 1, "", random);
            Assert.assertTrue(RandomDataGenerator.isValidIdCard(id), "valid ID card checksum/date: " + id);

            String bankCard = (String) RandomDataGenerator.generate(
                    DataGenRule.BANK_CARD, text, i + 1, "", random);
            Assert.assertTrue(bankCard.matches("62[0-9]{14,17}") && bankCard.length() >= 16
                    && bankCard.length() <= 19, "bank card format: " + bankCard);
            Assert.assertTrue(RandomDataGenerator.isValidBankCardNumber(bankCard),
                    "valid bank card Luhn checksum: " + bankCard);

            String phone = (String) RandomDataGenerator.generate(DataGenRule.PHONE, text, i + 1, "", random);
            Assert.assertTrue(phone.matches("1[3-9][0-9]{9}"), "phone format: " + phone);

            String email = (String) RandomDataGenerator.generate(DataGenRule.EMAIL, text, i + 1, "", random);
            Assert.assertTrue(email.matches("[a-z0-9]+@[a-z0-9.]+"), "email format: " + email);

            String address = (String) RandomDataGenerator.generate(DataGenRule.ADDRESS, text, i + 1, "", random);
            Assert.assertTrue(address.endsWith("号") && address.length() >= 5, "address format: " + address);
            addressPlaces.add(address.replaceFirst("\\d+号$", ""));
            sawProvinceAddress |= address.contains("省") || address.contains("自治区");
        }
        Assert.assertTrue(addressPlaces.size() >= 50, "address places should be varied: " + addressPlaces.size());
        Assert.assertTrue(sawProvinceAddress, "generated addresses should include province information");

        Assert.assertTrue(RandomDataGenerator.isValidBankCardNumber("4111111111111111"),
                "known valid bank card passes Luhn check");
        Assert.assertFalse(RandomDataGenerator.isValidBankCardNumber("4111111111111112"),
                "known invalid bank card fails Luhn check");

        String knownGood = "11010519491231002X";
        Assert.assertTrue(RandomDataGenerator.isValidIdCard(knownGood), "known GB 11643 checksum example");
        Assert.assertFalse(RandomDataGenerator.isValidIdCard("110105194912310021"), "bad checksum rejected");
        Assert.assertFalse(RandomDataGenerator.isValidIdCard("11010519990231002X"), "impossible date rejected");
        Assert.assertFalse(RandomDataGenerator.isValidIdCard("123"), "short id rejected");
    }

    @Test
    public void licensePlateRuleSuggestsAndGeneratesMultiCountryFormats() {
        Assert.assertEquals(DataGenRule.LICENSE_PLATE,
                RandomDataGenerator.suggestRule(column("license_plate", "VARCHAR", 20)), "license_plate");
        Assert.assertEquals(DataGenRule.LICENSE_PLATE,
                RandomDataGenerator.suggestRule(column("plate_no", "VARCHAR", 20)), "plate_no");
        Assert.assertEquals(DataGenRule.LICENSE_PLATE,
                RandomDataGenerator.suggestRule(column("carPlate", "VARCHAR", 20)), "carPlate");
        Assert.assertEquals(DataGenRule.LICENSE_PLATE,
                RandomDataGenerator.suggestRule(column("车牌号", "VARCHAR", 20)), "车牌号");
        Assert.assertEquals(DataGenRule.NAME,
                RandomDataGenerator.suggestRule(column("template_name", "VARCHAR", 30)), "template_name not plate");

        Random random = new Random(20261227L);
        ColumnsInfo col = column("plate_no", "VARCHAR", 32);
        Set<String> prefixes = new HashSet<>();
        List<String> samples = new java.util.ArrayList<>();
        DataGenColumnPlan plan = new DataGenColumnPlan(col,
                new ColumnGenerationSpec("plate_no", DataGenRule.LICENSE_PLATE, ""));
        for (int i = 0; i < 3000; i++) {
            String plate = (String) RandomDataGenerator.generate(DataGenRule.LICENSE_PLATE, col, i + 1, "", random);
            String planned = (String) plan.generate(random, i + 1);
            Assert.assertTrue(com.dbboys.service.export.DataMaskRuleDetector.isLicensePlate(plate),
                    "generated plate recognized by mask detector: " + plate);
            Assert.assertTrue(com.dbboys.service.export.DataMaskRuleDetector.isLicensePlate(planned),
                    "planned plate recognized by mask detector: " + planned);
            Assert.assertTrue(plate.length() >= 5 && plate.length() <= 15, "plate length reasonable: " + plate);
            prefixes.add(plate.substring(0, Math.min(2, plate.length())));
            samples.add(plate);
        }
        Assert.assertEquals(com.dbboys.service.export.DataMaskRule.LICENSE_PLATE,
                com.dbboys.service.export.DataMaskRuleDetector.detect(samples),
                "generated mixed plate batch auto-detects as LICENSE_PLATE");
        Assert.assertTrue(prefixes.size() > 40, "plates cover many regions/countries: " + prefixes.size());
    }

    @Test
    public void passwordRuleSuggestsAndGeneratesComplexAsciiPasswords() {
        Assert.assertEquals(DataGenRule.PASSWORD,
                RandomDataGenerator.suggestRule(column("password", "VARCHAR", 32)), "password");
        Assert.assertEquals(DataGenRule.PASSWORD,
                RandomDataGenerator.suggestRule(column("passwd", "VARCHAR", 32)), "passwd");
        Assert.assertEquals(DataGenRule.PASSWORD,
                RandomDataGenerator.suggestRule(column("login_pwd", "VARCHAR", 32)), "login_pwd");
        Assert.assertEquals(DataGenRule.PASSWORD,
                RandomDataGenerator.suggestRule(column("用户密码", "VARCHAR", 32)), "用户密码");

        String defParam = RandomDataGenerator.defaultParameter(DataGenRule.PASSWORD, column("password", "VARCHAR", 32), new Random(1));
        Assert.assertEquals("12", defParam, "default password length is 12");
        String narrowParam = RandomDataGenerator.defaultParameter(DataGenRule.PASSWORD, column("password", "VARCHAR", 8), new Random(1));
        Assert.assertEquals("8", narrowParam, "default password length capped by narrow column length");

        Random random = new Random(20261227L);
        ColumnsInfo col = column("password", "VARCHAR", 64);
        DataGenColumnPlan plan = new DataGenColumnPlan(col,
                new ColumnGenerationSpec("password", DataGenRule.PASSWORD, "16"));
        Set<String> generated = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String p = (String) RandomDataGenerator.generate(DataGenRule.PASSWORD, col, i + 1, "16", random);
            assertComplexPassword(p, 16);
            String planned = (String) plan.generate(random, i + 1);
            assertComplexPassword(planned, 16);
            generated.add(p);
        }
        Assert.assertTrue(generated.size() > 900, "passwords are well varied: " + generated.size());

        for (int len = 1; len <= 4; len++) {
            String p = (String) RandomDataGenerator.generate(DataGenRule.PASSWORD, col, 1, String.valueOf(len), random);
            Assert.assertEquals(len, p.length(), "short password exact requested length");
        }
        ColumnsInfo utf8Budget = column("pwd", "VARCHAR", 10);
        String fitted = (String) RandomDataGenerator.generate(DataGenRule.PASSWORD, utf8Budget, 1, "20", random);
        Assert.assertTrue(fitted.length() <= 10, "password fits narrow column byte budget: " + fitted);
    }

    private static void assertComplexPassword(String p, int len) {
        Assert.assertEquals(len, p.length(), "password length matches parameter");
        Assert.assertTrue(p.chars().anyMatch(ch -> ch >= 'A' && ch <= 'Z'), "has uppercase: " + p);
        Assert.assertTrue(p.chars().anyMatch(ch -> ch >= 'a' && ch <= 'z'), "has lowercase: " + p);
        Assert.assertTrue(p.chars().anyMatch(ch -> ch >= '0' && ch <= '9'), "has digit: " + p);
        Assert.assertTrue(p.chars().anyMatch(ch -> ch < 128 && !Character.isLetterOrDigit(ch)), "has special char: " + p);
        Assert.assertTrue(p.chars().allMatch(ch -> ch < 128), "password is pure ASCII: " + p);
    }

    @Test
    public void stringLengthsFitColumnBudgetWithoutBreakingSurrogates() {
        Random random = new Random(99L);
        ColumnsInfo narrow = column("code", "VARCHAR", 10);
        String s = (String) RandomDataGenerator.generate(DataGenRule.RANDOM_STRING, narrow, 1, "20", random);
        Assert.assertEquals(10, s.length(), "random string capped to column length");

        ColumnsInfo chineseCol = column("memo", "VARCHAR", 20);
        String text = (String) RandomDataGenerator.generate(DataGenRule.RANDOM_TEXT, chineseCol, 1, "50", random);
        Assert.assertTrue(text.getBytes(StandardCharsets.UTF_8).length <= 20, "UTF-8 bytes within column budget");
        Assert.assertTrue(text.length() <= 20, "char count within column budget");

        Assert.assertEquals("a😀", RandomDataGenerator.fitUtf8("a😀b", 5), "emoji code point kept intact");
        Assert.assertEquals("a", RandomDataGenerator.fitUtf8("a😀b", 4), "partial emoji never emitted");
    }

    @Test
    public void numericSequenceTemporalBinaryAndJsonRulesWork() {
        Random random = new Random(42L);
        ColumnsInfo integerCol = column("n", "INTEGER", 10);
        for (int i = 0; i < 500; i++) {
            BigDecimal v = (BigDecimal) RandomDataGenerator.generate(DataGenRule.RANDOM_INT, integerCol, i, "10,20", random);
            Assert.assertEquals(0, v.scale(), "integer scale 0");
            Assert.assertTrue(v.compareTo(BigDecimal.TEN) >= 0 && v.compareTo(new BigDecimal(20)) <= 0, "int in range");
        }

        ColumnsInfo decimalCol = column("amount", "DECIMAL", 10);
        decimalCol.setTypeS(3);
        BigDecimal d = (BigDecimal) RandomDataGenerator.generate(DataGenRule.RANDOM_DECIMAL, decimalCol, 1, "1.5,2.5", random);
        Assert.assertEquals(3, d.scale(), "decimal uses column scale");
        Assert.assertTrue(d.compareTo(new BigDecimal("1.5")) >= 0 && d.compareTo(new BigDecimal("2.5")) <= 0, "decimal range");

        ColumnsInfo seqCol = column("seq", "VARCHAR", 10);
        Object seq1 = RandomDataGenerator.generate(DataGenRule.SEQUENCE, seqCol, 1, "100", random);
        Object seq5 = RandomDataGenerator.generate(DataGenRule.SEQUENCE, seqCol, 5, "100", random);
        Assert.assertEquals("100", seq1, "sequence on VARCHAR produces fitted text");
        Assert.assertEquals("104", seq5, "sequence fifth value on VARCHAR");

        ColumnsInfo intSeqCol = column("seq", "INT", 10);
        BigDecimal intSeq = (BigDecimal) RandomDataGenerator.generate(DataGenRule.SEQUENCE, intSeqCol, 5, "100", random);
        Assert.assertEquals(new BigDecimal("104"), intSeq, "numeric sequence returns BigDecimal");

        ColumnsInfo dateCol = column("d", "DATE", 10);
        Object date = RandomDataGenerator.generate(DataGenRule.DATE, dateCol, 1, "2023-01-01,2023-01-10", random);
        Assert.assertTrue(date instanceof Date, "DATE rule returns java.sql.Date");
        LocalDate dateValue = ((Date) date).toLocalDate();
        Assert.assertFalse(dateValue.isBefore(LocalDate.of(2023, 1, 1)) || dateValue.isAfter(LocalDate.of(2023, 1, 10)),
                "generated date inside range");

        ColumnsInfo tsCol = column("ts", "TIMESTAMP", 0);
        Object ts = RandomDataGenerator.generate(DataGenRule.DATETIME, tsCol, 1, "2023-05-01,2023-05-02", random);
        Assert.assertTrue(ts instanceof Timestamp, "DATETIME rule returns Timestamp");

        ColumnsInfo timeCol = column("t", "TIME", 0);
        Assert.assertTrue(RandomDataGenerator.generate(DataGenRule.TIME, timeCol, 1, "", random) instanceof Time,
                "TIME rule returns Time");

        ColumnsInfo blob = column("b", "BLOB", 0);
        Assert.assertEquals(32, ((byte[]) RandomDataGenerator.generate(DataGenRule.RANDOM_BYTES, blob, 1, "32", random)).length,
                "blob bytes length from parameter");
        ColumnsInfo varbinary = column("vb", "VARBINARY", 8);
        Assert.assertEquals(8, ((byte[]) RandomDataGenerator.generate(DataGenRule.RANDOM_BYTES, varbinary, 1, "64", random)).length,
                "varbinary bytes capped by column length");

        Object json = RandomDataGenerator.generate(DataGenRule.JSON_OBJECT, column("j", "JSONB", 0), 1, "", random);
        JSONObject parsed = new JSONObject((String) json);
        Assert.assertTrue(parsed.has("name") && parsed.has("age") && parsed.has("city"), "JSON object has generated fields");
    }

    @Test
    public void parameterValidationCatchesBadInput() {
        ColumnsInfo c = column("c", "VARCHAR", 20);
        Assert.assertNull(RandomDataGenerator.validateParameter(DataGenRule.RANDOM_INT, "1,100", c), "valid int range");
        Assert.assertNotNull(RandomDataGenerator.validateParameter(DataGenRule.RANDOM_INT, "10,5", c), "reversed int range");
        Assert.assertNotNull(RandomDataGenerator.validateParameter(DataGenRule.RANDOM_INT, "a,5", c), "non numeric int range");
        Assert.assertNotNull(RandomDataGenerator.validateParameter(DataGenRule.RANDOM_INT, "1.5,5", c), "decimal in int range");
        Assert.assertNotNull(RandomDataGenerator.validateParameter(DataGenRule.RANDOM_DECIMAL, "2,1", c), "reversed decimal");
        Assert.assertNotNull(RandomDataGenerator.validateParameter(DataGenRule.RANDOM_STRING, "0", c), "zero length");
        Assert.assertNotNull(RandomDataGenerator.validateParameter(DataGenRule.RANDOM_STRING, "abc", c), "text length");
        Assert.assertNotNull(RandomDataGenerator.validateParameter(DataGenRule.SEQUENCE, "x", c), "bad sequence start");
        Assert.assertNull(RandomDataGenerator.validateParameter(DataGenRule.SEQUENCE, "-10", c), "negative sequence allowed");

        Assert.assertNotNull(RandomDataGenerator.validateParameter(DataGenRule.DATE, "2024-02-30,2024-03-01", c),
                "strict calendar date validation");
        Assert.assertNotNull(RandomDataGenerator.validateParameter(DataGenRule.DATE, "2024-03-02,2024-03-01", c),
                "date range start after end rejected");
        Assert.assertNull(RandomDataGenerator.validateParameter(DataGenRule.DATE, "2024-01-01,2024-01-02", c),
                "valid date range");
        Assert.assertNull(RandomDataGenerator.validateParameter(DataGenRule.DATE, "", c), "blank date range uses default");

        ColumnsInfo reqNum = column("n", "INT", 0);
        reqNum.setIsNullable(false);
        Assert.assertNotNull(RandomDataGenerator.validateParameter(DataGenRule.FIXED, " ", reqNum),
                "required numeric fixed value cannot be blank");
        Assert.assertNull(RandomDataGenerator.validateParameter(DataGenRule.FIXED, "5", reqNum), "valid fixed numeric");
    }

    @Test
    public void allRuleLabelsResolveInChineseAndEnglish() {
        Locale original = I18n.getLocale();
        try {
            I18n.setLocale(Locale.CHINA);
            for (DataGenRule rule : DataGenRule.values()) {
                Assert.assertNotNull(rule.label(), "rule label non null");
                Assert.assertFalse(rule.label().isBlank(), "rule label non blank: " + rule.name());
                if (rule.takesParameter()) {
                    Assert.assertFalse(rule.paramKind().prompt().isEmpty(), "param prompt non blank: " + rule.name());
                }
            }
            I18n.setLocale(Locale.ENGLISH);
            Assert.assertEquals("Generate", I18n.t("metadata.datagen.generate", "生成"),
                    "generate label resolves");
            Assert.assertNotEquals(DataGenRule.NAME.label(), "", "english name label non empty");
        } finally {
            I18n.setLocale(original);
        }
    }

    @Test
    public void columnTypeDisplayOmitsLengthForGbaseMysqlTimestampAndIntegers() {
        ColumnsInfo gbTimestamp = column("ts_col", "TIMESTAMP", 26);
        gbTimestamp.setTypeP(26);
        Assert.assertEquals("TIMESTAMP", RandomDataGenerator.formatColumnType(gbTimestamp),
                "GBase 8s MySQL TIMESTAMP display length must not be appended");

        ColumnsInfo dt = column("dt_col", "DATETIME", 19);
        dt.setTypeP(0);
        Assert.assertEquals("DATETIME", RandomDataGenerator.formatColumnType(dt), "DATETIME length omitted");
        Assert.assertEquals("DATE", RandomDataGenerator.formatColumnType(column("d_col", "DATE", 10)),
                "DATE length omitted");
        Assert.assertEquals("INT", RandomDataGenerator.formatColumnType(column("n", "INT", 4)),
                "INT storage length omitted");

        Assert.assertEquals("VARCHAR2(50)", RandomDataGenerator.formatColumnType(column("vc", "VARCHAR2", 50)),
                "VARCHAR length kept");
        ColumnsInfo dec = column("amt", "DECIMAL", 0);
        dec.setTypeP(10);
        dec.setTypeS(2);
        Assert.assertEquals("DECIMAL(10,2)", RandomDataGenerator.formatColumnType(dec), "DECIMAL precision/scale kept");
        Assert.assertEquals("timestamp(3)", RandomDataGenerator.formatColumnType(column("t2", "timestamp(3)", 4)),
                "explicit type definition precision preserved");
        Assert.assertEquals("", RandomDataGenerator.formatColumnType(null), "null column type empty");
    }

    @Test
    public void gbase8sTextAndByteAreLargeObjectsWithoutDisplayedOrAppliedLength() {
        ColumnsInfo text = column("content", "TEXT", 5);
        text.setTypeP(5);
        ColumnsInfo bytes = column("payload", "BYTE", 4);
        bytes.setTypeP(4);

        Assert.assertEquals("TEXT", RandomDataGenerator.formatColumnType(text),
                "GBase 8s TEXT does not display storage length");
        Assert.assertEquals("BYTE", RandomDataGenerator.formatColumnType(bytes),
                "GBase 8s BYTE does not display storage length");
        Assert.assertEquals("TEXT", RandomDataGenerator.formatColumnType(column("legacy", "TEXT(123)", 123)),
                "LOB parameter is stripped from displayed type");
        Assert.assertEquals("30", RandomDataGenerator.defaultParameter(
                        DataGenRule.RANDOM_TEXT, text, new Random(1)),
                "TEXT ignores storage collength when choosing default content length");
        Assert.assertEquals("16", RandomDataGenerator.defaultParameter(
                        DataGenRule.RANDOM_BYTES, bytes, new Random(1)),
                "BYTE ignores storage collength when choosing default byte length");

        String generatedText = (String) RandomDataGenerator.generate(
                DataGenRule.RANDOM_TEXT, text, 1, "30", new Random(2));
        Assert.assertTrue(generatedText.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 5,
                "TEXT content is not truncated by the internal collength value");
        Assert.assertEquals(16, ((byte[]) RandomDataGenerator.generate(
                        DataGenRule.RANDOM_BYTES, bytes, 1, "16", new Random(3))).length,
                "BYTE content is not truncated by the internal collength value");
    }

    @Test
    public void oracleNumberDefaultRuleAndRangeRespectPrecisionAndScale() {
        ColumnsInfo n3 = oracleNumber(3, 0);
        Assert.assertEquals(DataGenRule.RANDOM_INT, RandomDataGenerator.suggestRule(n3),
                "NUMBER(3) defaults to integer rule");
        String n3IntDefault = RandomDataGenerator.defaultParameter(DataGenRule.RANDOM_INT, n3, new Random(1));
        Assert.assertEquals("0,999", n3IntDefault, "NUMBER(3) default int range max is 999");
        assertSamplesFitOracleNumber(DataGenRule.RANDOM_INT, n3, n3IntDefault, 3, 0, 3000);
        String n3DecimalRuleDefault = RandomDataGenerator.defaultParameter(DataGenRule.RANDOM_DECIMAL, n3, new Random(1));
        Assert.assertEquals("0,999", n3DecimalRuleDefault, "manual decimal rule on NUMBER(3) also capped to 999");
        assertSamplesFitOracleNumber(DataGenRule.RANDOM_DECIMAL, n3, n3DecimalRuleDefault, 3, 0, 2000);
        assertSamplesFitOracleNumber(DataGenRule.RANDOM_INT, n3, "", 3, 0, 1000);

        ColumnsInfo n5_2 = oracleNumber(5, 2);
        Assert.assertEquals(DataGenRule.RANDOM_DECIMAL, RandomDataGenerator.suggestRule(n5_2),
                "NUMBER(5,2) defaults to decimal rule");
        String n5Default = RandomDataGenerator.defaultParameter(DataGenRule.RANDOM_DECIMAL, n5_2, new Random(1));
        Assert.assertEquals("0.00,999.99", n5Default, "NUMBER(5,2) default decimal range");
        assertSamplesFitOracleNumber(DataGenRule.RANDOM_DECIMAL, n5_2, n5Default, 5, 2, 3000);

        ColumnsInfo n3_2 = oracleNumber(3, 2);
        String n3_2Default = RandomDataGenerator.defaultParameter(DataGenRule.RANDOM_DECIMAL, n3_2, new Random(1));
        Assert.assertEquals("0.00,9.99", n3_2Default, "NUMBER(3,2) decimal max is 9.99");
        assertSamplesFitOracleNumber(DataGenRule.RANDOM_DECIMAL, n3_2, n3_2Default, 3, 2, 2000);
        String n3_2IntDefault = RandomDataGenerator.defaultParameter(DataGenRule.RANDOM_INT, n3_2, new Random(1));
        Assert.assertEquals("0,9", n3_2IntDefault, "integer values fitting NUMBER(3,2) max out at 9");
        assertSamplesFitOracleNumber(DataGenRule.RANDOM_INT, n3_2, n3_2IntDefault, 3, 2, 2000);

        ColumnsInfo n2_2 = oracleNumber(2, 2);
        String n2_2Default = RandomDataGenerator.defaultParameter(DataGenRule.RANDOM_DECIMAL, n2_2, new Random(1));
        Assert.assertEquals("0.00,0.99", n2_2Default, "NUMBER(2,2) has zero integer digits and max 0.99");
        assertSamplesFitOracleNumber(DataGenRule.RANDOM_DECIMAL, n2_2, n2_2Default, 2, 2, 2000);
        String n2_2IntDefault = RandomDataGenerator.defaultParameter(DataGenRule.RANDOM_INT, n2_2, new Random(1));
        Assert.assertEquals("0,0", n2_2IntDefault, "only integer fitting NUMBER(2,2) is 0");
        assertSamplesFitOracleNumber(DataGenRule.RANDOM_INT, n2_2, n2_2IntDefault, 2, 2, 100);

        String n1Default = RandomDataGenerator.defaultParameter(DataGenRule.RANDOM_INT, oracleNumber(1, 0), new Random(1));
        Assert.assertEquals("0,9", n1Default, "NUMBER(1) default range 0..9");
        assertSamplesFitOracleNumber(DataGenRule.RANDOM_INT, oracleNumber(1, 0), n1Default, 1, 0, 1000);

        ColumnsInfo unconstrained = oracleNumber(0, 0);
        Assert.assertEquals(DataGenRule.RANDOM_INT, RandomDataGenerator.suggestRule(unconstrained),
                "unconstrained NUMBER with scale 0 defaults to integer rule");
        String unconstrainedDefault = RandomDataGenerator.defaultParameter(DataGenRule.RANDOM_INT, unconstrained, new Random(1));
        assertSamplesFitOracleNumber(DataGenRule.RANDOM_INT, unconstrained, unconstrainedDefault, 38, 0, 500);

        ColumnsInfo decimal = column("amount", "DECIMAL", 0);
        decimal.setTypeP(4);
        decimal.setTypeS(1);
        String decDefault = RandomDataGenerator.defaultParameter(DataGenRule.RANDOM_DECIMAL, decimal, new Random(1));
        Assert.assertEquals("0.0,999.9", decDefault, "DECIMAL(4,1) default range fits precision");
        assertSamplesFitOracleNumber(DataGenRule.RANDOM_DECIMAL, decimal, decDefault, 4, 1, 1000);
    }

    @Test
    public void sequenceDefaultStartFitsSmallPrecisionPrimaryKeys() {
        ColumnsInfo pkN3 = oracleNumber(3, 0);
        pkN3.setIsPK(true);
        String startN3 = RandomDataGenerator.defaultParameter(DataGenRule.SEQUENCE, pkN3, new Random(5));
        assertSamplesFitOracleNumber(DataGenRule.SEQUENCE, pkN3, startN3, 3, 0, 500);

        ColumnsInfo pkSmall = column("id", "SMALLINT", 2);
        pkSmall.setIsPK(true);
        Assert.assertEquals("1", RandomDataGenerator.defaultParameter(DataGenRule.SEQUENCE, pkSmall, new Random(5)),
                "SMALLINT PK sequence starts at 1 instead of exceeding capacity");

        ColumnsInfo pkBig = column("id", "BIGINT", 8);
        pkBig.setIsPK(true);
        String startBig = RandomDataGenerator.defaultParameter(DataGenRule.SEQUENCE, pkBig, new Random(5));
        long bigStart = Long.parseLong(startBig);
        Assert.assertTrue(bigStart >= 1 && bigStart <= 90_000_000L, "BIGINT PK random start stays in safe range");
        BigDecimal lastSeq = (BigDecimal) RandomDataGenerator.generate(DataGenRule.SEQUENCE, pkBig, 100000, startBig, new Random(1));
        Assert.assertTrue(lastSeq.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) < 0, "sequence within BIGINT capacity");
    }

    private static ColumnsInfo oracleNumber(int precision, int scale) {
        ColumnsInfo c = column("num_col", "NUMBER", 22);
        c.setTypeP(precision);
        c.setTypeS(scale);
        return c;
    }

    private static void assertSamplesFitOracleNumber(DataGenRule rule, ColumnsInfo column,
                                                     String parameter, int precision, int scale, int count) {
        Random random = new Random(20261220L);
        java.math.BigDecimal bound = java.math.BigDecimal.ONE.scaleByPowerOfTen(precision - scale);
        for (int i = 0; i < count; i++) {
            Object raw = RandomDataGenerator.generate(rule, column, i + 1, parameter, random);
            Assert.assertTrue(raw instanceof java.math.BigDecimal, "numeric rule returns BigDecimal");
            java.math.BigDecimal value = (java.math.BigDecimal) raw;
            java.math.BigDecimal scaled = value.setScale(scale, java.math.RoundingMode.UNNECESSARY);
            Assert.assertTrue(scaled.abs().compareTo(bound) < 0,
                    "value " + value + " must fit NUMBER(" + precision + "," + scale + ")");
        }
    }

    private static ColumnsInfo column(String name, String type, int length) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName(name);
        c.setColType(type);
        c.setColLength(length);
        return c;
    }
}
