package com.dbboys.dialect.kingbase;

import com.dbboys.dialect.common.PostgreSqlFamilyMetadataRepository;
import com.dbboys.infra.db.SqlRunner;
import com.dbboys.model.DBPackage;
import com.dbboys.model.Function;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;
import com.dbboys.model.Schema;
import com.dbboys.model.Trigger;
import com.dbboys.model.Type;
import com.dbboys.model.View;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * KingbaseES metadata repository. All shared logic lives in {@link PostgreSqlFamilyMetadataRepository}.
 */
public final class KingbaseMetadataRepository extends PostgreSqlFamilyMetadataRepository {
    private static final Logger log = LogManager.getLogger(KingbaseMetadataRepository.class);

    private static final String SQL_PACKAGE_COUNT = """
            SELECT COUNT(*)
            FROM sys_package p
            JOIN sys_namespace n ON n.oid = p.pkgnamespace
            WHERE n.nspname = ?
            """;

    private static final String SQL_PACKAGES = """
            SELECT
                p.pkgname,
                pg_catalog.pg_get_userbyid(p.pkgowner) AS owner
            FROM sys_package p
            JOIN sys_namespace n ON n.oid = p.pkgnamespace
            WHERE n.nspname = ?
            ORDER BY p.pkgname
            """;

    private static final String SQL_OBJECT_TYPES = """
            SELECT
                t.typname,
                pg_catalog.pg_get_userbyid(t.typowner) AS owner,
                t.typtype
            FROM pg_catalog.pg_type t
            JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
            WHERE n.nspname = ?
              AND t.typtype IN ('e', 'c', 'd')
              AND NOT EXISTS (
                  SELECT 1
                  FROM pg_catalog.pg_class c
                  WHERE c.oid = t.typrelid
                    AND c.relkind IN ('r', 'p', 'v', 'm', 'f', 'S', 'z')
              )
            ORDER BY t.typname
            """;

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
    protected List<Schema> filterSchemaList(List<Schema> schemas) {
        return com.dbboys.infra.config.SystemMetadataFilter.isShowSystemMetadata()
                ? schemas : filterSystemSchemas(schemas);
    }

    @Override
    public int getViewCount(Connection conn) throws SQLException {
        return getViewCount(conn, null);
    }

    @Override
    public int getViewCount(Connection conn, String databaseName) throws SQLException {
        return getObjectReferences(conn, databaseName, MetadataObjectKind.VIEW).size();
    }

    @Override
    public List<View> getViews(Connection conn, String databaseName) throws SQLException {
        return filterSystemViews(super.getViews(conn, databaseName));
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType) throws SQLException {
        return getFunctionCount(conn, filterType, null);
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType, String databaseName) throws SQLException {
        return getObjectReferences(conn, databaseName, MetadataObjectKind.FUNCTION).size();
    }

    @Override
    public List<MetadataObjectRef> getObjectReferences(Connection conn, String databaseName,
                                                        MetadataObjectKind kind) throws SQLException {
        List<MetadataObjectRef> refs = super.getObjectReferences(conn, databaseName, kind);
        if (kind == MetadataObjectKind.VIEW) {
            return refs.stream().filter(ref -> ref != null && !isSystemViewName(ref.name())).toList();
        }
        if (kind == MetadataObjectKind.FUNCTION) {
            Collection<String> triggerNames = loadTriggerNames(conn, databaseName);
            return refs.stream().filter(ref -> ref != null
                    && !isSystemObjectName(ref.name(), SYSTEM_FUNCTIONS)
                    && !isTriggerGeneratedFunction(ref.name(), triggerNames)).toList();
        }
        return refs;
    }

    private Collection<String> loadTriggerNames(Connection conn, String databaseName) throws SQLException {
        try {
            String schema = resolveSchemaName(conn, databaseName);
            return super.getTriggers(conn, schema).stream()
                    .map(Trigger::getName)
                    .toList();
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return List.of();
        }
    }

    @Override
    public List<Function> getFunctions(Connection conn, String databaseName,
                                       boolean filterType) throws SQLException {
        String schema = resolveSchemaName(conn, databaseName);
        return filterSystemFunctions(super.getFunctions(conn, schema, filterType),
                loadTriggerNames(conn, schema));
    }

    @Override
    public int getPackageCount(Connection conn) throws SQLException {
        return getPackageCount(conn, null);
    }

    @Override
    public int getPackageCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, 30);
        Integer count = runner.queryOne(SQL_PACKAGE_COUNT,
                List.of(resolveSchemaName(conn, databaseName)), rs -> rs.getInt(1));
        return count == null ? 0 : count;
    }

    @Override
    public List<DBPackage> getPackages(Connection conn, String databaseName) throws SQLException {
        String schema = databaseName == null || databaseName.isBlank()
                ? currentSchema(conn) : databaseName;
        SqlRunner runner = new SqlRunner(conn, 30);
        return runner.query(SQL_PACKAGES, List.of(schema), rs -> {
            DBPackage pkg = new DBPackage(rs.getString("pkgname"));
            pkg.setDatabase(schema);
            pkg.setOwner(blankToEmpty(rs.getString("owner")));
            return pkg;
        });
    }

    @Override
    protected List<MetadataObjectRef> getPackageReferences(Connection conn, String schema)
            throws SQLException {
        return new SqlRunner(conn, 30).query("""
                SELECT p.pkgname
                FROM sys_package p
                JOIN sys_namespace n ON n.oid = p.pkgnamespace
                WHERE n.nspname = ?
                ORDER BY p.pkgname
                """, List.of(schema),
                rs -> new MetadataObjectRef(rs.getString("pkgname")));
    }

    @Override
    public List<Type> getObjectTypes(Connection conn, String databaseName) throws SQLException {
        String schema = databaseName == null || databaseName.isBlank()
                ? currentSchema(conn) : databaseName;
        SqlRunner runner = new SqlRunner(conn, 30);
        return runner.query(SQL_OBJECT_TYPES, List.of(schema), rs -> {
            Type type = new Type(rs.getString("typname"));
            type.setDatabase(schema);
            type.setOwner(blankToEmpty(rs.getString("owner")));
            type.setTypeKind(typeKind(rs.getString("typtype")));
            return type;
        });
    }

    static List<Schema> filterSystemSchemas(Collection<Schema> schemas) {
        if (schemas == null || schemas.isEmpty()) {
            return List.of();
        }
        List<Schema> result = new ArrayList<>();
        for (Schema schema : schemas) {
            if (schema != null && !com.dbboys.infra.config.SystemMetadataFilter.isExcludedByDefault(
                    "KINGBASE", com.dbboys.infra.config.SystemMetadataFilter.KIND_SCHEMA, schema.getName())) {
                result.add(schema);
            }
        }
        return result;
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

    static boolean isSystemFunctionName(String name) {
        return isSystemObjectName(name, SYSTEM_FUNCTIONS);
    }

    static boolean isSystemViewName(String name) {
        return isSystemObjectName(name, SYSTEM_VIEWS);
    }

    private static String typeKind(String typtype) {
        return switch (typtype == null ? "" : typtype) {
            case "d" -> "DOMAIN";
            case "e" -> "ENUM";
            case "c" -> "COMPOSITE";
            default -> "";
        };
    }

    static boolean isTriggerGeneratedFunction(String functionName,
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
