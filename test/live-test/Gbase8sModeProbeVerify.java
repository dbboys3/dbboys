import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.model.Connect;

import java.sql.Connection;
import java.sql.ResultSet;

/**
 * 验证 sqlmode 探测查询在三种模式下的真实表现：
 * 对 gbase8s.database 指定的数据库依次显式切 gbase/oracle/mysql，
 * 分别执行 GROUP BY 序号探测和 DISTINCTROW 探测，
 * 检查 detectSessionMode 用的特征规则是否与实际一致。
 */
public class Gbase8sModeProbeVerify {

    public static void main(String[] args) throws Exception {
        Connect target = LiveTestConfig.savedConnection("gbase8s");
        AppContext.init();

        Connect session = new Connect(target);
        String database = LiveTestConfig.required("gbase8s.database");
        session.setCatalog(database);
        session.setSessionCatalog(database);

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
