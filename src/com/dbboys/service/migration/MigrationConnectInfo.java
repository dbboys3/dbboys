package com.dbboys.service.migration;

import com.dbboys.core.MetadataRepository;
import com.dbboys.core.PlatformCapability;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.core.SqlModeCapability;
import com.dbboys.model.Connect;

import java.sql.Connection;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * 迁移/粘贴界面的数据库类型 + sqlmode 口径。
 * 仅实现了 {@link SqlModeCapability} 的平台（GBase 8S、openGauss 系 openGauss/GBase 8c）有 sqlmode。
 * sqlmode 一律取"当前列表里连接的 sqlmode"（见 {@link #resolveSqlMode}）：连接上已探测的
 * 运行时值优先（列表连接、任务保存后由运行器回填的会话连接），其次连接属性显式配置，
 * 最后对连接本身探测一次；不按迁移时选择的库/模式另建会话探测。
 * 例外：sqlmode 是库级属性的平台（openGauss 系的 DBCOMPATIBILITY），按迁移/粘贴所选的库
 * 直读库属性（{@link #resolveSqlMode(Connect, String, String)}），切换库时展示与映射随之刷新。
 * 源端与目标端同口径，数据映射以 sqlmode 为准：两端库类型与 sqlmode 完全一致才无需映射转换。
 */
public final class MigrationConnectInfo {
    private static final Logger log = LogManager.getLogger(MigrationConnectInfo.class);

    private MigrationConnectInfo() {}

    /**
     * "GBASE 8S（sqlmode=gbase）" 形式的展示文本；平台不支持 sqlmode 或探测失败时只回 dbtype。
     * 可能建临时连接探测（见 {@link #resolveSqlMode}），耗时操作，请在后台线程调用。
     */
    public static String dbTypeWithSqlMode(Connect connect) {
        if (connect == null) {
            return "";
        }
        String dbtype = connect.getDbtype() == null ? "" : connect.getDbtype();
        String sqlMode = resolveSqlMode(connect);
        return sqlMode == null ? dbtype : dbtype + "（" + sqlMode + "）";
    }

    /**
     * 迁移页展示用：库级 sqlmode 的平台（openGauss 系）按所选库直读库属性，
     * 其余平台与 {@link #dbTypeWithSqlMode} 同口径（当前列表里连接的 sqlmode）。
     */
    public static String dbTypeWithLiveSqlMode(Connect connect,
                                               String databaseName,
                                               String schemaName) {
        if (connect == null) {
            return "";
        }
        String dbtype = connect.getDbtype() == null ? "" : connect.getDbtype();
        String sqlMode = resolveSqlMode(connect, databaseName, schemaName);
        return sqlMode == null ? dbtype : dbtype + "（" + sqlMode + "）";
    }

    /**
     * 编辑器展示与保存缓存共用的 SQLMODE：库级 sqlmode 的平台（openGauss 系）
     * 按所选库直读库属性，其余平台取当前列表里连接的 sqlmode，不做迁移会话探测。
     */
    public static String liveSqlModeForDisplay(Connect connect,
                                               String databaseName,
                                               String schemaName) {
        return resolveSqlMode(connect, databaseName, schemaName);
    }

    /** 类型映射/展示用的有效平台类型：有 sqlmode 以 sqlmode 为准（oracle→ORACLE、mysql→MYSQL、
     *  gbase→GBASE 8S），否则为连接的数据库类型。可能建临时连接探测，请在后台线程调用。 */
    public static String effectiveDbType(Connect connect) {
        if (connect == null) {
            return null;
        }
        return resolveDbTypeFromSqlMode(resolveSqlMode(connect), connect.getDbtype());
    }

    /**
     * 将 sqlmode 映射为类型映射用的方言字面量：oracle→ORACLE、mysql→MYSQL、
     * gbase→GBASE 8S；openGauss 兼容模式显示为具体兼容库（oracle/mysql/postgres/teradata），
     * 前两者分别映射 ORACLE/MYSQL，postgres/teradata 回退 fallbackDbType；无 sqlmode 或不识别时回退 fallbackDbType。
     */
    public static String resolveDbTypeFromSqlMode(String sqlMode, String fallbackDbType) {
        if (sqlMode == null || sqlMode.isBlank()) {
            return fallbackDbType;
        }
        String mode = sqlMode.replace("sqlmode=", "").trim();
        if ("oracle".equalsIgnoreCase(mode)) {
            return "ORACLE";
        }
        if ("mysql".equalsIgnoreCase(mode)) {
            return "MYSQL";
        }
        if ("gbase".equalsIgnoreCase(mode)) {
            return "GBASE 8S";
        }
        return fallbackDbType;
    }

    /**
     * 迁移/粘贴类型映射的源端类型：与目标端同口径，以源连接的 sqlmode 为准
     * （oracle→ORACLE、mysql→MYSQL、gbase→GBASE 8S），无 sqlmode 时为源库类型。
     */
    public static String sourceMappingType(Connect connect) {
        return effectiveDbType(connect);
    }

    /**
     * GBase 8s 表自身的 SQLMODE 对应的类型映射源类型（Oracle→ORACLE、MySQL→MYSQL、GBase→GBASE 8S）。
     * 非 GBase 8s、查询失败或未识别时回退连接级映射类型；迁移与粘贴建表共用。
     */
    public static String resolveTableSourceMappingType(MetadataRepository sourceMeta,
                                                       Connection sourceConn,
                                                       String tableName,
                                                       String sourceProductDbType,
                                                       String fallback) {
        if (sourceMeta == null || sourceProductDbType == null
                || !"GBASE 8S".equalsIgnoreCase(sourceProductDbType.trim())) {
            return fallback;
        }
        try {
            String tableSqlMode = sourceMeta.getTableSqlMode(sourceConn, tableName);
            String resolved = resolveDbTypeFromSqlMode(tableSqlMode, fallback);
            return resolved == null ? fallback : resolved;
        } catch (Exception e) {
            log.debug("Read table sqlmode failed for {}, fallback to connection mapping type",
                    tableName, e);
            return fallback;
        }
    }

    /** 表 SQLMODE 与连接 SQLMODE 不一致时，走表模式的默认映射而不使用用户覆盖配置。 */
    public static boolean shouldUseDefaultTableMapping(String sourceProductDbType,
                                                       String tableMappingType,
                                                       String connectionMappingType) {
        if (sourceProductDbType == null
                || !"GBASE 8S".equalsIgnoreCase(sourceProductDbType.trim())
                || tableMappingType == null || connectionMappingType == null) {
            return false;
        }
        return !tableMappingType.trim().equalsIgnoreCase(connectionMappingType.trim());
    }

    /**
     * 源端语义类型：与 {@link #sourceMappingType(Connect)} 同口径（当前列表里连接的 sqlmode）；
     * conn 参数保留仅为兼容调用方，不再读取迁移会话的实时 SQLMODE。
     */
    public static String resolveSourceEffectiveType(Connect connect, Connection conn) {
        return sourceMappingType(connect);
    }

    /** 源端语义类型：库级 sqlmode 的平台按所选源库直读库属性，其余平台用连接口径。 */
    public static String resolveSourceEffectiveType(Connect connect,
                                                    String databaseName,
                                                    String schemaName) {
        if (connect == null) {
            return null;
        }
        return resolveDbTypeFromSqlMode(
                resolveSqlMode(connect, databaseName, schemaName), connect.getDbtype());
    }

    /**
     * 迁移/粘贴类型映射的目标端有效类型：以目标连接的 sqlmode 为准，无 sqlmode 时为数据库类型。
     * conn 参数保留仅为兼容调用方，不再读取迁移会话的实时 SQLMODE。
     */
    public static String resolveTargetMappingType(Connect connect, Connection conn) {
        return effectiveDbType(connect);
    }

    /**
     * 目标端类型映射：库级 sqlmode 的平台（openGauss 系）按所选目标库直读库属性，
     * 其余平台用连接口径（当前列表里连接的 sqlmode），不做迁移会话探测。
     */
    public static String resolveTargetMappingType(Connect connect,
                                                  String databaseName,
                                                  String schemaName) {
        if (connect == null) {
            return null;
        }
        return resolveDbTypeFromSqlMode(
                resolveSqlMode(connect, databaseName, schemaName), connect.getDbtype());
    }

    static String resolveTargetMappingTypeFromModes(String liveSqlMode,
                                                    String configuredSqlMode,
                                                    String fallbackDbType) {
        String effectiveMode = liveSqlMode != null && !liveSqlMode.isBlank()
                ? liveSqlMode : configuredSqlMode;
        return resolveDbTypeFromSqlMode(effectiveMode, fallbackDbType);
    }

    /** 原生 DDL 透传前的模式一致性门控：任一侧 modeId 未知时放行给原有效类型判断，已知时必须一致。 */
    public static boolean isSameCompatibilityMode(String sourceModeId, String targetModeId) {
        return sourceModeId == null || sourceModeId.isBlank()
                || targetModeId == null || targetModeId.isBlank()
                || sourceModeId.trim().equalsIgnoreCase(targetModeId.trim());
    }

    /** 源端类型与目标端类型不同（库类型与 sqlmode 未完全一致）才需要 TypeMapper 数据类型映射。 */
    public static boolean requiresTypeMapping(String sourceType, String targetType) {
        String source = sourceType == null ? "" : sourceType.trim();
        String target = targetType == null ? "" : targetType.trim();
        return !source.isEmpty() && !target.isEmpty()
                && !source.equalsIgnoreCase(target);
    }

    /**
     * 非表对象原生回放：源/目标实际数据库必须相同，且目标有效类型与源库类型兼容。
     * 仅 SQLMODE 相同但实际数据库不同的场景仍必须转换。
     */
    public static boolean canReplayNativeObjectDdl(Connect source, Connect target,
                                                   String targetEffectiveType) {
        String sourceDb = source == null || source.getDbtype() == null
                ? "" : source.getDbtype().trim();
        return canReplayNativeObjectDdl(source, target, targetEffectiveType, sourceDb);
    }

    public static boolean canReplayNativeObjectDdl(Connect source, Connect target,
                                                   String targetEffectiveType,
                                                   String sourceEffectiveType) {
        if (source == null || target == null) {
            return false;
        }
        String sourceDb = source.getDbtype() == null ? "" : source.getDbtype().trim();
        String targetDb = target.getDbtype() == null ? "" : target.getDbtype().trim();
        if (sourceDb.isEmpty() || targetDb.isEmpty()
                || !sourceDb.equalsIgnoreCase(targetDb)) {
            return false;
        }
        String sourceEffective = sourceEffectiveType == null || sourceEffectiveType.isBlank()
                ? sourceDb : sourceEffectiveType.trim();
        String effective = targetEffectiveType == null || targetEffectiveType.isBlank()
                ? targetDb : targetEffectiveType.trim();
        return !requiresTypeMapping(sourceEffective, effective);
    }

    /**
     * 表 DDL 原生回放必须同时满足：
     * 1. 源/目标实际数据库类型相同；
     * 2. 源有效类型与目标有效 SQLMODE/库类型一致（GBase 8s 有表 SQLMODE 时源有效类型取表 SQLMODE，忽略连接 SQLMODE）。
     */
    public static boolean canReplayNativeTableDdl(Connect source, Connect target,
                                                  String targetEffectiveType) {
        String sourceDbType = source == null || source.getDbtype() == null
                ? "" : source.getDbtype().trim();
        return canReplayNativeTableDdl(source, target, targetEffectiveType, sourceDbType);
    }

    public static boolean canReplayNativeTableDdl(Connect source, Connect target,
                                                  String targetEffectiveType,
                                                  String sourceEffectiveType) {
        if (source == null || target == null) {
            return false;
        }
        String sourceDbType = source.getDbtype() == null ? "" : source.getDbtype().trim();
        String targetDbType = target.getDbtype() == null ? "" : target.getDbtype().trim();
        if (sourceDbType.isEmpty() || targetDbType.isEmpty()
                || !sourceDbType.equalsIgnoreCase(targetDbType)) {
            return false;
        }
        String sourceEffective = sourceEffectiveType == null || sourceEffectiveType.isBlank()
                ? sourceDbType : sourceEffectiveType.trim();
        String effectiveType = targetEffectiveType == null || targetEffectiveType.isBlank()
                ? targetDbType : targetEffectiveType.trim();
        return !requiresTypeMapping(sourceEffective, effectiveType);
    }

    /** Oracle 目标是否使用大写双引号；GBase 8s Oracle 模式只借用语法，标识符不加双引号。 */
    public static boolean usesOracleQuotedIdentifiers(Connect target, String effectiveType) {
        return "ORACLE".equalsIgnoreCase(effectiveType)
                && target != null
                && !isOracleCompatibilityProduct(target.getDbtype());
    }

    public static boolean isGbaseOracleMode(Connect target, String effectiveType) {
        return "ORACLE".equalsIgnoreCase(effectiveType)
                && target != null
                && "GBASE 8S".equalsIgnoreCase(target.getDbtype());
    }

    /**
     * GBase 8s、openGauss、GBase 8c 的 Oracle 兼容模式只使用 Oracle 语法，
     * 不支持真实 Oracle 的 edition 对象和大小写敏感双引号标识符。
     */
    public static boolean isOracleCompatibilityMode(Connect target, String effectiveType) {
        return "ORACLE".equalsIgnoreCase(effectiveType)
                && target != null
                && isOracleCompatibilityProduct(target.getDbtype());
    }

    private static boolean isOracleCompatibilityProduct(String dbtype) {
        return "GBASE 8S".equalsIgnoreCase(dbtype)
                || "OPENGAUSS".equalsIgnoreCase(dbtype)
                || "GBASE 8C".equalsIgnoreCase(dbtype);
    }

    /**
     * 迁移/粘贴统一的 sqlmode 口径——当前列表里连接的 sqlmode：
     * 连接上已探测的运行时值优先（列表连接、任务保存后由运行器回填的会话连接），
     * 其次连接属性显式配置，最后对连接本身探测一次；不做迁移会话级（按库/模式）探测。
     */
    public static String resolveSqlMode(Connect connect) {
        if (connect == null) {
            return null;
        }
        String sqlmode = connect.getSqlmode();
        if (sqlmode != null && !sqlmode.isBlank() && !"sqlmode=none".equals(sqlmode.trim())) {
            return sqlmode.trim();
        }
        return probeSqlMode(connect);
    }

    /**
     * 按迁移/粘贴选择的库解析 sqlmode：库级 sqlmode 的平台（openGauss 系的
     * DBCOMPATIBILITY 建库属性）直读所选库的属性，不探测会话；其余平台回退连接口径
     * {@link #resolveSqlMode(Connect)}。可能建临时连接读库属性，请在后台线程调用。
     */
    public static String resolveSqlMode(Connect connect, String databaseName, String schemaName) {
        String databaseMode = databaseLevelSqlMode(connect, databaseName);
        return databaseMode != null ? databaseMode : resolveSqlMode(connect);
    }

    /** 库级 sqlmode（openGauss 系）：对连接本身建临时连接直读所选库的属性；不支持/失败返回 null。 */
    private static String databaseLevelSqlMode(Connect connect, String databaseName) {
        if (connect == null || databaseName == null || databaseName.isBlank()
                || "N/A".equalsIgnoreCase(databaseName.trim())) {
            return null;
        }
        try {
            var repo = PlatformResolvers.get().sqlexe(connect);
            if (!(repo instanceof SqlModeCapability capability)
                    || !capability.isDatabaseLevelSqlMode()) {
                return null;
            }
            // 只读库属性（如 pg_database.datcompatibility），与会话落在哪个库无关
            try (Connection conn = MigrationConnections.create(connect)) {
                String mode = capability.sqlModeOfDatabase(conn, databaseName.trim());
                return mode == null || mode.isBlank() ? null : mode;
            }
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    /** 探测连接本身的 sqlmode；不支持/失败返回 null。连接属性中显式配置的 SQLMODE 优先。 */
    public static String probeSqlMode(Connect connect) {
        String configuredMode = SqlModeCapability.sqlModeFromProps(connect);
        if (configuredMode != null) {
            return configuredMode;
        }
        return probeLiveSqlMode(connect);
    }

    /**
     * 对连接本身建临时连接探测实际 SQLMODE；方言声明不支持 sqlmode 时不建连接直接返回 null。
     * 可能建临时连接探测，耗时操作，请在后台线程调用。
     */
    public static String probeLiveSqlMode(Connect connect) {
        if (connect == null) {
            return null;
        }
        try {
            if (!PlatformResolvers.get().requirePlatform(connect).has(PlatformCapability.SUPPORTS_SQL_MODE)) {
                return null;
            }
            // 使用轻量迁移连接，直接读取服务器默认或 sysdbopen 生效的 SQLMODE。
            try (Connection conn = MigrationConnections.create(connect)) {
                return readSqlMode(connect, conn);
            }
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    private static String readSqlMode(Connect connect, Connection conn) {
        if (connect == null || conn == null) {
            return null;
        }
        try {
            var repo = PlatformResolvers.get().sqlexe(connect);
            if (!(repo instanceof SqlModeCapability capability)) {
                return null;
            }
            return capability.currentSqlMode(conn);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            return null;
        }
    }
}
