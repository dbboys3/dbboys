package com.dbboys.dialect.gbase8c;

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
 * GBase 8c remote install workflow, following the official GBase 8c V6
 * deployment guide (安装指南 → 安装部署, 集中式安装):
 * <ol>
 *   <li>create the gbase user/group ({@code groupadd gbase; useradd -g gbase gbase})</li>
 *   <li>as gbase, extract the package under {@code /home/gbase/gbase_package}
 *       (pkg_path; extracting directly into /home/gbase is forbidden)</li>
 *   <li>run {@code install.sh single} (集中式) from the extracted directory</li>
 *   <li>generate cluster_config.xml from the official template parameters</li>
 *   <li>as root, run {@code script/gs_preinstall -U gbase -G gbase -X cluster_config.xml}</li>
 *   <li>as gbase, run {@code gs_install -X cluster_config.xml} (password on stdin)</li>
 * </ol>
 * A single-node cluster has one DN; clients connect to dataPortBase (15400).
 */
public final class Gbase8cRemoteWorkflow {
    private static final Logger log = LogManager.getLogger(Gbase8cRemoteWorkflow.class);
    private static final String RESULT_TITLE_STYLE = "-fx-fill: -color-accent-fg;-fx-font-weight: bold;-fx-font-family:system;";
    private static final String RESULT_BODY_STYLE = "-fx-fill: -color-fg-default; -fx-font-weight: normal;-fx-font-family:Courier New;";
    private static final String UNIT_NAME = "gbase8c";
    private static final String UNIT_PATH = "/etc/systemd/system/gbase8c.service";
    private static final String INSTALL_LOG = "/tmp/dbboys_gbase8c_install.log";
    /** Official layout (pkg_path 默认值): package is extracted here, as the gbase user. */
    private static final String PACKAGE_DIR = "/home/gbase/gbase_package";
    private static final String CLUSTER_XML = PACKAGE_DIR + "/cluster_config.xml";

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
                throw new IllegalArgumentException("Unknown GBase 8c install step: " + stepNo);
        }
    }

    public static void afterInstallSteps(RemoteInstallExecutionContext ctx) {
    }

    public static void executeUninstallStep(int stepNo, RemoteUninstallExecutionContext ctx) throws Exception {
        switch (stepNo) {
            case 1:
                ctx.executeCommandWithExitStatus("systemctl stop " + UNIT_NAME + ".service 2>/dev/null || true");
                stopCluster(ctx);
                // V6 的数据库进程名是 gbased（旧版本为 gaussdb）
                ctx.executeCommandWithExitStatus("pkill -9 -x gbased || true; pkill -9 -x gaussdb || true");
                return;
            case 2:
                ctx.executeCommandWithExitStatus("systemctl disable " + UNIT_NAME + ".service 2>/dev/null || true");
                ctx.executeCommandWithExitStatus("rm -f " + UNIT_PATH + "; systemctl daemon-reload 2>/dev/null || true");
                return;
            case 3: {
                // Recover the install root from the wizard-generated unit (deleted above):
                // GAUSSDATA is <install>/data/dn, so the install root is two levels up.
                String script = "gcdata=$(sed -n 's/^Environment=GAUSSDATA=//p' " + UNIT_PATH + " 2>/dev/null | head -1);"
                        + "gcinstall=$(dirname \"$(dirname \"$gcdata\")\" 2>/dev/null);"
                        + "[ -n \"$gcinstall\" ] && [ \"$gcinstall\" != \"/\" ] || gcinstall=/opt/gbase8c;"
                        + "rm -rf \"$gcinstall\" " + PACKAGE_DIR + ";"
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
                }
                ctx.executeCommandWithExitStatus("groupdel " + Gbase8cRemoteFields.OS_GROUP_NAME + " 2>/dev/null || true");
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
        String gsql = gsqlAsGbase(ctx, port, password, "select version()");

        databaseInfoArea.replaceText("");
        databaseInfoArea.append(I18n.t("remote.install.result.db_version", "Database version") + "\n", RESULT_TITLE_STYLE);
        databaseInfoArea.append(packageName + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(ctx.executeCommand(gsql + " 2>/dev/null") + "\n\n", RESULT_BODY_STYLE);

        databaseInfoArea.append(I18n.t("remote.install.result.db_instance_info", "Database instance info") + "\n", RESULT_TITLE_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.install_path", "Install path") + ": " + binDir + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.data_path", "Data path") + ": " + datadir + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.listen_ip", "Listen IP") + ": " + ctx.fieldValue(Gbase8cRemoteFields.GC_LISTEN_ADDRESSES) + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.port", "Port") + ": " + port + "\n", RESULT_BODY_STYLE);
        databaseInfoArea.append(I18n.t("remote.install.result.user_password", "User/password") + ": "
                + Gbase8cRemoteFields.DB_USER_NAME + "/" + password + "\n\n", RESULT_BODY_STYLE);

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
        connect.setUsername(Gbase8cRemoteFields.DB_USER_NAME);
        connect.setPassword(ctx.fieldValue(Gbase8cRemoteFields.GC_PASSWORD));
        connect.setDriver(detectLocalDriverJar());
        connect.setProps(dialect.connection().defaultConnectionProps());
        return connect;
    }

    // ==================== Install step implementations ====================

    private static void cleanupExistingInstall(RemoteInstallExecutionContext ctx) throws Exception {
        String installPath = ctx.fieldValue(Gbase8cRemoteFields.GC_INSTALL_PATH);
        ctx.executeCommandWithExitStatus("systemctl stop " + UNIT_NAME + ".service 2>/dev/null || true");
        stopCluster(ctx);
        // V6 的数据库进程名是 gbased（旧版本为 gaussdb）
        ctx.executeCommandWithExitStatus("pkill -9 -x gbased || true; pkill -9 -x gaussdb || true");
        ctx.executeCommandWithExitStatus("systemctl disable " + UNIT_NAME + ".service 2>/dev/null || true");
        ctx.executeCommandWithExitStatus("rm -f " + UNIT_PATH + "; systemctl daemon-reload 2>/dev/null || true");
        if (ctx.executeCommandWithExitStatus("rm -rf " + ctx.shellQuote(installPath) + " " + PACKAGE_DIR) != 0) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.cleanup_failed", "Failed to clean existing GBase 8c installation."));
        }
        if (ctx.executeCommandWithExitStatus("id " + Gbase8cRemoteFields.OS_USER_NAME) == 0) {
            ctx.executeCommandWithExitStatus("userdel -r -f " + Gbase8cRemoteFields.OS_USER_NAME + " 2>/dev/null || true");
        }
        ctx.executeCommandWithExitStatus("groupdel " + Gbase8cRemoteFields.OS_GROUP_NAME + " 2>/dev/null || true");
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
        // 官方文档要求 hostname 与 /etc/hostname 一致（gs_preinstall 检查）
        String hostname = ctx.executeCommand("hostname").trim();
        if (hostname.isEmpty()) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.hostname_missing",
                    "Failed to resolve the remote hostname for cluster_config.xml."));
        }
        String password = ctx.fieldValue(Gbase8cRemoteFields.GC_PASSWORD);
        if (password == null || password.length() < 8 || password.length() > 16) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.password_invalid",
                    "Password must be 8-16 characters (GBase 8c complexity rule)."));
        }
        if (ctx.executeCommandWithExitStatus("mkdir -p /tmp && test -w /tmp") != 0) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.tmp_not_writable", "/tmp is not writable."));
        }
    }

    /**
     * Create the gbase user/group, extract the package as gbase under
     * /home/gbase/gbase_package (官方 pkg_path 默认路径；禁止直接在 /home/gbase
     * 解压), run {@code install.sh single} (集中式), then generate
     * cluster_config.xml with the official template parameters for a single node.
     */
    private static void extractAndGenerateClusterConfig(RemoteInstallExecutionContext ctx) throws Exception {
        String packagePath = ctx.remotePackagePath().trim().split("\\s+")[0];
        String installPath = ctx.fieldValue(Gbase8cRemoteFields.GC_INSTALL_PATH);
        String port = ctx.fieldValue(Gbase8cRemoteFields.GC_PORT).replaceAll("[^0-9]", "");
        String userName = Gbase8cRemoteFields.OS_USER_NAME;
        String groupName = Gbase8cRemoteFields.OS_GROUP_NAME;
        String hostname = ctx.executeCommand("hostname").trim();
        String hostIp = ctx.host();

        // 参数按官方模板 cluster_config_template.xml（script/gspylib/etc/conf/）；
        // 单节点：nodeNames 一台、dataNode1 只有主节点路径、syncNum=0，无 CN/GTM/CM。
        String clusterXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ROOT>
                    <CLUSTER>
                        <PARAM name="clusterName" value="gbase8c_cluster"/>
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
                + "rm -rf " + PACKAGE_DIR + ";"
                + "mkdir -p " + PACKAGE_DIR + " " + ctx.shellQuote(installPath) + ";"
                // 解包以 gbase 身份执行，而安装包可能在 gbase 不可读的目录（如 /root）：
                // 先复制到安装目录并授权，gbase 解本地副本（官方文档也要求安装包放在 pkg_path 下）
                + "cp " + ctx.shellQuote(packagePath) + " " + PACKAGE_DIR + "/;"
                + "chown -R " + userName + ":" + groupName + " " + PACKAGE_DIR + " " + ctx.shellQuote(installPath);
        if (ctx.executeCommandWithExitStatus(prepare) != 0) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.prepare_failed", "Failed to prepare the gbase user and install directory."));
        }

        String packageName = new File(packagePath).getName();
        // 解包与 install.sh 必须以 gbase 用户执行（官方文档明确“以下操作均以gbase用户身份执行”）
        String extractAsGbase = "cd " + PACKAGE_DIR
                + " && tar -xzf " + ctx.shellQuote(packageName)
                + " && inner=$(find . -maxdepth 1 -name '*.tar.bz2' | head -1)"
                + " && if [ -n \"$inner\" ]; then tar -xjf \"$inner\"; fi"
                + " && test -f install.sh || installer=$(find . -maxdepth 2 -name install.sh | head -1);"
                + "installdir=$(dirname \"${installer:-./install.sh}\");"
                + "cd \"$installdir\" && sh install.sh single";
        String extract = "{ su - " + userName + " -c " + ctx.shellQuote(extractAsGbase) + "; } >>" + INSTALL_LOG + " 2>&1";
        if (ctx.executeCommandWithExitStatus(extract) != 0) {
            throwWithLog(ctx, I18n.t("remote.install.gbase8c.error.extract_failed",
                    "Failed to extract the GBase 8c package or run install.sh single."));
        }

        String writeXml = "set -e;"
                + "cat > " + CLUSTER_XML + " <<'EOF'\n" + clusterXml + "EOF\n"
                + "chown -R " + userName + ":" + groupName + " " + PACKAGE_DIR + " " + ctx.shellQuote(installPath) + ";"
                + "chmod -R 755 " + PACKAGE_DIR;
        if (ctx.executeCommandWithExitStatus(writeXml) != 0) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.cluster_xml_failed",
                    "Failed to generate cluster_config.xml."));
        }
        ctx.setFieldValue(Gbase8cRemoteFields.GC_DATADIR, installPath + "/data/dn");
    }

    /** 官方文档要求：kernel.sem 的 SEMMNI 不小于 321，否则安装检查失败。 */
    private static void tuneKernelParameters(RemoteInstallExecutionContext ctx) throws Exception {
        RemoteKernelTuner.apply(ctx, Gbase8cRemoteFields.OS_USER_NAME,
                java.util.List.of("kernel.sem=250 85000 250 330"),
                java.util.List.of(
                        "soft nofile 65536",
                        "hard nofile 65536"));
    }

    /**
     * gs_preinstall prepares the OS environment and the om tooling; per the
     * official guide it runs as root from the script/ directory:
     * {@code cd script/ && ./gs_preinstall -U gbase -G gbase -X cluster_config.xml}.
     * It may prompt interactively; answer yes to continue.
     */
    private static void preinstall(RemoteInstallExecutionContext ctx) throws Exception {
        // gs_preinstall 的 "Setting Cgroup" 依赖 cgconfig 服务（libcgroup），
        // 最小化安装的 CentOS 上该服务默认未启动，会导致 GBASE-50205/50206 失败
        String script = "systemctl start cgconfig 2>/dev/null || true;"
                + "preinstall=$(find " + PACKAGE_DIR + " -maxdepth 3 -name gs_preinstall -type f 2>/dev/null | head -1);"
                + "test -n \"$preinstall\" || exit 97;"
                + "cd \"$(dirname \"$preinstall\")\";"
                + "yes | ./gs_preinstall -U " + Gbase8cRemoteFields.OS_USER_NAME
                + " -G " + Gbase8cRemoteFields.OS_GROUP_NAME + " -X " + CLUSTER_XML;
        if (ctx.executeCommandWithExitStatus("{ " + script + "; } >>" + INSTALL_LOG + " 2>&1") != 0) {
            throwWithLog(ctx, I18n.t("remote.install.gbase8c.error.preinstall_failed",
                    "Failed to run gs_preinstall."));
        }
    }

    /**
     * gs_install runs as the gbase user ({@code su - gbase}); per the official
     * guide it prompts for the initial database password (8-16 chars, 3 of 4
     * character classes), so feed it twice on stdin. Afterwards allow remote
     * password login and set listen_addresses.
     */
    private static void installAndConfigure(RemoteInstallExecutionContext ctx) throws Exception {
        String password = ctx.fieldValue(Gbase8cRemoteFields.GC_PASSWORD);
        String datadir = datadir(ctx);
        String listenAddresses = ctx.fieldValue(Gbase8cRemoteFields.GC_LISTEN_ADDRESSES).replace("'", "");

        String install = "{ echo " + shellSingleQuote(password) + "; echo " + shellSingleQuote(password) + "; }"
                + " | su - " + Gbase8cRemoteFields.OS_USER_NAME + " -c "
                + ctx.shellQuote("gs_install -X " + CLUSTER_XML);
        if (ctx.executeCommandWithExitStatus("{ " + install + "; } >>" + INSTALL_LOG + " 2>&1") != 0) {
            throwWithLog(ctx, I18n.t("remote.install.gbase8c.error.install_failed",
                    "Failed to run gs_install."));
        }
        String binDir = detectBinDir(ctx);
        ctx.setFieldValue(Gbase8cRemoteFields.GC_BINDIR, binDir);
        createRemoteUser(ctx, binDir);

        // openGauss/GBase 8c 默认口令算法是 sha256
        String confExtra = "\n# dbboys remote install settings\n"
                + "listen_addresses = '" + listenAddresses + "'\n"
                + "logging_collector = on\n";
        String hbaExtra = "\n# dbboys remote install: allow remote password login\n"
                + "host all all 0.0.0.0/0 sha256\n"
                + "host all all ::/0 sha256\n";
        String configure = "set -e;"
                + "cat >> " + ctx.shellQuote(datadir + "/postgresql.conf") + " <<'EOF'\n" + confExtra + "EOF\n"
                + "cat >> " + ctx.shellQuote(datadir + "/pg_hba.conf") + " <<'EOF'\n" + hbaExtra + "EOF\n"
                + "chown " + Gbase8cRemoteFields.OS_USER_NAME + ":" + Gbase8cRemoteFields.OS_GROUP_NAME
                + " " + ctx.shellQuote(datadir + "/postgresql.conf") + " " + ctx.shellQuote(datadir + "/pg_hba.conf");
        if (ctx.executeCommandWithExitStatus(configure) != 0) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.configure_failed", "Failed to configure postgresql.conf/pg_hba.conf."));
        }
    }

    private static void startAndVerify(RemoteInstallExecutionContext ctx) throws Exception {
        String datadir = datadir(ctx);
        String port = ctx.fieldValue(Gbase8cRemoteFields.GC_PORT).replaceAll("[^0-9]", "");
        String password = ctx.fieldValue(Gbase8cRemoteFields.GC_PASSWORD);
        String binDir = binDir(ctx);
        String installPath = ctx.fieldValue(Gbase8cRemoteFields.GC_INSTALL_PATH);
        String gaussHome = installPath + "/app";
        String tmpDir = installPath + "/tmp";
        String gsqlSelect1 = gsqlAsGbase(ctx, port, password, "select 1");
        String gsqlVersion = gsqlAsGbase(ctx, port, password, "select version()");
        String unit = """
                [Unit]
                Description=GBase 8c database server
                After=network.target

                [Service]
                Type=forking
                User=gbase
                Group=gbase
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
                """.formatted(datadir, gaussHome, gaussHome, tmpDir, installPath + "/log/gbase",
                binDir, datadir, binDir, datadir, binDir, datadir);
        // gs_install already started the cluster with the pre-config settings;
        // restart under the systemd unit so the new listen_addresses takes effect.
        String script = "su - " + Gbase8cRemoteFields.OS_USER_NAME + " -c "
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

    /**
     * GBase 8c 禁止初始用户（安装 OS 用户）远程连接
     * （FATAL: Forbid remote connection with initial user），
     * 安装后通过本地 gsql 创建专用的远程 SYSADMIN 用户。
     */
    private static void createRemoteUser(RemoteInstallExecutionContext ctx, String binDir) throws Exception {
        String port = ctx.fieldValue(Gbase8cRemoteFields.GC_PORT).replaceAll("[^0-9]", "");
        String password = ctx.fieldValue(Gbase8cRemoteFields.GC_PASSWORD);
        String sql = "CREATE USER " + Gbase8cRemoteFields.DB_USER_NAME + " WITH SYSADMIN PASSWORD '"
                + (password == null ? "" : password.replace("'", "''")) + "'";
        String cmd = "su - " + Gbase8cRemoteFields.OS_USER_NAME + " -c "
                + ctx.shellQuote(binDir + "/gsql -d postgres -p " + port + " -c " + ctx.shellQuote(sql));
        try {
            ctx.executeCommand(cmd);
        } catch (Exception e) {
            throw new Exception(I18n.t("remote.install.gbase8c.error.create_user_failed",
                    "Failed to create the remote database user.") + "\n" + e.getMessage());
        }
    }

    /** Wrap a value in single quotes for embedding inside a shell command line. */
    private static String shellSingleQuote(String value) {
        return "'" + (value == null ? "" : value.replace("'", "'\\''")) + "'";
    }

    /**
     * Run gsql over TCP as the gbase user. openGauss 系 gsql 不支持 libpq
     * conninfo 串（会把整串当库名并挂起等待输密码），必须用显式
     * -h/-p/-U/-d/-W 参数形式；查询（-tc）也必须放在 su -c 的引号内，
     * 否则会被 su 当作自身选项解析。
     */
    private static String gsqlAsGbase(RemoteInstallExecutionContext ctx, String port, String password,
                                      String query) throws Exception {
        return "su - " + Gbase8cRemoteFields.OS_USER_NAME + " -c "
                + ctx.shellQuote(binDir(ctx) + "/gsql -h 127.0.0.1 -p " + port
                        + " -U " + Gbase8cRemoteFields.DB_USER_NAME
                        + " -d " + Gbase8cRemoteFields.DEFAULT_DATABASE
                        + " -W " + ctx.shellQuote(password)
                        + " -tc " + ctx.shellQuote(query));
    }

    /** Best-effort cluster stop (install: via detected bin dir; uninstall: via the unit). */
    private static void stopCluster(RemoteInstallExecutionContext ctx) throws IOException {
        String installPath = ctx.fieldValue(Gbase8cRemoteFields.GC_INSTALL_PATH);
        ctx.executeCommandWithExitStatus("test -x " + ctx.shellQuote(installPath + "/app/bin/gs_ctl")
                + " && su - " + Gbase8cRemoteFields.OS_USER_NAME + " -c "
                + ctx.shellQuote(installPath + "/app/bin/gs_ctl stop -D " + installPath + "/data/dn -m fast")
                + " >>" + INSTALL_LOG + " 2>&1 || true");
    }

    private static void stopCluster(RemoteUninstallExecutionContext ctx) throws IOException {
        String script = "gcbin=$(sed -n 's/^ExecStart=\\(\\S*\\)\\/gs_ctl .*/\\1/p' " + UNIT_PATH + " 2>/dev/null | head -1);"
                + "gcdata=$(sed -n 's/^Environment=GAUSSDATA=//p' " + UNIT_PATH + " 2>/dev/null | head -1);"
                + "[ -n \"$gcbin\" ] && [ -n \"$gcdata\" ] && su - " + Gbase8cRemoteFields.OS_USER_NAME
                + " -c \"$gcbin/gs_ctl stop -D $gcdata -m fast\" >>" + INSTALL_LOG + " 2>&1 || true";
        ctx.executeCommandWithExitStatus(script);
    }

    private static String datadir(RemoteInstallExecutionContext ctx) throws Exception {
        String dir;
        try {
            dir = ctx.fieldValue(Gbase8cRemoteFields.GC_DATADIR);
        } catch (IllegalStateException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            dir = "";
        }
        if (dir == null || dir.isBlank()) {
            dir = ctx.fieldValue(Gbase8cRemoteFields.GC_INSTALL_PATH) + "/data/dn";
            ctx.setFieldValue(Gbase8cRemoteFields.GC_DATADIR, dir);
        }
        return dir;
    }

    /** Detected GBase 8c bin directory; falls back to detection when not cached by step 5. */
    private static String binDir(RemoteInstallExecutionContext ctx) throws Exception {
        String dir;
        try {
            dir = ctx.fieldValue(Gbase8cRemoteFields.GC_BINDIR);
        } catch (IllegalStateException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            dir = "";
        }
        if (dir == null || dir.isBlank()) {
            dir = detectBinDir(ctx);
            ctx.setFieldValue(Gbase8cRemoteFields.GC_BINDIR, dir);
        }
        return dir;
    }

    /**
     * Official layout: GAUSSHOME = <install>/app, so binaries live in
     * <install>/app/bin. GBase 8c makes app a symlink to the versioned
     * app_<hash> directory — find needs -H to descend into it.
     */
    private static String detectBinDir(RemoteInstallExecutionContext ctx) throws Exception {
        String installPath = ctx.fieldValue(Gbase8cRemoteFields.GC_INSTALL_PATH);
        String found = ctx.executeCommand("find -H " + ctx.shellQuote(installPath + "/app")
                + " -maxdepth 3 -type f -name gs_ctl 2>/dev/null | head -1").trim();
        if (!found.isEmpty() && found.contains("/")) {
            return found.substring(0, found.lastIndexOf('/'));
        }
        throwWithLog(ctx, I18n.t("remote.install.gbase8c.error.bindir_not_found",
                "GBase 8c binaries (app/bin/gs_ctl) not found after installation."));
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
