import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.model.Connect;

import java.sql.Connection;
import java.sql.ResultSet;

/**
 * 验证 sqlmode 探测查询在三种模式下的真实表现：
 * 对 testdb 依次显式切 gbase/oracle/mysql，分别执行 GROUP BY 序号探测和 DISTINCTROW 探测，
 * 检查 detectSessionMode 用的特征规则是否与实际一致。
 */
public class Gbase8sModeProbeVerify {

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

        Connect session = new Connect(target);
        session.setCatalog("testdb");
        session.setSessionCatalog("testdb");

        String[] modes = {"gbase", "oracle", "mysql"};
        try (Connection conn = new ConnectionServiceImpl().createConnection(session)) {
            for (String mode : modes) {
                try {
                    conn.createStatement().execute("set environment sqlmode '" + mode + "'");
                } catch (Exception e) {
                    System.out.println("[set " + mode + "] FAIL " + e.getMessage());
                    continue;
                }
                String groupProbe = tryQueryDetail(conn, "select tabid,tabname from systables group by 1");
                String distinctRowProbe = tryQueryDetail(conn, "select DISTINCTROW dummy from dual");
                String groupByName = tryQueryDetail(conn, "select tabid,count(*) from systables group by tabid");
                System.out.println("[mode=" + mode + "]"
                        + " groupByOrdinal: " + groupProbe
                        + " | distinctRow: " + distinctRowProbe
                        + " | groupByColName: " + groupByName);
            }
        }
        System.exit(0);
    }

    private static String tryQueryDetail(Connection conn, String sql) {
        try {
            ResultSet rs = conn.createStatement().executeQuery(sql);
            int rows = 0;
            while (rs.next()) {
                rows++;
                if (rows > 3) {
                    break;
                }
            }
            rs.close();
            return "OK(rows~" + rows + ")";
        } catch (Exception e) {
            String msg = e.getMessage();
            if (msg != null && msg.length() > 60) {
                msg = msg.substring(0, 60);
            }
            return "FAIL(" + msg + ")";
        }
    }
}
