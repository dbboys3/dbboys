package com.dbboys.service.export;

import com.dbboys.infra.util.SqlIdentifierUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.Writer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.Base64;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** SQL INSERT 字面量与流式行写出；不依赖 JavaFX，供界面导出与后台测试共用。 */
public final class SqlInsertWriter {
    private static final Logger log = LogManager.getLogger(SqlInsertWriter.class);
    private static final String EXPORT_BINARY_PREFIX = "base64:";

    private SqlInsertWriter() {
    }

    /** Oracle {@code NUMBER} / {@code BINARY_FLOAT} 等与 JDBC {@link Number} 字面量导出。 */
    public static boolean isNumericTypeName(String columnType) {
        if (columnType == null || columnType.isEmpty()) {
            return false;
        }
        return columnType.startsWith("NUMBER")
                || columnType.startsWith("BINARY_FLOAT")
                || columnType.startsWith("BINARY_DOUBLE")
                || columnType.startsWith("SMALLINT")
                || columnType.startsWith("INTEGER")
                || columnType.equals("INT")
                || columnType.startsWith("INT(")
                || columnType.startsWith("BIGINT")
                || columnType.startsWith("DECIMAL")
                || columnType.startsWith("NUMERIC")
                || columnType.startsWith("MONEY")
                || columnType.startsWith("SMALLFLOAT")
                || columnType.startsWith("FLOAT")
                || columnType.startsWith("DOUBLE")
                || columnType.startsWith("REAL")
                || columnType.startsWith("SERIAL")
                || columnType.startsWith("SERIAL8")
                || columnType.startsWith("BIGSERIAL");
    }

    public static long writeFromQuery(Connection conn,
                                      String sql,
                                      Writer writer,
                                      long totalRowsHint,
                                      BiConsumer<Long, Long> progressUpdater,
                                      BooleanSupplier cancelChecker,
                                      String insertTableName,
                                      String insertColumnsSql,
                                      DataMaskConfig maskConfig) throws Exception {
        return writeFromQuery(conn, sql, writer, totalRowsHint, progressUpdater, cancelChecker,
                insertTableName, insertColumnsSql, maskConfig, null);
    }

    /**
     * 在 {@code conn} 上执行 {@code sql} 并将结果逐行写成 insert 语句追加到 {@code writer}
     * （不关闭 writer），供“表 DDL + 数据合并导出到单个 SQL 文件”在写完 DDL 后流式写出数据。
     *
     * @param lobNullColumnNames null 表示不启用 LOB 替换；非 null 时大对象列在 values 对应位置写 NULL
     * @return 实际写入的数据行数
     */
    public static long writeFromQuery(Connection conn,
                                      String sql,
                                      Writer writer,
                                      long totalRowsHint,
                                      BiConsumer<Long, Long> progressUpdater,
                                      BooleanSupplier cancelChecker,
                                      String insertTableName,
                                      String insertColumnsSql,
                                      DataMaskConfig maskConfig,
                                      Set<String> lobNullColumnNames) throws Exception {
        checkCancelled(cancelChecker);
        // totalRowsHint<=0 时按总数未知导出（进度只显示已导出行数）；
        // 不用 select count(*) 兜底：大表全表扫描会让上一表写完后长时间卡住。
        long queryTotalRows = totalRowsHint > 0 ? totalRowsHint : -1;
        try (PreparedStatement ps = conn.prepareStatement(sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            try {
                ps.setFetchSize(500);
            } catch (Exception e) {
                log.trace("setFetchSize not supported", e);
            }
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                logColumnMetadata(meta, "sqlInsertWrite sql=" + sql);
                String targetTable = insertTableName;
                if (targetTable == null || targetTable.isBlank()) {
                    String metaTable = meta.getTableName(1);
                    targetTable = (metaTable == null || metaTable.isBlank())
                            ? "dbboys_resultset_table"
                            : metaTable.trim();
                }
                String dbType = BinaryValueSupport.detectDbType(conn);
                return writeRows(rs, meta, writer, queryTotalRows, progressUpdater, cancelChecker,
                        targetTable, insertColumnsSql, maskConfig, lobNullColumnNames, false, dbType);
            }
        }
    }

