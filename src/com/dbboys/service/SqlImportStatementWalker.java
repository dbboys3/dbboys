package com.dbboys.service;

import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.dialect.common.InformixFamilySqlParser;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.Connect;
import com.dbboys.model.Sql;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Shared SQL-script statement walker for both single-script import and
 * database-bundle import. Parser changes made by GBase 8s
 * {@code SET ENVIRONMENT SQLMODE} affect every statement after the switch.
 */
final class SqlImportStatementWalker {
    private static final Logger log = LogManager.getLogger(SqlImportStatementWalker.class);

    @FunctionalInterface
    interface StatementHandler {
        int handle(String statement, boolean multiLineSql) throws Exception;
    }

    private SqlImportStatementWalker() {
    }

    static int walk(DatabasePlatformResolver platformResolver,
                    Connect connect,
                    SqlParser initialParser,
                    String scriptText,
                    BooleanSupplier cancellationRequested,
                    StatementHandler handler) throws Exception {
        int[] total = {0};
        Sql[] currentSql = {new Sql()};
        SqlParser[] activeParser = {initialParser};
        String[] activeSqlMode = {null};

        SqlParserUtil.forEachSegment(scriptText, cancellationRequested, segment -> {
            String remainingChunk = segment.getText();
            while (remainingChunk != null && !remainingChunk.isBlank()) {
                throwIfCancelled(cancellationRequested);

                currentSql[0] = activeParser[0].modifySql(currentSql[0], remainingChunk);
                if (!currentSql[0].getSqlEnd()) {
                    break;
                }

                String statement = currentSql[0].getSqlstr();
                if (SqlParserUtil.isExecutableStatement(statement)) {
                    throwIfCancelled(cancellationRequested);
                    String executableSql = statement.trim();
                    total[0] += handler.handle(
                            executableSql, currentSql[0].isMultiLineSql());
                    String switchedSqlMode =
                            InformixFamilySqlParser.detectGbaseSqlmodeChange(executableSql);
                    if (switchedSqlMode != null
                            && !switchedSqlMode.equalsIgnoreCase(activeSqlMode[0])) {
                        activeSqlMode[0] = switchedSqlMode;
                        activeParser[0] = SqlParserSelector.resolve(
                                platformResolver, connect, switchedSqlMode);
                        log.info("Import SQL parser switched by sqlmode. connect={}, sqlmode={}",
                                connect == null ? "" : connect.getName(), switchedSqlMode);
                    }
                }

                remainingChunk = currentSql[0].getSqlRemainder();
                currentSql[0] = new Sql();
            }
            return true;
        });

        String remainingStatement = currentSql[0].getSqlstr();
        if (SqlParserUtil.isExecutableStatement(remainingStatement)) {
            throwIfCancelled(cancellationRequested);
            total[0] += handler.handle(
                    remainingStatement.trim(), currentSql[0].isMultiLineSql());
        }
        return total[0];
    }

    private static void throwIfCancelled(BooleanSupplier cancellationRequested) {
        if ((cancellationRequested != null && cancellationRequested.getAsBoolean())
                || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("SQL import cancelled");
        }
    }
}
