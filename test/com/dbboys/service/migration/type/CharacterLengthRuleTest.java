package com.dbboys.service.migration.type;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class CharacterLengthRuleTest {

    private static ColumnsInfo col(String name, String type, int length) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName(name);
        c.setColType(type);
        c.setTypeP(length);
        c.setColLength(length);
        return c;
    }

    @Test
    public void targetDefaultsMatchKnownTargetLimits() {
        CharacterLengthDefaults.Values oracle = CharacterLengthDefaults.forTarget("ORACLE", false);
        Assert.assertEquals("2000", oracle.charMaxLength(), "Oracle CHAR max default");
        Assert.assertEquals("4000", oracle.varcharMaxLength(), "Oracle VARCHAR max default");
        Assert.assertEquals("CLOB", oracle.varcharOverflowType(), "Oracle VARCHAR overflow default");
        Assert.assertEquals(false, oracle.varcharIncludeLength(), "CLOB must not append length");
        Assert.assertEquals(oracle.varcharMaxLength(),
                CharacterLengthDefaults.forTarget("ORACLE", true).varcharMaxLength(),
                "non-GBase-8s products decide by dbtype regardless of SQLMODE");

        CharacterLengthDefaults.Values dameng = CharacterLengthDefaults.forTarget("DAMENG", false);
        Assert.assertEquals("32767", dameng.charMaxLength(), "Dameng 32K-page live CHAR max default");
        Assert.assertEquals("32767", dameng.varcharMaxLength(), "Dameng 32K-page live VARCHAR max default");
        Assert.assertEquals("CLOB", dameng.charOverflowType(), "Dameng CHAR overflow default");
        Assert.assertEquals("CLOB", dameng.varcharOverflowType(), "Dameng VARCHAR overflow default");
        Assert.assertEquals(false, dameng.varcharIncludeLength(), "Dameng CLOB overflow without length");
        List<ColumnsInfo> damengCols = new ArrayList<>(List.of(
                col("c40k", "CHAR", 40000), col("v40k", "VARCHAR", 40000), col("v32k", "VARCHAR", 32767)));
        Map<String, String> damengOverrides = TypeMapper.applyCharacterLengthChange(
                "ORACLE", damengCols, "N/A",
                dameng.charMaxLength(), dameng.charOverflowType(), dameng.charIncludeLength(),
                dameng.varcharMaxLength(), dameng.varcharOverflowType(), dameng.varcharIncludeLength());
        Assert.assertEquals("CLOB", damengOverrides.get("c40k"), "Dameng CHAR 40000 converts to CLOB");
        Assert.assertEquals("CLOB", damengOverrides.get("v40k"), "Dameng VARCHAR 40000 converts to CLOB");
        Assert.assertEquals(null, damengOverrides.get("v32k"), "Dameng VARCHAR 32767 keeps mapped type");

        CharacterLengthDefaults.Values db2 = CharacterLengthDefaults.forTarget("DB2", false);
        Assert.assertEquals("254", db2.charMaxLength(), "DB2 live CHAR max default");
        Assert.assertEquals("8096", db2.varcharMaxLength(), "DB2 live VARCHAR max default");
        Assert.assertEquals("CLOB", db2.charOverflowType(), "DB2 CHAR overflow CLOB");
        Assert.assertEquals("CLOB", db2.varcharOverflowType(), "DB2 VARCHAR overflow CLOB");
        Assert.assertEquals(false, db2.varcharIncludeLength(), "DB2 CLOB overflow without length");

        CharacterLengthDefaults.Values mysql = CharacterLengthDefaults.forTarget("MYSQL", false);
        Assert.assertEquals("255", mysql.charMaxLength(), "MySQL CHAR max default");
        Assert.assertEquals("TEXT", mysql.charOverflowType(), "MySQL CHAR overflow TEXT avoids VARCHAR(n) over 16383");
        Assert.assertEquals(false, mysql.charIncludeLength(), "MySQL TEXT overflow without length");
        Assert.assertEquals("16383", mysql.varcharMaxLength(), "MySQL VARCHAR max default");
        Assert.assertEquals("TEXT", mysql.varcharOverflowType(), "MySQL VARCHAR overflow default");

        CharacterLengthDefaults.Values gbaseWithMode = CharacterLengthDefaults.forTarget("GBASE 8S", true);
        Assert.assertEquals("32767", gbaseWithMode.charMaxLength(), "GBase 8s with SQLMODE CHAR max");
        Assert.assertEquals("text", gbaseWithMode.charOverflowType(), "GBase 8s CHAR overflow text");
        Assert.assertEquals(false, gbaseWithMode.charIncludeLength(), "text overflow without length");
        Assert.assertEquals("65535", gbaseWithMode.varcharMaxLength(), "GBase 8s with SQLMODE VARCHAR max");
        Assert.assertEquals("text", gbaseWithMode.varcharOverflowType(), "GBase 8s VARCHAR overflow text");

        CharacterLengthDefaults.Values gbaseNoMode = CharacterLengthDefaults.forTarget("GBASE 8S", false);
        Assert.assertEquals("255", gbaseNoMode.charMaxLength(), "GBase 8s without SQLMODE CHAR max");
        Assert.assertEquals("255", gbaseNoMode.varcharMaxLength(), "GBase 8s without SQLMODE VARCHAR max");
        List<ColumnsInfo> ruleCols = new ArrayList<>(List.of(col("v300", "VARCHAR", 300)));
        Map<String, String> gbaseOverrides = TypeMapper.applyCharacterLengthChange(
                "ORACLE", ruleCols, "N/A",
                gbaseNoMode.charMaxLength(), gbaseNoMode.charOverflowType(), gbaseNoMode.charIncludeLength(),
                gbaseNoMode.varcharMaxLength(), gbaseNoMode.varcharOverflowType(), gbaseNoMode.varcharIncludeLength());
        Assert.assertEquals("lvarchar(300)", gbaseOverrides.get("v300"),
                "GBase without SQLMODE converts >255 to lvarchar with length");

        List<ColumnsInfo> mysqlCols = new ArrayList<>(List.of(col("v20k", "VARCHAR", 20000)));
        Map<String, String> mysqlOverrides = TypeMapper.applyCharacterLengthChange(
                "ORACLE", mysqlCols, "N/A",
                mysql.charMaxLength(), mysql.charOverflowType(), mysql.charIncludeLength(),
                mysql.varcharMaxLength(), mysql.varcharOverflowType(), mysql.varcharIncludeLength());
        Assert.assertEquals("TEXT", mysqlOverrides.get("v20k"),
                "default MySQL rule converts >16383 to TEXT");

        CharacterLengthDefaults.Values sqlserver = CharacterLengthDefaults.forTarget("SQLSERVER", false);
        Assert.assertEquals("NVARCHAR(MAX)", sqlserver.varcharOverflowType(),
                "SQL Server VARCHAR overflow NVARCHAR(MAX)");
    }

    @Test
    public void inputRulesDriveLengthAndOverflowWithoutRendererAutoConversion() {
        List<ColumnsInfo> columns = new ArrayList<>(List.of(
                col("v_long", "VARCHAR", 5000),
                col("c_short", "CHAR", 300)));

        Map<String, String> overrides = TypeMapper.applyCharacterLengthChange(
                "MYSQL", columns, "*2",
                "2000", "CLOB", false,
                "4000", "CLOB", false);

        Assert.assertEquals("CLOB", overrides.get("v_long"),
                "VARCHAR 10000 exceeds 4000 -> literal CLOB override");
        Assert.assertEquals(null, overrides.get("c_short"),
                "CHAR 600 within 2000 keeps mapped type");
        Assert.assertEquals(600, columns.get(1).getTypeP(), "CHAR length adjusted by input formula");

        String sql = TypeMapper.buildCreateTableScript(
                "MYSQL", "ORACLE", "t_char_rule", columns, null, null,
                new ArrayList<>(), null, false, true, List.of(), "MYSQL", "ORACLE",
                false, java.util.Set.of(), overrides);

        Assert.assertContains(sql, "\"V_LONG\" CLOB", "literal overflow type used as target DDL");
        Assert.assertNotContains(sql, "CLOB(", "overflow type without include-length has no (n)");
        Assert.assertContains(sql, "\"C_SHORT\" CHAR(600)", "non-overflow column renders adjusted length");

        List<ColumnsInfo> clampCols = new ArrayList<>(List.of(col("v_clamp", "VARCHAR", 5000)));
        Map<String, String> noOverflow = TypeMapper.applyCharacterLengthChange(
                "MYSQL", clampCols, "N/A", "4000", "", false, "4000", "", false);
        Assert.assertEquals(0, noOverflow.size(), "blank overflow type clamps length instead of override");
        Assert.assertEquals(4000, clampCols.get(0).getTypeP(), "length clamped to max input value");

        List<ColumnsInfo> rawRendererCols = List.of(col("v5k", "VARCHAR", 5000));
        String noRuleSql = TypeMapper.buildCreateTableScript(
                "MYSQL", "ORACLE", "t_no_limit", rawRendererCols, null, null,
                new ArrayList<>(), null, false, true, List.of(), "MYSQL", "ORACLE",
                false, java.util.Set.of(), Map.of());
        Assert.assertContains(noRuleSql, "VARCHAR2(5000)",
                "renderer does not silently convert over-limit length when input rules disabled");
    }

    @Test
    public void pasteConversionUsesDefaultCharacterRulesByDefault() throws Exception {
        List<ColumnsInfo> columns = List.of(col("c_big", "VARCHAR", 5000), col("c_ok", "VARCHAR", 64));
        Object metaProxy = java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{com.dbboys.core.MetadataRepository.class},
                (proxy, method, mArgs) -> {
                    return switch (method.getName()) {
                        case "getColumns" -> new ArrayList<>(columns);
                        case "getPrimaryKeyColumns", "getTableConstraints",
                             "getTableForeignKeys", "getTriggers" -> List.of();
                        case "getTableComment" -> null;
                        default -> defaultReturn(method.getReturnType());
                    };
                });
        Object ddlProxy = java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{com.dbboys.core.DdlRepository.class},
                (proxy, method, mArgs) -> defaultReturn(method.getReturnType()));
        Object platformProxy = java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[]{com.dbboys.core.DatabasePlatform.class},
                (proxy, method, mArgs) -> switch (method.getName()) {
                    case "metadata" -> metaProxy;
                    case "ddl" -> ddlProxy;
                    case "getDbType" -> "GBASE 8S";
                    default -> defaultReturn(method.getReturnType());
                });

        com.dbboys.service.ddl.TableDdlConverter.ConvertedDdl converted =
                com.dbboys.service.ddl.TableDdlConverter.convert(
                        null, (com.dbboys.core.DatabasePlatform) platformProxy,
                        "testdb", "GBASE 8S", "ORACLE", "GBASE 8S", false,
                        "t_src", "t_dst", true, "ORACLE");

        Assert.assertContains(converted.script(), "\"C_BIG\" CLOB",
                "paste path converts >4000 VARCHAR to default CLOB rule");
        Assert.assertContains(converted.script(), "\"C_OK\" VARCHAR2(64)",
                "paste path keeps normal VARCHAR length");
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class || type == long.class) {
            return 0;
        }
        if (List.class.isAssignableFrom(type)) {
            return List.of();
        }
        return null;
    }
}
