package com.dbboys.dialect.gbase8s;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;

public class Gbase8sSqlModeDdlSupportTest {

    @Test
    public void firstExecutableDdlStatementDeterminesTableMode() {
        String mysqlDdl = """
                -- exported table DDL
                /* metadata header */
                SET ENVIRONMENT SQLMODE 'MySQL';
                CREATE TABLE `orders` (`id` INT);
                SET ENVIRONMENT SQLMODE 'Oracle';
                """;
        Assert.assertEquals("MySQL",
                Gbase8sSqlModeDdlSupport.sqlModeFromDdl(mysqlDdl),
                "leading comments and later modes must not affect detection");
        Assert.assertEquals("Oracle",
                Gbase8sSqlModeDdlSupport.sqlModeFromDdl(
                        "  set environment sqlmode \"oracle\";\ncreate table t(a number);"),
                "double-quoted mode and mixed case");
        Assert.assertNull(
                Gbase8sSqlModeDdlSupport.sqlModeFromDdl(
                        "CREATE TABLE t(a INT);\nSET ENVIRONMENT SQLMODE 'MySQL';"),
                "a later mode switch is not the table's declared mode");
    }

    @Test
    public void generatedDdlUsesTheTableModeDialectAndQuotes() {
        String mysqlMode = "MySQL";
        Assert.assertEquals("`orders`",
                Gbase8sSqlModeDdlSupport.quoteQualifiedIdentifier("orders", mysqlMode),
                "MySQL mode table");
        Assert.assertEquals("`order-item`",
                Gbase8sSqlModeDdlSupport.quoteIdentifier("order-item", mysqlMode),
                "MySQL mode column");
        Assert.assertEquals(
                "ALTER TABLE `orders` ADD COLUMN `order-item` VARCHAR(20);",
                Gbase8sSqlModeDdlSupport.addColumnsSql(
                        "orders", List.of("`order-item` VARCHAR(20)"), mysqlMode),
                "MySQL ADD syntax");
        Assert.assertEquals(
                "ALTER TABLE `orders` MODIFY COLUMN `order-item` VARCHAR(40) NOT NULL;",
                Gbase8sSqlModeDdlSupport.modifyColumnsSql(
                        "orders", List.of("`order-item` VARCHAR(40) NOT NULL"), mysqlMode),
                "MySQL MODIFY syntax");
        Assert.assertEquals(
                "ALTER TABLE `orders` ADD COLUMN `code` VARCHAR(20), ADD COLUMN `amount` DECIMAL(10, 2);",
                Gbase8sSqlModeDdlSupport.addColumnsSql(
                        "orders",
                        List.of("`code` VARCHAR(20)", "`amount` DECIMAL(10, 2)"),
                        mysqlMode),
                "MySQL combines multiple ADD COLUMN clauses");
        Assert.assertEquals(
                "ALTER TABLE `orders` MODIFY COLUMN `code` VARCHAR(40), "
                        + "MODIFY COLUMN `amount` DECIMAL(12, 2);",
                Gbase8sSqlModeDdlSupport.modifyColumnsSql(
                        "orders",
                        List.of("`code` VARCHAR(40)", "`amount` DECIMAL(12, 2)"),
                        mysqlMode),
                "MySQL combines multiple MODIFY COLUMN clauses");
        Assert.assertEquals(
                "ALTER TABLE `orders` DROP COLUMN `legacy_a`, DROP COLUMN `legacy_b`;",
                Gbase8sSqlModeDdlSupport.dropColumnsSql(
                        "orders", List.of("legacy_a", "legacy_b"), mysqlMode),
                "MySQL combines multiple DROP COLUMN clauses");

        Assert.assertEquals("\"ORDER ITEM\"",
                Gbase8sSqlModeDdlSupport.quoteIdentifier("ORDER ITEM", "Oracle"),
                "Oracle mode uses double quotes for names requiring them");
        Assert.assertEquals("orders",
                Gbase8sSqlModeDdlSupport.quoteIdentifier("orders", "GBase"),
                "native mode keeps a simple lower-case name");
        Assert.assertEquals(
                "ALTER TABLE \"ORDER ITEM\" RENAME TO \"ORDER DETAIL\";",
                Gbase8sSqlModeDdlSupport.renameTableSql(
                        "ORDER ITEM", "ORDER DETAIL", "Oracle"),
                "Oracle RENAME syntax");
    }

    @Test
    public void executionScriptStartsWithTheTableModeSwitch() {
        Assert.assertEquals("SET ENVIRONMENT SQLMODE 'MySQL';",
                Gbase8sSqlModeDdlSupport.setSqlModeStatement("sqlmode=mysql"),
                "canonical database spelling is used in the switch");
        Assert.assertEquals("SET ENVIRONMENT SQLMODE 'GBase';",
                Gbase8sSqlModeDdlSupport.setSqlModeStatement(null),
                "missing mode falls back to native GBase");
    }
}
