package com.dbboys.service.migration;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.model.Connect;
import com.dbboys.service.BackgroundSqlService;

import java.sql.Connection;

/**
 * 迁移专用连接工厂：普通迁移连接仅建 JDBC 连接，不做方言会话初始化
 * （避免 GBase 8S 的 sqlmode 强制等会话级设置影响迁移的 DDL 与类型映射判定，
 * 保留服务器默认/sysdbopen 设定的模式）。
 * 库/模式选择由连接 URL（catalog/sessionCatalog）承载。
 * GBase 8S 属于数据库模型，不做 sessionInit，直接使用服务器默认模式。
 * 例外：SCHEMA / DATABASE_SCHEMA 模型（oracle/dameng/postgresql）的模式切换
 * 无法由 URL 承载（CURRENT_SCHEMA / search_path），这类平台补做方言会话初始化。
 */
public final class MigrationConnections {

    private MigrationConnections() {}

    /**
     * 迁移源端连接：迁移/粘贴/导出均使用轻量连接；
     * GBase 8S 不执行 sessionInit（不强制切换到 gbase 模式）。
     */
    public static Connection createSource(Connect connect) throws Exception {
        return create(connect, true);
    }

    /** 建迁移用连接（两层模型不 init；模式类平台按 sessionCatalog 做方言会话初始化）。 */
    public static Connection create(Connect connect) throws Exception {
        return create(connect, false);
    }

    private static Connection create(Connect connect, boolean ignoreTrimTrailingSpaces) throws Exception {
        Connection conn = ignoreTrimTrailingSpaces
                ? BackgroundSqlService.getConnectionService()
                .createConnectionWithoutTrimTrailingSpaces(connect)
                : BackgroundSqlService.getConnectionService().createConnection(connect);
        try {
            DatabasePlatform platform = PlatformResolvers.get().requirePlatform(connect);
            boolean schemaModel = platform.catalogModel() != DatabasePlatform.CatalogModel.DATABASE;
            if (platform.connection().supportsSessionInit()
                    && schemaModel
                    && connect.getSessionCatalog() != null && !connect.getSessionCatalog().isBlank()) {
                platform.connection().sessionInit(conn, connect);
            }
        } catch (Exception e) {
            try { conn.close(); } catch (Exception ignored) {}
            throw e;
        }
        EVER.put(conn, new Throwable("connection created"));
        return conn;
    }

    // ---- TEMP DEBUG（复现取消残留连接用，定位后移除） ----
    public static final java.util.Map<Connection, Throwable> EVER = new java.util.concurrent.ConcurrentHashMap<>();

    public static void reportLeaks() {
        final int[] leaked = {0};
        EVER.forEach((c, st) -> {
            try {
                if (!c.isClosed()) {
                    leaked[0]++;
                    System.out.println("LEAKED CONNECTION: " + c);
                    st.printStackTrace(System.out);
                }
            } catch (Exception ignored) {
            }
        });
        System.out.println("DEBUG reportLeaks: totalCreated=" + EVER.size() + " leaked=" + leaked[0]);
    }
}
