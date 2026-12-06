package com.dbboys.service.ddl;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class DdlTextSupportTest {

    @Test
    public void ensureTrailingNewlineAddsOneLineBreak() {
        Assert.assertEquals("CREATE TABLE t(id NUMBER);\n",
                DdlTextSupport.ensureTrailingNewline("CREATE TABLE t(id NUMBER);"),
                "final newline added");
    }

    @Test
    public void ensureTrailingNewlineDoesNotAddBlankLine() {
        String ddl = "CREATE TABLE t(id NUMBER);\n";
        Assert.assertEquals(ddl, DdlTextSupport.ensureTrailingNewline(ddl),
                "existing final newline retained");
    }

    @Test
    public void ensureTrailingNewlineLeavesEmptyTextEmpty() {
        Assert.assertEquals("", DdlTextSupport.ensureTrailingNewline(""),
                "empty DDL remains empty");
    }
}
