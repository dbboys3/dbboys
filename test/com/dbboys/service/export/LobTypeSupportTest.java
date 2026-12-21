package com.dbboys.service.export;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

public class LobTypeSupportTest {

    @Test
    public void mysqlVarbinaryIsNotLobButBlobFamiliesAre() {
        Assert.assertEquals(LobTypeSupport.Kind.NONE, LobTypeSupport.kindOf("VARBINARY(32)"),
                "MySQL VARBINARY is a bounded binary string, not a LOB");
        Assert.assertEquals(LobTypeSupport.Kind.NONE, LobTypeSupport.kindOf("BINARY(16)"),
                "MySQL BINARY is not a LOB");
        for (String type : new String[]{"TINYBLOB", "BLOB", "MEDIUMBLOB", "LONGBLOB"}) {
            Assert.assertEquals(LobTypeSupport.Kind.BINARY, LobTypeSupport.kindOf(type),
                    "MySQL binary LOB: " + type);
        }
        for (String type : new String[]{"TINYTEXT", "TEXT", "MEDIUMTEXT", "LONGTEXT"}) {
            Assert.assertEquals(LobTypeSupport.Kind.CHARACTER, LobTypeSupport.kindOf(type),
                    "MySQL character LOB: " + type);
        }
        Assert.assertEquals(LobTypeSupport.Kind.NONE, LobTypeSupport.kindOf("JSON"),
                "MySQL JSON is not classified as LOB");
    }

    @Test
    public void classifiesLobFamiliesAcrossSupportedDatabases() {
        for (String type : new String[]{
                "CLOB", "NCLOB", "DBCLOB", "CLOB2", "TEXT", "NTEXT", "LONGTEXT",
                "LONG", "LONG VARCHAR", "LONG NVARCHAR", "LONG VARGRAPHIC",
                "CHARACTER LARGE OBJECT", "NATIONAL CHARACTER LARGE OBJECT", "NCHAR LARGE OBJECT",
                "VARCHAR(MAX)", "NVARCHAR(MAX)", "TEXT(32767)"}) {
            Assert.assertEquals(LobTypeSupport.Kind.CHARACTER, LobTypeSupport.kindOf(type),
                    "character LOB: " + type);
        }
        for (String type : new String[]{
                "BYTE", "BYTEA", "BLOB", "TINYBLOB", "MEDIUMBLOB", "LONGBLOB", "IMAGE",
                "LONG RAW", "LONG VARBINARY", "LONG VARBINARY FOR BIT DATA",
                "LONG VARCHAR FOR BIT DATA", "BINARY LARGE OBJECT", "BFILE", "VARBINARY(MAX)"}) {
            Assert.assertEquals(LobTypeSupport.Kind.BINARY, LobTypeSupport.kindOf(type),
                    "binary LOB: " + type);
        }
        for (String type : new String[]{
                "VARCHAR(255)", "NVARCHAR(100)", "BINARY(16)", "VARBINARY(100)", "RAW(2000)",
                "JSON", "JSONB", "XML", "INT", "DECIMAL(18,4)", null, ""}) {
            Assert.assertEquals(LobTypeSupport.Kind.NONE, LobTypeSupport.kindOf(type),
                    "non-LOB type: " + type);
        }
    }
}
