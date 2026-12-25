package com.dbboys.ui.controller;
import com.dbboys.ui.util.ReadOnlyGuard;

import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.SqlErrorPosition;
import com.dbboys.core.SqlErrorPositionCapability;
import com.dbboys.core.SqlModeCapability;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.core.TransactionSqlSupport;
import com.dbboys.core.SqlexeRepository;
import com.dbboys.dialect.common.InformixFamilySqlParser;
import com.dbboys.app.AppContext;
import com.dbboys.ui.component.CustomResultsetTab;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.util.*;
import com.dbboys.ui.dialog.PopupWindowUtil;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.model.Sql;
import com.dbboys.model.UpdateResult;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.scene.control.Tab;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.sql.*;
import java.text.SimpleDateFormat;
import java.util.concurrent.CountDownLatch;

public class SqlExecutionHelper {
    private static final Logger log = LogManager.getLogger(SqlExecutionHelper.class);

    final SqlTabController ctrl;
    private final DatabasePlatformResolver platformResolver;

    public SqlExecutionHelper(SqlTabController ctrl) {
        this.ctrl = ctrl;
        this.platformResolver = resolvePlatformResolver();
    }

    public String resolveSqlText(boolean allowRefresh) {
        if (allowRefresh && ctrl.isSqlRefresh && ctrl.currentResultSetTabController != null
                && ctrl.currentResultSetTabController.lastSqlTextField.getTooltip() != null) {
            return ctrl.currentResultSetTabController.lastSqlTextField.getTooltip().getText();
        }
        if (!ctrl.sqlEditCodeArea.ensureExecuteTargetSelected()) {
            return "";
        }
        return ctrl.sqlEditCodeArea.getSelectedText();
    }

    public void cancelCurrentExecution() {
        if (ctrl.resultSetBatchSaveCancellers != null && !ctrl.resultSetBatchSaveCancellers.isEmpty()) {
            for (Runnable cancelAction : new java.util.ArrayList<>(ctrl.resultSetBatchSaveCancellers)) {
                try {
                    cancelAction.run();
                } catch (Exception ex) {
                    log.warn("Cancel result set batch save failed: {}", ex.getMessage());
                }
            }
            return;
        }
        if (ctrl.sqlTask != null) {
            //必须设置为false，否则oracle会中断连接
            ctrl.sqlTask.cancel(false);
        }
        try {
            if (ctrl.sqlStatement != null) {
                ctrl.sqlStatement.cancel();
                ctrl.sqlStatement = null;
            }
        } catch (SQLException e) {
            log.error(e.getMessage(), e);
        }
        if (ctrl.currentResultSetTabController != null) {
            ctrl.currentResultSetTabController.cancel();
        }
        if (ctrl.activeResultSetController != null && ctrl.activeResultSetController != ctrl.currentResultSetTabController) {
            ctrl.activeResultSetController.cancel();
        }
        if (ctrl.resultsetTabPane != null) {
            for (Tab tab : ctrl.resultsetTabPane.getTabs()) {
                if (tab instanceof CustomResultsetTab) {
                    ((CustomResultsetTab) tab).resultSetTabController.cancel();
                }
            }
        }
    }

    public int getWhitespaceLength(String str) {
        if (str == null || str.isEmpty()) {
            return 0;
        }
        int length = 0;
        for (int i = 0; i < str.length(); i++) {
            if (Character.isWhitespace(str.charAt(i))) {
                length++;
            } else {
                break;
            }
        }
        return length;
    }

    // --- createExecuteSqlTask and sub-methods ---

