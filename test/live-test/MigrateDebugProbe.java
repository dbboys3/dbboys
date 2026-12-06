import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.dialect.gbase8s.Gbase8sMetadataRepository;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.model.Connect;

import java.sql.Connection;
import java.sql.Statement;

/**
 * 调试 PasteMigrationLiveTest 暴露的两个问题：
 * A. M3/M4 getColumns 返回空列（CREATE TABLE () 语法错误）——直接对 mysq 源调 getColumns 验证
 * B. M1/M2 INSERT ISAM 错误——在 _oracle 目标上手工建表+插入复现
 * 同时打印三个 gbase8s 连接的 sqlmode/sessionCatalog 配置。
 */
public class MigrateDebugProbe {

    public static void main(String[] args) throws Exception {
        Connect mysq = null, gOracle = null, gbase = null;
        for (Connect c : LocalDbRepository.getConnectLeafs()) {
            if ("[192.168.17.111_9088]_mysql".equals(c.getName())) mysq = c;
            if ("[192.168.17.111_9088]_oracle".equals(c.getName())) gOracle = c;
            if ("[192.168.17.111_9088]_gbase".equals(c.getName())) gbase = c;
        }
        AppContext.init();
        ConnectionServiceImpl cs = new ConnectionServiceImpl();

        for (Connect c : new Connect[]{gbase, gOracle, mysq}) {
            System.out.println("[props] " + c.getName()
                    + " sqlmode=" + c.getSqlmode()
                    + " catalog=" + c.getCatalog()
                    + " sessionCatalog=" + c.getSessionCatalog());
        }

        // A: getColumns on mysq source（session-init，与引擎 createSource 同口径）
        try (Connection conn = cs.getConnectionWithSessionInit(new Connect(mysq))) {
            var cols = new Gbase8sMetadataRepository().getColumns(conn, "dd_lt_emp");
            System.out.println("[A] session-init getColumns size=" + cols.size());
            for (var col : cols) {
                System.out.println("    col=" + col.getColName() + " type=" + col.getColType()
                        + " len=" + col.getColLength());
            }
        } catch (Exception e) {
            System.out.println("[A] session-init FAIL " + e.getMessage());
        }
        // A2: 不 init 的裸连接对比
        try (Connection conn = cs.createConnection(new Connect(mysq))) {
            var cols = new Gbase8sMetadataRepository().getColumns(conn, "dd_lt_emp");
            System.out.println("[A2] raw getColumns size=" + cols.size());
        } catch (Exception e) {
            System.out.println("[A2] raw FAIL " + e.getMessage());
        }

        // B: _oracle 目标手工建表+插入
        try (Connection conn = cs.createConnection(new Connect(gOracle))) {
            execQuietly(conn, "DROP TABLE DD_LT_M1");
            execute(conn, "CREATE TABLE DD_LT_M1 (ID NUMBER NOT NULL, NAME VARCHAR2(50), "
                    + "SAL NUMBER(10,2), HIRE_DATE DATE, PRIMARY KEY (ID))");
            execute(conn, "INSERT INTO DD_LT_M1 VALUES (1,'alice',1000.5,SYSDATE)");
            System.out.println("[B] manual insert ok, rows="
                    + countRows(conn, "DD_LT_M1"));
        } catch (Exception e) {
            System.out.println("[B] FAIL " + e.getMessage());
        }
        System.exit(0);
    }

    private static void execute(Connection conn, String sql) throws Exception {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        }
        if (!conn.getAutoCommit()) {
            conn.commit();
        }
    }

    private static void execQuietly(Connection conn, String sql) {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        } catch (Exception ignored) {
        }
    }

    private static int countRows(Connection conn, String table) throws Exception {
        try (Statement stmt = conn.createStatement();
             var rs = stmt.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }
}
