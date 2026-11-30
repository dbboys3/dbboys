package com.dbboys.service.migration;

import com.dbboys.core.PlatformResolvers;
import com.dbboys.core.SqlModeCapability;
import com.dbboys.model.Connect;
import com.dbboys.service.BackgroundSqlService;

import java.sql.Connection;
import java.util.List;

/**
 * 迁移界面展示用：连接的数据库类型 + sqlmode 探测。
 * 仅实现了 {@link SqlModeCapability} 的平台（GBase 8S、openGauss 系 openGauss/GBase 8c）能探测到 sqlmode；
 * 探测打开一个不做会话初始化的临时连接，取支持清单首项（与 SQL 页"当前模式"同口径）。
 */
public final class MigrationConnectInfo {

    private MigrationConnectInfo() {}

    /**
     * "GBASE 8S（sqlmode=gbase）" 形式的展示文本；平台不支持 sqlmode 或探测失败时只回 dbtype。
     * 会建临时连接探测，耗时操作，请在后台线程调用。
     */
    public static String dbTypeWithSqlMode(Connect connect) {
        if (connect == null) {
            return "";
        }
        String dbtype = connect.getDbtype() == null ? "" : connect.getDbtype();
        String sqlMode = probeSqlMode(connect);
        return sqlMode == null ? dbtype : dbtype + "（" + sqlMode + "）";
    }

    /**
     * 迁移页展示用：优先读取当前源/目标库会话的实时 SQLMODE，
     * 避免连接属性中残留的旧 SQLMODE 覆盖用户刚切换的库。
     */
    public static String dbTypeWithLiveSqlMode(Connect connect,
                                               String databaseName,
                                               String schemaName) {
        if (connect == null) {
            return "";
        }
        String dbtype = connect.getDbtype() == null ? "" : connect.getDbtype();
        String sqlMode = probeLiveSqlMode(connect, databaseName, schemaName);
        if (sqlMode == null) {
            sqlMode = SqlModeCapability.sqlModeFromProps(connect);
        }
        return sqlMode == null ? dbtype : dbtype + "（" + sqlMode + "）";
    }

    /** 保存迁移任务时生成 SQLMODE 快照：实时值优先，探测失败回退显式连接属性。 */
    public static String sqlModeForTask(Connect connect,
                                        String databaseName,
                                        String schemaName) {
        String liveMode = probeLiveSqlMode(connect, databaseName, schemaName);
        return liveMode != null ? liveMode : SqlModeCapability.sqlModeFromProps(connect);
    }

