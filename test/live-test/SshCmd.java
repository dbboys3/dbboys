import com.dbboys.remote.RemoteSessionClient;

/** 在 192.168.17.121 上以 root 执行任意命令并打印输出。 */
public class SshCmd {
    public static void main(String[] args) throws Exception {
        RemoteSessionClient client = new RemoteSessionClient();
        client.connect("root", "192.168.17.121", 22, "rootroot", 15000);
        String cmd = String.join(" ", args);
        System.out.println(client.executeCommand(cmd));
        client.disconnect();
    }
}
