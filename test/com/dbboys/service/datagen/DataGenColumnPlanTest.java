package com.dbboys.service.datagen;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.Random;

public class DataGenColumnPlanTest {

    private static ColumnsInfo column(String name, String type, int colLength) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName(name);
        c.setColType(type);
        c.setColLength(colLength);
        return c;
    }

    @Test
    public void numericAndSequencePlansMatchRangeAndRowIndex() {
        ColumnsInfo intCol = column("age", "INT", 0);
        DataGenColumnPlan intPlan = new DataGenColumnPlan(intCol,
                new ColumnGenerationSpec("age", DataGenRule.RANDOM_INT, "-50,50"));
        Random r = new Random(42);
        for (int i = 0; i < 500; i++) {
            Object v = intPlan.generate(r, i + 1);
            Assert.assertTrue(v instanceof BigDecimal, "int rule returns BigDecimal");
            BigDecimal bd = (BigDecimal) v;
            Assert.assertTrue(bd.scale() == 0, "int scale is 0");
            Assert.assertTrue(bd.compareTo(new BigDecimal(-50)) >= 0 && bd.compareTo(new BigDecimal(50)) <= 0,
                    "int within range: " + bd);
        }

        DataGenColumnPlan seqPlan = new DataGenColumnPlan(intCol,
                new ColumnGenerationSpec("age", DataGenRule.SEQUENCE, "1000"));
        Assert.assertEquals(0, seqPlan.generate(r, 1).toString().compareTo("1000") == 0 ? 0 : -1,
                "sequence row 1 = 1000");
        Assert.assertTrue(new BigDecimal("1000").equals(seqPlan.generate(r, 1)), "sequence first row exact");
        Assert.assertTrue(new BigDecimal("1099").equals(seqPlan.generate(r, 100)), "sequence row 100 exact");

        // 模拟多线程分片：不同 worker 使用各自行号区间，结果唯一且衔接
        Random workerRandom = new Random();
        Assert.assertTrue(new BigDecimal("1025").equals(seqPlan.generate(workerRandom, 26)),
                "worker slice offset sequence value");
    }

    @Test
    public void stringAndBinaryLengthsAreBounded() {
        ColumnsInfo varchar = column("code", "VARCHAR(12)", 12);
        DataGenColumnPlan strPlan = new DataGenColumnPlan(varchar,
                new ColumnGenerationSpec("code", DataGenRule.RANDOM_STRING, "100"));
        Random r = new Random(7);
        for (int i = 0; i < 100; i++) {
            String s = (String) strPlan.generate(r, i + 1);
            Assert.assertTrue(s.getBytes(StandardCharsets.UTF_8).length <= 12,
                    "string fitted to VARCHAR byte length");
            Assert.assertTrue(!s.isEmpty(), "string not empty");
        }

        ColumnsInfo binCol = column("payload", "BINARY(32)", 32);
        DataGenColumnPlan binPlan = new DataGenColumnPlan(binCol,
                new ColumnGenerationSpec("payload", DataGenRule.RANDOM_BYTES, "64"));
        byte[] b = (byte[]) binPlan.generate(r, 1);
        Assert.assertEquals(32, b.length, "binary length capped by column binary max");

        DataGenColumnPlan bigBinPlan = new DataGenColumnPlan(
                column("blob_data", "BLOB", 0),
                new ColumnGenerationSpec("blob_data", DataGenRule.RANDOM_BYTES, "65536"));
        byte[] big = (byte[]) bigBinPlan.generate(r, 1);
        Assert.assertEquals(65536, big.length, "blob binary param length respected");
    }

    @Test
    public void temporalAndFixedValuesArePrecomputedAndConsistent() {
        ColumnsInfo dateCol = column("d", "DATE", 0);
        DataGenColumnPlan datePlan = new DataGenColumnPlan(dateCol,
                new ColumnGenerationSpec("d", DataGenRule.DATE, "2024-01-01,2024-01-10"));
        Random r = new Random(99);
        LocalDate start = LocalDate.of(2024, 1, 1);
        LocalDate end = LocalDate.of(2024, 1, 10);
        for (int i = 0; i < 100; i++) {
            Date d = (Date) datePlan.generate(r, i);
            LocalDate ld = d.toLocalDate();
            Assert.assertTrue(!ld.isBefore(start) && !ld.isAfter(end), "date within configured range");
        }

        DataGenColumnPlan tsPlan = new DataGenColumnPlan(column("ts", "TIMESTAMP", 0),
                new ColumnGenerationSpec("ts", DataGenRule.DATETIME, "2024-01-01,2024-01-02"));
        Timestamp ts = (Timestamp) tsPlan.generate(r, 1);
        Assert.assertTrue(!ts.toLocalDateTime().toLocalDate().isBefore(start), "timestamp within range");

        ColumnsInfo numCol = column("amount", "DECIMAL(10,2)", 0);
        DataGenColumnPlan fixedNum = new DataGenColumnPlan(numCol,
                new ColumnGenerationSpec("amount", DataGenRule.FIXED, "12.34"));
        Object f1 = fixedNum.generate(r, 1);
        Object f2 = fixedNum.generate(r, 2);
        Assert.assertTrue(f1 == f2, "fixed numeric value reuses same precomputed instance");
        Assert.assertEquals("12.34", f1.toString(), "fixed numeric value content");

        DataGenColumnPlan nullPlan = new DataGenColumnPlan(numCol,
                new ColumnGenerationSpec("amount", DataGenRule.NULL, null));
        Assert.assertTrue(nullPlan.generate(r, 1) == null, "null rule returns null");
    }

    @Test
    public void adaptiveBatchSizeShrinksForWidePayloadsAndKeepsNormalBatch() {
        long smallRow = new DataGenColumnPlan(column("a", "INT", 0),
                new ColumnGenerationSpec("a", DataGenRule.RANDOM_INT, "1,10")).estimatedHeapBytesPerRow();
        Assert.assertEquals(500, DataGenColumnPlan.batchSizeForPayload(smallRow, 500),
                "narrow rows keep 500 batch");

        long blobRow = new DataGenColumnPlan(column("b", "BLOB", 0),
                new ColumnGenerationSpec("b", DataGenRule.RANDOM_BYTES, "65536")).estimatedHeapBytesPerRow();
        int blobBatch = DataGenColumnPlan.batchSizeForPayload(blobRow, 500);
        Assert.assertTrue(blobBatch < 500 && blobBatch >= 4, "64KB blob batch shrunk but >= 4: " + blobBatch);
        Assert.assertTrue(blobBatch * blobRow <= DataGenColumnPlan.BATCH_HEAP_BUDGET_BYTES,
                "blob batch stays within per-thread budget");

        long hugeRow = 40L * 65536L;
        Assert.assertEquals(4, DataGenColumnPlan.batchSizeForPayload(hugeRow, 500),
                "extremely wide rows fall back to min batch size 4");
    }

    @Test
    public void baseTypeAndIntegerTypeChecksStayEquivalent() {
        Assert.assertEquals("VARCHAR", RandomDataGenerator.baseType(" varchar (20) "), "paren and trim baseType");
        Assert.assertEquals("NATIONAL CHARACTER", RandomDataGenerator.baseType("national   character"), "whitespace collapse");
        Assert.assertEquals("LONG RAW", RandomDataGenerator.baseType("long\traw"), "tab whitespace collapse");
        Assert.assertEquals("", RandomDataGenerator.baseType(null), "null type empty");
        Assert.assertTrue(RandomDataGenerator.isIntegerType("int8"), "INT8 is integer");
        Assert.assertTrue(RandomDataGenerator.isIntegerType("BigInt"), "case-insensitive BIGINT");
        Assert.assertTrue(!RandomDataGenerator.isIntegerType("VARCHAR(10)"), "VARCHAR not integer");
    }
}
