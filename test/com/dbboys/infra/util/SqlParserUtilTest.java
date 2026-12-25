package com.dbboys.infra.util;

import com.dbboys.core.DefaultSqlParser;
import com.dbboys.dialect.common.InformixFamilySqlParser;
import com.dbboys.dialect.mysql.MysqlSqlParser;
import com.dbboys.dialect.oracle.OracleSqlParser;
import com.dbboys.model.Sql;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/**
 * Comprehensive tests for {@link SqlParserUtil}: segmenting, executability,
 * case-preserving conversion, SELECT helpers, caret ranges, and dialect mapping.
 */
public class SqlParserUtilTest {

    @Test
    public void splitOnSemicolonKeepsDelimiterInSegment() {
        List<SqlParserUtil.Segment> segments = SqlParserUtil.split("SELECT 1; SELECT 2;");
        Assert.assertEquals(2, segments.size(), "two segments");
        Assert.assertEquals("SELECT 1;", segments.get(0).getText(), "first segment text");
        Assert.assertEquals(" SELECT 2;", segments.get(1).getText(), "second segment text");
        Assert.assertEquals(0, segments.get(0).getStartIndex(), "first segment start");
        Assert.assertEquals(9, segments.get(1).getStartIndex(), "second segment start");
    }

    @Test
    public void splitIgnoresSemicolonsInsideQuotedStrings() {
        List<SqlParserUtil.Segment> single = SqlParserUtil.split("SELECT 'a;b'; SELECT 2;");
        Assert.assertEquals(2, single.size(), "single-quoted semicolon does not split");
        Assert.assertEquals("SELECT 'a;b';", single.get(0).getText(), "single-quoted first segment");

        List<SqlParserUtil.Segment> dq = SqlParserUtil.split("SELECT \"a;b\" FROM t; SELECT 2;");
        Assert.assertEquals(2, dq.size(), "double-quoted semicolon does not split");
        Assert.assertEquals("SELECT \"a;b\" FROM t;", dq.get(0).getText(), "double-quoted first segment");

        List<SqlParserUtil.Segment> bt = SqlParserUtil.split("SELECT `a;b` FROM t; SELECT 2;");
        Assert.assertEquals(2, bt.size(), "backtick semicolon does not split");
        Assert.assertEquals("SELECT `a;b` FROM t;", bt.get(0).getText(), "backtick first segment");
    }

    @Test
    public void splitIgnoresSemicolonsInsideDollarQuotesAndComments() {
        List<SqlParserUtil.Segment> dollar = SqlParserUtil.split("SELECT $tag$a;b$tag$; SELECT 2;");
        Assert.assertEquals(2, dollar.size(), "dollar-quoted semicolon does not split");
        Assert.assertEquals("SELECT $tag$a;b$tag$;", dollar.get(0).getText(), "dollar-quoted first segment");

        List<SqlParserUtil.Segment> line = SqlParserUtil.split("SELECT 1; -- c;\nSELECT 2;");
        Assert.assertEquals(2, line.size(), "line-comment semicolon does not split");

        List<SqlParserUtil.Segment> block = SqlParserUtil.split("SELECT 1 /* ; */; SELECT 2;");
        Assert.assertEquals(2, block.size(), "block-comment semicolon does not split");

        List<SqlParserUtil.Segment> brace = SqlParserUtil.split("SELECT 1 { c; } ; SELECT 2;");
        Assert.assertEquals(2, brace.size(), "brace-comment semicolon does not split");
    }

    @Test
    public void splitDoesNotTreatDollarInsideIdentifierAsDollarQuote() {
        String input = "CREATE INDEX logmnr_i1obj$ ON logmnr_obj$(owner$);\n"
                + "SELECT * FROM systables WHERE tabname LIKE '%$%';";
        List<SqlParserUtil.Segment> segments = SqlParserUtil.split(input);

        Assert.assertEquals(2, segments.size(), "index and following select are separate segments");
        Assert.assertContains(segments.get(0).getText(), "logmnr_i1obj$",
                "index identifier keeps its dollar character");
        Assert.assertEquals("\nSELECT * FROM systables WHERE tabname LIKE '%$%';",
                segments.get(1).getText(), "select is not swallowed into the index statement");
    }

