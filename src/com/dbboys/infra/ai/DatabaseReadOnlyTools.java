package com.dbboys.infra.ai;

import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.Table;
import com.dbboys.model.View;
import com.dbboys.ui.util.ReadOnlyGuard;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.Reader;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Read-only database tools for the built-in AI assistant.
 * Connections are looked up from saved LocalDbRepository connections by name or id;
 * passwords are never exposed in tool outputs or progress messages.
 * Each tool call uses its own short-lived JDBC connection and closes it on return.
 */
public final class DatabaseReadOnlyTools {
    private static final int DEFAULT_QUERY_ROWS = 50;
    private static final int MAX_QUERY_ROWS = 100;
    private static final int MAX_CELL_CHARS = 300;
    private static final int MAX_RESULT_CHARS = 10_000;
    private static final int QUERY_TIMEOUT_SECONDS = 30;
    private static final int MAX_LIST_ITEMS = 300;

    private static final Pattern FORBIDDEN_READ_PATTERNS = Pattern.compile(
            "(?is)\\b(FOR\\s+UPDATE|INTO\\s+(OUTFILE|DUMPFILE)|LOCK\\s+TABLES)\\b");

    private final Consumer<String> progressListener;
    private final BooleanSupplier cancelledSupplier;
    private final List<String> toolDigest = Collections.synchronizedList(new ArrayList<>());

    public DatabaseReadOnlyTools(Consumer<String> progressListener, BooleanSupplier cancelledSupplier) {
        this.progressListener = progressListener;
        this.cancelledSupplier = cancelledSupplier != null ? cancelledSupplier : () -> false;
    }

    @Tool("列出软件中已保存的数据库连接基本信息（返回连接id、名称、数据库类型、默认库名、是否只读，不包含账号密码）。用户提到某个数据库/实例时先调用此工具找到对应连接。")
    public String listConnections() {
        return recordToolDigest("listConnections", doListConnections());
    }

    private String doListConnections() {
        try {
            JSONArray array = new JSONArray();
            List<Connect> saved = LocalDbRepository.getConnectLeafs();
            int count = 0;
            for (Connect c : saved) {
                if (c == null || count >= 200) continue;
                JSONObject item = new JSONObject();
                item.put("id", c.getId());
                item.put("name", c.getName() == null ? "" : c.getName());
                item.put("dbType", c.getDbtype() == null ? "" : c.getDbtype());
                String catalog = firstNonBlank(c.getSessionCatalog(), c.getCatalog());
                if (catalog != null) {
                    item.put("catalog", catalog);
                }
                item.put("readonly", Boolean.TRUE.equals(c.getReadonly()));
                array.put(item);
                count++;
            }
            return new JSONObject().put("success", true).put("count", count).put("connections", array).toString();
        } catch (Exception e) {
            return errorJson("获取已保存连接失败: " + rootMessage(e));
        }
    }

    @Tool("列出指定已保存连接下的数据库/库名清单。当不知道具体库名或连接默认库不是目标库时使用。")
    public String listDatabases(
            @P(name = "connection", value = "已保存连接的名称或id（先调用 listConnections 获取）") String connection) {
        return recordToolDigest("listDatabases", doListDatabases(connection));
    }

    private String doListDatabases(String connection) {
        Connect saved = findSavedConnection(connection);
        if (saved == null) {
            return errorJson("未找到匹配的已保存连接: " + safeText(connection));
        }
        notifyProgress("正在读取连接「" + saved.getName() + "」的数据库列表");
        DatabasePlatformResolver resolver = DatabasePlatformResolver.getInstance();
        MetadataRepository repo = resolver.metadata(saved);
        try (Connection conn = openConnection(saved)) {
            List<String> names = repo.withMetadataReadScope(conn, () -> {
                List<CatalogNode> dbs = repo.getMetadataDatabases(conn);
                Set<String> distinct = new LinkedHashSet<>();
                for (CatalogNode db : dbs) {
                    if (db != null && db.getName() != null && !db.getName().isBlank()) {
                        distinct.add(db.getName());
                    }
                }
                return new ArrayList<>(distinct);
            });
            boolean truncated = names.size() > MAX_LIST_ITEMS;
            List<String> shown = truncated ? names.subList(0, MAX_LIST_ITEMS) : names;
            return new JSONObject()
                    .put("success", true)
                    .put("databaseCount", names.size())
                    .put("truncated", truncated)
                    .put("databases", new JSONArray(shown))
                    .toString();
        } catch (Exception e) {
            return errorJson("读取数据库列表失败: " + rootMessage(e));
        }
    }

