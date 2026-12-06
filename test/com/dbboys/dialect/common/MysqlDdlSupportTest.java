package com.dbboys.dialect.common;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class MysqlDdlSupportTest {

    @Test
    public void wrapsRoutineAndRemovesTrailingSemicolon() {
        String wrapped = MysqlDdlSupport.wrapDelimiterBlock(
                "CREATE PROCEDURE p()\nBEGIN\n  SELECT 1;\nEND;");
        Assert.assertEquals(
                "DELIMITER $$\n"
                        + "CREATE PROCEDURE p()\n"
                        + "BEGIN\n"
                        + "  SELECT 1;\n"
                        + "END\n"
                        + "$$",
                wrapped,
                "routine delimiter block");
    }

    @Test
    public void preservesUnsupportedDdl() {
        Assert.assertEquals("--", MysqlDdlSupport.wrapDelimiterBlock("--"),
                "unsupported placeholder");
        Assert.assertEquals("", MysqlDdlSupport.wrapDelimiterBlock(""),
                "empty DDL");
    }

    @Test
    public void removesDefinerClause() {
        Assert.assertEquals(
                "CREATE PROCEDURE `proc_get_count`(OUT total INT)\nBEGIN\n  SELECT 1;\nEND",
                MysqlDdlSupport.removeDefiner(
                        "CREATE DEFINER=`root`@`%` PROCEDURE `proc_get_count`(OUT total INT)\n"
                                + "BEGIN\n  SELECT 1;\nEND"),
                "definer clause removed");
    }
}
