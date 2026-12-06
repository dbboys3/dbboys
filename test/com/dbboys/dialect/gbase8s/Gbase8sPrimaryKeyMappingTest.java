package com.dbboys.dialect.gbase8s;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

/**
 * Verifies that GBase 8S primary-key index columns are resolved against the
 * owning table. The test builds synthetic "test tables" whose column positions
 * overlap (like the desktop testdb.dbb export), so the old bug that ignored
 * tableId would map every first-column PK to the first table's {@code id}.
 */
public class Gbase8sPrimaryKeyMappingTest {

    private static final Connection UNUSED_CONNECTION = (Connection) Proxy.newProxyInstance(
            Connection.class.getClassLoader(),
            new Class<?>[]{Connection.class},
            (proxy, method, args) -> {
                throw new UnsupportedOperationException("connection should not be used for plain index columns");
            });

    private static ColumnsInfo column(int tableId, int colNo, String colName) {
        ColumnsInfo columnsInfo = new ColumnsInfo();
        columnsInfo.setTabId(tableId);
        columnsInfo.setColNo(colNo);
        columnsInfo.setColName(colName);
        return columnsInfo;
    }

    private static ArrayList<ColumnsInfo> testColumns() {
        ArrayList<ColumnsInfo> columns = new ArrayList<>(List.of(
                column(100, 1, "id"),
                column(100, 2, "name"),
                column(200, 1, "deptno"),
                column(200, 2, "deptname"),
                column(200, 3, "managerno"),
                column(300, 1, "empno"),
                column(300, 2, "empname")
        ));
        return columns;
    }

    @Test
    public void firstColumnPkResolvesPerTable() throws Exception {
        Gbase8sDdlRepository repository = new Gbase8sDdlRepository();
        ArrayList<ColumnsInfo> columns = testColumns();

        Assert.assertEquals("id",
                repository.getIndexCols(UNUSED_CONNECTION, "1 [0]", columns, 100, "GBase"),
                "table 100 pk maps to its own id");
        Assert.assertEquals("deptno",
                repository.getIndexCols(UNUSED_CONNECTION, "1 [0]", columns, 200, "GBase"),
                "table 200 pk maps to deptno, not the first table's id");
        Assert.assertEquals("empno",
                repository.getIndexCols(UNUSED_CONNECTION, "1 [0]", columns, 300, "GBase"),
                "table 300 pk maps to empno, not the first table's id");
    }

    @Test
    public void descIndexColumnResolvesPerTable() throws Exception {
        Gbase8sDdlRepository repository = new Gbase8sDdlRepository();
        Assert.assertEquals("deptno DESC",
                repository.getIndexCols(UNUSED_CONNECTION, "-1 [0]", testColumns(), 200, "GBase"),
                "desc index column resolves per table");
    }

    @Test
    public void compositePkResolvesColumnsInOrder() throws Exception {
        Gbase8sDdlRepository repository = new Gbase8sDdlRepository();
        Assert.assertEquals("deptno,deptname",
                repository.getIndexCols(UNUSED_CONNECTION, "1 [0], 2 [0]", testColumns(), 200, "GBase"),
                "composite pk maps both columns per table");
    }

    @Test
    public void unknownColumnFallsBackToEmpty() throws Exception {
        Gbase8sDdlRepository repository = new Gbase8sDdlRepository();
        Assert.assertEquals("\"\"",
                repository.getIndexCols(UNUSED_CONNECTION, "9 [0]", testColumns(), 200, "GBase"),
                "missing column number resolves to empty");
    }
}
