package com.dbboys.dialect.gbase8c;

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
 * Migration type mapping for GBASE 8C: grouped into the PostgreSQL family,
 * so normalization and target-type mapping follow PostgreSQL semantics.
 */
public class Gbase8cTypeMapperTest {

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

    @Test
    public void gbase8cNormalizationFollowsPostgresFamily() {
        Assert.assertEquals(GenericType.INTEGER,
                TypeMapper.normalize("GBASE 8C", col("c", "int4", 0, 0, 0)), "int4");
        Assert.assertEquals(GenericType.BIGINT,
                TypeMapper.normalize("GBASE 8C", col("c", "bigserial", 0, 0, 0)), "bigserial");
        Assert.assertEquals(GenericType.TIMESTAMP,
                TypeMapper.normalize("GBASE 8C", col("c", "timestamptz", 0, 0, 0)), "timestamptz");
        Assert.assertEquals(GenericType.BLOB,
                TypeMapper.normalize("GBASE 8C", col("c", "bytea", 0, 0, 0)), "bytea");
        Assert.assertEquals(GenericType.DATE,
                TypeMapper.normalize("GBASE 8C", col("c", "DATE", 0, 0, 0)),
                "PG 系 DATE 不含时分秒");
    }

    @Test
    public void gbase8cTargetMatchesPostgresqlTarget() {
        for (GenericType type : GenericType.values()) {
            ColumnsInfo column = col("c", "VARCHAR", 0, 100, 2);
            String gbase8c = TypeMapper.toTargetType("GBASE 8C", type, column, new ArrayList<>());
            String postgresql = TypeMapper.toTargetType("POSTGRESQL", type, column, new ArrayList<>());
            Assert.assertEquals(postgresql, gbase8c, "GBASE 8C 与 POSTGRESQL 目标类型一致: " + type);
        }
    }

    @Test
    public void buildCreateTableForGbase8c() {
        ColumnsInfo id = col("id", "BIGINT", 0, 0, 0);
        id.setIsNullable(false);
        id.setIsAutoincrement(true);
        ColumnsInfo name = col("name", "VARCHAR", 0, 100, 0);
        name.setColComm("姓名");

        List<String> warnings = new ArrayList<>();
        String sql = TypeMapper.buildCreateTableScript("GBASE 8C", "t_user",
                Arrays.asList(id, name), Collections.singletonList("id"), "用户表", warnings);

        Assert.assertContains(sql, "id BIGSERIAL NOT NULL", "BIGINT 自增改 BIGSERIAL");
        Assert.assertContains(sql, "name VARCHAR(100)", "VARCHAR 保留");
        Assert.assertContains(sql, "COMMENT ON TABLE t_user IS '用户表'", "表注释语句");
        Assert.assertContains(sql, "COMMENT ON COLUMN t_user.name IS '姓名'", "列注释语句");
        Assert.assertTrue(sql.endsWith(";"), "脚本以分号结尾");
    }
}
