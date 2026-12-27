package com.dbboys.service.datagen;

import com.dbboys.model.ColumnsInfo;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Locale;
import java.util.Random;

/**
 * 预编译单列生成计划：参数只在初始化时解析一次，热循环内直接生成值并绑定，
 * 避免多线程下每格重复 split/BigDecimal/日期解析及 Set.of、正则等临时对象开销。
 */
public final class DataGenColumnPlan {
    /** 每个写入线程单批生成值的堆占用预算（不含驱动侧缓冲，双侧合计约 4MB/线程以内）。 */
    public static final long BATCH_HEAP_BUDGET_BYTES = 2L * 1024 * 1024;
    public static final int MIN_DYNAMIC_BATCH_SIZE = 4;

    private final DataGenRule rule;
    private final String normalizedType;
    private final int fitMaxBytes;
    private final Object fixedValue;
    private final int lengthParam;
    private final BigDecimal rangeMin;
    private final BigDecimal rangeMax;
    private final BigDecimal rangeSpan;
    private final BigDecimal rangeMinScaled;
    private final int decimalScale;
    private final BigDecimal sequenceBase;
    private final long dateStartEpochDay;
    private final long dateDays;
    private final long estimatedHeapBytesPerRow;

    public DataGenColumnPlan(ColumnsInfo column, ColumnGenerationSpec spec) {
        this.rule = spec.rule();
        String rawType = column == null ? null : column.getColType();
        this.normalizedType = rawType == null ? "" : rawType.trim().toUpperCase(Locale.ROOT);
        int maxStr = RandomDataGenerator.maxStringLength(column);
        this.fitMaxBytes = maxStr;

        Object fixed = null;
        int length = 0;
        BigDecimal min = null;
        BigDecimal max = null;
        BigDecimal span = null;
        BigDecimal minScaled = null;
        int scale = 0;
        BigDecimal seqBase = null;
        long startEpoch = 0;
        long days = 0;
        long estBytes = 64;

        String param = spec.parameter();
        switch (rule) {
            case NULL, SKIP -> {
                estBytes = 32;
            }
            case RANDOM_STRING -> {
                length = RandomDataGenerator.stringLengthParam(param,
                        RandomDataGenerator.defaultLen(column, 10), RandomDataGenerator.MAX_STRING_LENGTH_PARAM);
                estBytes = length + 64L;
            }
            case PASSWORD -> {
                length = RandomDataGenerator.stringLengthParam(param,
                        RandomDataGenerator.defaultLen(column, 12), RandomDataGenerator.MAX_STRING_LENGTH_PARAM);
                estBytes = length + 64L;
            }
            case DIGIT_STRING -> {
                length = RandomDataGenerator.stringLengthParam(param,
                        RandomDataGenerator.defaultLen(column, 8), RandomDataGenerator.MAX_STRING_LENGTH_PARAM);
                estBytes = length + 64L;
            }
            case RANDOM_TEXT -> {
                length = RandomDataGenerator.stringLengthParam(param,
                        RandomDataGenerator.defaultLen(column, 30), RandomDataGenerator.MAX_STRING_LENGTH_PARAM);
                estBytes = length * 2L + 64L;
            }
            case RANDOM_BYTES -> {
                int l = RandomDataGenerator.positiveIntOrDefault(param, 16);
                l = Math.min(l, RandomDataGenerator.MAX_BYTES_PARAM);
                int maxBin = RandomDataGenerator.maxBinaryLength(column);
                if (maxBin > 0) l = Math.min(l, maxBin);
                length = Math.max(1, l);
                estBytes = length + 48L;
            }
            case RANDOM_INT, RANDOM_DECIMAL -> {
                scale = rule == DataGenRule.RANDOM_INT ? 0 : RandomDataGenerator.decimalRuleScale(column);
                BigDecimal[] range = RandomDataGenerator.parseDecimalRange(param);
                if (range == null || range[0].compareTo(range[1]) > 0) {
                    range = RandomDataGenerator.parseDecimalRange(
                            RandomDataGenerator.defaultNumericParameter(rule, column));
                }
                if (range == null) {
                    range = new BigDecimal[]{BigDecimal.ZERO, new BigDecimal(10000)};
                }
                min = range[0];
                max = range[1];
                span = max.subtract(min);
                minScaled = min.setScale(scale, RoundingMode.DOWN);
                estBytes = 112;
            }
            case SEQUENCE -> {
                String p = param == null ? "" : param.trim();
                BigInteger start;
                try {
                    start = p.isEmpty() ? BigInteger.ONE : new BigInteger(p);
                } catch (NumberFormatException e) {
                    start = BigInteger.ONE;
                }
                seqBase = new BigDecimal(start.subtract(BigInteger.ONE));
                estBytes = 96;
            }
            case DATE, DATETIME -> {
                LocalDate[] range = RandomDataGenerator.dateRangeOrDefault(param);
                startEpoch = range[0].toEpochDay();
                days = range[1].toEpochDay() - startEpoch + 1;
                estBytes = 96;
            }
            case TIME -> {
                estBytes = 64;
            }
            case FIXED -> {
                String text = param == null ? "" : param;
                Object parsed = text;
                if (RandomDataGenerator.isNumericType(normalizedType)) {
                    try {
                        parsed = new BigDecimal(text.trim());
                    } catch (NumberFormatException ignored) {
                        parsed = text;
                    }
                }
                if (parsed instanceof String s && fitMaxBytes > 0) {
                    String fitted = RandomDataGenerator.fitUtf8(s, fitMaxBytes);
                    parsed = fitted.isEmpty() && !s.isEmpty() ? "x" : fitted;
                }
                fixed = parsed;
                estBytes = 48;
            }
            case JSON_OBJECT -> estBytes = 160;
            default -> estBytes = 128;
        }

        this.fixedValue = fixed;
        this.lengthParam = length;
        this.rangeMin = min;
        this.rangeMax = max;
        this.rangeSpan = span;
        this.rangeMinScaled = minScaled;
        this.decimalScale = scale;
        this.sequenceBase = seqBase;
        this.dateStartEpochDay = startEpoch;
        this.dateDays = days;
        this.estimatedHeapBytesPerRow = estBytes;
    }

