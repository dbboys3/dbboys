package com.dbboys.infra.ai;

import com.dbboys.core.DefaultSqlParser;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class ToolRoundTripLimitTest {

    @Test
    public void detectsToolLoopLimitErrorsAndIgnoresNetworkErrors() {
        Assert.assertTrue(LangChain4jDocsAgent.isToolRoundTripLimitError(
                new IllegalStateException("Something is wrong, exceeded 20 tool calling round trips (maxToolCallingRoundTrips)")),
                "round trip limit message detected");
        Assert.assertTrue(LangChain4jDocsAgent.isToolRoundTripLimitError(
                new RuntimeException("wrapper", new IllegalStateException("exceeded maxToolCallingRoundTrips"))),
                "nested limit message detected");
        Assert.assertFalse(LangChain4jDocsAgent.isToolRoundTripLimitError(
                new java.net.ConnectException("Connection timed out")), "network timeout not misclassified");
    }

    @Test
    public void digestRecorderIsBoundedAndKeepsLatestResults() {
        DatabaseReadOnlyTools tools = new DatabaseReadOnlyTools(null, () -> false);
        for (int i = 0; i < 30; i++) {
            String r = tools.recordToolDigest("tool" + i, "{\"i\":" + i + "}");
            Assert.assertTrue(r.contains("\"i\""), "original result returned unchanged");
        }
        String digest = tools.toolDigestText();
        Assert.assertTrue(digest.split("\n").length <= 16, "digest capped at last 16 entries");
        Assert.assertTrue(digest.contains("tool29"), "latest digest entries retained");
    }
}
