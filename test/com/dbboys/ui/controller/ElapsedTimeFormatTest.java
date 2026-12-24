package com.dbboys.ui.controller;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.Locale;

public class ElapsedTimeFormatTest {

    @Test
    public void elapsedSecondsAlwaysUsesThreeDecimalPlacesWithDotSeparator() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            SqlTabI18nHelper helper = new SqlTabI18nHelper(null);
            Assert.assertTrue(helper.formatElapsedSeconds(5).contains("0.005"),
                    "5 ms formats as 0.005 even under German locale");
            Assert.assertTrue(helper.formatElapsedSeconds(100).contains("0.100"),
                    "100 ms keeps trailing zeros as 0.100");
            Assert.assertTrue(helper.formatExecuteTime(0.3).contains("0.300"),
                    "timer formats 0.3 seconds as 0.300");
            Assert.assertFalse(helper.formatExecuteTime(0.3).contains("0.300000000"),
                    "timer does not emit floating point precision noise");
        } finally {
            Locale.setDefault(previous);
        }
    }
}
