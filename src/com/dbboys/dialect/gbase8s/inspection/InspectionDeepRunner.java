package com.dbboys.dialect.gbase8s.inspection;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.ssh.SshUtil;
import com.dbboys.model.SshConnect;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.sftp.client.SftpClient;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.zip.GZIPInputStream;

/**
 * GBASE 8S 深度巡检执行器：通过 SSH 上传 GBase8schk.sh 巡检脚本（本地 scripts/ 或 jar 内资源），
 * source ~/.bash_profile 后执行，将生成的 GBase8schk_<实例>_<时间戳>.tar.gz
 * 下载到本地目录解压，解析巡检数据并生成 Word 巡检报告
 * （自动在同级目录匹配同实例的上次巡检目录做对比）。
 * 深度巡检对话框与实机测试共用此流程。
 */
public final class InspectionDeepRunner {

    public static final String SCRIPT_NAME = "GBase8schk.sh";

    /** 进度回调：步骤状态与脚本输出都通过它抛出（UI 日志区 / 实机测试控制台）。 */
    public interface Progress {
        void log(String message);
    }

    private InspectionDeepRunner() {
    }

    /**
     * 执行完整深度巡检流程。
     *
     * @param ssh         SSH 登录信息（需为 gbasedbt 等带数据库环境变量的用户）
     * @param localScript 本地巡检脚本路径
     * @param workDir     tar.gz 下载与解压目录（通常为桌面）
     * @param systemName  业务系统名称（报告文件名前缀，可空）
     * @param engineer    巡检工程师（可空）
     * @param progress    进度回调
     * @return 生成的 Word 报告路径
     */
    public static Path run(SshConnect ssh, Path localScript, Path workDir,
                           String systemName, String engineer, Progress progress) throws Exception {
        progress.log(I18n.t("inspection.deep.step.connect", "正在连接 SSH ..."));
        try (ClientSession session = SshUtil.getSshSession(ssh, 20000)) {
            progress.log("SSH OK: " + ssh.getUsername() + "@" + ssh.getHost());

            String home = SshUtil.executeCommand(session, "echo $HOME").trim();
            if (home.isEmpty()) {
                home = "~";
            }
            String remoteScript = home + "/" + SCRIPT_NAME;

            progress.log(I18n.t("inspection.deep.step.upload", "正在上传巡检脚本 ...")
                    + " -> " + remoteScript);
            // 统一转为 LF 行尾，避免 Windows 编辑后的 CRLF 在 Linux 上执行报错
            String scriptText = readScriptText(localScript).replace("\r\n", "\n");
            try (SftpClient sftp = SshUtil.createSftpClient(session);
                 OutputStream os = sftp.write(remoteScript, EnumSet.of(
                         SftpClient.OpenMode.Create, SftpClient.OpenMode.Write,
                         SftpClient.OpenMode.Truncate))) {
                os.write(scriptText.getBytes(StandardCharsets.UTF_8));
            }
            SshUtil.executeCommand(session, "chmod 755 " + remoteScript);

            progress.log(I18n.t("inspection.deep.step.run",
                    "正在执行巡检脚本，可能需要几分钟 ..."));
            String output = SshUtil.executeCommand(session,
                    "cd ~ && source ~/.bash_profile && sh " + SCRIPT_NAME
                            + "; echo CHK_EXIT=$?", true);
            progress.log(output);
            if (!output.contains("CHK_EXIT=0")) {
                throw new IOException(I18n.t("inspection.deep.run_failed",
                        "巡检脚本执行失败，详见执行日志"));
            }

            String tarball = SshUtil.executeCommand(session,
                    "ls -1t ~/GBase8schk_*.tar.gz 2>/dev/null | head -1").trim();
            if (tarball.isEmpty()) {
                throw new IOException(I18n.t("inspection.deep.no_result",
                        "未在服务器上找到巡检结果文件 GBase8schk_*.tar.gz"));
            }

            String tarName = tarball.substring(tarball.lastIndexOf('/') + 1);
            Path localTar = workDir.resolve(tarName);
            progress.log(I18n.t("inspection.deep.step.download", "正在下载巡检结果 ...")
                    + " " + tarball);
            try (SftpClient sftp = SshUtil.createSftpClient(session);
                 InputStream in = sftp.read(tarball);
                 OutputStream out = Files.newOutputStream(localTar)) {
                in.transferTo(out);
            }

            progress.log(I18n.t("inspection.deep.step.extract", "正在解压巡检数据 ..."));
            Path dataDir = extractTarGz(localTar, workDir);

            progress.log(I18n.t("inspection.deep.step.report", "正在生成 Word 巡检报告 ..."));
            InspectionData current = InspectionDataParser.parse(dataDir);
            String previousDir = InspectionDataParser.findPreviousDir(dataDir);
            InspectionData previous = previousDir.isEmpty()
                    ? null : InspectionDataParser.parse(Path.of(previousDir));
            InspectionReport report = InspectionAnalyzer.analyze(current, previous,
                    systemName, engineer);
            String date = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
            String prefix = systemName == null || systemName.isBlank()
                    ? "T_" : "T_" + systemName.trim() + "_";
            Path reportPath = workDir.resolve(prefix + "GBase 8s数据库巡检报告_" + date + ".docx");
            InspectionDocxReport.generate(report, reportPath);
            // 生成后用本机 Word 后台刷新目录页码，避免打开时弹出更新域提示
            if (!InspectionDocxReport.refreshFieldsWithWord(reportPath)) {
                progress.log(I18n.t("inspection.dialog.toc_failed",
                        "目录页码刷新失败，请在 Word 中 Ctrl+A 后按 F9 手动更新"));
            }
            return reportPath;
        }
    }

    /** 读取巡检脚本内容：本地文件存在则读文件（开发环境），否则读 jar 内资源 /scripts/GBase8schk.sh（发布版） */
    private static String readScriptText(Path localScript) throws IOException {
        if (Files.isRegularFile(localScript)) {
            return Files.readString(localScript, StandardCharsets.UTF_8);
        }
        try (InputStream in = InspectionDeepRunner.class.getResourceAsStream("/scripts/" + SCRIPT_NAME)) {
            if (in != null) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        throw new IOException(I18n.t("inspection.deep.script_missing",
                "本地巡检脚本不存在：%s").formatted(localScript.toAbsolutePath()));
    }

    /** 解压 tar.gz 到目标目录，返回顶层巡检数据目录（GBase8schk_<实例>_<时间戳>） */
    public static Path extractTarGz(Path tarGz, Path destDir) throws IOException {
        String topDir = null;
        try (TarArchiveInputStream tin = new TarArchiveInputStream(
                new GZIPInputStream(Files.newInputStream(tarGz)))) {
            TarArchiveEntry entry;
            while ((entry = tin.getNextEntry()) != null) {
                Path target = destDir.resolve(entry.getName()).normalize();
                if (!target.startsWith(destDir)) {
                    throw new IOException("Illegal tar entry: " + entry.getName());
                }
                if (topDir == null) {
                    String name = entry.getName();
                    int slash = name.indexOf('/');
                    topDir = slash > 0 ? name.substring(0, slash) : name;
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    if (target.getParent() != null) {
                        Files.createDirectories(target.getParent());
                    }
                    Files.copy(tin, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        if (topDir == null || topDir.isBlank()) {
            throw new IOException("Empty tar file: " + tarGz);
        }
        return destDir.resolve(topDir);
    }
}
