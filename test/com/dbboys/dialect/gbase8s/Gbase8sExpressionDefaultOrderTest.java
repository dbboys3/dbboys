package com.dbboys.dialect.gbase8s;

import com.dbboys.model.Table;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

/**
 * sysdefaultsexpr stores long default expressions in seqno-ordered rows.
 * Both single-table and whole-database export queries must preserve that order
 * before Java concatenates the fragments into DDL.
 */
public class Gbase8sExpressionDefaultOrderTest {

    @Test
    public void columnQueriesOrderExpressionFragmentsBySeqno() throws Exception {
        List<String> queries = new ArrayList<>();
        Connection connection = fakeConnection(queries);

        Method singleTableQuery = Gbase8sDdlRepository.class.getDeclaredMethod(
                "getColInfoInternal", Connection.class, Table.class);
        singleTableQuery.setAccessible(true);
        singleTableQuery.invoke(null, connection, new Table("bz_prompt"));

        Method allTablesQuery = Gbase8sDdlRepository.class.getDeclaredMethod(
                "getAllTableColumnsInfos", Connection.class, int.class);
        allTablesQuery.setAccessible(true);
        allTablesQuery.invoke(new Gbase8sDdlRepository(), connection, 0);

        String singleTableSql = findExpressionQuery(queries);
        String allTablesSql = findExpressionQuery(
                queries.subList(queries.indexOf(singleTableSql) + 1, queries.size()));

        Assert.assertContains(singleTableSql, "ORDER BY sc.colno, de.seqno",
                "single-table export preserves expression fragment order");
        Assert.assertNotContains(singleTableSql, "de.default::VARCHAR(254) || ' '",
                "single-table export does not insert spaces between expression fragments");
        Assert.assertContains(allTablesSql,
                "ORDER BY t.tabid ASC, sc.colno ASC, de.seqno ASC",
                "whole-database export preserves expression fragment order");
        Assert.assertNotContains(allTablesSql, "de.default::VARCHAR(254) || ' '",
                "whole-database export does not insert spaces between expression fragments");
    }

    @Test
    public void expressionChunksDropNulPaddingWithoutTrimmingSpaces() {
        Assert.assertEquals("'trailing ",
                Gbase8sDdlRepository.trimColDefChunk("'trailing \u0000\u0000", "E"),
                "expression chunk preserves a space at a chunk boundary");
        Assert.assertEquals("'trailing ",
                Gbase8sDdlRepository.trimColDefChunk("'trailing \u0000\u0000", "G"),
                "generated-column chunk preserves a space at a chunk boundary");
        Assert.assertEquals("0",
                Gbase8sDdlRepository.trimColDefChunk("0   ", "L"),
                "literal numeric value still trims padding spaces");
    }

    private static Connection fakeConnection(List<String> queries) {
        ResultSet emptyResultSet = (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> {
                    if ("next".equals(method.getName())) {
                        return false;
                    }
                    return null;
                });
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                (proxy, method, args) -> "executeQuery".equals(method.getName())
                        ? emptyResultSet : null);
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("prepareStatement".equals(method.getName())) {
                        queries.add((String) args[0]);
                        return statement;
                    }
                    return null;
                });
    }

    private static String findExpressionQuery(List<String> queries) {
        for (String sql : queries) {
            if (sql != null && sql.contains("LEFT JOIN sysdefaultsexpr")) {
                return sql;
            }
        }
        throw new AssertionError("sysdefaultsexpr column query was not executed");
    }
}