    @Tool("列出指定已保存连接下指定数据库中的用户表和视图名称。database 不传时使用连接默认库。")
    public String listTables(
            @P(name = "connection", value = "已保存连接的名称或id") String connection,
            @P(name = "database", value = "可选，目标数据库/库名；不传或空字符串表示连接默认库", required = false) String database) {
        return recordToolDigest("listTables", doListTables(connection, database));
    }

    private String doListTables(String connection, String database) {
        Connect saved = findSavedConnection(connection);
        if (saved == null) {
            return errorJson("未找到匹配的已保存连接: " + safeText(connection));
        }
        notifyProgress("正在读取连接「" + saved.getName() + "」的表清单");
        DatabasePlatformResolver resolver = DatabasePlatformResolver.getInstance();
        MetadataRepository repo = resolver.metadata(saved);
        String db = normalizeOptional(database);
        try (Connection conn = openConnection(saved)) {
            applyDatabaseIfNeeded(conn, saved, db);
            String effectiveDb = resolveMetadataScope(conn, db);
            List<String> tableNames = repo.withMetadataReadScope(conn, () -> {
                List<Table> tables = repo.getUserTables(conn, effectiveDb);
                List<String> names = new ArrayList<>();
                for (Table t : tables) {
                    if (t != null && t.getName() != null && !t.getName().isBlank()) {
                        names.add(t.getName());
                    }
                }
                return names;
            });
            List<String> viewNames = repo.withMetadataReadScope(conn, () -> {
                List<String> names = new ArrayList<>();
                try {
                    List<View> views = repo.getViews(conn, effectiveDb);
                    for (View v : views) {
                        if (v != null && v.getName() != null && !v.getName().isBlank()) {
                            names.add(v.getName());
                        }
                    }
                } catch (SQLException | UnsupportedOperationException ignored) {
                    // 部分方言或驱动不支持视图清单时仅返回表清单
                }
                return names;
            });
            boolean truncated = tableNames.size() > MAX_LIST_ITEMS || viewNames.size() > MAX_LIST_ITEMS;
            List<String> shownTables = tableNames.size() > MAX_LIST_ITEMS
                    ? tableNames.subList(0, MAX_LIST_ITEMS) : tableNames;
            List<String> shownViews = viewNames.size() > MAX_LIST_ITEMS
                    ? viewNames.subList(0, MAX_LIST_ITEMS) : viewNames;
            JSONObject result = new JSONObject()
                    .put("success", true)
                    .put("tableCount", tableNames.size())
                    .put("viewCount", viewNames.size())
                    .put("truncated", truncated)
                    .put("tables", new JSONArray(shownTables))
                    .put("views", new JSONArray(shownViews));
            String currentCatalog = conn.getCatalog();
            if (currentCatalog != null && !currentCatalog.isBlank()) {
                result.put("currentCatalog", currentCatalog);
            }
            return result.toString();
        } catch (Exception e) {
            return errorJson("读取表清单失败（可用 listDatabases 核对库名）: " + rootMessage(e));
        }
    }

    @Tool("查看指定表或视图的字段结构（列名、类型、长度、是否可空、默认值、注释、是否主键）。")
    public String describeTable(
            @P(name = "connection", value = "已保存连接的名称或id") String connection,
            @P(name = "tableName", value = "表名或视图名（可带模式前缀如 schema.table）") String tableName,
            @P(name = "database", value = "可选，目标数据库/库名；不传使用连接默认库", required = false) String database) {
        return recordToolDigest("describeTable", doDescribeTable(connection, tableName, database));
    }

