package com.dbboys.service.migration.type;

import com.dbboys.dialect.dameng.DamengTypeMappingDialect;
import com.dbboys.dialect.gbase8c.Gbase8cTypeMappingDialect;
import com.dbboys.dialect.gbase8s.Gbase8sTypeMappingDialect;
import com.dbboys.dialect.kingbase.KingbaseTypeMappingDialect;
import com.dbboys.dialect.opengauss.OpenGaussTypeMappingDialect;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves target type rules by product and SQLMODE.
 */
public final class TypeProfileRegistry {

    private static final String ANY = "*";
    private static final Map<String, TypeProfile> PROFILES = new ConcurrentHashMap<>();
    private static final Map<String, TypeProfile> MODE_PROFILES = new ConcurrentHashMap<>();
    private static final Map<String, String> TYPE_OVERRIDES = new ConcurrentHashMap<>();

    static {
        registerFallback(TypeProfile.standard("MYSQL", "MYSQL", "MYSQL"));
        registerFallback(TypeProfile.standard("ORACLE", "ORACLE", "ORACLE")
                .withOraclePassthrough());
        registerFallback(TypeProfile.standard("GBASE 8S", "GBASE 8S", "GBASE 8S"));
        registerFallback(TypeProfile.standard("INFORMIX", "INFORMIX", "INFORMIX"));
        registerFallback(TypeProfile.standard("POSTGRESQL", "POSTGRESQL", "POSTGRESQL"));
        registerFallback(TypeProfile.standard("OPENGAUSS", "OPENGAUSS", "OPENGAUSS"));
        registerFallback(TypeProfile.standard("GBASE 8C", "GBASE 8C", "GBASE 8C"));
        registerFallback(TypeProfile.standard("KINGBASE", "KINGBASE", "KINGBASE"));
        registerFallback(TypeProfile.standard("DAMENG", "DAMENG", "DAMENG"));
        registerFallback(TypeProfile.standard("SQLSERVER", "SQLSERVER", "SQLSERVER"));
        registerFallback(TypeProfile.standard("SQLITE", "SQLITE", "SQLITE"));

        registerDialect(new Gbase8sTypeMappingDialect());
        registerDialect(new OpenGaussTypeMappingDialect());
        registerDialect(new Gbase8cTypeMappingDialect());
        registerDialect(new KingbaseTypeMappingDialect());
        registerDialect(new DamengTypeMappingDialect());
    }

    private TypeProfileRegistry() {
    }

    public static TypeProfile resolve(String targetProductDbType, String targetMappingType) {
        String targetProduct = normalize(targetProductDbType, targetMappingType);
        String targetMode = normalize(targetMappingType, targetProductDbType);

        TypeProfile profile = lookup(ANY, ANY, targetProduct, targetMode);
        if (profile == null) {
            profile = lookup(ANY, ANY, ANY, targetMode);
        }
        return profile == null
                ? TypeProfile.standard("GENERIC_" + targetMode, targetMode, targetMode)
                : profile;
    }

    /** 优先按 (product, modeId) 精确选 profile；该模式未单独注册 profile 时回退既有 mappingType 查找规则。 */
    public static TypeProfile resolve(String targetProductDbType, String targetMappingType, String modeId) {
        if (modeId != null && !modeId.isBlank()) {
            String targetProduct = normalize(targetProductDbType, targetMappingType);
            String modeKey = normalize(modeId, ANY);
            TypeProfile byMode = lookup(ANY, ANY, targetProduct, modeKey);
            if (byMode != null) {
                return byMode;
            }
        }
        return resolve(targetProductDbType, targetMappingType);
    }

    /**
     * Resolves source-dialect cross-product override for an exact target
     * product and mode. Task-level mappings remain a higher-priority layer.
     */
    public static Optional<String> resolveTypeOverride(
            String sourceProductDbType, String sourceMappingType, String sourceType,
            String targetProductDbType, String targetMappingType) {
        String key = overrideKey(sourceProductDbType, sourceMappingType, sourceType,
                targetProductDbType, targetMappingType);
        return Optional.ofNullable(TYPE_OVERRIDES.get(key));
    }

    /** Registers one database's target SQLMODE profiles. */
    public static synchronized void registerDialect(TypeMappingDialect dialect) {
        if (dialect == null || dialect.dbType() == null || dialect.dbType().isBlank()) {
            return;
        }
        String product = normalize(dialect.dbType(), ANY);
        for (TypeProfile profile : dialect.typeProfiles()) {
            String mode = normalize(profile.sqlMode(), ANY);
            register(key(ANY, ANY, product, mode), profile);
            String modeId = CompatibilityModes.fromProfileSqlMode(profile.sqlMode(), dialect.dbType());
            if (modeId != null && !modeId.isBlank()) {
                MODE_PROFILES.put(key(ANY, ANY, product, normalize(modeId, ANY)), profile);
            }
        }
        for (PairOverride override : dialect.outgoingOverrides()) {
            TYPE_OVERRIDES.put(overrideKey(
                            product, override.sourceMode(), override.sourceType(),
                            override.targetProductDbType(), override.targetMode()),
                    override.targetType());
        }
    }

    private static void registerFallback(TypeProfile profile) {
        register(key(ANY, ANY, ANY, profile.targetMappingType()), profile);
    }

    private static void register(String key, TypeProfile profile) {
        PROFILES.put(key, profile);
    }

    private static TypeProfile lookup(String sourceProduct, String sourceMode,
                                      String targetProduct, String targetMode) {
        return PROFILES.get(key(sourceProduct, sourceMode, targetProduct, targetMode));
    }

    private static String key(String sourceProduct, String sourceMode,
                              String targetProduct, String targetMode) {
        return normalize(sourceProduct, ANY) + '|' + normalize(sourceMode, ANY) + '|'
                + normalize(targetProduct, ANY) + '|' + normalize(targetMode, ANY);
    }

    private static String overrideKey(String sourceProduct, String sourceMode,
                                      String sourceType, String targetProduct,
                                      String targetMode) {
        return key(sourceProduct, sourceMode, targetProduct, targetMode) + '|'
                + normalize(sourceType, ANY);
    }

    private static String normalize(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return normalize(fallback, ANY);
        }
        String normalized = value.trim().replace("sqlmode=", "")
                .toUpperCase(Locale.ROOT);
        return normalized.isBlank() ? ANY : normalized;
    }
}
