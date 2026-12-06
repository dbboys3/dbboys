import com.dbboys.app.AppContext;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.model.Connect;
import com.dbboys.service.migration.MigrationConnectInfo;

/**
 * 验证粘贴对话框目标端 sqlmode 探测口径：probeLiveSqlMode 应返回目标库当前实际模式
 * （不做方言 sessionInit，不会被强制成 gbase）。
 */
public class Gbase8sTargetModeProbe {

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
        AppContext.init();

        for (String db : new String[]{"testdb", "gbasedb"}) {
            String live = MigrationConnectInfo.probeLiveSqlMode(target, db, null);
            String display = MigrationConnectInfo.dbTypeWithLiveSqlMode(target, db, null);
            String mapping = MigrationConnectInfo.resolveTargetMappingType(target, db, null);
            System.out.println("[" + db + "] probeLiveSqlMode=" + live
                    + " | display=" + display
                    + " | targetMappingType=" + mapping);
        }
        System.exit(0);
    }
}
