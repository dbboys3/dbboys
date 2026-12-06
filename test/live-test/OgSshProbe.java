import com.dbboys.remote.RemoteSessionClient;

/** 在 192.168.17.120 上以 root 执行任意命令并打印输出（openGauss 实机探测）。 */
public class OgSshProbe {
    public static void main(String[] args) throws Exception {
        RemoteSessionClient client = new RemoteSessionClient();
        client.connect("root", "192.168.17.120", 22, "rootroot", 15000);
        try {
            String cmd = String.join(" ", args);
            System.out.println(client.executeCommand(cmd));
        } finally {
            client.disconnect();
        }
    }
}
