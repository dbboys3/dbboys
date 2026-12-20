package com.dbboys.service.export;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.ResultSetMetaData;
import java.sql.Types;
import java.util.Set;

public class ExportColumnFilterTest {

    @Test
    public void detectsRowIdByLabelTypeAndTypeName() throws Exception {
        String[] labels = {"ifx_row_id", "NAME", "ROWID", "RID_ALIAS", "ID", "rowid_alias"};
        String[] typeNames = {"int", "varchar", "VARCHAR2", "ROWID", "int", "int"};
        int[] jdbcTypes = {Types.INTEGER, Types.VARCHAR, Types.VARCHAR, Types.INTEGER, Types.INTEGER, Types.INTEGER};
        ResultSetMetaData meta = meta(labels, typeNames, jdbcTypes);

        Assert.assertTrue(ExportColumnFilter.isRowIdColumn(meta, 1), "ifx_row_id label is ROWID");
        Assert.assertFalse(ExportColumnFilter.isRowIdColumn(meta, 2), "NAME is not ROWID");
        Assert.assertTrue(ExportColumnFilter.isRowIdColumn(meta, 3), "ROWID label with VARCHAR2 type still ROWID");
        Assert.assertTrue(ExportColumnFilter.isRowIdColumn(meta, 4), "typeName ROWID detected");
        Assert.assertFalse(ExportColumnFilter.isRowIdColumn(meta, 5), "business ID column not ROWID");
        Assert.assertFalse(ExportColumnFilter.isRowIdColumn(meta, 6), "similar alias rowid_alias not ROWID");
        Assert.assertTrue(ExportColumnFilter.isRowIdColumnName("\"IFX_ROW_ID\""), "quoted name recognized");
        Assert.assertFalse(ExportColumnFilter.isRowIdColumn(null, 1), "null meta safe");
    }

    @Test
    public void jdbcTypesRowIdDetectedEvenWithCustomLabel() throws Exception {
        ResultSetMetaData meta = meta(new String[]{"SYS_ROW"}, new String[]{"OTHER"}, new int[]{Types.ROWID});
        Assert.assertTrue(ExportColumnFilter.isRowIdColumn(meta, 1), "Types.ROWID detected regardless of label");
    }

    @Test
    public void includedColumnIndicesSkipsExcludedWithoutGaps() throws Exception {
        ResultSetMetaData meta = meta(new String[]{"A", "B", "C", "D"}, new String[]{"int", "int", "int", "int"},
                new int[]{Types.INTEGER, Types.INTEGER, Types.INTEGER, Types.INTEGER});

        int[] noneExcluded = ExportColumnFilter.includedColumnIndices(meta, Set.of());
        Assert.assertEquals(4, noneExcluded.length, "none excluded returns all 4");

        int[] firstExcluded = ExportColumnFilter.includedColumnIndices(meta, Set.of(1));
        Assert.assertEquals(3, firstExcluded.length, "excluding first leaves 3");
        Assert.assertEquals(2, firstExcluded[0], "first included index is 2 not 1");
        Assert.assertEquals(3, firstExcluded[1], "second included index is 3");
        Assert.assertEquals(4, firstExcluded[2], "third included index is 4");

        int[] allExcluded = ExportColumnFilter.includedColumnIndices(meta, Set.of(1, 2, 3, 4));
        Assert.assertEquals(0, allExcluded.length, "all excluded returns empty array");
        int[] nullExcluded = ExportColumnFilter.includedColumnIndices(meta, null);
        Assert.assertEquals(4, nullExcluded.length, "null excluded set returns all");
    }

    private static ResultSetMetaData meta(String[] labels, String[] typeNames, int[] jdbcTypes) {
        return (ResultSetMetaData) Proxy.newProxyInstance(
                ExportColumnFilterTest.class.getClassLoader(), new Class<?>[]{ResultSetMetaData.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getColumnCount" -> labels.length;
                    case "getColumnLabel", "getColumnName" -> labels[(int) a[0] - 1];
                    case "getColumnTypeName" -> typeNames[(int) a[0] - 1];
                    case "getColumnType" -> jdbcTypes[(int) a[0] - 1];
                    default -> m.getReturnType().isPrimitive() ? 0 : null;
                });
    }
}
