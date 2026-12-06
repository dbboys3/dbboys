import com.dbboys.app.AppContext;
import com.dbboys.dialect.gbase8s.Gbase8sDialect;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.model.Connect;
import com.dbboys.model.HealthCheck;

import java.util.List;

/**
 * 复现/验证"实例停止后一键巡检卡死"：从本地 sqlite 读取 [192.168.17.111_9088] 连接，
 * 端到端调用 Gbase8sDialect.loadHealthChecks 并计时、打印每行巡检结果。
 */
public class Gbase8sCheckProbe {

    public static void main(String[] args) throws Exception {
        Connect target = null;
        for (Connect c : LocalDbRepository.getConnectLeafs()) {
            if (c.getName() != null && c.getName().equals("[192.168.17.111_9088]")) {
                target = c;
                break;
            }
        }
        if (target == null) {
            System.out.println("connection [192.168.17.111_9088] not found");
            return;
        }
        System.out.println("[use] " + target.getName() + " " + target.getDbtype());

        AppContext.init();

        long t = System.currentTimeMillis();
        List<HealthCheck> checks = new Gbase8sDialect().loadHealthChecks(target);
        System.out.println("[done] loadHealthChecks in " + (System.currentTimeMillis() - t) + "ms, rows=" + checks.size());
        for (HealthCheck hc : checks) {
            System.out.println("[row] " + hc.getEntry()
                    + " | status=" + hc.getStatus()
                    + " | current=" + abbrev(hc.getCurrentValue())
                    + " | cmd=" + hc.getCmd());
        }
        System.exit(0);
    }

    private static String abbrev(String s) {
        if (s == null) {
            return "null";
        }
        String oneLine = s.replace('\n', ' ').replace('\r', ' ').trim();
        return oneLine.length() <= 80 ? oneLine : oneLine.substring(0, 80) + "...(len=" + s.length() + ")";
    }
}
