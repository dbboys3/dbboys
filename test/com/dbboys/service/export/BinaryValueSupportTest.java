package com.dbboys.service.export;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import com.dbboys.ui.controller.ResultSetFetchHelper;

import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

public class BinaryValueSupportTest {

    @Test
    public void classifiesBoundedBinarySeparatelyFromLobs() {
        for (String type : new String[]{"RAW(32)", "BINARY(16)", "VARBINARY(32)",
                "VARCHAR(32) FOR BIT DATA"}) {
            Assert.assertTrue(BinaryValueSupport.isScalarBinaryType(type),
                    "bounded binary type: " + type);
            Assert.assertTrue(BinaryValueSupport.isBinaryTransferType(type),
                    "binary transfer type: " + type);
        }
        Assert.assertFalse(BinaryValueSupport.isScalarBinaryType("VARBINARY(MAX)"),
                "SQL Server VARBINARY(MAX) is a LOB");
        Assert.assertFalse(BinaryValueSupport.isScalarBinaryType("BLOB"),
                "BLOB is a LOB");
        Assert.assertFalse(BinaryValueSupport.isScalarBinaryType("VARCHAR(32)"),
                "ordinary character string is not binary");
    }

    @Test
    public void formatsBinaryLiteralsByTargetDatabase() {
        byte[] bytes = new byte[]{0x01, (byte) 0xAB, 0x0F};
        Assert.assertEquals("X'01AB0F'", BinaryValueSupport.sqlHexLiteral(bytes, "MYSQL"), "MySQL");
        Assert.assertEquals("0x01AB0F", BinaryValueSupport.sqlHexLiteral(bytes, "SQLSERVER"), "SQL Server");
        Assert.assertEquals("HEXTORAW('01AB0F')", BinaryValueSupport.sqlHexLiteral(bytes, "ORACLE"), "Oracle");
        Assert.assertEquals("'01AB0F'", BinaryValueSupport.sqlHexLiteral(bytes, "GBASE 8S"), "GBase 8s");
        Assert.assertEquals("decode('01AB0F','hex')",
                BinaryValueSupport.sqlHexLiteral(bytes, "POSTGRESQL"), "PostgreSQL");
        Assert.assertEquals("base64:AasP", BinaryValueSupport.toBase64Prefixed(bytes), "base64");
        Assert.assertEquals("01AB0F", BinaryValueSupport.toHex(bytes), "hex");
    }

    @Test
    public void gbaseHexTextGetBytesDoesNotDoubleEncodeRawValue() throws Exception {
        byte[] asciiHexFromDriver = "ABCD".getBytes(StandardCharsets.US_ASCII);
        ResultSet rs = (ResultSet) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getString" -> "ABCD";
                    case "getBytes", "getObject" -> asciiHexFromDriver;
                    case "wasNull" -> false;
                    default -> null;
                });

        byte[] actual = BinaryValueSupport.readBinaryBytes(rs, 1, "VARBINARY(20)", "GBASE 8S");
        Assert.assertEquals("ABCD", BinaryValueSupport.toHex(actual),
                "GBase hex text is decoded before display/export encoding");
        Assert.assertEquals("'ABCD'", BinaryValueSupport.sqlHexLiteral(actual, "GBASE 8S"),
                "GBase SQL literal keeps one hex layer");
    }

    @Test
    public void queryAndSqlWriterUseHexForVarbinaryAndRaw() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
             Statement statement = conn.createStatement()) {
            statement.execute("CREATE TABLE binary_values (r RAW(32), v VARBINARY(32))");
            statement.execute("INSERT INTO binary_values VALUES (X'01AB', X'01AB')");

            try (ResultSet rs = statement.executeQuery("SELECT r, v FROM binary_values")) {
                ResultSetFetchHelper.FetchResult fetched =
                        ResultSetFetchHelper.fetchRows(rs, 10, null, 2, null);
                Assert.assertEquals("01AB", fetched.rows().get(0).get(1),
                        "RAW query value displayed as uppercase hex");
                Assert.assertEquals("01AB", fetched.rows().get(0).get(2),
                        "VARBINARY query value displayed as uppercase hex");
            }

            StringWriter sql = new StringWriter();
            SqlInsertWriter.writeFromQuery(
                    conn, "SELECT v FROM binary_values", sql, 1, null, null,
                    "binary_values", null, DataMaskConfig.none(), null);
            Assert.assertEquals("insert into binary_values values(X'01AB');\n", sql.toString(),
                    "SQL export uses a binary hex literal instead of driver-decoded getString");
        }
    }

}
