package com.dbboys.infra.util;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

public class SqlParserUtilStreamTest {

    @Test
    public void streamSegmentsMatchStringSegmentsAcrossTinyChunks() throws Exception {
        String sql = "-- 头部注释\r\n"
                + "insert into t values ('a;b', \"x;y\");\n"
                + "DELIMITER $$\n"
                + "CREATE PROCEDURE p() BEGIN SELECT 1; SELECT '$$'; END$$\n"
                + "delimiter ;\n"
                + "/* block ; comment */ SELECT $$hello;world$$ FROM dual;\n"
                + "insert into t values ('中文字符串;测试');  \n";
        List<String> expected = new ArrayList<>();
        SqlParserUtil.forEachSegment(sql, s -> {
            expected.add(s.getText());
            return true;
        });

        for (int bufSize : new int[]{3, 7, 13, 64, 4096}) {
            List<String> actual = new ArrayList<>();
            SqlParserUtil.forEachStreamSegment(new StringReader(sql), bufSize, () -> false, s -> {
                actual.add(s.getText());
                return true;
            });
            Assert.assertEquals(expected, actual, "segments match string segments at buffer=" + bufSize);
        }
    }
}
