package com.dbboys.core;

import com.dbboys.test.Test;
import com.dbboys.test.Assert;

import java.util.Map;
import java.util.Set;

public class DatabaseObjectVisibilityTest {

    @Test
    public void hiddenObjectDoesNotLeakItsSeparateTerminator() {
        DatabaseObjectVisibility visibility = new DatabaseObjectVisibility(
                Map.of(DatabaseObjectVisibility.Kind.TRIGGER, Set.of("trg_visible")));
        StringBuilder output = new StringBuilder();
        DdlSink sink = visibility.filter(output::append);

        sink.append("-- ### START: output trigger.\n\n");
        sink.append("CREATE OR REPLACE TRIGGER SREF_CON_TRIGGER AFTER INSERT ON EMP FOR EACH ROW\n"
                + "BEGIN NULL; END;\n");
        sink.append("\n/\n\n");
        sink.append("CREATE OR REPLACE TRIGGER TRG_VISIBLE BEFORE INSERT ON EMP FOR EACH ROW\n"
                + "BEGIN NULL; END;\n");
        sink.append("\n/\n\n");

        String sql = output.toString();
        Assert.assertFalse(sql.contains("SREF_CON_TRIGGER"), "hidden trigger removed");
        Assert.assertFalse(sql.contains("\n/\n\n\nCREATE OR REPLACE"),
                "hidden trigger terminator removed");
        Assert.assertTrue(sql.contains("TRG_VISIBLE"), "visible trigger retained");
        Assert.assertTrue(sql.stripTrailing().endsWith("/"), "visible trigger terminator retained");
    }

    @Test
    public void visibleObjectInitialTerminatorIsRetained() {
        DatabaseObjectVisibility visibility = new DatabaseObjectVisibility(
                Map.of(DatabaseObjectVisibility.Kind.TRIGGER, Set.of("trg_visible")));
        StringBuilder output = new StringBuilder();
        DdlSink sink = visibility.filter(output::append);

        sink.append("CREATE OR REPLACE TRIGGER TRG_VISIBLE BEFORE INSERT ON EMP FOR EACH ROW\n"
                + "BEGIN NULL; END;\n");
        sink.append("\n/\n\n");

        Assert.assertTrue(output.toString().stripTrailing().endsWith("/"),
                "visible trigger terminator retained");
    }
}