    /** 类型映射/展示用的有效平台类型：有 sqlmode 以 sqlmode 为准（oracle→ORACLE、mysql→MYSQL、
     *  gbase→GBASE 8S），否则为连接的数据库类型。可能建临时连接探测，请在后台线程调用。 */
    public static String effectiveDbType(Connect connect) {
        if (connect == null) {
            return null;
        }
        String sqlMode = probeSqlMode(connect);
        return resolveDbTypeFromSqlMode(sqlMode, connect.getDbtype());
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

    /** 迁移/粘贴类型映射的源端类型只取源连接的数据库类型，不使用源 SQLMODE。 */
    public static String sourceMappingType(Connect connect) {
        return connect == null ? null : connect.getDbtype();
    }

    /**
     * 源端语义类型：DDL 原生回放等语义判断使用源库当前 SQLMODE；
     * 字段类型映射仍使用 {@link #sourceMappingType(Connect)}。
     */
    public static String resolveSourceEffectiveType(Connect connect, Connection conn) {
        return resolveEffectiveType(connect, conn);
    }

    /** 按源端选择的库/模式探测语义类型。 */
    public static String resolveSourceEffectiveType(Connect connect,
                                                    String databaseName,
                                                    String schemaName) {
        return resolveEffectiveTypeByScope(connect, databaseName, schemaName);
    }

    /**
     * 迁移/粘贴类型映射的目标端有效类型：显式 SQLMODE、探测 SQLMODE、数据库类型依次兜底。
     * conn 可传入已打开的目标连接，避免重复创建临时连接。
     */
    public static String resolveTargetMappingType(Connect connect, Connection conn) {
        return resolveEffectiveType(connect, conn);
    }

    /**
     * 目标类型映射使用任务当前选择的目标库/模式。实时连接能探测到 SQLMODE 时，
     * 以实时值为准；否则沿用连接配置值，最后回退到数据库类型。
     */
    public static String resolveTargetMappingType(Connect connect,
                                                  String databaseName,
                                                  String schemaName) {
        return resolveEffectiveTypeByScope(connect, databaseName, schemaName);
    }

    private static String resolveEffectiveTypeByScope(Connect connect,
                                                      String databaseName,
                                                      String schemaName) {
        if (connect == null) {
            return null;
        }
        try {
            Connect sessionConnect = targetSessionConnect(connect, databaseName, schemaName);
            try (Connection conn = BackgroundSqlService.getConnectionService()
                    .getConnectionWithSessionInit(sessionConnect)) {
                return resolveEffectiveType(sessionConnect, conn);
            }
        } catch (Exception ignored) {
            return resolveTargetMappingTypeFromModes(
                    null, SqlModeCapability.sqlModeFromProps(connect), connect.getDbtype());
        }
    }

    private static String resolveEffectiveType(Connect connect, Connection conn) {
        if (connect == null) {
            return null;
        }
        String liveMode = null;
        if (conn != null) {
            liveMode = readSqlMode(connect, conn);
        }
        String configured = SqlModeCapability.sqlModeFromProps(connect);
        if (liveMode != null || configured != null) {
            return resolveTargetMappingTypeFromModes(liveMode, configured, connect.getDbtype());
        }
        if (conn == null) {
            String probed = probeSqlMode(connect);
            if (probed != null) {
                return resolveDbTypeFromSqlMode(probed, connect.getDbtype());
            }
        }
        return connect.getDbtype();
    }

    static String resolveTargetMappingTypeFromModes(String liveSqlMode,
                                                    String configuredSqlMode,
                                                    String fallbackDbType) {
        String effectiveMode = liveSqlMode != null && !liveSqlMode.isBlank()
                ? liveSqlMode : configuredSqlMode;
        return resolveDbTypeFromSqlMode(effectiveMode, fallbackDbType);
    }

    /** 源库类型与目标有效类型不同才需要 TypeMapper 数据类型映射。 */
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
     * 2. 源库类型与目标有效 SQLMODE/库类型一致。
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

    /** 探测当前 sqlmode；不支持/失败返回 null。连接属性中显式配置的 SQLMODE 优先。 */
    public static String probeSqlMode(Connect connect) {
        String configuredMode = SqlModeCapability.sqlModeFromProps(connect);
        if (configuredMode != null) {
            return configuredMode;
        }
        return probeLiveSqlMode(connect);
    }

    /** 探测当前目标库的实际 SQLMODE，不读取连接属性中的旧配置值。 */
    public static String probeLiveSqlMode(Connect connect,
                                          String databaseName,
                                          String schemaName) {
        if (connect == null) {
            return null;
        }
        try {
            Connect sessionConnect = targetSessionConnect(connect, databaseName, schemaName);
            try (Connection conn = BackgroundSqlService.getConnectionService()
                    .getConnectionWithSessionInit(sessionConnect)) {
                return readSqlMode(sessionConnect, conn);
            }
        } catch (Exception e) {
            return null;
        }
    }

    public static String probeLiveSqlMode(Connect connect) {
        return probeLiveSqlMode(connect, null, null);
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
            List<String> modes = capability.getSqlModes(conn);
            if (modes == null || modes.isEmpty()) {
                return null;
            }
            String first = modes.get(0);
            return first == null || first.isBlank() || "sqlmode=none".equals(first) ? null : first;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Connect targetSessionConnect(Connect target,
                                                String databaseName,
                                                String schemaName) {
        Connect sessionConnect = new Connect(target);
        var platform = PlatformResolvers.get().requirePlatform(sessionConnect);
        String database = scopeValue(databaseName);
        String schema = scopeValue(schemaName);
        switch (platform.catalogModel()) {
            case DATABASE -> {
                if (database != null) {
                    platform.connection().setSessionCatalog(sessionConnect, database);
                }
            }
            case SCHEMA -> {
                if (schema != null) {
                    platform.connection().setSessionCatalog(sessionConnect, schema);
                }
            }
            case DATABASE_SCHEMA -> {
                if (database != null) {
                    sessionConnect.setCatalog(database);
                }
                if (schema != null) {
                    sessionConnect.setSessionCatalog(schema);
                }
            }
        }
        return sessionConnect;
    }

    private static String scopeValue(String value) {
        return value == null || value.isBlank() || "N/A".equalsIgnoreCase(value.trim())
                ? null : value.trim();
    }
}
