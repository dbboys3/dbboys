package com.dbboys.service;

import com.dbboys.model.BackgroundSqlTask;

import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * SQL 脚本导入时连续 INSERT 的 JDBC addBatch 执行与提交协调器：
 * 连续 INSERT 用复用的 Statement 执行 addBatch，每攒满一批（默认 500 条）执行 executeBatch 并 commit；
 * 遇到非 INSERT 语句先 flush 当前批并恢复原 autoCommit；脚本正常结束由调用方调 finish flush 尾批；
 * 出错或取消时由调用方调 rollbackOnError 回滚当前未提交批。
 */
final class SqlImportBatchCommitter {
    static final int DEFAULT_INSERT_COMMIT_ROWS = 500;

    @FunctionalInterface
    interface SqlCall {
        int run() throws Exception;
    }

    private final Connection conn;
    private final BackgroundSqlTask task;
    private final int batchSize;
    private final boolean originalAutoCommit;
    private final List<String> batchSqls = new ArrayList<>();
    private Statement batchStatement;
    private boolean manualCommitActive;
    private boolean finished;

    SqlImportBatchCommitter(Connection conn, BackgroundSqlTask task) throws SQLException {
        this(conn, DEFAULT_INSERT_COMMIT_ROWS, task);
    }

    SqlImportBatchCommitter(Connection conn, int batchSize, BackgroundSqlTask task) throws SQLException {
        if (conn == null) {
            throw new IllegalArgumentException("Connection must not be null");
        }
        this.conn = conn;
        this.batchSize = Math.max(1, batchSize);
        this.task = task;
        this.originalAutoCommit = conn.getAutoCommit();
    }

    int execute(String sql,
                boolean multiLineSql,
                IntConsumer progressConsumer,
                SqlCall nonInsertCall) throws Exception {
        if (multiLineSql || !isInsertStatement(sql)) {
            int flushed = flushBatch(progressConsumer);
            endManualRun();
            int affected = nonInsertCall.run();
            if (progressConsumer != null) {
                progressConsumer.accept(1);
            }
            return flushed + affected;
        }

        String batchItem = normalizeInsertSql(sql);
        if (task != null) {
            task.setFailedSql(batchItem);
        }
        ensureManualCommit();
        if (batchStatement == null) {
            batchStatement = conn.createStatement();
        }
        batchStatement.addBatch(batchItem);
        batchSqls.add(batchItem);
        if (batchSqls.size() >= batchSize) {
            return flushBatch(progressConsumer);
        }
        return 0;
    }

    int finish(IntConsumer progressConsumer) throws SQLException {
        if (finished) {
            return 0;
        }
        int tailAffected = flushBatch(progressConsumer);
        endManualRun();
        closeBatchStatementQuietly();
        finished = true;
        return tailAffected;
    }

    void rollbackOnError(Throwable cause) {
        if (finished) {
            return;
        }
        try {
            if (manualCommitActive) {
                try {
                    conn.rollback();
                } catch (Exception e) {
                    if (cause != null) {
                        cause.addSuppressed(e);
                    }
                }
            }
            batchSqls.clear();
            clearStatementBatchQuietly();
            closeBatchStatementQuietly();
            try {
                restoreAutoCommit();
            } catch (Exception e) {
                if (cause != null) {
                    cause.addSuppressed(e);
                }
            }
            manualCommitActive = false;
        } finally {
            finished = true;
        }
    }

    private int flushBatch(IntConsumer progressConsumer) throws SQLException {
        int count = batchSqls.size();
        if (count == 0) {
            return 0;
        }
        try {
            if (task != null) {
                task.setStmt(batchStatement);
                task.setFailedSql(batchSqls.get(count - 1));
            }
            int[] updateCounts = batchStatement.executeBatch();
            long affected = sumAffected(updateCounts, count);
            if (task != null) {
                task.setFailedSql(batchSqls.get(count - 1));
            }
            conn.commit();
            if (progressConsumer != null) {
                progressConsumer.accept(count);
            }
            return (int) Math.min(affected, Integer.MAX_VALUE);
        } catch (Exception e) {
            if (task != null) {
                int failedIndex = count - 1;
                if (e instanceof BatchUpdateException bue && bue.getUpdateCounts() != null) {
                    failedIndex = Math.min(bue.getUpdateCounts().length, count - 1);
                }
                if (failedIndex < 0) {
                    failedIndex = 0;
                }
                task.setFailedSql(batchSqls.get(failedIndex));
            }
            throw e;
        } finally {
            clearStatementBatchQuietly();
            batchSqls.clear();
            if (task != null) {
                task.setStmt(null);
            }
        }
    }

    private void ensureManualCommit() throws SQLException {
        if (!manualCommitActive) {
            if (conn.getAutoCommit()) {
                conn.setAutoCommit(false);
            }
            manualCommitActive = true;
        }
    }

    private void endManualRun() throws SQLException {
        if (!manualCommitActive) {
            return;
        }
        restoreAutoCommit();
        manualCommitActive = false;
    }

    private void restoreAutoCommit() throws SQLException {
        if (conn.getAutoCommit() != originalAutoCommit) {
            conn.setAutoCommit(originalAutoCommit);
        }
    }

    private void clearStatementBatchQuietly() {
        if (batchStatement != null) {
            try {
                batchStatement.clearBatch();
            } catch (Exception ignored) {
                // best-effort cleanup
            }
        }
    }

    private void closeBatchStatementQuietly() {
        if (batchStatement != null) {
            try {
                batchStatement.close();
            } catch (Exception ignored) {
                // best-effort cleanup
            } finally {
                batchStatement = null;
            }
        }
    }

    private static long sumAffected(int[] updateCounts, int statementCount) {
        if (updateCounts == null) {
            return statementCount;
        }
        long affected = 0;
        for (int value : updateCounts) {
            if (value > 0) {
                affected += value;
            } else if (value == Statement.SUCCESS_NO_INFO) {
                affected += 1;
            }
        }
        return affected;
    }

    private static String normalizeInsertSql(String sql) {
        String text = sql == null ? "" : sql.strip();
        return text.endsWith(";") ? text.substring(0, text.length() - 1).trim() : text;
    }

    static boolean isInsertStatement(String sql) {
        if (sql == null || sql.isEmpty()) {
            return false;
        }
        int i = skipLeadingTrivia(sql);
        int end = i + "insert".length();
        if (end > sql.length() || !sql.regionMatches(true, i, "insert", 0, 6)) {
            return false;
        }
        return end == sql.length()
                || (!Character.isJavaIdentifierPart(sql.charAt(end)) && sql.charAt(end) != '$');
    }

    private static int skipLeadingTrivia(String sql) {
        int i = 0;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
                int close = sql.indexOf("*/", i + 2);
                i = close < 0 ? sql.length() : close + 2;
                continue;
            }
            if (c == '#') {
                while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            break;
        }
        return i;
    }
}
