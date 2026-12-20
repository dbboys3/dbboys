package com.dbboys.dialect.kingbase;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.Connect;
import com.dbboys.remote.RemoteInstallExecutionContext;
import com.dbboys.remote.RemoteKernelTuner;
import com.dbboys.remote.RemoteSystemInfoCollector;
import com.dbboys.remote.RemoteUninstallExecutionContext;
import com.dbboys.ui.component.CustomInlineCssTextArea;

import java.io.File;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * KingbaseES remote install workflow, modeled on the official ISO console install
 * (KES V9R1C10 quick start): mount the ISO, run {@code setup.sh -i silent -f silent.cfg},
 * then initialize the cluster with
 * {@code <install>/KESRealPro/V009R001/Server/bin/initdb -U system -x <password> -E UTF8 --dbmode=<mode> -D <data>}.
 */
public final class KingbaseRemoteWorkflow {
    private static final Logger log = LogManager.getLogger(KingbaseRemoteWorkflow.class);
    private static final String RESULT_TITLE_STYLE = "-fx-fill: -color-accent-fg;-fx-font-weight: bold;-fx-font-family:system;";
    private static final String RESULT_BODY_STYLE = "-fx-fill: -color-fg-default; -fx-font-weight: normal;-fx-font-family:Courier New;";
    private static final String UNIT_NAME = "kingbase";
    private static final String UNIT_PATH = "/etc/systemd/system/kingbase.service";
    private static final String INSTALL_LOG = "/tmp/dbboys_kingbase_install.log";
    private static final String MOUNT_POINT = "/tmp/dbboys_kb_iso";
    private static final String SILENT_CFG = "/tmp/dbboys_kb_silent.cfg";

    private KingbaseRemoteWorkflow() {
    }

    public static void executeInstallStep(int stepNo, RemoteInstallExecutionContext ctx) throws Exception {
        switch (stepNo) {
            case 1:
                cleanupExistingInstall(ctx);
                return;
            case 2:
                checkSystemDependencies(ctx);
                return;
            case 3:
                mountIso(ctx);
                return;
            case 4:
                silentInstall(ctx);
                return;
            case 5:
                tuneKernelParameters(ctx);
                return;
            case 6:
                initializeInstance(ctx);
                return;
            case 7:
                configureInstance(ctx);
                return;
            case 8:
                startAndVerify(ctx);
                return;
            case 9:
                enableAutostart(ctx);
                return;
            default:
                throw new IllegalArgumentException("Unknown KingbaseES install step: " + stepNo);
        }
    }

    public static void afterInstallSteps(RemoteInstallExecutionContext ctx) {
    }

    public static void executeUninstallStep(int stepNo, RemoteUninstallExecutionContext ctx) throws Exception {
        switch (stepNo) {
            case 1:
                ctx.executeCommandWithExitStatus("systemctl stop " + UNIT_NAME + ".service 2>/dev/null || true");
                ctx.executeCommandWithExitStatus("pkill -9 -x kingbase || true; pkill -9 -x postmaster || true");
                return;
            case 2:
                ctx.executeCommandWithExitStatus("systemctl disable " + UNIT_NAME + ".service 2>/dev/null || true");
                ctx.executeCommandWithExitStatus("rm -f " + UNIT_PATH + "; systemctl daemon-reload 2>/dev/null || true");
                return;
            case 3: {
                // Recover KINGBASE_DATA from the wizard-generated unit (deleted above) is not
                // possible here, so fall back to the default data directory.
                String script = "kbdata=$(sed -n 's/^Environment=KINGBASE_DATA=//p' " + UNIT_PATH + " 2>/dev/null | head -1);"
                        + "[ -n \"$kbdata\" ] || kbdata=/opt/Kingbase/ES/V9/data;"
                        + "rm -rf \"$kbdata\" /opt/Kingbase;"
                        + "umount " + MOUNT_POINT + " 2>/dev/null || true; rm -rf " + MOUNT_POINT + ";"
                        + "rm -f " + UNIT_PATH + " " + SILENT_CFG + ";"
                        + "systemctl daemon-reload 2>/dev/null || true";
                if (ctx.executeCommandWithExitStatus(script) != 0) {
                    throw new Exception(I18n.t("remote.uninstall.kingbase.error.remove_dirs_failed", "Failed to remove KingbaseES directories."));
                }
                return;
            }
            case 4:
                if (ctx.executeCommandWithExitStatus("id " + KingbaseRemoteFields.OS_USER_NAME) == 0) {
                    ctx.executeCommandWithExitStatus("userdel -r -f " + KingbaseRemoteFields.OS_USER_NAME + " 2>/dev/null || true");
                    ctx.executeCommandWithExitStatus("groupdel " + KingbaseRemoteFields.OS_GROUP_NAME + " 2>/dev/null || true");
                }
                return;
            default:
                throw new IllegalArgumentException("Unknown KingbaseES uninstall step: " + stepNo);
        }
    }

