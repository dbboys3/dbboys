package com.dbboys.service.migration;

import com.dbboys.core.PlatformResolvers;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.service.GeneratedColumnPolicy;
import com.dbboys.service.migration.type.TypeMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Blob;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 迁移数据校验与手动加入比对共用的底层比对引擎：
 * COUNT / SELECT * 摘要执行、列名下标对位、值规范化、MD5 多重集摘要与列类型分支合并。
 */
final class TablePairComparator {
    private static final int FETCH_SIZE = 1000;

    record ColumnMeta(String[] columnNames, TypeMapper.GenericType[] types) {}

    /** 源/目标两侧共享的字段规范化参数：共同时间小数秒精度上限（-1 不截断）与统一的 INTERVAL 列标志。 */
    record FieldHints(int[] timestampScales, boolean[] intervalFlags) {}

    /** 单侧空结果集元数据画像：scale 与 INTERVAL 标记，供两侧共享 FieldHints 计算。 */
    record SideColumnProfile(int[] scales, boolean[] intervals) {}

    record Digest(long count, long sum, long xor) {
        boolean sameAs(Digest o) {
            return o != null && count == o.count && sum == o.sum && xor == o.xor;
        }
    }

    private TablePairComparator() {
    }

    /** 读取列元数据；excludeGenerated=true 时剔除生成列。 */
    static ColumnMeta loadColumnMeta(Connection conn, Connect connect, String tableName,
                                     String mappingType, boolean excludeGenerated) throws SQLException {
        ArrayList<ColumnsInfo> columns = PlatformResolvers.get().requirePlatform(connect)
                .metadata().getColumns(conn, tableName);
        if (columns == null || columns.isEmpty()) {
            throw new SQLException("table has no columns or cannot read metadata: " + tableName);
        }
        List<ColumnsInfo> selected = new ArrayList<>();
        for (ColumnsInfo c : columns) {
            if (c != null && (!excludeGenerated || !GeneratedColumnPolicy.isGeneratedColumn(c))) {
                selected.add(c);
            }
        }
        String[] names = new String[selected.size()];
        TypeMapper.GenericType[] types = new TypeMapper.GenericType[selected.size()];
        for (int i = 0; i < selected.size(); i++) {
            ColumnsInfo c = selected.get(i);
            names[i] = c.getColName();
            types[i] = TypeMapper.normalize(mappingType, c);
        }
        return new ColumnMeta(names, types);
    }

