import com.dbboys.dialect.gbase8c.Gbase8cRemoteProvider;
import com.dbboys.dialect.gbase8c.Gbase8cRemoteWorkflow;
import com.dbboys.remote.RemoteInstallExecutionContext;
import com.dbboys.remote.RemoteInstallField;
import com.dbboys.remote.RemoteSessionClient;

import java.util.List;
import java.util.Set;

/**
 * 对 192.168.17.121 实机执行 GBase 8c 远程安装工作流（调用生产代码
 * Gbase8cRemoteWorkflow，非复制实现）。用法：
 *   java Gbase8cLiveInstall [toStep] [fromStep]
 */
public class Gbase8cLiveInstall {

    private static final String HOST = "192.168.17.121";
    private static final String PACKAGE = "/root/GBase8cV6_S1.3.0B19_Unified_centos7.8_x86_64.tar.gz";

    public static void main(String[] args) throws Exception {
        int toStep = args.length > 0 ? Integer.parseInt(args[0]) : 7;
        int fromStep = args.length > 1 ? Integer.parseInt(args[1]) : 1;

        RemoteSessionClient client = new RemoteSessionClient();
        client.connect("root", HOST, 22, "rootroot", 15000);
        System.out.println("SSH connected to " + HOST);

        Gbase8cRemoteProvider provider = new Gbase8cRemoteProvider();
        List<RemoteInstallField> fields = provider.buildDefaultInstallFields(null);
        for (RemoteInstallField f : fields) {
            System.out.println("  field " + f.getId() + " = " + f.getValue());
        }
        RemoteInstallExecutionContext ctx = new RemoteInstallExecutionContext(
                client, fields, PACKAGE, HOST, "", "", "", "", "", "", "", Set.<Integer>of());

        for (int step = fromStep; step <= toStep; step++) {
            System.out.println("=== STEP " + step + " START ===");
            long t0 = System.currentTimeMillis();
            try {
                Gbase8cRemoteWorkflow.executeInstallStep(step, ctx);
                System.out.println("=== STEP " + step + " OK (" + (System.currentTimeMillis() - t0) / 1000 + "s) ===");
            } catch (Exception e) {
                System.out.println("=== STEP " + step + " FAILED ===");
                System.out.println(e.getMessage());
                client.disconnect();
                System.exit(1);
            }
        }
        client.disconnect();
        System.out.println("ALL DONE");
    }
}
