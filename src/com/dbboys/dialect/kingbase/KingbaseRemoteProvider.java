package com.dbboys.dialect.kingbase;

import com.dbboys.ui.component.CustomInlineCssTextArea;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.Connect;
import com.dbboys.remote.*;
import com.dbboys.remote.wizard.RemoteInstallWizard;
import com.dbboys.remote.wizard.RemoteUninstallWizard;
import javafx.stage.Stage;

import java.util.ArrayList;
import java.util.List;

public final class KingbaseRemoteProvider implements RemoteDatabaseProvider {
    @Override
    public String id() {
        return "kingbase";
    }

    @Override
    public String displayName() {
        return "KingbaseES V9";
    }

    @Override
    public boolean supportsPackageDownload() {
        return false; // KingbaseES requires a commercial license; no public package download
    }

    @Override
    public List<String> installWizardDescriptionLines() {
        return List.of(
                I18n.t("remote.install.kingbase.desc.item1", "1. Remote install supports Linux/Unix only, not Windows."),
                I18n.t("remote.install.kingbase.desc.item2", "2. Prepare the KingbaseES V9 install ISO (e.g. KingbaseES_V009R001C010_Lin64_install.iso); upload it from local or fill in its remote path."),
                I18n.t("remote.install.kingbase.desc.item3", "3. The wizard mounts the ISO and runs the official installer in silent mode; without a license file the built-in trial license is used."),
                I18n.t("remote.install.kingbase.desc.item4", "4. Afterwards the wizard initializes the data directory, configures remote access (kingbase.conf/sys_hba.conf), starts KingbaseES, and verifies the connection.")
        );
    }

    @Override
    public List<String> uninstallWizardDescriptionLines() {
        return List.of(
                I18n.t("remote.uninstall.kingbase.desc.item1", "1. Remote uninstall supports Linux/Unix only, not Windows."),
                I18n.t("remote.uninstall.kingbase.desc.item2", "2. Remote uninstall stops KingbaseES, and removes the service, install/data directories, and the kingbase user/group.")
        );
    }

    @Override
    public String localPackageHintText() {
        return I18n.t("remote.install.kingbase.package.local_hint", "Select the KingbaseES V9 install ISO (.iso).");
    }

    @Override
    public boolean isPackageCompatible(String systemInfoText, String packagePath) {
        if (packagePath == null || packagePath.isBlank()) {
            return true;
        }
        String info = systemInfoText == null ? "" : systemInfoText.toLowerCase();
        Boolean hostIsArm = info.contains("aarch64") || info.contains("arm64") ? Boolean.TRUE
                : info.contains("x86_64") || info.contains("amd64") ? Boolean.FALSE : null;
        for (String path : packagePath.trim().split("\\s+")) {
            String lower = path.toLowerCase();
            if (!lower.endsWith(".iso")) {
                return false;
            }
            if (hostIsArm == null) {
                continue;
            }
            // ARM 标记优先：ARM 安装包命名形如 KingbaseES_..._Lin64_aarch64_install.iso，
            // 同时带有 lin64 与 aarch64；若先看 lin64 会把合法的 ARM 包误判为 x86。
            boolean armPackage = lower.contains("aarch64") || lower.contains("arm64")
                    || lower.contains("linuxarm");
            boolean x86Package = !armPackage && (lower.contains("x86_64") || lower.contains("amd64")
                    || lower.contains("lin64"));
            if (hostIsArm && x86Package) {
                return false;
            }
            if (!hostIsArm && armPackage) {
                return false;
            }
        }
        return true;
    }

    @Override
    public List<RemoteInstallField> buildDefaultInstallFields(RemoteHostProfile hostProfile) {
        List<RemoteInstallField> fields = new ArrayList<>();
        fields.add(new RemoteInstallField(KingbaseRemoteFields.KB_PASSWORD, I18n.t("remote.install.kingbase.cfg.password.name", "system password"), RemotePasswordUtil.generateComplexPassword(), I18n.t("remote.install.kingbase.cfg.password.desc", "Password for the system superuser. Keep it strong.")));
        fields.add(new RemoteInstallField(KingbaseRemoteFields.KB_INSTALL_PATH, I18n.t("remote.install.kingbase.cfg.install_path.name", "Install path"), "/opt/Kingbase/ES/V9", I18n.t("remote.install.kingbase.cfg.install_path.desc", "Directory KingbaseES is installed into (INSTALL_PATH in silent.cfg).")));
        fields.add(new RemoteInstallField(KingbaseRemoteFields.KB_DATADIR, I18n.t("remote.install.kingbase.cfg.datadir.name", "datadir"), "/opt/Kingbase/ES/V9/data", I18n.t("remote.install.kingbase.cfg.datadir.desc", "KingbaseES data directory (KINGBASE_DATA). It will be created and initialized by initdb.")));
        fields.add(new RemoteInstallField(KingbaseRemoteFields.KB_PORT, I18n.t("remote.install.kingbase.cfg.port.name", "Port"), "54321", I18n.t("remote.install.kingbase.cfg.port.desc", "KingbaseES listen port.")));
        fields.add(new RemoteInstallField(KingbaseRemoteFields.KB_LISTEN_ADDRESSES, I18n.t("remote.install.kingbase.cfg.listen_addresses.name", "Listen addresses"), "*", I18n.t("remote.install.kingbase.cfg.listen_addresses.desc", "Use * to listen on all interfaces.")));
        fields.add(new RemoteInstallField(KingbaseRemoteFields.KB_ENCODING, I18n.t("remote.install.kingbase.cfg.encoding.name", "Encoding"), "UTF8", I18n.t("remote.install.kingbase.cfg.encoding.desc", "Default database cluster encoding, e.g. UTF8.")));
        fields.add(new RemoteInstallField(KingbaseRemoteFields.KB_DBMODE, I18n.t("remote.install.kingbase.cfg.dbmode.name", "Compatibility mode"), "oracle", I18n.t("remote.install.kingbase.cfg.dbmode.desc", "Default compatibility mode for the initialized instance (initdb --dbmode), e.g. oracle, mysql or pg. Leave empty for the initdb default (oracle).")));
        fields.add(new RemoteInstallField(KingbaseRemoteFields.KB_LICENSE_PATH, I18n.t("remote.install.kingbase.cfg.license.name", "License path (remote)"), "", I18n.t("remote.install.kingbase.cfg.license.desc", "Optional remote path of the KingbaseES license file. Leave empty to use the built-in trial license.")));
        return fields;
    }

