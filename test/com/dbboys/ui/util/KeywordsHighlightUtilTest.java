package com.dbboys.ui.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public class KeywordsHighlightUtilTest {

    @Test
    public void commonCrossDialectKeywordsArePresent() {
        Set<String> keywords = new HashSet<>(
                Arrays.asList(KeywordsHighlightUtil.getSqlKeywords()));
        for (String keyword : new String[]{
                "TOP", "FETCH", "ROWS", "ONLY", "OVER", "PARTITION", "RANGE",
                "PRECEDING", "FOLLOWING", "RECURSIVE", "MATERIALIZED",
                "GENERATED", "ALWAYS", "STORED", "VIRTUAL", "AUTO_INCREMENT",
                "CONFLICT", "DUPLICATE", "RETURNING", "PRAGMA", "EXCEPTION",
                "SAVEPOINT", "EXPLAIN", "ANALYZE", "VACUUM", "DESCRIBE",
                "WITHOUT"}) {
            Assert.assertTrue(keywords.contains(keyword), "missing keyword: " + keyword);
        }
    }

    @Test
    public void commonCrossDialectTypesAndFunctionsArePresent() {
        Set<String> functions = new HashSet<>(
                Arrays.asList(KeywordsHighlightUtil.getSqlFunctions()));
        for (String name : new String[]{
                "BINARY", "VARBINARY", "DATETIME2", "DATETIMEOFFSET",
                "UNIQUEIDENTIFIER", "TIMESTAMPTZ", "JSONB",
                "CHARACTER VARYING", "DOUBLE PRECISION", "REAL",
                "BINARY_FLOAT", "BINARY_DOUBLE", "FLOAT4", "FLOAT8",
                "VARYING", "PRECISION", "TIME",
                "STRING_AGG", "GROUP_CONCAT", "JSON_VALUE", "TIMESTAMPDIFF"}) {
            Assert.assertTrue(functions.contains(name), "missing type/function: " + name);
        }
    }
}
