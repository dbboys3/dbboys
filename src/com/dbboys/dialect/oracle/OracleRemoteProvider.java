package com.dbboys.dialect.oracle;

import com.dbboys.ui.component.CustomInlineCssTextArea;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.Connect;
import javafx.stage.Stage;
import com.dbboys.remote.*;
import com.dbboys.remote.wizard.RemoteInstallWizard;
import com.dbboys.remote.wizard.RemoteUninstallWizard;

import java.util.ArrayList;
import java.util.List;

public final class OracleRemoteProvider implements RemoteDatabaseProvider {
    private static final List<String> DATABASE_CHARACTER_SETS = List.of(
            "AL32UTF8", "ZHS16GBK", "ZHS16CGB231280", "UTF8");
    private static final List<String> NATIONAL_CHARACTER_SETS = List.of(
            "AL16UTF16", "UTF8");

    @Override
    public String id() {
        return "oracle";
    }

    @Override
    public String displayName() {
        return "Oracle";
    }

    @Override
    public boolean supportsPackageDownload() {
        return true;
    }

    @Override
    public String resolveDownloadUrl(String systemInfoText) {
        if (systemInfoText == null) {
            return null;
        }
        if (systemInfoText.contains("x86_64")) {
            return "https://www.dbboys.com/dl/oracle/server/x86/latest.zip";
        }
        return null;
    }

    @Override
    public List<String> installWizardDescriptionLines() {
        return List.of(
                I18n.t("remote.install.oracle.desc.item1", "1. Remote install supports Linux/Unix only (RHEL/CentOS 7+ recommended), not Windows."),
                I18n.t("remote.install.oracle.desc.item2", "2. Prepare an Oracle 11g/12c/18c/19c/21c Linux x86_64 installation package (zip or rpm), or download the matched package automatically."),
                I18n.t("remote.install.oracle.desc.item3", "3. The wizard auto-detects the Oracle version from the package name, uses silent install (runInstaller -silent for 11g/12c or rpm for 18c+), creates the database with DBCA, configures the listener, and sets up systemd auto-start."),
                I18n.t("remote.install.oracle.desc.item4", "4. Existing Oracle installations by this wizard will be removed before installation.")
        );
    }

    @Override
    public List<String> uninstallWizardDescriptionLines() {
        return List.of(
                I18n.t("remote.uninstall.oracle.desc.item1", "1. Remote uninstall supports Linux/Unix only, not Windows."),
                I18n.t("remote.uninstall.oracle.desc.item2", "2. Remote uninstall auto-detects the installed Oracle version, stops the database/listener, removes services, Oracle installation directories, and the oracle user/group.")
        );
    }

    @Override
    public String localPackageHintText() {
        return I18n.t("remote.install.oracle.package.local_hint", "Select an Oracle 11g/12c/18c/19c/21c Linux x86_64 installation package (zip for 11g/12c, rpm for 18c+).");
    }

    @Override
    public boolean isPackageCompatible(String systemInfoText, String packagePath) {
        if (packagePath == null || packagePath.isBlank()) {
            return true;
        }
        String lower = packagePath.toLowerCase();
        if (systemInfoText != null && systemInfoText.contains("x86_64")) {
            return !lower.contains("aarch64") && !lower.contains("arm64");
        }
        if (systemInfoText != null && systemInfoText.contains("aarch64")) {
            return false;
        }
        if (lower.endsWith(".zip") || lower.endsWith(".rpm") || lower.endsWith(".tar")
                || lower.endsWith(".tar.gz") || lower.endsWith(".tgz")) {
            return true;
        }
        return lower.contains("oracle") || lower.contains("latest");
    }