    @Test
    public void caretStatementRangeAfterDollarIdentifiersDoesNotSelectWholeScript() {
        String text = "-- output\n"
                + "SET ENVIRONMENT SQLMODE 'Oracle';\n"
                + "CREATE INDEX logmnr_i1obj$ ON logmnr_obj$(owner$);\n"
                + "CREATE INDEX logmnr_i2tab$ ON logmnr_tab$(owner$);\n"
                + "SELECT * FROM systables WHERE tabname LIKE '%$%' AND tabid > 999;";
        int caret = text.length();

        SqlParserUtil.StatementRange range = SqlParserUtil.findStatementRangeAtCaret(
                text, caret, new DefaultSqlParser());

        Assert.assertNotNull(range, "select statement range");
        Assert.assertEquals(text.lastIndexOf("SELECT"), range.getStart(),
                "range starts at the current select");
        Assert.assertEquals(text.length(), range.getEnd(), "range ends at the current select");
    }

    @Test
    public void splitHandlesDelimiterDirectives() {
        String input = "DELIMITER $$\nCREATE PROCEDURE p()\nBEGIN\nSELECT 1;\nEND$$\nDELIMITER ;\nSELECT 2;";
        List<SqlParserUtil.Segment> segments = SqlParserUtil.split(input);
        Assert.assertEquals(2, segments.size(), "directive and reset line are consumed");
        Assert.assertEquals("CREATE PROCEDURE p()\nBEGIN\nSELECT 1;\nEND",
                segments.get(0).getText(), "procedure segment");
        Assert.assertEquals("SELECT 2;", segments.get(1).getText(), "statement after delimiter reset");
        Assert.assertEquals(13, segments.get(0).getStartIndex(), "procedure segment start after directive");
        Assert.assertEquals(68, segments.get(1).getStartIndex(), "reset segment start after delimiter line");
    }

    @Test
    public void splitKeepsOracleSlashInFollowingSegment() {
        List<SqlParserUtil.Segment> segments = SqlParserUtil.split(
                "CREATE OR REPLACE PROCEDURE p IS BEGIN NULL; END;\n/\nSELECT 1 FROM dual;");
        Assert.assertEquals(2, segments.size(), "procedure and slash+select");
        Assert.assertEquals("CREATE OR REPLACE PROCEDURE p IS BEGIN NULL; END;",
                segments.get(0).getText(), "procedure segment");
        Assert.assertEquals("\n/\nSELECT 1 FROM dual;", segments.get(1).getText(), "slash and select segment");
    }

    @Test
    public void executableStatementDetection() {
        Assert.assertFalse(SqlParserUtil.isExecutableStatement(null), "null is not executable");
        Assert.assertFalse(SqlParserUtil.isExecutableStatement(""), "empty is not executable");
        Assert.assertFalse(SqlParserUtil.isExecutableStatement("   "), "blank is not executable");
        Assert.assertFalse(SqlParserUtil.isExecutableStatement("-- c"), "line comment is not executable");
        Assert.assertFalse(SqlParserUtil.isExecutableStatement("/* c */"), "block comment is not executable");
        Assert.assertFalse(SqlParserUtil.isExecutableStatement("{ c }"), "brace comment is not executable");
        Assert.assertFalse(SqlParserUtil.isExecutableStatement("/"), "slash alone is not executable");
        Assert.assertFalse(SqlParserUtil.isExecutableStatement("/\n"), "slash line is not executable");
        Assert.assertTrue(SqlParserUtil.isExecutableStatement("SELECT 1"), "SELECT is executable");
        Assert.assertTrue(SqlParserUtil.isExecutableStatement("\n\nSELECT 1"), "leading blanks are skipped");
        // Current behavior: a bare semicolon is considered executable. Kept as a
        // characterization test so a future change to this rule is visible.
        Assert.assertTrue(SqlParserUtil.isExecutableStatement(";"), "bare semicolon (current behavior)");
    }

    @Test
    public void stripLeadingSqlDelimiterSkipsBlankAndSlashLines() {
        Assert.assertEquals("SELECT 1", SqlParserUtil.stripLeadingSqlDelimiter("\n\nSELECT 1"), "blank lines");
        Assert.assertEquals("SELECT 1", SqlParserUtil.stripLeadingSqlDelimiter("/\nSELECT 1"), "slash line");
        Assert.assertEquals("SELECT 1", SqlParserUtil.stripLeadingSqlDelimiter("\r\n/\r\nSELECT 1"), "CRLF slash line");
        Assert.assertEquals("SELECT 1", SqlParserUtil.stripLeadingSqlDelimiter("SELECT 1"), "unchanged SQL");
        Assert.assertEquals("/ SELECT 1", SqlParserUtil.stripLeadingSqlDelimiter("/ SELECT 1"),
                "slash followed by SQL is not a delimiter line");
    }

