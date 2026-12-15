package com.dbboys.dialect.gbase8s;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * sysviews.viewtext is stored in fixed-width seqno fragments padded with NUL.
 * Whole-database export must strip padding from every fragment before joining.
 */
public class Gbase8sViewTextExportTest {

    @Test
    public void joiningViewFragmentsRemovesNulPaddingBetweenChunks() {
        String first = "create view fem_view_pstatus as select CASE WHEN (x = '3') THEN '主管"
                + "\u0000\u0000\u0000";
        String second = "领导' END from t\u0000\u0000\u0000";

        String sql = Gbase8sDdlRepository.appendViewTextChunk(null, first);
        sql = Gbase8sDdlRepository.appendViewTextChunk(sql, second);

        Assert.assertFalse(sql.contains("\u0000"),
                "joined view SQL contains no NUL padding");
        Assert.assertContains(sql, "'主管领导'",
                "multibyte label remains continuous across the fragment boundary");
        Assert.assertEquals(count(sql, '('), count(sql, ')'),
                "parentheses remain balanced after joining fragments");
    }

    private static int count(String value, char target) {
        int count = 0;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == target) {
                count++;
            }
        }
        return count;
    }
}
