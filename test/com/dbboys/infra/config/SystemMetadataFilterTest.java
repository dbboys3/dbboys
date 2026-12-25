package com.dbboys.infra.config;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;
import java.util.Set;

public class SystemMetadataFilterTest {

    @Test
    public void openGaussFamilyExcludesOnlyExplicitList() {
        List<String> excluded = List.of(
                "blockchain", "coverage", "cstore", "db4ai", "dbe_perf",
                "dbe_pldebugger", "dbe_pldeveloper", "dbe_sql_util", "pkg_service",
                "snapshot", "sqladvisor", "xmltype");
        for (String dbType : List.of("OPENGAUSS", "GBASE 8C", "opengauss")) {
            for (String name : excluded) {
                Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault(dbType, name),
                        dbType + " should exclude " + name);
            }
            for (String retained : List.of("information_schema", "pg_catalog", "pg_toast", "public")) {
                Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault(dbType, retained),
                        dbType + " should not exclude " + retained);
            }
        }
    }

    @Test
    public void gbase8cExcludesAdditionalSystemSchemasButOpenGaussDoesNot() {
        String[] extra = {
                "compat_tools", "dbms_alert", "dbms_application_info", "dbms_assert", "dbms_debug",
                "dbms_job", "dbms_lob", "dbms_lock", "dbms_metadata", "dbms_obfuscation_toolkit",
                "dbms_output", "dbms_pipe", "dbms_random", "dbms_rls", "dbms_rowid", "dbms_snapshot",
                "dbms_sql", "dbms_stats", "dbms_utility", "dbms_xmldom", "dbms_xmlparser", "plunit",
                "plvchr", "plvdate", "plvlex", "plvstr", "plvsubst", "utl_encode", "utl_file",
                "utl_i18n", "utl_match", "utl_raw", "utl_smtp", "utl_tcp", "utl_url", "wmsys"};
        for (String name : extra) {
            Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("GBASE 8C", name),
                    "GBase 8c should exclude " + name);
            Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("OPENGAUSS", name),
                    "openGauss should not be affected by GBase 8c-only exclusion " + name);
        }
    }

    @Test
    public void kingbaseAndOracleRulesMatchKnownDefaultLists() {
        Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("KINGBASE", "sys_catalog"), "kingbase sys_catalog excluded");
        Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("KINGBASE", "pg_temp_2"), "kingbase pg_ prefix excluded");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("KINGBASE", "public"), "kingbase public retained");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("KINGBASE", "test"), "kingbase test schema retained");

        Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("ORACLE", "anonymous"), "oracle anonymous excluded case-insensitively");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("ORACLE", "SYS"), "oracle SYS stays shown");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("DAMENG", "SYS"), "dameng SYS stays shown");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("MYSQL", "app_db"), "mysql app_db retained");

        Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("DB2", "SYSCAT"), "db2 SYSCAT excluded");
        Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("DB2", "SYSTOOLS"), "db2 SYSTOOLS excluded");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("DB2", "SYSUSER"), "db2 custom SYS-prefixed schema not excluded");

        Set<String> oracleSqlNames = SystemMetadataFilter.excludedExactNames("ORACLE");
        Assert.assertTrue(oracleSqlNames.contains("ANONYMOUS"), "oracle SQL excluded set contains ANONYMOUS");
        Assert.assertFalse(oracleSqlNames.contains("SYS"), "oracle SQL excluded set omits SYS");
    }

    @Test
    public void displayRulesCoverEveryConfiguredRuleType() {
        List<SystemMetadataFilter.ExclusionRule> rules = SystemMetadataFilter.exclusionRules();
        Assert.assertFalse(rules.isEmpty(), "default exclusions listed for display");
        for (String dbType : List.of("ORACLE", "KINGBASE", "OPENGAUSS", "GBASE 8C",
                "DB2", "SQLSERVER")) {
            Assert.assertTrue(rules.stream().anyMatch(r -> r.dbType().equals(dbType)),
                    "display rules include " + dbType);
        }
        for (SystemMetadataFilter.ExclusionRule rule : rules) {
            Assert.assertTrue(rule.dbType() != null && !rule.dbType().isBlank(), "rule dbType non-blank");
            Assert.assertTrue(rule.pattern() != null && !rule.pattern().isBlank(), "rule pattern non-blank");
            String sample = rule.pattern().endsWith("*")
                    ? rule.pattern().substring(0, rule.pattern().length() - 1) + "sample_value"
                    : rule.pattern();
            Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault(rule.dbType(), sample),
                    "display rule must match exclusion predicate: " + rule);
        }
    }
}
