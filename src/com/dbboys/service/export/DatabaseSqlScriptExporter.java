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
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * 库/模式导出为单个 SQL 脚本（前置 DDL → 会话定位 SQL → INSERT 数据 → 后置 DDL）。
 * 前置/后置 DDL 直接复用 {@link DatabaseService#streamDatabaseDdlParts} 流式输出，
 * INSERT 复用 {@link SqlInsertWriter} 流式写出且目标表名不带模式限定。
 */
public final class DatabaseSqlScriptExporter {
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
                                   String dataSessionSql,
                                   Connection dataConnection,
                                   MaskConfigProvider maskConfigProvider,
                                   TableProgressListener tableProgress,
                                   BiConsumer<Long, Long> ddlProgress,
                                   BooleanSupplier cancelChecker) throws Exception {
        return writeScript(out, databaseService, exportConnect, database, bootstrapSql, dataSessionSql,
                dataConnection, maskConfigProvider, tableProgress, ddlProgress, cancelChecker, null, null);
    }

    public static long writeScript(Writer out,
                                   DatabaseService databaseService,
                                   Connect exportConnect,
                                   CatalogNode database,
                                   String bootstrapSql,
                                   String dataSessionSql,
                                   Connection dataConnection,
                                   MaskConfigProvider maskConfigProvider,
                                   TableProgressListener tableProgress,
                                   BiConsumer<Long, Long> ddlProgress,
                                   BooleanSupplier cancelChecker,
                                   Function<Table, Set<String>> lobNullColumnsProvider) throws Exception {
        return writeScript(out, databaseService, exportConnect, database, bootstrapSql, dataSessionSql,
                dataConnection, maskConfigProvider, tableProgress, ddlProgress, cancelChecker,
                lobNullColumnsProvider, null);
    }

    public static long writeScript(Writer out,
                                   DatabaseService databaseService,
                                   Connect exportConnect,
                                   CatalogNode database,
                                   String bootstrapSql,
                                   String dataSessionSql,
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
            appendSection(out, dataSessionSql);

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
                try {
                    DataMaskConfig maskConfig = maskConfigProvider != null
                            ? maskConfigProvider.provide(dataConnection, selectSql, effectiveCancel)
                            : DataMaskConfig.none();
                    Set<String> lobNullColumns = lobNullColumnsProvider != null
                            ? lobNullColumnsProvider.apply(table) : NULL_LOB_COLUMNS;
                    writtenRows += SqlInsertWriter.writeFromQuery(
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

    public static String buildDataSessionSql(Connect connect, CatalogNode database, DatabasePlatform platform) {
        if (connect == null || database == null) {
            return "";
        }
        String dbtype = connect.getDbtype() == null
                ? "" : connect.getDbtype().trim().toUpperCase(Locale.ROOT);
        if (database instanceof Schema) {
            String platformSessionSql = platform != null ? platform.buildExportSchemaSessionSql(database) : null;
            if (platformSessionSql != null && !platformSessionSql.isBlank()) {
                return ensureTrailingSemicolon(platformSessionSql.strip());
            }
            String schemaName = database.getName();
            switch (dbtype) {
                case "POSTGRESQL", "KINGBASE", "OPENGAUSS", "GBASE 8C" -> {
                    String quoted = SqlIdentifierUtil.quoteIdentifier(connect, schemaName);
                    boolean publicSchema = schemaName != null && "public".equalsIgnoreCase(schemaName.trim());
                    return "SET search_path TO " + quoted + (publicSchema ? "" : ", public") + ";";
                }
                case "ORACLE", "DAMENG" -> {
                    return "ALTER SESSION SET CURRENT_SCHEMA = "
                            + SqlIdentifierUtil.quoteIdentifier(connect, schemaName) + ";";
                }
                case "DB2" -> {
                    return "SET CURRENT SCHEMA " + SqlIdentifierUtil.quoteIdentifier(connect, schemaName) + ";";
                }
                default -> {
                    return "";
                }
            }
        }
        if ("MYSQL".equals(dbtype) && database.getName() != null && !database.getName().isBlank()) {
            return "USE " + SqlIdentifierUtil.quoteIdentifier(connect, database.getName()) + ";";
        }
        return "";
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

    private static String ensureTrailingSemicolon(String sql) {
        return sql.endsWith(";") ? sql : sql + ";";
    }

    private static void checkCancelled(BooleanSupplier cancelChecker) {
        if (cancelChecker != null && cancelChecker.getAsBoolean()) {
            throw new CancellationException("SQL script export cancelled");
        }
    }
}