    /**
     * Parse the package name and return version info: major version, and package format.
     * Returns int[2]: [majorVersion, formatCode]
     * formatCode: 1=zip (11g/12c runInstaller), 2=rpm (18c+), 3=tar (pre-installed)
     */
    static int[] detectOraclePackage(String packagePath) {
        if (packagePath == null || packagePath.isBlank()) {
            return new int[]{0, 2};
        }
        String name = new java.io.File(packagePath).getName().toLowerCase();

        int major = 0;
        int format = 2;

        if (name.contains("11g") || name.contains("11.") || name.contains("11r") || name.contains("11gr")) {
            major = 11;
        } else if (name.contains("12c") || name.contains("12.") || name.contains("12r")) {
            major = 12;
        } else if (name.contains("18c") || name.contains("18.")) {
            major = 18;
        } else if (name.contains("19c") || name.contains("19.")) {
            major = 19;
        } else if (name.contains("21c") || name.contains("21.")) {
            major = 21;
        } else if (name.contains("23ai") || name.contains("23.")) {
            major = 23;
        }

        if (name.endsWith(".zip")) {
            format = 1;
        } else if (name.endsWith(".rpm")) {
            format = 2;
        } else {
            format = 3;
        }

        return new int[]{major, format};
    }

    public static List<String> expandCompanionPackageNames(String selectedName, List<String> siblingNames) {
        List<String> result = new ArrayList<>();
        if (selectedName == null || selectedName.isBlank()) {
            return result;
        }
        result.add(selectedName);
        if (siblingNames == null || siblingNames.isEmpty()) {
            return result;
        }
        String lowerSelected = selectedName.toLowerCase(java.util.Locale.ROOT);
        boolean rpm = lowerSelected.endsWith(".rpm");
        boolean zip = !rpm && lowerSelected.endsWith(".zip");
        if (!rpm && !zip) {
            return result;
        }
        List<String> extras = new ArrayList<>();
        for (String name : siblingNames) {
            if (name == null || name.equals(selectedName) || result.contains(name)) {
                continue;
            }
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            boolean match = rpm
                    ? lower.startsWith("oracle-database") && lower.endsWith(".rpm")
                    : lower.contains("database") && lower.endsWith(".zip");
            if (match) {
                extras.add(name);
            }
        }
        extras.sort(String.CASE_INSENSITIVE_ORDER);
        result.addAll(extras);
        return result;
    }

    static String inferOracleHome(String packagePath, String currentValue) {
        String home = currentValue == null ? "" : currentValue.trim();
        if (home.isEmpty()
                || "/opt/oracle/product/23ai/dbhome_1".equals(home)
                || "/opt/oracle/product/21c/dbhome_1".equals(home)
                || "/opt/oracle/product/19c/dbhome_1".equals(home)
                || "/opt/oracle/product/18c/dbhome_1".equals(home)
                || "/opt/oracle/product/12c/dbhome_1".equals(home)
                || "/opt/oracle/product/11g/dbhome_1".equals(home)
                || "/opt/oracle/product/any/dbhome_1".equals(home)) {
            int[] info = detectOraclePackage(packagePath);
            int major = info[0];
            String ver;
            switch (major) {
                case 11: ver = "11g"; break;
                case 12: ver = "12c"; break;
                case 18: ver = "18c"; break;
                case 19: ver = "19c"; break;
                case 21: ver = "21c"; break;
                case 23: ver = "23ai"; break;
                default: ver = "any"; break;
            }
            String base = "/opt/oracle" ;
            return base + "/product/" + ver + "/dbhome_1";
        }
        return home;
    }

