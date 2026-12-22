package com.dbboys.service;

import com.dbboys.service.export.SqlInsertWriter;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

public class TemporalImportNormalizationTest {

    @Test
    public void stripsTrailingTimezoneOffsetsAndKeepsValuesParseable() {
        String ts1 = TableService.normalizeTemporalImportText("2024-04-25 19:27:15.0 +08:00");
        Assert.assertEquals("2024-04-25 19:27:15.0", ts1, "space + offset with fractional second stripped");
        Assert.assertEquals(Timestamp.valueOf("2024-04-25 19:27:15"), Timestamp.valueOf(ts1), "timestamp parses cleanly");

        String ts2 = TableService.normalizeTemporalImportText("2024-04-25T19:27:15.12345+08:00");
        Assert.assertEquals("2024-04-25 19:27:15.12345", ts2, "ISO T and no-space offset handled");
        Assert.assertEquals(Timestamp.valueOf("2024-04-25 19:27:15.12345"), Timestamp.valueOf(ts2), "fractional timestamp parses");

        Assert.assertEquals("2024-04-25 19:27:15", TableService.normalizeTemporalImportText("2024-04-25 19:27:15Z"), "Z suffix stripped");
        Assert.assertEquals("2024-04-25 19:27:15", TableService.normalizeTemporalImportText("2024-04-25 19:27:15-05:00"), "negative offset stripped");
        Assert.assertEquals("2024-04-25 19:27:15", TableService.normalizeTemporalImportText("2024-04-25 19:27:15 +0800"), "compact offset stripped");
        Assert.assertEquals("2024-04-25 19:27:15", TableService.normalizeTemporalImportText("2024-04-25 19:27:15 +08"), "hour-only offset stripped");

        String timeText = TableService.normalizeTemporalImportText("14:30:45 +08:00");
        Assert.assertEquals("14:30:45", timeText, "time-only timezone stripped");
        Assert.assertEquals(Time.valueOf("14:30:45"), Time.valueOf(timeText), "time value parses");

        Assert.assertEquals("2026-08-03 02:43:38.0",
                TableService.normalizeTemporalImportText("2026-08-03 02:43:38.0 Asia/Shanghai"),
                "Oracle named timezone stripped");
        Assert.assertEquals("14:30:45",
                TableService.normalizeTemporalImportText("14:30:45 Asia/Shanghai"),
                "time-only named timezone stripped");
    }

    @Test
    public void preservesDatesAndPlainTimestampsWithoutFalseOffsetStrip() {
        Assert.assertEquals("2024-04-25", TableService.normalizeTemporalImportText("2024-04-25"), "date hyphen-day must not be treated as offset");
        Assert.assertEquals("2024-04-25", TableService.normalizeTemporalImportText("2024/04/25"), "slash date normalized");
        Assert.assertEquals("2024-05-20 14:30:45", TableService.normalizeTemporalImportText("2024/05/20 14:30:45"), "slash datetime normalized");
        Assert.assertEquals("2024-04-25 19:27:15", TableService.normalizeTemporalImportText("2024-04-25 19:27:15"), "plain timestamp unchanged");
        Assert.assertEquals("2024-04-25 19:27:15.000123", TableService.normalizeTemporalImportText("2024-04-25 19:27:15.000123"), "microseconds fraction unchanged");
    }

    @Test
    public void parsesNamedAndOffsetTimezonesForTimestampWithTimezoneColumns() {
        OffsetDateTime named = TableService.parseZonedTemporalImportValue(
                "2026-08-03 02:43:38.0 Asia/Shanghai");
        Assert.assertEquals(LocalDateTime.of(2026, 8, 3, 2, 43, 38), named.toLocalDateTime(),
                "named zone local time preserved");
        Assert.assertEquals(ZoneOffset.ofHours(8), named.getOffset(),
                "Asia/Shanghai resolved to +08:00");

        OffsetDateTime offset = TableService.parseZonedTemporalImportValue(
                "2025-06-26T03:20:43.123-08:00");
        Assert.assertEquals(ZoneOffset.ofHours(-8), offset.getOffset(),
                "numeric offset preserved");
        Assert.assertEquals(123_000_000, offset.getNano(), "fractional seconds preserved");
    }

