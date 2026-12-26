package com.dbboys.infra.config;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;
import java.util.Set;

public class SystemMetadataFilterTest {

    private static final String SCHEMA = SystemMetadataFilter.KIND_SCHEMA;
    private static final String DATABASE = SystemMetadataFilter.KIND_DATABASE;

    @Test
    public void openGaussFamilyExcludesOnlyExplicitList() {
        List<String> excluded = List.of(
                "blockchain", "coverage", "cstore", "db4ai", "dbe_perf",
                "dbe_pldebugger", "dbe_pldeveloper", "dbe_sql_util", "pkg_service",
                "snapshot", "sqladvisor", "xmltype");
        for (String dbType : List.of("OPENGAUSS", "GBASE 8C", "opengauss")) {
            for (String name : excluded) {
                Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault(dbType, SCHEMA, name),
                        dbType + " should exclude schema " + name);
            }
            for (String retained : List.of("information_schema", "pg_catalog", "pg_toast", "public")) {
                Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault(dbType, SCHEMA, retained),
                        dbType + " should not exclude schema " + retained);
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
            Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("GBASE 8C", SCHEMA, name),
                    "GBase 8c should exclude " + name);
            Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("OPENGAUSS", SCHEMA, name),
                    "openGauss should not be affected by GBase 8c-only exclusion " + name);
        }
    }

    @Test
    public void kingbaseAndOracleRulesMatchKnownDefaultLists() {
        Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("KINGBASE", SCHEMA, "sys_catalog"), "kingbase sys_catalog excluded");
        Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("KINGBASE", SCHEMA, "pg_temp_2"), "kingbase pg_ prefix excluded");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("KINGBASE", SCHEMA, "public"), "kingbase public retained");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("KINGBASE", SCHEMA, "test"), "kingbase test schema retained");

        Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("ORACLE", SCHEMA, "anonymous"), "oracle anonymous excluded case-insensitively");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("ORACLE", SCHEMA, "SYS"), "oracle SYS stays shown");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("DAMENG", SCHEMA, "SYS"), "dameng SYS stays shown");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("MYSQL", SCHEMA, "app_db"), "mysql app_db retained");

        Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("DB2", SCHEMA, "SYSCAT"), "db2 SYSCAT excluded");
        Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("DB2", SCHEMA, "SYSTOOLS"), "db2 SYSTOOLS excluded");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("DB2", SCHEMA, "SYSUSER"), "db2 custom SYS-prefixed schema not excluded");

        Set<String> oracleSqlNames = SystemMetadataFilter.excludedExactNames("ORACLE", SCHEMA);
        Assert.assertTrue(oracleSqlNames.contains("ANONYMOUS"), "oracle SQL excluded set contains ANONYMOUS");
        Assert.assertFalse(oracleSqlNames.contains("SYS"), "oracle SQL excluded set omits SYS");
    }

    @Test
    public void schemaRulesNeverExcludeDatabaseKind() {
        for (String db : List.of("db_owner", "sys", "guest", "information_schema",
                "master", "model", "msdb", "tempdb", "mydb")) {
            Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("SQLSERVER", DATABASE, db),
                    "database kind must not match schema rules: " + db);
            Assert.assertTrue(SystemMetadataFilter.shouldInclude("SQLSERVER", DATABASE, db),
                    "database kind should always include unlisted db: " + db);
        }
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("ORACLE", DATABASE, "ANONYMOUS"),
                "oracle schema rule must not exclude database kind");
        Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("KINGBASE", DATABASE, "pg_catalog"),
                "kingbase schema rule must not exclude database kind");
        Assert.assertTrue(SystemMetadataFilter.excludedExactNames("ORACLE", DATABASE).isEmpty(),
                "excludedExactNames respects kind");
    }

    @Test
    public void sqlserverExcludesRoleAndBuiltinSchemasOnlyByDefault() {
        for (String db : List.of("master", "model", "msdb", "tempdb", "mydb", "testdb")) {
            Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("SQLSERVER", DATABASE, db),
                    "SQLSERVER database must not be excluded: " + db);
            Assert.assertTrue(SystemMetadataFilter.shouldInclude("SQLSERVER", DATABASE, db),
                    "SQLSERVER shouldInclude true for database: " + db);
        }
        List<String> excludedSchemas = List.of(
                "db_accessadmin", "db_backupoperator", "db_datareader", "db_datawriter",
                "db_ddladmin", "db_denydatareader", "db_denydatawriter", "db_owner",
                "db_securityadmin", "sys", "information_schema", "guest");
        for (String schema : excludedSchemas) {
            Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("SQLSERVER", SCHEMA, schema),
                    "SQLSERVER schema must be excluded by default: " + schema);
            Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault("SQLSERVER", SCHEMA, schema.toUpperCase()),
                    "SQLSERVER schema exclusion case-insensitive: " + schema);
            Assert.assertEquals(SystemMetadataFilter.isShowSystemMetadata(),
                    SystemMetadataFilter.shouldInclude("SQLSERVER", SCHEMA, schema),
                    "SQLSERVER schema inclusion follows show-system toggle: " + schema);
        }
        for (String retained : List.of("dbo", "public", "my_schema")) {
            Assert.assertFalse(SystemMetadataFilter.isExcludedByDefault("SQLSERVER", SCHEMA, retained),
                    "non-listed schema must be retained: " + retained);
        }
        for (SystemMetadataFilter.ExclusionRule rule : SystemMetadataFilter.exclusionRules()) {
            if (rule.dbType().equals("SQLSERVER")) {
                Assert.assertEquals(SCHEMA, rule.kind(),
                        "SQLSERVER exclusion rules only cover schemas, not databases");
            }
        }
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
            Assert.assertTrue(SystemMetadataFilter.isExcludedByDefault(rule.dbType(), rule.kind(), sample),
                    "display rule must match exclusion predicate: " + rule);
        }
    }
}
