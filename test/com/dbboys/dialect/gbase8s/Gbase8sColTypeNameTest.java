package com.dbboys.dialect.gbase8s;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class Gbase8sColTypeNameTest {

    @Test
    public void coltype63SentinelCollengthMapsToTextInsteadOfVarchar2() {
        Assert.assertEquals("TEXT",
                Gbase8sDdlRepository.getColTypeName(63, 65535, 0, 0, null, "MySQL"),
                "coltype=63 with TEXT sentinel collength 65535 must map to TEXT");
        Assert.assertEquals("VARCHAR2",
                Gbase8sDdlRepository.getColTypeName(63, 20, 0, 0, null, "MySQL"),
                "regular VARCHAR2 length 20 maps to VARCHAR2");
        Assert.assertEquals("VARCHAR2",
                Gbase8sDdlRepository.getColTypeName(63, 32767, 0, 0, null, "Oracle"),
                "max VARCHAR2 length 32767 still maps to VARCHAR2");
        Assert.assertEquals("VARCHAR2",
                Gbase8sDdlRepository.getColTypeName(63 + 256, 4000, 0, 0, null, "MySQL"),
                "nullable bit in coltype is masked before case switch");
    }

    @Test
    public void textColumnLengthIsZeroedAsLargeObject() {
        ColumnsInfo col = new ColumnsInfo();
        col.setColName("t_clob");
        String type = Gbase8sDdlRepository.getColTypeName(63, 65535, 0, 0, null, "MySQL");
        Gbase8sDdlRepository.applyColumnTypeInfo(col, type, 65535, 30000);
        Assert.assertEquals("TEXT", col.getColType(), "column type stored as TEXT");
        Assert.assertEquals(0, col.getColLength(), "LOB column length zeroed rather than 65535 sentinel");
    }
}