    @Override
    public List<RemoteInstallField> buildDefaultInstallFields(RemoteHostProfile hostProfile) {
        double totalMemGb = hostProfile == null ? 0 : hostProfile.getTotalMemoryGb();
        double freeDiskGb = hostProfile == null ? 0 : hostProfile.getFreeDiskSizeGb();

        int memoryMb = totalMemGb >= 16 ? 8192 : totalMemGb >= 8 ? 4096 : totalMemGb >= 4 ? 2048 : 1024;
        String dataDir = freeDiskGb >= 50 ? "/u01/oradata" : "/opt/oracle/oradata";

        List<RemoteInstallField> fields = new ArrayList<>();
        fields.add(new RemoteInstallField(OracleRemoteFields.ORACLE_ORACLE_BASE,
                "ORACLE_BASE", "/opt/oracle",
                I18n.t("remote.install.oracle.cfg.oracle_base.desc", "Oracle base directory. ORACLE_HOME is created under this.")));
        fields.add(new RemoteInstallField(OracleRemoteFields.ORACLE_ORACLE_HOME,
                "ORACLE_HOME", "/opt/oracle/product/any/dbhome_1",
                I18n.t("remote.install.oracle.cfg.oracle_home.desc", "Oracle home directory where binaries are installed.")));
        fields.add(new RemoteInstallField(OracleRemoteFields.ORACLE_DATA_DIR,
                I18n.t("remote.install.oracle.cfg.data_dir.name", "Data File Directory"),
                dataDir,
                I18n.t("remote.install.oracle.cfg.data_dir.desc", "Directory for Oracle data files (DBCA datafileDestination). Datafiles are created under this directory. Ensure sufficient disk space.")));
        fields.add(new RemoteInstallField(OracleRemoteFields.ORACLE_RECOVERY_AREA,
                I18n.t("remote.install.oracle.cfg.recovery.name", "Recovery Area"),
                "/opt/oracle/fast_recovery_area",
                I18n.t("remote.install.oracle.cfg.recovery.desc", "Fast recovery area for archived logs and backups.")));
        fields.add(new RemoteInstallField(OracleRemoteFields.ORACLE_SID,
                I18n.t("remote.install.oracle.cfg.sid.name", "SID"),
                "ORCL",
                I18n.t("remote.install.oracle.cfg.sid.desc", "Oracle System Identifier (SID). The unique database instance name.")));
        fields.add(new RemoteInstallField(OracleRemoteFields.ORACLE_SYS_PASSWORD,
                I18n.t("remote.install.oracle.cfg.sys_password.name", "SYS Password"),
                RemotePasswordUtil.generateComplexPassword(),
                I18n.t("remote.install.oracle.cfg.sys_password.desc", "Password for the SYS super-user account. Keep it strong.")));
        fields.add(new RemoteInstallField(OracleRemoteFields.ORACLE_SYSTEM_PASSWORD,
                I18n.t("remote.install.oracle.cfg.system_password.name", "SYSTEM Password"),
                RemotePasswordUtil.generateComplexPassword(),
                I18n.t("remote.install.oracle.cfg.system_password.desc", "Password for the SYSTEM account. Keep it strong.")));
        fields.add(new RemoteInstallField(OracleRemoteFields.ORACLE_CHARACTER_SET,
                I18n.t("remote.install.oracle.cfg.charset.name", "Character Set"),
                "AL32UTF8",
                I18n.t("remote.install.oracle.cfg.charset.desc", "Database character set (AL32UTF8 for full Unicode)."),
                DATABASE_CHARACTER_SETS));
        fields.add(new RemoteInstallField(OracleRemoteFields.ORACLE_NATIONAL_CHARACTER_SET,
                I18n.t("remote.install.oracle.cfg.ncharset.name", "National Character Set"),
                "AL16UTF16",
                I18n.t("remote.install.oracle.cfg.ncharset.desc", "National character set for NCHAR/NVARCHAR2 columns."),
                NATIONAL_CHARACTER_SETS));
        fields.add(new RemoteInstallField(OracleRemoteFields.ORACLE_LISTENER_PORT,
                I18n.t("remote.install.oracle.cfg.port.name", "Listener Port"),
                "1521",
                I18n.t("remote.install.oracle.cfg.port.desc", "Oracle Net Listener port (default 1521).")));
        fields.add(new RemoteInstallField(OracleRemoteFields.ORACLE_MEMORY_MB,
                I18n.t("remote.install.oracle.cfg.memory.name", "Memory (MB)"),
                String.valueOf(memoryMb),
                I18n.t("remote.install.oracle.cfg.memory.desc", "Total memory target in MB for the Oracle instance (SGA + PGA).")));
        return fields;
    }