    public static long writeRows(ResultSet rs,
                                 ResultSetMetaData meta,
                                 Writer writer,
                                 long totalRows,
                                 BiConsumer<Long, Long> progressUpdater,
                                 BooleanSupplier cancelChecker,
                                 String insertTableName,
                                 String insertColumnsSql,
                                 DataMaskConfig maskConfig) throws Exception {
        return writeRows(rs, meta, writer, totalRows, progressUpdater, cancelChecker,
                insertTableName, insertColumnsSql, maskConfig, null);
    }

    /** 将已打开的 {@link ResultSet} 剩余行写成 insert 语句写入 {@code writer}（不关闭 writer/resultSet）。 */
    public static long writeRows(ResultSet rs,
                                 ResultSetMetaData meta,
                                 Writer writer,
                                 long totalRows,
                                 BiConsumer<Long, Long> progressUpdater,
                                 BooleanSupplier cancelChecker,
                                 String insertTableName,
                                 String insertColumnsSql,
                                 DataMaskConfig maskConfig,
                                 Set<String> lobNullColumnNames) throws Exception {
        return writeRows(rs, meta, writer, totalRows, progressUpdater, cancelChecker,
                insertTableName, insertColumnsSql, maskConfig, lobNullColumnNames, false);
    }

    /**
     * @param rsPositionedOnFirstRow true 表示调用前已 {@code rs.next()} 定位到首行，需先写当前行再继续遍历；
     *                               false 表示从 next() 开始遍历全部行。
     */
    public static long writeRows(ResultSet rs,
                                 ResultSetMetaData meta,
                                 Writer writer,
                                 long totalRows,
                                 BiConsumer<Long, Long> progressUpdater,
                                 BooleanSupplier cancelChecker,
                                 String insertTableName,
                                 String insertColumnsSql,
                                 DataMaskConfig maskConfig,
                                 Set<String> lobNullColumnNames,
                                 boolean rsPositionedOnFirstRow) throws Exception {
        return writeRows(rs, meta, writer, totalRows, progressUpdater, cancelChecker,
                insertTableName, insertColumnsSql, maskConfig, lobNullColumnNames,
                rsPositionedOnFirstRow, null);
    }

    public static long writeRows(ResultSet rs,
                                 ResultSetMetaData meta,
                                 Writer writer,
                                 long totalRows,
                                 BiConsumer<Long, Long> progressUpdater,
                                 BooleanSupplier cancelChecker,
                                 String insertTableName,
                                 String insertColumnsSql,
                                 DataMaskConfig maskConfig,
                                 Set<String> lobNullColumnNames,
                                 boolean rsPositionedOnFirstRow,
                                 String dbType) throws Exception {
        int columnCount = meta.getColumnCount();
        String prefix = SqlIdentifierUtil.sqlInsertPrefix(insertTableName, insertColumnsSql);
        boolean[] nullColumns = nullValueColumnFlags(meta, lobNullColumnNames);
        DataMasker.PreparedMask[] masks = DataMasker.compileColumnMasks(maskConfig, meta);
        checkCancelled(cancelChecker);
        int[] longCols = com.dbboys.infra.db.LongStreamSupport.streamLongColumns(meta, columnCount);
        long row = 0;
        if (rsPositionedOnFirstRow) {
            writeCurrentRow(rs, meta, writer, prefix, columnCount, nullColumns, masks, dbType, longCols);
            row++;
            if (progressUpdater != null) {
                progressUpdater.accept(row, totalRows);
            }
        }
        while (rs.next()) {
            checkCancelled(cancelChecker);
            writeCurrentRow(rs, meta, writer, prefix, columnCount, nullColumns, masks, dbType, longCols);
            row++;
            if (progressUpdater != null) {
                progressUpdater.accept(row, totalRows);
            }
        }
        return row;
    }