    public static void populateInstallResult(RemoteInstallExecutionContext ctx, CustomInlineCssTextArea databaseInfoArea) throws Exception {
        String packagePath = ctx.remotePackagePath() == null ? "" : ctx.remotePackagePath().trim();
        String packageName = packagePath.isEmpty() ? "" : new File(packagePath.split("\\s+")[0]).getName();
        String binDir = binDir(ctx);
        String datadir = ctx.fieldValue(KingbaseRemoteFields.KB_DATADIR);
        String port = ctx.fieldValue(KingbaseRemoteFields.KB_PORT);
        String password = ctx.fieldValue(KingbaseRemoteFields.KB_PASSWORD);
        String ksql = ctx.shellQuote(binDir + "/ksql") + " " + ctx.shellQuote(ksqlConninfo(port, password));

        databaseInfoArea.replaceText("");
        databaseInfoArea.append(I18n.t("remote.install.result.db_version", "Database version") + "\n", RESULT_TITLE_STYLE);
        databaseInfoArea.append(packageName + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(ctx.executeCommand(ksql + " -tc \"select version()\" 2>/dev/null") + "\n\n", RESULT_BODY_STYLE);

        databaseInfoArea.append(I18n.t("remote.install.result.db_instance_info", "Database instance info") + "\n", RESULT_TITLE_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.install_path", "Install path") + ": " + binDir + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.data_path", "Data path") + ": " + datadir + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.listen_ip", "Listen IP") + ": " + ctx.fieldValue(KingbaseRemoteFields.KB_LISTEN_ADDRESSES) + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.port", "Port") + ": " + port + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.user_password", "User/password") + ": "
                + KingbaseRemoteFields.LOGIN_USERNAME + "/" + password + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.kingbase.result.encoding", "Encoding") + ": "
                + ctx.fieldValue(KingbaseRemoteFields.KB_ENCODING) + "\n", RESULT_BODY_STYLE);
        String dbmode = dbmode(ctx);
        databaseInfoArea.append(I18n.t("remote.install.kingbase.result.dbmode", "Compatibility mode") + ": "
                + (dbmode.isEmpty() ? "oracle" : dbmode) + "\n\n", RESULT_BODY_STYLE);

