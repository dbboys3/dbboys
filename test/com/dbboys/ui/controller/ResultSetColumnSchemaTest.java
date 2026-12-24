package com.dbboys.ui.controller;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.ResultSetMetaData;
import java.util.List;

public class ResultSetColumnSchemaTest {

    @Test
    public void columnSpecsReflectMetadataAndValueEquality() throws Exception {
        List<ResultSetColumnBuilder.ColumnSpec> s1 = ResultSetColumnBuilder.buildColumnSpecs(meta("ID", "NAME"));
        List<ResultSetColumnBuilder.ColumnSpec> s2 = ResultSetColumnBuilder.buildColumnSpecs(meta("ID", "NAME"));
        Assert.assertEquals(s1, s2, "identical metadata yields equal column specs");
        Assert.assertEquals(2, s1.size(), "two data columns described");
        Assert.assertEquals(1, s1.get(0).colIndex(), "1-based row list index for first data column");
        Assert.assertEquals("ID", s1.get(0).colName(), "first column label preserved");

        List<ResultSetColumnBuilder.ColumnSpec> renamed = ResultSetColumnBuilder.buildColumnSpecs(meta("ID2", "NAME"));
        Assert.assertNotEquals(s1, renamed, "label change produces different spec");
    }

    private static ResultSetMetaData meta(String c1, String c2) {
        String[] labels = {c1, c2};
        return (ResultSetMetaData) Proxy.newProxyInstance(
                ResultSetColumnSchemaTest.class.getClassLoader(),
                new Class<?>[]{ResultSetMetaData.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getColumnCount" -> 2;
                    case "getColumnLabel", "getColumnName" -> labels[(Integer) args[0] - 1];
                    case "getColumnTypeName" -> "VARCHAR";
                    case "getPrecision", "getDisplaySize" -> 10;
                    case "getScale" -> 0;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "MetaStub";
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }
}