    @Test
    public void stripLeadingDelimiterDirectiveRemovesDirectiveLine() {
        Assert.assertEquals("CREATE..", SqlParserUtil.stripLeadingDelimiterDirective("delimiter $$\nCREATE.."),
                "lowercase directive");
        Assert.assertEquals("CREATE..", SqlParserUtil.stripLeadingDelimiterDirective("DELIMITER //\r\nCREATE.."),
                "uppercase directive with CRLF");
        Assert.assertEquals("SELECT 1", SqlParserUtil.stripLeadingDelimiterDirective("SELECT 1"),
                "no directive keeps text");
        Assert.assertEquals("\n\nSELECT 1", SqlParserUtil.stripLeadingDelimiterDirective("\n\nSELECT 1"),
                "blank lines are not a directive");
    }

    @Test
    public void upperSqlPreservesStringQuotedAndCommentCase() {
        String result = SqlParserUtil.upperSql("select \"MyCol\", 'a;b', `c` from t -- keep\n");
        Assert.assertEquals("SELECT \"MyCol\", 'a;b', `c` FROM T -- keep\n", result,
                "keywords uppercased, protected text preserved");
    }

    @Test
    public void lowerSqlPreservesStringQuotedAndCommentCase() {
        String result = SqlParserUtil.lowerSql("SELECT \"MyCol\", 'A;b', `C` FROM T -- Keep\n");
        Assert.assertEquals("select \"MyCol\", 'A;b', `C` from t -- Keep\n", result,
                "keywords lowercased, protected text preserved");
    }

    @Test
    public void getFromTableExtractsSimpleAndQualifiedTables() {
        Assert.assertEquals("users", SqlParserUtil.getFromTable("SELECT * FROM users"), "simple table");
        Assert.assertEquals("schema.users", SqlParserUtil.getFromTable("SELECT a FROM schema.users"),
                "qualified table");
        Assert.assertEquals("users", SqlParserUtil.getFromTable("SELECT * FROM users WHERE id = 1"),
                "WHERE clause trimmed");
        Assert.assertEquals("users", SqlParserUtil.getFromTable("SELECT * FROM users ORDER BY id"),
                "ORDER BY trimmed");
        Assert.assertEquals("users", SqlParserUtil.getFromTable("SELECT * FROM users GROUP BY id"),
                "GROUP BY trimmed");
        Assert.assertEquals("t", SqlParserUtil.getFromTable("SELECT 'from x' FROM t"),
                "string containing FROM ignored");
    }

    @Test
    public void getFromTableHandlesSubqueriesAndReturnsNullWithoutFrom() {
        Assert.assertEquals("x", SqlParserUtil.getFromTable("SELECT * FROM (SELECT 1) x"),
                "subquery alias is used");
        Assert.assertNull(SqlParserUtil.getFromTable("SELECT 1"), "no FROM");
        Assert.assertNull(SqlParserUtil.getFromTable("SELECT * FROM t1 JOIN t2 ON t1.id = t2.id"),
                "JOIN without comma-compatible FROM");
    }

    @Test
    public void getFromTableCommaListKeepsLeadingTableAndComma() {
        // Current regex behavior: the negative lookahead checks after the first
        // token, so the comma is retained. Characterization test.
        Assert.assertEquals("t1,", SqlParserUtil.getFromTable("SELECT * FROM t1, t2"),
                "comma-separated FROM list (current behavior)");
    }

    @Test
    public void getSelectedColsParsesAliasesAndFunctions() {
        Assert.assertListEquals(List.of("id", "name"),
                SqlParserUtil.getSelectedCols("SELECT id, name FROM t", List.of()), "simple columns");
        Assert.assertListEquals(List.of("id", "name"),
                SqlParserUtil.getSelectedCols("SELECT id AS user_id, name n FROM t", List.of()),
                "aliases removed");
        Assert.assertListEquals(List.of("count(*)", "max(id)"),
                SqlParserUtil.getSelectedCols("SELECT COUNT(*), MAX(id) FROM t", List.of()),
                "function calls with commas");
        Assert.assertListEquals(List.of("a.id", "b.name"),
                SqlParserUtil.getSelectedCols("SELECT a.id, b.name FROM a JOIN b ON a.id = b.id", List.of()),
                "qualified columns");
    }

