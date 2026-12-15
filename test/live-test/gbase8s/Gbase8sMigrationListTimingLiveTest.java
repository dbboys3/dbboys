import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionService;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.infra.db.MetadataLoadTimeout;
import com.dbboys.infra.util.ConnectionPropertyUtil;
import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Reports the real GBase 8s migration-list cost for every object kind.
 * Run with the current production classes ahead of dbboys.jar on the classpath.
 */
public final class Gbase8sMigrationListTimingLiveTest {
    private static final List<MetadataObjectKind> KINDS = List.of(
            MetadataObjectKind.TABLE,
            MetadataObjectKind.VIEW,
            MetadataObjectKind.SEQUENCE,
            MetadataObjectKind.SYNONYM,
            MetadataObjectKind.TRIGGER,
            MetadataObjectKind.FUNCTION,
            MetadataObjectKind.PROCEDURE,
            MetadataObjectKind.PACKAGE,
            MetadataObjectKind.TYPE,
            MetadataObjectKind.INDEX,
            MetadataObjectKind.FOREIGN_KEY);

    private Gbase8sMigrationListTimingLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        Connect bootstrap = LiveTestConfig.savedConnection("gbase8s");
        String target = "testdb";
        String locale = databaseLocale(bootstrap, target);

        System.out.println("Migration list timing on " + target
                + " (DB_LOCALE=" + locale + ")");
        for (MetadataObjectKind kind : KINDS) {
            measure(bootstrap, target, locale, kind);
        }

        System.out.println("Combined listing (same connection):");
        long timeoutStart = System.nanoTime();
        try (MetadataLoadTimeout timeout = MetadataLoadTimeout.start();
             Connection conn = open(bootstrap, target, locale)) {
            timeout.bind(conn);
            MetadataRepository repository = PlatformResolvers.get().metadata(bootstrap);
            long allStart = System.nanoTime();
            int total = 0;
            for (MetadataObjectKind kind : KINDS) {
                long start = System.nanoTime();
                List<MetadataObjectRef> refs = repository.getObjectReferences(
                        conn, target, kind);
                total += refs.size();
                System.out.printf("  %-12s %6d rows %8.1f ms%n",
                        kind, refs.size(), elapsedMillis(start));
            }
            System.out.printf("  TOTAL        %6d rows %8.1f ms%n",
                    total, elapsedMillis(allStart));
        } catch (Exception e) {
            System.out.printf("  FAILED after %.1f ms: %s%n",
                    elapsedMillis(timeoutStart), rootMessage(e));
        }
        System.exit(0);
    }

    private static void measure(Connect bootstrap, String target, String locale,
                                MetadataObjectKind kind) {
        long openStart = System.nanoTime();
        try (Connection conn = open(bootstrap, target, locale)) {
            double openMs = elapsedMillis(openStart);
            long queryStart = System.nanoTime();
            try (MetadataLoadTimeout timeout = MetadataLoadTimeout.start()) {
                timeout.bind(conn);
                List<MetadataObjectRef> refs = PlatformResolvers.get().metadata(bootstrap)
                        .getObjectReferences(conn, target, kind);
                System.out.printf("  %-12s %6d rows query=%7.1f ms open=%7.1f ms%n",
                        kind, refs.size(), elapsedMillis(queryStart), openMs);
            }
        } catch (Exception e) {
            System.out.printf("  %-12s FAILED after %.1f ms: %s%n",
                    kind, elapsedMillis(openStart), rootMessage(e));
        }
    }

    private static Connection open(Connect bootstrap, String target, String locale)
            throws Exception {
        Connect session = new Connect(bootstrap);
        PlatformResolvers.get().requirePlatform(session).connection()
                .setSessionCatalog(session, target);
        ConnectionPropertyUtil.applySupportedConnectionProperty(
                AppContext.get(ConnectionService.class),
                PlatformResolvers.get(), session, "DB_LOCALE", locale);
        return AppContext.get(ConnectionService.class)
                .getConnectionWithSessionInit(session);
    }

    private static String databaseLocale(Connect bootstrap, String target) throws Exception {
        Map<String, String> locales = new LinkedHashMap<>();
        try (Connection conn = AppContext.get(ConnectionService.class)
                .getConnectionWithSessionInit(new Connect(bootstrap))) {
            for (Database database : PlatformResolvers.get().metadata(bootstrap)
                    .getDatabases(conn)) {
                locales.put(database.getName(), database.getDbLocale());
            }
        }
        if (!locales.containsKey(target)) {
            throw new IllegalStateException("Database not found: " + target
                    + ", available=" + locales.keySet());
        }
        return locales.get(target);
    }

    private static double elapsedMillis(long start) {
        return TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start) / 1_000.0;
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getClass().getSimpleName() + ": " + current.getMessage();
    }
}
