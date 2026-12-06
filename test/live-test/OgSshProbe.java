import com.dbboys.remote.RemoteSessionClient;

/** 通过配置的 openGauss SSH 连接执行任意命令并打印输出。 */
public class OgSshProbe {
    public static void main(String[] args) throws Exception {
        var ssh = LiveTestConfig.savedSsh("opengauss");
        RemoteSessionClient client = new RemoteSessionClient();
        client.connect(ssh.getUsername(), ssh.getHost(), LiveTestConfig.sshPort(ssh),
                ssh.getPassword(), LiveTestConfig.SSH_TIMEOUT_MS);
        try {
            String cmd = String.join(" ", args);
            System.out.println(client.executeCommand(cmd));
        } finally {
            client.disconnect();
        }
    }
}