    @Test
    public void getSelectedColsExpandsWildcards() {
        Assert.assertListEquals(List.of("c1", "c2"),
                SqlParserUtil.getSelectedCols("SELECT * FROM t", List.of("c1", "c2")), "bare star");
        Assert.assertListEquals(List.of("c1", "c2", "id"),
                SqlParserUtil.getSelectedCols("SELECT t.*, id FROM t", List.of("c1", "c2")),
                "alias star plus column");
    }

    @Test
    public void selectListWildcardTokenDetection() {
        Assert.assertTrue(SqlParserUtil.isSelectListWildcardToken("*"), "bare star");
        Assert.assertTrue(SqlParserUtil.isSelectListWildcardToken("t.*"), "alias star");
        Assert.assertTrue(SqlParserUtil.isSelectListWildcardToken("a1_b.*"), "underscore alias star");
        Assert.assertFalse(SqlParserUtil.isSelectListWildcardToken("x.y.*"), "multi-segment alias");
        Assert.assertFalse(SqlParserUtil.isSelectListWildcardToken("id"), "plain column");
        Assert.assertFalse(SqlParserUtil.isSelectListWildcardToken(""), "empty token");
        Assert.assertFalse(SqlParserUtil.isSelectListWildcardToken(null), "null token");
    }

    @Test
    public void findStatementRangeAtCaretMapsPlainStatements() {
        String text = "SELECT 1;\nSELECT 2;";
        SqlParserUtil.StatementRange first = SqlParserUtil.findStatementRangeAtCaret(text, 3, new DefaultSqlParser());
        Assert.assertNotNull(first, "first range");
        Assert.assertEquals(0, first.getStart(), "first range start");
        Assert.assertEquals(9, first.getEnd(), "first range end");

        SqlParserUtil.StatementRange second = SqlParserUtil.findStatementRangeAtCaret(text, 10, new DefaultSqlParser());
        Assert.assertNotNull(second, "second range");
        Assert.assertEquals(10, second.getStart(), "second range start");
        Assert.assertEquals(19, second.getEnd(), "second range end");

        SqlParserUtil.StatementRange atGap = SqlParserUtil.findStatementRangeAtCaret(text, 9, new DefaultSqlParser());
        Assert.assertEquals(0, atGap.getStart(), "caret on newline maps to previous statement");
    }

    @Test
    public void findStatementRangeAtCaretMapsOracleSlashGap() {
        String text = "CREATE OR REPLACE PROCEDURE p IS\nBEGIN\nNULL;\nEND;\n/\nSELECT 1 FROM dual;";
        SqlParserUtil.StatementRange onSlash = SqlParserUtil.findStatementRangeAtCaret(text, 50, new OracleSqlParser());
        Assert.assertNotNull(onSlash, "slash range");
        Assert.assertEquals(0, onSlash.getStart(), "slash caret maps to procedure");

        SqlParserUtil.StatementRange inSelect = SqlParserUtil.findStatementRangeAtCaret(text, 55, new OracleSqlParser());
        Assert.assertEquals(52, inSelect.getStart(), "select caret maps to select");
        Assert.assertEquals(71, inSelect.getEnd(), "select range end");
    }

    @Test
    public void findStatementRangeAtCaretSelectsFullOracleProcedure() {
        String text = "CREATE OR REPLACE PROCEDURE p IS\n"
                + "  v_num NUMBER;\n"
                + "BEGIN\n"
                + "  SELECT 1 INTO v_num FROM dual;\n"
                + "  UPDATE t SET x = 1;\n"
                + "END;\n"
                + "/";
        int endIndex = text.length();
        SqlParserUtil.StatementRange range = SqlParserUtil.findStatementRangeAtCaret(text, 5, new OracleSqlParser());
        Assert.assertNotNull(range, "procedure range");
        Assert.assertEquals(0, range.getStart(), "range starts at CREATE");
        Assert.assertEquals(endIndex, range.getEnd(), "range includes SQL*Plus slash");
        Assert.assertTrue(text.substring(range.getStart(), range.getEnd()).contains("UPDATE t SET x = 1"),
                "range covers inner statements");
    }

