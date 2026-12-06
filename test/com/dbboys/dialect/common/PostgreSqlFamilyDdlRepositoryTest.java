package com.dbboys.dialect.common;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class PostgreSqlFamilyDdlRepositoryTest {

    @Test
    public void unwrapsOpenGaussFunctionRecordDefinition() {
        String value = """
                (2,"CREATE OR REPLACE FUNCTION public.func_factorial(p_n NUMBER)
                RETURN numeric NOT FENCED NOT SHIPPABLE
                AS DECLARE v_result NUMBER := 1;
                BEGIN
                  IF p_n < 0 THEN
                    RAISE_APPLICATION_ERROR(-20001, '阶乘的输入不能为负数');
                  END IF;
                  RETURN v_result;
                END;
                /");
                """;

        String ddl = PostgreSqlFamilyDdlRepository.normalizeFunctionDefinition(value);

        Assert.assertTrue(ddl.startsWith("CREATE OR REPLACE FUNCTION public.func_factorial"),
                "openGauss record wrapper removed");
        Assert.assertNotContains(ddl, "(2,", "record field prefix removed");
        Assert.assertContains(ddl, "RETURN numeric", "function body retained");
        Assert.assertContains(ddl, "END;\n/", "routine delimiter retained");
    }

    @Test
    public void leavesPlainFunctionDefinitionUnchanged() {
        String value = "CREATE OR REPLACE FUNCTION public.f(p_n number) RETURNS numeric AS $$ SELECT 1; $$ LANGUAGE sql;";

        Assert.assertEquals(value,
                PostgreSqlFamilyDdlRepository.normalizeFunctionDefinition(value),
                "plain function DDL passes through");
    }

    @Test
    public void openGaussSequenceDdlQueryAvoidsPgSequenceCatalog() {
        OpenGaussFamilyDdlRepository repository = new OpenGaussFamilyDdlRepository() {
        };

        String sql = repository.sequenceDdlSql();

        Assert.assertContains(sql, "information_schema.sequences", "uses portable sequence metadata");
        Assert.assertNotContains(sql, "pg_sequence", "GBase 8c/openGauss have no pg_sequence catalog");
    }

    @Test
    public void schemaBootstrapFollowsPostgreSqlRules() {
        OpenGaussFamilyDdlRepository repository = new OpenGaussFamilyDdlRepository() {
        };

        Assert.assertEquals("", repository.schemaBootstrapSql("public"),
                "public schema already exists");
        Assert.assertEquals("CREATE SCHEMA \"hr\";\n\n", repository.schemaBootstrapSql("hr"),
                "non-default schema is created explicitly");
    }
}
