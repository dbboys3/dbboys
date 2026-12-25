package com.dbboys.infra.ai;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class DocsAgentFileToolsTest {

    @Test
    public void caseInsensitiveKeywordMatchWithoutLowercasingWholeLine() {
        Assert.assertTrue(DocsAgentFileTools.containsIgnoreCase("Lock TIMEOUT occurred", "lock"), "mixed case matches");
        Assert.assertTrue(DocsAgentFileTools.containsIgnoreCase("ABC", "abc"), "exact lowercase matches");
        Assert.assertFalse(DocsAgentFileTools.containsIgnoreCase("short", "shorter"), "longer keyword does not match");
        Assert.assertFalse(DocsAgentFileTools.containsIgnoreCase("abc", "abd"), "different suffix does not match");
        Assert.assertTrue(DocsAgentFileTools.containsIgnoreCase("anything", ""), "empty keyword matches");
    }
}
