import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.dialect.gbase8s.Gbase8sMetadataRepository;
import com.dbboys.dialect.gbase8s.Gbase8sSqlexeRepository;
import com.dbboys.model.Connect;

import java.sql.Connection;

/**
 * 复现粘贴索引报错：源连接 [192.168.17.111_9088]，库 testdb（mysql 模式）。
 * 模拟 TableCopyPasteHandler.buildIndexDdl 的流程：
 * getConnectionWithSessionInit -> resolveSourceEffectiveType(内部 getSqlModes) -> getIndexes，
 * 并在每一步探测会话当前 sqlmode，定位模式在哪一环被留在 mysql。
 */
public class Gbase8sPasteIndexProbe {

    public static void main(String[] args) throws Exception {
        Connect target = LiveTestConfig.savedConnection("gbase8s");
        System.out.println("[use] " + target.getName() + " " + target.getDbtype());

        AppContext.init();

        Connect session = new Connect(target);
        String database = LiveTestConfig.required("gbase8s.database");
        session.setCatalog(database);
        session.setSessionCatalog(database);

        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(session)) {
            System.out.println("[mode after sessionInit] " + probeMode(conn));

            var modes = new Gbase8sSqlexeRepository().getSqlModes(conn);
            System.out.println("[getSqlModes] " + modes);
            System.out.println("[mode after getSqlModes] " + probeMode(conn));

            try {
                var indexes = new Gbase8sMetadataRepository().getIndexes(conn, database);
                System.out.println("[getIndexes] OK rows=" + indexes.size());
            } catch (Exception e) {
                System.out.println("[getIndexes] FAIL " + e.getClass().getSimpleName()
                        + ": " + e.getMessage());
            }
            System.out.println("[mode after getIndexes] " + probeMode(conn));
        }
        System.exit(0);
    }

    /** 只读特征探测当前模式（与 Gbase8sSqlexeRepository.detectSessionMode 同规则）。 */
    private static String probeMode(Connection conn) {
        boolean groupByOrdinalOk = tryQuery(conn, "select tabid,tabname from systables group by 1");
        boolean distinctRowOk = groupByOrdinalOk && tryQuery(conn, "select DISTINCTROW dummy from dual");
        boolean sysmasterDualOk = tryQuery(conn, "select 1 from sysmaster:sysdual");
        return distinctRowOk ? "mysql" : sysmasterDualOk ? "gbase" : "oracle";
    }

    private static boolean tryQuery(Connection conn, String sql) {
        try {
            conn.createStatement().executeQuery(sql).close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