    public String normalizedType() {
        return normalizedType;
    }

    public long estimatedHeapBytesPerRow() {
        return estimatedHeapBytesPerRow;
    }

    public static int batchSizeForPayload(long estimatedRowBytes, int maxBatchSize) {
        long perRow = Math.max(1, estimatedRowBytes);
        long byBudget = BATCH_HEAP_BUDGET_BYTES / perRow;
        long clamped = Math.max(MIN_DYNAMIC_BATCH_SIZE, Math.min((long) maxBatchSize, byBudget));
        return (int) Math.min(Integer.MAX_VALUE, clamped);
    }

    public Object generate(Random random, long rowIndex) {
        Random r = random == null ? new Random() : random;
        Object value = switch (rule) {
            case NULL, SKIP -> null;
            case FIXED -> fixedValue;
            case NAME -> RandomDataGenerator.chineseName(r);
            case ENGLISH_NAME -> RandomDataGenerator.englishName(r);
            case ID_CARD -> RandomDataGenerator.idCard(r);
            case BANK_CARD -> RandomDataGenerator.bankCardNumber(r);
            case LICENSE_PLATE -> RandomDataGenerator.licensePlate(r);
            case ADDRESS -> RandomDataGenerator.address(r);
            case PHONE -> RandomDataGenerator.phone(r);
            case EMAIL -> RandomDataGenerator.email(r);
            case USERNAME -> RandomDataGenerator.username(r);
            case UUID -> new java.util.UUID(r.nextLong(), r.nextLong()).toString();
            case RANDOM_STRING -> RandomDataGenerator.randomChars(
                    RandomDataGenerator.ALNUM, lengthParam, r);
            case PASSWORD -> RandomDataGenerator.password(lengthParam, r);
            case DIGIT_STRING -> RandomDataGenerator.digitString(lengthParam, r);
            case RANDOM_TEXT -> RandomDataGenerator.chineseText(lengthParam, r);
            case RANDOM_INT, RANDOM_DECIMAL -> randomDecimal(r);
            case SEQUENCE -> sequenceBase.add(BigDecimal.valueOf(Math.max(1, rowIndex)));
            case DATE -> Date.valueOf(LocalDate.ofEpochDay(
                    dateStartEpochDay + Math.floorMod(r.nextLong(), dateDays)));
            case DATETIME -> {
                LocalDate day = LocalDate.ofEpochDay(
                        dateStartEpochDay + Math.floorMod(r.nextLong(), dateDays));
                long seconds = Math.floorMod(r.nextLong(), 86_400L);
                yield Timestamp.valueOf(day.atStartOfDay().plusSeconds(seconds));
            }
            case TIME -> Time.valueOf(LocalTime.ofSecondOfDay(Math.floorMod(r.nextLong(), 86_400L)));
            case BOOL -> r.nextBoolean();
            case RANDOM_BYTES -> {
                byte[] bytes = new byte[lengthParam];
                r.nextBytes(bytes);
                yield bytes;
            }
            case JSON_OBJECT -> new JSONObject()
                    .put("name", RandomDataGenerator.chineseName(r))
                    .put("age", 18 + r.nextInt(50))
                    .put("city", RandomDataGenerator.CITY_NAMES[r.nextInt(RandomDataGenerator.CITY_NAMES.length)])
                    .toString();
        };

        if (fitMaxBytes > 0 && rule != DataGenRule.FIXED) {
            if (value instanceof String s) {
                String fitted = RandomDataGenerator.fitUtf8(s, fitMaxBytes);
                return fitted.isEmpty() && !s.isEmpty() ? "x" : fitted;
            }
            if (value instanceof Number n) {
                return RandomDataGenerator.fitUtf8(RandomDataGenerator.numberText(n), fitMaxBytes);
            }
        }
        return value;
    }

    private BigDecimal randomDecimal(Random r) {
        if (rangeMin.compareTo(rangeMax) == 0) {
            return rangeMinScaled;
        }
        BigDecimal value = rangeMin.add(rangeSpan.multiply(BigDecimal.valueOf(r.nextDouble())))
                .setScale(decimalScale, RoundingMode.DOWN);
        if (value.compareTo(rangeMax) > 0) return rangeMax;
        if (value.compareTo(rangeMin) < 0) return rangeMin;
        return value;
    }
}
