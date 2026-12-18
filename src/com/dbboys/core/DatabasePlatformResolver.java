package com.dbboys.core;

import com.dbboys.core.PlatformCapability;
import com.dbboys.model.Connect;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 多数据库统一解析入口。
 * 对上层隐藏 dbtype 到平台实现的路由细节，避免业务层分别依赖多种 provider 接口。
 */
public interface DatabasePlatformResolver {

    MetadataRepository metadata(Connect connect);

    SqlexeRepository sqlexe(Connect connect);

    DdlRepository ddl(Connect connect);

    InstanceAdminRepository admin(Connect connect);

    Collection<DatabasePlatform> allPlatforms();

    DatabasePlatform getPlatform(String dbType);

    DatabasePlatform requirePlatform(Connect connect);

    DatabasePlatform requirePlatform(String dbType);

    default <T> Optional<T> capability(Connect connect, Class<T> type) {
        if (connect == null) {
            return Optional.empty();
        }
        return capability(connect.getDbtype(), type);
    }

    default <T> Optional<T> capability(String dbType, Class<T> type) {
        DatabasePlatform platform = getPlatform(dbType);
        if (platform == null) {
            return Optional.empty();
        }
        return platform.capability(type);
    }

    /**
     * Column type choices for a database product and one SQLMODE. Products
     * that expose SQLMODE receive the union of their native type list and the
     * compatibility mode's type list. Names are de-duplicated
     * case-insensitively while preserving their first display spelling.
     */
    default List<String> columnTypes(String dbType, String sqlMode) {
        DatabasePlatform product = requirePlatform(dbType);
        Map<String, String> result = new LinkedHashMap<>();
        addColumnTypes(result, product.getColumnTypes());
        if (product.has(PlatformCapability.SUPPORTS_SQL_MODE) && sqlMode != null && !sqlMode.isBlank()) {
            String modeDbType = SqlParserSelector.parserDbType(sqlMode);
            DatabasePlatform modePlatform = modeDbType == null ? null : getPlatform(modeDbType);
            if (modePlatform != null) {
                addColumnTypes(result, modePlatform.getColumnTypes());
            }
        }
        return new ArrayList<>(result.values());
    }

    private static void addColumnTypes(Map<String, String> target, List<String> types) {
        if (types == null) {
            return;
        }
        for (String type : types) {
            if (type != null && !type.isBlank()) {
                target.putIfAbsent(type.trim().toUpperCase(Locale.ROOT), type);
            }
        }
    }

    /**
     * 进程级访问入口：返回组合根（app 层）启动时通过
     * {@link com.dbboys.core.PlatformResolvers#init} 注入的平台解析器。
     * 未初始化时抛出 {@link IllegalStateException}。
     */
    static DatabasePlatformResolver getInstance() {
        return PlatformResolvers.get();
    }
}
