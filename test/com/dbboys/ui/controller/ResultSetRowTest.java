package com.dbboys.ui.controller;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import javafx.collections.ObservableList;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class ResultSetRowTest {

    private static ResultSetRow sampleRow() {
        ResultSetRow r = new ResultSetRow(4);
        r.setValueDirect(0, null);
        r.setValueDirect(1, "1");
        r.setValueDirect(2, "alice");
        r.setValueDirect(3, "20");
        return r;
    }

    @Test
    public void backedByFixedValuesAndSupportsListContract() {
        ResultSetRow r = sampleRow();
        Assert.assertEquals(4, r.size(), "size from String[] length");
        Assert.assertEquals("alice", r.get(2), "get reads array");
        String old = r.set(2, "bob");
        Assert.assertEquals("alice", old, "set returns previous value");
        Assert.assertEquals("bob", r.get(2), "set updated array");
        Assert.assertEquals(List.of("1", "bob", "20"), r.subList(1, 4), "List subList contract works");

        r.add(2, "inserted");
        Assert.assertEquals(5, r.size(), "add grows array");
        Assert.assertEquals("inserted", r.get(2), "inserted element at index");
        Assert.assertEquals("inserted", r.remove(2), "remove returns removed");
        Assert.assertEquals(4, r.size(), "remove shrinks array back");
        r.clear();
        Assert.assertEquals(0, r.size(), "clear empties row");
    }

    @Test
    public void editSnapshotUpdateColumnsAndCancelRevert() {
        ResultSetRow r = sampleRow();
        Assert.assertFalse(r.hasPendingDml(), "fresh row has no pending DML");
        r.applyTextEdit(2, "carol");
        Assert.assertTrue(r.isPendingUpdate(), "existing row marked update");
        Assert.assertFalse(r.isPendingInsert(), "existing row not insert");
        Assert.assertTrue(r.hasPendingUpdatedColumn(2), "col 2 marked updated for highlight");
        Assert.assertFalse(r.hasPendingUpdatedColumn(3), "col 3 untouched");
        Assert.assertEquals(Arrays.asList(null, "1", "alice", "20"), r.snapshotAsList(),
                "snapshot holds pre-edit values including row-number slot");

        r.applyTextEdit(3, "30");
        Assert.assertEquals(Arrays.asList(null, "1", "alice", "20"), r.snapshotAsList(),
                "snapshot still holds first-edit snapshot, not overwritten");

        r.revertOnCancel();
        Assert.assertFalse(r.hasPendingDml(), "cancel cleared pending flags");
        Assert.assertEquals("alice", r.get(2), "cancel restored cell value");
        Assert.assertEquals("20", r.get(3), "cancel restored second column too");

        r.markPendingDelete();
        Assert.assertTrue(r.isPendingDelete(), "marked delete");
        Assert.assertTrue(r.hasPendingDml(), "delete counts as pending DML");
        r.applyTextEdit(2, "dave");
        Assert.assertFalse(r.isPendingDelete(), "text edit on pending-delete row unmarks delete");
        Assert.assertTrue(r.isPendingUpdate(), "row now pending update");
    }

    @Test
    public void insertRowEditKeepsInsertOnlyAndNoSnapshot() {
        ResultSetRow r = sampleRow();
        r.markInsert();
        r.applyTextEdit(1, "99");
        r.applyTextEdit(2, "newName");
        Assert.assertTrue(r.isPendingInsert(), "insert stays insert");
        Assert.assertFalse(r.isPendingUpdate(), "insert not marked update");
        Assert.assertNull(r.snapshotAsList(), "insert rows never capture original snapshot");
        Assert.assertEquals("99", r.get(1), "value edited");
    }

    @Test
    public void binaryEditTracksBytesAndClearsAfterSave() {
        ResultSetRow r = sampleRow();
        byte[] bytes = new byte[]{5, 6};
        r.applyBinaryEdit(3, bytes, "[二进制 2 字节, 待保存]");
        Assert.assertTrue(r.hasPendingBinaryEdit(3), "binary edit recorded");
        Assert.assertEquals(bytes, r.binaryEdit(3), "bytes returned");
        Assert.assertTrue(r.hasPendingUpdatedColumn(3), "binary edit highlighted");

        r.clearStateAfterSave();
        Assert.assertFalse(r.hasPendingDml(), "save cleared flags");
        Assert.assertFalse(r.hasPendingBinaryEdit(3), "save cleared binary edits map");
        Assert.assertNull(r.snapshotAsList(), "save cleared snapshot");
    }

    @Test
    public void mutationsFireValidChangeEventsToListeners() {
        ResultSetRow r = sampleRow();
        java.util.List<String> summaries = new java.util.ArrayList<>();
        r.addListener((javafx.collections.ListChangeListener.Change<? extends String> c) -> {
            c.next();
            summaries.add(c.getFrom() + ":" + c.getAddedSize() + ":" + c.getRemovedSize());
        });
        r.set(2, "changed");
        r.add(2, "added");
        r.remove(2);
        r.clear();
        Assert.assertFalse(summaries.isEmpty(), "listener received change events");
        Assert.assertEquals(4, summaries.size(), "set/add/remove/clear each emit one change");
        Assert.assertEquals("2:0:0", summaries.get(0), "set emits update count at index 2");
    }

    @Test
    public void observableInterfaceCompatibility() {
        ObservableList<String> list = sampleRow();
        Assert.assertTrue(list instanceof java.util.List<?>, "is a standard List");
        Assert.assertEquals(4, list.size(), "size via ObservableList interface");
        ObservableList<String> copy = ResultSetRow.copyOf(list);
        Assert.assertEquals("alice", copy.get(2), "copyOf copies values");
    }

    @Test
    public void binaryEditsMapCopiedByRowDataSafely() {
        ResultSetRow r = sampleRow();
        byte[] b = new byte[]{1};
        r.applyBinaryEdit(1, b, "marker");
        Map<Integer, byte[]> m = r.binaryEditsMap();
        Assert.assertNotNull(m, "map present");
        ResultSetBatchSqlBuilder.RowData rd = new ResultSetBatchSqlBuilder.RowData(r, null, m);
        r.clearStateAfterSave();
        Assert.assertEquals(b, rd.binaryEdits.get(1), "RowData copied binary map before row state cleared");
    }
}
