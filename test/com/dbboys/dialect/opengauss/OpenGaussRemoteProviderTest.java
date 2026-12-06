package com.dbboys.dialect.opengauss;

import com.dbboys.remote.RemoteInstallField;
import com.dbboys.remote.RemoteInstallStepSpec;
import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.List;

/**
 * openGauss remote install provider: pure UI-free logic — package
 * compatibility checks (.tar.gz suffix and CPU-arch matching), default
 * install fields, and install/uninstall step specifications.
 */
public class OpenGaussRemoteProviderTest {

    private OpenGaussRemoteProvider provider;

    public void setUp() {
        provider = new OpenGaussRemoteProvider();
    }

    @Test
    public void identityAndCapabilities() {
        Assert.assertEquals("opengauss", provider.id(), "provider id");
        Assert.assertEquals("openGauss", provider.displayName(), "display name");
        Assert.assertFalse(provider.supportsPackageDownload(),
                "package is prepared manually: no auto download");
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
    public void nonTarGzPackageIsRejected() {
        Assert.assertFalse(provider.isPackageCompatible("x86_64", "/tmp/opengauss.iso"),
                "iso rejected");
        Assert.assertFalse(provider.isPackageCompatible("x86_64", "/tmp/opengauss.zip"),
                "zip rejected");
        Assert.assertTrue(provider.isPackageCompatible("x86_64",
                        "/tmp/openGauss-All-7.0.0-CentOS7-x86_64.TAR.GZ"),
                "tar.gz suffix case-insensitive");
        Assert.assertTrue(provider.isPackageCompatible("x86_64", "/tmp/opengauss.tgz"),
                "tgz accepted");
    }

    @Test
    public void x86HostRejectsArmPackage() {
        Assert.assertFalse(provider.isPackageCompatible("Linux x86_64",
                        "/pkg/openGauss-All-7.0.0-openEuler22.03-aarch64.tar.gz"),
                "aarch64 package on x86 host");
        Assert.assertFalse(provider.isPackageCompatible("Linux x86_64",
                        "/pkg/opengauss_arm64.tar.gz"),
                "arm64 package on x86 host");
        Assert.assertTrue(provider.isPackageCompatible("Linux x86_64",
                        "/root/openGauss-All-7.0.0-CentOS7-x86_64.tar.gz"),
                "x86_64 package on x86 host");
    }

    @Test
    public void armHostRejectsX86Package() {
        Assert.assertFalse(provider.isPackageCompatible("Linux aarch64",
                        "/pkg/openGauss-All-7.0.0-CentOS7-x86_64.tar.gz"),
                "x86_64 package on arm host");
        Assert.assertFalse(provider.isPackageCompatible("Linux aarch64",
                        "/pkg/opengauss_amd64.tar.gz"),
                "amd64 package on arm host");
        Assert.assertTrue(provider.isPackageCompatible("Linux aarch64",
                        "/pkg/openGauss-All-7.0.0-openEuler22.03-aarch64.tar.gz"),
                "aarch64 package on arm host");
    }

    @Test
    public void unknownHostArchAcceptsAnyPackage() {
        Assert.assertTrue(provider.isPackageCompatible("Linux riscv64",
                        "/pkg/opengauss_x86_64.tar.gz"), "unknown arch host");
        Assert.assertTrue(provider.isPackageCompatible(null, "/pkg/opengauss.tar.gz"),
                "null system info");
    }

    // ------------------------------------------------------------------
    // default install fields
    // ------------------------------------------------------------------

    @Test
    public void defaultInstallFieldsCoverAllConfiguredKeys() {
        List<RemoteInstallField> fields = provider.buildDefaultInstallFields(null);
        Assert.assertEquals(4, fields.size(), "four default fields");

        java.util.Map<String, String> values = new java.util.HashMap<>();
        for (RemoteInstallField field : fields) {
            values.put(field.getId(), field.getValue());
            Assert.assertNotNull(field.getLabel(), "label for " + field.getId());
            Assert.assertNotNull(field.getDescription(), "description for " + field.getId());
        }
        Assert.assertEquals("/opt/opengauss", values.get(OpenGaussRemoteFields.OG_INSTALL_PATH),
                "default install path");
        Assert.assertEquals("5432", values.get(OpenGaussRemoteFields.OG_PORT),
                "default port matches dialect default");
        Assert.assertEquals("*", values.get(OpenGaussRemoteFields.OG_LISTEN_ADDRESSES),
                "default listen addresses");
        String password = values.get(OpenGaussRemoteFields.OG_PASSWORD);
        Assert.assertTrue(password != null && password.length() >= 8,
                "generated database password meets the 8-char minimum");
    }

    @Test
    public void generatedPasswordMeetsOpenGaussComplexity() {
        // gs_install 要求 8-16 位、四类字符至少三类（生成的密码覆盖全部四类）
        for (RemoteInstallField field : provider.buildDefaultInstallFields(null)) {
            if (!OpenGaussRemoteFields.OG_PASSWORD.equals(field.getId())) {
                continue;
            }
            String password = field.getValue();
            Assert.assertTrue(password.length() >= 8 && password.length() <= 16,
                    "password length 8-16, was " + password.length());
            Assert.assertTrue(password.chars().anyMatch(Character::isUpperCase), "has uppercase");
            Assert.assertTrue(password.chars().anyMatch(Character::isLowerCase), "has lowercase");
            Assert.assertTrue(password.chars().anyMatch(Character::isDigit), "has digit");
            Assert.assertTrue(password.chars().anyMatch(c -> !Character.isLetterOrDigit(c)),
                    "has symbol");
            Assert.assertNotEquals(OpenGaussRemoteFields.LOGIN_USERNAME, password,
                    "password must not equal the username");
        }
    }

    // ------------------------------------------------------------------
    // step specs
    // ------------------------------------------------------------------

    @Test
    public void installStepSpecsAreOrderedAndFlagged() {
        List<RemoteInstallStepSpec> steps = provider.buildInstallStepSpecs();
        Assert.assertEquals(8, steps.size(), "eight install steps");
        for (RemoteInstallStepSpec step : steps) {
            Assert.assertNotNull(step.nameKey(), "i18n name key");
            Assert.assertNotNull(step.descKey(), "i18n desc key");
            Assert.assertTrue(step.selected(), "all install steps preselected");
        }
        Assert.assertFalse(steps.get(7).disabled(), "autostart step is skippable");
        Assert.assertTrue(steps.get(0).disabled(), "remove-existing step cannot be skipped");
    }

    @Test
    public void uninstallStepSpecsAreOrdered() {
        List<RemoteInstallStepSpec> steps = provider.buildUninstallStepSpecs();
        Assert.assertEquals(4, steps.size(), "four uninstall steps");
        for (RemoteInstallStepSpec step : steps) {
            Assert.assertNotNull(step.nameKey(), "i18n name key");
            Assert.assertNotNull(step.descKey(), "i18n desc key");
        }
    }
}
