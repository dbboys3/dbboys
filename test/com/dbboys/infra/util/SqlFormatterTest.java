package com.dbboys.infra.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;

/**
 * Tests for {@link SqlFormatter}. Besides exact output snapshots, these tests
 * guard formatting stability (idempotency) and content preservation so future
 * optimizations or refactors cannot silently corrupt SQL text.
 */
public class SqlFormatterTest {

    @Test
    public void formatsSimpleSelect() {
        String formatted = SqlFormatter.formatSql(
                "select id,name from users where age>18 order by id");
        Assert.assertEquals("select id,\n"
                + "  name\n"
                + "from users\n"
                + "where age > 18\n"
                + "order by id", formatted, "simple select");
    }

    @Test
    public void formatsJoinAndConditions() {
        String sql = "select a.id,b.name from users a join orders b "
                + "on a.id=b.user_id where a.active=1 and b.total>100 "
                + "group by a.id having count(*)>1 order by b.total desc";
        String formatted = SqlFormatter.formatSql(sql);
        Assert.assertEquals("select a.id,\n"
                + "  b.name\n"
                + "from users a\n"
                + "join orders b\n"
                + "  on a.id = b.user_id\n"
                + "where a.active = 1\n"
                + "  and b.total > 100\n"
                + "group by a.id\n"
                + "having count(*) > 1\n"
                + "order by b.total desc", formatted, "join/where/group/having/order");
    }

    @Test
    public void formatsFunctionsAndProtectsStrings() {
        String formatted = SqlFormatter.formatSql(
                "select count(*),max(amount) from orders "
                        + "where status='PAID;X' and note like '%a,b%'");
        Assert.assertEquals("select count(*),\n"
                + "  max(amount)\n"
                + "from orders\n"
                + "where status = 'PAID;X'\n"
                + "  and note like '%a,b%'", formatted, "functions and strings");
    }

    @Test
    public void formatsWindowOverClause() {
        String formatted = SqlFormatter.formatSql(
                "select sum(amount) over(partition by user_id order by created_at) from orders");
        Assert.assertEquals("select sum(amount) over\n"
                + "  (\n"
                + "    partition by user_id\n"
                + "    order by created_at\n"
                + "  )\n"
                + "from orders", formatted, "window function");
    }

    @Test
    public void formatsUnionCombinedQueries() {
        String formatted = SqlFormatter.formatSql(
                "select * from t1 union all select * from t2 union select * from t3");
        Assert.assertEquals("select *\n"
                + "from t1\n"
                + "union all\n"
                + "select *\n"
                + "from t2\n"
                + "union\n"
                + "select *\n"
                + "from t3", formatted, "union");
    }

    @Test
    public void formatsCreateTableColumns() {
        String formatted = SqlFormatter.formatSql(
                "create table customer(cust_id integer primary key,"
                        + "cust_name varchar(50) not null,cust_addr varchar(200),unique(cust_name))");
        Assert.assertEquals("create table customer\n"
                + "  (\n"
                + "    cust_id integer primary key,\n"
                + "    cust_name varchar(50) not null,\n"
                + "    cust_addr varchar(200),\n"
                + "    unique(cust_name)\n"
                + "  )", formatted, "create table");
    }

    @Test
    public void formatsInsertValues() {
        String formatted = SqlFormatter.formatSql(
                "insert into users(id,name) values(1,'a'),(2,'b')");
        Assert.assertEquals("insert into users(id,name) values(1,'a'),\n"
                + "  (2,'b')", formatted, "insert");
    }

    @Test
    public void formatsUpdateSetList() {
        String formatted = SqlFormatter.formatSql(
                "update users set name='x',age=age+1 where id=1");
        Assert.assertEquals("update users set name = 'x',\n"
                + "  age = age + 1\n"
                + "where id = 1", formatted, "update");
    }

    @Test
    public void formatsDeleteFrom() {
        String formatted = SqlFormatter.formatSql("delete from users where id in(1,2,3)");
        Assert.assertEquals("delete\n"
                + "from users\n"
                + "where id in(1,2,3)", formatted, "delete (current layout)");
    }

    @Test
    public void formatsWithCte() {
        String formatted = SqlFormatter.formatSql(
                "with cte as(select id from t where x=1) select * from cte");
        Assert.assertEquals("with cte as\n"
                + "  (\n"
                + "    select id\n"
                + "    from t\n"
                + "    where x = 1\n"
                + "  )\n"
                + "select *\n"
                + "from cte", formatted, "CTE");
    }

