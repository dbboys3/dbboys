package com.dbboys.service;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * SQL 脚本导入时连续 INSERT 的批量提交协调器：
 * 连续 INSERT 切到手动提交，每累计约 {@link #DEFAULT_INSERT_COMMIT_ROWS} 行提交一次；
 * 遇到非 INSERT 语句或脚本正常结束时提交剩余行并恢复原 autoCommit；
 * 出错或取消时由调用方调用 {@link #rollbackOnError(Throwable)} 回滚当前未提交批。
 */
final class SqlImportBatchCommitter {
    static final int DEFAULT_INSERT_COMMIT_ROWS = 500;

    @FunctionalInterface
    interface SqlCall {
        int run() throws Exception;
    }

    private final Connection conn;
    private final int commitRows;
    private final boolean originalAutoCommit;
    private boolean insertRunActive;
    private long pendingRows;
    private boolean finished;

    SqlImportBatchCommitter(Connection conn) throws SQLException {
        this(conn, DEFAULT_INSERT_COMMIT_ROWS);
    }

    SqlImportBatchCommitter(Connection conn, int commitRows) throws SQLException {
        if (conn == null) {
            throw new IllegalArgumentException("Connection must not be null");
        }
        this.conn = conn;
        this.commitRows = Math.max(1, commitRows);
        this.originalAutoCommit = conn.getAutoCommit();
    }

    int execute(String sql, SqlCall call) throws Exception {
        if (!isInsertStatement(sql)) {
            flushInsertRun();
            return call.run();
        }
        if (!insertRunActive) {
            if (conn.getAutoCommit()) {
                conn.setAutoCommit(false);
            }
            insertRunActive = true;
            pendingRows = 0;
        }
        int affected = call.run();
        pendingRows += Math.max(1, affected);
        if (pendingRows >= commitRows) {
            conn.commit();
            pendingRows = 0;
        }
        return affected;
    }

    void finish() throws SQLException {
        if (finished) {
            return;
        }
        flushInsertRun();
        finished = true;
    }

    void rollbackOnError(Throwable cause) {
        if (finished) {
            return;
        }
        try {
            if (insertRunActive) {
                try {
                    conn.rollback();
                } catch (Exception e) {
                    if (cause != null) {
                        cause.addSuppressed(e);
                    }
                }
            }
            insertRunActive = false;
            pendingRows = 0;
            try {
                restoreAutoCommit();
            } catch (Exception e) {
                if (cause != null) {
                    cause.addSuppressed(e);
                }
            }
        } finally {
            finished = true;
        }
    }

    private void flushInsertRun() throws SQLException {
        if (!insertRunActive) {
            return;
        }
        if (pendingRows > 0) {
            conn.commit();
            pendingRows = 0;
        }
        restoreAutoCommit();
        insertRunActive = false;
    }

    private void restoreAutoCommit() throws SQLException {
        if (conn.getAutoCommit() != originalAutoCommit) {
            conn.setAutoCommit(originalAutoCommit);
        }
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
