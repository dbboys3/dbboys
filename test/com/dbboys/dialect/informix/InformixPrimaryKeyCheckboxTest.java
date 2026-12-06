package com.dbboys.dialect.informix;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

/**
 * The columns tab must mark primary keys from sysconstraints (like the DDL tab),
 * not from the syscolumns colattr bit, which only records NOT NULL by primary key.
 */
public class InformixPrimaryKeyCheckboxTest extends InformixMetadataRepository {

    private List<String> primaryKeys = List.of("deptno", "deptname");

    @Override
    public List<String> getPrimaryKeyColumns(Connection conn, String tableName) {
        return primaryKeys;
    }

    @Test
    public void columnsTabMarksPrimaryKeyFromConstraints() throws Exception {
        ArrayList<ColumnsInfo> columns = columns("deptno", "deptname", "managerno");
        applyPrimaryKeyFlags(null, "dept", columns);
        Assert.assertTrue(columns.get(0).isIsPK(), "first pk column checked");
        Assert.assertTrue(columns.get(1).isIsPK(), "second pk column checked");
        Assert.assertFalse(columns.get(2).isIsPK(), "non-pk column unchecked");
    }

    @Test
    public void identifierNormalizationMatchesMixedCasePk() throws Exception {
        primaryKeys = List.of("EMPNO");
        ArrayList<ColumnsInfo> columns = columns("empno");
        applyPrimaryKeyFlags(null, "emp", columns);
        Assert.assertTrue(columns.get(0).isIsPK(), "mixed-case pk name matches after normalization");
    }

    private static ColumnsInfo column(String name) {
        ColumnsInfo columnsInfo = new ColumnsInfo();
        columnsInfo.setColName(name);
        return columnsInfo;
    }

    private static ArrayList<ColumnsInfo> columns(String... names) {
        ArrayList<ColumnsInfo> result = new ArrayList<>();
        for (String name : names) {
            result.add(column(name));
        }
        return result;
    }
}
