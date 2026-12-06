import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.model.Connect;

import java.sql.Connection;
import java.sql.Statement;

/** 验证 Oracle 触发器 DDL 末尾带 SQL*Plus 斜杠终止符。 */
public class OracleTriggerSlashProbe {

    public static void main(String[] args) throws Exception {
        Connect oracle = null;
        for (Connect c : LocalDbRepository.getConnectLeafs()) {
            if ("[192.168.17.150_1521]_19c".equals(c.getName())) {
                oracle = c;
                break;
            }
        }
        if (oracle == null) {
            System.out.println("connect [192.168.17.150_1521]_19c not found");
            return;
        }
        AppContext.init();
        ConnectionServiceImpl cs = new ConnectionServiceImpl();

        try (Connection conn = cs.createConnection(new Connect(oracle))) {
            execQuietly(conn, "DROP TRIGGER DB_LT_TRG");
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("CREATE OR REPLACE TRIGGER DB_LT_TRG "
                        + "BEFORE INSERT ON DB_LT_EMP FOR EACH ROW "
                        + "BEGIN NULL; END;");
            }
            String ddl = PlatformResolvers.get().ddl(oracle).printTrigger(conn, "DB_LT_TRG");
            String tail = ddl.stripTrailing();
            tail = tail.substring(Math.max(0, tail.length() - 120));
            System.out.println("[trigger ddl tail]\n" + tail);
            System.out.println(tail.endsWith("/") ? "PASS ends with /" : "FAIL no trailing /");
        }
        System.exit(0);
    }

    private static void execQuietly(Connection conn, String sql) {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        } catch (Exception ignored) {
        }
    }
}
