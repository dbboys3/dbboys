package com.dbboys.ui.component.completion;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.Set;

/**
 * Tests for {@link SqlContextAnalyzer}: string/comment detection, prefix
 * extraction, clause context, dot qualifiers, and table references.
 */
public class SqlContextAnalyzerTest {

    private final SqlContextAnalyzer analyzer = new SqlContextAnalyzer();

    @Test
    public void openStringDisablesCompletion() {
        CompletionContext context = analyzer.analyze("select 'abc", 11);
        Assert.assertTrue(context.isDisabled(), "open single-quoted string disables completion");
    }

    @Test
    public void openDoubleQuoteAndBacktickDisableCompletion() {
        Assert.assertTrue(analyzer.analyze("select \"ab", 10).isDisabled(),
                "open double-quoted identifier disables completion");
        Assert.assertTrue(analyzer.analyze("select `ab", 10).isDisabled(),
                "open backtick identifier disables completion");
    }

    @Test
    public void openLineCommentDisablesCompletion() {
        CompletionContext context = analyzer.analyze("select 1 -- hi", 14);
        Assert.assertTrue(context.isDisabled(), "line comment disables completion");
    }

    @Test
    public void openBlockCommentDisablesCompletion() {
        CompletionContext context = analyzer.analyze("select 1 /* open", 16);
        Assert.assertTrue(context.isDisabled(), "block comment disables completion");
    }

    @Test
    public void closedStringDoesNotDisableCompletion() {
        CompletionContext context = analyzer.analyze("select 'abc'", 13);
        Assert.assertFalse(context.isDisabled(), "closed string does not disable completion");
    }

    @Test
    public void prefixAfterFromExpectsTables() {
        CompletionContext context = analyzer.analyze("select * from us", 16);
        Assert.assertFalse(context.isDisabled(), "not disabled after FROM");
        Assert.assertEquals("us", context.getPrefixToken(), "partial table prefix");
        Assert.assertTrue(context.expectsTableReferences(), "expects table references");
        Assert.assertTrue(context.getExpectedKinds().contains(CompletionKind.TABLE), "expects TABLE");
        Assert.assertTrue(context.getExpectedKinds().contains(CompletionKind.VIEW), "expects VIEW");
        Assert.assertTrue(context.getExpectedKinds().contains(CompletionKind.SCHEMA), "expects SCHEMA");
    }

    @Test
    public void dotQualifiedPrefixExpectsColumns() {
        CompletionContext context = analyzer.analyze("select u.na from users u", 11);
        Assert.assertFalse(context.isDisabled(), "not disabled after dot");
        Assert.assertEquals("na", context.getPrefixToken(), "partial column prefix");
        Assert.assertEquals("u", context.getQualifiedPrefix(), "qualifier before dot");
        Assert.assertTrue(context.expectsColumns(), "expects columns after dot");
    }

    @Test
    public void fromAndJoinReferencesAreCollected() {
        CompletionContext context = analyzer.analyze(
                "select * from users u join orders o on ", 39);
        Assert.assertListEquals(java.util.List.of("users", "orders"),
                context.getTableReferences(), "table references");
        Assert.assertTrue(context.expectsColumns(), "ON clause expects columns");
    }

    @Test
    public void whereClauseKeepsTableReferences() {
        CompletionContext context = analyzer.analyze("select * from users where ", 26);
        Assert.assertListEquals(java.util.List.of("users"), context.getTableReferences(),
                "WHERE keeps FROM table");
        Assert.assertTrue(context.expectsColumns(), "WHERE expects columns");
    }

    @Test
    public void trailingFromKeywordSuggestsTables() {
        CompletionContext context = analyzer.analyze("select * from ", 14);
        Assert.assertFalse(context.isDisabled(), "not disabled after trailing FROM");
        Assert.assertTrue(context.expectsTableReferences(), "trailing FROM expects tables");
    }

    @Test
    public void statementStartIsEnabledWithEmptyPrefix() {
        CompletionContext context = analyzer.analyze("", 0);
        Assert.assertFalse(context.isDisabled(), "empty document enables completion");
        Assert.assertEquals("", context.getPrefixToken(), "empty prefix");
    }

    @Test
    public void keywordPrefixAtStatementStart() {
        CompletionContext context = analyzer.analyze("select", 6);
        Assert.assertEquals("select", context.getPrefixToken(), "keyword prefix");
        Assert.assertTrue(context.getExpectedKinds().contains(CompletionKind.KEYWORD),
                "keyword is expected");
    }

    @Test
    public void caretBeyondLengthIsClamped() {
        CompletionContext context = analyzer.analyze("select * from t", 999);
        Assert.assertEquals(15, context.getCaretPosition(), "caret clamped to text length");
    }

    @Test
    public void expectedKindsAreNeverNull() {
        CompletionContext context = analyzer.analyze("select * from users where id > 10 and ", 38);
        Assert.assertNotNull(context.getExpectedKinds(), "expected kinds present");
        Assert.assertFalse(context.getExpectedKinds().isEmpty(), "expected kinds not empty");
    }
}
