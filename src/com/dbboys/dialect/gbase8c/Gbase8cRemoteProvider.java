package com.dbboys.dialect.gbase8c;

import com.dbboys.ui.component.CustomInlineCssTextArea;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.Connect;
import com.dbboys.remote.*;
import com.dbboys.remote.wizard.RemoteInstallWizard;
import com.dbboys.remote.wizard.RemoteUninstallWizard;
import javafx.stage.Stage;

import java.util.ArrayList;
import java.util.List;

public final class Gbase8cRemoteProvider implements RemoteDatabaseProvider {
    @Override
    public String id() {
        return "gbase8c";
    }

    @Override
    public String displayName() {
        return "GBase 8c V6";
    }

    @Override
    public boolean supportsPackageDownload() {
        return false; // GBase 8c requires a commercial license; no public package download
    }

    @Override
    public List<String> installWizardDescriptionLines() {
        return List.of(
                I18n.t("remote.install.gbase8c.desc.item1", "1. Remote install supports Linux/Unix only, not Windows."),
                I18n.t("remote.install.gbase8c.desc.item2", "2. Prepare the GBase 8c V6 single-node install package (e.g. GBase8cV6_S6.0.0B26_CentOS_x86_64.tar.gz); upload it from local or fill in its remote path."),
                I18n.t("remote.install.gbase8c.desc.item3", "3. The wizard follows the official GBase 8c V6 deployment guide: as the gbase user, extract the package under /home/gbase/gbase_package and run install.sh single; then generate cluster_config.xml (single node, one DN), run gs_preinstall as root and gs_install as the gbase user."),
                I18n.t("remote.install.gbase8c.desc.item4", "4. Afterwards the wizard configures postgresql.conf/pg_hba.conf, creates a systemd service, starts GBase 8c, and verifies the connection.")
        );
    }

    @Override
    public List<String> uninstallWizardDescriptionLines() {
        return List.of(
                I18n.t("remote.uninstall.gbase8c.desc.item1", "1. Remote uninstall supports Linux/Unix only, not Windows."),
                I18n.t("remote.uninstall.gbase8c.desc.item2", "2. Remote uninstall stops GBase 8c, and removes the service, install/data directories, and the gbase user/group.")
        );
    }

    @Override
    public String localPackageHintText() {
        return I18n.t("remote.install.gbase8c.package.local_hint", "Select the GBase 8c V6 install package (.tar.gz).");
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
            if (!lower.endsWith(".tar.gz") && !lower.endsWith(".tgz")) {
                return false;
            }
            if (hostIsArm == null) {
                continue;
            }
            // GBase 8c 包名形如 GBase8cV5_S5.0.0B26_CentOS_x86_64.tar.gz / ..._aarch64.tar.gz
            boolean armPackage = lower.contains("aarch64") || lower.contains("arm64");
            boolean x86Package = !armPackage && (lower.contains("x86_64") || lower.contains("amd64"));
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
        fields.add(new RemoteInstallField(Gbase8cRemoteFields.GC_PASSWORD, I18n.t("remote.install.gbase8c.cfg.password.name", "database password"), RemotePasswordUtil.generateComplexPassword(), I18n.t("remote.install.gbase8c.cfg.password.desc", "Initial database password for gs_install. 8-16 chars, at least 3 of: uppercase, lowercase, digits, symbols.")));
        fields.add(new RemoteInstallField(Gbase8cRemoteFields.GC_INSTALL_PATH, I18n.t("remote.install.gbase8c.cfg.install_path.name", "Install path"), "/opt/gbase8c", I18n.t("remote.install.gbase8c.cfg.install_path.desc", "Cluster install root; app/log/om/tmp/corefile/data subdirectories are created inside it (gaussdbAppPath/gaussdbLogPath/gaussdbToolPath/dataNode1 in cluster_config.xml).")));
        fields.add(new RemoteInstallField(Gbase8cRemoteFields.GC_PORT, I18n.t("remote.install.gbase8c.cfg.port.name", "Port"), "15400", I18n.t("remote.install.gbase8c.cfg.port.desc", "GBase 8c listen port (-p of install.sh).")));
        fields.add(new RemoteInstallField(Gbase8cRemoteFields.GC_LISTEN_ADDRESSES, I18n.t("remote.install.gbase8c.cfg.listen_addresses.name", "Listen addresses"), "*", I18n.t("remote.install.gbase8c.cfg.listen_addresses.desc", "Use * to listen on all interfaces.")));
        return fields;
    }

