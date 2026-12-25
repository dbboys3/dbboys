package com.dbboys.service;

import com.dbboys.core.SqlParser;
import com.dbboys.dialect.mysql.MysqlSqlParser;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

public class SqlImportStreamWalkerTest {

    @Test
    public void readerWalkerProducesIdenticalStatementsToStringWalker() throws Exception {
        String sql = "-- comment\ninsert into t values ('x;y'), ('中文');\n"
                + "DELIMITER $$\n"
                + "CREATE PROCEDURE p1() BEGIN SELECT '$$'; SELECT 2; END$$\n"
                + "DELIMITER ;\n"
                + "insert into t values ('tail');\n"
                + "insert into t values ('no-semi')";

        SqlParser parser = new MysqlSqlParser();
        List<String> sList = new ArrayList<>();
        List<Boolean> sMulti = new ArrayList<>();
        SqlImportStatementWalker.walk(null, null, parser, sql, () -> false, (statement, multi) -> {
            sList.add(statement);
            sMulti.add(multi);
            return 1;
        });

        Assert.assertTrue(sList.size() >= 4, "fixture produced multiple statements");

        List<String> rList = new ArrayList<>();
        List<Boolean> rMulti = new ArrayList<>();
        for (int buf : new int[]{7, 31, 512}) {
            rList.clear();
            rMulti.clear();
            SqlImportStatementWalker.walk(null, null, parser, new StringReader(sql), buf, () -> false,
                    (statement, multi) -> {
                        rList.add(statement);
                        rMulti.add(multi);
                        return 1;
                    });
            Assert.assertEquals(sList, rList, "statements identical at readBuffer=" + buf);
            Assert.assertEquals(sMulti, rMulti, "multiLine flags identical at readBuffer=" + buf);
        }
    }
}
