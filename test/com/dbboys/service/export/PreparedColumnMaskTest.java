package com.dbboys.service.export;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Types;
import java.util.List;
import java.util.Map;

public class PreparedColumnMaskTest {

    @Test
    public void preparedColumnMasksMatchLegacyValueFormattingOnNonRandomRules() throws Exception {
        Map<String, DataMaskSpec> specs = Map.of(
                "phone", new DataMaskSpec(DataMaskRule.PHONE, ""),
                "card", new DataMaskSpec(DataMaskRule.PARTIAL, "2,3"),
                "note", new DataMaskSpec(DataMaskRule.NULL, ""));
        DataMaskConfig config = new DataMaskConfig(specs);

        ResultSetMetaData meta = metaProxy(List.of("phone", "card", "note", "plain"), List.of("VARCHAR", "VARCHAR", "VARCHAR", "INT"));
        DataMasker.PreparedMask[] masks = DataMasker.compileColumnMasks(config, meta);

        Assert.assertEquals(5, masks.length, "1-based array sized columnCount+1");
        Assert.assertNotNull(masks[1], "phone column precompiled");
        Assert.assertNotNull(masks[2], "card column precompiled");
        Assert.assertNotNull(masks[3], "NULL rule column precompiled");
        Assert.assertNull(masks[4], "unmasked column has null prepared mask");

        String[] values = {"13812345678", "123456789", "secret", "42"};
        for (int row = 0; row < 5; row++) {
            for (int col = 1; col <= 4; col++) {
                final int c = col;
                ResultSet rs = rsProxy(values[c - 1]);
                if (masks[c] != null) {
                    DataMaskSpec legacySpec = DataMasker.activeSpecAt(config, meta, c);
                    Assert.assertEquals(DataMasker.readMaskedText(rs, c, legacySpec),
                            DataMasker.readPreparedText(rsProxy(values[c - 1]), c, masks[c]),
                            "masked text matches legacy for col " + c);
                    Assert.assertEquals(DataMasker.readMaskedSqlLiteral(rsProxy(values[c - 1]), c, legacySpec),
                            DataMasker.readPreparedSqlLiteral(rsProxy(values[c - 1]), c, masks[c]),
                            "masked sql literal matches legacy for col " + c);
                }
            }
        }
    }

    private static ResultSetMetaData metaProxy(List<String> labels, List<String> typeNames) {
        return (ResultSetMetaData) Proxy.newProxyInstance(
                PreparedColumnMaskTest.class.getClassLoader(),
                new Class<?>[]{ResultSetMetaData.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getColumnCount" -> labels.size();
                    case "getColumnLabel", "getColumnName" -> labels.get((Integer) args[0] - 1);
                    case "getColumnTypeName" -> typeNames.get((Integer) args[0] - 1);
                    case "getColumnType" -> "VARCHAR".equals(typeNames.get((Integer) args[0] - 1)) ? Types.VARCHAR : Types.INTEGER;
                    default -> 0;
                });
    }

    private static ResultSet rsProxy(String value) {
        return (ResultSet) Proxy.newProxyInstance(
                PreparedColumnMaskTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getString" -> value;
                    case "wasNull" -> value == null;
                    default -> null;
                });
    }
}
