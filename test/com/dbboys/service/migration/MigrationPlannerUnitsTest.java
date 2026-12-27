package com.dbboys.service.migration;

import com.dbboys.core.SqlParser;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.Index;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.TableConstraint;
import com.dbboys.service.ddl.SqlScriptRunner;
import com.dbboys.service.migration.TableMigrationService.MigrationRequest;
import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.PreparedStatement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MigrationPlannerUnitsTest {

    private static ColumnsInfo col(String name, String type) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName(name);
        c.setColType(type);
        c.setIsNullable(true);
        return c;
    }

    @Test
    public void indexPlannerSharesDedupPkOverlapLobSkipAndMysqlTextPrefix() throws Exception {
        Index txtIdx = new Index("idx_txt");
        txtIdx.setCols("t_text");
        IndexDdlPlanner.TableIndexMeta meta = new IndexDdlPlanner.TableIndexMeta(
                List.of(col("id", "INT"), col("t_text", "TEXT"), col("t_clob", "CLOB")),
                List.of("id"), List.of(new TableConstraint("uq_c", List.of("t_text"), "UNIQUE (t_text)")));
        Set<String> tracker = new HashSet<>();

        String mysqlDdl = IndexDdlPlanner.buildIndexStatement(
                txtIdx, "idx_txt", "t1", "t1", "t_text", "MYSQL", false,
                "MYSQL", "MYSQL", "MYSQL", meta, tracker);
        // TEXT column covered by UNIQUE (t_text) constraint -> overlap skip
        Assert.assertEquals("", mysqlDdl, "index overlapping UNIQUE constraint is skipped");

        IndexDdlPlanner.TableIndexMeta plainMeta = new IndexDdlPlanner.TableIndexMeta(
                List.of(col("id", "INT"), col("t_text", "TEXT"), col("t_clob", "CLOB")),
                List.of("id"), List.of());
        Set<String> plainTracker = new HashSet<>();
        String mysqlTextDdl = IndexDdlPlanner.buildIndexStatement(
                txtIdx, "idx_txt", "t1", "t1", "t_text", "MYSQL", false,
                "MYSQL", "MYSQL", "MYSQL", plainMeta, plainTracker);
        Assert.assertContains(mysqlTextDdl, "(191)", "MySQL TEXT index gets shared (191) prefix");
        Assert.assertEquals("", IndexDdlPlanner.buildIndexStatement(
                txtIdx, "idx_txt", "t1", "t1", "t_text", "MYSQL", false,
                "MYSQL", "MYSQL", "MYSQL", plainMeta, plainTracker),
                "second identical column-set index deduped by shared tracker");

        Index pkIdx = new Index("idx_id");
        pkIdx.setCols("id");
        Assert.assertEquals("", IndexDdlPlanner.buildIndexStatement(
                pkIdx, "idx_id", "t1", "t1", "id", "MYSQL", false,
                "MYSQL", "MYSQL", "MYSQL", plainMeta, new HashSet<>()),
                "index on PK column set skipped by shared planner");

        Index clobIdx = new Index("idx_clob");
        clobIdx.setCols("t_clob");
        Assert.assertEquals("", IndexDdlPlanner.buildIndexStatement(
                clobIdx, "idx_clob", "t1", "t1", "t_clob", "ORACLE", false,
                "ORACLE", "ORACLE", "ORACLE", plainMeta, new HashSet<>()),
                "CLOB index skipped on Oracle target");
        Assert.assertTrue(!IndexDdlPlanner.buildIndexStatement(
                clobIdx, "idx_clob", "t1", "t1", "t_clob", "POSTGRESQL", false,
                "POSTGRESQL", "POSTGRESQL", "POSTGRESQL", plainMeta, new HashSet<>()).isEmpty(),
                "same column not skipped on PostgreSQL target");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void rowBinderBindsRawHexBooleanAndPostgresJsonNull() throws Exception {
        List<String> calls = new ArrayList<>();
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getName().startsWith("set")) {
                calls.add(method.getName() + ":" + (args.length > 1 ? args[1] : "") + (args.length > 2 ? ":" + args[2] : ""));
            }
            if (method.getReturnType() == boolean.class) return false;
            return null;
        };
        PreparedStatement ps = (PreparedStatement) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[]{PreparedStatement.class}, handler);

        MigrationRowBinder.bind(ps, 1, new byte[]{0x62, 0x69},
                new MigrationRowBinder.ColumnBinding(TypeMapper.GenericType.BINARY, TypeMapper.GenericType.BINARY, true),
                false, false);
        MigrationRowBinder.bind(ps, 2, "t",
                new MigrationRowBinder.ColumnBinding(TypeMapper.GenericType.BOOLEAN, TypeMapper.GenericType.BOOLEAN, false),
                false, false);
        MigrationRowBinder.bind(ps, 3, null,
                new MigrationRowBinder.ColumnBinding(TypeMapper.GenericType.JSON, TypeMapper.GenericType.JSON, false),
                true, false);

        Assert.assertTrue(calls.contains("setString:6269"), "rawHex binding sends hex string: " + calls);
        Assert.assertTrue(calls.contains("setBoolean:true"), "string 't' bound as boolean true: " + calls);
        Assert.assertTrue(calls.contains("setNull:" + Types.OTHER), "PG JSON null bound as Types.OTHER: " + calls);
    }

    @Test
    public void rowBinderConvertsIntervalFormatsAndPadsTimeStrings() throws Exception {
        Assert.assertEquals(1, MigrationRowBinder.intervalStyleForParameter("INTERVAL YEAR TO MONTH", 1111),
                "DM interval parameter uses literal style");
        Assert.assertEquals(2, MigrationRowBinder.intervalStyleForParameter("INTERVALYM", -103),
                "Oracle interval parameter uses bare style");
        Assert.assertEquals(2, MigrationRowBinder.intervalStyleForParameter("yminterval", 1111),
                "Kingbase interval parameter uses bare style");
        Assert.assertEquals(0, MigrationRowBinder.intervalStyleForParameter("VARCHAR2", 12),
                "non-interval parameter keeps default binding");

        Assert.assertEquals("INTERVAL '2-6' YEAR TO MONTH",
                MigrationRowBinder.convertIntervalText("2-6", true), "Oracle YM text to DM literal");
        Assert.assertEquals("INTERVAL '-3 04:05:06.789' DAY TO SECOND(3)",
                MigrationRowBinder.convertIntervalText("-3 4:5:6.789", true, 3),
                "Oracle DS text padded to DM literal with target SECOND scale");
        Assert.assertEquals("02-06",
                MigrationRowBinder.convertIntervalText("INTERVAL '02-06' YEAR(2) TO MONTH", false),
                "DM YM literal to bare interval text");
        Assert.assertEquals("-01-11",
                MigrationRowBinder.convertIntervalText("INTERVAL -'01-11' YEAR(2) TO MONTH", false),
                "DM negative sign outside quote converted to bare signed body");
        Assert.assertEquals("01 02:03:04.500000",
                MigrationRowBinder.convertIntervalText("INTERVAL '01 02:03:04.500000' DAY(2) TO SECOND(6)", false),
                "DM DS literal to bare interval text");

        List<String> calls = new ArrayList<>();
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getName().startsWith("set")) {
                calls.add(method.getName() + ":" + (args.length > 1 ? args[1] : ""));
            }
            if (method.getReturnType() == boolean.class) return false;
            return null;
        };
        PreparedStatement ps = (PreparedStatement) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[]{PreparedStatement.class}, handler);
        MigrationRowBinder.bind(ps, 1, "INTERVAL '2-06' YEAR(2) TO MONTH",
                new MigrationRowBinder.ColumnBinding(TypeMapper.GenericType.OTHER, TypeMapper.GenericType.OTHER, false, 2),
                false, false);
        MigrationRowBinder.bind(ps, 2, java.sql.Time.valueOf("08:30:00"),
                new MigrationRowBinder.ColumnBinding(TypeMapper.GenericType.TIME, TypeMapper.GenericType.VARCHAR, false),
                false, false);
        Assert.assertTrue(calls.contains("setString:2-06"), "bare interval bound via setString: " + calls);
        Assert.assertTrue(calls.contains("setString:08:30:00"), "TIME to varchar keeps HH:mm:ss seconds: " + calls);
    }

    @Test
    public void dialectContextAndObjectPlannerComputeOnceAndSharePhaseOrder() {
        Connect target = new Connect();
        target.setDbtype("GBASE 8S");
        MigrationRequest req = new MigrationRequest(null, target, null, null, List.of(),
                false, true, false, false, 1, 1, Map.of(), Map.of(), Set.of());
        MigrationDialectContext dialect = MigrationDialectContext.create(req, "MYSQL");
        Assert.assertTrue(dialect.gbaseMysqlSqlMode, "GBase 8S + MYSQL semantic type marked gbaseMysqlSqlMode");
        Assert.assertEquals("GBASE8S_MYSQL", dialect.fkDialectTag, "fk dialect tag derived once");
        Assert.assertTrue(dialect.unquotedTargetIdentifiers, "GBase 8S unquoted target identifiers flag set");

        MigrationObjectRef typeRef = new MigrationObjectRef(null, null, MigrationObjectRef.Kind.TYPE, "t", null);
        MigrationObjectRef tableRef = new MigrationObjectRef(null, null, MigrationObjectRef.Kind.TABLE, "a", null);
        MigrationObjectRef idxRef = new MigrationObjectRef(null, null, MigrationObjectRef.Kind.INDEX, "i", null);
        MigrationObjectRef viewRef = new MigrationObjectRef(null, null, MigrationObjectRef.Kind.VIEW, "v", null);
        List<MigrationObjectRef> ordered = MigrationObjectPlanner.orderRefsByPhase(List.of(viewRef, idxRef, tableRef, typeRef));
        Assert.assertEquals(MigrationObjectRef.Kind.TYPE, ordered.get(0).kind(), "TYPE first");
        Assert.assertEquals(MigrationObjectRef.Kind.TABLE, ordered.get(1).kind(), "TABLE second");
        Assert.assertEquals(MigrationObjectRef.Kind.INDEX, ordered.get(2).kind(), "INDEX third");
        Assert.assertEquals(MigrationObjectRef.Kind.VIEW, ordered.get(3).kind(), "VIEW last");
    }

    @Test
    public void sqlScriptRunnerRunsExecutableStatementsInOrder() throws Exception {
        SqlParser parser = new com.dbboys.core.DefaultSqlParser();
        List<String> executed = new ArrayList<>();
        SqlScriptRunner.run("CREATE TABLE t_sql_a (id INT); INSERT INTO t_sql_a VALUES (1);",
                parser, executed::add);
        Assert.assertEquals(2, executed.size(), "two executable statements run in order");
        Assert.assertTrue(executed.get(0).startsWith("CREATE TABLE"), "first statement is CREATE: " + executed);
        Assert.assertTrue(executed.get(1).startsWith("INSERT"), "second statement is INSERT: " + executed);
    }

}
