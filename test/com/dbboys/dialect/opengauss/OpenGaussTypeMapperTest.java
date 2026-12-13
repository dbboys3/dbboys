package com.dbboys.dialect.opengauss;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.service.migration.type.TypeMapper.GenericType;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;

/**
 * Migration type mapping for OPENGAUSS: grouped into the PostgreSQL family,
 * so normalization and target-type mapping follow PostgreSQL semantics.
 */
public class OpenGaussTypeMapperTest {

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
    public void opengaussNormalizationFollowsPostgresFamily() {
        Assert.assertEquals(GenericType.INTEGER,
                TypeMapper.normalize("OPENGAUSS", col("c", "int4", 0, 0, 0)), "int4");
        Assert.assertEquals(GenericType.BIGINT,
                TypeMapper.normalize("OPENGAUSS", col("c", "bigserial", 0, 0, 0)), "bigserial");
        Assert.assertEquals(GenericType.TIMESTAMP,
                TypeMapper.normalize("OPENGAUSS", col("c", "timestamptz", 0, 0, 0)), "timestamptz");
        Assert.assertEquals(GenericType.BLOB,
                TypeMapper.normalize("OPENGAUSS", col("c", "bytea", 0, 0, 0)), "bytea");
        Assert.assertEquals(GenericType.DATE,
                TypeMapper.normalize("OPENGAUSS", col("c", "DATE", 0, 0, 0)),
                "PG 系 DATE 不含时分秒");
    }

    @Test
    public void opengaussTargetMatchesPostgresqlTarget() {
        for (GenericType type : GenericType.values()) {
            ColumnsInfo column = col("c", "VARCHAR", 0, 100, 2);
            String opengauss = TypeMapper.toTargetType("OPENGAUSS", type, column, new ArrayList<>());
            String postgres = TypeMapper.toTargetType("POSTGRESQL", type, column, new ArrayList<>());
            Assert.assertEquals(postgres, opengauss, "target type parity for " + type);
        }
    }
}