    @Test
    public void signedNumericLiteralsStayIntact() {
        String formatted = SqlFormatter.formatSql(
                "select * from t where a=-1 and b=+2");
        Assert.assertEquals("select *\n"
                + "from t\n"
                + "where a = -1\n"
                + "  and b = +2", formatted, "signed literals");
    }

    @Test
    public void commentsAndQuotedTextArePreservedVerbatim() {
        String formatted = SqlFormatter.formatSql(
                "select 'a;b,(c) select from' as s,/* comment , ( ; */ 1 as x from dual");
        Assert.assertEquals("select 'a;b,(c) select from' as s,\n"
                + "  /* comment , ( ; */\n"
                + "  1 as x\n"
                + "from dual", formatted, "protected text");
        Assert.assertTrue(formatted.contains("'a;b,(c) select from'"), "single-quoted text preserved");
        Assert.assertTrue(formatted.contains("/* comment , ( ; */"), "comment preserved");
    }

    @Test
    public void formattingIsIdempotent() {
        List<String> corpus = List.of(
                "select id,name from users where age>18 order by id",
                "select a.id,b.name from users a join orders b on a.id=b.user_id "
                        + "where a.active=1 and b.total>100 group by a.id having count(*)>1",
                "select sum(amount) over(partition by user_id order by created_at) from orders",
                "select * from t1 union all select * from t2",
                "create table customer(cust_id integer primary key,cust_name varchar(50))",
                "insert into users(id,name) values(1,'a'),(2,'b')",
                "update users set name='x',age=age+1 where id=1",
                "delete from users where id in(1,2,3)",
                "with cte as(select id from t where x=1) select * from cte",
                "select 'a;b,(c) select from' as s,/* c */ 1 as x from dual",
                "select * from t where a=-1 and b=+2",
                "CREATE OR REPLACE PROCEDURE p IS\nBEGIN\n  NULL;\nEND;\n/",
                "CREATE TRIGGER trg AFTER INSERT ON t\nBEGIN\n"
                        + "  INSERT INTO log_tab VALUES (new.id);\n"
                        + "  UPDATE t2 SET touched = CURRENT_TIMESTAMP;\nEND;",
                "SELECT 1; SELECT 2;"
        );
        for (String sql : corpus) {
            String once = SqlFormatter.formatSql(sql);
            String twice = SqlFormatter.formatSql(once);
            Assert.assertEquals(once, twice, "formatting must be idempotent for: " + sql);
        }
    }

    @Test
    public void nullAndBlankInputProduceEmptyOutput() {
        Assert.assertEquals("", SqlFormatter.formatSql(null), "null input");
        Assert.assertEquals("", SqlFormatter.formatSql("   "), "blank input");
    }

    @Test
    public void multipleStatementsAreSeparatedByNewlines() {
        Assert.assertEquals("SELECT 1;\nSELECT 2;",
                SqlFormatter.formatSql("SELECT 1; SELECT 2;"), "multi-statement script");
    }

    @Test
    public void commentOnlyInputIsReturned() {
        Assert.assertEquals("-- just a comment",
                SqlFormatter.formatSql("-- just a comment"), "comment-only input");
    }

    @Test
    public void dialectBlocksKeepTheirContent() {
        String procedure = "CREATE OR REPLACE PROCEDURE p IS\n"
                + "BEGIN\n"
                + "  NULL;\n"
                + "END;\n"
                + "/";
        String formattedProcedure = SqlFormatter.formatSql(procedure);
        Assert.assertTrue(formattedProcedure.contains("CREATE OR REPLACE PROCEDURE p IS"),
                "procedure header preserved");
        Assert.assertTrue(formattedProcedure.contains("NULL;"), "procedure body preserved");
        Assert.assertTrue(formattedProcedure.contains("END;"), "procedure terminator preserved");

        String trigger = "CREATE TRIGGER trg AFTER INSERT ON t\n"
                + "BEGIN\n"
                + "  INSERT INTO log_tab VALUES (new.id);\n"
                + "  UPDATE t2 SET touched = CURRENT_TIMESTAMP;\n"
                + "END;";
        String formattedTrigger = SqlFormatter.formatSql(trigger);
        Assert.assertTrue(formattedTrigger.contains("CREATE TRIGGER trg"), "trigger header preserved");
        Assert.assertTrue(formattedTrigger.contains("INSERT INTO log_tab VALUES (new.id)"),
                "trigger first action preserved");
        Assert.assertTrue(formattedTrigger.contains("UPDATE t2 SET touched"),
                "trigger second action preserved");
        Assert.assertTrue(formattedTrigger.contains("END;"), "trigger terminator preserved");
    }
}
