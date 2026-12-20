package com.dbboys.ui.component;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

public class InlineTableEditSupportTest {

    @Test
    public void readFieldTextHandlesNullAndIndexBounds() {
        Assert.assertEquals("", InlineTableEditSupport.readFieldText(null, 1), "null row yields empty text");
        ObservableList<String> row = FXCollections.observableArrayList(null, null);
        Assert.assertEquals("", InlineTableEditSupport.readFieldText(row, 1), "null cell value yields empty text");
        Assert.assertEquals("", InlineTableEditSupport.readFieldText(row, 5), "out of range yields empty text");
        Assert.assertEquals("", InlineTableEditSupport.readFieldText(row, -1), "negative index yields empty text");

        row.set(1, "abc");
        Assert.assertEquals("abc", InlineTableEditSupport.readFieldText(row, 1), "non null value returned");
    }

    @Test
    public void writeFieldTextSyncsTargetColumnWithoutTouchingOthers() {
        ObservableList<String> row = FXCollections.observableArrayList("true", "oldKey", "oldVal");
        InlineTableEditSupport.writeFieldText(row, 2, "newVal");
        Assert.assertEquals("oldKey", row.get(1), "other column untouched");
        Assert.assertEquals("newVal", row.get(2), "target column updated live");

        InlineTableEditSupport.writeFieldText(row, 1, "newKey");
        Assert.assertEquals("newKey", row.get(1), "custom name column updated");

        InlineTableEditSupport.writeFieldText(row, 1, null);
        Assert.assertEquals("", row.get(1), "null field text stored as empty string");
        InlineTableEditSupport.writeFieldText(row, 99, "ignored");
        InlineTableEditSupport.writeFieldText(null, 1, "ignored");
        Assert.assertEquals("newVal", row.get(2), "out of range write ignored");
    }

    @Test
    public void customPropRowCheckSeparatesBuiltInAndCustomNames() {
        Assert.assertTrue(InlineTableEditSupport.isCustomPropRow(FXCollections.observableArrayList("true", "", "")),
                "custom added prop row editable name");
        Assert.assertFalse(InlineTableEditSupport.isCustomPropRow(FXCollections.observableArrayList(null, "loginTimeout", "10")),
                "built-in prop row name not editable");
        Assert.assertFalse(InlineTableEditSupport.isCustomPropRow(FXCollections.observableArrayList("false", "a", "b")),
                "explicit false flag not custom row");
        Assert.assertFalse(InlineTableEditSupport.isCustomPropRow(FXCollections.observableArrayList()),
                "empty row not custom row");
    }

    @Test
    public void sqlParamResultPreservesEmptyStringVersusNullConvention() {
        ObservableList<String> row = FXCollections.observableArrayList(null, null);
        Assert.assertNull(InlineTableEditSupport.paramResultValue(row, 1), "untouched null stays SQL NULL");

        InlineTableEditSupport.writeFieldText(row, 1, "2024-01-01");
        Assert.assertEquals("2024-01-01", InlineTableEditSupport.paramResultValue(row, 1), "typed value returned");

        InlineTableEditSupport.writeFieldText(row, 1, "");
        Assert.assertEquals("", InlineTableEditSupport.paramResultValue(row, 1),
                "explicitly cleared input stays empty string like previous edit commit");

        InlineTableEditSupport.writeFieldText(row, 1, "[NULL]");
        Assert.assertEquals("[NULL]", InlineTableEditSupport.readFieldText(row, 1),
                "[NULL] literal kept in editor across refresh");
        Assert.assertNull(InlineTableEditSupport.paramResultValue(row, 1), "[NULL] maps to SQL NULL on confirm");

        Assert.assertNull(InlineTableEditSupport.paramResultValue(FXCollections.observableArrayList("x"), 1),
                "short row returns null safely");
        Assert.assertNull(InlineTableEditSupport.paramResultValue(null, 1), "null row returns null safely");
    }
}