    @Test
    public void findStatementRangeAtCaretIncludesOracleSlashForObjectType() {
        String text = "CREATE OR REPLACE TYPE T_EMP_OBJ AS OBJECT (\n"
                + "  emp_id   NUMBER,\n"
                + "  emp_name VARCHAR2(50),\n"
                + "  salary   NUMBER,\n"
                + "  dept_id  NUMBER,\n"
                + "\n"
                + "  MEMBER FUNCTION get_info RETURN VARCHAR2,\n"
                + "\n"
                + "  MEMBER PROCEDURE raise_salary(p_pct IN NUMBER),\n"
                + "\n"
                + "  MAP MEMBER FUNCTION sort_key RETURN NUMBER,\n"
                + "\n"
                + "  CONSTRUCTOR FUNCTION t_emp_obj(\n"
                + "    p_id    NUMBER,\n"
                + "    p_name  VARCHAR2,\n"
                + "    p_sal   NUMBER DEFAULT 0\n"
                + "  ) RETURN SELF AS RESULT\n"
                + ")\n"
                + "/\n"
                + "SELECT 1 FROM dual;";

        int caret = text.indexOf("MEMBER PROCEDURE");
        SqlParserUtil.StatementRange range = SqlParserUtil.findStatementRangeAtCaret(
                text, caret, new OracleSqlParser());

        Assert.assertNotNull(range, "object type range");
        Assert.assertEquals(0, range.getStart(), "range starts at CREATE");
        Assert.assertEquals(text.indexOf('/') + 1, range.getEnd(), "range includes slash");
        Assert.assertTrue(text.substring(range.getStart(), range.getEnd()).trim().endsWith("/"),
                "selected text ends with slash");
        Assert.assertContains(text.substring(range.getStart(), range.getEnd()),
                "CONSTRUCTOR FUNCTION t_emp_obj", "range covers the entire type declaration");

        String selectedSql = text.substring(range.getStart(), range.getEnd());
        Sql parsed = new OracleSqlParser().modifySql(new Sql(), selectedSql);
        Assert.assertTrue(parsed.getSqlEnd(), "selected SQL is complete");
        Assert.assertFalse(parsed.getSqlstr().trim().endsWith("/"),
                "SQL sent for execution excludes the SQL*Plus slash");
    }

    @Test
    public void findStatementRangeAtCaretIncludesSlashAfterLeadingComment() {
        String procedure = """
                -- 2.1 打印乘法表
                CREATE OR REPLACE PROCEDURE proc_print_mul_table(p_n NUMBER) IS
                BEGIN
                  IF p_n IS NULL OR p_n <= 0 THEN
                    RETURN;
                  END IF;
                END;
                /""";
        SqlParserUtil.StatementRange procedureRange = SqlParserUtil.findStatementRangeAtCaret(
                procedure, procedure.indexOf("DBMS_OUTPUT") < 0
                        ? procedure.indexOf("RETURN")
                        : procedure.indexOf("DBMS_OUTPUT"),
                new OracleSqlParser());
        Assert.assertNotNull(procedureRange, "procedure range");
        Assert.assertEquals(procedure.length(), procedureRange.getEnd(),
                "procedure selection includes slash after leading comment");
        Assert.assertTrue(procedure.substring(
                procedureRange.getStart(), procedureRange.getEnd()).trim().endsWith("/"),
                "procedure selected text ends with slash");

        String function = """
                -- 1.1 阶乘
                CREATE OR REPLACE FUNCTION func_factorial(p_n NUMBER) RETURN NUMBER IS
                  v_result NUMBER := 1;
                BEGIN
                  FOR i IN 2 .. p_n LOOP
                    v_result := v_result * i;
                  END LOOP;
                  RETURN v_result;
                END;
                /""";
        SqlParserUtil.StatementRange functionRange = SqlParserUtil.findStatementRangeAtCaret(
                function, function.indexOf("v_result :="), new OracleSqlParser());
        Assert.assertNotNull(functionRange, "function range");
        Assert.assertEquals(function.length(), functionRange.getEnd(),
                "function selection includes slash after leading comment");
        Assert.assertTrue(function.substring(
                functionRange.getStart(), functionRange.getEnd()).trim().endsWith("/"),
                "function selected text ends with slash");
    }

