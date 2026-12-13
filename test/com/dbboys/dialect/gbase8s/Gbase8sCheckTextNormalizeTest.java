package com.dbboys.dialect.gbase8s;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class Gbase8sCheckTextNormalizeTest {

    @Test
    public void removesTrailingDotAfterIntegerLiteral() {
        Assert.assertEquals("(t_number >= 0 )",
                Gbase8sDdlRepository.normalizeNumericTrailingDot("(t_number >= 0. )"),
                "integer literal trailing dot");
        Assert.assertEquals("(t_number >= 0)",
                Gbase8sDdlRepository.normalizeNumericTrailingDot("(t_number >= 0.)"),
                "integer literal before right paren");
        Assert.assertEquals("100",
                Gbase8sDdlRepository.normalizeNumericTrailingDot("100."),
                "integer literal at end");
    }

    @Test
    public void keepsRealDecimalLiteral() {
        Assert.assertEquals("(amount > 1.5)",
                Gbase8sDdlRepository.normalizeNumericTrailingDot("(amount > 1.5)"),
                "real decimal must stay unchanged");
        Assert.assertEquals("(amount > 1.0)",
                Gbase8sDdlRepository.normalizeNumericTrailingDot("(amount > 1.0)"),
                "decimal with fraction must stay unchanged");
    }
}
