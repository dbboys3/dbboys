import com.dbboys.dialect.opengauss.OpenGaussRemoteProvider;
import com.dbboys.dialect.opengauss.OpenGaussRemoteWorkflow;
import com.dbboys.remote.RemoteInstallExecutionContext;
import com.dbboys.remote.RemoteInstallField;
import com.dbboys.remote.RemoteSessionClient;

import java.util.List;
import java.util.Set;

/**
 * 对配置的 openGauss 实机执行远程安装工作流（调用生产代码
 * OpenGaussRemoteWorkflow，非复制实现）。用法：
 *   java OpenGaussLiveInstall [toStep] [fromStep]
 */
public class OpenGaussLiveInstall {

    public static void main(String[] args) throws Exception {
        int toStep = args.length > 0 ? Integer.parseInt(args[0]) : 7;
        int fromStep = args.length > 1 ? Integer.parseInt(args[1]) : 1;
        var ssh = LiveTestConfig.savedSsh("opengauss");
        String packagePath = LiveTestConfig.required("opengauss.install.package");

        RemoteSessionClient client = new RemoteSessionClient();
        client.connect(ssh.getUsername(), ssh.getHost(), LiveTestConfig.sshPort(ssh),
                ssh.getPassword(), LiveTestConfig.SSH_TIMEOUT_MS);
        System.out.println("SSH connected to " + ssh.getHost());

        OpenGaussRemoteProvider provider = new OpenGaussRemoteProvider();
        List<RemoteInstallField> fields = provider.buildDefaultInstallFields(null);
        for (RemoteInstallField f : fields) {
            System.out.println("  field " + f.getId() + " = " + f.getValue());
        }
        RemoteInstallExecutionContext ctx = new RemoteInstallExecutionContext(
                client, fields, packagePath, ssh.getHost(), "", "", "", "", "", "", "",
                Set.<Integer>of());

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