    @Override
    public List<RemoteInstallStepSpec> buildInstallStepSpecs() {
        return List.of(
                new RemoteInstallStepSpec("remote.install.gbase8c.step1.name", "Remove Existing GBase 8c", "remote.install.gbase8c.step1.desc", "Stop GBase 8c and remove the previous service, install/package directories, and the gbase user/group.", true, true),
                new RemoteInstallStepSpec("remote.install.gbase8c.step2.name", "Check Dependencies", "remote.install.gbase8c.step2.desc", "Check the install package, the tar tool, the port, the hostname, and the password complexity.", true, true),
                new RemoteInstallStepSpec("remote.install.gbase8c.step3.name", "Extract And Generate Cluster Config", "remote.install.gbase8c.step3.desc", "Create the gbase user, tune kernel.sem, extract the package as gbase under /home/gbase/gbase_package, run install.sh single, and generate cluster_config.xml (single node, one DN).", true, true),
                new RemoteInstallStepSpec("remote.install.gbase8c.step4.name", "Preinstall (gs_preinstall)", "remote.install.gbase8c.step4.desc", "Run gs_preinstall as root from the script/ directory to prepare the OS environment and om tooling.", true, true),
                new RemoteInstallStepSpec("remote.install.gbase8c.step5.name", "Install And Configure (gs_install)", "remote.install.gbase8c.step5.desc", "Run gs_install as the gbase user, then write listen_addresses to postgresql.conf and allow remote password login in pg_hba.conf.", true, true),
                new RemoteInstallStepSpec("remote.install.gbase8c.step6.name", "Start And Verify", "remote.install.gbase8c.step6.desc", "Create the systemd service, start GBase 8c, and verify the connection.", true, true),
                new RemoteInstallStepSpec("remote.install.gbase8c.step7.name", "Enable Autostart", "remote.install.gbase8c.step7.desc", "Enable the systemd service for automatic startup.", true, false)
        );
    }

    @Override
    public List<RemoteInstallStepSpec> buildUninstallStepSpecs() {
        return List.of(
                new RemoteInstallStepSpec("remote.uninstall.gbase8c.step1.name", "Stop GBase 8c", "remote.uninstall.gbase8c.step1.desc", "Stop the gbase8c service and kill remaining gaussdb processes.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.gbase8c.step2.name", "Remove Service", "remote.uninstall.gbase8c.step2.desc", "Disable and remove the systemd service created by the wizard.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.gbase8c.step3.name", "Remove Directories", "remote.uninstall.gbase8c.step3.desc", "Remove the install and data directories.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.gbase8c.step4.name", "Remove User And Group", "remote.uninstall.gbase8c.step4.desc", "Delete the gbase user and gbase group.", true, true)
        );
    }

    @Override
    public void executeInstallStep(int stepNo, RemoteInstallExecutionContext context) throws Exception {
        Gbase8cRemoteWorkflow.executeInstallStep(stepNo, context);
    }

    @Override
    public void afterInstallSteps(RemoteInstallExecutionContext context) throws Exception {
        Gbase8cRemoteWorkflow.afterInstallSteps(context);
    }

    @Override
    public void populateInstallResult(RemoteInstallExecutionContext context, CustomInlineCssTextArea databaseInfoArea) throws Exception {
        Gbase8cRemoteWorkflow.populateInstallResult(context, databaseInfoArea);
    }

    @Override
    public Connect buildInstalledConnect(RemoteInstallExecutionContext context) {
        return Gbase8cRemoteWorkflow.buildInstalledConnect(context);
    }

    @Override
    public void executeUninstallStep(int stepNo, RemoteUninstallExecutionContext context) throws Exception {
        Gbase8cRemoteWorkflow.executeUninstallStep(stepNo, context);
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