    private static void writeCurrentRow(ResultSet rs,
                                        ResultSetMetaData meta,
                                        Writer writer,
                                        String prefix,
                                        int columnCount,
                                        boolean[] nullColumns,
                                        DataMasker.PreparedMask[] masks,
                                        String dbType,
                                        int[] longCols) throws Exception {
        // 流式 LONG/LONG RAW 列先算字面量并缓存，其余列再按原顺序计算，最后按列序写出
        String[] literals = new String[columnCount + 1];
        boolean[] done = new boolean[columnCount + 1];
        if (longCols != null) {
            for (int lc : longCols) {
                literals[lc] = nullColumns[lc] ? "NULL" : literalAt(rs, meta, lc, masks[lc], dbType);
                done[lc] = true;
            }
        }
        for (int i = 1; i <= columnCount; i++) {
            if (!done[i]) {
                literals[i] = nullColumns[i] ? "NULL" : literalAt(rs, meta, i, masks[i], dbType);
            }
        }
        writer.write(prefix);
        writer.write("(");
        for (int i = 1; i <= columnCount; i++) {
            if (i > 1) {
                writer.write(", ");
            }
            writer.write(literals[i]);
        }
        writer.write(");\n");
    }

    /**
     * 计算各列在 insert values 中是否固定写 NULL：lobNullColumnNames 为 null 时不启用（全 false）；
     * 非 null 时，JDBC 元数据识别为大对象或列名/标签在该集合中的列均写 NULL（不读取大对象内容）。
     */
    public static boolean[] nullValueColumnFlags(ResultSetMetaData meta,
                                                 Set<String> lobNullColumnNames) throws SQLException {
        int count = meta.getColumnCount();
        boolean[] flags = new boolean[count + 1];
        if (lobNullColumnNames == null) {
            return flags;
        }
        Set<String> upperNames = new HashSet<>();
        for (String name : lobNullColumnNames) {
            if (name != null && !name.isBlank()) {
                upperNames.add(name.trim().toUpperCase(Locale.ROOT));
            }
        }
        for (int i = 1; i <= count; i++) {
            boolean matchedByName = false;
            if (!upperNames.isEmpty()) {
                String label = meta.getColumnLabel(i);
                String name = meta.getColumnName(i);
                matchedByName = (label != null && upperNames.contains(label.trim().toUpperCase(Locale.ROOT)))
                        || (name != null && upperNames.contains(name.trim().toUpperCase(Locale.ROOT)));
            }
            flags[i] = matchedByName || DataMasker.isLargeObjectColumn(meta, i);
        }
        return flags;
    }

    private static String literalAt(ResultSet rs, ResultSetMetaData meta,
                                    int columnIndex,
                                    DataMasker.PreparedMask mask,
                                    String dbType) throws Exception {
        if (mask != null) {
            return DataMasker.readPreparedSqlLiteral(rs, columnIndex, mask);
        }
        String columnType = normalizeColumnType(meta.getColumnTypeName(columnIndex));
        if (BinaryValueSupport.isScalarBinaryType(columnType)) {
            byte[] bytes = BinaryValueSupport.readBinaryBytes(
                    rs, columnIndex, columnType, dbType);
            if (bytes == null) {
                return "NULL";
            }
            return BinaryValueSupport.sqlHexLiteral(bytes, dbType);
        }
        if (isNumericTypeName(columnType)) {
            Object numVal = rs.getObject(columnIndex);
            return numVal == null || rs.wasNull() ? "NULL" : numVal.toString();
        }
        if (columnType.startsWith("BOOLEAN")) {
            Object bv = rs.getObject(columnIndex);
            if (bv instanceof Boolean b) {
                return b ? "1" : "0";
            }
            return bv == null || rs.wasNull() ? "NULL" : bv.toString();
        }
        String temporalLiteral = timestampLiteral(rs, columnIndex, columnType, dbType);
        if (temporalLiteral != null) {
            return temporalLiteral;
        }
        // 其余类型每列只读一次，避免对 LONG 等流列先 getObject 再 getString 二次消费流
        String value = readTextOrBinaryValue(rs, meta, columnIndex);
        if (value == null) {
            return "NULL";
        }
        return "'" + value.replace("'", "''") + "'";
    }

