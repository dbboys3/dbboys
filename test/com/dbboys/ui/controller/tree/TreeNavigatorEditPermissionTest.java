package com.dbboys.ui.controller.tree;

import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.model.Table;
import com.dbboys.model.TreeData;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import javafx.scene.control.TreeItem;

public class TreeNavigatorEditPermissionTest {

    @Test
    public void systemDatabaseObjectsAllowRenameAndDeleteWhenConnectionNotReadOnly() {
        Connect conn = new Connect();
        conn.setDbtype("INFORMIX");
        conn.setReadonly(false);

        TreeItem<TreeData> table = tableUnderDatabase(conn, "sysuser");
        Assert.assertTrue(TreeNavigator.canRenameItem(table),
                "object in system/synthetic database can be renamed when not read-only");
        Assert.assertTrue(TreeNavigator.canDeleteItem(table),
                "object in system/synthetic database can be deleted when not read-only");

        TreeItem<TreeData> databaseNode = table.getParent().getParent();
        Assert.assertTrue(TreeNavigator.canRenameItem(databaseNode),
                "system database/schema node itself can be renamed when platform supports it");
        Assert.assertTrue(TreeNavigator.canDeleteItem(databaseNode),
                "system database/schema node itself not blocked by system edit guard");
    }

    @Test
    public void readOnlyConnectionStillBlocksRenameAndDeleteInAnyDatabase() {
        Connect conn = new Connect();
        conn.setDbtype("INFORMIX");
        conn.setReadonly(true);

        for (String dbName : new String[]{"sysuser", "normal_db"}) {
            TreeItem<TreeData> table = tableUnderDatabase(conn, dbName);
            Assert.assertFalse(TreeNavigator.canRenameItem(table),
                    "read-only connection blocks rename even after removing system guard");
            Assert.assertFalse(TreeNavigator.canDeleteItem(table),
                    "read-only connection blocks delete even after removing system guard");
        }

        TreeItem<TreeData> connNode = new TreeItem<>(conn);
        conn.setConn(null);
        Assert.assertTrue(TreeNavigator.canRenameItem(connNode),
                "local connection profile rename is local config and stays allowed");
        Assert.assertTrue(TreeNavigator.canDeleteItem(connNode),
                "local connection profile delete is local config and stays allowed");
    }

    @Test
    public void ordinaryDatabaseObjectUnchangedWhenWritable() {
        Connect conn = new Connect();
        conn.setDbtype("MYSQL");
        conn.setReadonly(false);
        TreeItem<TreeData> table = tableUnderDatabase(conn, "app_db");
        Assert.assertTrue(TreeNavigator.canRenameItem(table), "writable ordinary table rename allowed");
        Assert.assertTrue(TreeNavigator.canDeleteItem(table), "writable ordinary table delete allowed");
    }

    private static TreeItem<TreeData> tableUnderDatabase(Connect conn, String dbName) {
        TreeItem<TreeData> root = new TreeItem<>(conn);
        TreeItem<TreeData> dbNode = new TreeItem<>(new Database(dbName));
        TreeItem<TreeData> folder = new TreeItem<>();
        TreeItem<TreeData> table = new TreeItem<>(new Table("t1"));
        root.getChildren().add(dbNode);
        dbNode.getChildren().add(folder);
        folder.getChildren().add(table);
        return table;
    }
}