    /** 在调用方提供的 Statement 上执行 COUNT(*)，不关闭该 Statement（供同一线程顺序复用）。 */
    static long countOnStatement(Statement stmt, String tableSql) throws SQLException {
        String sql = "SELECT COUNT(*) FROM " + tableSql;
        try (ResultSet rs = stmt.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    /** 在调用方提供的 Statement 上执行 SELECT * 并按非生成列映射取值算摘要，不关闭该 Statement。 */
    static Digest digestOnStatement(Statement stmt, String sql,
                                    String[] columnNames, TypeMapper.GenericType[] types) throws Exception {
        return digestOnStatement(stmt, sql, columnNames, types, null);
    }

    static Digest digestOnStatement(Statement stmt, String sql,
                                    String[] columnNames, TypeMapper.GenericType[] types,
                                    FieldHints hints) throws Exception {
        try { stmt.setFetchSize(FETCH_SIZE); } catch (Exception ignored) {}
        try (ResultSet rs = stmt.executeQuery(sql)) {
            int[] indexes = resolveColumnIndexes(rs.getMetaData(), columnNames);
            return digestResultSet(rs, indexes, types, hints);
        }
    }

    /** 按列名（忽略大小写）解析实际列下标（0 基），避免不同会话 SQLMODE 下的显式列名折叠/引号陷阱。 */
    static int[] resolveColumnIndexes(ResultSetMetaData md, String[] names) throws SQLException {
        Map<String, Integer> byName = new HashMap<>();
        for (int c = 1; c <= md.getColumnCount(); c++) {
            String cn = md.getColumnName(c);
            if (cn != null) byName.putIfAbsent(cn.toUpperCase(Locale.ROOT), c - 1);
        }
        int[] result = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            Integer pos = names[i] == null ? null : byName.get(names[i].toUpperCase(Locale.ROOT));
            if (pos == null) throw new SQLException("verify column not found in result set: " + names[i]);
            result[i] = pos;
        }
        return result;
    }

    static Digest digestResultSet(ResultSet rs, TypeMapper.GenericType[] types) throws Exception {
        int[] identity = new int[types.length];
        for (int i = 0; i < identity.length; i++) identity[i] = i;
        return digestResultSet(rs, identity, types, null);
    }

    static Digest digestResultSet(ResultSet rs, int[] colIndexes, TypeMapper.GenericType[] types) throws Exception {
        return digestResultSet(rs, colIndexes, types, null);
    }

    /** hints 为两侧共享的时间精度上限与 INTERVAL 列标志（传 null 时退化为按本侧元数据推断）。 */
    static Digest digestResultSet(ResultSet rs, int[] colIndexes, TypeMapper.GenericType[] types,
                                  FieldHints hints) throws Exception {
        long count = 0, sum = 0, xor = 0;
        MessageDigest md = MessageDigest.getInstance("MD5");
        int[] readOrder = streamFirstReadOrder(rs, colIndexes, types);
        int[] tsScales = hints != null ? hints.timestampScales() : null;
        boolean[] intervalCols = hints != null && hints.intervalFlags() != null
                && hints.intervalFlags().length >= types.length
                ? hints.intervalFlags() : intervalColumns(rs, colIndexes, types);
        while (rs.next()) {
            if (readOrder == null) {
                for (int i = 0; i < types.length; i++) {
                    updateField(md, fieldBytes(rs, colIndexes[i] + 1,
                            types[i] == null ? TypeMapper.GenericType.OTHER : types[i], intervalCols[i],
                            tsScales != null && i < tsScales.length ? tsScales[i] : -1));
                }
            } else {
                // 流式 LONG/LONG RAW 先物化到内存槽位，摘要仍按原逻辑列顺序写入，保证源/目标哈希一致
                byte[][] fields = new byte[types.length][];
                for (int idx : readOrder) {
                    fields[idx] = fieldBytes(rs, colIndexes[idx] + 1,
                            types[idx] == null ? TypeMapper.GenericType.OTHER : types[idx], intervalCols[idx],
                            tsScales != null && idx < tsScales.length ? tsScales[idx] : -1);
                }
                for (int i = 0; i < types.length; i++) {
                    updateField(md, fields[i]);
                }
            }
            byte[] rowHash = md.digest();
            long h = 0;
            for (int i = 0; i < 8; i++) {
                h = (h << 8) | (rowHash[i] & 0xffL);
            }
            count++;
            sum += h;
            xor ^= Long.rotateLeft(h, 23);
        }
        return new Digest(count, sum, xor);
    }

    private static boolean[] intervalColumns(ResultSet rs, int[] colIndexes,
                                             TypeMapper.GenericType[] types) {
        try {
            return intervalColumns(rs.getMetaData(), colIndexes, types);
        } catch (Throwable ignored) {
            return new boolean[types.length];
        }
    }

    private static boolean[] intervalColumns(ResultSetMetaData meta, int[] colIndexes,
                                             TypeMapper.GenericType[] types) {
        boolean[] result = new boolean[types.length];
        try {
            for (int i = 0; i < types.length; i++) {
                String tn = meta.getColumnTypeName(colIndexes[i] + 1);
                if (tn != null && tn.toUpperCase(Locale.ROOT).contains("INTERVAL")) {
                    result[i] = true;
                }
            }
        } catch (Throwable ignored) {
            // 元数据不可用时保持 false（兼容轻量 mock）
        }
        return result;
    }

    /**
     * 两侧共享的 FieldHints 统一工厂：共同时间小数秒精度取 min（fieldBytes 内统一截断到前 5 位），
     * INTERVAL 标志取并集后两侧共享（目标落 TEXT/VARCHAR 存间隔文本时也做统一归一）。
     * 注意只共享 hints、不强改各侧 types 分支：迁移校验按源类型 getter 做跨类型读取兼容，
     * 强行把 TIME 等列并成 VARCHAR 分支会改变 getTime/getString 取值方式而产生误报。
     */
    static FieldHints mergeFieldHints(SideColumnProfile src, SideColumnProfile tgt) {
        int n = Math.max(src.scales().length, tgt.scales().length);
        int[] scales = new int[n];
        boolean[] intervals = new boolean[n];
        for (int i = 0; i < n; i++) {
            int s0 = i < src.scales().length ? src.scales()[i] : -1;
            int s1 = i < tgt.scales().length ? tgt.scales()[i] : -1;
            scales[i] = (s0 < 0 || s1 < 0) ? Math.max(s0, s1) : Math.min(s0, s1);
            intervals[i] = (i < src.intervals().length && src.intervals()[i])
                    || (i < tgt.intervals().length && tgt.intervals()[i]);
        }
        return new FieldHints(scales, intervals);
    }

    /**
     * Oracle LONG / LONG RAW 为流式列：若存在则返回每行优先读取下标顺序（流列按物理列号升序排前，
     * 其余列保持逻辑顺序）；无流列或元数据不可用时返回 null，沿用原顺序直读。
     */
    private static int[] streamFirstReadOrder(ResultSet rs, int[] colIndexes,
                                              TypeMapper.GenericType[] types) {
        try {
            ResultSetMetaData meta = rs.getMetaData();
            boolean[] isStream = new boolean[types.length];
            List<Integer> streamIdx = new ArrayList<>();
            List<Integer> normalIdx = new ArrayList<>();
            for (int i = 0; i < types.length; i++) {
                int jdbcType = meta.getColumnType(colIndexes[i] + 1);
                boolean stream = jdbcType == java.sql.Types.LONGVARCHAR
                        || jdbcType == java.sql.Types.LONGNVARCHAR
                        || jdbcType == java.sql.Types.LONGVARBINARY;
                isStream[i] = stream;
                if (stream) streamIdx.add(i);
                else normalIdx.add(i);
            }
            if (streamIdx.isEmpty()) return null;
            streamIdx.sort((a, b) -> Integer.compare(colIndexes[a], colIndexes[b]));
            List<Integer> order = new ArrayList<>(types.length);
            order.addAll(streamIdx);
            order.addAll(normalIdx);
            int[] result = new int[types.length];
            for (int i = 0; i < result.length; i++) result[i] = order.get(i);
            return result;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] fieldBytes(ResultSet rs, int col, TypeMapper.GenericType gt,
                                     boolean intervalCol) throws SQLException {
        return fieldBytes(rs, col, gt, intervalCol, -1);
    }

    private static byte[] fieldBytes(ResultSet rs, int col, TypeMapper.GenericType gt,
                                     boolean intervalCol, int timestampScale) throws SQLException {
        switch (gt) {
            case TINYINT, SMALLINT, INTEGER, BIGINT, DECIMAL -> {
                BigDecimal bd;
                try {
                    bd = rs.getBigDecimal(col);
                } catch (Exception e) {
                    bd = null;
                }
                if (bd == null) {
                    String s = rs.getString(col);
                    if (s != null) {
                        try { bd = new BigDecimal(s.trim()); } catch (Exception ignored) {}
                    }
                }
                String v = bd == null ? null : normalizeDecimal(bd);
                return v == null ? null : v.getBytes(StandardCharsets.UTF_8);
            }
            case FLOAT, DOUBLE -> {
                // 二进制浮点跨驱动 getBigDecimal 文本表示不同（短格式 vs 精确展开），统一按 double 值保留有效位舍入
                double d = rs.getDouble(col);
                if (rs.wasNull()) return null;
                if (!Double.isFinite(d)) return String.valueOf(d).getBytes(StandardCharsets.UTF_8);
                int precisionDigits = gt == TypeMapper.GenericType.FLOAT ? 7 : 12;
                BigDecimal rounded = new BigDecimal(d, new java.math.MathContext(precisionDigits,
                        java.math.RoundingMode.HALF_UP));
                return normalizeDecimal(rounded).getBytes(StandardCharsets.UTF_8);
            }
            case BOOLEAN -> {
                Object o = rs.getObject(col);
                String v = null;
                if (o instanceof Boolean b) {
                    v = b ? "1" : "0";
                } else if (o instanceof Number n) {
                    v = n.longValue() == 0 ? "0" : "1";
                } else if (o != null) {
                    String s = o.toString().trim();
                    v = ("true".equalsIgnoreCase(s) || "t".equalsIgnoreCase(s)
                            || "1".equals(s) || "yes".equalsIgnoreCase(s)) ? "1" : "0";
                }
                return v == null ? null : v.getBytes(StandardCharsets.UTF_8);
            }
            case DATE, DATETIME, TIMESTAMP -> {
                Timestamp ts = rs.getTimestamp(col);
                if (ts == null || rs.wasNull()) return null;
                // 时间字段校验规则：小数秒超过 5 位一律取前 5 位（直接截断，不四舍五入），不依赖元数据是否可用
                int effScale = timestampScale >= 0 ? Math.min(timestampScale, 5) : 5;
                ts = truncateTimestampToScale(ts, effScale);
                String v = formatTimestamp(ts);
                return v.getBytes(StandardCharsets.UTF_8);
            }
            case TIME -> {
                Time t = rs.getTime(col);
                String v = t == null ? null : t.toLocalTime().toString();
                return v == null ? null : v.getBytes(StandardCharsets.UTF_8);
            }
            case CHAR -> {
                String s = rs.getString(col);
                String v = s == null ? null : s.replaceAll(" +$", "");
                return v == null ? null : v.getBytes(StandardCharsets.UTF_8);
            }
            case BLOB, BINARY -> {
                byte[] b = rs.getBytes(col);
                // 部分驱动（如金仓）SQL NULL 的 getBytes 返回空数组而非 null，须以 wasNull 判空
                if (rs.wasNull()) return null;
                if (b == null) {
                    try {
                        Blob blob = rs.getBlob(col);
                        if (rs.wasNull() || blob == null) return null;
                        b = blob.getBytes(1, (int) blob.length());
                    } catch (Exception ignored) {}
                }
                return b;
            }
            default -> {
                String s = rs.getString(col);
                if (intervalCol && s != null) s = canonInterval(s);
                return s == null ? null : s.getBytes(StandardCharsets.UTF_8);
            }
        }
    }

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

    static String errorText(Exception e) {
        String msg = e.getMessage();
        return msg == null || msg.isBlank() ? e.getClass().getSimpleName() : msg;
    }

    private static String normalizeDecimal(BigDecimal bd) {
        BigDecimal stripped = bd.stripTrailingZeros();
        return stripped.signum() == 0 ? "0" : stripped.toPlainString();
    }



    /** 将 INTERVAL 文本（源裸文本或目标文本）归一为带单位的数值字符串，消除补零与小数尾零差异。 */
    static String canonInterval(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.regionMatches(true, 0, "INTERVAL", 0, 8)) s = s.substring(8).trim();
        s = s.replace("'", "").trim();
        s = s.replaceAll("(?i)\\s+(YEAR|MONTH|DAY|HOUR|MINUTE|SECOND|FRACTION)\\s*(\\(\\d+\\))?(\\s+TO\\s+.*)?$", "").trim();
        boolean neg = false;
        while (s.startsWith("-") || s.startsWith("+")) {
            if (s.startsWith("-")) neg = !neg;
            s = s.substring(1).trim();
        }
        try {
            BigDecimal total;
            String prefix;
            int sp = s.indexOf(' ');
            if (sp > 0) {
                prefix = "ds:";
                BigDecimal days = new BigDecimal(s.substring(0, sp).replace("-", "")).abs();
                String[] hms = s.substring(sp + 1).trim().split(":");
                total = days.multiply(BigDecimal.valueOf(86400))
                        .add(new BigDecimal(hms[0].trim()).abs().multiply(BigDecimal.valueOf(3600)))
                        .add(new BigDecimal(hms[1].trim()).abs().multiply(BigDecimal.valueOf(60)))
                        .add(new BigDecimal(hms[2].trim()).abs());
            } else {
                prefix = "ym:";
                String[] ym = s.split("-", -1);
                total = new BigDecimal(ym[0]).abs().multiply(BigDecimal.valueOf(12))
                        .add(ym.length > 1 ? new BigDecimal(ym[1]).abs() : BigDecimal.ZERO);
            }
            if (neg) total = total.negate();
            return prefix + (total.signum() == 0 ? "0" : total.stripTrailingZeros().toPlainString());
        } catch (Exception e) {
            return "raw:" + s;
        }
    }

    private static Timestamp truncateTimestampToScale(Timestamp ts, int scale) {
        if (scale < 0 || scale >= 9) return ts;
        java.time.LocalDateTime ldt = ts.toLocalDateTime();
        long factor = 1L;
        for (int i = 0; i < 9 - scale; i++) factor *= 10L;
        long truncatedNanos = (ldt.getNano() / factor) * factor;
        return Timestamp.valueOf(ldt.withNano((int) truncatedNanos));
    }

    private static String formatTimestamp(Timestamp ts) {
        java.time.LocalDateTime ldt = ts.toLocalDateTime();
        String base = String.format(Locale.ROOT, "%04d-%02d-%02d %02d:%02d:%02d",
                ldt.getYear(), ldt.getMonthValue(), ldt.getDayOfMonth(),
                ldt.getHour(), ldt.getMinute(), ldt.getSecond());
        String frac = String.format(Locale.ROOT, "%09d", ldt.getNano()).replaceAll("0+$", "");
        return frac.isEmpty() ? base : base + "." + frac;
    }

    private static void updateField(MessageDigest md, byte[] bytes) {
        int len = bytes == null ? -1 : bytes.length;
        md.update((byte) (len >>> 24));
        md.update((byte) (len >>> 16));
        md.update((byte) (len >>> 8));
        md.update((byte) len);
        if (bytes != null && bytes.length > 0) {
            md.update(bytes);
        }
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

    /**
     * 绑定一条连接的侧执行器：内部只缓存一个 Statement，跨 COUNT / 元数据 / 摘要查询复用，
     * 出错或取消时关闭重建；close() 仅关闭 Statement（连接由外层管理），只关闭一次。
     */
    static final class SideRunner implements AutoCloseable {
        private final Connection conn;
        private final java.util.function.Consumer<Statement> onStmtOpen;
        private final java.util.function.Consumer<Statement> onStmtClose;
        private final java.util.function.BooleanSupplier cancelled;
        private Statement stmt;
        private boolean closed;

        SideRunner(Connection conn,
                   java.util.function.Consumer<Statement> onStmtOpen,
                   java.util.function.Consumer<Statement> onStmtClose,
                   java.util.function.BooleanSupplier cancelled) {
            this.conn = conn;
            this.onStmtOpen = onStmtOpen != null ? onStmtOpen : s -> {};
            this.onStmtClose = onStmtClose != null ? onStmtClose : s -> {};
            this.cancelled = cancelled != null ? cancelled : () -> false;
        }

        void checkCancelled() {
            if (closed || cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                throw new java.util.concurrent.CancellationException("side session cancelled or closed");
            }
        }

        private Statement stmt() throws SQLException {
            if (closed) throw new SQLException("side session is closed");
            if (stmt == null) {
                Statement s = conn.createStatement();
                try { s.setFetchSize(FETCH_SIZE); } catch (Exception ignored) {}
                stmt = s;
                onStmtOpen.accept(s);
            }
            return stmt;
        }

        long count(String tableSql) throws Exception {
            checkCancelled();
            try {
                long r = countOnStatement(stmt(), tableSql);
                checkCancelled();
                return r;
            } catch (Exception e) {
                resetStatement();
                throw e;
            }
        }

        ColumnMeta loadMeta(Connect connect, String tableName, String mappingType,
                            boolean excludeGenerated) throws Exception {
            checkCancelled();
            // 列元数据通过驱动内部 Statement 查询，前置缓存 stmt 的 ResultSet 均已关闭
            return loadColumnMeta(conn, connect, tableName, mappingType, excludeGenerated);
        }

        Digest digest(String tableSql, String[] columnNames, TypeMapper.GenericType[] types) throws Exception {
            return digest(tableSql, columnNames, types, null);
        }

        Digest digest(String tableSql, String[] columnNames, TypeMapper.GenericType[] types,
                      FieldHints hints) throws Exception {
            checkCancelled();
            try {
                String sql = "SELECT * FROM " + tableSql;
                Digest d = digestOnStatement(stmt(), sql, columnNames, types, hints);
                checkCancelled();
                return d;
            } catch (Exception e) {
                resetStatement();
                throw e;
            }
        }

        /** 通过空结果集元数据一次读取各列 scale 与 INTERVAL 标记（不拉数据行）。 */
        SideColumnProfile columnProfile(String tableSql, String[] columnNames) throws Exception {
            checkCancelled();
            try (ResultSet rs = stmt().executeQuery("SELECT * FROM " + tableSql + " WHERE 1=0")) {
                ResultSetMetaData md = rs.getMetaData();
                int[] indexes = resolveColumnIndexes(md, columnNames);
                int[] scales = new int[columnNames.length];
                for (int i = 0; i < scales.length; i++) {
                    int s = -1;
                    try { s = md.getScale(indexes[i] + 1); } catch (Exception ignored) {}
                    scales[i] = s >= 0 && s <= 9 ? s : -1;
                }
                boolean[] intervals = intervalColumns(md, indexes, new TypeMapper.GenericType[columnNames.length]);
                return new SideColumnProfile(scales, intervals);
            } catch (Exception e) {
                resetStatement();
                throw e;
            }
        }

        private void resetStatement() {
            Statement s = stmt;
            stmt = null;
            if (s != null) {
                try { onStmtClose.accept(s); } catch (Exception ignored) {}
                try { s.close(); } catch (Exception ignored) {}
            }
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            resetStatement();
        }
    }
}
