package com.dbboys.service;

import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.Connect;
import com.dbboys.test.Assert;
import com.dbboys.test.LogCapture;
import com.dbboys.test.Test;
import org.apache.logging.log4j.core.LogEvent;

import java.sql.SQLException;
import java.util.List;

public class BackgroundSqlErrorLoggingTest {

    @Test
    public void resolveFailedSqlPrefersRecordedSqlOverDisplayTitle() {
        BackgroundSqlTask task = new BackgroundSqlTask();
        task.setSql("导入SQL脚本 tables.sql");
        Assert.assertEquals("导入SQL脚本 tables.sql", BackgroundSqlService.resolveFailedSql(task),
                "fallback uses task.sql when failedSql not set");
        task.setFailedSql("insert into t values (1)");
        Assert.assertEquals("insert into t values (1)", BackgroundSqlService.resolveFailedSql(task),
                "explicit failedSql wins");
        task.setFailedSql("   ");
        Assert.assertEquals("导入SQL脚本 tables.sql", BackgroundSqlService.resolveFailedSql(task),
                "blank failedSql falls back to task.sql");
        Assert.assertEquals("", BackgroundSqlService.resolveFailedSql(null), "null task resolves to empty");
    }

    @Test
    public void sqlExceptionErrorIsLoggedWithFullSqlAndStackTrace() {
        Connect connect = new Connect();
        connect.setName("test-conn");
        BackgroundSqlTask task = new BackgroundSqlTask();
        task.setConnect(connect);
        task.setDatabaseName("testdb");
        task.setSql("导入SQL脚本 tables.sql");
        String longSql = "insert into t values ('" + "x".repeat(500) + "')";
        task.setFailedSql(longSql);

        SQLException failure = new SQLException("duplicate entry", "23000", 1062);
        try (LogCapture capture = LogCapture.start("com.dbboys.service.BackgroundSqlService")) {
            BackgroundSqlService.handleBackgroundSqlError(task, failure);
            List<LogEvent> errors = capture.errorEvents();
            Assert.assertEquals(1, errors.size(), "one error log event written");
            String formatted = errors.get(0).getMessage().getFormattedMessage();
            Assert.assertContains(formatted, longSql, "full untruncated failing SQL logged");
            Assert.assertContains(formatted, "test-conn", "connection name logged");
            Assert.assertContains(formatted, "testdb", "database name logged");
            Assert.assertTrue(errors.get(0).getThrown() == failure, "original SQLException stack attached");
        }
    }

    @Test
    public void nonSqlExceptionAndMinus213AreAlsoLogged() {
        BackgroundSqlTask task = new BackgroundSqlTask();
        task.setSql("select 1");
        task.setFailedSql("update t set a = 1");

        try (LogCapture capture = LogCapture.start("com.dbboys.service.BackgroundSqlService")) {
            BackgroundSqlService.handleBackgroundSqlError(task, new IllegalStateException("boom"));
            SQLException minus213 = new SQLException("special code", null, -213);
            task.setFailedSql("call special_proc()");
            BackgroundSqlService.handleBackgroundSqlError(task, minus213);

            List<LogEvent> errors = capture.errorEvents();
            Assert.assertEquals(2, errors.size(), "non-SQLException and -213 failures both logged");
            Assert.assertContains(errors.get(0).getMessage().getFormattedMessage(), "update t set a = 1",
                    "non-SQLException logs failing SQL");
            Assert.assertContains(errors.get(1).getMessage().getFormattedMessage(), "call special_proc()",
                    "-213 SQL failure logs failing SQL");
        }
    }

    @Test
    public void cancelledTaskDoesNotLogErrorAndNullTaskIsSafe() {
        BackgroundSqlTask cancelled = new BackgroundSqlTask();
        cancelled.setFailedSql("insert into cancelled values (1)");
        cancelled.cancel();

        try (LogCapture capture = LogCapture.start("com.dbboys.service.BackgroundSqlService")) {
            BackgroundSqlService.handleBackgroundSqlError(cancelled, new SQLException("cancelled"));
            BackgroundSqlService.handleBackgroundSqlError(null, new SQLException("no task"));
            List<LogEvent> errors = capture.errorEvents();
            Assert.assertEquals(1, errors.size(), "only non-cancelled null-task error logged");
            Assert.assertTrue(!errors.get(0).getMessage().getFormattedMessage().contains("cancelled values"),
                    "cancelled task SQL not error-logged");
        }
    }

    @Test
    public void uiOnlyAlertMethodDoesNotDuplicateErrorLogs() {
        BackgroundSqlTask task = new BackgroundSqlTask();
        task.setFailedSql("select already_logged");
        try (LogCapture capture = LogCapture.start("com.dbboys.service.BackgroundSqlService")) {
            BackgroundSqlService.showBackgroundSqlErrorAlert(task, new SQLException("already logged", "42000", 1064));
            Assert.assertEquals(0, capture.errorEvents().size(),
                    "UI-only alert entry point emits no duplicate error logs");
        }
    }
}
