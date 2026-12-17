import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.dialect.gbase8s.Gbase8sDdlRepository;
import com.dbboys.dialect.gbase8s.Gbase8sDialect;
import com.dbboys.dialect.gbase8s.Gbase8sMetadataRepository;
import com.dbboys.dialect.gbase8s.Gbase8sSqlexeRepository;
import com.dbboys.model.Connect;

import java.sql.Connection;
import java.util.List;

/**
 * Live check for GBase 8s MySQL SQLMODE propagation into table statistics SQL.
 *
 * <p>The test is read-only; getSqlModes() switches modes only for probing and
 * restores the mode it found.</p>
 */
public final class Gbase8sMysqlStatisticsLiveTest {

    private Gbase8sMysqlStatisticsLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        ConnectionServiceImpl connections = new ConnectionServiceImpl();

        Connect rawConfig = new Connect(
                LiveTestConfig.savedConnection("gbase8s.mysql"));
        try (Connection raw = connections.createConnection(rawConfig)) {
            List<String> modes = new Gbase8sSqlexeRepository().getSqlModes(raw);
            require("sqlmode=mysql".equals(modes.get(0)),
                    "fresh GBase 8s connection default is not MySQL: " + modes);
            String readOnlyMode = new Gbase8sSqlexeRepository().currentSqlMode(raw);
            require("sqlmode=mysql".equals(readOnlyMode),
                    "read-only current-mode probe misidentified MySQL: " + readOnlyMode);
        }

        Connect plainBackground = new Connect(
                LiveTestConfig.savedConnection("gbase8s.mysql"));
        try (Connection background = connections.getConnectionWithSessionInit(
                plainBackground)) {
            List<String> modes = new Gbase8sSqlexeRepository().getSqlModes(background);
            require("sqlmode=mysql".equals(modes.get(0)),
                    "non-catalog background task entered GBase mode: " + modes);
        }

        Connect main = new Connect(
                LiveTestConfig.savedConnection("gbase8s.mysql"));
        connections.refreshRuntimeConnectInfo(main);
        try (Connection ignored = connections.getConnectionWithSessionInit(main)) {
            require("sqlmode=mysql".equalsIgnoreCase(main.getSqlmode()),
                    "main connection SQLMODE was not detected before sessionInit: "
                            + main.getSqlmode());
        }
        try (Connection mainConnection = connections.getConnectionWithSessionInit(main)) {
            Gbase8sMetadataRepository metadata = new Gbase8sMetadataRepository();
            List<com.dbboys.model.Database> databases = metadata.getDatabases(mainConnection);
            String currentDatabase = main.getEffectiveCatalog();
            com.dbboys.model.Database target = databases.stream()
                    .filter(database -> currentDatabase.equalsIgnoreCase(database.getName()))
                    .findFirst()
                    .orElseGet(() -> databases.get(0));
            main.setConn(mainConnection);
            connections.withMetaSession(main, target, conn -> {
                List<com.dbboys.model.Function> functions =
                        metadata.getFunctions(conn, target.getName(), false);
                if (!functions.isEmpty()) {
                    new Gbase8sDdlRepository().printFunction(
                            conn, functions.get(0).getName());
                }
                return null;
            });
            List<String> modes = new Gbase8sSqlexeRepository().getSqlModes(mainConnection);
            require("sqlmode=mysql".equals(modes.get(0)),
                    "system-catalog scope did not restore MySQL mode: " + modes);
        }

        Connect backend = new Connect(main);
        require("sqlmode=mysql".equalsIgnoreCase(backend.getSqlmode()),
                "backend Connect lost the detected SQLMODE");

        Gbase8sDialect dialect = new Gbase8sDialect();
        String sql = dialect.gatherTableHighSql(
                backend, "", "order-item", List.of("order-id", "status"));
        require("update statistics high for table `order-item`(`order-id`,`status`)"
                        .equals(sql),
                "unexpected statistics SQL: " + sql);
        System.out.println("[PASS] GBase 8s MySQL statistics: " + sql);
        System.exit(0);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