    private String doDescribeTable(String connection, String tableName, String database) {
        Connect saved = findSavedConnection(connection);
        if (saved == null) {
            return errorJson("未找到匹配的已保存连接: " + safeText(connection));
        }
        if (tableName == null || tableName.isBlank()) {
            return errorJson("tableName 不能为空");
        }
        String table = tableName.trim();
        notifyProgress("正在读取表结构「" + saved.getName() + "." + table + "」");
        DatabasePlatformResolver resolver = DatabasePlatformResolver.getInstance();
        MetadataRepository repo = resolver.metadata(saved);
        String db = normalizeOptional(database);
        try (Connection conn = openConnection(saved)) {
            applyDatabaseIfNeeded(conn, saved, db);
            return repo.withMetadataReadScope(conn, () -> {
                List<ColumnsInfo> cols = repo.getColumns(conn, table);
                List<String> pkCols = repo.getPrimaryKeyColumns(conn, table);
                Set<String> pkSet = new LinkedHashSet<>();
                for (String pk : pkCols) {
                    if (pk != null) pkSet.add(pk.toLowerCase(java.util.Locale.ROOT));
                }
                JSONArray colArray = new JSONArray();
                int count = cols == null ? 0 : cols.size();
                for (int i = 0; i < count && i < 200; i++) {
                    ColumnsInfo c = cols.get(i);
                    if (c == null) continue;
                    JSONObject item = new JSONObject();
                    String name = c.getColName() == null ? "" : c.getColName();
                    item.put("name", name);
                    item.put("type", c.getColType() == null ? "" : c.getColType());
                    if (c.getColLength() > 0) {
                        item.put("length", c.getColLength());
                    }
                    item.put("nullable", c.isIsNullable());
                    String pkName = name.toLowerCase(java.util.Locale.ROOT);
                    item.put("primaryKey", pkSet.contains(pkName));
                    if (c.getColDef() != null && !c.getColDef().isBlank()) {
                        item.put("default", abbreviate(c.getColDef(), 100));
                    }
                    if (c.getColComm() != null && !c.getColComm().isBlank()) {
                        item.put("comment", abbreviate(c.getColComm(), 120));
                    }
                    colArray.put(item);
                }
                JSONObject out = new JSONObject()
                        .put("success", true)
                        .put("table", table)
                        .put("columnCount", count)
                        .put("primaryKeys", new JSONArray(pkCols == null ? List.of() : pkCols))
                        .put("columns", colArray);
                if (count > 200) {
                    out.put("truncated", true);
                }
                if (count == 0) {
                    out.put("hint", "未读取到字段，请用 listTables 核对表名、模式名或大小写");
                }
                return out.toString();
            });
        } catch (Exception e) {
            return errorJson("读取表结构失败: " + rootMessage(e));
        }
    }

    @Tool("在指定已保存连接上执行一条只读 SELECT 查询并返回结果集（强制只读和单语句、30秒超时、行数与字符上限）。任何 INSERT/UPDATE/DELETE/DDL 写操作都会被拒绝。")
    public String querySql(
            @P(name = "connection", value = "已保存连接的名称或id") String connection,
            @P(name = "sql", value = "单条只读 SELECT SQL 语句") String sql,
            @P(name = "maxRows", value = "最多返回多少行，默认 50，范围 1~100", required = false) Integer maxRows,
            @P(name = "database", value = "可选，执行前切换到的目标数据库/库名；不传使用连接默认库", required = false) String database) {
        return recordToolDigest("querySql", doQuerySql(connection, sql, maxRows, database));
    }

