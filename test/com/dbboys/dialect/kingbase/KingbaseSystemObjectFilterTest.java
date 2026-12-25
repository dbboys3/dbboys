package com.dbboys.dialect.kingbase;

import com.dbboys.model.Function;
import com.dbboys.model.Schema;
import com.dbboys.model.View;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;

/** Kingbase system statistics objects and generated trigger functions stay out of user folders. */
public class KingbaseSystemObjectFilterTest {

    @Test
    public void filtersSystemSchemasFromSchemaList() {
        List<String> excluded = List.of(
                "anon", "dbms_job", "dbms_scheduler", "dbms_sql", "information_schema",
                "kdb_schedule", "perf", "pg_bitmapindex", "pg_catalog", "pg_temp_1",
                "pg_toast", "pg_toast_temp_1", "src_restrict", "sys_catalog", "sys_hm",
                "sysaudit", "sysmac", "wmsys", "xlog_record_read");
        List<Schema> input = new ArrayList<>();
        for (String name : excluded) {
            input.add(new Schema(name));
        }
        input.add(new Schema("public"));
        input.add(new Schema("user_schema"));

        List<Schema> result = KingbaseMetadataRepository.filterSystemSchemas(input);

        Assert.assertEquals(2, result.size(), "only non-system schemas remain");
        Assert.assertEquals("public", result.get(0).getName(), "public schema retained");
        Assert.assertEquals("user_schema", result.get(1).getName(), "user schema retained");
    }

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
