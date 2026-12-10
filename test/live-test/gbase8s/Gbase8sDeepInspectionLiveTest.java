import com.dbboys.dialect.gbase8s.inspection.InspectionDeepRunner;
import com.dbboys.model.SshConnect;

import java.io.File;
import java.nio.file.Path;

/**
 * GBASE 8S 深度巡检实机测试：SSH 登录服务器，上传并执行 scripts/GBase8schk.sh，
 * 下载生成的 GBase8schk_<实例>_<时间戳>.tar.gz 到本地桌面解压，生成 Word 巡检报告。
 *
 * <p>用法（凭据从命令行传入，不写入仓库）：</p>
 * <pre>java -ea -cp ... Gbase8sDeepInspectionLiveTest &lt;host&gt; &lt;port&gt; &lt;user&gt; &lt;password&gt;</pre>
 */
public final class Gbase8sDeepInspectionLiveTest {

    private Gbase8sDeepInspectionLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            throw new IllegalArgumentException(
                    "usage: Gbase8sDeepInspectionLiveTest <host> <port> <user> <password>");
        }
        SshConnect ssh = new SshConnect();
        ssh.setHost(args[0]);
        ssh.setPort(args[1]);
        ssh.setUsername(args[2]);
        ssh.setAuthType(SshConnect.AUTH_PASSWORD);
        ssh.setPassword(args[3]);

        Path report = InspectionDeepRunner.run(ssh,
                Path.of("scripts", InspectionDeepRunner.SCRIPT_NAME),
                desktopDir().toPath(), "", "",
                message -> System.out.println("[deep] " + message));
        System.out.println("REPORT: " + report.toAbsolutePath());
    }

    private static File desktopDir() {
        String home = System.getProperty("user.home");
        File desktop = new File(home, "Desktop");
        return desktop.isDirectory() ? desktop : new File(home);
    }
}