    private String doQuerySql(String connection, String sql, Integer maxRows, String database) {
        Connect saved = findSavedConnection(connection);
        if (saved == null) {
            return errorJson("未找到匹配的已保存连接: " + safeText(connection));
        }
        SqlParser parser = SqlParserSelector.resolveOrDefault(
                DatabasePlatformResolver.getInstance(), saved, saved.getSqlmode());
        if (!isAllowedReadOnlySql(sql, parser)) {
            return errorJson("已拒绝执行：本工具仅支持单条只读 SELECT 查询（不支持写操作、多语句、FOR UPDATE 或导出文件）。如需修改数据请向用户展示 SQL 由用户自行执行。");
        }
        if (cancelledSupplier.getAsBoolean()) {
            return errorJson("查询已取消");
        }
        int limit = maxRows == null || maxRows <= 0
                ? DEFAULT_QUERY_ROWS : Math.min(maxRows, MAX_QUERY_ROWS);
        String shortSql = abbreviate(sql.replaceAll("\\s+", " ").trim(), 100);
        notifyProgress("执行只读 SQL「" + saved.getName() + "」：" + shortSql);
        String db = normalizeOptional(database);

        long start = System.currentTimeMillis();
        try (Connection conn = openConnection(saved)) {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException ignored) {
            }
            try {
                conn.setReadOnly(true);
            } catch (SQLException | UnsupportedOperationException ignored) {
                // 部分驱动不支持 setReadOnly，前面 SQL 层已强制只读
            }
            applyDatabaseIfNeeded(conn, saved, db);

            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                try {
                    ps.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                } catch (SQLException ignored) {
                }
                ps.setMaxRows(limit + 1);
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData meta = rs.getMetaData();
                    int colCount = meta.getColumnCount();
                    JSONArray columns = new JSONArray();
                    for (int c = 1; c <= colCount; c++) {
                        String label = meta.getColumnLabel(c);
                        columns.put(label == null || label.isBlank() ? meta.getColumnName(c) : label);
                    }
                    JSONArray rows = new JSONArray();
                    int rowCount = 0;
                    boolean truncated = false;
                    long approxChars = 0;
                    while (rs.next()) {
                        if (cancelledSupplier.getAsBoolean()) {
                            return errorJson("查询已取消");
                        }
                        if (rowCount >= limit || approxChars >= MAX_RESULT_CHARS) {
                            truncated = true;
                            break;
                        }
                        JSONArray row = new JSONArray();
                        Object[] cells = new Object[colCount + 1];
                        int[] longCols = com.dbboys.infra.db.LongStreamSupport.streamLongColumns(meta, colCount);
                        boolean[] done = new boolean[colCount + 1];
                        if (longCols != null) {
                            for (int lc : longCols) { cells[lc] = readCellValue(rs, lc); done[lc] = true; }
                        }
                        for (int c = 1; c <= colCount; c++) {
                            if (!done[c]) cells[c] = readCellValue(rs, c);
                        }
                        for (int c = 1; c <= colCount; c++) row.put(cells[c]);
                        approxChars += row.toString().length();
                        rows.put(row);
                        rowCount++;
                    }
                    long elapsed = System.currentTimeMillis() - start;
                    return new JSONObject()
                            .put("success", true)
                            .put("columns", columns)
                            .put("rows", rows)
                            .put("rowCount", rowCount)
                            .put("maxRows", limit)
                            .put("truncated", truncated)
                            .put("elapsedMs", elapsed)
                            .toString();
                }
            }
        } catch (Exception e) {
            return errorJson("SQL 查询执行失败: " + rootMessage(e));
        }
    }

    static boolean isAllowedReadOnlySql(String sql, SqlParser parser) {
        if (sql == null || sql.isBlank()) {
            return false;
        }
        if (!ReadOnlyGuard.isReadOnlySql(sql)) {
            return false;
        }
        if (FORBIDDEN_READ_PATTERNS.matcher(sql).find()) {
            return false;
        }
        try {
            if (parser != null && !parser.isSingleStatement(sql)) {
                return false;
            }
        } catch (Exception e) {
            return false;
        }
        return true;
    }

    private static Object readCellValue(ResultSet rs, int column) throws SQLException {
        int type = Types.VARCHAR;
        try {
            type = rs.getMetaData().getColumnType(column);
        } catch (SQLException ignored) {
        }
        try {
            if (type == Types.LONGVARCHAR || type == Types.LONGNVARCHAR) {
                // LONG 为流列：一次性 getString 物化后截断，避免 getCharacterStream 截断半开流被驱动关闭
                String text = rs.getString(column);
                if (text == null) return JSONObject.NULL;
                return text.length() > MAX_CELL_CHARS
                        ? abbreviate(text, MAX_CELL_CHARS) + "…" : text;
            }
            if (type == Types.CLOB || type == Types.NCLOB) {
                try (Reader reader = rs.getCharacterStream(column)) {
                    if (reader == null) return JSONObject.NULL;
                    StringBuilder sb = new StringBuilder(MAX_CELL_CHARS + 1);
                    char[] buf = new char[512];
                    int n;
                    while (sb.length() <= MAX_CELL_CHARS && (n = reader.read(buf)) != -1) {
                        sb.append(buf, 0, n);
                    }
                    String text = sb.toString();
                    return text.length() > MAX_CELL_CHARS
                            ? abbreviate(text, MAX_CELL_CHARS) + "…" : text;
                }
            }
            if (type == Types.BLOB || type == Types.LONGVARBINARY
                    || type == Types.BINARY || type == Types.VARBINARY) {
                Object bytes = rs.getBytes(column);
                if (bytes == null) return JSONObject.NULL;
                byte[] b = (byte[]) bytes;
                String hex = toHexPrefix(b, 32);
                return b.length > 32 ? hex + "…(" + b.length + "B)" : hex;
            }
            String value = rs.getString(column);
            if (value == null) return JSONObject.NULL;
            return value.length() > MAX_CELL_CHARS ? abbreviate(value, MAX_CELL_CHARS) + "…" : value;
        } catch (SQLException | java.io.IOException e) {
            return "<unreadable>";
        }
    }

    private static String toHexPrefix(byte[] bytes, int maxBytes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(bytes.length, maxBytes); i++) {
            sb.append(String.format("%02x", bytes[i] & 0xFF));
        }
        return sb.toString();
    }

    private static Connection openConnection(Connect saved) throws Exception {
        ConnectionService service = AppContext.get(ConnectionService.class);
        return service.getConnectionWithSessionInit(new Connect(saved));
    }

    private static void applyDatabaseIfNeeded(Connection conn, Connect saved, String database) throws SQLException {
        if (database == null) {
            return;
        }
        try {
            DatabasePlatformResolver.getInstance().sqlexe(saved).setDatabase(conn, database);
        } catch (Exception e) {
            throw new SQLException("切换数据库 [" + database + "] 失败: " + rootMessage(e), e);
        }
    }

    private static Connect findSavedConnection(String ref) {
        if (ref == null || ref.isBlank()) {
            return null;
        }
        String key = ref.trim();
        List<Connect> all;
        try {
            all = LocalDbRepository.getConnectLeafs();
        } catch (Exception e) {
            return null;
        }
        Integer numericId = null;
        try {
            numericId = Integer.parseInt(key);
        } catch (NumberFormatException ignored) {
        }
        for (Connect c : all) {
            if (c == null) continue;
            if (numericId != null && c.getId() == numericId) return c;
            if (c.getName() != null && c.getName().equalsIgnoreCase(key)) return c;
        }
        Connect uniquePartial = null;
        int partialCount = 0;
        String lower = key.toLowerCase(java.util.Locale.ROOT);
        for (Connect c : all) {
            if (c != null && c.getName() != null
                    && c.getName().toLowerCase(java.util.Locale.ROOT).contains(lower)) {
                uniquePartial = c;
                partialCount++;
            }
        }
        return partialCount == 1 ? uniquePartial : null;
    }

    private static String resolveMetadataScope(Connection conn, String explicitDb) {
        if (explicitDb != null) {
            return explicitDb;
        }
        try {
            String schema = conn.getSchema();
            if (schema != null && !schema.isBlank()) {
                return schema;
            }
        } catch (Exception ignored) {
        }
        try {
            String catalog = conn.getCatalog();
            return catalog != null ? catalog : "";
        } catch (SQLException e) {
            return "";
        }
    }

    private static String normalizeOptional(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }

    private static String safeText(String s) {
        return s == null ? "" : abbreviate(s, 100);
    }

    private static String abbreviate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String errorJson(String message) {
        return new JSONObject().put("success", false).put("error", abbreviate(message, 600)).toString();
    }

    private static String rootMessage(Throwable t) {
        String msg = null;
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            if (cur instanceof SQLException se) {
                return "[" + se.getErrorCode() + "] " + String.valueOf(se.getMessage());
            }
            if (cur.getMessage() != null && !cur.getMessage().isBlank()) {
                msg = cur.getMessage();
            }
        }
        return msg != null ? msg.replaceAll("\\s+", " ").trim() : String.valueOf(t);
    }

    String recordToolDigest(String toolName, String resultJson) {
        String compact = resultJson == null ? "" : resultJson.replaceAll("\\s+", " ").trim();
        String entry = toolName + " => " + abbreviate(compact, 1500);
        synchronized (toolDigest) {
            toolDigest.add(entry);
            while (toolDigest.size() > 16) {
                toolDigest.remove(0);
            }
        }
        return resultJson;
    }

    String toolDigestText() {
        StringBuilder sb = new StringBuilder();
        synchronized (toolDigest) {
            for (int i = 0; i < toolDigest.size(); i++) {
                sb.append(i + 1).append(". ").append(toolDigest.get(i)).append("\n");
            }
        }
        return sb.toString();
    }

    private void notifyProgress(String message) {
        if (progressListener != null && !cancelledSupplier.getAsBoolean()) {
            try {
                progressListener.accept(message);
            } catch (Exception ignored) {
            }
        }
    }
}
