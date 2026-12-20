package com.dbboys.service;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.sql.Time;
import java.sql.Timestamp;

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
    }

    @Test
    public void preservesDatesAndPlainTimestampsWithoutFalseOffsetStrip() {
        Assert.assertEquals("2024-04-25", TableService.normalizeTemporalImportText("2024-04-25"), "date hyphen-day must not be treated as offset");
        Assert.assertEquals("2024-04-25", TableService.normalizeTemporalImportText("2024/04/25"), "slash date normalized");
        Assert.assertEquals("2024-05-20 14:30:45", TableService.normalizeTemporalImportText("2024/05/20 14:30:45"), "slash datetime normalized");
        Assert.assertEquals("2024-04-25 19:27:15", TableService.normalizeTemporalImportText("2024-04-25 19:27:15"), "plain timestamp unchanged");
        Assert.assertEquals("2024-04-25 19:27:15.000123", TableService.normalizeTemporalImportText("2024-04-25 19:27:15.000123"), "microseconds fraction unchanged");
    }
}
