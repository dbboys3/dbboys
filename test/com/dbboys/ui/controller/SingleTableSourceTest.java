package com.dbboys.ui.controller;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class SingleTableSourceTest {

    @Test
    public void usesExistingGetFromTableAndRejectsMultiTableForms() {
        Assert.assertEquals("users", ResultSetTabController.singleSourceTable("select * from users"),
                "single table resolved via SqlParserUtil.getFromTable");
        Assert.assertEquals("shop.users", ResultSetTabController.singleSourceTable(
                "select u.id from shop.users u where u.id = 1"), "schema table with alias");
        Assert.assertNull(ResultSetTabController.singleSourceTable(
                "select * from t1 join t2 on t1.id = t2.id"), "join returns null");
        Assert.assertNull(ResultSetTabController.singleSourceTable(
                "select * from t1 left join t2 on t1.id = t2.id"), "left join returns null");
        Assert.assertNull(ResultSetTabController.singleSourceTable("select * from t1, t2"),
                "comma multi-table rejected");
        Assert.assertNull(ResultSetTabController.singleSourceTable("select 1"), "no FROM rejected");
        Assert.assertNull(ResultSetTabController.singleSourceTable(null), "null SQL rejected");
    }
}
