package com.dbboys.service;

import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

/**
 * Cancelling from either background-task UI must detach the task immediately;
 * a blocked JDBC driver must not keep a cancelled entry visible forever.
 */
public class BackgroundSqlServiceTest {

    @Test
    public void cancelTaskRemovesOnlySelectedTaskImmediately() {
        BackgroundSqlTask selected = new BackgroundSqlTask();
        BackgroundSqlTask other = new BackgroundSqlTask();
        BackgroundSqlService.backSqlTaskList.clear();
        BackgroundSqlService.backSqlTaskList.add(selected);
        BackgroundSqlService.backSqlTaskList.add(other);
        try {
            BackgroundSqlService.cancelTask(selected);

            Assert.assertTrue(selected.isCancelled(), "selected task is marked cancelled");
            Assert.assertFalse(BackgroundSqlService.backSqlTaskList.contains(selected),
                    "selected task is removed immediately");
            Assert.assertTrue(BackgroundSqlService.backSqlTaskList.contains(other),
                    "unselected task remains running");
        } finally {
            BackgroundSqlService.backSqlTaskList.clear();
        }
    }

    @Test
    public void cancelAllTasksMarksAndRemovesEveryTask() {
        BackgroundSqlTask first = new BackgroundSqlTask();
        BackgroundSqlTask second = new BackgroundSqlTask();
        BackgroundSqlService.backSqlTaskList.clear();
        BackgroundSqlService.backSqlTaskList.add(first);
        BackgroundSqlService.backSqlTaskList.add(second);
        try {
            BackgroundSqlService.cancelAllTasks();

            Assert.assertTrue(first.isCancelled(), "first task is marked cancelled");
            Assert.assertTrue(second.isCancelled(), "second task is marked cancelled");
            Assert.assertTrue(BackgroundSqlService.backSqlTaskList.isEmpty(),
                    "all cancelled tasks are removed immediately");
        } finally {
            BackgroundSqlService.backSqlTaskList.clear();
        }
    }
}
