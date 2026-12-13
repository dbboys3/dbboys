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
        Assert.assertEquals("`SCHEMA`.`TABLE`",
                SqlIdentifierUtil.quotePath("SCHEMA.TABLE", "GBASE 8S", "mysql"),
                "GBase 8s MySQL mode uses backticks");

        Assert.assertEquals("\"SCHEMA\".\"TABLE\"",
                SqlIdentifierUtil.quotePath("SCHEMA.TABLE", "KINGBASE", "oracle"),
                "Kingbase uses double quotes");
    }
}
