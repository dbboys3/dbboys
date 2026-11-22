package com.dbboys.dialect.gbase8c;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.Connect;
import com.dbboys.remote.RemoteInstallExecutionContext;
import com.dbboys.remote.RemoteSystemInfoCollector;
import com.dbboys.remote.RemoteUninstallExecutionContext;
import com.dbboys.ui.component.CustomInlineCssTextArea;

import java.io.File;
import java.io.IOException;

/**
 * GBase 8c remote install workflow, modeled on the official single-node install
 * (GBase 8c V6 单机版): extract the outer .tar.gz and the inner .tar.bz2, then
 * run the bundled {@code simpleInstall/install.sh -w <password> -p <port>} as
 * the gbase user. install.sh deploys bin/ and initializes data/single_node
 * inside the extract (install) root, and leaves the server running.
 */
public final class Gbase8cRemoteWorkflow {
    private static final String RESULT_TITLE_STYLE = "-fx-fill: -color-accent-fg;-fx-font-weight: bold;-fx-font-family:system;";
    private static final String RESULT_BODY_STYLE = "-fx-fill: -color-fg-default; -fx-font-weight: normal;-fx-font-family:Courier New;";
    private static final String UNIT_NAME = "gbase8c";
    private static final String UNIT_PATH = "/etc/systemd/system/gbase8c.service";
    private static final String INSTALL_LOG = "/tmp/dbboys_gbase8c_install.log";

