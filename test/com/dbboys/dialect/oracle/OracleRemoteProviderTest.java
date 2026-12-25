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

    @Test
    public void oracleExposesSingleUsedDataFileDirectoryField() {
        List<RemoteInstallField> fields = new OracleRemoteProvider().buildDefaultInstallFields(null);
        Map<String, RemoteInstallField> byId = fields.stream()
                .collect(Collectors.toMap(RemoteInstallField::getId, Function.identity()));

        Assert.assertNotNull(byId.get(OracleRemoteFields.ORACLE_DATA_DIR),
                "data directory field exists");
        Assert.assertNull(byId.get("oracle_default_tablespace_datafile"),
                "unused default tablespace datafile field is not shown");

        List<String> ids = fields.stream().map(RemoteInstallField::getId).toList();
        Assert.assertEquals(ids.indexOf(OracleRemoteFields.ORACLE_DATA_DIR) + 1,
                ids.indexOf(OracleRemoteFields.ORACLE_RECOVERY_AREA),
                "recovery area sits directly below data file directory");
    }

    @Test
    public void oracleRemoteBrowseExpandsRpmAndZipCompanions() {
        List<String> dirFiles = List.of(
                "oracle-database-preinstall-19c-1.0-1.el7.x86_64.rpm",
                "oracle-database-ee-19c-1.0-1.el7.x86_64.rpm",
                "readme.txt",
                "LINUX.X64_193000_db_home.zip",
                "patches.zip",
                "another_database_patch.zip");

        List<String> rpms = OracleRemoteProvider.expandCompanionPackageNames(
                "oracle-database-ee-19c-1.0-1.el7.x86_64.rpm", dirFiles);
        Assert.assertEquals(List.of(
                "oracle-database-ee-19c-1.0-1.el7.x86_64.rpm",
                "oracle-database-preinstall-19c-1.0-1.el7.x86_64.rpm"), rpms,
                "rpm selection includes oracle-database rpms only, selected first");

        List<String> zips = OracleRemoteProvider.expandCompanionPackageNames(
                "LINUX.X64_193000_db_home.zip", dirFiles);
        Assert.assertEquals(List.of(
                "LINUX.X64_193000_db_home.zip",
                "another_database_patch.zip"), zips,
                "zip selection includes *database*.zip companions and keeps selected first");
    }
}
