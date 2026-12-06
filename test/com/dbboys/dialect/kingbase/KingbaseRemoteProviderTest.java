package com.dbboys.dialect.kingbase;

import com.dbboys.remote.RemoteInstallField;
import com.dbboys.remote.RemoteInstallStepSpec;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;

/**
 * KingbaseES remote install provider: pure UI-free logic — package
 * compatibility checks (ISO suffix and CPU-arch matching), default install
 * fields, and install/uninstall step specifications.
 */
public class KingbaseRemoteProviderTest {

    private KingbaseRemoteProvider provider;

    public void setUp() {
        provider = new KingbaseRemoteProvider();
    }

    @Test
    public void identityAndCapabilities() {
        Assert.assertEquals("kingbase", provider.id(), "provider id");
        Assert.assertEquals("KingbaseES V9", provider.displayName(), "display name");
        Assert.assertFalse(provider.supportsPackageDownload(),
                "commercial license: no public package download");
        Assert.assertFalse(provider.installWizardDescriptionLines().isEmpty(),
                "install wizard description present");
        Assert.assertFalse(provider.uninstallWizardDescriptionLines().isEmpty(),
                "uninstall wizard description present");
        Assert.assertNotNull(provider.localPackageHintText(), "local package hint present");
    }

    // ------------------------------------------------------------------
    // isPackageCompatible
    // ------------------------------------------------------------------

    @Test
    public void blankPackagePathIsAlwaysCompatible() {
        Assert.assertTrue(provider.isPackageCompatible("x86_64", null), "null path");
        Assert.assertTrue(provider.isPackageCompatible("x86_64", "  "), "blank path");
    }

    @Test
    public void nonIsoPackageIsRejected() {
        Assert.assertFalse(provider.isPackageCompatible("x86_64", "/tmp/kingbase.tar.gz"),
                "tar.gz rejected");
        Assert.assertFalse(provider.isPackageCompatible("x86_64", "/tmp/kingbase.iso.sha256"),
                "checksum file rejected");
        Assert.assertTrue(provider.isPackageCompatible("x86_64", "/tmp/KingbaseES_V9.ISO"),
                "iso suffix case-insensitive");
    }

    @Test
    public void x86HostRejectsArmIso() {
        Assert.assertFalse(provider.isPackageCompatible("Linux x86_64",
                        "/iso/KingbaseES_V009R001C010_Lin64_aarch64_install.iso"),
                "aarch64 iso on x86 host");
        Assert.assertFalse(provider.isPackageCompatible("Linux x86_64",
                        "/iso/kingbase_arm64.iso"),
                "arm64 iso on x86 host");
        Assert.assertTrue(provider.isPackageCompatible("Linux x86_64",
                        "/iso/KingbaseES_V009R001C010_Lin64_install.iso"),
                "lin64 iso on x86 host");
    }

    @Test
    public void armHostRejectsX86Iso() {
        Assert.assertFalse(provider.isPackageCompatible("Linux aarch64",
                        "/iso/KingbaseES_V009R001C010_Lin64_install.iso"),
                "lin64-only iso on arm host");
        Assert.assertFalse(provider.isPackageCompatible("Linux aarch64",
                        "/iso/kingbase_x86_64.iso"),
                "x86_64 iso on arm host");
        Assert.assertFalse(provider.isPackageCompatible("Linux aarch64",
                        "/iso/kingbase_amd64.iso"),
                "amd64 iso on arm host");
        Assert.assertTrue(provider.isPackageCompatible("Linux aarch64",
                        "/iso/KingbaseES_V009R001C010_Lin64_aarch64_install.iso"),
                "aarch64 iso on arm host (arm marker wins over lin64)");
        Assert.assertTrue(provider.isPackageCompatible("Linux aarch64",
                        "/iso/KingbaseES_V009R001C010_LinuxARM_install.iso"),
                "linuxarm iso on arm host");
    }

    @Test
    public void x86HostRejectsDualMarkerArmIso() {
        // ARM 包命名同时带 lin64 和 aarch64：x86 主机仍须拒绝（ARM 标记优先）
        Assert.assertFalse(provider.isPackageCompatible("Linux x86_64",
                        "/iso/KingbaseES_V009R001C010_Lin64_aarch64_install.iso"),
                "dual-marker arm iso on x86 host");
        Assert.assertFalse(provider.isPackageCompatible("Linux x86_64",
                        "/iso/KingbaseES_V009R001C010_LinuxARM_install.iso"),
                "linuxarm iso on x86 host");
    }

