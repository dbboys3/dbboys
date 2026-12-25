package com.dbboys.service.migration.type;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class TypeMappingResolverTest {

    private static ColumnsInfo column(String type, int length, int precision, int scale) {
        ColumnsInfo column = new ColumnsInfo();
        column.setColName("c");
        column.setColType(type);
        column.setColLength(length);
        column.setTypeP(precision);
        column.setTypeS(scale);
        return column;
    }

    @Test
    public void columnTypeUsesBaseNameAndMetadataParameters() {
        ColumnType type = ColumnType.of(column("VARCHAR2(100) UNSIGNED", 0, 100, 0));

        Assert.assertEquals("VARCHAR2", type.base(),
                "base name must remove parameters and decorations");
        Assert.assertEquals(100, type.length(),
                "length must come from metadata precision");
        Assert.assertTrue(type.unsigned(), "unsigned must be detected from raw text");
    }

    @Test
    public void profileMappingsAreReusable() {
        TypeProfileRegistry.registerDialect(new TypeMappingDialect() {
            @Override
            public String dbType() {
                return "TYPE TEST DB";
            }

            @Override
            public List<TypeProfile> typeProfiles() {
                return List.of(TypeProfile.standard("TYPE TEST DB", "TESTMODE", "ORACLE")
                        .withExactTypeMappings(Map.of("varchar2", "VARCHAR2")));
            }
        });

        TypeProfile profile = TypeProfileRegistry.resolve("TYPE TEST DB", "TESTMODE");
        Assert.assertEquals("VARCHAR2", profile.exactTypeMappings().get("VARCHAR2"),
                "profile mapping keys must be normalized");
    }

    @Test
    public void resolverAppliesProfileRulesBeforeTargetRenderer() {
        String mapped = TypeMappingResolver.mapDefaultType(
                "ORACLE", "ORACLE", "GBASE 8S", "GBASE 8S",
                column("BLOB", 0, 0, 0), new ArrayList<>());

        Assert.assertEquals("BYTE", mapped,
                "GBase family override must win over the generic renderer");

        String exact = TypeMappingResolver.mapDefaultType(
                "ORACLE", "ORACLE", "GBASE 8S", "GBASE 8S",
                column("BINARY_FLOAT", 0, 0, 0), new ArrayList<>());
        Assert.assertEquals("FLOAT", exact,
                "GBase exact mapping must win over generic normalization");
    }

    @Test
    public void gbaseTableDefaultAndGeneratedExpressionRewritesAreKept() {
        ColumnsInfo k = column("VARCHAR2", 4, 4, 0);
        k.setColName("kjnd");
        k.setColDef("(SUBSTR (TO_CHAR (SYSDATE year to second ,'yyyymmdd' ) ,1 ,4 ))");
        ColumnsInfo g = column("CHAR", 1, 1, 0);
        g.setColName("gen_col");
        g.setGenerationExpression("UPPER(\"C1\" ) ::varchar(64)");

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "expr_fix_t", List.of(k, g), null, null,
                warnings, null, false, true, List.of(), "GBASE 8S", "ORACLE");

        Assert.assertNotContains(sql.toUpperCase(java.util.Locale.ROOT),
                "YEAR TO SECOND", "default expression temporal qualifier removed");
        Assert.assertNotContains(sql, "::", "postfix cast converted");
        Assert.assertContains(sql, "CAST(", "CAST expression emitted");
        Assert.assertContains(sql, "VARCHAR2(4)", "VARCHAR2 type mapping unchanged");
        long openParens = sql.chars().filter(c -> c == '(').count();
        long closeParens = sql.chars().filter(c -> c == ')').count();
        Assert.assertEquals(openParens, closeParens, "DDL parentheses are balanced");
    }

    @Test
    public void mysqlNowDefaultAndGeneratedWidthAreAdjustedForOracle() {
        ColumnsInfo c = column("TIMESTAMP", 0, 0, 0);
        c.setColName("ts_col");
        c.setColDef("now(3)");
        ColumnsInfo g = column("CHAR", 1, 1, 0);
        g.setColName("g_col");
        g.setGenerationExpression("UPPER(\"C1\")::varchar(64)");

        String sql = TypeMapper.buildCreateTableScript(
                "MYSQL", "ORACLE", "t_now_gen", List.of(c, g), null, null,
                new ArrayList<>(), null, false, true, List.of(), "GBASE 8S", "ORACLE");

        Assert.assertContains(sql, "\"TS_COL\" TIMESTAMP DEFAULT LOCALTIMESTAMP",
                "MySQL NOW(3) default becomes Oracle LOCALTIMESTAMP");
        Assert.assertNotContains(sql, "now(3)", "MySQL NOW is not replayed to Oracle");
        Assert.assertContains(sql, "\"G_COL\" VARCHAR2(64) GENERATED ALWAYS AS",
                "generated column widened to match VARCHAR2(64) expression");
    }

    @Test
    public void gbaseOracleModeVarcharAndNvarcharKeepMetadataLengthInPassthrough() {
        ColumnsInfo nv = column("NVARCHAR", 128, 128, 0);
        nv.setColName("nv");
        ColumnsInfo v = column("VARCHAR", 50, 50, 0);
        v.setColName("v");
        String sql = TypeMapper.buildCreateTableScript(
                "ORACLE", "ORACLE", "t_nv", List.of(nv, v), null, null,
                new ArrayList<>(), null, false, true, List.of(), "GBASE 8S", "ORACLE");
        Assert.assertContains(sql, "NVARCHAR2(128)", "Oracle target renders NVARCHAR as NVARCHAR2 with length");
        Assert.assertContains(sql, "VARCHAR2(50)", "Oracle target renders VARCHAR as VARCHAR2 with length");
        Assert.assertNotContains(sql, "NVARCHAR(", "NVARCHAR keyword is not valid Oracle DDL type");
    }
}
