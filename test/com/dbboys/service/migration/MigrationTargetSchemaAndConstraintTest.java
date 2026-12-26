package com.dbboys.service.migration;

import com.dbboys.dialect.sqlserver.SqlserverDialect;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.TableConstraint;
import com.dbboys.service.migration.TableMigrationService.MigrationContext;
import com.dbboys.service.migration.TableMigrationService.MigrationRequest;
import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MigrationTargetSchemaAndConstraintTest {

    private static ColumnsInfo col(String name, String type, int typeP, boolean nullable) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName(name);
        c.setColType(type);
        c.setTypeP(typeP);
        c.setColLength(typeP);
        c.setTypeS(0);
        c.setIsNullable(nullable);
        return c;
    }

    private static MigrationContext sqlserverContext(String targetSchema) {
        Connect source = new Connect();
        source.setDbtype("ORACLE");
        source.setCatalog("ORCL");
        source.setSessionCatalog("TESTUSER");
        Connect target = new Connect();
        target.setDbtype("SQLSERVER");
        target.setCatalog("testdb");
        MigrationRequest req = new MigrationRequest(
                source, target, "testdb", targetSchema, List.of(),
                true, true, true, false, 1, 1, Map.of(), Map.of(), 500, "N/A",
                "", "", true, "", "", true, false, Set.of(), Set.of(), false, false);
        MigrationContext ctx = new MigrationContext();
        ctx.request = req;
        ctx.targetPlatform = new SqlserverDialect();
        ctx.dialect = MigrationDialectContext.create(req, "SQLSERVER");
        return ctx;
    }

    @Test
    public void sqlserverGeneratedColumnUsesComputedColumnSyntaxAndConstraintsRewritten() {
        ColumnsInfo a = col("T_A", "INT", 0, false);
        ColumnsInfo sum = col("T_SUM", "BIGINT", 0, true);
        sum.setGenerationExpression("T_A+100");
        sum.setGenerationStorage("VIRTUAL");
        ColumnsInfo up = col("UPPER_NAME", "VARCHAR", 32, true);
        up.setGenerationExpression("UPPER(NAME)");
        up.setGenerationStorage("STORED");
        List<TableConstraint> constraints = List.of(
                new TableConstraint("CK_1", List.of(), "CHECK (`T_A` between 6 and 100)"),
                new TableConstraint("CK_2", List.of(), "CHECK (\"T_A\" >= 0)"));

        String sql = TypeMapper.buildCreateTableScript("MYSQL", "SQLSERVER", "T1",
                List.of(a, sum, up), List.of(), null, new ArrayList<>(), Map.of(),
                false, false, constraints, "MYSQL", "SQLSERVER");

        Assert.assertTrue(sql.contains("[T_SUM] AS (T_A+100)"), "computed col without type: " + sql);
        Assert.assertTrue(sql.contains("[UPPER_NAME] AS (UPPER(NAME)) PERSISTED"), "stored computed col: " + sql);
        Assert.assertFalse(sql.contains("GENERATED ALWAYS"), "no MySQL GENERATED ALWAYS on SQLServer: " + sql);
        Assert.assertFalse(sql.contains("VIRTUAL"), "no VIRTUAL keyword on SQLServer: " + sql);
        Assert.assertFalse(sql.contains("`"), "no backtick in SQLServer constraints: " + sql);
        Assert.assertTrue(sql.contains("CHECK ([T_A] between 6 and 100)"), "check 1 bracketed: " + sql);
        Assert.assertTrue(sql.contains("CHECK ([T_A] >= 0)"), "check 2 bracketed: " + sql);
    }

    @Test
    public void db2NullableUniqueBecomesUniqueIndexAndDecimalWithoutPrecisionUses31() {
        ColumnsInfo code = col("code", "VARCHAR", 30, true);
        ColumnsInfo nc = col("nc", "VARCHAR", 20, false);
        ColumnsInfo amount = col("amount", "NUMBER", 0, true);
        List<TableConstraint> constraints = List.of(
                new TableConstraint("UK_CODE", List.of("code"), "UNIQUE (`code`)"),
                new TableConstraint("UK_NC", List.of("nc"), "UNIQUE (`nc`)"));

        String sql = TypeMapper.buildCreateTableScript("MYSQL", "DB2", "test_check",
                List.of(code, nc, amount), List.of(), null, new ArrayList<>(), Map.of(),
                false, false, constraints, "MYSQL", "DB2");

        Assert.assertTrue(sql.contains("DECIMAL(31,0)"), "DB2 unconstrained NUMBER uses DECIMAL(31,0): " + sql);
        String createBody = sql.substring(0, sql.indexOf(';'));
        Assert.assertFalse(createBody.contains("UNIQUE (CODE)"), "nullable unique not inline on DB2: " + sql);
        Assert.assertTrue(createBody.contains("UNIQUE (NC)"), "not-null unique stays inline: " + sql);
        Assert.assertTrue(sql.contains("CREATE UNIQUE INDEX UK_CODE ON test_check (CODE)"),
                "nullable unique emitted as CREATE UNIQUE INDEX: " + sql);
    }

    @Test
    public void sqlserverTargetSchemaQualifiesBareDdlAndDropNames() {
        MigrationContext ctx = sqlserverContext("rt_o2ss");
        MigrationObjectRef tableRef = new MigrationObjectRef("testdb", "TESTUSER",
                MigrationObjectRef.Kind.TABLE, "TEST_ALL_TYPE");

        String ddl = "CREATE TABLE TEST_ALL_TYPE (\n  A INT\n)";
        String rewritten = MigrationDdlPlanner.rewriteMigrationSchemaQualifiers(ctx, tableRef, ddl);
        Assert.assertTrue(rewritten.contains("CREATE TABLE [rt_o2ss].TEST_ALL_TYPE"), "table qualified: " + rewritten);

        String alreadyQualified = "CREATE TABLE [dbo].[KEEP_ME] (A INT)";
        String kept = MigrationDdlPlanner.rewriteMigrationSchemaQualifiers(ctx, tableRef, alreadyQualified);
        Assert.assertTrue(kept.contains("[dbo].[KEEP_ME]"), "already-qualified name kept: " + kept);
        Assert.assertFalse(kept.contains("rt_o2ss"), "no double qualification: " + kept);

        String idxDdl = MigrationDdlPlanner.rewriteMigrationSchemaQualifiers(ctx,
                new MigrationObjectRef("testdb", "TESTUSER", MigrationObjectRef.Kind.INDEX, "IDX_1", null, "TEST_ALL_TYPE"),
                "CREATE INDEX [IDX_1] ON [TEST_ALL_TYPE] (A)");
        Assert.assertTrue(idxDdl.contains("ON [rt_o2ss].[TEST_ALL_TYPE]"), "index ON qualified: " + idxDdl);

        String fkDdl = MigrationDdlPlanner.qualifyBareDdlTableIdentifiers(ctx,
                "ALTER TABLE TEST_PARENT ADD CONSTRAINT FK_1 FOREIGN KEY (A) REFERENCES TEST_ALL_TYPE (A)");
        Assert.assertTrue(fkDdl.contains("ALTER TABLE [rt_o2ss].TEST_PARENT"), "fk host qualified: " + fkDdl);
        Assert.assertTrue(fkDdl.contains("REFERENCES [rt_o2ss].TEST_ALL_TYPE"), "fk ref table qualified: " + fkDdl);

        Assert.assertEquals("[rt_o2ss].TEST_ALL_TYPE",
                MigrationDdlPlanner.qualifyTargetTableReference(ctx, "TEST_ALL_TYPE"),
                "insert/verify table reference qualified");

        String dropTable = MigrationDdlPlanner.buildDropSql(ctx, tableRef);
        Assert.assertEquals("DROP TABLE [rt_o2ss].[TEST_ALL_TYPE]", dropTable, "drop table targets schema");

        String dropIndex = MigrationDdlPlanner.buildDropSql(ctx,
                new MigrationObjectRef("testdb", "TESTUSER", MigrationObjectRef.Kind.INDEX, "IDX_1", null, "TEST_ALL_TYPE"));
        Assert.assertEquals("DROP INDEX [IDX_1] ON [rt_o2ss].[TEST_ALL_TYPE]", dropIndex, "drop index targets schema table");
    }

    @Test
    public void mysqlTargetPreservesDatetimeFractionalScaleAndSqlserverDefaultsNormalized() {
        ColumnsInfo ts = col("T_TS", "TIMESTAMP", 0, true);
        ts.setTypeS(6);
        ColumnsInfo date0 = col("T_D0", "TIMESTAMP", 0, true);
        date0.setTypeS(0);
        String mysqlDdl = TypeMapper.buildCreateTableScript("DB2", "MYSQL", "T_TIME",
                List.of(ts, date0), List.of(), null, new ArrayList<>(), Map.of(),
                false, false, List.of(), "DB2", "MYSQL");
        Assert.assertTrue(mysqlDdl.contains("`T_TS` DATETIME(6)") || mysqlDdl.contains("T_TS DATETIME(6)"),
                "datetime(6) scale preserved: " + mysqlDdl);
        Assert.assertFalse(mysqlDdl.contains("DATETIME(0)"), "scale 0 stays plain DATETIME: " + mysqlDdl);

        ColumnsInfo defCol = col("t_date", "DATETIME2", 0, true);
        defCol.setColDef("(getdate())");
        ColumnsInfo intDef = col("t_int", "INT", 0, true);
        intDef.setColDef("((1000))");
        String ssDdl = TypeMapper.buildCreateTableScript("SQLSERVER", "MYSQL", "test_all_type",
                List.of(defCol, intDef), List.of(), null, new ArrayList<>(), Map.of(),
                false, false, List.of(), "SQLSERVER", "MYSQL");
        Assert.assertFalse(ssDdl.toLowerCase(java.util.Locale.ROOT).contains("getdate"),
                "getdate not leaked to MySQL default: " + ssDdl);
        Assert.assertTrue(ssDdl.contains("CURRENT_TIMESTAMP"), "getdate mapped to CURRENT_TIMESTAMP: " + ssDdl);
        Assert.assertFalse(ssDdl.contains("((1000))"), "redundant default parens stripped: " + ssDdl);
    }

    @Test
    public void mysqlTemporalDefaultMatchesColumnFractionalPrecision() {
        ColumnsInfo ts6 = col("t_date", "TIMESTAMP", 0, true);
        ts6.setTypeS(6);
        ts6.setColDef("CURRENT TIMESTAMP");
        ColumnsInfo ts0 = col("t_ts0", "TIMESTAMP", 0, true);
        ts0.setTypeS(0);
        ts0.setColDef("CURRENT_TIMESTAMP");
        String ddl = TypeMapper.buildCreateTableScript("DB2", "MYSQL", "t_dt",
                List.of(ts6, ts0), List.of(), null, new ArrayList<>(), Map.of(),
                false, false, List.of(), "DB2", "MYSQL");
        Assert.assertTrue(ddl.contains("CURRENT_TIMESTAMP(6)"), "DATETIME(6) default precision matches: " + ddl);
        Assert.assertFalse(ddl.contains("CURRENT_TIMESTAMP(0)"), "no CURRENT_TIMESTAMP(0): " + ddl);
    }

    @Test
    public void charBindingKeepsSpaceOnlyValueNonNull() throws Exception {
        java.util.concurrent.atomic.AtomicReference<String> bound = new java.util.concurrent.atomic.AtomicReference<>();
        java.sql.PreparedStatement ps = (java.sql.PreparedStatement) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{java.sql.PreparedStatement.class},
                (p, m, a) -> {
                    if ("setString".equals(m.getName())) bound.set((String) a[1]);
                    return null;
                });
        MigrationRowBinder.bind(ps, 1, "                                ",
                new MigrationRowBinder.ColumnBinding(TypeMapper.GenericType.CHAR, TypeMapper.GenericType.CHAR, false),
                false, false);
        Assert.assertEquals(" ", bound.get(), "all-space CHAR keeps single space so Oracle does not store NULL");
        MigrationRowBinder.bind(ps, 1, "测试          ",
                new MigrationRowBinder.ColumnBinding(TypeMapper.GenericType.CHAR, TypeMapper.GenericType.CHAR, false),
                false, false);
        Assert.assertEquals("测试", bound.get(), "padded CHAR trailing spaces trimmed");
    }

    @Test
    public void sqlserverReservedKeywordsBracketQuotedInColumnsPkAndForeignKeys() {
        ColumnsInfo c1 = col("desc", "VARCHAR", 50, true);
        ColumnsInfo c2 = col("save", "DECIMAL", 38, true);
        ColumnsInfo c3 = col("merge", "INT", 0, true);
        String sql = TypeMapper.buildCreateTableScript("GBASE 8S", "SQLSERVER", "gl_lockpz",
                List.of(c1, c2, c3), List.of("desc"), null, new ArrayList<>(), Map.of(),
                false, false, List.of(), "GBASE 8S", "SQLSERVER");
        Assert.assertTrue(sql.contains("CREATE TABLE [gl_lockpz]"), "table bracketed: " + sql);
        Assert.assertTrue(sql.contains("[desc] "), "desc bracketed: " + sql);
        Assert.assertTrue(sql.contains("[save] "), "save bracketed: " + sql);
        Assert.assertTrue(sql.contains("[merge] "), "merge bracketed: " + sql);
        Assert.assertTrue(sql.contains("PRIMARY KEY ([desc])"), "pk column bracketed: " + sql);

        com.dbboys.model.ForeignKey fk = new com.dbboys.model.ForeignKey();
        fk.setName("FK_KW");
        fk.setTableName("gl_lock");
        fk.setColumns("desc");
        fk.setRefTableName("bem");
        fk.setRefColumns("save");
        String fkSql = com.dbboys.service.ddl.ForeignKeyDdlBuilder.buildAddForeignKeySql(fk, "SQLSERVER", false);
        Assert.assertTrue(fkSql.contains("ALTER TABLE [gl_lock]"), "fk table bracketed: " + fkSql);
        Assert.assertTrue(fkSql.contains("FOREIGN KEY ([desc])"), "fk cols bracketed: " + fkSql);
        Assert.assertTrue(fkSql.contains("REFERENCES [bem] ([save])"), "fk ref bracketed: " + fkSql);
    }

    @Test
    public void crossDialectInformixDateFunctionDefaultsDroppedOnSqlServer() {
        ColumnsInfo kjnd = col("kjnd", "NCHAR", 4, false);
        kjnd.setColDef("SUBSTR (TO_CHAR (SYSDATE year to second ,'yyyymmdd' ) ,1 ,4 )");
        ColumnsInfo jkrq = col("jkrq", "NVARCHAR", 10, true);
        jkrq.setColDef("TO_CHAR (SYSDATE year to second ,'YYYYMMDD' )");
        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("GBASE 8S", "SQLSERVER", "nt_sftjsk",
                List.of(kjnd, jkrq), List.of(), null, warnings, Map.of(),
                false, false, List.of(), "GBASE 8S", "SQLSERVER");
        Assert.assertFalse(sql.toUpperCase(java.util.Locale.ROOT).contains("SYSDATE"),
                "SYSDATE not emitted in SQLServer DDL: " + sql);
        Assert.assertFalse(sql.toUpperCase(java.util.Locale.ROOT).contains("TO_CHAR"),
                "TO_CHAR not emitted in SQLServer DDL: " + sql);
        Assert.assertEquals(2L, warnings.stream().filter(w -> w.contains("已丢弃默认值")).count(),
                "warnings explain dropped defaults: " + warnings);
    }
}