    @Test
    public void bindsOracleTimestampWithTimezoneAsOffsetDateTime() throws Exception {
        List<String> methods = new ArrayList<>();
        List<Object[]> arguments = new ArrayList<>();
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{PreparedStatement.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("setObject") || method.getName().equals("setTimestamp")) {
                        methods.add(method.getName());
                        arguments.add(args);
                    }
                    return null;
                });

        new TableService(null, null, null).bindTemporalImportValue(
                statement, 1, "TIMESTAMP(6) WITH TIME ZONE",
                "2026-08-03 02:43:38.0 Asia/Shanghai");

        Assert.assertEquals(List.of("setObject"), methods,
                "timestamp-with-timezone uses JDBC OffsetDateTime binding");
        Assert.assertTrue(arguments.get(0)[1] instanceof OffsetDateTime,
                "bound value is OffsetDateTime");
        Assert.assertEquals(Types.TIMESTAMP_WITH_TIMEZONE, arguments.get(0)[2],
                "JDBC target type is TIMESTAMP_WITH_TIMEZONE");
    }

    @Test
    public void exportsOracleTimestampWithTimezoneUsingExplicitConversion() throws Exception {
        ResultSet rs = (ResultSet) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getString" -> "2026-08-03 02:43:38.0 Asia/Shanghai";
                    case "wasNull" -> false;
                    default -> null;
                });
        Assert.assertEquals(
                "TO_TIMESTAMP_TZ('2026-08-03 02:43:38.0 Asia/Shanghai', 'YYYY-MM-DD HH24:MI:SS.FF TZR')",
                SqlInsertWriter.timestampLiteral(
                        rs, 1, "TIMESTAMP(6) WITH TIME ZONE", "ORACLE"),
                "Oracle SQL export must not rely on NLS implicit timezone parsing");
        Assert.assertNull(SqlInsertWriter.timestampLiteral(
                        rs, 1, "TIMESTAMP(6) WITH TIME ZONE", "POSTGRESQL"),
                "other databases keep their native SQL timestamp literal");
    }

    @Test
    public void exportsOracleDateAndPlainTimestampUsingExplicitConversion() throws Exception {
        ResultSet rs = (ResultSet) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getString" -> "2023-07-20 00:00:00";
                    case "wasNull" -> false;
                    default -> null;
                });
        Assert.assertEquals(
                "TO_DATE('2023-07-20 00:00:00', 'YYYY-MM-DD HH24:MI:SS')",
                SqlInsertWriter.timestampLiteral(rs, 1, "DATE", "ORACLE"),
                "Oracle DATE export must not rely on NLS_DATE_FORMAT");
        Assert.assertEquals(
                "TO_TIMESTAMP('2023-07-20 00:00:00', 'YYYY-MM-DD HH24:MI:SS')",
                SqlInsertWriter.timestampLiteral(rs, 1, "TIMESTAMP(6)", "ORACLE"),
                "plain timestamp without fraction uses format without FF");
        Assert.assertNull(SqlInsertWriter.timestampLiteral(rs, 1, "DATE", "MYSQL"),
                "other databases keep their native SQL date literal");

        ResultSet fractionalRs = (ResultSet) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getString" -> "2023-07-20 00:00:00.123456";
                    case "wasNull" -> false;
                    default -> null;
                });
        Assert.assertEquals(
                "TO_TIMESTAMP('2023-07-20 00:00:00.123456', 'YYYY-MM-DD HH24:MI:SS.FF')",
                SqlInsertWriter.timestampLiteral(fractionalRs, 1, "TIMESTAMP(6)", "ORACLE"),
                "fractional seconds use FF format");
    }
}
