package com.dbboys.dialect.oracle;

import com.dbboys.remote.RemoteInstallField;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Oracle remote-install field metadata used by the custom settings table. */
public class OracleRemoteProviderTest {

    @Test
    public void oracleCharacterSetsExposeGbkDropdownOption() {
        List<RemoteInstallField> fields = new OracleRemoteProvider().buildDefaultInstallFields(null);
        Map<String, RemoteInstallField> byId = fields.stream()
                .collect(Collectors.toMap(RemoteInstallField::getId, Function.identity()));

        RemoteInstallField charset = byId.get(OracleRemoteFields.ORACLE_CHARACTER_SET);
        Assert.assertNotNull(charset, "database character set field exists");
        Assert.assertEquals("AL32UTF8", charset.getValue(), "default database character set");
        Assert.assertTrue(charset.getOptions().contains("AL32UTF8"),
                "UTF-8 option remains available");
        Assert.assertTrue(charset.getOptions().contains("ZHS16GBK"),
                "GBK option is available for Oracle database character set");

        RemoteInstallField nationalCharset = byId.get(OracleRemoteFields.ORACLE_NATIONAL_CHARACTER_SET);
        Assert.assertNotNull(nationalCharset, "national character set field exists");
        Assert.assertTrue(nationalCharset.getOptions().contains("AL16UTF16"),
                "default national character set option");
    }
}
