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

import java.io.Reader;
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
        WalkerRunner runner = new WalkerRunner(platformResolver, connect, initialParser, cancellationRequested, handler);
        SqlParserUtil.forEachSegment(scriptText, cancellationRequested, runner::acceptSegment);
        return runner.finish();
    }

    static int walk(DatabasePlatformResolver platformResolver,
                    Connect connect,
                    SqlParser initialParser,
                    Reader scriptReader,
                    int readBufferChars,
                    BooleanSupplier cancellationRequested,
                    StatementHandler handler) throws Exception {
        WalkerRunner runner = new WalkerRunner(platformResolver, connect, initialParser, cancellationRequested, handler);
        SqlParserUtil.forEachStreamSegment(scriptReader, readBufferChars, cancellationRequested, runner::acceptSegment);
        return runner.finish();
    }

    private static final class WalkerRunner {
        private final DatabasePlatformResolver platformResolver;
        private final Connect connect;
        private final BooleanSupplier cancellationRequested;
        private final StatementHandler handler;
        private int total = 0;
        private Sql currentSql = new Sql();
        private SqlParser activeParser;
        private String activeSqlMode = null;

        WalkerRunner(DatabasePlatformResolver platformResolver, Connect connect, SqlParser initialParser,
                     BooleanSupplier cancellationRequested, StatementHandler handler) {
            this.platformResolver = platformResolver;
            this.connect = connect;
            this.activeParser = initialParser;
            this.cancellationRequested = cancellationRequested;
            this.handler = handler;
        }

        boolean acceptSegment(SqlParserUtil.Segment segment) throws Exception {
            String remainingChunk = segment.getText();
            while (remainingChunk != null && !remainingChunk.isBlank()) {
                throwIfCancelled(cancellationRequested);

                currentSql = activeParser.modifySql(currentSql, remainingChunk);
                if (!currentSql.getSqlEnd()) {
                    break;
                }

                String statement = currentSql.getSqlstr();
                if (SqlParserUtil.isExecutableStatement(statement)) {
                    throwIfCancelled(cancellationRequested);
                    String executableSql = statement.trim();
                    total += handler.handle(executableSql, currentSql.isMultiLineSql());
                    String switchedSqlMode =
                            InformixFamilySqlParser.detectGbaseSqlmodeChange(executableSql);
                    if (switchedSqlMode != null
                            && !switchedSqlMode.equalsIgnoreCase(activeSqlMode)) {
                        activeSqlMode = switchedSqlMode;
                        activeParser = SqlParserSelector.resolve(
                                platformResolver, connect, switchedSqlMode);
                        log.info("Import SQL parser switched by sqlmode. connect={}, sqlmode={}",
                                connect == null ? "" : connect.getName(), switchedSqlMode);
                    }
                }

                remainingChunk = currentSql.getSqlRemainder();
                currentSql = new Sql();
            }
            return true;
        }

        int finish() throws Exception {
            String remainingStatement = currentSql.getSqlstr();
            if (SqlParserUtil.isExecutableStatement(remainingStatement)) {
                throwIfCancelled(cancellationRequested);
                total += handler.handle(
                        remainingStatement.trim(), currentSql.isMultiLineSql());
            }
            return total;
        }
    }

    private static void throwIfCancelled(BooleanSupplier cancellationRequested) {
        if ((cancellationRequested != null && cancellationRequested.getAsBoolean())
                || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("SQL import cancelled");
        }
    }
}