    @Test
    public void findStatementRangeAtCaretExpandsDelimiterBlock() {
        String text = "DELIMITER $$\nCREATE PROCEDURE p()\nBEGIN\nSELECT 1;\nEND$$\nDELIMITER ;\nSELECT 2;";
        SqlParserUtil.StatementRange expanded = SqlParserUtil.findStatementRangeAtCaret(text, 25, new MysqlSqlParser());
        Assert.assertNotNull(expanded, "expanded range");
        Assert.assertEquals(0, expanded.getStart(), "expanded range starts at DELIMITER");
        Assert.assertEquals(55, expanded.getEnd(), "expanded range ends at closing delimiter");
        Assert.assertEquals("DELIMITER $$\nCREATE PROCEDURE p()\nBEGIN\nSELECT 1;\nEND$$",
                text.substring(expanded.getStart(), expanded.getEnd()), "expanded block text");

        Assert.assertNull(SqlParserUtil.findStatementRangeAtCaret(text, 60, new MysqlSqlParser()),
                "caret on delimiter reset line has no statement range");

        SqlParserUtil.StatementRange second = SqlParserUtil.findStatementRangeAtCaret(text, text.length(), new MysqlSqlParser());
        Assert.assertEquals(68, second.getStart(), "second statement start");
    }

    @Test
    public void forEachSegmentStopsWhenHandlerReturnsFalse() throws Exception {
        List<String> collected = new ArrayList<>();
        boolean completed = SqlParserUtil.forEachSegment("SELECT 1; SELECT 2;", segment -> {
            collected.add(segment.getText());
            return false;
        });
        Assert.assertFalse(completed, "handler returned false");
        Assert.assertEquals(1, collected.size(), "only first segment visited");
    }

    @Test
    public void segmentScanHonorsInterruptionDuringLongStatement() {
        String longStatement = "SELECT '" + "x".repeat(100_000) + "';";
        Thread.currentThread().interrupt();
        boolean cancelled = false;
        try {
            SqlParserUtil.split(longStatement);
        } catch (CancellationException expected) {
            cancelled = true;
        } finally {
            Thread.interrupted();
        }
        Assert.assertTrue(cancelled, "interrupted parser exits during segment scanning");
    }

    @Test
    public void resolveEffectiveDialectMapsPlatforms() {
        Assert.assertEquals("ORACLE", dialect("oracle"), "oracle");
        Assert.assertEquals("INFORMIX", dialect("GBASE 8S"), "gbase 8s");
        Assert.assertEquals("ORACLE", dialect("DAMENG"), "dameng");
        Assert.assertEquals("MYSQL", dialect("MYSQL"), "mysql");
        Assert.assertEquals("POSTGRESQL", dialect("POSTGRESQL"), "postgresql");
        Assert.assertEquals("POSTGRESQL", dialect("KINGBASE"), "kingbase");
        Assert.assertEquals("POSTGRESQL", dialect("kingbase"), "kingbase lowercase");
        Assert.assertEquals("POSTGRESQL", dialect("GBASE 8C"), "gbase 8c");
        Assert.assertEquals("POSTGRESQL", dialect("gbase 8c"), "gbase 8c lowercase");
        Assert.assertEquals("INFORMIX", dialect("INFORMIX"), "informix");
        Assert.assertEquals("SQLITE", dialect("SQLITE"), "sqlite");
        Assert.assertEquals("", dialect(""), "empty dialect");
    }

    @Test
    public void resolveEffectiveDialectPrefersSqlmode() {
        Sql sql = new Sql();
        sql.setSqlmode("gbase");
        Assert.assertEquals("INFORMIX", SqlParserUtil.resolveEffectiveDialect(sql), "gbase sqlmode");

        sql = new Sql();
        sql.setSqlmode("oracle");
        Assert.assertEquals("ORACLE", SqlParserUtil.resolveEffectiveDialect(sql), "oracle sqlmode");

        sql = new Sql();
        sql.setSqlmode("mysql");
        Assert.assertEquals("MYSQL", SqlParserUtil.resolveEffectiveDialect(sql), "mysql sqlmode");
    }

