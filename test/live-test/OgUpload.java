import com.dbboys.remote.RemoteSessionClient;
import org.apache.sshd.sftp.client.SftpClient;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.EnumSet;

/** 上传本地文件到配置的 openGauss 主机（实机安装前置准备）。 */
public class OgUpload {
    public static void main(String[] args) throws Exception {
        String remoteDir = args.length > 0 && args[0].startsWith("--dir=")
                ? args[0].substring("--dir=".length()) : "/tmp";
        var ssh = LiveTestConfig.savedSsh("opengauss");
        RemoteSessionClient client = new RemoteSessionClient();
        client.connect(ssh.getUsername(), ssh.getHost(), LiveTestConfig.sshPort(ssh),
                ssh.getPassword(), LiveTestConfig.SSH_TIMEOUT_MS);
        try (SftpClient sftp = client.openSftpClient()) {
            for (String arg : args) {
                if (arg.startsWith("--dir=")) {
                    continue;
                }
                Path local = Paths.get(arg);
                String remote = remoteDir + "/" + local.getFileName();
                long size = Files.size(local);
                try (InputStream in = Files.newInputStream(local);
                     OutputStream out = sftp.write(remote,
                             EnumSet.of(SftpClient.OpenMode.Create, SftpClient.OpenMode.Write,
                                     SftpClient.OpenMode.Truncate))) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        out.write(buf, 0, n);
                    }
                }
                System.out.println("uploaded: " + local + " -> " + remote + " (" + size + " bytes)");
            }
            // 校验远端大小
            for (String arg : args) {
                if (arg.startsWith("--dir=")) {
                    continue;
                }
                String remote = remoteDir + "/" + Paths.get(arg).getFileName();
                System.out.println(client.executeCommand("stat -c '%n %s' " + remote).trim());
            }
        } finally {
            client.disconnect();
        }
    }
}
