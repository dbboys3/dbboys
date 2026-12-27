package com.dbboys.service.migration;

import com.dbboys.model.MigrationTask;
import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.ParameterMetaData;
import java.sql.PreparedStatement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

public class MigrationModeAndParamBindingTest {

    @Test
    public void targetModeIdRoundTripsThroughOptionsAndCopy() {
        MigrationTask task = new MigrationTask("t");
        Assert.assertEquals("", task.getTargetModeId(), "default targetModeId empty");
        task.setTargetModeId("oracle");
        String encoded = task.encodeOptions();
        MigrationTask decoded = new MigrationTask("t2");
        decoded.decodeOptions(encoded);
        Assert.assertEquals("oracle", decoded.getTargetModeId(), "targetModeId survives encode/decode");

        MigrationTask copy = task.copyForPersistence();
        Assert.assertEquals("oracle", copy.getTargetModeId(), "copyForPersistence copies targetModeId");

        MigrationTask legacy = new MigrationTask("legacy");
        legacy.decodeOptions("{\"ddl\":1,\"data\":1}");
        Assert.assertEquals("", legacy.getTargetModeId(), "legacy JSON without targetModeId defaults to empty");
    }

    @Test
    public void binderUsesParameterMetadataBeforePostgresTargetFlag() throws Exception {
        // 1. 参数元数据 jdbcType=Types.BLOB：即使 postgresTarget=false 也用 setBlob
        ColumnBindingProbe p1 = bindWithParamMeta(Types.BLOB, "blob", TypeMapper.GenericType.BLOB, new byte[]{1, 2}, false);
        Assert.assertTrue(p1.calls.stream().anyMatch(c -> c.startsWith("setBlob:")),
                "blobParam uses setBlob regardless of postgresTarget: " + p1.calls);

        // 2a. PG 协议目标且参数类型名 jsonb：用 setObject(Types.OTHER)
        ColumnBindingProbe p2 = bindWithParamMeta(Types.OTHER, "jsonb", TypeMapper.GenericType.JSON, "{\"a\":1}", true);
        Assert.assertTrue(p2.calls.stream().anyMatch(c -> c.startsWith("setObject:") && c.endsWith(":1111")),
                "PG json param bound via setObject OTHER: " + p2.calls);

        // 2b. GBase 8S MySQL 模式等非 PG 目标：即使参数名含 json / jdbcType=OTHER 也不得用 setObject(Types.OTHER)（-79728）
        ColumnBindingProbe g8sJson = bindWithParamMeta(Types.OTHER, "json", TypeMapper.GenericType.JSON, "{\"a\":1}", false);
        Assert.assertTrue(g8sJson.calls.stream().anyMatch(c -> c.startsWith("setString:")),
                "GBase 8S JSON binds via setString to avoid -79728: " + g8sJson.calls);
        Assert.assertTrue(g8sJson.calls.stream().noneMatch(c -> c.startsWith("setObject")),
                "non-PG target must never call setObject(Types.OTHER) for JSON: " + g8sJson.calls);

        // 3. 参数类型名 text（目标列落为文本）：postgresTarget=true 也不用 Types.OTHER
        ColumnBindingProbe p3 = bindWithParamMeta(Types.VARCHAR, "varchar", TypeMapper.GenericType.JSON, "{\"a\":1}", true);
        Assert.assertTrue(p3.calls.stream().anyMatch(c -> c.startsWith("setString:")),
                "non-json text parameter binds via setString: " + p3.calls);
        Assert.assertTrue(p3.calls.stream().noneMatch(c -> c.startsWith("setObject")), "text param must not use setObject OTHER: " + p3.calls);

        // 4. NULL 绑定优先使用参数元数据 jdbcType
        ColumnBindingProbe p4 = bindWithParamMeta(Types.TIMESTAMP, "timestamp", TypeMapper.GenericType.TIMESTAMP, null, false);
        Assert.assertTrue(p4.calls.contains("setNull:" + Types.TIMESTAMP), "null uses parameter jdbcType TIMESTAMP: " + p4.calls);
    }

