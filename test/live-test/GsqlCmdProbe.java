import com.dbboys.remote.RemoteSessionClient;

/** 复现工作流 createRemoteUser / gsqlAsGbase 的命令构造并验证。 */
public class GsqlCmdProbe {

    private static final String BIN = "/opt/gbase8c/app/bin";

    public static void main(String[] args) throws Exception {
        RemoteSessionClient client = new RemoteSessionClient();
        client.connect("root", "192.168.17.121", 22, "rootroot", 15000);

        String password = "Ab#Cd1234";
        // 先清理
        client.executeCommandWithExitStatus("su - gbase -c "
                + shellQuote(BIN + "/gsql -d postgres -p 15400 -c " + shellQuote("DROP USER IF EXISTS probeu1")));
        // 与 createRemoteUser 完全一致的构造
        String sql = "CREATE USER probeu1 WITH SYSADMIN PASSWORD '" + password.replace("'", "''") + "'";
        String createCmd = "su - gbase -c "
                + shellQuote(BIN + "/gsql -d postgres -p 15400 -c " + shellQuote(sql));
        System.out.println("CREATE CMD: " + createCmd);
        System.out.println(client.executeCommand(createCmd));

        // 与新版 gsqlAsGbase 完全一致的构造（-tc 也在 su -c 内）
        String verifyCmd = "su - gbase -c "
                + shellQuote(BIN + "/gsql -h 127.0.0.1 -p 15400 -U probeu1 -d postgres -W " + shellQuote(password)
                        + " -tc " + shellQuote("select current_user"));
        System.out.println("VERIFY CMD: " + verifyCmd);
        System.out.println("VERIFY OUT: " + client.executeCommand(
                "{ " + verifyCmd + "; } >/tmp/vout 2>&1; echo rc=$?; cat /tmp/vout"));

        System.out.println(client.executeCommand(
                "su - gbase -c " + shellQuote(BIN + "/gsql -d postgres -p 15400 -c " + shellQuote("DROP USER probeu1"))));
        client.disconnect();
    }

    private static String shellQuote(String value) {
        if (value == null) {
            return "''";
        }
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
