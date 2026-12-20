package com.dbboys.dialect.opengauss;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.Connect;
import com.dbboys.remote.RemoteInstallExecutionContext;
import com.dbboys.remote.RemoteKernelTuner;
import com.dbboys.remote.RemoteSystemInfoCollector;
import com.dbboys.remote.RemoteUninstallExecutionContext;
import com.dbboys.ui.component.CustomInlineCssTextArea;

import java.io.File;
import java.io.IOException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * openGauss remote install workflow, following the official openGauss
 * deployment guide (安装指南 → 企业级安装, 单节点):
 * <ol>
 *   <li>create the omm user/dbgrp group ({@code groupadd dbgrp; useradd -g dbgrp omm})</li>
 *   <li>as omm, extract the openGauss-All package under
 *       {@code /home/omm/opengauss_package}, then extract the OM package
 *       (openGauss-OM-*.tar.gz, provides script/gs_preinstall)</li>
 *   <li>generate cluster_config.xml from the official template parameters
 *       (single node, one DN, no CM)</li>
 *   <li>as root, run {@code script/gs_preinstall -U omm -G dbgrp -X cluster_config.xml}</li>
 *   <li>as omm, run {@code gs_install -X cluster_config.xml} (password on stdin)</li>
 * </ol>
 * A single-node cluster has one DN; clients connect to dataPortBase.
 * gs_preinstall/gs_install are python3 scripts: the host needs python3.
 */
public final class OpenGaussRemoteWorkflow {
    private static final Logger log = LogManager.getLogger(OpenGaussRemoteWorkflow.class);
    private static final String RESULT_TITLE_STYLE = "-fx-fill: -color-accent-fg;-fx-font-weight: bold;-fx-font-family:system;";
    private static final String RESULT_BODY_STYLE = "-fx-fill: -color-fg-default; -fx-font-weight: normal;-fx-font-family:Courier New;";
    private static final String UNIT_NAME = "opengauss";
    private static final String UNIT_PATH = "/etc/systemd/system/opengauss.service";
    private static final String INSTALL_LOG = "/tmp/dbboys_opengauss_install.log";
    /** Package extraction root (omm home), mirrors the GBase 8c layout. */
    private static final String PACKAGE_DIR = "/home/omm/opengauss_package";
    private static final String CLUSTER_XML = PACKAGE_DIR + "/cluster_config.xml";