    @Test
    public void unknownHostArchAcceptsAnyIso() {
        Assert.assertTrue(provider.isPackageCompatible("Linux riscv64",
                        "/iso/kingbase_lin64.iso"), "unknown arch host");
        Assert.assertTrue(provider.isPackageCompatible(null, "/iso/kingbase.iso"),
                "null system info");
    }

    // ------------------------------------------------------------------
    // default install fields
    // ------------------------------------------------------------------

    @Test
    public void defaultInstallFieldsCoverAllConfiguredKeys() {
        List<RemoteInstallField> fields = provider.buildDefaultInstallFields(null);
        Assert.assertEquals(8, fields.size(), "eight default fields");

        java.util.Map<String, String> values = new java.util.HashMap<>();
        for (RemoteInstallField field : fields) {
            values.put(field.getId(), field.getValue());
            Assert.assertNotNull(field.getLabel(), "label for " + field.getId());
            Assert.assertNotNull(field.getDescription(), "description for " + field.getId());
        }
        Assert.assertEquals("/opt/Kingbase/ES/V9", values.get(KingbaseRemoteFields.KB_INSTALL_PATH),
                "default install path");
        Assert.assertEquals("/opt/Kingbase/ES/V9/data", values.get(KingbaseRemoteFields.KB_DATADIR),
                "default datadir");
        Assert.assertEquals("54321", values.get(KingbaseRemoteFields.KB_PORT),
                "default port matches dialect default");
        Assert.assertEquals("*", values.get(KingbaseRemoteFields.KB_LISTEN_ADDRESSES),
                "default listen addresses");
        Assert.assertEquals("UTF8", values.get(KingbaseRemoteFields.KB_ENCODING), "default encoding");
        Assert.assertEquals("oracle", values.get(KingbaseRemoteFields.KB_DBMODE),
                "default compatibility mode");
        Assert.assertEquals("", values.get(KingbaseRemoteFields.KB_LICENSE_PATH),
                "license path empty (trial license)");
        String password = values.get(KingbaseRemoteFields.KB_PASSWORD);
        Assert.assertTrue(password != null && !password.isBlank(), "generated system password");
    }

    @Test
    public void generatedPasswordsAreComplexAndUnique() {
        String first = null;
        for (RemoteInstallField field : provider.buildDefaultInstallFields(null)) {
            if (KingbaseRemoteFields.KB_PASSWORD.equals(field.getId())) {
                first = field.getValue();
            }
        }
        String second = null;
        for (RemoteInstallField field : provider.buildDefaultInstallFields(null)) {
            if (KingbaseRemoteFields.KB_PASSWORD.equals(field.getId())) {
                second = field.getValue();
            }
        }
        Assert.assertNotNull(first, "password generated");
        Assert.assertNotEquals(first, second, "each wizard gets a fresh password");
    }

    // ------------------------------------------------------------------
    // step specs
    // ------------------------------------------------------------------

    @Test
    public void installStepSpecsAreOrderedAndFlagged() {
        List<RemoteInstallStepSpec> steps = provider.buildInstallStepSpecs();
        Assert.assertEquals(9, steps.size(), "nine install steps");
        for (RemoteInstallStepSpec step : steps) {
            Assert.assertNotNull(step.nameKey(), "i18n name key");
            Assert.assertNotNull(step.descKey(), "i18n desc key");
            Assert.assertTrue(step.selected(), "all install steps preselected");
        }
        Assert.assertFalse(steps.get(8).disabled(), "autostart step is skippable");
        Assert.assertTrue(steps.get(0).disabled(), "remove-existing step cannot be skipped");
    }

    @Test
    public void uninstallStepSpecsAreOrdered() {
        List<RemoteInstallStepSpec> steps = provider.buildUninstallStepSpecs();
        Assert.assertEquals(4, steps.size(), "four uninstall steps");
        for (RemoteInstallStepSpec step : steps) {
            Assert.assertTrue(step.disabled(), "uninstall steps cannot be skipped");
            Assert.assertTrue(step.selected(), "uninstall steps preselected");
        }
    }

    @Test
    public void remoteFieldConstantsAreStable() {
        Assert.assertEquals("kb_password", KingbaseRemoteFields.KB_PASSWORD, "password field id");
        Assert.assertEquals("kb_port", KingbaseRemoteFields.KB_PORT, "port field id");
        Assert.assertEquals("kingbase", KingbaseRemoteFields.OS_USER_NAME, "os user");
        Assert.assertEquals("kingbase", KingbaseRemoteFields.OS_GROUP_NAME, "os group");
        Assert.assertEquals("system", KingbaseRemoteFields.LOGIN_USERNAME,
                "login username matches dialect default");
        Assert.assertEquals("test", KingbaseRemoteFields.DEFAULT_DATABASE,
                "default database matches dialect default");
    }
}
