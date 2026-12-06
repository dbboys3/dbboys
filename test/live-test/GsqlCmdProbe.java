import com.dbboys.remote.RemoteSessionClient;

/** 复现工作流 createRemoteUser / gsqlAsGbase 的命令构造并验证。 */
public class GsqlCmdProbe {

    public static void main(String[] args) throws Exception {
        var ssh = LiveTestConfig.savedSsh("gbase8c");
        var database = LiveTestConfig.savedConnection("gbase8c");
        String bin = LiveTestConfig.required("gbase8c.gsql.bin");
        String databaseName = database.getCatalog();
        int port = Integer.parseInt(database.getPort());
        RemoteSessionClient client = new RemoteSessionClient();
        client.connect(ssh.getUsername(), ssh.getHost(), LiveTestConfig.sshPort(ssh),
                ssh.getPassword(), LiveTestConfig.SSH_TIMEOUT_MS);

        String password = "Probe#" + java.util.UUID.randomUUID().toString().substring(0, 12);
        // 先清理
        client.executeCommandWithExitStatus("su - gbase -c "
                + shellQuote(bin + "/gsql -d " + databaseName + " -p " + port
                + " -c " + shellQuote("DROP USER IF EXISTS probeu1")));
        // 与 createRemoteUser 完全一致的构造
        String sql = "CREATE USER probeu1 WITH SYSADMIN PASSWORD '" + password.replace("'", "''") + "'";
        String createCmd = "su - gbase -c "
                + shellQuote(bin + "/gsql -d " + databaseName + " -p " + port
                + " -c " + shellQuote(sql));
        System.out.println(client.executeCommand(createCmd));

        // 与新版 gsqlAsGbase 完全一致的构造（-tc 也在 su -c 内）
        String verifyCmd = "su - gbase -c "
                + shellQuote(bin + "/gsql -h 127.0.0.1 -p " + port + " -U probeu1 -d "
                        + databaseName + " -W " + shellQuote(password)
                        + " -tc " + shellQuote("select current_user"));
        System.out.println("VERIFY CMD: " + verifyCmd);
        System.out.println("VERIFY OUT: " + client.executeCommand(
                "{ " + verifyCmd + "; } >/tmp/vout 2>&1; echo rc=$?; cat /tmp/vout"));

        System.out.println(client.executeCommand(
                "su - gbase -c " + shellQuote(bin + "/gsql -d " + databaseName + " -p " + port
                        + " -c " + shellQuote("DROP USER probeu1"))));
        client.disconnect();
    }

    private static String shellQuote(String value) {
        if (value == null) {
            return "''";
        }
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
