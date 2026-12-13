package com.dbboys.infra.util;

import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class SqlIdentifierUtilTest {

    private static Connect connect(String dbType, String sqlMode) {
        Connect connect = new Connect();
        connect.setDbtype(dbType);
        connect.setSqlmode(sqlMode);
        return connect;
    }

    @Test
    public void sourceIdentifiersFollowProductQuoteRules() {
        Assert.assertEquals("\"SCHEMA\".\"TABLE\"",
                SqlIdentifierUtil.quotePath("SCHEMA.TABLE", "ORACLE", ""),
                "Oracle uses double quotes");
        Assert.assertEquals("\"ID\"",
                SqlIdentifierUtil.quoteIdentifier(connect("ORACLE", ""), "ID"),
                "Oracle column uses double quotes");

        Assert.assertEquals("`SCHEMA`.`TABLE`",
                SqlIdentifierUtil.quotePath("SCHEMA.TABLE", "MYSQL", ""),
                "MySQL uses backticks");
        Assert.assertEquals("`ID`",
                SqlIdentifierUtil.quoteIdentifier(connect("MYSQL", ""), "ID"),
                "MySQL column uses backticks");

        Assert.assertEquals("[SCHEMA].[TABLE]",
                SqlIdentifierUtil.quotePath("SCHEMA.TABLE", "SQLSERVER", ""),
                "SQL Server uses brackets");

        Assert.assertEquals("SCHEMA.TABLE",
                SqlIdentifierUtil.quotePath("SCHEMA.TABLE", "GBASE 8S", "oracle"),
                "GBase 8s Oracle mode does not use identifier quotes");
        Assert.assertEquals("SCHEMA.TABLE",
                SqlIdentifierUtil.quotePath("SCHEMA.TABLE", "GBASE 8S", "gbase"),
                "GBase 8s native mode does not use identifier quotes");
        Assert.assertEquals("SCHEMA.TABLE",
                SqlIdentifierUtil.quotePath("SCHEMA.TABLE", "GBASE 8S", "mysql"),
                "GBase 8s MySQL mode does not use identifier quotes");
        Assert.assertEquals("ID",
                SqlIdentifierUtil.quoteIdentifier("ID", "GBASE 8S", "oracle"),
                "GBase 8s Oracle mode column does not use quotes");
        Assert.assertEquals("ID",
                SqlIdentifierUtil.quoteIdentifier("ID", "GBASE 8S", "gbase"),
                "GBase 8s native mode column does not use quotes");
        Assert.assertEquals("ID",
                SqlIdentifierUtil.quoteIdentifier("ID", "GBASE 8S", "mysql"),
                "GBase 8s MySQL mode column does not use quotes");

        Assert.assertEquals("\"SCHEMA\".\"TABLE\"",
                SqlIdentifierUtil.quotePath("SCHEMA.TABLE", "KINGBASE", "oracle"),
                "Kingbase uses double quotes");
    }

    @Test
    public void targetOverwriteIdentifiersUseDefaultCaseAndQuotes() {
        Assert.assertEquals("\"MY_TABLE\"",
                SqlIdentifierUtil.defaultTargetIdentifier("my_table", "ORACLE", "ORACLE"),
                "Oracle target defaults to upper-case double quotes");
        Assert.assertEquals("\"my_table\"",
                SqlIdentifierUtil.defaultTargetIdentifier("MY_TABLE", "KINGBASE", "oracle"),
                "Kingbase unquoted DDL is stored lower-case");
        Assert.assertEquals("`my_table`",
                SqlIdentifierUtil.defaultTargetIdentifier("MY_TABLE", "MYSQL", "MYSQL"),
                "MySQL target defaults to lower-case backticks");
        Assert.assertEquals("MY_TABLE",
                SqlIdentifierUtil.defaultTargetIdentifier("MY_TABLE", "GBASE 8S", "oracle"),
                "GBase 8s Oracle mode overwrite names stay unquoted");
        Assert.assertEquals("MY_TABLE",
                SqlIdentifierUtil.defaultTargetIdentifier("MY_TABLE", "GBASE 8S", "gbase"),
                "GBase 8s native mode overwrite names stay unquoted");
        Assert.assertEquals("MY_TABLE",
                SqlIdentifierUtil.defaultTargetIdentifier("MY_TABLE", "GBASE 8S", "mysql"),
                "GBase 8s MySQL mode overwrite names stay unquoted");
        Assert.assertEquals("[MY_TABLE]",
                SqlIdentifierUtil.defaultTargetIdentifier("MY_TABLE", "SQLSERVER", ""),
                "SQL Server overwrite names use brackets");
        Assert.assertEquals("My_Table",
                SqlIdentifierUtil.defaultTargetIdentifier("My_Table", "SQLITE", ""),
                "SQLite keeps the name and its dialect adds quotes");
    }

    @Test
    public void gbaseExportUsesBareTableName() {
        Assert.assertEquals("t",
                SqlIdentifierUtil.qualifiedTable(connect("GBASE 8S", "sqlmode=mysql"),
                        "gbasedbt", "t"),
                "GBase 8s MySQL mode must not treat owner as schema");
        Assert.assertEquals("t",
                SqlIdentifierUtil.qualifiedTable(connect("GBASE 8S", "sqlmode=oracle"),
                        "gbasedbt", "t"),
                "GBase 8s Oracle mode must not treat owner as schema");
        Assert.assertEquals("t",
                SqlIdentifierUtil.qualifiedTable(connect("INFORMIX", ""),
                        "informix", "t"),
                "Informix export must not treat owner as schema");
        Assert.assertEquals("t",
                SqlIdentifierUtil.qualifiedTable(connect("GBASE 8S", "sqlmode=mysql"),
                        "gbasedbt", "gbasedbt.t"),
                "already qualified GBase table names must be reduced to the bare name");
    }
}