        // System info goes through the unified renderer (same interface and
        // title/text styles as the wizard's step-2 system-info panel)
        RemoteSystemInfoCollector.appendSystemInfo(databaseInfoArea, ctx);
    }

    public static Connect buildInstalledConnect(RemoteInstallExecutionContext ctx) {
        KingbaseDialect dialect = new KingbaseDialect();
        Connect connect = new Connect();
        connect.setDbtype(dialect.getDbType());
        connect.setIp(ctx.host());
        connect.setPort(ctx.fieldValue(KingbaseRemoteFields.KB_PORT));
        connect.setCatalog(KingbaseRemoteFields.DEFAULT_DATABASE);
        connect.setUsername(KingbaseRemoteFields.LOGIN_USERNAME);
        connect.setPassword(ctx.fieldValue(KingbaseRemoteFields.KB_PASSWORD));
        connect.setDriver(detectLocalDriverJar());
        connect.setProps(dialect.connection().defaultConnectionProps());
        return connect;
    }

    // ==================== Install step implementations ====================

    private static void cleanupExistingInstall(RemoteInstallExecutionContext ctx) throws Exception {
        String installPath = ctx.fieldValue(KingbaseRemoteFields.KB_INSTALL_PATH);
        String datadir = ctx.fieldValue(KingbaseRemoteFields.KB_DATADIR);
        ctx.executeCommandWithExitStatus("systemctl stop " + UNIT_NAME + ".service 2>/dev/null || true");
        ctx.executeCommandWithExitStatus("pkill -9 -x kingbase || true; pkill -9 -x postmaster || true");
        ctx.executeCommandWithExitStatus("systemctl disable " + UNIT_NAME + ".service 2>/dev/null || true");
        ctx.executeCommandWithExitStatus("umount " + MOUNT_POINT + " 2>/dev/null || true; rm -rf " + MOUNT_POINT);
        ctx.executeCommandWithExitStatus("rm -f " + UNIT_PATH + " " + SILENT_CFG + "; systemctl daemon-reload 2>/dev/null || true");
        if (ctx.executeCommandWithExitStatus("rm -rf " + ctx.shellQuote(installPath)
                + " " + ctx.shellQuote(datadir)) != 0) {
            throw new Exception(I18n.t("remote.install.kingbase.error.cleanup_failed", "Failed to clean existing KingbaseES installation."));
        }
        if (ctx.executeCommandWithExitStatus("id " + KingbaseRemoteFields.OS_USER_NAME) == 0) {
            ctx.executeCommandWithExitStatus("userdel -r -f " + KingbaseRemoteFields.OS_USER_NAME + " 2>/dev/null || true");
            ctx.executeCommandWithExitStatus("groupdel " + KingbaseRemoteFields.OS_GROUP_NAME + " 2>/dev/null || true");
        }
    }

    private static void checkSystemDependencies(RemoteInstallExecutionContext ctx) throws Exception {
        String packagePath = ctx.remotePackagePath() == null ? "" : ctx.remotePackagePath().trim();
        if (packagePath.isEmpty()) {
            throw new Exception(I18n.t("remote.install.error.remote_package_missing", "Remote package file does not exist."));
        }
        if (ctx.executeCommandWithExitStatus("test -f " + ctx.shellQuote(packagePath)) != 0) {
            throw new Exception(I18n.t("remote.install.error.remote_package_missing", "Remote package file does not exist.") + " " + packagePath);
        }
        if (!packagePath.toLowerCase().endsWith(".iso")) {
            throw new Exception(I18n.t("remote.install.kingbase.error.iso_required",
                    "A KingbaseES install ISO (.iso) is required: ") + packagePath);
        }
        if (ctx.executeCommandWithExitStatus("command -v mount >/dev/null && command -v umount >/dev/null") != 0) {
            throw new Exception(I18n.t("remote.install.kingbase.error.mount_missing",
                    "mount/umount are required to mount the install ISO."));
        }
        String licensePath = ctx.fieldValue(KingbaseRemoteFields.KB_LICENSE_PATH);
        if (licensePath != null && !licensePath.isBlank()
                && ctx.executeCommandWithExitStatus("test -f " + ctx.shellQuote(licensePath.trim())) != 0) {
            throw new Exception(I18n.t("remote.install.kingbase.error.license_missing", "License file does not exist on the remote host: ") + licensePath);
        }
        if (ctx.executeCommandWithExitStatus("mkdir -p /tmp && test -w /tmp") != 0) {
            throw new Exception(I18n.t("remote.install.kingbase.error.tmp_not_writable", "/tmp is not writable."));
        }
    }

    /** Create the kingbase user/group, prepare the install/data directories, and mount the install ISO. */
    private static void mountIso(RemoteInstallExecutionContext ctx) throws Exception {
        String packagePath = ctx.remotePackagePath().trim();
        String installPath = ctx.fieldValue(KingbaseRemoteFields.KB_INSTALL_PATH);
        String datadir = ctx.fieldValue(KingbaseRemoteFields.KB_DATADIR);
        String userName = KingbaseRemoteFields.OS_USER_NAME;
        String groupName = KingbaseRemoteFields.OS_GROUP_NAME;

        String script = "set -e;"
                + "getent group " + groupName + " >/dev/null || groupadd " + groupName + ";"
                + "id " + userName + " >/dev/null 2>&1 || useradd -r -g " + groupName + " -m -d /home/" + userName + " -s /bin/bash " + userName + ";"
                + "rm -rf " + ctx.shellQuote(installPath) + " " + ctx.shellQuote(datadir) + ";"
                + "mkdir -p " + ctx.shellQuote(installPath) + " " + ctx.shellQuote(datadir) + ";"
                + "chown -R " + userName + ":" + groupName + " " + ctx.shellQuote(installPath) + " " + ctx.shellQuote(datadir) + ";"
                + "umount " + MOUNT_POINT + " 2>/dev/null || true;"
                + "rm -rf " + MOUNT_POINT + "; mkdir -p " + MOUNT_POINT + ";"
                + "mount -o loop " + ctx.shellQuote(packagePath) + " " + MOUNT_POINT;
        if (ctx.executeCommandWithExitStatus(script) != 0) {
            ctx.executeCommandWithExitStatus("umount " + MOUNT_POINT + " 2>/dev/null || true; rm -rf " + MOUNT_POINT);
            throw new Exception(I18n.t("remote.install.kingbase.error.mount_failed",
                    "Failed to mount the KingbaseES install ISO."));
        }
    }

    /**
     * Run the official installer in silent mode ({@code setup.sh -i silent -f silent.cfg}),
     * then unmount the ISO. This installer (kInstaller, see the ISO's setup/silent.cfg
     * template) only installs binaries — its silent.cfg has no DB_* cluster parameters;
     * the data directory is initialized in the separate "Initialize Instance" step.
     */
    private static void silentInstall(RemoteInstallExecutionContext ctx) throws Exception {
        String installPath = ctx.fieldValue(KingbaseRemoteFields.KB_INSTALL_PATH);
        String licensePath = ctx.fieldValue(KingbaseRemoteFields.KB_LICENSE_PATH);
        String userName = KingbaseRemoteFields.OS_USER_NAME;
        String groupName = KingbaseRemoteFields.OS_GROUP_NAME;

        // silent.cfg keys per the official template at setup/silent.cfg inside the ISO;
        // an empty LICENSE_PATH selects the built-in trial license.
        StringBuilder cfg = new StringBuilder();
        cfg.append("INSTALL_PATH=").append(installPath).append('\n');
        cfg.append("LICENSE_PATH=").append(licensePath == null ? "" : licensePath.trim()).append('\n');
        cfg.append("COMPONENTS=Server\n");
        cfg.append("CREATE_SHORTCUT=no\n");
        cfg.append("SHORTCUT_USER=1\n");
        cfg.append("SHORTCUT_GROUP_NAME=KingbaseESV009R001\n");

        String script = "set -e;"
                + "cat > " + SILENT_CFG + " <<'EOF'\n" + cfg + "EOF\n"
                + "chown " + userName + ":" + groupName + " " + SILENT_CFG + ";"
                + "{ su -s /bin/bash " + userName + " -c "
                + ctx.shellQuote("cd " + MOUNT_POINT + " && sh setup.sh -i silent -f " + SILENT_CFG)
                + "; } >" + INSTALL_LOG + " 2>&1";
        int status = ctx.executeCommandWithExitStatus(script);
        ctx.executeCommandWithExitStatus("umount " + MOUNT_POINT + " 2>/dev/null || true; rm -rf " + MOUNT_POINT);
        ctx.executeCommandWithExitStatus("rm -f " + SILENT_CFG);
        // The installer exits 0 even when the silent run falls back to console mode and
        // fails ("Command-line installation failed!"), so check the completion marker too.
        if (status != 0 || ctx.executeCommandWithExitStatus(
                "grep -q 'Command-line installation completed' " + INSTALL_LOG) != 0) {
            String diagnostics = ctx.executeCommand("tail -n 50 " + INSTALL_LOG + " 2>/dev/null");
            String message = I18n.t("remote.install.kingbase.error.install_failed",
                    "Failed to install KingbaseES from the ISO (setup.sh -i silent).");
            if (!diagnostics.isBlank()) {
                message += "\n\n" + diagnostics;
            }
            throw new Exception(message);
        }
        String binDir = detectBinDir(ctx);
        ctx.setFieldValue(KingbaseRemoteFields.KB_BINDIR, binDir);
    }

    /** Resource limits for the kingbase OS user (created by the silent-install step). */
    private static void tuneKernelParameters(RemoteInstallExecutionContext ctx) throws Exception {
        RemoteKernelTuner.apply(ctx, KingbaseRemoteFields.OS_USER_NAME, null,
                java.util.List.of(
                        "soft nofile 65536",
                        "hard nofile 65536"));
    }

    /** The silent install only deploys binaries; create the cluster with initdb as the kingbase OS user. */
    private static void initializeInstance(RemoteInstallExecutionContext ctx) throws Exception {
        String installPath = ctx.fieldValue(KingbaseRemoteFields.KB_INSTALL_PATH);
        String datadir = ctx.fieldValue(KingbaseRemoteFields.KB_DATADIR);
        String password = ctx.fieldValue(KingbaseRemoteFields.KB_PASSWORD);
        String userName = KingbaseRemoteFields.OS_USER_NAME;
        String groupName = KingbaseRemoteFields.OS_GROUP_NAME;
        String dbmode = dbmode(ctx);
        String initdb = ctx.shellQuote(binDir(ctx) + "/initdb")
                + " -U " + KingbaseRemoteFields.LOGIN_USERNAME
                + " -x " + ctx.shellQuote(password)
                + " -A scram-sha-256"
                + " -E " + ctx.shellQuote(ctx.fieldValue(KingbaseRemoteFields.KB_ENCODING).trim())
                + (dbmode.isEmpty() ? "" : " --dbmode=" + dbmode)
                + " -D " + ctx.shellQuote(datadir);
        if (ctx.executeCommandWithExitStatus("su -s /bin/bash " + userName + " -c "
                + ctx.shellQuote(initdb) + " >>" + INSTALL_LOG + " 2>&1") != 0) {
            String diagnostics = ctx.executeCommand("tail -n 50 " + INSTALL_LOG + " 2>/dev/null");
            String message = I18n.t("remote.install.kingbase.error.initdb_failed",
                    "Failed to initialize the KingbaseES data directory (initdb).");
            if (!diagnostics.isBlank()) {
                message += "\n\n" + diagnostics;
            }
            throw new Exception(message);
        }
        ctx.executeCommandWithExitStatus("chown -R " + userName + ":" + groupName + " "
                + ctx.shellQuote(installPath) + " " + ctx.shellQuote(datadir) + " 2>/dev/null || true");
    }

    private static void configureInstance(RemoteInstallExecutionContext ctx) throws Exception {
        String datadir = ctx.fieldValue(KingbaseRemoteFields.KB_DATADIR);
        String listenAddresses = ctx.fieldValue(KingbaseRemoteFields.KB_LISTEN_ADDRESSES).replace("'", "");
        String confExtra = "\n# dbboys remote install settings\n"
                + "listen_addresses = '" + listenAddresses + "'\n"
                + "port = " + ctx.fieldValue(KingbaseRemoteFields.KB_PORT).replaceAll("[^0-9]", "") + "\n"
                + "logging_collector = on\n";
        String hbaExtra = "\n# dbboys remote install: allow remote password login\n"
                + "host all all 0.0.0.0/0 scram-sha-256\n"
                + "host all all ::/0 scram-sha-256\n";
        // KingbaseES names the config files kingbase.conf / sys_hba.conf
        String script = "set -e;"
                + "cat >> " + ctx.shellQuote(datadir + "/kingbase.conf") + " <<'EOF'\n" + confExtra + "EOF\n"
                + "cat >> " + ctx.shellQuote(datadir + "/sys_hba.conf") + " <<'EOF'\n" + hbaExtra + "EOF\n";
        if (ctx.executeCommandWithExitStatus(script) != 0) {
            throw new Exception(I18n.t("remote.install.kingbase.error.configure_failed", "Failed to configure kingbase.conf/sys_hba.conf."));
        }
    }

    private static void startAndVerify(RemoteInstallExecutionContext ctx) throws Exception {
        String datadir = ctx.fieldValue(KingbaseRemoteFields.KB_DATADIR);
        String port = ctx.fieldValue(KingbaseRemoteFields.KB_PORT).replaceAll("[^0-9]", "");
        String password = ctx.fieldValue(KingbaseRemoteFields.KB_PASSWORD);
        String binDir = binDir(ctx);
        String ksql = ctx.shellQuote(binDir + "/ksql") + " " + ctx.shellQuote(ksqlConninfo(port, password));
        String unit = """
                [Unit]
                Description=KingbaseES database server
                After=network.target

                [Service]
                Type=forking
                User=kingbase
                Group=kingbase
                Environment=KINGBASE_DATA=%s
                ExecStart=%s/sys_ctl start -D $KINGBASE_DATA -w -t 120
                ExecStop=%s/sys_ctl stop -D $KINGBASE_DATA -m fast
                ExecReload=%s/sys_ctl reload -D $KINGBASE_DATA
                TimeoutSec=130
                Restart=on-failure
                LimitNOFILE=65535

                [Install]
                WantedBy=multi-user.target
                """.formatted(datadir, binDir, binDir, binDir);
        String script = "set -e;"
                + "cat > " + UNIT_PATH + " <<'EOF'\n" + unit + "EOF\n"
                + "systemctl daemon-reload;"
                + "systemctl start " + UNIT_NAME + ".service;"
                + "for i in $(seq 1 30); do "
                + ksql + " -tc \"select 1\" >/dev/null 2>&1 && break; sleep 2; done;"
                + ksql + " -tc \"select version()\" >/dev/null 2>&1";
        if (ctx.executeCommandWithExitStatus(script) != 0) {
            String diagnostics = ctx.executeCommand("{ systemctl status " + UNIT_NAME + ".service --no-pager 2>/dev/null | tail -n 20;"
                    + " echo; ls " + ctx.shellQuote(datadir + "/sys_log") + " 2>/dev/null | tail -n 3; } 2>&1");
            String message = I18n.t("remote.install.kingbase.error.start_verify_failed", "Failed to start KingbaseES or verify the connection.");
            if (!diagnostics.isBlank()) {
                message += "\n\n" + diagnostics;
            }
            throw new Exception(message);
        }
    }

    private static void enableAutostart(RemoteInstallExecutionContext ctx) throws Exception {
        if (ctx.executeCommandWithExitStatus("systemctl enable " + UNIT_NAME + ".service") != 0) {
            throw new Exception(I18n.t("remote.install.kingbase.error.autostart_failed", "Failed to enable KingbaseES autostart."));
        }
    }

    // ==================== Helpers ====================

    /**
     * This ksql build ignores PGPASSWORD, so the password goes through a libpq
     * conninfo string; the value uses libpq quoting (single quotes, \ and ' escaped).
     */
    private static String ksqlConninfo(String port, String password) {
        String p = password == null ? "" : password.replace("\\", "\\\\").replace("'", "\\'");
        return "host=127.0.0.1 port=" + port + " user=" + KingbaseRemoteFields.LOGIN_USERNAME
                + " password='" + p + "' dbname=" + KingbaseRemoteFields.DEFAULT_DATABASE;
    }

    /**
     * Compatibility mode for initdb {@code --dbmode}; lowercased and stripped to
     * alphanumerics. Blank means "omit the flag" (initdb defaults to oracle).
     */
    private static String dbmode(RemoteInstallExecutionContext ctx) {
        String value;
        try {
            value = ctx.fieldValue(KingbaseRemoteFields.KB_DBMODE);
        } catch (IllegalStateException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            value = "";
        }
        return value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    /** Detected KingbaseES bin directory; falls back to detection when not cached by step 3. */
    private static String binDir(RemoteInstallExecutionContext ctx) throws Exception {
        String dir;
        try {
            dir = ctx.fieldValue(KingbaseRemoteFields.KB_BINDIR);
        } catch (IllegalStateException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            dir = "";
        }
        if (dir == null || dir.isBlank()) {
            dir = detectBinDir(ctx);
            ctx.setFieldValue(KingbaseRemoteFields.KB_BINDIR, dir);
        }
        return dir;
    }

    /**
     * ISO layout: the server binaries live under a nested path such as
     * {@code <install>/KESRealPro/V009R001/Server/bin} (V9) or {@code <install>/Server/bin} (V8).
     */
    private static String detectBinDir(RemoteInstallExecutionContext ctx) throws Exception {
        String installPath = ctx.fieldValue(KingbaseRemoteFields.KB_INSTALL_PATH);
        // Do not wrap in dirname $(...): with an empty find result dirname exits non-zero
        // and executeCommand throws, masking the real "binaries not found" cause.
        String found = ctx.executeCommand("find " + ctx.shellQuote(installPath)
                + " -maxdepth 6 -type f -name initdb 2>/dev/null | head -1").trim();
        if (!found.isEmpty() && found.contains("/")) {
            return found.substring(0, found.lastIndexOf('/'));
        }
        String diagnostics = ctx.executeCommand("tail -n 30 " + INSTALL_LOG + " 2>/dev/null");
        String message = I18n.t("remote.install.kingbase.error.bindir_not_found",
                "KingbaseES binaries (Server/bin/initdb) not found after installation.");
        if (!diagnostics.isBlank()) {
            message += "\n\n" + diagnostics;
        }
        throw new Exception(message);
    }

    /** First driver jar found in the local extlib/KINGBASE folder, or the conventional name. */
    private static String detectLocalDriverJar() {
        File dir = new File("extlib/KINGBASE");
        File[] jars = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".jar"));
        if (jars != null && jars.length > 0) {
            return jars[0].getName();
        }
        return "kingbase8-8.6.0.jar";
    }
}