    @Override
    public List<RemoteInstallStepSpec> buildInstallStepSpecs() {
        return List.of(
                new RemoteInstallStepSpec("remote.install.kingbase.step1.name", "Remove Existing KingbaseES", "remote.install.kingbase.step1.desc", "Stop KingbaseES and remove the previous service, install/data directories, and the kingbase user.", true, true),
                new RemoteInstallStepSpec("remote.install.kingbase.step2.name", "Check Dependencies", "remote.install.kingbase.step2.desc", "Check the install ISO, the optional license file, and the mount/umount tools.", true, true),
                new RemoteInstallStepSpec("remote.install.kingbase.step3.name", "Mount ISO", "remote.install.kingbase.step3.desc", "Create the kingbase user, prepare the install/data directories, and mount the install ISO.", true, true),
                new RemoteInstallStepSpec("remote.install.kingbase.silent_install.name", "Silent Install", "remote.install.kingbase.silent_install.desc", "Run the official installer in silent mode (setup.sh -i silent) to deploy the server binaries, then unmount the ISO.", true, true),
                new RemoteInstallStepSpec("remote.install.kernel_tuning.name", "Tune Kernel Parameters", "remote.install.kernel_tuning.desc", "Disable the firewall, tune kernel parameters (sysctl.conf) and resource limits (limits.conf) for the database OS user.", true, true),
                new RemoteInstallStepSpec("remote.install.kingbase.step4.name", "Initialize Instance", "remote.install.kingbase.step4.desc", "Run initdb as the kingbase user to create the data directory with the configured encoding and compatibility mode (--dbmode).", true, true),
                new RemoteInstallStepSpec("remote.install.kingbase.step5.name", "Configure Instance", "remote.install.kingbase.step5.desc", "Write listen_addresses/port to kingbase.conf and allow remote password login in sys_hba.conf.", true, true),
                new RemoteInstallStepSpec("remote.install.kingbase.step6.name", "Start And Verify", "remote.install.kingbase.step6.desc", "Create the systemd service, start KingbaseES, and verify the connection.", true, true),
                new RemoteInstallStepSpec("remote.install.kingbase.step7.name", "Enable Autostart", "remote.install.kingbase.step7.desc", "Enable the systemd service for automatic startup.", true, false)
        );
    }

    @Override
    public List<RemoteInstallStepSpec> buildUninstallStepSpecs() {
        return List.of(
                new RemoteInstallStepSpec("remote.uninstall.kingbase.step1.name", "Stop KingbaseES", "remote.uninstall.kingbase.step1.desc", "Stop the kingbase service and kill remaining kingbase processes.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.kingbase.step2.name", "Remove Service", "remote.uninstall.kingbase.step2.desc", "Disable and remove the systemd service created by the wizard.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.kingbase.step3.name", "Remove Directories", "remote.uninstall.kingbase.step3.desc", "Remove the install and data directories.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.kingbase.step4.name", "Remove User And Group", "remote.uninstall.kingbase.step4.desc", "Delete the kingbase user and kingbase group.", true, true)
        );
    }

    @Override
    public void executeInstallStep(int stepNo, RemoteInstallExecutionContext context) throws Exception {
        KingbaseRemoteWorkflow.executeInstallStep(stepNo, context);
    }

    @Override
    public void afterInstallSteps(RemoteInstallExecutionContext context) throws Exception {
        KingbaseRemoteWorkflow.afterInstallSteps(context);
    }

    @Override
    public void populateInstallResult(RemoteInstallExecutionContext context, CustomInlineCssTextArea databaseInfoArea) throws Exception {
        KingbaseRemoteWorkflow.populateInstallResult(context, databaseInfoArea);
    }

    @Override
    public Connect buildInstalledConnect(RemoteInstallExecutionContext context) {
        return KingbaseRemoteWorkflow.buildInstalledConnect(context);
    }

    @Override
    public void executeUninstallStep(int stepNo, RemoteUninstallExecutionContext context) throws Exception {
        KingbaseRemoteWorkflow.executeUninstallStep(stepNo, context);
    }

    @Override
    public void startInstallWizard(Stage parent) {
        RemoteInstallWizard.startWizard(parent, this);
    }

    @Override
    public void startUninstallWizard(Stage parent) {
        RemoteUninstallWizard.startWizard(parent, this);
    }
}