    private OpenGaussRemoteWorkflow() {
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
                extractAndGenerateClusterConfig(ctx);
                return;
            case 4:
                tuneKernelParameters(ctx);
                return;
            case 5:
                preinstall(ctx);
                return;
            case 6:
                installAndConfigure(ctx);
                return;
            case 7:
                startAndVerify(ctx);
                return;
            case 8:
                enableAutostart(ctx);
                return;
            default:
                throw new IllegalArgumentException("Unknown openGauss install step: " + stepNo);
        }
    }

    public static void afterInstallSteps(RemoteInstallExecutionContext ctx) {
    }

    public static void executeUninstallStep(int stepNo, RemoteUninstallExecutionContext ctx) throws Exception {
        switch (stepNo) {
            case 1:
                ctx.executeCommandWithExitStatus("systemctl stop " + UNIT_NAME + ".service 2>/dev/null || true");
                stopCluster(ctx);
                ctx.executeCommandWithExitStatus("pkill -9 -x gaussdb || true");
                return;
            case 2:
                ctx.executeCommandWithExitStatus("systemctl disable " + UNIT_NAME + ".service 2>/dev/null || true");
                ctx.executeCommandWithExitStatus("rm -f " + UNIT_PATH + "; systemctl daemon-reload 2>/dev/null || true");
                return;
            case 3: {
                // Recover the install root from the wizard-generated unit (deleted above):
                // GAUSSDATA is <install>/data/dn, so the install root is two levels up.
                String script = "ogdata=$(sed -n 's/^Environment=GAUSSDATA=//p' " + UNIT_PATH + " 2>/dev/null | head -1);"
                        + "oginstall=$(dirname \"$(dirname \"$ogdata\")\" 2>/dev/null);"
                        + "[ -n \"$oginstall\" ] && [ \"$oginstall\" != \"/\" ] || oginstall=/opt/opengauss;"
                        + "rm -rf \"$oginstall\" " + PACKAGE_DIR + ";"
                        + "rm -f " + UNIT_PATH + ";"
                        + "systemctl daemon-reload 2>/dev/null || true";
                if (ctx.executeCommandWithExitStatus(script) != 0) {
                    throw new Exception(I18n.t("remote.uninstall.opengauss.error.remove_dirs_failed", "Failed to remove openGauss directories."));
                }
                return;
            }
            case 4:
                if (ctx.executeCommandWithExitStatus("id " + OpenGaussRemoteFields.OS_USER_NAME) == 0) {
                    ctx.executeCommandWithExitStatus("userdel -r -f " + OpenGaussRemoteFields.OS_USER_NAME + " 2>/dev/null || true");
                }
                ctx.executeCommandWithExitStatus("groupdel " + OpenGaussRemoteFields.OS_GROUP_NAME + " 2>/dev/null || true");
                return;
            default:
                throw new IllegalArgumentException("Unknown openGauss uninstall step: " + stepNo);
        }
    }

    public static void populateInstallResult(RemoteInstallExecutionContext ctx, CustomInlineCssTextArea databaseInfoArea) throws Exception {
        String packagePath = ctx.remotePackagePath() == null ? "" : ctx.remotePackagePath().trim();
        String packageName = packagePath.isEmpty() ? "" : new File(packagePath.split("\\s+")[0]).getName();
        String binDir = binDir(ctx);
        String datadir = datadir(ctx);
        String port = ctx.fieldValue(OpenGaussRemoteFields.OG_PORT);
        String password = ctx.fieldValue(OpenGaussRemoteFields.OG_PASSWORD);
        String gsql = gsqlAsOmm(ctx, port, password, "select version()");

        databaseInfoArea.replaceText("");
        databaseInfoArea.append(I18n.t("remote.install.result.db_version", "Database version") + "\n", RESULT_TITLE_STYLE);
        databaseInfoArea.append(packageName + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(ctx.executeCommand(gsql + " 2>/dev/null") + "\n\n", RESULT_BODY_STYLE);

        databaseInfoArea.append(I18n.t("remote.install.result.db_instance_info", "Database instance info") + "\n", RESULT_TITLE_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.install_path", "Install path") + ": " + binDir + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.data_path", "Data path") + ": " + datadir + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.listen_ip", "Listen IP") + ": " + ctx.fieldValue(OpenGaussRemoteFields.OG_LISTEN_ADDRESSES) + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.port", "Port") + ": " + port + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.user_password", "User/password") + ": "
                + OpenGaussRemoteFields.DB_USER_NAME + "/" + password + "\n\n", RESULT_BODY_STYLE);

        // System info goes through the unified renderer (same interface and
        // title/text styles as the wizard's step-2 system-info panel)
        RemoteSystemInfoCollector.appendSystemInfo(databaseInfoArea, ctx);
    }

    public static Connect buildInstalledConnect(RemoteInstallExecutionContext ctx) {
        OpenGaussDialect dialect = new OpenGaussDialect();
        Connect connect = new Connect();
        connect.setDbtype(dialect.getDbType());
        connect.setIp(ctx.host());
        connect.setPort(ctx.fieldValue(OpenGaussRemoteFields.OG_PORT));
        connect.setCatalog(OpenGaussRemoteFields.DEFAULT_DATABASE);
        connect.setUsername(OpenGaussRemoteFields.DB_USER_NAME);
        connect.setPassword(ctx.fieldValue(OpenGaussRemoteFields.OG_PASSWORD));
        connect.setDriver(detectLocalDriverJar());
        connect.setProps(dialect.connection().defaultConnectionProps());
        return connect;
    }

    // ==================== Install step implementations ====================

    private static void cleanupExistingInstall(RemoteInstallExecutionContext ctx) throws Exception {
        String installPath = ctx.fieldValue(OpenGaussRemoteFields.OG_INSTALL_PATH);
        ctx.executeCommandWithExitStatus("systemctl stop " + UNIT_NAME + ".service 2>/dev/null || true");
        stopCluster(ctx);
        ctx.executeCommandWithExitStatus("pkill -9 -x gaussdb || true");
        ctx.executeCommandWithExitStatus("systemctl disable " + UNIT_NAME + ".service 2>/dev/null || true");
        ctx.executeCommandWithExitStatus("rm -f " + UNIT_PATH + "; systemctl daemon-reload 2>/dev/null || true");
        if (ctx.executeCommandWithExitStatus("rm -rf " + ctx.shellQuote(installPath) + " " + PACKAGE_DIR) != 0) {
            throw new Exception(I18n.t("remote.install.opengauss.error.cleanup_failed", "Failed to clean existing openGauss installation."));
        }
        if (ctx.executeCommandWithExitStatus("id " + OpenGaussRemoteFields.OS_USER_NAME) == 0) {
            ctx.executeCommandWithExitStatus("userdel -r -f " + OpenGaussRemoteFields.OS_USER_NAME + " 2>/dev/null || true");
        }
        ctx.executeCommandWithExitStatus("groupdel " + OpenGaussRemoteFields.OS_GROUP_NAME + " 2>/dev/null || true");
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
            throw new Exception(I18n.t("remote.install.opengauss.error.package_required",
                    "An openGauss-All install package (.tar.gz) is required: ") + first);
        }
        if (ctx.executeCommandWithExitStatus("command -v tar >/dev/null") != 0) {
            throw new Exception(I18n.t("remote.install.opengauss.error.tar_missing",
                    "tar is required to extract the install package."));
        }
        // 内层 Server 包是 .tar.bz2，gs_install 解包需要 bzip2
        if (ctx.executeCommandWithExitStatus("command -v bzip2 >/dev/null") != 0) {
            throw new Exception(I18n.t("remote.install.opengauss.error.bzip2_missing",
                    "bzip2 is required to extract the inner server package (.tar.bz2)."));
        }
        // gs_preinstall/gs_install 是 python3 脚本（#!/usr/bin/env python3）
        if (ctx.executeCommandWithExitStatus("command -v python3 >/dev/null") != 0) {
            throw new Exception(I18n.t("remote.install.opengauss.error.python3_missing",
                    "python3 is required by gs_preinstall/gs_install (install the python3 package first)."));
        }
        String port = ctx.fieldValue(OpenGaussRemoteFields.OG_PORT);
        if (port == null || !port.matches("\\d+")) {
            throw new Exception(I18n.t("remote.install.opengauss.error.port_invalid", "Port must be a number: ") + port);
        }
        // 官方文档要求 hostname 与 /etc/hostname 一致（gs_preinstall 检查）
        String hostname = ctx.executeCommand("hostname").trim();
        if (hostname.isEmpty()) {
            throw new Exception(I18n.t("remote.install.opengauss.error.hostname_missing",
                    "Failed to resolve the remote hostname for cluster_config.xml."));
        }
        String password = ctx.fieldValue(OpenGaussRemoteFields.OG_PASSWORD);
        if (password == null || password.length() < 8 || password.length() > 16) {
            throw new Exception(I18n.t("remote.install.opengauss.error.password_invalid",
                    "Password must be 8-16 characters (openGauss complexity rule)."));
        }
        if (ctx.executeCommandWithExitStatus("mkdir -p /tmp && test -w /tmp") != 0) {
            throw new Exception(I18n.t("remote.install.opengauss.error.tmp_not_writable", "/tmp is not writable."));
        }
    }

    /**
     * Create the omm user/dbgrp group, extract the openGauss-All package as omm
     * under /home/omm/opengauss_package, extract the OM package (provides
     * script/gs_preinstall), then generate cluster_config.xml with the official
     * template parameters for a single node (no CM).
     */
    private static void extractAndGenerateClusterConfig(RemoteInstallExecutionContext ctx) throws Exception {
        String packagePath = ctx.remotePackagePath().trim().split("\\s+")[0];
        String installPath = ctx.fieldValue(OpenGaussRemoteFields.OG_INSTALL_PATH);
        String port = ctx.fieldValue(OpenGaussRemoteFields.OG_PORT).replaceAll("[^0-9]", "");
        String userName = OpenGaussRemoteFields.OS_USER_NAME;
        String groupName = OpenGaussRemoteFields.OS_GROUP_NAME;
        String hostname = ctx.executeCommand("hostname").trim();
        String hostIp = ctx.host();

        // 参数按官方模板 cluster_config_template.xml（script/gspylib/etc/conf/）；
        // 单节点：nodeNames 一台、dataNode1 只有主节点路径、syncNum=0，无 CN/GTM/CM。
        String clusterXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ROOT>
                    <CLUSTER>
                        <PARAM name="clusterName" value="opengauss_cluster"/>
                        <PARAM name="nodeNames" value="%s"/>
                        <PARAM name="gaussdbAppPath" value="%s/app"/>
                        <PARAM name="gaussdbLogPath" value="%s/log"/>
                        <PARAM name="tmpMppdbPath" value="%s/tmp"/>
                        <PARAM name="gaussdbToolPath" value="%s/om"/>
                        <PARAM name="corePath" value="%s/corefile"/>
                        <PARAM name="backIp1s" value="%s"/>
                    </CLUSTER>
                    <DEVICELIST>
                        <DEVICE sn="%s">
                            <PARAM name="name" value="%s"/>
                            <PARAM name="azName" value="AZ1"/>
                            <PARAM name="azPriority" value="1"/>
                            <PARAM name="backIp1" value="%s"/>
                            <PARAM name="sshIp1" value="%s"/>
                            <PARAM name="dataNum" value="1"/>
                            <PARAM name="dataPortBase" value="%s"/>
                            <PARAM name="dataNode1" value="%s/data/dn"/>
                            <PARAM name="dataNode1_syncNum" value="0"/>
                        </DEVICE>
                    </DEVICELIST>
                </ROOT>
                """.formatted(hostname,
                installPath, installPath, installPath, installPath, installPath, hostIp,
                hostname, hostname, hostIp, hostIp, port, installPath);

        String prepare = "set -e;"
                + "getent group " + groupName + " >/dev/null || groupadd " + groupName + ";"
                + "id " + userName + " >/dev/null 2>&1 || useradd -g " + groupName + " -m -d /home/" + userName + " -s /bin/bash " + userName + ";"
                // gs_preinstall 要求 hostname 可解析
                + "grep -qw " + hostname + " /etc/hosts || echo " + hostIp + " " + hostname + " >> /etc/hosts;"
                + "rm -rf " + PACKAGE_DIR + ";"
                + "mkdir -p " + PACKAGE_DIR + " " + ctx.shellQuote(installPath) + ";"
                // 解包以 omm 身份执行，而安装包可能在 omm 不可读的目录（如 /root）：
                // 先复制到安装目录并授权，omm 解本地副本
                + "cp " + ctx.shellQuote(packagePath) + " " + PACKAGE_DIR + "/;"
                + "chown -R " + userName + ":" + groupName + " " + PACKAGE_DIR + " " + ctx.shellQuote(installPath);
        if (ctx.executeCommandWithExitStatus(prepare) != 0) {
            throw new Exception(I18n.t("remote.install.opengauss.error.prepare_failed", "Failed to prepare the omm user and install directory."));
        }

        String packageName = new File(packagePath).getName();
        // openGauss-All 内含 OM 包（script/gs_preinstall）与 Server 包（.tar.bz2，由
        // gs_install 解包）；此处只需解出 OM 包
        String extractAsOmm = "cd " + PACKAGE_DIR
                + " && tar -xzf " + ctx.shellQuote(packageName)
                + " && om=$(find . -maxdepth 1 -name 'openGauss-OM-*.tar.gz' | head -1)"
                + " && test -n \"$om\""
                + " && tar -xzf \"$om\""
                + " && test -f script/gs_preinstall";
        String extract = "{ su - " + userName + " -c " + ctx.shellQuote(extractAsOmm) + "; } >>" + INSTALL_LOG + " 2>&1";
        if (ctx.executeCommandWithExitStatus(extract) != 0) {
            throwWithLog(ctx, I18n.t("remote.install.opengauss.error.extract_failed",
                    "Failed to extract the openGauss-All/OM package."));
        }

        String writeXml = "set -e;"
                + "cat > " + CLUSTER_XML + " <<'EOF'\n" + clusterXml + "EOF\n"
                + "chown -R " + userName + ":" + groupName + " " + PACKAGE_DIR + " " + ctx.shellQuote(installPath) + ";"
                + "chmod -R 755 " + PACKAGE_DIR;
        if (ctx.executeCommandWithExitStatus(writeXml) != 0) {
            throw new Exception(I18n.t("remote.install.opengauss.error.cluster_xml_failed",
                    "Failed to generate cluster_config.xml."));
        }
        ctx.setFieldValue(OpenGaussRemoteFields.OG_DATADIR, installPath + "/data/dn");
    }

    /** 官方文档要求：kernel.sem 的 SEMMNI 不小于 321，否则安装检查失败。 */
    private static void tuneKernelParameters(RemoteInstallExecutionContext ctx) throws Exception {
        RemoteKernelTuner.apply(ctx, OpenGaussRemoteFields.OS_USER_NAME,
                java.util.List.of("kernel.sem=250 85000 250 330"),
                java.util.List.of(
                        "soft nofile 65536",
                        "hard nofile 65536"));
    }

    /**
     * gs_preinstall prepares the OS environment and the om tooling; per the
     * official guide it runs as root from the script/ directory:
     * {@code cd script/ && ./gs_preinstall -U omm -G dbgrp -X cluster_config.xml}.
     * It may prompt interactively; answer yes to continue. Single-node trust:
     * pre-build root's SSH trust to itself.
     */
    private static void preinstall(RemoteInstallExecutionContext ctx) throws Exception {
        String selfTrust = "mkdir -p /root/.ssh && chmod 700 /root/.ssh;"
                + "[ -f /root/.ssh/id_rsa ] || ssh-keygen -t rsa -N '' -f /root/.ssh/id_rsa -q;"
                + "touch /root/.ssh/authorized_keys && chmod 600 /root/.ssh/authorized_keys;"
                + "grep -qf /root/.ssh/id_rsa.pub /root/.ssh/authorized_keys"
                + " || cat /root/.ssh/id_rsa.pub >> /root/.ssh/authorized_keys;"
                + "printf 'Host *\\n  StrictHostKeyChecking no\\n' > /root/.ssh/config;"
                + "chmod 600 /root/.ssh/config";
        // gs_preinstall 的 "Setting Cgroup" 依赖 cgconfig 服务（libcgroup），
        // 最小化安装的 CentOS 上该服务默认未启动，会导致检查失败
        String script = selfTrust + ";"
                + "systemctl start cgconfig 2>/dev/null || true;"
                + "preinstall=$(find " + PACKAGE_DIR + " -maxdepth 3 -name gs_preinstall -type f 2>/dev/null | head -1);"
                + "test -n \"$preinstall\" || exit 97;"
                + "cd \"$(dirname \"$preinstall\")\";"
                + "yes | ./gs_preinstall -U " + OpenGaussRemoteFields.OS_USER_NAME
                + " -G " + OpenGaussRemoteFields.OS_GROUP_NAME + " -X " + CLUSTER_XML;
        if (ctx.executeCommandWithExitStatus("{ " + script + "; } >>" + INSTALL_LOG + " 2>&1") != 0) {
            throwWithLog(ctx, I18n.t("remote.install.opengauss.error.preinstall_failed",
                    "Failed to run gs_preinstall."));
        }
    }

    /**
     * gs_install runs as the omm user ({@code su - omm}); per the official
     * guide it prompts for the initial database password (8-16 chars, 3 of 4
     * character classes), so feed it twice on stdin. Afterwards allow remote
     * password login and set listen_addresses.
     */
    private static void installAndConfigure(RemoteInstallExecutionContext ctx) throws Exception {
        String password = ctx.fieldValue(OpenGaussRemoteFields.OG_PASSWORD);
        String datadir = datadir(ctx);
        String listenAddresses = ctx.fieldValue(OpenGaussRemoteFields.OG_LISTEN_ADDRESSES).replace("'", "");

        String install = "{ echo " + shellSingleQuote(password) + "; echo " + shellSingleQuote(password) + "; }"
                + " | su - " + OpenGaussRemoteFields.OS_USER_NAME + " -c "
                + ctx.shellQuote("gs_install -X " + CLUSTER_XML);
        if (ctx.executeCommandWithExitStatus("{ " + install + "; } >>" + INSTALL_LOG + " 2>&1") != 0) {
            throwWithLog(ctx, I18n.t("remote.install.opengauss.error.install_failed",
                    "Failed to run gs_install."));
        }
        String binDir = detectBinDir(ctx);
        ctx.setFieldValue(OpenGaussRemoteFields.OG_BINDIR, binDir);
        createRemoteUser(ctx, binDir);

        // openGauss 默认口令算法是 sha256
        String confExtra = "\n# dbboys remote install settings\n"
                + "listen_addresses = '" + listenAddresses + "'\n"
                + "logging_collector = on\n";
        String hbaExtra = "\n# dbboys remote install: allow remote password login\n"
                + "host all all 0.0.0.0/0 sha256\n"
                + "host all all ::/0 sha256\n";
        String configure = "set -e;"
                + "cat >> " + ctx.shellQuote(datadir + "/postgresql.conf") + " <<'EOF'\n" + confExtra + "EOF\n"
                + "cat >> " + ctx.shellQuote(datadir + "/pg_hba.conf") + " <<'EOF'\n" + hbaExtra + "EOF\n"
                + "chown " + OpenGaussRemoteFields.OS_USER_NAME + ":" + OpenGaussRemoteFields.OS_GROUP_NAME
                + " " + ctx.shellQuote(datadir + "/postgresql.conf") + " " + ctx.shellQuote(datadir + "/pg_hba.conf");
        if (ctx.executeCommandWithExitStatus(configure) != 0) {
            throw new Exception(I18n.t("remote.install.opengauss.error.configure_failed", "Failed to configure postgresql.conf/pg_hba.conf."));
        }
    }

    private static void startAndVerify(RemoteInstallExecutionContext ctx) throws Exception {
        String datadir = datadir(ctx);
        String port = ctx.fieldValue(OpenGaussRemoteFields.OG_PORT).replaceAll("[^0-9]", "");
        String password = ctx.fieldValue(OpenGaussRemoteFields.OG_PASSWORD);
        String binDir = binDir(ctx);
        String installPath = ctx.fieldValue(OpenGaussRemoteFields.OG_INSTALL_PATH);
        String gaussHome = installPath + "/app";
        String tmpDir = installPath + "/tmp";
        String gsqlSelect1 = gsqlAsOmm(ctx, port, password, "select 1");
        String gsqlVersion = gsqlAsOmm(ctx, port, password, "select version()");
        String unit = """
                [Unit]
                Description=openGauss database server
                After=network.target

                [Service]
                Type=forking
                User=omm
                Group=dbgrp
                Environment=GAUSSDATA=%s
                Environment=GAUSSHOME=%s
                Environment=LD_LIBRARY_PATH=%s/lib
                Environment=PGHOST=%s
                Environment=GAUSSLOG=%s
                ExecStart=%s/gs_ctl start -D %s -w -t 120
                ExecStop=%s/gs_ctl stop -D %s -m fast
                ExecReload=%s/gs_ctl reload -D %s
                TimeoutSec=130
                Restart=on-failure
                LimitNOFILE=65535

                [Install]
                WantedBy=multi-user.target
                """.formatted(datadir, gaussHome, gaussHome, tmpDir, installPath + "/log/omm",
                binDir, datadir, binDir, datadir, binDir, datadir);
        // gs_install already started the cluster with the pre-config settings;
        // restart under the systemd unit so the new listen_addresses takes effect.
        String script = "su - " + OpenGaussRemoteFields.OS_USER_NAME + " -c "
                + ctx.shellQuote(binDir + "/gs_ctl stop -D " + datadir + " -m fast")
                + " >>" + INSTALL_LOG + " 2>&1 || true;"
                + "set -e;"
                + "cat > " + UNIT_PATH + " <<'EOF'\n" + unit + "EOF\n"
                + "systemctl daemon-reload;"
                + "systemctl start " + UNIT_NAME + ".service;"
                + "for i in $(seq 1 30); do "
                + gsqlSelect1 + " >/dev/null 2>&1 && break; sleep 2; done;"
                + "{ " + gsqlVersion + "; } >>" + INSTALL_LOG + " 2>&1";
        if (ctx.executeCommandWithExitStatus(script) != 0) {
            String diagnostics = ctx.executeCommand("{ systemctl status " + UNIT_NAME + ".service --no-pager 2>/dev/null | tail -n 20;"
                    + " echo; tail -n 10 " + INSTALL_LOG + " 2>/dev/null; } 2>&1");
            String message = I18n.t("remote.install.opengauss.error.start_verify_failed", "Failed to start openGauss or verify the connection.");
            if (!diagnostics.isBlank()) {
                message += "\n\n" + diagnostics;
            }
            throw new Exception(message);
        }
    }

    private static void enableAutostart(RemoteInstallExecutionContext ctx) throws Exception {
        if (ctx.executeCommandWithExitStatus("systemctl enable " + UNIT_NAME + ".service") != 0) {
            throw new Exception(I18n.t("remote.install.opengauss.error.autostart_failed", "Failed to enable openGauss autostart."));
        }
    }

    // ==================== Helpers ====================

    /**
     * openGauss 禁止初始用户（安装 OS 用户）远程连接
     * （FATAL: Forbid remote connection with initial user），
     * 安装后通过本地 gsql 创建专用的远程 SYSADMIN 用户。
     */
    private static void createRemoteUser(RemoteInstallExecutionContext ctx, String binDir) throws Exception {
        String port = ctx.fieldValue(OpenGaussRemoteFields.OG_PORT).replaceAll("[^0-9]", "");
        String password = ctx.fieldValue(OpenGaussRemoteFields.OG_PASSWORD);
        String sql = "CREATE USER " + OpenGaussRemoteFields.DB_USER_NAME + " WITH SYSADMIN PASSWORD '"
                + (password == null ? "" : password.replace("'", "''")) + "'";
        String cmd = "su - " + OpenGaussRemoteFields.OS_USER_NAME + " -c "
                + ctx.shellQuote(binDir + "/gsql -d postgres -p " + port + " -c " + ctx.shellQuote(sql));
        try {
            ctx.executeCommand(cmd);
        } catch (Exception e) {
            throw new Exception(I18n.t("remote.install.opengauss.error.create_user_failed",
                    "Failed to create the remote database user.") + "\n" + e.getMessage());
        }
    }

    /** Wrap a value in single quotes for embedding inside a shell command line. */
    private static String shellSingleQuote(String value) {
        return "'" + (value == null ? "" : value.replace("'", "'\\''")) + "'";
    }

    /**
     * Run gsql over TCP as the omm user. openGauss 系 gsql 不支持 libpq
     * conninfo 串（会把整串当库名并挂起等待输密码），必须用显式
     * -h/-p/-U/-d/-W 参数形式；查询（-tc）也必须放在 su -c 的引号内，
     * 否则会被 su 当作自身选项解析。
     */
    private static String gsqlAsOmm(RemoteInstallExecutionContext ctx, String port, String password,
                                    String query) throws Exception {
        return "su - " + OpenGaussRemoteFields.OS_USER_NAME + " -c "
                + ctx.shellQuote(binDir(ctx) + "/gsql -h 127.0.0.1 -p " + port
                        + " -U " + OpenGaussRemoteFields.DB_USER_NAME
                        + " -d " + OpenGaussRemoteFields.DEFAULT_DATABASE
                        + " -W " + ctx.shellQuote(password)
                        + " -tc " + ctx.shellQuote(query));
    }

    /** Best-effort cluster stop (install: via detected bin dir; uninstall: via the unit). */
    private static void stopCluster(RemoteInstallExecutionContext ctx) throws IOException {
        String installPath = ctx.fieldValue(OpenGaussRemoteFields.OG_INSTALL_PATH);
        ctx.executeCommandWithExitStatus("test -x " + ctx.shellQuote(installPath + "/app/bin/gs_ctl")
                + " && su - " + OpenGaussRemoteFields.OS_USER_NAME + " -c "
                + ctx.shellQuote(installPath + "/app/bin/gs_ctl stop -D " + installPath + "/data/dn -m fast")
                + " >>" + INSTALL_LOG + " 2>&1 || true");
    }

    private static void stopCluster(RemoteUninstallExecutionContext ctx) throws IOException {
        String script = "ogbin=$(sed -n 's/^ExecStart=\\(\\S*\\)\\/gs_ctl .*/\\1/p' " + UNIT_PATH + " 2>/dev/null | head -1);"
                + "ogdata=$(sed -n 's/^Environment=GAUSSDATA=//p' " + UNIT_PATH + " 2>/dev/null | head -1);"
                + "[ -n \"$ogbin\" ] && [ -n \"$ogdata\" ] && su - " + OpenGaussRemoteFields.OS_USER_NAME
                + " -c \"$ogbin/gs_ctl stop -D $ogdata -m fast\" >>" + INSTALL_LOG + " 2>&1 || true";
        ctx.executeCommandWithExitStatus(script);
    }

    private static String datadir(RemoteInstallExecutionContext ctx) throws Exception {
        String dir;
        try {
            dir = ctx.fieldValue(OpenGaussRemoteFields.OG_DATADIR);
        } catch (IllegalStateException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            dir = "";
        }
        if (dir == null || dir.isBlank()) {
            dir = ctx.fieldValue(OpenGaussRemoteFields.OG_INSTALL_PATH) + "/data/dn";
            ctx.setFieldValue(OpenGaussRemoteFields.OG_DATADIR, dir);
        }
        return dir;
    }

    /** Detected openGauss bin directory; falls back to detection when not cached by step 5. */
    private static String binDir(RemoteInstallExecutionContext ctx) throws Exception {
        String dir;
        try {
            dir = ctx.fieldValue(OpenGaussRemoteFields.OG_BINDIR);
        } catch (IllegalStateException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            dir = "";
        }
        if (dir == null || dir.isBlank()) {
            dir = detectBinDir(ctx);
            ctx.setFieldValue(OpenGaussRemoteFields.OG_BINDIR, dir);
        }
        return dir;
    }

    /**
     * Official layout: GAUSSHOME = <install>/app, so binaries live in
     * <install>/app/bin. openGauss makes app a symlink to the versioned
     * app_<hash> directory — find needs -H to descend into it.
     */
    private static String detectBinDir(RemoteInstallExecutionContext ctx) throws Exception {
        String installPath = ctx.fieldValue(OpenGaussRemoteFields.OG_INSTALL_PATH);
        String found = ctx.executeCommand("find -H " + ctx.shellQuote(installPath + "/app")
                + " -maxdepth 3 -type f -name gs_ctl 2>/dev/null | head -1").trim();
        if (!found.isEmpty() && found.contains("/")) {
            return found.substring(0, found.lastIndexOf('/'));
        }
        throwWithLog(ctx, I18n.t("remote.install.opengauss.error.bindir_not_found",
                "openGauss binaries (app/bin/gs_ctl) not found after installation."));
        return null; // unreachable
    }

    private static void throwWithLog(RemoteInstallExecutionContext ctx, String message) throws Exception {
        String diagnostics = ctx.executeCommand("tail -n 50 " + INSTALL_LOG + " 2>/dev/null");
        if (!diagnostics.isBlank()) {
            message += "\n\n" + diagnostics;
        }
        throw new Exception(message);
    }

    /** First driver jar found in the local extlib/OPENGAUSS folder, or the conventional name. */
    private static String detectLocalDriverJar() {
        File dir = new File("extlib/OPENGAUSS");
        File[] jars = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".jar"));
        if (jars != null && jars.length > 0) {
            return jars[0].getName();
        }
        return "opengauss-jdbc.jar";
    }
}
