package com.dbboys.dialect.opengauss;

import com.dbboys.ui.component.CustomInlineCssTextArea;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.Connect;
import com.dbboys.remote.*;
import com.dbboys.remote.wizard.RemoteInstallWizard;
import com.dbboys.remote.wizard.RemoteUninstallWizard;
import javafx.stage.Stage;

import java.util.ArrayList;
import java.util.List;

public final class OpenGaussRemoteProvider implements RemoteDatabaseProvider {
    @Override
    public String id() {
        return "opengauss";
    }

    @Override
    public String displayName() {
        return "openGauss";
    }

    @Override
    public boolean supportsPackageDownload() {
        return false; // 安装包需从 openGauss 官网手动下载后填写本地/远程路径
    }

    @Override
    public List<String> installWizardDescriptionLines() {
        return List.of(
                I18n.t("remote.install.opengauss.desc.item1", "1. Remote install supports Linux/Unix only, not Windows."),
                I18n.t("remote.install.opengauss.desc.item2", "2. Prepare the openGauss-All single-node install package (e.g. openGauss-All-7.0.0-CentOS7-x86_64.tar.gz); upload it from local or fill in its remote path."),
                I18n.t("remote.install.opengauss.desc.item3", "3. The wizard follows the official deployment guide: create the omm user, extract the All/OM packages, generate the single-node cluster_config.xml, then run gs_preinstall (root) and gs_install (omm)."),
                I18n.t("remote.install.opengauss.desc.item4", "4. Afterwards the wizard configures postgresql.conf/pg_hba.conf, creates a systemd service, starts openGauss, and verifies the connection.")
        );
    }

    @Override
    public List<String> uninstallWizardDescriptionLines() {
        return List.of(
                I18n.t("remote.uninstall.opengauss.desc.item1", "1. Remote uninstall supports Linux/Unix only, not Windows."),
                I18n.t("remote.uninstall.opengauss.desc.item2", "2. Remote uninstall stops openGauss, and removes the service, install/data directories, and the omm user/dbgrp group.")
        );
    }

    @Override
    public String localPackageHintText() {
        return I18n.t("remote.install.opengauss.package.local_hint", "Select the openGauss-All install package (.tar.gz).");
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
            // openGauss 包名形如 openGauss-All-7.0.0-CentOS7-x86_64.tar.gz / ...aarch64.tar.gz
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
        fields.add(new RemoteInstallField(OpenGaussRemoteFields.OG_PASSWORD, I18n.t("remote.install.opengauss.cfg.password.name", "database password"), RemotePasswordUtil.generateComplexPassword(), I18n.t("remote.install.opengauss.cfg.password.desc", "Initial database password for gs_install. 8-16 chars, at least 3 of: uppercase, lowercase, digits, symbols.")));
        fields.add(new RemoteInstallField(OpenGaussRemoteFields.OG_INSTALL_PATH, I18n.t("remote.install.opengauss.cfg.install_path.name", "Install path"), "/opt/opengauss", I18n.t("remote.install.opengauss.cfg.install_path.desc", "Cluster install root (app/log/om/data subdirectories are created inside it).")));
        fields.add(new RemoteInstallField(OpenGaussRemoteFields.OG_PORT, I18n.t("remote.install.opengauss.cfg.port.name", "Port"), "5432", I18n.t("remote.install.opengauss.cfg.port.desc", "openGauss listen port (dataPortBase in cluster_config.xml).")));
        fields.add(new RemoteInstallField(OpenGaussRemoteFields.OG_LISTEN_ADDRESSES, I18n.t("remote.install.opengauss.cfg.listen_addresses.name", "Listen addresses"), "*", I18n.t("remote.install.opengauss.cfg.listen_addresses.desc", "Use * to listen on all interfaces.")));
        return fields;
    }

    @Override
    public List<RemoteInstallStepSpec> buildInstallStepSpecs() {
        return List.of(
                new RemoteInstallStepSpec("remote.install.opengauss.step1.name", "Remove Existing openGauss", "remote.install.opengauss.step1.desc", "Stop openGauss and remove the previous service, install/package directories, and the omm user/dbgrp group.", true, true),
                new RemoteInstallStepSpec("remote.install.opengauss.step2.name", "Check Dependencies", "remote.install.opengauss.step2.desc", "Check the install package, the tar/bzip2 tools, python3 (required by gs_preinstall/gs_install), the port, the hostname, and the password complexity.", true, true),
                new RemoteInstallStepSpec("remote.install.opengauss.step3.name", "Extract And Generate Cluster Config", "remote.install.opengauss.step3.desc", "Create the omm user, extract the All/OM packages, and generate cluster_config.xml (single node, one DN).", true, true),
                new RemoteInstallStepSpec("remote.install.kernel_tuning.name", "Tune Kernel Parameters", "remote.install.kernel_tuning.desc", "Disable the firewall, tune kernel parameters (sysctl.conf) and resource limits (limits.conf) for the database OS user.", true, true),
                new RemoteInstallStepSpec("remote.install.opengauss.step4.name", "Preinstall (gs_preinstall)", "remote.install.opengauss.step4.desc", "Run gs_preinstall as root from the script/ directory to prepare the OS environment and om tooling.", true, true),
                new RemoteInstallStepSpec("remote.install.opengauss.step5.name", "Install And Configure (gs_install)", "remote.install.opengauss.step5.desc", "Run gs_install as the omm user, then configure listen_addresses and remote password login.", true, true),
                new RemoteInstallStepSpec("remote.install.opengauss.step6.name", "Start And Verify", "remote.install.opengauss.step6.desc", "Create the systemd service, start openGauss, and verify the connection.", true, true),
                new RemoteInstallStepSpec("remote.install.opengauss.step7.name", "Enable Autostart", "remote.install.opengauss.step7.desc", "Enable the systemd service for automatic startup.", true, false)
        );
    }

    @Override
    public List<RemoteInstallStepSpec> buildUninstallStepSpecs() {
        return List.of(
                new RemoteInstallStepSpec("remote.uninstall.opengauss.step1.name", "Stop openGauss", "remote.uninstall.opengauss.step1.desc", "Stop the opengauss service and kill remaining gaussdb processes.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.opengauss.step2.name", "Remove Service", "remote.uninstall.opengauss.step2.desc", "Disable and remove the systemd service created by the wizard.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.opengauss.step3.name", "Remove Directories", "remote.uninstall.opengauss.step3.desc", "Remove the install and data directories.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.opengauss.step4.name", "Remove User And Group", "remote.uninstall.opengauss.step4.desc", "Delete the omm user and dbgrp group.", true, true)
        );
    }

    @Override
    public void executeInstallStep(int stepNo, RemoteInstallExecutionContext context) throws Exception {
        OpenGaussRemoteWorkflow.executeInstallStep(stepNo, context);
    }

    @Override
    public void afterInstallSteps(RemoteInstallExecutionContext context) throws Exception {
        OpenGaussRemoteWorkflow.afterInstallSteps(context);
    }

    @Override
    public void populateInstallResult(RemoteInstallExecutionContext context, CustomInlineCssTextArea databaseInfoArea) throws Exception {
        OpenGaussRemoteWorkflow.populateInstallResult(context, databaseInfoArea);
    }

    @Override
    public Connect buildInstalledConnect(RemoteInstallExecutionContext context) {
        return OpenGaussRemoteWorkflow.buildInstalledConnect(context);
    }

    @Override
    public void executeUninstallStep(int stepNo, RemoteUninstallExecutionContext context) throws Exception {
        OpenGaussRemoteWorkflow.executeUninstallStep(stepNo, context);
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
