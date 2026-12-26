package com.dbboys.infra.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Controls whether default-excluded system databases/schemas are loaded in metadata lists. */
public final class SystemMetadataFilter {
    public static final String KEY_SHOW_SYSTEM_METADATA = "METADATA_SHOW_SYSTEM_OBJECTS";
    public static final String KIND_DATABASE = "database";
    public static final String KIND_SCHEMA = "schema";

    public record ExclusionRule(String dbType, String kind, String pattern) {
    }

    private record Spec(String dbType, String kind, String display, String exactName, String prefix) {
        boolean matches(String name) {
            if (name == null) {
                return false;
            }
            String trimmed = name.trim();
            if (exactName != null) {
                return exactName.equalsIgnoreCase(trimmed);
            }
            return prefix != null && trimmed.toUpperCase(Locale.ROOT).startsWith(prefix);
        }
    }

    private static final List<Spec> SPECS = buildSpecs();
    private static final Map<String, List<Spec>> BY_DB_TYPE = indexByDbType(SPECS);
    private static final List<ExclusionRule> DISPLAY_RULES = buildDisplayRules(SPECS);

    private SystemMetadataFilter() {
    }

    public static boolean isShowSystemMetadata() {
        return Boolean.parseBoolean(ConfigManager.getProperty(KEY_SHOW_SYSTEM_METADATA, "false"));
    }

    public static List<ExclusionRule> exclusionRules() {
        return DISPLAY_RULES;
    }

    public static boolean isExcludedByDefault(String dbType, String kind, String name) {
        if (dbType == null || kind == null || name == null) {
            return false;
        }
        List<Spec> specs = BY_DB_TYPE.get(dbType.trim().toUpperCase(Locale.ROOT));
        if (specs == null) {
            return false;
        }
        for (Spec spec : specs) {
            if (spec.kind.equals(kind) && spec.matches(name)) {
                return true;
            }
        }
        return false;
    }

    public static boolean shouldInclude(String dbType, String kind, String name) {
        return isShowSystemMetadata() || !isExcludedByDefault(dbType, kind, name);
    }

    public static Set<String> excludedExactNames(String dbType, String kind) {
        Set<String> names = new TreeSet<>();
        if (dbType == null || kind == null) {
            return names;
        }
        List<Spec> specs = BY_DB_TYPE.get(dbType.trim().toUpperCase(Locale.ROOT));
        if (specs != null) {
            for (Spec spec : specs) {
                if (spec.exactName != null && spec.kind.equals(kind)) {
                    names.add(spec.exactName.toUpperCase(Locale.ROOT));
                }
            }
        }
        return names;
    }

    private static Spec exact(String dbType, String kind, String name) {
        return new Spec(dbType, kind, name, name, null);
    }

    private static Spec prefix(String dbType, String kind, String prefix) {
        return new Spec(dbType, kind, prefix + "*", null, prefix.toUpperCase(Locale.ROOT));
    }

    private static void addExact(List<Spec> specs, String dbType, String kind, String... names) {
        for (String name : names) {
            specs.add(exact(dbType, kind, name));
        }
    }

    private static List<Spec> buildSpecs() {
        List<Spec> specs = new ArrayList<>();

        addExact(specs, "ORACLE", KIND_SCHEMA,
                "ANONYMOUS", "APPQOSSYS", "AUDSYS", "CTXSYS", "DBSFWUSER", "DBSNMP", "DIP", "DVF", "DVSYS",
                "GGSYS", "GSMADMIN_INTERNAL", "GSMCATUSER", "GSMROOTUSER", "GSMUSER", "LBACSYS", "MDDATA",
                "MDSYS", "OJVMSYS", "OLAPSYS", "ORACLE_OCM", "ORDDATA", "ORDPLUGINS", "ORDSYS",
                "OUTLN", "REMOTE_SCHEDULER_AGENT", "SI_INFORMTN_SCHEMA", "SYS$UMF", "SYSBACKUP", "SYSDG",
                "SYSKM", "SYSRAC", "WMSYS", "XDB", "XS$NULL");


        addExact(specs, "KINGBASE", KIND_SCHEMA,
                "anon", "dbms_job", "dbms_scheduler", "dbms_sql", "information_schema", "kdb_schedule",
                "perf", "pg_bitmapindex", "pg_catalog", "pg_temp_1", "pg_toast", "pg_toast_temp_1",
                "src_restrict", "sys", "sys_catalog", "sys_hm", "sysaudit", "sysmac", "wmsys", "xlog_record_read");
        specs.add(prefix("KINGBASE", KIND_SCHEMA, "pg_"));
        specs.add(prefix("KINGBASE", KIND_SCHEMA, "sys_"));

        addExact(specs, "OPENGAUSS", KIND_SCHEMA,
                "blockchain", "coverage", "cstore", "db4ai", "dbe_perf",
                "dbe_pldebugger", "dbe_pldeveloper", "dbe_sql_util", "pkg_service",
                "snapshot", "sqladvisor", "xmltype");
        addExact(specs, "GBASE 8C", KIND_SCHEMA,
                "blockchain", "coverage", "cstore", "db4ai", "dbe_perf",
                "dbe_pldebugger", "dbe_pldeveloper", "dbe_sql_util", "pkg_service",
                "snapshot", "sqladvisor", "xmltype",
                "compat_tools", "dbms_alert", "dbms_application_info", "dbms_assert", "dbms_debug",
                "dbms_job", "dbms_lob", "dbms_lock", "dbms_metadata", "dbms_obfuscation_toolkit",
                "dbms_output", "dbms_pipe", "dbms_random", "dbms_rls", "dbms_rowid", "dbms_snapshot",
                "dbms_sql", "dbms_stats", "dbms_utility", "dbms_xmldom", "dbms_xmlparser", "plunit",
                "plvchr", "plvdate", "plvlex", "plvstr", "plvsubst", "utl_encode", "utl_file",
                "utl_i18n", "utl_match", "utl_raw", "utl_smtp", "utl_tcp", "utl_url", "wmsys");

        addExact(specs, "DB2", KIND_SCHEMA,
                "NULLID", "SQLJ", "SYSCAT", "SYSFUN", "SYSIBM", "SYSIBMADM",
                "SYSIBMINTERNAL", "SYSIBMTS", "SYSPROC", "SYSPUBLIC", "SYSSTAT", "SYSTOOLS");

        // SQLSERVER 库列表不排除任何库；默认排除固定角色同名模式及 sys/information_schema/guest
        addExact(specs, "SQLSERVER", KIND_SCHEMA,
                "db_accessadmin", "db_backupoperator", "db_datareader", "db_datawriter",
                "db_ddladmin", "db_denydatareader", "db_denydatawriter", "db_owner",
                "db_securityadmin", "sys", "information_schema", "guest");
        return List.copyOf(specs);
    }

    private static Map<String, List<Spec>> indexByDbType(List<Spec> specs) {
        Map<String, List<Spec>> map = new LinkedHashMap<>();
        for (Spec spec : specs) {
            map.computeIfAbsent(spec.dbType(), k -> new ArrayList<>()).add(spec);
        }
        return Map.copyOf(map);
    }

    private static List<ExclusionRule> buildDisplayRules(List<Spec> specs) {
        List<ExclusionRule> rules = new ArrayList<>();
        for (Spec spec : specs) {
            rules.add(new ExclusionRule(spec.dbType(), spec.kind(), spec.display()));
        }
        return List.copyOf(rules);
    }
}
