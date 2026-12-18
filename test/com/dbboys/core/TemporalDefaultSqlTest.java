package com.dbboys.core;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class TemporalDefaultSqlTest {

    @Test
    public void qualifiedSysdateMapsByTargetMode() {
        String source = "SYSDATE year to second";

        Assert.assertEquals("SYSDATE",
                TemporalDefaultSql.map(source, "ORACLE", "ORACLE"),
                "Oracle target uses bare SYSDATE");
        Assert.assertEquals("SYSDATE",
                TemporalDefaultSql.map(source, "ORACLE", "GBASE 8S"),
                "GBase Oracle mode uses bare SYSDATE");
        Assert.assertEquals("CURRENT YEAR TO SECOND",
                TemporalDefaultSql.map(source, "GBASE 8S", "GBASE 8S"),
                "GBase mode uses a qualified CURRENT");
        Assert.assertEquals("CURRENT_TIMESTAMP",
                TemporalDefaultSql.map(source, "MYSQL", "GBASE 8S"),
                "GBase MySQL mode uses CURRENT_TIMESTAMP");
        Assert.assertEquals("CURRENT_TIMESTAMP",
                TemporalDefaultSql.map(source, "POSTGRESQL", "POSTGRESQL"),
                "PostgreSQL target uses CURRENT_TIMESTAMP");
    }

    @Test
    public void currentDatetimeMapsByTargetFamily() {
        String source = "CURRENT YEAR TO SECOND";

        Assert.assertEquals("CURRENT_TIMESTAMP",
                TemporalDefaultSql.map(source, "ORACLE", "ORACLE"),
                "Oracle target uses CURRENT_TIMESTAMP");
        Assert.assertEquals("SYSDATE",
                TemporalDefaultSql.map(source, "ORACLE", "GBASE 8S"),
                "GBase Oracle mode uses SYSDATE");
        Assert.assertEquals("CURRENT YEAR TO SECOND",
                TemporalDefaultSql.map(source, "GBASE 8S", "GBASE 8S"),
                "GBase mode preserves qualified CURRENT");
        Assert.assertEquals("CURRENT_TIMESTAMP",
                TemporalDefaultSql.map(source, "MYSQL", "GBASE 8S"),
                "GBase MySQL mode uses CURRENT_TIMESTAMP");
        Assert.assertEquals("CURRENT YEAR TO SECOND",
                TemporalDefaultSql.map("CURRENT_TIMESTAMP", "GBASE 8S"),
                "Unqualified current timestamp becomes qualified on GBase");
    }

    @Test
    public void dateDefaultsUseTargetDateSyntax() {
        Assert.assertEquals("TODAY",
                TemporalDefaultSql.map("TODAY", "GBASE 8S"),
                "GBase date default uses TODAY");
        Assert.assertEquals("CURRENT_DATE",
                TemporalDefaultSql.map("TODAY", "ORACLE"),
                "Oracle date default uses CURRENT_DATE");
        Assert.assertEquals("CAST(CURRENT_TIMESTAMP AS DATE)",
                TemporalDefaultSql.map("TODAY", "SQLSERVER"),
                "SQL Server date default uses an explicit cast");
        Assert.assertEquals("CURRENT_DATE",
                TemporalDefaultSql.map("CURRENT YEAR TO DAY", "ORACLE"),
                "A day-qualified CURRENT becomes CURRENT_DATE on Oracle");
    }

    @Test
    public void normalizedExpressionsAllowRedundantParenthesesAndSpacing() {
        Assert.assertEquals("SYSDATE",
                TemporalDefaultSql.map("(  sysdate   year  to second )", "ORACLE"),
                "Spacing and redundant outer parentheses are normalized");
        Assert.assertEquals("CURRENT YEAR TO FRACTION(5)",
                TemporalDefaultSql.map("current  year to fraction ( 5 )", "GBASE 8S"),
                "Qualified CURRENT is canonicalized");
        Assert.assertNull(
                TemporalDefaultSql.map("SYSDATE + 1", "ORACLE"),
                "Arithmetic expressions are not classified as temporal keywords");
    }
}
