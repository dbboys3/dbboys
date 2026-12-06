import com.dbboys.dialect.opengauss.OpenGaussRemoteProvider;
import com.dbboys.dialect.opengauss.OpenGaussRemoteWorkflow;
import com.dbboys.remote.RemoteInstallExecutionContext;
import com.dbboys.remote.RemoteInstallField;
import com.dbboys.remote.RemoteSessionClient;

import java.util.List;
import java.util.Set;

/**
 * 对 192.168.17.120 实机执行 openGauss 远程安装工作流（调用生产代码
 * OpenGaussRemoteWorkflow，非复制实现）。用法：
 *   java OpenGaussLiveInstall [toStep] [fromStep]
 */
public class OpenGaussLiveInstall {

    private static final String HOST = "192.168.17.120";
    private static final String PACKAGE = "/root/openGauss-All-7.0.0-CentOS7-x86_64.tar.gz";

    public static void main(String[] args) throws Exception {
        int toStep = args.length > 0 ? Integer.parseInt(args[0]) : 7;
        int fromStep = args.length > 1 ? Integer.parseInt(args[1]) : 1;

        RemoteSessionClient client = new RemoteSessionClient();
        client.connect("root", HOST, 22, "rootroot", 15000);
        System.out.println("SSH connected to " + HOST);

        OpenGaussRemoteProvider provider = new OpenGaussRemoteProvider();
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
                OpenGaussRemoteWorkflow.executeInstallStep(step, ctx);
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
