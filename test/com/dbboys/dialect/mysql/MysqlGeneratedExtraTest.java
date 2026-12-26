package com.dbboys.dialect.mysql;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class MysqlGeneratedExtraTest {

    @Test
    public void defaultGeneratedExtraIsNotGeneratedColumn() {
        Assert.assertFalse(MysqlMetadataRepository.isGeneratedColumnExtra("DEFAULT_GENERATED", ""),
                "DEFAULT CURRENT_TIMESTAMP is a default value, not a generated column");
        Assert.assertFalse(MysqlMetadataRepository.isGeneratedColumnExtra("DEFAULT_GENERATED ON UPDATE CURRENT_TIMESTAMP", ""),
                "on update default timestamp is not a generated column");
        Assert.assertFalse(MysqlMetadataRepository.isGeneratedColumnExtra("", ""), "plain column not generated");
        Assert.assertTrue(MysqlMetadataRepository.isGeneratedColumnExtra("VIRTUAL GENERATED", "(`a` + 1)"),
                "virtual generated recognized");
        Assert.assertTrue(MysqlMetadataRepository.isGeneratedColumnExtra("STORED GENERATED", "(`a` + 1)"),
                "stored generated recognized");
        Assert.assertTrue(MysqlMetadataRepository.isGeneratedColumnExtra("", "a+1"),
                "non-blank generation expression recognized");
    }
}
