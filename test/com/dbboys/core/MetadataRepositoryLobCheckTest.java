package com.dbboys.core;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class MetadataRepositoryLobCheckTest {

    @Test
    public void unqualifiedTableNameStripsSchemaAndQuotes() {
        Assert.assertEquals("t1", MetadataRepository.unqualifiedTableName("t1"), "plain name unchanged");
        Assert.assertEquals("t1", MetadataRepository.unqualifiedTableName("mydb.t1"), "schema prefix removed");
        Assert.assertEquals("t1", MetadataRepository.unqualifiedTableName("dbo.t1"), "dbo prefix removed");
        Assert.assertEquals("t1", MetadataRepository.unqualifiedTableName("\"S\".\"t1\""),
                "double-quoted qualified name unquoted");
        Assert.assertEquals("t1", MetadataRepository.unqualifiedTableName("`db`.`t1`"),
                "backtick qualified name unquoted");
        Assert.assertEquals("t1", MetadataRepository.unqualifiedTableName("[dbo].[t1]"),
                "bracket qualified name unquoted");
        Assert.assertEquals("", MetadataRepository.unqualifiedTableName(null), "null safe");
    }

    @Test
    public void defaultLobCheckDelegatesPerTableAndKeepsRequestedKeys() throws Exception {
        List<String> queried = new ArrayList<>();
        MetadataRepository repo = (MetadataRepository) Proxy.newProxyInstance(
                MetadataRepository.class.getClassLoader(),
                new Class<?>[]{MetadataRepository.class},
                (p, m, args) -> {
                    if (m.isDefault()) {
                        return java.lang.reflect.InvocationHandler.invokeDefault(p, m, args);
                    }
                    if ("getColumns".equals(m.getName())) {
                        String name = (String) args[1];
                        queried.add(name);
                        ArrayList<ColumnsInfo> cols = new ArrayList<>();
                        ColumnsInfo ci = new ColumnsInfo();
                        ci.setColName(name + "_c1");
                        ci.setColType("BLOB");
                        cols.add(ci);
                        return cols;
                    }
                    throw new UnsupportedOperationException(m.getName());
                });

        List<String> input = List.of("s.t_a", "s.t_b");
        Map<String, List<ColumnsInfo>> out = repo.getColumnsForLobCheck(null, "db", input);

        Assert.assertEquals(2, out.size(), "one entry per requested table name");
        Assert.assertEquals(input.get(0), out.keySet().iterator().next(), "first key matches input string");
        Assert.assertEquals("s.t_a_c1", out.get("s.t_a").get(0).getColName(),
                "lookup by original qualified key returns delegated result");
        Assert.assertEquals(List.of("s.t_a", "s.t_b"), queried,
                "default implementation delegates getColumns once per table name");
    }
}