    /** Oracle DATE/TIMESTAMP literals need explicit conversion; implicit casts depend on the importer's NLS settings. */
    public static String timestampLiteral(ResultSet rs,
                                          int columnIndex,
                                          String columnType,
                                          String dbType) throws SQLException {
        String type = normalizeColumnType(columnType);
        String product = dbType == null ? "" : dbType.trim().toUpperCase(Locale.ROOT);
        if (!"ORACLE".equals(product)) {
            return null;
        }
        boolean withZone = type.startsWith("TIMESTAMP")
                && (type.contains("WITH TIME ZONE") || type.contains("WITH LOCAL TIME ZONE"));
        boolean plainTimestamp = type.startsWith("TIMESTAMP") && !withZone;
        boolean date = type.equals("DATE");
        if (!withZone && !plainTimestamp && !date) {
            return null;
        }
        String value = rs.getString(columnIndex);
        if (value == null && rs.wasNull()) {
            return "NULL";
        }
        String escaped = value.replace("'", "''");
        if (withZone) {
            return "TO_TIMESTAMP_TZ('" + escaped + "', 'YYYY-MM-DD HH24:MI:SS.FF TZR')";
        }
        if (date) {
            return "TO_DATE('" + escaped + "', 'YYYY-MM-DD HH24:MI:SS')";
        }
        String format = escaped.contains(".")
                ? "YYYY-MM-DD HH24:MI:SS.FF"
                : "YYYY-MM-DD HH24:MI:SS";
        return "TO_TIMESTAMP('" + escaped + "', '" + format + "')";
    }

    private static String readTextOrBinaryValue(ResultSet rs, ResultSetMetaData meta,
                                                int columnIndex) throws SQLException {
        String columnType = normalizeColumnType(meta.getColumnTypeName(columnIndex));
        if (columnType.startsWith("BYTE") || columnType.startsWith("BLOB")) {
            byte[] bytes = rs.getBytes(columnIndex);
            return bytes == null ? null : EXPORT_BINARY_PREFIX + Base64.getEncoder().encodeToString(bytes);
        }
        return rs.getString(columnIndex);
    }

    private static String normalizeColumnType(String columnType) {
        return columnType == null ? "" : columnType.trim().toUpperCase(Locale.ROOT);
    }

    private static void checkCancelled(BooleanSupplier cancelChecker) {
        if ((cancelChecker != null && cancelChecker.getAsBoolean())
                || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("export cancelled");
        }
    }

    private static void logColumnMetadata(ResultSetMetaData meta, String contextHint) {
        if (meta == null) {
            return;
        }
        try {
            int n = meta.getColumnCount();
            StringBuilder sb = new StringBuilder(Math.max(64, n * 64));
            for (int i = 1; i <= n; i++) {
                if (i > 1) {
                    sb.append(" | ");
                }
                sb.append('[').append(i).append(']');
                sb.append("label=").append(meta.getColumnLabel(i));
                sb.append(",name=").append(meta.getColumnName(i));
                sb.append(",typeName=").append(meta.getColumnTypeName(i));
                sb.append(",jdbcType=").append(meta.getColumnType(i));
            }
            String ctx = contextHint == null ? "" : contextHint;
            if (ctx.length() > 500) {
                ctx = ctx.substring(0, 500) + "...";
            }
            log.info("Export column metadata (before write), context=\"{}\": {}", ctx, sb);
        } catch (SQLException e) {
            log.warn("Failed to read ResultSetMetaData for export logging", e);
        }
    }
}
