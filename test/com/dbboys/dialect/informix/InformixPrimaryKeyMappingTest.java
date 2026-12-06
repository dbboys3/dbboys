package com.dbboys.dialect.informix;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

/**
 * Verifies that Informix primary-key index columns are resolved against the
 * owning table's own column list. Unlike GBase 8S, Informix exports each table
 * separately, so each table passes its own column names to getIdxCols; these
 * tests lock in that behavior so a future refactor cannot reuse a global column
 * list and turn every first-column PK into the first table's {@code id}.
 */
public class InformixPrimaryKeyMappingTest {

    private static final Connection UNUSED_CONNECTION = (Connection) Proxy.newProxyInstance(
            Connection.class.getClassLoader(),
            new Class<?>[]{Connection.class},
            (proxy, method, args) -> {
                throw new UnsupportedOperationException("connection should not be used for plain index columns");
            });

    private static ArrayList<String> columns(String... names) {
        return new ArrayList<>(List.of(names));
    }

    @Test
    public void firstColumnPkResolvesPerTable() throws Exception {
        Assert.assertEquals("id",
                InformixDdlRepository.getIdxCols(UNUSED_CONNECTION, "1 [0]", columns("id", "name"), "GBase"),
                "table with id column keeps its own pk");
        Assert.assertEquals("deptno",
                InformixDdlRepository.getIdxCols(UNUSED_CONNECTION, "1 [0]", columns("deptno", "deptname", "managerno"), "GBase"),
                "table without id column maps pk to deptno");
        Assert.assertEquals("empno",
                InformixDdlRepository.getIdxCols(UNUSED_CONNECTION, "1 [0]", columns("empno", "empname"), "GBase"),
                "second table without id column maps pk to empno");
    }

    @Test
    public void descIndexColumnResolvesPerTable() throws Exception {
        Assert.assertEquals("deptno DESC",
                InformixDdlRepository.getIdxCols(UNUSED_CONNECTION, "-1 [0]", columns("deptno", "deptname"), "GBase"),
                "desc index column resolves against the table's own list");
    }

    @Test
    public void compositePkResolvesColumnsInOrder() throws Exception {
        Assert.assertEquals("deptno,deptname",
                InformixDdlRepository.getIdxCols(UNUSED_CONNECTION, "1 [0], 2 [0]", columns("deptno", "deptname", "managerno"), "GBase"),
                "composite pk maps both columns in index order");
    }
}
