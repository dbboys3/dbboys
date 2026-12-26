package com.dbboys.service.migration;

import com.dbboys.core.PlatformResolvers;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.service.GeneratedColumnPolicy;
import com.dbboys.service.migration.type.TypeMapper;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** 手动“加入比对”的两表行数/数据摘要比对：复用迁移数据校验的 COUNT 与多重集摘要方法。 */
public final class TableCompareService {

    public record TableRef(Connect connect, String tableName, String label) {}

    public record PairResult(long rowsA, long rowsB, boolean rowsEqual,
                             boolean dataCompared,
                             long countA, long sumA, long xorA,
                             long countB, long sumB, long xorB,
                             boolean dataEqual, long elapsedMillis) {
        public boolean overallMatched() {
            return rowsEqual && (!dataCompared || dataEqual);
        }
    }

    private TableCompareService() {
    }

    public static PairResult compare(TableRef a, TableRef b) throws Exception {
        long started = System.nanoTime();
        try (Connection ca = MigrationConnections.createSource(a.connect());
             Connection cb = MigrationConnections.createSource(b.connect())) {
            long rowsA = queryCount(ca, tableSql(a.connect(), a.tableName()));
            long rowsB = queryCount(cb, tableSql(b.connect(), b.tableName()));
            boolean rowsEqual = rowsA == rowsB;
            if (!rowsEqual) {
                return new PairResult(rowsA, rowsB, false,
                        false, 0, 0, 0, 0, 0, 0, false, elapsedMs(started));
            }
            ColumnMeta ma = loadColumns(ca, a.connect(), a.tableName());
            ColumnMeta mb = loadColumns(cb, b.connect(), b.tableName());
            if (ma.columnNames.length != mb.columnNames.length) {
                throw new java.sql.SQLException("表列数不一致：表1=" + ma.columnNames.length
                        + "，表2=" + mb.columnNames.length);
            }
            TypeMapper.GenericType[] sharedTypes = unifyTypes(ma.types, mb.types);
            TablePostVerifier.Digest da = digestTable(ca, tableSql(a.connect(), a.tableName()), ma.columnNames, sharedTypes);
            TablePostVerifier.Digest db = digestTable(cb, tableSql(b.connect(), b.tableName()), mb.columnNames, sharedTypes);
            return new PairResult(rowsA, rowsB, true,
                    true, da.count(), da.sum(), da.xor(), db.count(), db.sum(), db.xor(),
                    da.sameAs(db), elapsedMs(started));
        }
    }

    private record ColumnMeta(String[] columnNames, TypeMapper.GenericType[] types) {}

    private static ColumnMeta loadColumns(Connection conn, Connect connect, String tableName) throws Exception {
        ArrayList<ColumnsInfo> columns = PlatformResolvers.get().requirePlatform(connect)
                .metadata().getColumns(conn, tableName);
        if (columns == null || columns.isEmpty()) {
            throw new java.sql.SQLException("table has no columns or cannot read metadata: " + tableName);
        }
        List<ColumnsInfo> readable = new ArrayList<>();
        for (ColumnsInfo c : columns) {
            if (c != null && !GeneratedColumnPolicy.isGeneratedColumn(c)) readable.add(c);
        }
        String mappingType = MigrationConnectInfo.sourceMappingType(connect);
        String[] names = new String[readable.size()];
        TypeMapper.GenericType[] types = new TypeMapper.GenericType[readable.size()];
        for (int i = 0; i < readable.size(); i++) {
            ColumnsInfo c = readable.get(i);
            names[i] = c.getColName();
            types[i] = TypeMapper.normalize(mappingType, c);
        }
        return new ColumnMeta(names, types);
    }

    private static long queryCount(Connection conn, String tableSql) throws Exception {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + tableSql)) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    private static TablePostVerifier.Digest digestTable(Connection conn, String tableSql,
                                                         String[] columnNames,
                                                         TypeMapper.GenericType[] types) throws Exception {
        String sql = "SELECT * FROM " + tableSql;
        try (Statement stmt = conn.createStatement()) {
            try { stmt.setFetchSize(1000); } catch (Exception ignored) {}
            try (ResultSet rs = stmt.executeQuery(sql)) {
                int[] indexes = TablePostVerifier.resolveColumnIndexes(rs.getMetaData(), columnNames);
                return TablePostVerifier.digestResultSet(rs, indexes, types);
            }
        }
    }

    /** 统一两表对应列的摘要分支，保证两侧使用同一规范化规则取值。 */
    static TypeMapper.GenericType unifyType(TypeMapper.GenericType a, TypeMapper.GenericType b) {
        TypeMapper.GenericType x = a == null ? TypeMapper.GenericType.OTHER : a;
        TypeMapper.GenericType y = b == null ? TypeMapper.GenericType.OTHER : b;
        if (isNumeric(x) && isNumeric(y)) return TypeMapper.GenericType.DECIMAL;
        if (isTemporal(x) && isTemporal(y)) return TypeMapper.GenericType.TIMESTAMP;
        if (isBinary(x) || isBinary(y)) return TypeMapper.GenericType.BINARY;
        if ((x == TypeMapper.GenericType.BOOLEAN && isNumeric(y))
                || (y == TypeMapper.GenericType.BOOLEAN && isNumeric(x))) {
            return TypeMapper.GenericType.BOOLEAN;
        }
        if (x == TypeMapper.GenericType.CHAR || y == TypeMapper.GenericType.CHAR) {
            return TypeMapper.GenericType.CHAR;
        }
        return TypeMapper.GenericType.VARCHAR;
    }

    static TypeMapper.GenericType[] unifyTypes(TypeMapper.GenericType[] a, TypeMapper.GenericType[] b) {
        int n = Math.min(a.length, b.length);
        TypeMapper.GenericType[] out = new TypeMapper.GenericType[n];
        for (int i = 0; i < n; i++) out[i] = unifyType(a[i], b[i]);
        return out;
    }

    private static boolean isNumeric(TypeMapper.GenericType t) {
        return switch (t) {
            case TINYINT, SMALLINT, INTEGER, BIGINT, DECIMAL, FLOAT, DOUBLE -> true;
            default -> false;
        };
    }

    private static boolean isTemporal(TypeMapper.GenericType t) {
        return t == TypeMapper.GenericType.DATE || t == TypeMapper.GenericType.DATETIME
                || t == TypeMapper.GenericType.TIMESTAMP;
    }

    private static boolean isBinary(TypeMapper.GenericType t) {
        return t == TypeMapper.GenericType.BLOB || t == TypeMapper.GenericType.BINARY;
    }

    private static String tableSql(Connect connect, String tableName) {
        String sql = SqlIdentifierUtil.quotePath(tableName, connect.getDbtype(), connect.getSqlmode());
        return sql == null || sql.isBlank() ? tableName : sql;
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
