package com.dbboys.service.migration.type;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Declarative type rules for one database product and SQLMODE.
 *
 * <p>This is the single place to describe how metadata type names from a
 * source mode are interpreted and which type family the target mode uses.
 * Target rendering lives in {@link TargetTypeRenderer} implementations.</p>
 */
public record TypeProfile(
        String dbType,
        String sqlMode,
        String targetMappingType,
        Map<String, String> exactTypeMappings,
        Set<String> passthroughTypes,
        Map<TypeMapper.GenericType, String> familyOverrides,
        boolean passthroughUnmappedOracleTypes,
        List<String> displayTypes) {

    private static final Set<String> ORACLE_PASSTHROUGH_TYPES = Set.of(
            "NCHAR", "NVARCHAR", "NVARCHAR2", "NCHAR VARYING", "JSON");

    public TypeProfile {
        dbType = dbType == null ? "" : dbType.trim();
        sqlMode = sqlMode == null ? "" : sqlMode.trim();
        targetMappingType = targetMappingType == null || targetMappingType.isBlank()
                ? sqlMode : targetMappingType.trim();
        exactTypeMappings = normalizeKeys(exactTypeMappings);
        passthroughTypes = passthroughTypes == null
                ? Set.of() : Set.copyOf(passthroughTypes);
        familyOverrides = familyOverrides == null
                ? Map.of() : Map.copyOf(familyOverrides);
        displayTypes = displayTypes == null ? List.of() : List.copyOf(displayTypes);
    }

    public static TypeProfile standard(String dbType, String sqlMode,
                                       String targetMappingType) {
        return new TypeProfile(dbType, sqlMode, targetMappingType,
                Map.of(), Set.of(), Map.of(), false, List.of());
    }

    public static TypeProfile oracleCompatible(String dbType, String sqlMode,
                                               String targetMappingType) {
        return standard(dbType, sqlMode, targetMappingType)
                .withPassthroughTypes(ORACLE_PASSTHROUGH_TYPES);
    }

    public TypeProfile withExactTypeMappings(Map<String, String> mappings) {
        return new TypeProfile(dbType, sqlMode, targetMappingType, mappings,
                passthroughTypes, familyOverrides,
                passthroughUnmappedOracleTypes, displayTypes);
    }

    public TypeProfile withPassthroughTypes(Set<String> types) {
        return new TypeProfile(dbType, sqlMode, targetMappingType,
                exactTypeMappings, types, familyOverrides,
                passthroughUnmappedOracleTypes, displayTypes);
    }

    public TypeProfile withFamilyOverrides(
            Map<TypeMapper.GenericType, String> overrides) {
        return new TypeProfile(dbType, sqlMode, targetMappingType,
                exactTypeMappings, passthroughTypes, overrides,
                passthroughUnmappedOracleTypes, displayTypes);
    }

    public TypeProfile withOraclePassthrough() {
        return new TypeProfile(dbType, sqlMode, targetMappingType,
                exactTypeMappings, passthroughTypes, familyOverrides,
                true, displayTypes);
    }

    public TypeProfile withDisplayTypes(List<String> types) {
        return new TypeProfile(dbType, sqlMode, targetMappingType,
                exactTypeMappings, passthroughTypes, familyOverrides,
                passthroughUnmappedOracleTypes, types);
    }

    public String name() {
        return (dbType + "_" + sqlMode).replace(" ", "");
    }

    private static Map<String, String> normalizeKeys(Map<String, String> mappings) {
        if (mappings == null || mappings.isEmpty()) {
            return Map.of();
        }
        return mappings.entrySet().stream()
                .filter(entry -> entry.getKey() != null && !entry.getKey().isBlank()
                        && entry.getValue() != null && !entry.getValue().isBlank())
                .collect(Collectors.toUnmodifiableMap(
                        entry -> entry.getKey().trim().toUpperCase(Locale.ROOT),
                        entry -> entry.getValue().trim(),
                        (first, ignored) -> first));
    }
}