    private static ColumnBindingProbe bindWithParamMeta(int jdbcType, String typeName,
                                                        TypeMapper.GenericType effective,
                                                        Object value, boolean postgresTarget) throws Exception {
        ParameterMetaData pmd = (ParameterMetaData) Proxy.newProxyInstance(
                MigrationModeAndParamBindingTest.class.getClassLoader(), new Class<?>[]{ParameterMetaData.class},
                (p, m, a) -> {
                    if ("getParameterType".equals(m.getName())) return jdbcType;
                    if ("getParameterTypeName".equals(m.getName())) return typeName;
                    if ("getScale".equals(m.getName())) return 6;
                    return 0;
                });
        MigrationRowBinder.ColumnBinding base = new MigrationRowBinder.ColumnBinding(
                effective, effective, false, 0, -1);
        MigrationRowBinder.ColumnBinding resolved =
                MigrationRowBinder.resolveParameterBindings(new MigrationRowBinder.ColumnBinding[]{base},
                        preparedStatementReturning(pmd), false)[0];

        List<String> calls = new ArrayList<>();
        InvocationHandler ih = (p, m, a) -> {
            if (m.getName().startsWith("set")) {
                StringBuilder sb = new StringBuilder(m.getName());
                for (int i = 1; i < (a == null ? 0 : a.length); i++) sb.append(':').append(a[i]);
                calls.add(sb.toString());
            }
            return null;
        };
        PreparedStatement ps = (PreparedStatement) Proxy.newProxyInstance(
                MigrationModeAndParamBindingTest.class.getClassLoader(), new Class<?>[]{PreparedStatement.class}, ih);
        MigrationRowBinder.bind(ps, 1, value, resolved, postgresTarget, false);
        return new ColumnBindingProbe(calls);
    }

    private static PreparedStatement preparedStatementReturning(ParameterMetaData pmd) {
        return (PreparedStatement) Proxy.newProxyInstance(
                MigrationModeAndParamBindingTest.class.getClassLoader(), new Class<?>[]{PreparedStatement.class},
                (p, m, a) -> "getParameterMetaData".equals(m.getName()) ? pmd : null);
    }

    @Test
    public void verifyFailureMarksTaskRunResultFailed() {
        Assert.assertEquals(MigrationTask.RunResult.SUCCESS,
                MigrationTaskRunner.computeRunResult(0, 0), "all pass and verify pass is SUCCESS");
        Assert.assertEquals(MigrationTask.RunResult.FAILED,
                MigrationTaskRunner.computeRunResult(0, 2), "verify failures mark task FAILED");
        Assert.assertEquals(MigrationTask.RunResult.FAILED,
                MigrationTaskRunner.computeRunResult(1, 0), "migration failure marks task FAILED");
    }

    @Test
    public void nativeReplayModeGateAndSetNullWhitelist() throws Exception {
        Assert.assertTrue(com.dbboys.service.migration.MigrationConnectInfo
                .isSameCompatibilityMode("oracle", "ORACLE"), "same mode ignoring case allowed");
        Assert.assertFalse(com.dbboys.service.migration.MigrationConnectInfo
                .isSameCompatibilityMode("mssql", "dm"), "different modes mssql vs dm blocked from native replay");
        Assert.assertTrue(com.dbboys.service.migration.MigrationConnectInfo
                .isSameCompatibilityMode(null, "dm"), "unknown source mode falls back to legacy check");

        // setNull 只采用标准正类型码：厂商负值码 -103 回退默认类型
        ColumnBindingProbe vendorNeg = bindWithParamMeta(-103, "interval year to month",
                TypeMapper.GenericType.VARCHAR, null, false);
        Assert.assertFalse(vendorNeg.calls.contains("setNull:" + (-103)),
                "vendor negative jdbcType must not be passed raw to setNull: " + vendorNeg.calls);
        ColumnBindingProbe standardInt = bindWithParamMeta(Types.INTEGER, "int4",
                TypeMapper.GenericType.INTEGER, null, false);
        Assert.assertTrue(standardInt.calls.contains("setNull:" + Types.INTEGER),
                "standard integer jdbcType used directly for setNull: " + standardInt.calls);
    }

    private record ColumnBindingProbe(List<String> calls) {}
}