    @Override
    public List<RemoteInstallStepSpec> buildInstallStepSpecs() {
        return List.of(
                new RemoteInstallStepSpec("remote.install.oracle.step1.name", "Uninstall Existing Oracle",
                        "remote.install.oracle.step1.desc",
                        "Stop existing database/listener, remove oracle user, wipe all Oracle directories and config files.", true, true),
                new RemoteInstallStepSpec("remote.install.oracle.step2.name", "Check /opt Disk Space",
                        "remote.install.oracle.step2.desc",
                        "Verify that /opt has at least 10GB of free disk space.", true, true),
                new RemoteInstallStepSpec("remote.install.oracle.step3.name", "Check Yum And Install Dependencies",
                        "remote.install.oracle.step3.desc",
                        "Check yum/dnf repositories and install required system packages.", true, true),
                new RemoteInstallStepSpec("remote.install.oracle.step4.name", "Create User And Groups",
                        "remote.install.oracle.step4.desc",
                        "Create oracle OS user, oinstall/dba/oper groups, and directory structure.", true, true),
                new RemoteInstallStepSpec("remote.install.kernel_tuning.name", "Tune Kernel Parameters",
                        "remote.install.kernel_tuning.desc",
                        "Disable the firewall, tune kernel parameters (sysctl.conf) and resource limits (limits.conf).", true, true),
                new RemoteInstallStepSpec("remote.install.oracle.step6.name", "Unpack Installation Package",
                        "remote.install.oracle.step6.desc",
                        "Extract Oracle installation zip(s) into /opt/oracle/staging. Skip for RPM packages.", true, true),
                new RemoteInstallStepSpec("remote.install.oracle.step7.name", "Install Binaries",
                        "remote.install.oracle.step7.desc",
                        "Run Oracle Universal Installer in silent mode (11g/12c) or rpm install (18c+), then run root.sh.", true, true),
                new RemoteInstallStepSpec("remote.install.oracle.step8.name", "Create Database",
                        "remote.install.oracle.step8.desc",
                        "Create the database using DBCA in silent mode.", true, false),
                new RemoteInstallStepSpec("remote.install.oracle.step9.name", "Configure Listener",
                        "remote.install.oracle.step9.desc",
                        "Configure Oracle Net Listener using netca.", true, false),
                new RemoteInstallStepSpec("remote.install.oracle.step10.name", "Register Service",
                        "remote.install.oracle.step10.desc",
                        "Configure oracle user bash_profile, create systemd service unit, and generate orapwd file.", true, false),
                new RemoteInstallStepSpec("remote.install.oracle.step11.name", "Enable Autostart",
                        "remote.install.oracle.step11.desc",
                        "Enable systemd oracle.service for automatic startup on system boot.", true, false)
        );
    }

    @Override
    public List<RemoteInstallStepSpec> buildUninstallStepSpecs() {
        return List.of(
                new RemoteInstallStepSpec("remote.uninstall.oracle.step1.name", "Stop Oracle Processes",
                        "remote.uninstall.oracle.step1.desc",
                        "Kill all Oracle processes and stop the oracle service.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.oracle.step2.name", "Clean Shared Memory",
                        "remote.uninstall.oracle.step2.desc",
                        "Remove Oracle shared memory segments.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.oracle.step3.name", "Remove RPM Packages",
                        "remote.uninstall.oracle.step3.desc",
                        "Uninstall Oracle RPM packages matching the oracle-database keyword.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.oracle.step4.name", "Clean Oracle Files And Config",
                        "remote.uninstall.oracle.step4.desc",
                        "Disable services, remove config files, and delete all files owned by the oracle user.", true, true),
                new RemoteInstallStepSpec("remote.uninstall.oracle.step5.name", "Remove User And Groups",
                        "remote.uninstall.oracle.step5.desc",
                        "Delete oracle OS user and the oinstall, dba, oper groups.", true, true)
        );
    }

    @Override
    public void executeInstallStep(int stepNo, RemoteInstallExecutionContext context) throws Exception {
        OracleRemoteWorkflow.executeInstallStep(stepNo, context);
    }

    @Override
    public void afterInstallSteps(RemoteInstallExecutionContext context) throws Exception {
        OracleRemoteWorkflow.afterInstallSteps(context);
    }

    @Override
    public void populateInstallResult(RemoteInstallExecutionContext context, CustomInlineCssTextArea databaseInfoArea) throws Exception {
        OracleRemoteWorkflow.populateInstallResult(context, databaseInfoArea);
    }

    @Override
    public Connect buildInstalledConnect(RemoteInstallExecutionContext context) {
        return OracleRemoteWorkflow.buildInstalledConnect(context);
    }

    @Override
    public void executeUninstallStep(int stepNo, RemoteUninstallExecutionContext context) throws Exception {
        OracleRemoteWorkflow.executeUninstallStep(stepNo, context);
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
