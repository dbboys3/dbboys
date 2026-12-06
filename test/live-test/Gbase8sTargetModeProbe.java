import com.dbboys.app.AppContext;
import com.dbboys.model.Connect;
import com.dbboys.service.migration.MigrationConnectInfo;

/**
 * 验证粘贴对话框目标端 sqlmode 探测口径：probeLiveSqlMode 应返回目标库当前实际模式
 * （不做方言 sessionInit，不会被强制成 gbase）。
 */
public class Gbase8sTargetModeProbe {

    public static void main(String[] args) throws Exception {
        Connect target = LiveTestConfig.savedConnection("gbase8s");
        AppContext.init();

        String[] databases = LiveTestConfig.required("gbase8s.modeProbe.databases").split(",");
        for (String db : databases) {
            db = db.trim();
            Connect databaseTarget = new Connect(target);
            databaseTarget.setCatalog(db);
            databaseTarget.setSessionCatalog(db);
            String live = MigrationConnectInfo.probeLiveSqlMode(databaseTarget);
            String display = MigrationConnectInfo.dbTypeWithLiveSqlMode(databaseTarget, db, null);
            String mapping = MigrationConnectInfo.resolveTargetMappingType(
                    databaseTarget, db, null);
            System.out.println("[" + db + "] probeLiveSqlMode=" + live
                    + " | display=" + display
                    + " | targetMappingType=" + mapping);
        }
        System.exit(0);
    }
}
