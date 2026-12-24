package com.dbboys.ui.controller;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

public class ResultSetTabControllerColumnsTest {

    @Test
    public void keepsRowNumberColumnWhenOnlyItRemains() {
        ObservableList<Object> columns = FXCollections.observableArrayList("rowNumberColumn");
        ResultSetTabController.retainRowNumberColumn(columns);
        Assert.assertEquals(1, columns.size(), "row-number column must not be cleared on fresh grid");
        Assert.assertEquals("rowNumberColumn", columns.get(0), "first column stays row-number column");
    }

    @Test
    public void removesOnlyDataColumnsAndKeepsFirstColumn() {
        ObservableList<Object> columns = FXCollections.observableArrayList("rowNumber", "id", "name", "amount");
        ResultSetTabController.retainRowNumberColumn(columns);
        Assert.assertEquals(1, columns.size(), "only row-number column retained");
        Assert.assertEquals("rowNumber", columns.get(0), "index 0 preserved");
    }

    @Test
    public void toleratesNullOrEmptyList() {
        ResultSetTabController.retainRowNumberColumn(null);
        ObservableList<Object> empty = FXCollections.observableArrayList();
        ResultSetTabController.retainRowNumberColumn(empty);
        Assert.assertEquals(0, empty.size(), "empty list stays empty without error");
    }
}
