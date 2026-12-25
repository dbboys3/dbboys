package com.dbboys.dialect.gbase8s;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;

public class Gbase8sTypeDdlTest {

    @Test
    public void finishTypePartAppendsMissingSemicolonAndKeepsSingleOne() {
        Assert.assertEquals("create type t as object (a int);",
                Gbase8sDdlRepository.finishTypePart("  create type t as object (a int)  "), "append ;");
        Assert.assertEquals("create type body t is end;",
                Gbase8sDdlRepository.finishTypePart("create type body t is end;;\n"), "single ;");
        Assert.assertEquals("", Gbase8sDdlRepository.finishTypePart("  ; ; "), "blank only");
        Assert.assertEquals("", Gbase8sDdlRepository.finishTypePart(null), "null input");
    }

    @Test
    public void formatTypeDdlWritesSqlmodeAndSlashTerminators() {
        List<String> parts = List.of(
                "create type t as object (a int);",
                "create type body t is end;");
        Assert.assertEquals("SET ENVIRONMENT SQLMODE 'Oracle';\n"
                        + "create type t as object (a int);\n/\n"
                        + "create type body t is end;\n/\n",
                Gbase8sDdlRepository.formatTypeDdl(parts, true), "with sqlmode and slash");
        Assert.assertEquals("create type t as object (a int);\n/\ncreate type body t is end;\n/\n",
                Gbase8sDdlRepository.formatTypeDdl(parts, false), "without sqlmode");
        Assert.assertEquals("", Gbase8sDdlRepository.formatTypeDdl(List.of(), true), "empty list");
        Assert.assertEquals("", Gbase8sDdlRepository.formatTypeDdl(null, true), "null list");
    }
}
