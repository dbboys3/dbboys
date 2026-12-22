package com.dbboys.ui.controller.tree;

import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.model.Queue;
import com.dbboys.model.SchedulerJob;
import com.dbboys.model.Table;
import com.dbboys.model.TreeData;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import javafx.scene.control.TreeItem;

import java.util.List;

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

    @Test
    public void schedulerJobsSupportBatchDeleteWhenWritable() {
        Connect conn = new Connect();
        conn.setDbtype("ORACLE");
        conn.setReadonly(false);

        TreeItem<TreeData> root = new TreeItem<>(conn);
        TreeItem<TreeData> schema = new TreeItem<>(new Database("TESTUSER"));
        TreeItem<TreeData> folder = new TreeItem<>();
        TreeItem<TreeData> job1 = new TreeItem<>(new SchedulerJob("TEST_JOB1"));
        TreeItem<TreeData> job2 = new TreeItem<>(new SchedulerJob("TEST_JOB2"));
        root.getChildren().add(schema);
        schema.getChildren().add(folder);
        folder.getChildren().addAll(job1, job2);

        List<TreeItem<TreeData>> selected = List.of(job1, job2);
        Assert.assertTrue(TreeNavigator.isMultiDeleteOnlySelection(selected),
                "multiple scheduler jobs enter the batch-delete path");
        Assert.assertTrue(TreeNavigator.canDeleteItem(job1), "writable job 1 delete enabled");
        Assert.assertTrue(TreeNavigator.canDeleteItem(job2), "writable job 2 delete enabled");
        Assert.assertEquals("job", TreeNavigator.getDeleteObjectType(job1.getValue()),
                "scheduler jobs use the Oracle job drop statement");
        Assert.assertEquals("backsql.confirm.delete_job.title",
                TreeObjectCrudHandler.getDeleteConfirmTitleKey("job"),
                "batch delete confirmation uses the scheduler-job title");

        conn.setReadonly(true);
        Assert.assertFalse(TreeNavigator.canDeleteItem(job1), "read-only connection still blocks job delete");
    }

    @Test
    public void queuesSupportSingleAndBatchDeleteWhenWritable() {
        Connect conn = new Connect();
        conn.setDbtype("ORACLE");
        conn.setReadonly(false);

        TreeItem<TreeData> root = new TreeItem<>(conn);
        TreeItem<TreeData> schema = new TreeItem<>(new Database("TESTUSER"));
        TreeItem<TreeData> folder = new TreeItem<>();
        TreeItem<TreeData> queue1 = new TreeItem<>(new Queue("TEST_QUEUE1"));
        TreeItem<TreeData> queue2 = new TreeItem<>(new Queue("TEST_QUEUE2"));
        root.getChildren().add(schema);
        schema.getChildren().add(folder);
        folder.getChildren().addAll(queue1, queue2);

        Assert.assertTrue(TreeNavigator.canDeleteItem(queue1), "writable queue delete enabled");
        Assert.assertTrue(TreeNavigator.isMultiDeleteOnlySelection(List.of(queue1, queue2)),
                "multiple queues enter the batch-delete path");
        Assert.assertEquals("queue", TreeNavigator.getDeleteObjectType(queue1.getValue()),
                "queues use the Oracle queue drop statement");
        Assert.assertEquals("backsql.confirm.delete_queue.title",
                TreeObjectCrudHandler.getDeleteConfirmTitleKey("queue"),
                "queue delete confirmation uses the queue title");
        Assert.assertEquals("backsql.confirm.delete_queue.content",
                TreeObjectCrudHandler.getDeleteConfirmContentKey("queue"),
                "single delete warns that the queue table is removed");
        Assert.assertEquals("backsql.confirm.delete_queue.batch_content",
                TreeObjectCrudHandler.getDeleteBatchConfirmContentKey("queue"),
                "batch delete warns that related queue tables are removed");

        conn.setReadonly(true);
        Assert.assertFalse(TreeNavigator.canDeleteItem(queue1), "read-only connection still blocks queue delete");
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
