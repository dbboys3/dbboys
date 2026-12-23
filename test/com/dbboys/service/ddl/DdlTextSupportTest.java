package com.dbboys.service.ddl;

import com.dbboys.service.migration.SqlModeDdlSupport;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class DdlTextSupportTest {

    @Test
    public void ensureTrailingNewlineAddsOneLineBreak() {
        Assert.assertEquals("CREATE TABLE t(id NUMBER);\n",
                DdlTextSupport.ensureTrailingNewline("CREATE TABLE t(id NUMBER);"),
                "final newline added");
    }

    @Test
    public void ensureTrailingNewlineDoesNotAddBlankLine() {
        String ddl = "CREATE TABLE t(id NUMBER);\n";
        Assert.assertEquals(ddl, DdlTextSupport.ensureTrailingNewline(ddl),
                "existing final newline retained");
    }

    @Test
    public void ensureTrailingNewlineLeavesEmptyTextEmpty() {
        Assert.assertEquals("", DdlTextSupport.ensureTrailingNewline(""),
                "empty DDL remains empty");
    }

    @Test
    public void informixCastsBecomeOracleCastExpressions() {
        String sql = "SELECT x.spdatetime ::lvarchar(2048), UPPER('a') ::varchar(64) "
                + "FROM t WHERE note = 'a::b'";
        String converted = DdlTextSupport.rewriteInformixCasts(sql, "ORACLE");

        Assert.assertContains(converted,
                "CAST(x.spdatetime AS VARCHAR2(2048))", "column lvarchar cast");
        Assert.assertContains(converted,
                "CAST(UPPER('a') AS VARCHAR2(64))", "function operand cast");
        Assert.assertContains(converted, "'a::b'", "string literal untouched");
        Assert.assertNotContains(converted.replace("'a::b'", ""), "::",
                "no postfix cast syntax remains");
    }

    @Test
    public void qualifiedSysdateInsideDefaultExpressionIsNormalized() {
        String converted = DdlTextSupport.normalizeOracleTemporalKeywords(
                "SUBSTR(TO_CHAR(SYSDATE year to second, 'yyyymmdd'), 1, 4)");
        Assert.assertContains(converted, "SYSDATE", "sysdate keyword kept");
        Assert.assertNotContains(converted.toUpperCase(java.util.Locale.ROOT),
                "YEAR TO SECOND", "informix datetime qualifier removed");
    }

    @Test
    public void rewriteQualifierSkipsStringsAndCommentsWithStrictQuotes() {
        String sql = """
                select owner.t1, "OWNER"."T2", [owner].[T3], `owner`.t4,
                       'owner.str' as s, 'owner.' as s2, 'it''s owner.x' as s3
                from owner.t5
                -- owner.comment should stay
                /* "owner".block and owner.word stay */
                where note = 'owner'
                """;

        String stripped = DdlTextSupport.rewriteQualifier(sql, "owner", null);

        Assert.assertContains(stripped, "select t1,", "bare qualifier removed");
        Assert.assertContains(stripped, "\"T2\", [T3], t4", "quoted qualifiers removed with their prefix");
        Assert.assertContains(stripped, "from t5", "FROM table qualifier removed");
        Assert.assertContains(stripped, "'owner.str' as s, 'owner.' as s2", "string literals untouched");
        Assert.assertContains(stripped, "'it''s owner.x' as s3", "escaped quote string untouched");
        Assert.assertContains(stripped, "-- owner.comment should stay", "line comment untouched");
        Assert.assertContains(stripped, "/* \"owner\".block and owner.word stay */",
                "block comment untouched");
        Assert.assertNotContains(stripped, "select owner.", "no code qualifier left");
    }

    @Test
    public void rewriteQualifierReplacementKeepsQuoteStyle() {
        String sql = "select a.owner.x, \"owner\".y, `owner`.z, [owner].w from dbo.t";
        String replaced = DdlTextSupport.rewriteQualifier(sql, "owner", "target");
        Assert.assertEquals("select a.target.x, \"target\".y, `target`.z, [target].w from dbo.t",
                replaced, "quote style and case behavior preserved");
    }

    @Test
    public void removeOwnerQualifiersDoesNotCorruptPlSqlLiteralsOrComments() {
        String ddl = """
                create or replace function f return varchar2 as
                  -- testdb.keep_comment
                  v varchar2(50) := 'testdb.keep_string';
                begin
                  select name into v from testdb.t1;
                  return v;
                end;
                """;
        String cleaned = SqlModeDdlSupport.removeOwnerQualifiers(
                ddl, java.util.Set.of("testdb"));

        Assert.assertContains(cleaned, "-- testdb.keep_comment", "PL/SQL comment kept intact");
        Assert.assertContains(cleaned, "'testdb.keep_string'", "PL/SQL string literal kept intact");
        Assert.assertContains(cleaned, "from t1;", "code table reference qualifier removed");
    }
}
