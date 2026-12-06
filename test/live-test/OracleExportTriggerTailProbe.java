import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.DdlSink;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.model.Connect;

import java.sql.Connection;
import java.sql.Statement;

/** 复现整库导出中触发器终止符位置：打印 post 段尾部及 FINISH: Triggers 附近内容。 */
public class OracleExportTriggerTailProbe {

    public static void main(String[] args) throws Exception {
        Connect oracle = null;
        for (Connect c : LocalDbRepository.getConnectLeafs()) {
            if ("[192.168.17.150_1521]_19c".equals(c.getName())) {
                oracle = c;
                break;
            }
        }
        if (oracle == null) {
            System.out.println("connect not found");
            return;
        }
        AppContext.init();
        ConnectionServiceImpl cs = new ConnectionServiceImpl();

        try (Connection conn = cs.createConnection(new Connect(oracle));
             Statement stmt = conn.createStatement()) {
            execQuietly(conn, "DROP TRIGGER TRG_EMP_T_SALARY_CHK");
            execQuietly(conn, "DROP TABLE EMP_T");
            stmt.execute("CREATE TABLE EMP_T (ID NUMBER PRIMARY KEY, SALARY NUMBER)");
            stmt.execute("CREATE OR REPLACE TRIGGER TRG_EMP_T_SALARY_CHK "
                    + "BEFORE UPDATE OF salary ON emp_t FOR EACH ROW "
                    + "WHEN (NEW.salary > OLD.salary * 1.5) BEGIN "
                    + "RAISE_APPLICATION_ERROR(-20001, '涨幅超限'); END;");
        }

        StringBuilder pre = new StringBuilder();
        StringBuilder post = new StringBuilder();
        try (Connection conn = cs.createConnection(new Connect(oracle))) {
            String schema = oracle.getUsername() == null ? "SYSTEM" : oracle.getUsername();
            PlatformResolvers.get().ddl(oracle).streamDatabaseDdlParts(
                    conn, schema, DdlSink.of(pre), DdlSink.of(post), null);
        }
        String postSql = post.toString();
        int finish = postSql.indexOf("-- ### FINISH: Triggers");
        if (finish < 0) {
            System.out.println("no Triggers section, post length=" + postSql.length());
        } else {
            int start = Math.max(0, finish - 700);
            System.out.println("[post around FINISH: Triggers]\n"
                    + postSql.substring(start, Math.min(postSql.length(), finish + 300)));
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
