import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.infra.util.ConnectionPropertyUtil;
import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.service.BackgroundSqlService;

import java.sql.Connection;
import java.sql.Statement;
import java.sql.ResultSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GBase 8s Oracle-mode live check for switching the migration source database.
 * Target databases can have different DB_LOCALE values; the switched session
 * must apply the destination database's locale instead of inheriting the
 * bootstrap connection's locale.
 */
public final class Gbase8sMigrationSourceSwitchLiveTest {

    private Gbase8sMigrationSourceSwitchLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        Connect bootstrap = new Connect(LiveTestConfig.savedConnection("gbase8s"));
        Map<String, String> locales = new LinkedHashMap<>();
        try (Connection conn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(new Connect(bootstrap))) {
            for (Database database : PlatformResolvers.get().metadata(bootstrap)
                    .getDatabases(conn)) {
                locales.put(database.getName(), database.getDbLocale());
            }
        }

        String target = "testdb";
        String from = locales.containsKey("gbasedb") ? "gbasedb"
                : locales.containsKey("gbasedbt") ? "gbasedbt" : "sysmaster";
        if (!locales.containsKey(target) || !locales.containsKey(from)) {
            throw new IllegalStateException(
                    "Required databases not found. available=" + locales.keySet());
        }

        List<String> fromTables = openAndListTables(bootstrap, from, locales.get(from));
        List<String> targetTables = openAndListTables(bootstrap, target, locales.get(target));
        if (fromTables.equals(targetTables)) {
            throw new IllegalStateException(
                    "Migration object list did not change after switching "
                            + from + " -> " + target);
        }
        verifyDirectLocaleReconnect(bootstrap, from, target, locales);
        System.out.println("[PASS] switched " + from + " (" + fromTables.size()
                + " tables) -> " + target + " (" + targetTables.size() + " tables)");
        System.exit(0);
    }

    private static List<String> openAndListTables(Connect base, String database,
                                                  String databaseLocale) throws Exception {
        Connect session = new Connect(base);
        PlatformResolvers.get().requirePlatform(session).connection()
                .setSessionCatalog(session, database);
        ConnectionPropertyUtil.applySupportedConnectionProperty(
                BackgroundSqlService.getConnectionService(),
                PlatformResolvers.get(),
                session,
                "DB_LOCALE",
                databaseLocale);
        try (Connection conn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(session);
             Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(
                     "select trim(dbinfo('dbname')) from systables where tabid=1")) {
            rs.next();
            String actual = rs.getString(1);
            if (!database.equalsIgnoreCase(actual)) {
                throw new IllegalStateException(
                        "Expected database " + database + " but connected to " + actual);
            }
            return PlatformResolvers.get().metadata(session)
                    .getUserTables(conn, database).stream()
                    .map(table -> table.getName())
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .toList();
        }
    }

    private static void verifyDirectLocaleReconnect(Connect bootstrap, String from,
                                                    String target, Map<String, String> locales)
            throws Exception {
        Connect session = new Connect(bootstrap);
        ConnectionServiceImpl connections = new ConnectionServiceImpl();
        var platform = PlatformResolvers.get().requirePlatform(session);
        platform.connection().setSessionCatalog(session, from);
        ConnectionPropertyUtil.applySupportedConnectionProperty(
                connections, PlatformResolvers.get(), session,
                "DB_LOCALE", locales.get(from));
        Connection initial = connections.getConnectionWithSessionInit(session);
        session.setConn(initial);
        try {
            Database targetDatabase = new Database(target);
            targetDatabase.setDbLocale(locales.get(target));
            com.dbboys.core.ConnectionService.ChangeDefaultDatabaseResult result =
                    connections.changeSessionDatabase(session, targetDatabase);
            if (!result.isSuccess()) {
                throw new IllegalStateException(
                        "Locale switch to " + target + " failed: " + result.getErrorMessage());
            }
            String fromLocale = platform.connection().normalizeConnectionPropertyValue(
                    "DB_LOCALE", locales.get(from));
            String targetLocale = platform.connection().normalizeConnectionPropertyValue(
                    "DB_LOCALE", locales.get(target));
            boolean localeChanges = fromLocale != null && targetLocale != null
                    && !fromLocale.equalsIgnoreCase(targetLocale);
            if (localeChanges != result.isReconnected()) {
                throw new IllegalStateException(
                        "Unexpected locale reconnect decision for "
                                + locales.get(from) + " -> " + locales.get(target));
            }
            try (Statement statement = session.getConn().createStatement();
                 ResultSet rs = statement.executeQuery(
                         "select trim(dbinfo('dbname')) from systables where tabid=1")) {
                rs.next();
                if (!target.equalsIgnoreCase(rs.getString(1))) {
                    throw new IllegalStateException(
                            "Switch connected to wrong database: " + rs.getString(1));
                }
            }
        } finally {
            try {
                session.getConn().close();
            } catch (Exception ignored) {
            }
        }
    }
}
