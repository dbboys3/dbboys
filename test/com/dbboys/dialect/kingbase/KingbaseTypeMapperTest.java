package com.dbboys.dialect.kingbase;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.service.migration.type.TypeMapper.GenericType;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Migration type mapping for KINGBASE: TypeMapper groups KingbaseES into the
 * PostgreSQL family, so normalization from KingbaseES sources and mapping
 * toward KingbaseES targets must follow PostgreSQL semantics.
 */
public class KingbaseTypeMapperTest {

    private static ColumnsInfo col(String name, String type, int length, int p, int s) {
        ColumnsInfo c = new ColumnsInfo();
        c.setColName(name);
        c.setColType(type);
        c.setColLength(length);
        c.setTypeP(p);
        c.setTypeS(s);
        c.setIsNullable(true);
        return c;
    }

    // ------------------------------------------------------------------
    // normalize (KINGBASE as source)
    // ------------------------------------------------------------------

    @Test
    public void kingbaseIntegerFamilyNormalization() {
        Assert.assertEquals(GenericType.SMALLINT,
                TypeMapper.normalize("KINGBASE", col("c", "int2", 0, 0, 0)), "int2");
        Assert.assertEquals(GenericType.INTEGER,
                TypeMapper.normalize("KINGBASE", col("c", "int4", 0, 0, 0)), "int4");
        Assert.assertEquals(GenericType.INTEGER,
                TypeMapper.normalize("KINGBASE", col("c", "serial", 0, 0, 0)), "serial");
        Assert.assertEquals(GenericType.BIGINT,
                TypeMapper.normalize("KINGBASE", col("c", "int8", 0, 0, 0)), "int8");
        Assert.assertEquals(GenericType.BIGINT,
                TypeMapper.normalize("KINGBASE", col("c", "bigserial", 0, 0, 0)), "bigserial");
    }

    @Test
    public void kingbasePgSpecificTypeNormalization() {
        Assert.assertEquals(GenericType.DECIMAL,
                TypeMapper.normalize("KINGBASE", col("c", "numeric(10,2)", 0, 10, 2)),
                "numeric(10,2)");
        Assert.assertEquals(GenericType.TIMESTAMP,
                TypeMapper.normalize("KINGBASE", col("c", "timestamptz", 0, 0, 0)), "timestamptz");
        Assert.assertEquals(GenericType.TIMESTAMP,
                TypeMapper.normalize("KINGBASE", col("c", "timestamp with time zone", 0, 0, 0)),
                "timestamp with time zone");
        Assert.assertEquals(GenericType.BLOB,
                TypeMapper.normalize("KINGBASE", col("c", "bytea", 0, 0, 0)), "bytea");
        Assert.assertEquals(GenericType.DOUBLE,
                TypeMapper.normalize("KINGBASE", col("c", "float8", 0, 0, 0)), "float8");
        Assert.assertEquals(GenericType.CHAR,
                TypeMapper.normalize("KINGBASE", col("c", "bpchar", 0, 1, 0)), "bpchar");
        Assert.assertEquals(GenericType.VARCHAR,
                TypeMapper.normalize("KINGBASE", col("c", "character varying", 0, 50, 0)),
                "character varying");
    }

    @Test
    public void kingbaseDateNormalizesToDateNotDatetime() {
        // PostgreSQL 系的 DATE 不含时分秒；只有 Oracle 系归一为 DATETIME
        Assert.assertEquals(GenericType.DATE,
                TypeMapper.normalize("KINGBASE", col("c", "DATE", 0, 0, 0)), "Kingbase DATE");
        Assert.assertEquals(GenericType.DATE,
                TypeMapper.normalize("KINGBASE", col("c", "date", 0, 0, 0)), "lowercase date");
    }

    // ------------------------------------------------------------------
    // toTargetType (KINGBASE as target)
    // ------------------------------------------------------------------

    @Test
    public void mysqlToKingbaseTargetTypes() {
        List<String> warnings = new ArrayList<>();
        Assert.assertEquals("SMALLINT",
                TypeMapper.toTargetType("KINGBASE", GenericType.TINYINT,
                        col("c", "TINYINT", 0, 0, 0), warnings), "TINYINT->SMALLINT");
        Assert.assertEquals("BIGINT",
                TypeMapper.toTargetType("KINGBASE", GenericType.BIGINT,
                        col("c", "BIGINT", 0, 0, 0), warnings), "BIGINT");
        Assert.assertEquals("VARCHAR(100)",
                TypeMapper.toTargetType("KINGBASE", GenericType.VARCHAR,
                        col("c", "VARCHAR", 0, 100, 0), warnings), "VARCHAR(100)");
        Assert.assertEquals("TEXT",
                TypeMapper.toTargetType("KINGBASE", GenericType.TEXT,
                        col("c", "TEXT", 0, 0, 0), warnings), "TEXT");
        Assert.assertEquals("TIMESTAMP",
                TypeMapper.toTargetType("KINGBASE", GenericType.DATETIME,
                        col("c", "DATETIME", 0, 0, 0), warnings), "DATETIME->TIMESTAMP");
        Assert.assertEquals("BYTEA",
                TypeMapper.toTargetType("KINGBASE", GenericType.BLOB,
                        col("c", "LONGBLOB", 0, 0, 0), warnings), "BLOB->BYTEA");
        Assert.assertTrue(warnings.isEmpty(), "上述映射均精确，不应有 warning");
    }

    @Test
    public void kingbaseTargetMatchesPostgresqlTarget() {
        for (GenericType type : GenericType.values()) {
            ColumnsInfo column = col("c", "VARCHAR", 0, 100, 2);
            String kingbase = TypeMapper.toTargetType("KINGBASE", type, column, new ArrayList<>());
            String postgresql = TypeMapper.toTargetType("POSTGRESQL", type, column, new ArrayList<>());
            Assert.assertEquals(postgresql, kingbase, "KINGBASE 与 POSTGRESQL 目标类型一致: " + type);
        }
    }

    // ------------------------------------------------------------------
    // buildCreateTableScript (KINGBASE as target)
    // ------------------------------------------------------------------

    @Test
    public void buildCreateTableForKingbase() {
        ColumnsInfo id = col("id", "BIGINT", 0, 0, 0);
        id.setIsNullable(false);
        id.setIsAutoincrement(true);
        ColumnsInfo active = col("active", "BOOLEAN", 0, 0, 0);
        active.setColDef("true");
        active.setColComm("是否有效");
        ColumnsInfo duration = col("duration", "INTERVAL DAY TO SECOND", 0, 0, 0);

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("KINGBASE", "t_job",
                Arrays.asList(id, active, duration), Collections.singletonList("id"), "作业表",
                warnings);

        Assert.assertContains(sql, "id BIGSERIAL NOT NULL", "BIGINT 自增改 BIGSERIAL");
        Assert.assertContains(sql, "active BOOLEAN DEFAULT TRUE", "布尔默认值保留 TRUE");
        Assert.assertContains(sql, "duration TEXT", "OTHER 兜底 TEXT");
        Assert.assertContains(sql, "COMMENT ON TABLE t_job IS '作业表'", "表注释语句");
        Assert.assertContains(sql, "COMMENT ON COLUMN t_job.active IS '是否有效'", "列注释语句");
        Assert.assertTrue(sql.endsWith(";"), "脚本以分号结尾");
        boolean hasWarning = false;
        for (String w : warnings) {
            if (w.contains("duration")) {
                hasWarning = true;
            }
        }
        Assert.assertTrue(hasWarning, "OTHER 列应有 warning");
    }
}
