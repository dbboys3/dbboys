package com.dbboys.service.export;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DdlSink;
import com.dbboys.core.PlatformCapability;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.Connect;
import com.dbboys.model.Schema;
import com.dbboys.model.Table;
import com.dbboys.service.GeneratedColumnPolicy;
import com.dbboys.service.DatabaseService;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * 库/模式导出为单个 SQL 脚本（前置 DDL → INSERT 数据 → 后置 DDL）。
 * 前置/后置 DDL 直接复用 {@link DatabaseService#streamDatabaseDdlParts} 流式输出，
 * INSERT 复用 {@link SqlInsertWriter} 流式写出且目标表名不带模式限定；
 * 不生成任何会话定位语句（CURRENT_SCHEMA / search_path / USE 等），导入时由执行连接自行定位。
 */
public final class DatabaseSqlScriptExporter {
    private static final Logger log = LogManager.getLogger(DatabaseSqlScriptExporter.class);
    private static final Set<String> NULL_LOB_COLUMNS = Set.of();

    @FunctionalInterface
    public interface MaskConfigProvider {
        DataMaskConfig provide(Connection conn, String selectSql, BooleanSupplier cancelChecker) throws Exception;
    }

    @FunctionalInterface
    public interface TableProgressListener {
        void onRowProgress(int tableIndex, int totalTables, String tableName, long doneRows, long totalRows);
    }

    private DatabaseSqlScriptExporter() {
    }

    public static long writeScript(Writer out,
                                   DatabaseService databaseService,
                                   Connect exportConnect,
                                   CatalogNode database,
                                   String bootstrapSql,
                                   Connection dataConnection,
                                   MaskConfigProvider maskConfigProvider,
                                   TableProgressListener tableProgress,
                                   BiConsumer<Long, Long> ddlProgress,
                                   BooleanSupplier cancelChecker) throws Exception {
        return writeScript(out, databaseService, exportConnect, database, bootstrapSql,
                dataConnection, maskConfigProvider, tableProgress, ddlProgress, cancelChecker, null, null);
    }

    public static long writeScript(Writer out,
                                   DatabaseService databaseService,
                                   Connect exportConnect,
                                   CatalogNode database,
                                   String bootstrapSql,
                                   Connection dataConnection,
                                   MaskConfigProvider maskConfigProvider,
                                   TableProgressListener tableProgress,
                                   BiConsumer<Long, Long> ddlProgress,
                                   BooleanSupplier cancelChecker,
                                   Function<Table, Set<String>> lobNullColumnsProvider) throws Exception {
        return writeScript(out, databaseService, exportConnect, database, bootstrapSql,
                dataConnection, maskConfigProvider, tableProgress, ddlProgress, cancelChecker,
                lobNullColumnsProvider, null);
    }

    public static long writeScript(Writer out,
                                   DatabaseService databaseService,
                                   Connect exportConnect,
                                   CatalogNode database,
                                   String bootstrapSql,
                                   Connection dataConnection,
                                   MaskConfigProvider maskConfigProvider,
                                   TableProgressListener tableProgress,
                                   BiConsumer<Long, Long> ddlProgress,
                                   BooleanSupplier cancelChecker,
                                   Function<Table, Set<String>> lobNullColumnsProvider,
                                   Function<Table, List<String>> insertColumnsProvider) throws Exception {
        if (out == null || databaseService == null || exportConnect == null
                || database == null || dataConnection == null) {
            throw new IllegalArgumentException("SQL script export arguments must not be null");
        }
        BooleanSupplier effectiveCancel = () ->
                (cancelChecker != null && cancelChecker.getAsBoolean()) || Thread.currentThread().isInterrupted();
        checkCancelled(effectiveCancel);

        List<Table> tables = new ArrayList<>();
        List<Table> fetchedTables = databaseService.getUserTablesWithNewConnection(exportConnect, database);
        if (fetchedTables != null) {
            for (Table table : fetchedTables) {
                if (table != null && table.getName() != null && !table.getName().isBlank()) {
                    tables.add(table);
                }
            }
        }

        Path postTempFile = Files.createTempFile("dbboys-sql-script-post-", ".sql");
        try {
            appendSection(out, bootstrapSql);
            try (BufferedWriter postWriter = Files.newBufferedWriter(postTempFile, StandardCharsets.UTF_8)) {
                BiConsumer<Long, Long> ddlCallback = ddlProgress == null
                        ? null
                        : (completed, total) -> {
                            checkCancelled(effectiveCancel);
                            ddlProgress.accept(completed, total);
                        };
                try {
                    databaseService.streamDatabaseDdlParts(
                            exportConnect, database, DdlSink.of(out), DdlSink.of(postWriter), ddlCallback);
                } catch (UncheckedIOException e) {
                    throw e.getCause();
                }
            }

            checkCancelled(effectiveCancel);
            out.write("\n");

            int totalTables = tables.size();
            long writtenRows = 0;
            for (int i = 0; i < totalTables; i++) {
                checkCancelled(effectiveCancel);
                Table table = tables.get(i);
                List<String> insertColumns = insertColumnsProvider == null
                        ? null : insertColumnsProvider.apply(table);
                String selectSql = selectSql(exportConnect, database, table, insertColumns);
                String insertColumnsSql = insertColumnsSql(exportConnect, insertColumns);
                String insertTable = insertTableName(exportConnect, table);
                int tableIndex = i;
                BiConsumer<Long, Long> rowProgress = tableProgress == null
                        ? null
                        : (done, total) -> tableProgress.onRowProgress(tableIndex, totalTables, table.getName(), done, total);
                long tableStartNanos = System.nanoTime();
                try {
                    DataMaskConfig maskConfig = maskConfigProvider != null
                            ? maskConfigProvider.provide(dataConnection, selectSql, effectiveCancel)
                            : DataMaskConfig.none();
                    Set<String> lobNullColumns = lobNullColumnsProvider != null
                            ? lobNullColumnsProvider.apply(table) : NULL_LOB_COLUMNS;
                    long tableRows = SqlInsertWriter.writeFromQuery(
                            dataConnection,
                            selectSql,
                            out,
                            table.getNrows(),
                            rowProgress,
                            effectiveCancel,
                            insertTable,
                            insertColumnsSql,
                            maskConfig,
                            lobNullColumns);
                    writtenRows += tableRows;
                    log.info("Export table data finished: {} rows={}, elapsedMs={}",
                            table.getName(), tableRows, (System.nanoTime() - tableStartNanos) / 1_000_000);
                } catch (UncheckedIOException e) {
                    throw e.getCause();
                } catch (Exception e) {
                    if (e instanceof CancellationException || effectiveCancel.getAsBoolean()) {
                        throw new CancellationException("SQL script data export cancelled");
                    }
                    String detail = e.getMessage() == null || e.getMessage().isBlank()
                            ? e.toString() : e.getMessage();
                    throw new Exception(I18n.t("metadata.export_sql_script.error.table", "表 %s 数据导出失败：%s")
                            .formatted(table.getName(), detail), e);
                }
            }

            out.write("\n");
            try (BufferedReader postReader = Files.newBufferedReader(postTempFile, StandardCharsets.UTF_8)) {
                postReader.transferTo(out);
            }
            out.flush();
            checkCancelled(effectiveCancel);
            return writtenRows;
        } finally {
            try {
                Files.deleteIfExists(postTempFile);
            } catch (IOException ignored) {
            }
        }
    }

    public static String buildBootstrapSql(Connect connect, CatalogNode database, DatabasePlatform platform) {
        if (database == null || platform == null || !platform.has(PlatformCapability.CAN_CREATE_DATABASE)) {
            return "";
        }
        String sql = platform.buildBootstrapSql(database);
        return sql == null ? "" : sql;
    }

    public static String selectSql(Connect connect, CatalogNode database, Table table) {
        return selectSql(connect, database, table, null);
    }

    public static String selectSql(Connect connect,
                                   CatalogNode database,
                                   Table table,
                                   List<String> explicitColumns) {
        String owner = table.getTableOwner();
        if ((owner == null || owner.isBlank()) && database instanceof Schema) {
            owner = database.getName();
        }
        String projection = explicitColumns == null
                ? "*" : GeneratedColumnPolicy.quoteColumnList(connect, explicitColumns);
        return "select " + projection + " from "
                + SqlIdentifierUtil.qualifiedTable(connect, owner, table.getName());
    }

    public static String insertColumnsSql(Connect connect, List<String> explicitColumns) {
        return explicitColumns == null
                ? null : GeneratedColumnPolicy.quoteColumnList(connect, explicitColumns);
    }

    public static String insertTableName(Connect connect, Table table) {
        return SqlIdentifierUtil.quoteIdentifier(connect, table.getName());
    }

    private static void appendSection(Writer out, String sql) throws IOException {
        if (sql == null || sql.isBlank()) {
            return;
        }
        out.write(sql.strip());
        out.write("\n\n");
    }

    private static void checkCancelled(BooleanSupplier cancelChecker) {
        if (cancelChecker != null && cancelChecker.getAsBoolean()) {
            throw new CancellationException("SQL script export cancelled");
        }
    }
}