    public Task<Void> createExecuteSqlTask() {
        if (ctrl.sqlEditCodeArea.getSelectedText().isEmpty()) {
            ctrl.sqlSelectionRange[0] = 0;
            ctrl.sqlSelectionRange[1] = 0;
        } else {
            ctrl.sqlSelectionRange[0] = ctrl.sqlEditCodeArea.getSelection().getStart();
            ctrl.sqlSelectionRange[1] = ctrl.sqlEditCodeArea.getSelection().getEnd();
        }

        ctrl.sqlUsedTime = 0;
        ctrl.sqlEditCodeArea.clearErrorLines();
        SqlParser parser = SqlParserSelector.resolve(
                platformResolver, ctrl.sqlConnect, ctrl.sqlSqlModeChoiceBox.getValue());
        ctrl.isSingleSql = parser.isSingleStatement(ctrl.sqlText);
        ctrl.clearUpdateResults();
        ctrl.sqlTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");
                ctrl.sqlExecutionSuccess = false;
                ctrl.sqlExecutionResult = "";
                updateMessage(I18n.t("sql.exec.running"));

                final Sql[] currentSql = {new Sql()};
                final SqlParser[] activeParser = {parser};
                final String[] activeSqlMode = {null};
                ctrl.sqlStatementCount = 0;
                SqlParserUtil.forEachSegment(ctrl.sqlText, segment -> {
                    String sqlChunk = segment.getText();
                    if (activeParser[0].hasMoreThanOneStatement(sqlChunk)) {
                        ctrl.isSingleSql = false;
                    }

                    Boolean sqlContainsCommit = false;
                    do {
                        if (isCancelled()) {
                            return false;
                        }
                        currentSql[0] = activeParser[0].modifySql(currentSql[0], sqlChunk);
                        if (currentSql[0].getSqlEnd() && SqlParserUtil.isExecutableStatement(currentSql[0].getSqlstr())) {
                            ctrl.sqlParamList.clear();
                            // Skip executing the naked custom delimiter (e.g. "$$" left from
                            // "DELIMITER $$\nselect * from t;$$\nDELIMITER ;")
                            if (isJustDelimiter(currentSql[0].getSqlstr())) {
                                currentSql[0].setSqlStr("");
                                currentSql[0].setSqlEnd(false);
                                currentSql[0].setSqlType("");
                                sqlChunk = "";
                                sqlContainsCommit = activeParser[0].hasMoreStatements(currentSql[0].getSqlRemainder());
                                continue;
                            }
                            ctrl.sqlExe = stripTrailingSemicolon(
                                    currentSql[0].getSqlstr(), currentSql[0].isMultiLineSql());
                            ctrl.sqlStatementCount++;
                            int[] statementRange = highlightCurrentSegment(segment, currentSql[0]);

                            ctrl.updateResult = new UpdateResult();
                            ctrl.updateResult.setEditorStartOffset(statementRange[0]);
                            ctrl.updateResult.setEditorEndOffset(statementRange[1]);
                            ctrl.lastSqlException = null;

                            if (!ReadOnlyGuard.canExecuteSql(ctrl.sqlConnect, currentSql[0].getSqlstr())) {
                                blockReadOnlyStatement(sdf);
                            } else if (ctrl.isSingleSql && currentSql[0].getSqlType().equals("SELECT")) {
                                executeSingleSelect(sdf, this);
                                if (isCancelled()) return false;
                            } else {
                                executeNonSelect(sdf, currentSql[0], this);
                                if (isCancelled()) return false;
                            }

                            if (ctrl.sqlExecutionSuccess) {
                                handlePostExecutionSuccess(currentSql[0]);
                                String switchedSqlMode = InformixFamilySqlParser.detectGbaseSqlmodeChange(ctrl.sqlExe);
                                if (switchedSqlMode != null
                                        && !switchedSqlMode.equalsIgnoreCase(activeSqlMode[0])) {
                                    activeSqlMode[0] = switchedSqlMode;
                                    activeParser[0] = SqlParserSelector.resolve(
                                            platformResolver, ctrl.sqlConnect, switchedSqlMode);
                                    log.info("SQL editor parser switched by sqlmode. connect={}, sqlmode={}",
                                            ctrl.sqlConnect == null ? "" : ctrl.sqlConnect.getName(), switchedSqlMode);
                                }
                            } else {
                                if (!isCancelled()) {
                                    markStatementErrorLines(statementRange);
                                }
                            }

                            currentSql[0].setSqlStr("");
                            currentSql[0].setSqlEnd(false);
                            currentSql[0].setSqlType("");
                        }
                        sqlChunk = "";
                        sqlContainsCommit = activeParser[0].hasMoreStatements(currentSql[0].getSqlRemainder());
                    } while (sqlContainsCommit);
                    return true;
                });
                return null;
            }
        };

        autoSelectedResultTabThisRun = false;
        ctrl.sqlTask.setOnSucceeded(event1 -> {
            ctrl.isSqlRefresh = false;
            ctrl.finishExecution(ctrl.sqlSelectionRange[0], ctrl.sqlSelectionRange[1]);
            if (ctrl.isSingleSql && ctrl.primaryResultShown
                    && ctrl.primaryResultTab != null
                    && ctrl.resultsetTabPane.getTabs().contains(ctrl.primaryResultTab)) {
                ctrl.currentResultSetTabController.getPrimaryKeys(ctrl.sqlExe);
            }
        });
        ctrl.sqlTask.setOnCancelled(event1 -> {
            ctrl.isSqlRefresh = false;
            ctrl.finishExecution(ctrl.sqlSelectionRange[0], ctrl.sqlSelectionRange[1]);
        });
        ctrl.sqlTask.setOnFailed(event1 -> {
            ctrl.isSqlRefresh = false;
            Throwable error = ctrl.sqlTask.getException();
            log.error("SQL execution task failed", error);
            ctrl.hideExecuteProcess();
            String message = error == null ? "" : String.valueOf(error.getMessage() == null ? error : error.getMessage());
            AlertUtil.CustomAlert(I18n.t("common.error"), message);
        });

        return ctrl.sqlTask;
    }

    private void blockReadOnlyStatement(SimpleDateFormat sdf) {
        ctrl.hidePrimaryResultSet();
        ctrl.hideExplainTab();
        ctrl.sqlStartTime = System.currentTimeMillis();
        ctrl.sqlEndTime = ctrl.sqlStartTime;
        ctrl.sqlUsedTime = 0;
        ctrl.sqlExecutionSuccess = false;
        ctrl.sqlExecutionResult = ReadOnlyGuard.message();
        ctrl.updateResult.setResult(ctrl.sqlExecutionResult);
        ctrl.updateResult.setConnectId(ctrl.sqlConnect.getId());
        ctrl.updateResult.setDatabase(resolveEffectiveDatabase());
        ctrl.updateResult.setUpdateSql(ctrl.sqlExe == null ? "" : ctrl.sqlExe.trim());
        ctrl.updateResult.setStartTime(sdf.format(ctrl.sqlStartTime));
        ctrl.updateResult.setEndTime(sdf.format(ctrl.sqlEndTime));
        ctrl.updateResult.setElapsedTime(ctrl.i18nHelper.formatElapsedSeconds(0));
        ctrl.updateResult.setAffectedRows(0);
        ctrl.updateResult.setMark(ctrl.i18nHelper.buildExecutionMark());
        ctrl.addUpdateResult(ctrl.updateResult, ctrl.isSingleSql);
        Platform.runLater(() -> AlertUtil.CustomAlert(I18n.t("common.error"), ctrl.sqlExecutionResult));
    }

    private void markStatementErrorLines(int[] range) {
        if (range == null) {
            return;
        }
        int errorOffset = resolveErrorOffset(range);
        Platform.runLater(() -> ctrl.sqlEditCodeArea.markErrorLine(errorOffset));
    }

    /**
     * Locates the editor offset of the failing line inside the statement range.
     * Dialects report where the error points via {@link SqlErrorPositionCapability};
     * this method only maps that back to editor coordinates and falls back to
     * the statement's first line.
     */
    private int resolveErrorOffset(int[] range) {
        String executedText = ctrl.sqlText == null ? "" : ctrl.sqlText;
        String sentSql = ctrl.sqlExe == null ? "" : ctrl.sqlExe;
        // The sent statement (ctrl.sqlExe) may be trimmed relative to the raw
        // parsed text, so locate its exact start inside the executed text.
        int base = range[0];
        if (!sentSql.isEmpty()) {
            int relBase = Math.max(0, range[0] - ctrl.sqlSelectionRange[0]);
            int idx = executedText.indexOf(sentSql, relBase);
            if (idx >= 0) {
                base = ctrl.sqlSelectionRange[0] + idx;
            }
        }
        int maxTarget = Math.max(range[1] - 1, base);

        SqlErrorPosition position = locateDialectErrorPosition(ctrl.lastSqlException, sentSql);
        if (position == null || position.offset() < 0) {
            return base;
        }
        int anchor = base;
        if (position.referenceSql() != null) {
            // Some dialects (Oracle) report positions relative to the original
            // SQL held by the driver rather than the sent statement.
            anchor = locateSqlSourceStart(
                    executedText,
                    position.referenceSql(),
                    base,
                    ctrl.sqlSelectionRange[0]
            );
        }
        return clamp(anchor + position.offset(), base, maxTarget);
    }

    private SqlErrorPosition locateDialectErrorPosition(SQLException error, String sentSql) {
        if (!(sqlexeRepository() instanceof SqlErrorPositionCapability capability)) {
            return null;
        }
        try {
            java.sql.Connection conn = ctrl.sqlConnect == null ? null : ctrl.sqlConnect.getConn();
            SqlErrorPosition position = capability.locateErrorPosition(conn, error, sentSql, ctrl.sqlExecutionResult);
            if (position != null) {
                log.info("SQL error position: code={}, offset={}, sql={}",
                        error == null ? 0 : error.getErrorCode(), position.offset(), abbreviate(sentSql));
            }
            return position;
        } catch (RuntimeException e) {
            log.warn("Failed to resolve SQL error position: {}", e.getMessage());
            return null;
        }
    }

    private static int locateSqlSourceStart(String executedText,
                                            String originalSql,
                                            int fallbackBase,
                                            int searchStart) {
        if (executedText == null || originalSql == null || originalSql.isEmpty()) {
            return fallbackBase;
        }
        int start = Math.max(0, Math.min(searchStart, executedText.length()));
        int index = executedText.indexOf(originalSql, start);
        if (index >= 0) {
            return index;
        }
        String trimmed = originalSql.strip();
        if (!trimmed.isEmpty()) {
            index = executedText.indexOf(trimmed, start);
            if (index >= 0) {
                return index;
            }
        }
        return fallbackBase;
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= 60 ? oneLine : oneLine.substring(0, 60) + "...";
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(value, max));
    }

    private int[] highlightCurrentSegment(SqlParserUtil.Segment segment, Sql sql) {
        int[] range = computeSegmentEditorRange(segment, sql);
        if (!ctrl.isSqlRefresh) {
            ctrl.selectRangeAndFollow(range[0], range[1]);
        }
        return range;
    }

    private int[] computeSegmentEditorRange(SqlParserUtil.Segment segment, Sql sql) {
        // A DELIMITER block is executed as one whole statement. Its segment text
        // starts after the consumed "DELIMITER xx" line, so the normal offset math
        // would shift the selection right. Highlight the whole enclosing block.
        SqlParserUtil.StatementRange blockRange = findDelimiterBlockRange(ctrl.sqlText, segment);
        if (blockRange != null) {
            // blockRange is relative to the executed selection (ctrl.sqlText);
            // convert it to absolute editor coordinates before highlighting.
            return new int[]{
                    ctrl.sqlSelectionRange[0] + blockRange.getStart(),
                    ctrl.sqlSelectionRange[0] + blockRange.getEnd()};
        }
        int finalI = segment.getEndIndex();
        // IMPORTANT: selection/highlight must be aligned with the editor text, not the executable SQL.
        // ctrl.sqlExe is stripped of trailing ';' (and may be trimmed), so using its length here
        // would shift the highlight range by 1 (or more). Use raw parsed statement text instead.
        String rawStatement = sql == null ? null : sql.getSqlstr();
        int rawStatementLength = rawStatement == null ? 0 : rawStatement.length();
        int rawLeadingWhitespace = getWhitespaceLength(rawStatement);
        if (sql.getSqlRemainder() != null && !sql.getSqlRemainder().isEmpty()) {
            int remaindersize = sql.getSqlRemainder().length();
            return new int[]{
                    ctrl.sqlSelectionRange[0] + finalI + 1 - remaindersize - rawStatementLength + rawLeadingWhitespace,
                    ctrl.sqlSelectionRange[0] + finalI + 1 - remaindersize};
        }
        return new int[]{
                ctrl.sqlSelectionRange[0] + finalI + 1 - rawStatementLength + rawLeadingWhitespace,
                ctrl.sqlSelectionRange[0] + finalI + 1};
    }

    /**
     * Returns the full editor range of the DELIMITER block owning {@code segment}
     * (directive line start to closing delimiter end), or {@code null} when the
     * segment is not inside a DELIMITER block.
     */
    private static SqlParserUtil.StatementRange findDelimiterBlockRange(
            String sqlText, SqlParserUtil.Segment segment) {
        if (sqlText == null || segment == null || segment.getStartIndex() <= 0) {
            return null;
        }
        int lineStart = segment.getStartIndex();
        while (lineStart > 0 && (sqlText.charAt(lineStart - 1) == '\n'
                || sqlText.charAt(lineStart - 1) == '\r')) {
            lineStart--;
        }
        while (lineStart > 0 && sqlText.charAt(lineStart - 1) != '\n'
                && sqlText.charAt(lineStart - 1) != '\r') {
            lineStart--;
        }
        String line = sqlText.substring(lineStart, segment.getStartIndex()).trim();
        if (!line.regionMatches(true, 0, "delimiter", 0, "delimiter".length())) {
            return null;
        }
        int idx = "delimiter".length();
        while (idx < line.length() && Character.isWhitespace(line.charAt(idx))) {
            idx++;
        }
        int tokenEnd = idx;
        while (tokenEnd < line.length() && !Character.isWhitespace(line.charAt(tokenEnd))) {
            tokenEnd++;
        }
        if (tokenEnd <= idx) {
            return null;
        }
        String token = line.substring(idx, tokenEnd);
        int closeEnd = segment.getEndIndex() + token.length();
        if (closeEnd > sqlText.length()) {
            return null;
        }
        return new SqlParserUtil.StatementRange(lineStart, closeEnd);
    }

    private void executeSingleSelect(SimpleDateFormat sdf, Task<?> task) {
        try {
            ctrl.sqlStartTime = System.currentTimeMillis();
            ctrl.activeResultSetController = ctrl.currentResultSetTabController;
            ctrl.sqlUsedTime = ctrl.currentResultSetTabController.executeSelect(
                    ctrl.sqlExe, task, true, ctrl.sqlTransactionText, ctrl.sqlCommitModeChoiceBox);
            ctrl.sqlExecutionSuccess = !task.isCancelled();
            ctrl.sqlExecutionResult = ctrl.sqlExecutionSuccess
                    ? I18n.t("sql.exec.success") : I18n.t("sql.exec.cancelled");
            if (ctrl.sqlExecutionSuccess) {
                ctrl.showPrimaryResultSet();
                ctrl.linkSummaryToResultTab(ctrl.updateResult, ctrl.primaryResultTab);
            } else {
                ctrl.hidePrimaryResultSet();
            }
        } catch (SQLException e) {
            log.error(e.getMessage(), e);
            ctrl.lastSqlException = e;
            ctrl.hidePrimaryResultSet();
            ctrl.sqlExecutionSuccess = false;
            ctrl.sqlExecutionResult = "[" + e.getErrorCode() + "]" + e.getMessage();
            if (e.getErrorCode() == -254) {
                try {
                    if (ctrl.currentResultSetTabController.sqlStatement != null)
                        ctrl.currentResultSetTabController.sqlStatement.close();
                    if (ctrl.currentResultSetTabController.sqlCstmt != null)
                        ctrl.currentResultSetTabController.sqlCstmt.close();
                } catch (SQLException ex) {
                    log.error(ex.getMessage(), ex);
                }
            }
            Platform.runLater(() -> {
                if (SqlErrorUtil.isDisconnectError(ctrl.sqlConnect, e)) {
                    ctrl.connectionDisconnected();
                } else {
                    AlertUtil.CustomAlert(I18n.t("common.error"), "[" + e.getErrorCode() + "]" + e.getMessage());
                }
            });
        } catch (Exception e) {
            log.error(e.getMessage(), e);
            ctrl.hidePrimaryResultSet();
            ctrl.sqlExecutionSuccess = false;
            ctrl.sqlExecutionResult = String.valueOf(e.getMessage() == null ? e : e.getMessage());
            Platform.runLater(() -> AlertUtil.CustomAlert(I18n.t("common.error"), ctrl.sqlExecutionResult));
        } finally {
            ctrl.activeResultSetController = null;
            ctrl.sqlParamList = ctrl.currentResultSetTabController.sqlParamList;
        }
        ctrl.sqlEndTime = System.currentTimeMillis();
        if (task.isCancelled()) {
            ctrl.sqlExecutionSuccess = false;
            ctrl.sqlExecutionResult = I18n.t("sql.exec.cancelled");
        }
        ctrl.sqlTotalTime += ctrl.sqlUsedTime;
        UpdateResult resultRecord = ctrl.updateResult;
        resultRecord.setResult(ctrl.sqlExecutionResult);
        resultRecord.setSuccess(ctrl.sqlExecutionSuccess);
        resultRecord.setConnectId(ctrl.sqlConnect.getId());
        resultRecord.setDatabase(resolveEffectiveDatabase());
        resultRecord.setUpdateSql(ctrl.sqlExe.trim());
        resultRecord.setStartTime(sdf.format(ctrl.sqlStartTime));
        resultRecord.setEndTime(sdf.format(ctrl.sqlEndTime));
        resultRecord.setElapsedTime(ctrl.i18nHelper.formatElapsedSeconds(ctrl.sqlUsedTime));
        resultRecord.setAffectedRows(0);
        resultRecord.setMark(ctrl.i18nHelper.buildExecutionMark());
        ctrl.addUpdateResult(resultRecord, true);
    }

    private boolean autoSelectedResultTabThisRun = false;

    private void executeNonSelect(SimpleDateFormat sdf, Sql sql, Task<?> task) throws InterruptedException, java.io.IOException {
        ctrl.hidePrimaryResultSet();
        ctrl.sqlStartTime = System.currentTimeMillis();
        ctrl.sqlUsedTime = 0;
        ctrl.sqlAffect = 0;
        ctrl.sqlExecutionSuccess = true;
        ctrl.sqlExecutionResult = I18n.t("sql.exec.success");
        ctrl.updateResult.setDatabase(resolveEffectiveDatabase());
        Tab producedResultTab = null;

        if (sql.getSqlType().equals("SELECT") || sql.getSqlType().equals("CALL")) {
            producedResultTab = executeSelectOrCallInBatch(sdf, sql, task);
        } else {
            executeUpdateStatement(task, isMultiLineSql(sql));
            ctrl.sqlEndTime = System.currentTimeMillis();
        }

        if (!sql.getSqlType().equals("SELECT") && !sql.getSqlType().equals("CALL")) {
            ctrl.sqlUsedTime = ctrl.sqlEndTime - ctrl.sqlStartTime;
        }
        if (task.isCancelled()) {
            ctrl.sqlExecutionSuccess = false;
            ctrl.sqlExecutionResult = I18n.t("sql.exec.cancelled");
        }
        ctrl.sqlTotalTime += ctrl.sqlUsedTime;
        UpdateResult resultRecord = ctrl.updateResult;
        resultRecord.setResult(ctrl.sqlExecutionResult);
        resultRecord.setSuccess(ctrl.sqlExecutionSuccess);
        resultRecord.setConnectId(ctrl.sqlConnect.getId());
        resultRecord.setStartTime(sdf.format(ctrl.sqlStartTime));
        resultRecord.setEndTime(sdf.format(ctrl.sqlEndTime));
        resultRecord.setElapsedTime(ctrl.i18nHelper.formatElapsedSeconds(ctrl.sqlUsedTime));
        resultRecord.setAffectedRows(ctrl.sqlAffect);
        resultRecord.setUpdateSql(ctrl.sqlExe.trim());
        resultRecord.setMark(ctrl.i18nHelper.buildExecutionMark());

        final Tab linkedTab = producedResultTab;
        CountDownLatch uiLatch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ctrl.updateResults.add(resultRecord);
                if (linkedTab != null) {
                    ctrl.linkSummaryToResultTab(resultRecord, linkedTab);
                }
                ctrl.refreshResultFilterButtons();
            } finally {
                uiLatch.countDown();
            }
        });
        try {
            uiLatch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    private Tab executeSelectOrCallInBatch(SimpleDateFormat sdf, Sql sql, Task<?> task)
            throws InterruptedException, java.io.IOException {
        final CustomResultsetTab customTab;
        try {
            customTab = callOnFxThread(() -> new CustomResultsetTab(
                    ctrl.sqlConnect, ctrl.sqlExecuteProcessStackPane));
        } catch (Exception e) {
            ctrl.sqlExecutionSuccess = false;
            ctrl.sqlExecutionResult = String.valueOf(e.getMessage());
            return null;
        }
        ResultSetTabController rsController = customTab.resultSetTabController;
        ctrl.activeResultSetController = rsController;
        rsController.setChangeResultSink(ctrl::appendUpdateResults);
        rsController.setSqlTabTaskOwner(ctrl);
        ctrl.sqlStartTime = System.currentTimeMillis();
        try {
            if (sql.getSqlType().equals("SELECT")) {
                ctrl.sqlUsedTime = rsController.executeSelect(ctrl.sqlExe, task, false, null, null);
            } else {
                ctrl.sqlUsedTime = rsController.executeCall(ctrl.sqlExe, task, false);
            }
        } catch (SQLException e) {
            log.error(e.getMessage(), e);
            ctrl.lastSqlException = e;
            ctrl.sqlExecutionSuccess = false;
            ctrl.sqlExecutionResult = "[" + e.getErrorCode() + "]" + e.getMessage();
        } catch (Exception e) {
            log.error(e.getMessage(), e);
            ctrl.sqlExecutionSuccess = false;
            ctrl.sqlExecutionResult = String.valueOf(e.getMessage() == null ? e : e.getMessage());
        } finally {
            ctrl.activeResultSetController = null;
            ctrl.sqlParamList = rsController.sqlParamList;
        }

        ctrl.sqlEndTime = System.currentTimeMillis();
        if (task.isCancelled()) {
            ctrl.sqlExecutionSuccess = false;
            ctrl.sqlExecutionResult = I18n.t("sql.exec.cancelled");
        }
        boolean keepTab = ctrl.sqlExecutionSuccess
                && (sql.getSqlType().equals("SELECT") || rsController.callHasResultSet);
        if (!keepTab) {
            callOnFxThread(() -> {
                rsController.dispose();
                return null;
            });
            return null;
        }

        return callOnFxThread(() -> {
            String baseTitle = I18n.t("sql.tab.resultset_prefix");
            int nextNumber = 1;
            String tabTitle;
            while (true) {
                tabTitle = baseTitle + nextNumber;
                final String candidate = tabTitle;
                boolean exists = ctrl.resultsetTabPane.getTabs().stream()
                        .anyMatch(tab -> candidate.equals(tab.getText()));
                if (!exists) break;
                nextNumber++;
            }
            ctrl.sqlExecutionResult += (I18n.t("sql.mark.sep") + tabTitle);
            customTab.setText(tabTitle);
            ctrl.resultsetTabPane.getTabs().add(customTab);
            if (!autoSelectedResultTabThisRun) {
                ctrl.resultsetTabPane.getSelectionModel().select(customTab);
                autoSelectedResultTabThisRun = true;
            }
            return (Tab) customTab;
        });
    }

    private <T> T callOnFxThread(java.util.concurrent.Callable<T> action) throws IOException, InterruptedException {
        if (Platform.isFxApplicationThread()) {
            try {
                return action.call();
            } catch (IOException | RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(e);
            }
        }
        final Object[] result = new Object[1];
        final Exception[] error = new Exception[1];
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                result[0] = action.call();
            } catch (Exception e) {
                error[0] = e;
            } finally {
                latch.countDown();
            }
        });
        latch.await();
        if (error[0] instanceof IOException ioe) {
            throw ioe;
        }
        if (error[0] != null) {
            throw new IOException(error[0]);
        }
        @SuppressWarnings("unchecked")
        T cast = (T) result[0];
        return cast;
    }

    private void executeUpdateStatement(Task<?> task, boolean ignoreParameters) {
        try {
            int discoveredParamCount = 0;
            PreparedStatement preparedStatement = null;
            if (ignoreParameters) {
                ctrl.parameterMetaData = null;
                ctrl.sqlStatement = ctrl.sqlConnect.getConn().createStatement();
            } else {
                preparedStatement = ctrl.sqlConnect.getConn().prepareStatement(ctrl.sqlExe);
                ctrl.sqlStatement = preparedStatement;
                try {
                    ctrl.parameterMetaData = preparedStatement.getParameterMetaData();
                    discoveredParamCount = ctrl.parameterMetaData.getParameterCount();
                } catch (SQLException e) {
                    // SQL Server 对不支持元数据发现的语句（CREATE VIEW 等 DDL）在
                    // getParameterMetaData 阶段抛 11527；此类语句无参数，直接执行即可
                    log.debug("getParameterMetaData unsupported, execute without params: {}", e.getMessage());
                    ctrl.parameterMetaData = null;
                    discoveredParamCount = 0;
                }
            }
            final int paramCount = discoveredParamCount;
            if (paramCount > 0) {
                CountDownLatch latch = new CountDownLatch(1);
                Platform.runLater(() -> {
                    ctrl.sqlParamList = PopupWindowUtil.openParamWindow(paramCount);
                    latch.countDown();
                });
                try {
                    latch.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                ctrl.sqlStartTime = System.currentTimeMillis();
                if (ctrl.sqlParamList.size() > 0) {
                    for (int z = 1; z <= ctrl.sqlParamList.size(); z++) {
                        preparedStatement.setObject(z, ctrl.sqlParamList.get(z - 1));
                    }
                }
            }
            if (ignoreParameters) {
                ctrl.sqlStatement.execute(ctrl.sqlExe);
                ctrl.sqlAffect = ctrl.sqlStatement.getUpdateCount();
            } else {
                ctrl.sqlAffect = preparedStatement.executeUpdate();
            }
            ctrl.sqlExecutionSuccess = true;
            ctrl.sqlExecutionResult = I18n.t("sql.exec.success");
        } catch (SQLException e) {
            log.error(e.getMessage(), e);
            ctrl.lastSqlException = e;
            boolean requiresRecovery = requiresSessionRecovery(e);
            if (ctrl.isSingleSql) {
                Platform.runLater(() -> {
                    if (SqlErrorUtil.isDisconnectError(ctrl.sqlConnect, e)) {
                        ctrl.connectionDisconnected();
                    } else if (requiresRecovery) {
                        try {
                            sqlexeRepository().recoverSession(ctrl.sqlConnect.getConn(), ctrl.sqlConnect.getCatalog());
                        } catch (Exception ex) {
                            log.error(ex.getMessage(), ex);
                        }
                        AlertUtil.CustomAlert(I18n.t("common.error"), "[" + e.getErrorCode() + "]" + e.getMessage());
                    } else {
                        AlertUtil.CustomAlert(I18n.t("common.error"), "[" + e.getErrorCode() + "]" + e.getMessage());
                    }
                });
            }
            ctrl.sqlExecutionSuccess = false;
            ctrl.sqlExecutionResult = "[" + e.getErrorCode() + "]" + e.getMessage();
        }
    }

    private static boolean isMultiLineSql(Sql sql) {
        return sql != null && sql.isMultiLineSql();
    }

    private void handlePostExecutionSuccess(Sql sql) throws SQLException {
        if (!sql.getSqlType().equals("SELECT")) {
            LocalDbRepository.saveSqlHistory(ctrl.updateResult);

            if (sql.getSqlType().startsWith("DATABASE")) {
                ctrl.sqlConnect.setCatalog(sql.getSqlType().split(" ")[1]);
                Platform.runLater(() -> {
                    Database db = new Database();
                    db.setName(ctrl.sqlConnect.getCatalog());
                    ctrl.sqlDbChoiceBox.setValue(db);
                });
            }

            String detectedSqlMode = detectSqlMode(ctrl.sqlExe);
            if (detectedSqlMode != null && ctrl.sqlSqlModeChoiceBox.getItems().contains(detectedSqlMode)) {
                Platform.runLater(() -> ctrl.sqlSqlModeChoiceBox.setValue(detectedSqlMode));
            }

            trackTransactionState();
        }
    }

    private void trackTransactionState() throws SQLException {
        boolean autoCommit = ctrl.sqlConnect.getConn().getAutoCommit();
        boolean autoDdl = autoCommitsDdl();
        String executedSql = ctrl.sqlExe;
        Runnable update = () -> {
            String current = ctrl.sqlTransactionText.get();
            String next = TransactionSqlSupport.nextPendingSql(
                    autoCommit, autoDdl, current, executedSql);
            ctrl.sqlTransactionText.set(next);
        };
        if (Platform.isFxApplicationThread()) {
            update.run();
        } else {
            Platform.runLater(update);
        }
    }

    public Task<Void> createTransactionControlTask(boolean commit) {
        ctrl.sqlTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                Connection conn = ctrl.sqlConnect == null ? null : ctrl.sqlConnect.getConn();
                if (conn == null || conn.isClosed()) {
                    throw new SQLException("Connection is closed");
                }
                try (Statement stmt = conn.createStatement()) {
                    stmt.execute(commit ? "commit" : "rollback");
                }
                return null;
            }
        };
        ctrl.sqlTask.setOnSucceeded(event -> {
            ctrl.sqlTransactionText.set("");
            ctrl.hideExecuteProcess();
        });
        ctrl.sqlTask.setOnCancelled(event -> ctrl.hideExecuteProcess());
        ctrl.sqlTask.setOnFailed(event -> {
            ctrl.hideExecuteProcess();
            Throwable error = ctrl.sqlTask.getException();
            log.error("Transaction {} failed", commit ? "commit" : "rollback", error);
            SQLException sqlError = null;
            for (Throwable t = error; t != null; t = t.getCause()) {
                if (t instanceof SQLException se) {
                    sqlError = se;
                    break;
                }
            }
            if (sqlError != null && SqlErrorUtil.isDisconnectError(ctrl.sqlConnect, sqlError)) {
                ctrl.connectionDisconnected();
            } else {
                String message = sqlError != null
                        ? "[" + sqlError.getErrorCode() + "]" + sqlError.getMessage()
                        : String.valueOf(error == null ? "" : error.getMessage());
                AlertUtil.CustomAlert(I18n.t("common.error"), message);
            }
        });
        return ctrl.sqlTask;
    }

    // --- createExplainTask ---

    public Task<Void> createExplainTask() {
        ctrl.sqlExecuteProcessStackPane.setVisible(true);
        ctrl.sqlTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                String explainValidationError = validateExplainSql(ctrl.sqlText);
                if (explainValidationError != null) {
                    Platform.runLater(() -> {
                        ctrl.hideExplainTab();
                        AlertUtil.CustomAlert(I18n.t("common.error"), I18n.t(explainValidationError));
                    });
                } else {
                    try {
                        String explainText = sqlexeRepository().explain(ctrl.sqlConnect.getConn(), ctrl.sqlText);
                        Platform.runLater(() -> {
                            if (explainText != null && !"Error 0".equals(explainText)) {
                                ctrl.showExplainText(explainText);
                            } else {
                                ctrl.hideExplainTab();
                                AlertUtil.CustomAlert(I18n.t("common.error"), I18n.t("sql.explain.not_supported"));
                            }
                        });
                    } catch (UnsupportedOperationException e) {
                        log.error("Exception caught and handled by fallback (no rethrow)", e);
                        Platform.runLater(() -> {
                            ctrl.hideExplainTab();
                            AlertUtil.CustomAlert(I18n.t("common.error"), I18n.t("sql.explain.not_supported"));
                        });
                    } catch (SQLException e) {
                        Platform.runLater(ctrl::hideExplainTab);
                        if (SqlErrorUtil.isDisconnectError(ctrl.sqlConnect, e)) {
                            ctrl.connectionDisconnected();
                        } else {
                            Platform.runLater(() -> AlertUtil.CustomAlert(I18n.t("common.error"), "[" + e.getErrorCode() + "]" + e.getMessage()));
                            log.error(e.getMessage(), e);
                        }
                    }
                }
                return null;
            }
        };

        ctrl.sqlTask.setOnSucceeded(event1 -> ctrl.hideExecuteProcess());
        ctrl.sqlTask.setOnCancelled(event1 -> ctrl.hideExecuteProcess());
        ctrl.sqlTask.setOnFailed(event1 -> ctrl.hideExecuteProcess());

        return ctrl.sqlTask;
    }

    private String validateExplainSql(String sqlText) {
        SqlParser parser = SqlParserSelector.resolve(
                platformResolver, ctrl.sqlConnect, ctrl.sqlSqlModeChoiceBox.getValue());
        if (!parser.isSingleStatement(sqlText)) {
            return "sql.explain.single_only";
        }
        String normalizedSql = sqlText == null ? "" : stripTrailingExplainDelimiter(sqlText.trim());
        if (!SqlParserUtil.isExecutableStatement(normalizedSql)) {
            return "sql.explain.not_supported";
        }
        if (TransactionSqlSupport.isDdl(normalizedSql)) {
            return "sql.explain.not_supported";
        }
        return null;
    }

    // --- createSqlModeTask ---

    public Task<Void> createSqlModeTask(Connect sqlConnect, String sqlmode) {
        ctrl.sqlTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                SqlModeCapability capability = sqlModeCapability();
                if (capability == null) {
                    Platform.runLater(() -> AlertUtil.CustomAlert(I18n.t("common.error"), I18n.t("sql.explain.not_supported")));
                    throw new Exception("ERROR");
                }
                if (!capability.supportsSqlModeChange()) {
                    return null;
                }
                try {
                    capability.changeSqlMode(sqlConnect.getConn(), sqlmode);
                    Platform.runLater(() -> sqlConnect.setSqlmode(sqlmode));
                } catch (UnsupportedOperationException e) {
                    log.error("Exception caught and handled by fallback (no rethrow)", e);
                    Platform.runLater(() -> AlertUtil.CustomAlert(I18n.t("common.error"), I18n.t("sql.explain.not_supported")));
                    throw new Exception("ERROR", e);
                } catch (SQLException e) {
                    if (SqlErrorUtil.isDisconnectError(sqlConnect, e)) {
                        ctrl.connectionDisconnected();
                    } else {
                        Platform.runLater(() -> AlertUtil.CustomAlert(I18n.t("common.error"), "[" + e.getErrorCode() + "]" + e.getMessage()));
                        log.error(e.getMessage(), e);
                    }
                    throw new Exception("ERROR");
                }
                return null;
            }
        };
        return ctrl.sqlTask;
    }

    private SqlexeRepository sqlexeRepository() {
        return platformResolver.sqlexe(ctrl.sqlConnect);
    }

    private SqlModeCapability sqlModeCapability() {
        SqlexeRepository repository = sqlexeRepository();
        if (repository instanceof SqlModeCapability capability) {
            return capability;
        }
        return null;
    }

    private DatabasePlatformResolver resolvePlatformResolver() {
        return DatabasePlatformResolver.getInstance();
    }

    private String detectSqlMode(String sql) {
        try {
            SqlModeCapability capability = sqlModeCapability();
            return capability != null ? capability.detectSqlMode(sql) : null;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    private boolean requiresSessionRecovery(SQLException e) {
        try {
            return sqlexeRepository().requiresSessionRecovery(e);
        } catch (Exception ex) {
            log.error("Exception caught and handled by fallback (no rethrow)", ex);
            return false;
        }
    }

    private boolean autoCommitsDdl() {
        try {
            SqlModeCapability capability = sqlModeCapability();
            if (capability != null) {
                return capability.autoCommitsDdl(ctrl.sqlSqlModeChoiceBox.getValue());
            }
            return sqlexeRepository().autoCommitsDdl();
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return false;
        }
    }

    private String resolveEffectiveDatabase() {
        return ctrl.sqlConnect.getEffectiveCatalog();
    }

    private static String stripTrailingSemicolon(String sql, boolean isMultiLineBlock) {
        if (sql == null) return sql;
        String upper = sql.stripLeading().toUpperCase();
        if (upper.startsWith("BEGIN") || upper.startsWith("DECLARE")
                || (isMultiLineBlock && sql.stripTrailing().toUpperCase().endsWith("END;"))) {
            return sql;
        }
        if (sql.endsWith(";")) {
            return sql.substring(0, sql.length() - 1).trim();
        }
        return sql;
    }

    private static String stripTrailingExplainDelimiter(String sql) {
        if (sql == null) {
            return "";
        }
        String normalized = sql.trim();
        while (normalized.endsWith(";") || normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        return normalized;
    }

    /**
     * Returns true if the sql string is just a custom delimiter token
     * (e.g. "$$", "//") that should not be executed.
     */
    private static boolean isJustDelimiter(String sql) {
        if (sql == null || sql.isBlank()) return true;
        String t = sql.trim();
        if (";".equals(t)) return true;
        // Common custom delimiters that are NOT valid SQL
        return t.matches("\\$\\$|//|!!|@@");
    }
}
