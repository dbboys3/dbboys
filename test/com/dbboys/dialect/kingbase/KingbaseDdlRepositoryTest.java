package com.dbboys.dialect.kingbase;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class KingbaseDdlRepositoryTest {

    @Test
    public void packageSpecificationAndBodyAreSeparateUnits() {
        String ddl = KingbaseDdlRepository.combinePackageDdl(
                "CREATE OR REPLACE PACKAGE pkg AS PROCEDURE p; END;",
                "CREATE OR REPLACE PACKAGE BODY pkg AS PROCEDURE p IS BEGIN NULL; END; END;");

        Assert.assertContains(ddl, "PACKAGE pkg AS", "package spec retained");
        Assert.assertContains(ddl, "PACKAGE BODY pkg AS", "package body retained");
        Assert.assertEquals(2, count(ddl, "\n/"), "spec and body have slash terminators");
        Assert.assertTrue(ddl.stripTrailing().endsWith("/"), "final slash retained");
    }

    @Test
    public void ddlContainingPackageBodyIsNotDuplicated() {
        String ddl = KingbaseDdlRepository.combinePackageDdl(
                "CREATE OR REPLACE PACKAGE pkg AS PROCEDURE p; END;\n"
                        + "CREATE OR REPLACE PACKAGE BODY pkg AS PROCEDURE p IS BEGIN NULL; END; END;",
                "CREATE OR REPLACE PACKAGE BODY pkg AS PROCEDURE p IS BEGIN NULL; END; END;");

        Assert.assertEquals(1, count(ddl, "PACKAGE BODY"), "body emitted once");
    }

    @Test
    public void fragmentsReceivePackageAndBodyHeaders() {
        String spec = """
                -- public declarations
                  c_pi CONSTANT NUMBER := 3.14;
                  FUNCTION factorial(p_n NUMBER) RETURN NUMBER;
                END pkg_math;""";
        String body = """
                -- implementations
                  FUNCTION factorial(p_n NUMBER) RETURN NUMBER IS
                  BEGIN
                    RETURN 1;
                  END factorial;
                END pkg_math;""";

        String ddl = KingbaseDdlRepository.combinePackageDdl(spec, body);

        Assert.assertContains(ddl, "CREATE OR REPLACE PACKAGE pkg_math AS",
                "package specification header added");
        Assert.assertContains(ddl, "CREATE OR REPLACE PACKAGE BODY pkg_math AS",
                "package body header added");
        Assert.assertContains(ddl, "-- public declarations", "spec comments preserved");
        Assert.assertContains(ddl, "-- implementations", "body comments preserved");
        Assert.assertEquals(2, count(ddl, "\n/"), "fragment declarations terminated separately");
    }

    private static int count(String text, String token) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(token, index)) >= 0) {
            count++;
            index += token.length();
        }
        return count;
    }
}
