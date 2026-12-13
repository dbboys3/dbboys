import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.model.Connect;

import java.sql.Connection;
import java.sql.Statement;

/**
 * Probes which floating-point type names GBase 8s oracle mode accepts in CREATE TABLE,
 * to justify the BINARY_FLOAT/BINARY_DOUBLE target mapping.
 */
public final class Gbase8sOracleFloatTypeProbeLiveTest {

    private Gbase8sOracleFloatTypeProbeLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        Connect target = new Connect(LiveTestConfig.savedConnection("gbase8s.oracle"));
        String[] types = {"BINARY_FLOAT", "BINARY_DOUBLE", "SMALLFLOAT", "REAL",
                "FLOAT", "DOUBLE PRECISION", "FLOAT(24)", "FLOAT(53)", "RAW(32)"};
        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(target)) {
            conn.setAutoCommit(true);
            for (String type : types) {
                String table = "PROBE_T_" + Math.abs(type.hashCode() % 100000);
                try (Statement st = conn.createStatement()) {
                    st.execute("DROP TABLE IF EXISTS " + table);
                } catch (Exception ignored) {
                }
                try (Statement st = conn.createStatement()) {
                    st.execute("CREATE TABLE " + table + " (C1 " + type + ")");
                    System.out.println("[SUPPORTED] " + type);
                    st.execute("DROP TABLE " + table);
                } catch (Exception e) {
                    String msg = e.getMessage();
                    System.out.println("[REJECTED]  " + type + " -> "
                            + (msg == null ? "" : msg.split("\n")[0]));
                }
            }
        }
        System.out.println("[DONE]");
    }
}
