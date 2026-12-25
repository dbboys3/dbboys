package com.dbboys.service.migration;

import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.math.BigDecimal;

public class TableMigrationBatchMemoryTest {

    @Test
    public void lobTypesCapBatchRowsWhileNonLobKeepsConfiguredBatch() {
        TypeMapper.GenericType[] varcharOnly = {TypeMapper.GenericType.INTEGER, TypeMapper.GenericType.VARCHAR};
        Assert.assertEquals(500, TableMigrationService.effectiveBatchSizeFor(500, varcharOnly),
                "non-LOB table keeps configured batch size");
        Assert.assertEquals(50, TableMigrationService.effectiveBatchSizeFor(500,
                        new TypeMapper.GenericType[]{TypeMapper.GenericType.BLOB}),
                "LOB table caps batch rows at 50");
        Assert.assertEquals(20, TableMigrationService.effectiveBatchSizeFor(20,
                        new TypeMapper.GenericType[]{TypeMapper.GenericType.CLOB}),
                "smaller configured batch preserved for CLOB table");
    }

    @Test
    public void rowByteEstimateAccountsForBinaryAndTextPayload() {
        byte[] blob = new byte[1024];
        Object[] row = {1, blob, "abcd", new BigDecimal("12.34"), null};
        long est = TableMigrationService.estimateRowBytes(row);
        Assert.assertTrue(est >= 1024L, "estimate includes raw byte[] payload size");
        Assert.assertEquals(0L, TableMigrationService.estimateRowBytes(null), "null row safe");
    }
}
