package com.dbboys.dialect.kingbase;

import com.dbboys.model.Function;
import com.dbboys.model.View;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;

/** Kingbase system statistics objects and generated trigger functions stay out of user folders. */
public class KingbaseSystemObjectFilterTest {

    @Test
    public void filtersSystemStatisticsViews() {
        List<View> result = KingbaseMetadataRepository.filterSystemViews(List.of(
                new View("sys_stat_statements"),
                new View("SYS_STAT_STATEMENTS_ALL"),
                new View("user_report")));

        Assert.assertEquals(1, result.size(), "only the user view remains");
        Assert.assertEquals("user_report", result.get(0).getName(), "user view retained");
    }

    @Test
    public void filtersSystemAndTriggerGeneratedFunctions() {
        List<Function> result = KingbaseMetadataRepository.filterSystemFunctions(List.of(
                new Function("sys_stat_statements"),
                new Function("sys_stat_statements_all"),
                new Function("sys_stat_statements_get_reset_time"),
                new Function("sys_stat_statements_limit_len"),
                new Function("sys_stat_statements_reset"),
                new Function("trg_emp_t_salary_chk_1795909908"),
                new Function("trg_emp_t_salary_chk_custom"),
                new Function("user_function")),
                List.of("trg_emp_t_salary_chk"));

        Assert.assertEquals(2, result.size(), "system and generated functions filtered");
        Assert.assertEquals("trg_emp_t_salary_chk_custom", result.get(0).getName(),
                "non-numeric suffix is retained");
        Assert.assertEquals("user_function", result.get(1).getName(), "user function retained");
    }
}
