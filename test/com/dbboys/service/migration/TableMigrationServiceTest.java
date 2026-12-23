package com.dbboys.service.migration;

import com.dbboys.service.migration.type.CharacterLengthDefaults;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class TableMigrationServiceTest {

    @Test
    public void rawParameterDetectionUsesDriverTypeName() {
        Assert.assertTrue(TableMigrationService.isRawParameterType("raw"),
                "GBase RAW parameter");
        Assert.assertTrue(TableMigrationService.isRawParameterType("RAW(16)"),
                "RAW with length");
        Assert.assertFalse(TableMigrationService.isRawParameterType("VARBINARY"),
                "VARBINARY keeps byte binding");
        Assert.assertFalse(TableMigrationService.isRawParameterType(null),
                "missing metadata keeps byte binding");
    }

    @Test
    public void bytesConvertToUppercaseHexForRawBinding() {
        Assert.assertEquals("01020304",
                TableMigrationService.toHex(new byte[]{0x01, 0x02, 0x03, 0x04}),
                "RAW binding uses hex text");
        Assert.assertEquals("ABCDEF",
                TableMigrationService.toHex(new byte[]{(byte) 0xAB, (byte) 0xCD, (byte) 0xEF}),
                "hex digits are uppercase");
    }

    @Test
    public void viewsAreOrderedAfterTheirReferencedViews() {
        java.util.List<String> names = java.util.List.of("v_outer", "v_base", "v_mid");
        java.util.List<String> scripts = java.util.List.of(
                "CREATE VIEW v_outer AS SELECT * FROM v_mid",
                "CREATE VIEW v_base AS SELECT 1 id FROM dual",
                "CREATE VIEW v_mid AS SELECT * FROM v_base WHERE id IN ('v_outer')");

        Assert.assertEquals(java.util.List.of(1, 2, 0),
                TableMigrationService.orderViewDependencyOrder(names, scripts),
                "v_base then v_mid then v_outer regardless of input order");
    }

    @Test
    public void cyclicViewReferencesStillProduceCompleteOrder() {
        java.util.List<Integer> order = TableMigrationService.orderViewDependencyOrder(
                java.util.List.of("v_a", "v_b"),
                java.util.List.of("select * from v_b", "select * from v_a"));
        Assert.assertEquals(2, order.size(), "cycle keeps every view");
        Assert.assertTrue(order.containsAll(java.util.List.of(0, 1)), "all positions present");
    }

    @Test
    public void defaultTableMappingUsedOnlyWhenGbaseTableModeDiffersFromConnection() {
        Assert.assertTrue(TableMigrationService.shouldUseDefaultTableMapping(
                "GBASE 8S", "MYSQL", "ORACLE"), "MySQL table in Oracle session uses default MySQL mapping");
        Assert.assertTrue(TableMigrationService.shouldUseDefaultTableMapping(
                "gbase 8s", "ORACLE", "MYSQL"), "case-insensitive product match");
        Assert.assertTrue(!TableMigrationService.shouldUseDefaultTableMapping(
                "GBASE 8S", "ORACLE", "oracle"), "same mode keeps user mapping settings");
        Assert.assertTrue(!TableMigrationService.shouldUseDefaultTableMapping(
                "GBASE 8C", "ORACLE", "MYSQL"), "only GBase 8s table flags apply");
        Assert.assertTrue(!TableMigrationService.shouldUseDefaultTableMapping(
                "GBASE 8S", null, "ORACLE"), "unknown table mode falls back to normal config");
    }

    @Test
    public void mysqlTableDefaultMappingProducesValidOracleTypesWithoutUserMap() {
        com.dbboys.model.ColumnsInfo v = new com.dbboys.model.ColumnsInfo();
        v.setColName("name");
        v.setColType("VARCHAR");
        v.setTypeP(128);
        com.dbboys.model.ColumnsInfo big = new com.dbboys.model.ColumnsInfo();
        big.setColName("big_text");
        big.setColType("VARCHAR2");
        big.setTypeP(65535);
        java.util.List<String> warnings = new java.util.ArrayList<>();
        java.util.List<com.dbboys.model.ColumnsInfo> cols = java.util.List.of(v, big);
        CharacterLengthDefaults.Values defaults = CharacterLengthDefaults.forTarget("ORACLE", false);
        java.util.Map<String, String> overrides =
                com.dbboys.service.migration.type.TypeMapper.applyCharacterLengthChange(
                        "MYSQL", cols, "N/A",
                        defaults.charMaxLength(), defaults.charOverflowType(), defaults.charIncludeLength(),
                        defaults.varcharMaxLength(), defaults.varcharOverflowType(), defaults.varcharIncludeLength());

        String sql = com.dbboys.service.migration.type.TypeMapper.buildCreateTableScript(
                "MYSQL", "ORACLE", "t_mysql_table", cols, null, null,
                warnings, java.util.Map.of(), false, true, java.util.List.of(),
                "GBASE 8S", "ORACLE", false, java.util.Set.of(), overrides);

        Assert.assertContains(sql, "\"NAME\" VARCHAR2(128)",
                "MySQL-mode VARCHAR maps by default rule with its length");
        Assert.assertContains(sql, "\"BIG_TEXT\" CLOB",
                "MySQL-mode oversized VARCHAR2 maps by default rule to CLOB");
    }

    @Test
    public void oracleNamedPlSqlKeepsFinalEndSemicolon() {
        String input = "create function f return number as begin return 1; end\n/";
        String normalized = TableMigrationService.normalizePlSqlBlockTerminator(input);
        Assert.assertTrue(normalized.endsWith("end;"), "PL/SQL block ends with END;");
        Assert.assertTrue(!normalized.endsWith("/"), "SQL*Plus slash not sent to JDBC");
        Assert.assertEquals(normalized,
                TableMigrationService.normalizePlSqlBlockTerminator(normalized),
                "already terminated PL/SQL is unchanged");
    }

    @Test
    public void queueAndJobKindsMapToDdlAndMetadataKinds() {
        Assert.assertEquals(com.dbboys.service.ddl.ObjectDdlService.ObjectKind.QUEUE,
                com.dbboys.service.ddl.ObjectDdlService.plainKindOf(
                        com.dbboys.model.MigrationObjectRef.Kind.QUEUE),
                "QUEUE maps to QUEUE object DDL");
        Assert.assertEquals(com.dbboys.service.ddl.ObjectDdlService.ObjectKind.SCHEDULER_JOB,
                com.dbboys.service.ddl.ObjectDdlService.plainKindOf(
                        com.dbboys.model.MigrationObjectRef.Kind.JOB),
                "JOB maps to SCHEDULER_JOB object DDL");
        Assert.assertEquals(com.dbboys.model.MetadataObjectKind.QUEUE,
                com.dbboys.model.MetadataObjectKind.valueOf(
                        com.dbboys.model.MigrationObjectRef.Kind.QUEUE.name()),
                "QUEUE enum name matches MetadataObjectKind");
        Assert.assertEquals(com.dbboys.model.MetadataObjectKind.JOB,
                com.dbboys.model.MetadataObjectKind.valueOf(
                        com.dbboys.model.MigrationObjectRef.Kind.JOB.name()),
                "JOB enum name matches MetadataObjectKind");
    }
}
