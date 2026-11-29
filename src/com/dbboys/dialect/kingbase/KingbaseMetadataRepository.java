package com.dbboys.dialect.kingbase;

import com.dbboys.dialect.common.PostgreSqlFamilyMetadataRepository;
import com.dbboys.model.Function;
import com.dbboys.model.Trigger;
import com.dbboys.model.View;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * KingbaseES metadata repository. All shared logic lives in {@link PostgreSqlFamilyMetadataRepository}.
 */
public final class KingbaseMetadataRepository extends PostgreSqlFamilyMetadataRepository {

    private static final Set<String> SYSTEM_FUNCTIONS = Set.of(
            "sys_stat_statements",
            "sys_stat_statements_all",
            "sys_stat_statements_get_reset_time",
            "sys_stat_statements_limit_len",
            "sys_stat_statements_reset");

    private static final Set<String> SYSTEM_VIEWS = Set.of(
            "sys_stat_statements",
            "sys_stat_statements_all");

    @Override
    public int getViewCount(Connection conn) throws SQLException {
        return getViews(conn, currentSchema(conn)).size();
    }

    @Override
    public List<View> getViews(Connection conn, String databaseName) throws SQLException {
        return filterSystemViews(super.getViews(conn, databaseName));
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType) throws SQLException {
        return getFunctions(conn, currentSchema(conn), filterType).size();
    }

    @Override
    public List<Function> getFunctions(Connection conn, String databaseName,
                                       boolean filterType) throws SQLException {
        Collection<String> triggerNames;
        try {
            triggerNames = super.getTriggers(conn, databaseName).stream()
                    .map(Trigger::getName)
                    .toList();
        } catch (SQLException e) {
            triggerNames = List.of();
        }
        return filterSystemFunctions(super.getFunctions(conn, databaseName, filterType), triggerNames);
    }

    static List<View> filterSystemViews(List<View> views) {
        if (views == null || views.isEmpty()) {
            return List.of();
        }
        List<View> result = new ArrayList<>();
        for (View view : views) {
            if (view != null && !isSystemObjectName(view.getName(), SYSTEM_VIEWS)) {
                result.add(view);
            }
        }
        return result;
    }

    static List<Function> filterSystemFunctions(List<Function> functions,
                                                Collection<String> triggerNames) {
        if (functions == null || functions.isEmpty()) {
            return List.of();
        }
        List<Function> result = new ArrayList<>();
        for (Function function : functions) {
            if (function != null
                    && !isSystemObjectName(function.getName(), SYSTEM_FUNCTIONS)
                    && !isTriggerGeneratedFunction(function.getName(), triggerNames)) {
                result.add(function);
            }
        }
        return result;
    }

    private static boolean isSystemObjectName(String name, Set<String> systemNames) {
        return name != null && systemNames.contains(name.trim().toLowerCase(Locale.ROOT));
    }

    private static boolean isTriggerGeneratedFunction(String functionName,
                                                       Collection<String> triggerNames) {
        if (functionName == null || triggerNames == null || triggerNames.isEmpty()) {
            return false;
        }
        String normalizedFunction = functionName.trim().toLowerCase(Locale.ROOT);
        for (String triggerName : triggerNames) {
            if (triggerName == null || triggerName.isBlank()) {
                continue;
            }
            String normalizedTrigger = triggerName.trim().toLowerCase(Locale.ROOT);
            String prefix = normalizedTrigger + "_";
            if (normalizedFunction.startsWith(prefix)) {
                String suffix = normalizedFunction.substring(prefix.length());
                if (!suffix.isEmpty() && suffix.chars().allMatch(Character::isDigit)) {
                    return true;
                }
            }
        }
        return false;
    }
}
