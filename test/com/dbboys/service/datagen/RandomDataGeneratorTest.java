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
import java.util.List;
import java.util.Locale;
import java.util.Random;

public class RandomDataGeneratorTest {

    @Test
    public void characterRulesExposeNameIdCardAddressAndOtherGenerators() {
        ColumnsInfo nullable = column("profile", "VARCHAR", 50);
        nullable.setIsNullable(true);
        List<DataGenRule> rules = RandomDataGenerator.rulesForColumn(nullable);
        for (DataGenRule expected : new DataGenRule[]{
                DataGenRule.NAME, DataGenRule.ID_CARD, DataGenRule.ADDRESS, DataGenRule.PHONE,
                DataGenRule.EMAIL, DataGenRule.USERNAME, DataGenRule.UUID, DataGenRule.RANDOM_STRING,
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
        for (int i = 0; i < 1000; i++) {
            String name = (String) RandomDataGenerator.generate(DataGenRule.NAME, text, i + 1, "", random);
            Assert.assertTrue(name.matches("[\\u4e00-\\u9fa5]{2,3}"), "Chinese name format: " + name);

            String id = (String) RandomDataGenerator.generate(DataGenRule.ID_CARD, text, i + 1, "", random);
            Assert.assertTrue(RandomDataGenerator.isValidIdCard(id), "valid ID card checksum/date: " + id);

            String phone = (String) RandomDataGenerator.generate(DataGenRule.PHONE, text, i + 1, "", random);
            Assert.assertTrue(phone.matches("1[3-9][0-9]{9}"), "phone format: " + phone);

            String email = (String) RandomDataGenerator.generate(DataGenRule.EMAIL, text, i + 1, "", random);
            Assert.assertTrue(email.matches("[a-z0-9]+@[a-z0-9.]+"), "email format: " + email);

            String address = (String) RandomDataGenerator.generate(DataGenRule.ADDRESS, text, i + 1, "", random);
            Assert.assertTrue(address.endsWith("号") && address.length() >= 5, "address format: " + address);
        }

        String knownGood = "11010519491231002X";
        Assert.assertTrue(RandomDataGenerator.isValidIdCard(knownGood), "known GB 11643 checksum example");
        Assert.assertFalse(RandomDataGenerator.isValidIdCard("110105194912310021"), "bad checksum rejected");
        Assert.assertFalse(RandomDataGenerator.isValidIdCard("11010519990231002X"), "impossible date rejected");
        Assert.assertFalse(RandomDataGenerator.isValidIdCard("123"), "short id rejected");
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

    private static ColumnsInfo column(String name, String type, int length) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName(name);
        c.setColType(type);
        c.setColLength(length);
        return c;
    }
}
