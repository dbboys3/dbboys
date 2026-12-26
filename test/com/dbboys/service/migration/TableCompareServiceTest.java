package com.dbboys.service.migration;

import com.dbboys.service.migration.type.TypeMapper.GenericType;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class TableCompareServiceTest {

    @Test
    public void unifyTypesAlignsBothSidesToSameDigestBranch() {
        Assert.assertEquals(GenericType.DECIMAL,
                TableCompareService.unifyType(GenericType.INTEGER, GenericType.DECIMAL),
                "numeric branches unify to DECIMAL");
        Assert.assertEquals(GenericType.TIMESTAMP,
                TableCompareService.unifyType(GenericType.DATE, GenericType.TIMESTAMP),
                "temporal branches unify to TIMESTAMP");
        Assert.assertEquals(GenericType.CHAR,
                TableCompareService.unifyType(GenericType.CHAR, GenericType.VARCHAR),
                "CHAR/VARCHAR pair uses CHAR branch so CHAR padding aligns");
        Assert.assertEquals(GenericType.BINARY,
                TableCompareService.unifyType(GenericType.BLOB, GenericType.BINARY),
                "binary branches unify to BINARY");

        GenericType[] unified = TableCompareService.unifyTypes(
                new GenericType[]{GenericType.INTEGER, GenericType.VARCHAR},
                new GenericType[]{GenericType.BIGINT, GenericType.CHAR});
        Assert.assertEquals(GenericType.DECIMAL, unified[0], "first column unified to numeric branch");
        Assert.assertEquals(GenericType.CHAR, unified[1], "second column unified to char branch");
    }
}