    private Gbase8cRemoteWorkflow() {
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
                extractAndInstall(ctx);
                return;
            case 4:
                configureInstance(ctx);
                return;
            case 5:
                startAndVerify(ctx);
                return;
            case 6:
                enableAutostart(ctx);
                return;
            default:
                throw new IllegalArgumentException("Unknown GBase 8c install step: " + stepNo);
        }
    }

    public static void afterInstallSteps(RemoteInstallExecutionContext ctx) {
    }

    public static void executeUninstallStep(int stepNo, RemoteUninstallExecutionContext ctx) throws Exception {
        switch (stepNo) {
            case 1:
                ctx.executeCommandWithExitStatus("systemctl stop " + UNIT_NAME + ".service 2>/dev/null || true");
                stopViaGsCtl(ctx);
                ctx.executeCommandWithExitStatus("pkill -9 -x gaussdb || true");
                return;
            case 2:
                ctx.executeCommandWithExitStatus("systemctl disable " + UNIT_NAME + ".service 2>/dev/null || true");
                ctx.executeCommandWithExitStatus("rm -f " + UNIT_PATH + "; systemctl daemon-reload 2>/dev/null || true");
                return;
            case 3: {
                // Recover the install root from the wizard-generated unit (deleted above):
                // the unit's gs_ctl path is <install>/bin/gs_ctl.
                String script = "gcbin=$(sed -n 's/^ExecStart=\\(\\S*\\)\\/gs_ctl .*/\\1/p' " + UNIT_PATH + " 2>/dev/null | head -1);"
                        + "gcinstall=$(dirname \"$gcbin\" 2>/dev/null);"
                        + "[ -n \"$gcinstall\" ] && [ \"$gcinstall\" != \"/\" ] || gcinstall=/opt/gbase8c;"
                        + "rm -rf \"$gcinstall\";"
                        + "rm -f " + UNIT_PATH + ";"
                        + "systemctl daemon-reload 2>/dev/null || true";
                if (ctx.executeCommandWithExitStatus(script) != 0) {
                    throw new Exception(I18n.t("remote.uninstall.gbase8c.error.remove_dirs_failed", "Failed to remove GBase 8c directories."));
                }
                return;
            }
            case 4:
                if (ctx.executeCommandWithExitStatus("id " + Gbase8cRemoteFields.OS_USER_NAME) == 0) {
                    ctx.executeCommandWithExitStatus("userdel -r -f " + Gbase8cRemoteFields.OS_USER_NAME + " 2>/dev/null || true");
                    ctx.executeCommandWithExitStatus("groupdel " + Gbase8cRemoteFields.OS_GROUP_NAME + " 2>/dev/null || true");
                }
                return;
            default:
                throw new IllegalArgumentException("Unknown GBase 8c uninstall step: " + stepNo);
        }
    }

    public static void populateInstallResult(RemoteInstallExecutionContext ctx, CustomInlineCssTextArea databaseInfoArea) throws Exception {
        String packagePath = ctx.remotePackagePath() == null ? "" : ctx.remotePackagePath().trim();
        String packageName = packagePath.isEmpty() ? "" : new File(packagePath.split("\\s+")[0]).getName();
        String binDir = binDir(ctx);
        String datadir = datadir(ctx);
        String port = ctx.fieldValue(Gbase8cRemoteFields.GC_PORT);
        String password = ctx.fieldValue(Gbase8cRemoteFields.GC_PASSWORD);
        String gsql = ctx.shellQuote(binDir + "/gsql") + " " + ctx.shellQuote(gsqlConninfo(port, password));

        databaseInfoArea.replaceText("");
        databaseInfoArea.append(I18n.t("remote.install.result.db_version", "Database version") + "\n", RESULT_TITLE_STYLE);
        databaseInfoArea.append(packageName + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(ctx.executeCommand(gsql + " -tc \"select version()\" 2>/dev/null") + "\n\n", RESULT_BODY_STYLE);

        databaseInfoArea.append(I18n.t("remote.install.result.db_instance_info", "Database instance info") + "\n", RESULT_TITLE_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.install_path", "Install path") + ": " + binDir + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.data_path", "Data path") + ": " + datadir + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.listen_ip", "Listen IP") + ": " + ctx.fieldValue(Gbase8cRemoteFields.GC_LISTEN_ADDRESSES) + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.port", "Port") + ": " + port + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.user_password", "User/password") + ": "
                + Gbase8cRemoteFields.LOGIN_USERNAME + "/" + password + "\n\n", RESULT_BODY_STYLE);

        // System info goes through the unified renderer (same interface and
        // title/text styles as the wizard's step-2 system-info panel)
        RemoteSystemInfoCollector.appendSystemInfo(databaseInfoArea, ctx);
    }

    public static Connect buildInstalledConnect(RemoteInstallExecutionContext ctx) {
        Gbase8cDialect dialect = new Gbase8cDialect();
        Connect connect = new Connect();
        connect.setDbtype(dialect.getDbType());
        connect.setIp(ctx.host());
        connect.setPort(ctx.fieldValue(Gbase8cRemoteFields.GC_PORT));
        connect.setCatalog(Gbase8cRemoteFields.DEFAULT_DATABASE);
        connect.setUsername(Gbase8cRemoteFields.LOGIN_USERNAME);
        connect.setPassword(ctx.fieldValue(Gbase8cRemoteFields.GC_PASSWORD));
        connect.setDriver(detectLocalDriverJar());
        connect.setProps(dialect.connection().defaultConnectionProps());
        return connect;
    }

    // ==================== Install step implementations ====================

    private static void cleanupExistingInstall(RemoteInstallExecutionContext ctx) throws Exception {
        String installPath = ctx.fieldValue(Gbase8cRemoteFields.GC_INSTALL_PATH);
        ctx.executeCommandWithExitStatus("systemctl stop " + UNIT_NAME + ".service 2>/dev/null || true");
        stopViaGsCtl(ctx);
        ctx.executeCommandWithExitStatus("pkill -9 -x gaussdb || true");
        ctx.executeCommandWithExitStatus("systemctl disable " + UNIT_NAME + ".service 2>/dev/null || true");
        ctx.executeCommandWithExitStatus("rm -f " + UNIT_PATH + "; systemctl daemon-reload 2>/dev/null || true");
        if (ctx.executeCommandWithExitStatus("rm -rf " + ctx.shellQuote(installPath)) != 0) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.cleanup_failed", "Failed to clean existing GBase 8c installation."));
        }
        if (ctx.executeCommandWithExitStatus("id " + Gbase8cRemoteFields.OS_USER_NAME) == 0) {
            ctx.executeCommandWithExitStatus("userdel -r -f " + Gbase8cRemoteFields.OS_USER_NAME + " 2>/dev/null || true");
            ctx.executeCommandWithExitStatus("groupdel " + Gbase8cRemoteFields.OS_GROUP_NAME + " 2>/dev/null || true");
        }
    }

    private static void checkSystemDependencies(RemoteInstallExecutionContext ctx) throws Exception {
        String packagePath = ctx.remotePackagePath() == null ? "" : ctx.remotePackagePath().trim();
        if (packagePath.isEmpty()) {
            throw new Exception(I18n.t("remote.install.error.remote_package_missing", "Remote package file does not exist."));
        }
        String first = packagePath.split("\\s+")[0];
        if (ctx.executeCommandWithExitStatus("test -f " + ctx.shellQuote(first)) != 0) {
            throw new Exception(I18n.t("remote.install.error.remote_package_missing", "Remote package file does not exist.") + " " + first);
        }
        String lower = first.toLowerCase();
        if (!lower.endsWith(".tar.gz") && !lower.endsWith(".tgz")) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.package_required",
                    "A GBase 8c install package (.tar.gz) is required: ") + first);
        }
        if (ctx.executeCommandWithExitStatus("command -v tar >/dev/null") != 0) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.tar_missing",
                    "tar is required to extract the install package."));
        }
        String port = ctx.fieldValue(Gbase8cRemoteFields.GC_PORT);
        if (port == null || !port.matches("\\d+")) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.port_invalid", "Port must be a number: ") + port);
        }
        if (ctx.executeCommandWithExitStatus("mkdir -p /tmp && test -w /tmp") != 0) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.tmp_not_writable", "/tmp is not writable."));
        }
    }

    /**
     * Extract the outer .tar.gz and the inner .tar.bz2 into the install root,
     * then run simpleInstall/install.sh as the gbase user. install.sh deploys
     * bin/ and initializes data/single_node, and leaves the server running.
     */
    private static void extractAndInstall(RemoteInstallExecutionContext ctx) throws Exception {
        String packagePath = ctx.remotePackagePath().trim().split("\\s+")[0];
        String installPath = ctx.fieldValue(Gbase8cRemoteFields.GC_INSTALL_PATH);
        String port = ctx.fieldValue(Gbase8cRemoteFields.GC_PORT).replaceAll("[^0-9]", "");
        String password = ctx.fieldValue(Gbase8cRemoteFields.GC_PASSWORD);
        String userName = Gbase8cRemoteFields.OS_USER_NAME;
        String groupName = Gbase8cRemoteFields.OS_GROUP_NAME;

        // install.sh fails on small SEMMNI values; the official docs require kernel.sem >= 321
        String prepare = "set -e;"
                + "getent group " + groupName + " >/dev/null || groupadd " + groupName + ";"
                + "id " + userName + " >/dev/null 2>&1 || useradd -r -g " + groupName + " -m -d /home/" + userName + " -s /bin/bash " + userName + ";"
                + "sysctl -w kernel.sem=\"250 85000 250 330\" >/dev/null 2>&1 || true;"
                + "rm -rf " + ctx.shellQuote(installPath) + ";"
                + "mkdir -p " + ctx.shellQuote(installPath) + ";"
                + "chown -R " + userName + ":" + groupName + " " + ctx.shellQuote(installPath);
        if (ctx.executeCommandWithExitStatus(prepare) != 0) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.prepare_failed", "Failed to prepare the gbase user and install directory."));
        }

        String extract = "set -e;"
                + "tar -xzf " + ctx.shellQuote(packagePath) + " -C " + ctx.shellQuote(installPath) + ";"
                + "inner=$(find " + ctx.shellQuote(installPath) + " -maxdepth 1 -name '*.tar.bz2' | head -1);"
                + "if [ -n \"$inner\" ]; then tar -xjf \"$inner\" -C " + ctx.shellQuote(installPath) + "; fi;"
                + "chown -R " + userName + ":" + groupName + " " + ctx.shellQuote(installPath) + ";"
                + "chmod +x " + ctx.shellQuote(installPath + "/simpleInstall/install.sh") + " 2>/dev/null || true;"
                + "test -f " + ctx.shellQuote(installPath + "/simpleInstall/install.sh");
        if (ctx.executeCommandWithExitStatus("{ " + extract + "; } >" + INSTALL_LOG + " 2>&1") != 0) {
            throwWithLog(ctx, I18n.t("remote.install.gbase8c.error.extract_failed",
                    "Failed to extract the GBase 8c package (simpleInstall/install.sh not found)."));
        }
        ctx.setFieldValue(Gbase8cRemoteFields.GC_DATADIR, installPath + "/data/single_node");

        // The demo-database question reads stdin; answer "no".
        String installCmd = "cd " + installPath + "/simpleInstall"
                + " && echo no | sh install.sh -w " + shellSingleQuote(password) + " -p " + port;
        if (ctx.executeCommandWithExitStatus("{ su -s /bin/bash " + userName + " -c "
                + ctx.shellQuote(installCmd) + "; } >>" + INSTALL_LOG + " 2>&1") != 0) {
            throwWithLog(ctx, I18n.t("remote.install.gbase8c.error.install_failed",
                    "Failed to install GBase 8c (simpleInstall/install.sh)."));
        }
        String binDir = detectBinDir(ctx);
        ctx.setFieldValue(Gbase8cRemoteFields.GC_BINDIR, binDir);
    }

    private static void configureInstance(RemoteInstallExecutionContext ctx) throws Exception {
        String datadir = datadir(ctx);
        String listenAddresses = ctx.fieldValue(Gbase8cRemoteFields.GC_LISTEN_ADDRESSES).replace("'", "");
        String confExtra = "\n# dbboys remote install settings\n"
                + "listen_addresses = '" + listenAddresses + "'\n"
                + "logging_collector = on\n";
        // openGauss/GBase 8c 默认口令算法是 sha256
        String hbaExtra = "\n# dbboys remote install: allow remote password login\n"
                + "host all all 0.0.0.0/0 sha256\n"
                + "host all all ::/0 sha256\n";
        String script = "set -e;"
                + "cat >> " + ctx.shellQuote(datadir + "/postgresql.conf") + " <<'EOF'\n" + confExtra + "EOF\n"
                + "cat >> " + ctx.shellQuote(datadir + "/pg_hba.conf") + " <<'EOF'\n" + hbaExtra + "EOF\n"
                + "chown " + Gbase8cRemoteFields.OS_USER_NAME + ":" + Gbase8cRemoteFields.OS_GROUP_NAME
                + " " + ctx.shellQuote(datadir + "/postgresql.conf") + " " + ctx.shellQuote(datadir + "/pg_hba.conf");
        if (ctx.executeCommandWithExitStatus(script) != 0) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.configure_failed", "Failed to configure postgresql.conf/pg_hba.conf."));
        }
    }

    private static void startAndVerify(RemoteInstallExecutionContext ctx) throws Exception {
        String datadir = datadir(ctx);
        String port = ctx.fieldValue(Gbase8cRemoteFields.GC_PORT).replaceAll("[^0-9]", "");
        String password = ctx.fieldValue(Gbase8cRemoteFields.GC_PASSWORD);
        String binDir = binDir(ctx);
        String gsql = ctx.shellQuote(binDir + "/gsql") + " " + ctx.shellQuote(gsqlConninfo(port, password));
        String unit = """
                [Unit]
                Description=GBase 8c database server
                After=network.target

                [Service]
                Type=forking
                User=gbase
                Group=gbase
                Environment=GAUSSDATA=%s
                ExecStart=%s/gs_ctl start -D %s -w -t 120
                ExecStop=%s/gs_ctl stop -D %s -m fast
                ExecReload=%s/gs_ctl reload -D %s
                TimeoutSec=130
                Restart=on-failure
                LimitNOFILE=65535

                [Install]
                WantedBy=multi-user.target
                """.formatted(datadir, binDir, datadir, binDir, datadir, binDir, datadir);
        // install.sh already started the server with the default (localhost-only)
        // settings; stop it so the systemd unit manages the instance from here on.
        String script = ctx.shellQuote(binDir + "/gs_ctl") + " stop -D " + ctx.shellQuote(datadir)
                + " -m fast >>" + INSTALL_LOG + " 2>&1 || true;"
                + "set -e;"
                + "cat > " + UNIT_PATH + " <<'EOF'\n" + unit + "EOF\n"
                + "systemctl daemon-reload;"
                + "systemctl start " + UNIT_NAME + ".service;"
                + "for i in $(seq 1 30); do "
                + gsql + " -tc \"select 1\" >/dev/null 2>&1 && break; sleep 2; done;"
                + gsql + " -tc \"select version()\" >/dev/null 2>&1";
        if (ctx.executeCommandWithExitStatus(script) != 0) {
            String diagnostics = ctx.executeCommand("{ systemctl status " + UNIT_NAME + ".service --no-pager 2>/dev/null | tail -n 20;"
                    + " echo; ls " + ctx.shellQuote(datadir + "/pg_log") + " 2>/dev/null | tail -n 3; } 2>&1");
            String message = I18n.t("remote.install.gbase8c.error.start_verify_failed", "Failed to start GBase 8c or verify the connection.");
            if (!diagnostics.isBlank()) {
                message += "\n\n" + diagnostics;
            }
            throw new Exception(message);
        }
    }

    private static void enableAutostart(RemoteInstallExecutionContext ctx) throws Exception {
        if (ctx.executeCommandWithExitStatus("systemctl enable " + UNIT_NAME + ".service") != 0) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.autostart_failed", "Failed to enable GBase 8c autostart."));
        }
    }

    // ==================== Helpers ====================

    /** Wrap a value in single quotes for embedding inside a shell command line. */
    private static String shellSingleQuote(String value) {
        return "'" + (value == null ? "" : value.replace("'", "'\\''")) + "'";
    }

    /** libpq conninfo string for gsql (values use libpq quoting: \ and ' escaped). */
    private static String gsqlConninfo(String port, String password) {
        String p = password == null ? "" : password.replace("\\", "\\\\").replace("'", "\\'");
        return "host=127.0.0.1 port=" + port + " user=" + Gbase8cRemoteFields.LOGIN_USERNAME
                + " password='" + p + "' dbname=" + Gbase8cRemoteFields.DEFAULT_DATABASE;
    }

    /** Best-effort stop of a previously wizard-installed instance (used by install/uninstall). */
    private static void stopViaGsCtl(RemoteInstallExecutionContext ctx) throws IOException {
        String installPath = ctx.fieldValue(Gbase8cRemoteFields.GC_INSTALL_PATH);
        ctx.executeCommandWithExitStatus("test -x " + ctx.shellQuote(installPath + "/bin/gs_ctl")
                + " && su -s /bin/bash " + Gbase8cRemoteFields.OS_USER_NAME + " -c "
                + ctx.shellQuote(installPath + "/bin/gs_ctl stop -D " + installPath + "/data/single_node -m fast")
                + " >>" + INSTALL_LOG + " 2>&1 || true");
    }

    private static void stopViaGsCtl(RemoteUninstallExecutionContext ctx) throws IOException {
        String script = "gcbin=$(sed -n 's/^ExecStart=\\(\\S*\\)\\/gs_ctl .*/\\1/p' " + UNIT_PATH + " 2>/dev/null | head -1);"
                + "gcdata=$(sed -n 's/^Environment=GAUSSDATA=//p' " + UNIT_PATH + " 2>/dev/null | head -1);"
                + "[ -n \"$gcbin\" ] && [ -n \"$gcdata\" ] && su -s /bin/bash " + Gbase8cRemoteFields.OS_USER_NAME
                + " -c \"$gcbin/gs_ctl stop -D $gcdata -m fast\" >>" + INSTALL_LOG + " 2>&1 || true";
        ctx.executeCommandWithExitStatus(script);
    }

    private static String datadir(RemoteInstallExecutionContext ctx) throws Exception {
        String dir;
        try {
            dir = ctx.fieldValue(Gbase8cRemoteFields.GC_DATADIR);
        } catch (IllegalStateException e) {
            dir = "";
        }
        if (dir == null || dir.isBlank()) {
            dir = ctx.fieldValue(Gbase8cRemoteFields.GC_INSTALL_PATH) + "/data/single_node";
            ctx.setFieldValue(Gbase8cRemoteFields.GC_DATADIR, dir);
        }
        return dir;
    }

    /** Detected GBase 8c bin directory; falls back to detection when not cached by step 3. */
    private static String binDir(RemoteInstallExecutionContext ctx) throws Exception {
        String dir;
        try {
            dir = ctx.fieldValue(Gbase8cRemoteFields.GC_BINDIR);
        } catch (IllegalStateException e) {
            dir = "";
        }
        if (dir == null || dir.isBlank()) {
            dir = detectBinDir(ctx);
            ctx.setFieldValue(Gbase8cRemoteFields.GC_BINDIR, dir);
        }
        return dir;
    }

    /** simpleInstall layout: binaries live in <install>/bin (gs_ctl, gsql, gaussdb). */
    private static String detectBinDir(RemoteInstallExecutionContext ctx) throws Exception {
        String installPath = ctx.fieldValue(Gbase8cRemoteFields.GC_INSTALL_PATH);
        String found = ctx.executeCommand("find " + ctx.shellQuote(installPath)
                + " -maxdepth 3 -type f -name gs_ctl 2>/dev/null | head -1").trim();
        if (!found.isEmpty() && found.contains("/")) {
            return found.substring(0, found.lastIndexOf('/'));
        }
        throwWithLog(ctx, I18n.t("remote.install.gbase8c.error.bindir_not_found",
                "GBase 8c binaries (bin/gs_ctl) not found after installation."));
        return null; // unreachable
    }

    private static void throwWithLog(RemoteInstallExecutionContext ctx, String message) throws Exception {
        String diagnostics = ctx.executeCommand("tail -n 50 " + INSTALL_LOG + " 2>/dev/null");
        if (!diagnostics.isBlank()) {
            message += "\n\n" + diagnostics;
        }
        throw new Exception(message);
    }

    /** First driver jar found in the local extlib/GBASE 8C folder, or the conventional name. */
    private static String detectLocalDriverJar() {
        File dir = new File("extlib/GBASE 8C");
        File[] jars = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".jar"));
        if (jars != null && jars.length > 0) {
            return jars[0].getName();
        }
        return "gsjdbc4.jar";
    }
}