    @Test
    public void detectGbaseSqlmodeChangeRecognizesModes() {
        Assert.assertEquals("oracle", SqlParserUtil.detectGbaseSqlmodeChange("SET ENVIRONMENT SQLMODE 'oracle'"),
                "oracle mode");
        Assert.assertEquals("mysql", SqlParserUtil.detectGbaseSqlmodeChange("SET ENVIRONMENT SQLMODE \"mysql\""),
                "mysql mode");
        Assert.assertEquals("gbase", SqlParserUtil.detectGbaseSqlmodeChange("SET ENVIRONMENT SQLMODE 'gbase'"),
                "gbase mode");
        Assert.assertEquals("mysql", InformixFamilySqlParser.detectGbaseSqlmodeChange(
                        "-- exported object header\n/* another header */ SET\n ENVIRONMENT SQLMODE 'MySQL';"),
                "leading comments and whitespace do not hide sqlmode change");
        Assert.assertNull(SqlParserUtil.detectGbaseSqlmodeChange("SELECT 1"), "no mode change");
        Assert.assertNull(InformixFamilySqlParser.detectGbaseSqlmodeChange(
                        "SELECT 'SET ENVIRONMENT SQLMODE ''mysql''' FROM dual"),
                "sqlmode text inside a statement is not a mode change");
        Assert.assertNull(SqlParserUtil.detectGbaseSqlmodeChange(""), "empty input");
    }

    @Test
    public void oraclePackageMemberParsingFindsSpecAndBodyMembers() {
        String ddl = "CREATE OR REPLACE PACKAGE pkg AS\n"
                + "  FUNCTION f1 RETURN NUMBER;\n"
                + "  PROCEDURE p1(x NUMBER);\n"
                + "END pkg;\n"
                + "/\n"
                + "CREATE OR REPLACE PACKAGE BODY pkg AS\n"
                + "  FUNCTION f1 RETURN NUMBER IS BEGIN RETURN 1; END;\n"
                + "  PROCEDURE p1(x NUMBER) IS BEGIN NULL; END;\n"
                + "END pkg;\n"
                + "/";
        List<SqlParserUtil.PackageMember> members = SqlParserUtil.parsePackageMembers(ddl);
        Assert.assertEquals(2, members.size(), "two package members");
        Assert.assertEquals("f1", members.get(0).getName(), "function name");
        Assert.assertEquals("FUNC", members.get(0).getType(), "function type");
        Assert.assertEquals("p1", members.get(1).getName(), "procedure name");
        Assert.assertEquals("PROC", members.get(1).getType(), "procedure type");
    }

    @Test
    public void printPackageFunctionExtractsFunctionBody() {
        String ddl = "CREATE OR REPLACE PACKAGE pkg AS\n"
                + "  FUNCTION f1 RETURN NUMBER;\n"
                + "END pkg;\n"
                + "/\n"
                + "CREATE OR REPLACE PACKAGE BODY pkg AS\n"
                + "  FUNCTION f1 RETURN NUMBER IS BEGIN RETURN 1; END;\n"
                + "END pkg;\n"
                + "/";
        String body = SqlParserUtil.printPackageFunction(ddl, "f1");
        Assert.assertNotEquals("", body, "function body found");
        Assert.assertTrue(body.toLowerCase().contains("function f1"), "body contains function header");
        Assert.assertTrue(body.contains("RETURN 1"), "body contains implementation");
    }

    @Test
    public void plSqlEndSemicolonHelpersKeepBlockTerminator() {
        Assert.assertTrue(SqlParserUtil.endsWithPlSqlEndSemicolon("create type body t is end;"), "type body END;");
        Assert.assertTrue(SqlParserUtil.endsWithPlSqlEndSemicolon("BEGIN NULL; END;\n"), "anonymous END;");
        Assert.assertFalse(SqlParserUtil.endsWithPlSqlEndSemicolon("create type t as object (a int);"), "type spec ends with )");
        Assert.assertFalse(SqlParserUtil.endsWithPlSqlEndSemicolon("select 1;"), "plain select");
        Assert.assertEquals("create type body t is end;",
                SqlParserUtil.ensurePlSqlEndTerminator("create type body t is end\n/\n"),
                "slash stripped and END; kept");
    }

    private static String dialect(String value) {
        Sql sql = new Sql();
        sql.setDialect(value);
        return SqlParserUtil.resolveEffectiveDialect(sql);
    }
}
