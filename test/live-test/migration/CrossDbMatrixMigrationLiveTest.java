import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.util.SqlIdentifierUtil;
import com.dbboys.model.*;
import com.dbboys.service.migration.TableMigrationService;
import com.dbboys.service.GeneratedColumnPolicy;
import com.dbboys.service.migration.type.CharacterLengthDefaults;
import com.dbboys.service.migration.type.ColumnType;
import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.service.ddl.TableDdlConverter;

import java.io.File;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pairwise cross-database migration matrix live runner.
 * CLI options:
 *   --sources id1,id2   filter source profile ids
 *   --targets id1,id2   filter target profile ids
 *   --pairs a:b,c:d     run only explicit pairs (may also include same id for sqlite or same-db)
 *   --self              also include same-id pairs (SQLite always uses separate files)
 *   --tables-only       migrate TABLE (+ INDEX/FK) without sequences/views
 */
public final class CrossDbMatrixMigrationLiveTest {
    private static String PG_MATRIX_SCHEMA = "dbboys_mig_matrix";
    private record PairRun(boolean clean, String detail) {}
    private static boolean NO_CLEANUP = false;
    private static final Pattern CREATE_TABLE_RE = Pattern.compile(
            "(?is)^\\s*CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?(\"?[A-Za-z0-9_$#]+\"?)\\s*\\(");
    private static final Pattern OBJ_NAME_RE = Pattern.compile(
            "(?is)^\\s*CREATE\\s+(?:OR\\s+REPLACE\\s+)?(TABLE|VIEW|SEQUENCE|SYNONYM|TRIGGER|FUNCTION|PROCEDURE|PACKAGE(?:\\s+BODY)?|TYPE(?:\\s+BODY)?|DOMAIN)\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?(\"?[A-Za-z0-9_$#]+\"?)");

    private record Profile(String id, Connect base, String fixturePath, String sqlModeTag) {}

    private record ColSnap(String name, String typeName, int sqlType, int size, boolean nullable,
                           String def, boolean auto, boolean generated, boolean pk, int ordinal) {}

    private record TableSnap(String name, List<ColSnap> cols) {}

    private record Fixture(List<TableSnap> tables, Set<String> objectNames, String schemaName) {}

    private static final List<Profile> PROFILES = new ArrayList<>();
    private static final Map<String, String> ROW_COUNTS = new LinkedHashMap<>();
    private static String GBASE8C_CATALOG = "testpostgre";
    private static boolean PROD_VERIFY = false;
    private static final Map<String, Boolean> PROD_VERIFY_RESULTS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, String> PROD_VERIFY_DETAILS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean prodVerifyFinished = false;
    private static volatile boolean prodVerifyCancelled = false;

    private static final TableMigrationService.ProgressListener PROD_VERIFY_LISTENER =
            new TableMigrationService.ProgressListener() {
                @Override public void onLog(String line) {}
                @Override public void onItemStart(int index, int total, String tableName) {}
                @Override public void onItemDone(int index, int total, TableMigrationService.ItemResult result) {}
                @Override public void onTableVerify(MigrationObjectRef table, String summary, String detail,
                                                   boolean finalResult, boolean passed, int doneCount, int totalCount) {
                    if (!finalResult || table == null) return;
                    String key = table.displayName();
                    PROD_VERIFY_RESULTS.put(key, passed);
                    PROD_VERIFY_DETAILS.put(key, summary + ": " + (detail == null ? "" : detail.replace('\n', ' ')));
                }
                @Override public void onVerifyFinish(long elapsedMillis, boolean cancelled) {
                    prodVerifyCancelled = cancelled;
                    prodVerifyFinished = true;
                }
            };

    public static void main(String[] args) throws Exception {
        NO_CLEANUP = hasFlag(args, "--no-cleanup");
        PROD_VERIFY = hasFlag(args, "--verify");
        PG_MATRIX_SCHEMA = "mig_" + Long.toString(System.currentTimeMillis(), 36).toLowerCase(Locale.ROOT);
        for (int i = 0; i < args.length - 1; i++) {
            if ("--gbase8c-catalog".equals(args[i])) GBASE8C_CATALOG = args[i + 1];
        }
        if (hasFlag(args, "--verbose-log")) {
            try {
                org.apache.logging.log4j.core.config.Configurator.setRootLevel(org.apache.logging.log4j.Level.INFO);
            } catch (Throwable ignored) {}
        }
        AppContext.init();
        Path reportDir = Path.of("test", "build", "matrix-report");
        Files.createDirectories(reportDir);
        Path sqliteDir = Path.of("test", "build", "sqlite-matrix");
        Files.createDirectories(sqliteDir);

        Set<String> srcFilter = argSet(args, "--sources");
        Set<String> tgtFilter = argSet(args, "--targets");
        Set<String> pairsFilter = argSet(args, "--pairs");
        Set<String> needed = new TreeSet<>();
        if (pairsFilter != null) {
            for (String p : pairsFilter) {
                String[] ab = p.split(":", 2);
                if (ab.length == 2) { needed.add(ab[0]); needed.add(ab[1]); }
            }
        } else {
            if (srcFilter != null) needed.addAll(srcFilter);
            else { for (String[] d : ALL_PROFILE_DEFS) needed.add(d[0]); }
            if (tgtFilter != null) needed.addAll(tgtFilter);
            else { for (String[] d : ALL_PROFILE_DEFS) needed.add(d[0]); }
        }

        Map<String, String> props = loadProperties();
        if (needed.contains("mysql")) ensureMySqlTestDb();
        initProfiles(props, sqliteDir, needed);

        boolean selfMode = hasFlag(args, "--self");
        boolean tablesOnly = hasFlag(args, "--tables-only");

        List<String[]> pairs = new ArrayList<>();
        for (Profile s : PROFILES) {
            if (srcFilter != null && !srcFilter.contains(s.id())) continue;
            for (Profile t : PROFILES) {
                if ("generaljdbc".equals(t.id())) continue; // 产品不支持通用 JDBC 作为数据迁移目标
                if (tgtFilter != null && !tgtFilter.contains(t.id())) continue;
                boolean same = s.id().equals(t.id());
                if (same && !selfMode && !"sqlite".equals(s.id())) continue;
                if (!"sqlite".equals(s.id()) && !"sqlite".equals(t.id())
                        && physicalScope(s.base()).equals(physicalScope(t.base()))) continue;
                String pairKey = s.id() + ":" + t.id();
                if (pairsFilter != null && !pairsFilter.contains(pairKey)) continue;
                pairs.add(new String[]{s.id(), t.id()});
            }
        }

        Map<String, Profile> byId = new HashMap<>();
        for (Profile p : PROFILES) byId.put(p.id(), p);

        Path summaryFile = reportDir.resolve("results.log");
        StringBuilder summary = new StringBuilder();
        int passClean = 0, passTol = 0, fail = 0;
        System.out.println("[MATRIX] total pairs to run = " + pairs.size());

        for (String[] pair : pairs) {
            String srcId = pair[0], tgtId = pair[1];
            String label = srcId + "->" + tgtId;
            Profile sp = byId.get(srcId);
            Profile tp = byId.get(tgtId);
            long start = System.currentTimeMillis();
            String resultLine;
            Path failFile = reportDir.resolve(label.replaceAll("[^A-Za-z0-9_.-]", "_") + ".log");
            Files.deleteIfExists(failFile);
            try {
                PairRun run = runOnePair(sp, tp, sqliteDir, tablesOnly, failFile);
                long ms = System.currentTimeMillis() - start;
                String status = run.clean() ? "PASS-CLEAN" : "PASS-WITH-TOLERANCE";
                if (run.clean()) passClean++; else passTol++;
                resultLine = status + "\t" + label + "\t" + ms + "ms\t" + run.detail();
            } catch (Throwable e) {
                long ms = System.currentTimeMillis() - start;
                fail++;
                String msg = rootMessage(e);
                resultLine = "FAIL\t" + label + "\t" + ms + "ms\t" + abbrev(msg, 300).replace('\n', ' ').replace('\t', ' ');
                StringBuilder sb = new StringBuilder();
                sb.append("PAIR ").append(label).append("\n");
                Throwable cur = e;
                while (cur != null) {
                    sb.append("CAUSE ").append(cur.getClass().getName()).append(": ").append(cur.getMessage()).append("\n");
                    if (cur instanceof SQLException se) {
                        sb.append("  SQLState=").append(se.getSQLState()).append(" code=").append(se.getErrorCode()).append("\n");
                    }
                    cur = cur.getCause();
                }
                for (StackTraceElement el : e.getStackTrace()) {
                    sb.append("  at ").append(el).append("\n");
                    if (sb.length() > 30000) break;
                }
                Files.writeString(failFile, sb.toString(), StandardCharsets.UTF_8);
            }
            System.out.println("[RESULT] " + resultLine);
            summary.append(resultLine).append("\n");
            Files.writeString(summaryFile, summary.toString(), StandardCharsets.UTF_8);
        }

        int pass = passClean + passTol;
        String finalLine = "SUMMARY total=" + pairs.size() + " PASS=" + pass
                + " CLEAN=" + passClean + " TOLERANCE=" + passTol + " FAIL=" + fail;
        System.out.println("[MATRIX] " + finalLine);
        Files.writeString(reportDir.resolve("summary.txt"), summary.toString() + finalLine + "\n", StandardCharsets.UTF_8);
        cleanupRunSchemas();
        if (fail > 0) System.exit(2);
    }

    private static final String[][] ALL_PROFILE_DEFS = {
            {"oracle", "oracle", "oracle_all_objects.sql", null},
            {"dameng", "dameng", "dameng_all_objects.sql", null},
            {"mysql", "mysql", "mysql_all_objects.sql", null},
            {"postgresql", "postgresql", "postgresql_all_objects.sql", null},
            {"db2", "db2", "db2_all_objects.sql", null},
            {"kingbase", "kingbase", "kingbase_all_objects.sql", null},
            {"opengauss", "opengauss", "opengauss_all_objects.sql", null},
            {"gbase8c", "gbase8c", "gbase8c_all_objects.sql", null},
            {"gbase8s_gbase", "gbase8s", "gbase8s_all_objects.sql", "gbase"},
            {"gbase8s_mysql", "gbase8s.mysql", "gbase8s_all_objects.sql", "mysql"},
            {"gbase8s_oracle", "gbase8s.oracle", "gbase8s_all_objects.sql", "oracle"}
    };

    private static void initProfiles(Map<String, String> props, Path sqliteDir, Set<String> needed) throws Exception {
        String[][] defs = ALL_PROFILE_DEFS;
        ConnectionServiceImpl cs = new ConnectionServiceImpl();
        for (String[] d : defs) {
            if (needed != null && !needed.contains(d[0])) continue;
            String savedName = props.get("db." + d[1] + ".connection");
            Connect saved = findSaved(savedName);
            if (saved == null) {
                System.out.println("[PROFILE-SKIP] " + d[0] + " missing saved connection " + savedName);
                continue;
            }
          try {
            Connect base = new Connect(saved);
            String fixture = "test/live-test/common/" + d[2];
            if (d[3] != null) clearProp(base, "DB_LOCALE");
            if ("mysql".equals(d[0])) {
                base.setCatalog("dbboys_mig_test");
                base.setSessionCatalog("dbboys_mig_test");
            } else if (d[3] != null) {
                base.setCatalog("gbasedb");
                base.setSessionCatalog("gbasedb");
                base.setSqlmode("sqlmode=" + d[3]);
            } else if ("opengauss".equals(d[0])) {
                base.setCatalog("test_pg");
                base.setSessionCatalog(PG_MATRIX_SCHEMA);
            } else if ("gbase8c".equals(d[0])) {
                base.setCatalog(GBASE8C_CATALOG);
                base.setSessionCatalog(PG_MATRIX_SCHEMA);
            } else if ("postgresql".equals(d[0]) || "kingbase".equals(d[0])) {
                DatabasePlatform platform = PlatformResolvers.get().requirePlatform(base);
                if (base.getCatalog() == null || base.getCatalog().isBlank()) base.setCatalog(platform.connection().defaultDatabase());
                base.setSessionCatalog(PG_MATRIX_SCHEMA);
            } else {
                DatabasePlatform platform = PlatformResolvers.get().requirePlatform(base);
                DatabasePlatform.CatalogModel model = platform.catalogModel();
                if (model == DatabasePlatform.CatalogModel.DATABASE_SCHEMA) {
                    if (base.getCatalog() == null || base.getCatalog().isBlank()) base.setCatalog(platform.connection().defaultDatabase());
                    base.setSessionCatalog("public");
                } else if (model == DatabasePlatform.CatalogModel.SCHEMA) {
                    try (Connection c = cs.getConnectionWithSessionInit(new Connect(base))) {
                        base.setSessionCatalog(currentSchemaOf(c));
                    }
                } else if (model == DatabasePlatform.CatalogModel.DATABASE) {
                    if (base.getCatalog() == null || base.getCatalog().isBlank() || "N/A".equalsIgnoreCase(base.getCatalog())) {
                        base.setCatalog(base.getUsername() != null ? base.getUsername().toUpperCase(Locale.ROOT) : platform.connection().defaultDatabase());
                    }
                    base.setSessionCatalog(base.getCatalog());
                }
            }
            DatabasePlatform p0 = PlatformResolvers.get().requirePlatform(base);
            if (p0.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA) {
                Connect initC = new Connect(base);
                initC.setSessionCatalog("public");
                try (Connection ic = cs.getConnectionWithSessionInit(initC); Statement st = ic.createStatement()) {
                    st.execute("DROP SCHEMA IF EXISTS \"" + PG_MATRIX_SCHEMA + "\" CASCADE");
                    st.execute("CREATE SCHEMA \"" + PG_MATRIX_SCHEMA + "\"");
                }
            }
            // Verify live connectivity once and warm sqlmode string
            Connect live = new Connect(base);
            try (Connection c = cs.getConnectionWithSessionInit(live)) {
                base.setSqlmode(live.getSqlmode());
            }
            PROFILES.add(new Profile(d[0], base, fixture, d[3]));
          } catch (Exception e) {
            System.out.println("[PROFILE-SKIP] " + d[0] + " init failed: " + rootMessage(e));
          }
        }

        // Isolated SQLite profile (ip overridden per direction below)
        Connect sq = new Connect();
        sq.setName("matrix-sqlite");
        sq.setDbtype("SQLITE");
        sq.setDriver("sqlite-jdbc-3.46.0.0.jar");
        sq.setUsername("");
        sq.setPassword("");
        sq.setProps("[]");
        sq.setIp(sqliteDir.resolve("base.db").toString());
        PROFILES.add(new Profile("sqlite", sq, "test/live-test/common/sqlite_all_objects.sql", null));
        System.out.println("[MATRIX] active profiles=" + PROFILES.size() + " -> " + PROFILES.stream().map(Profile::id).toList());
    }

    private static void clearProp(Connect c, String propName) {
        org.json.JSONArray arr = new org.json.JSONArray(c.getProps() == null ? "[]" : c.getProps());
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o != null && propName.equalsIgnoreCase(o.optString("propName"))) o.put("propValue", "");
        }
        c.setProps(arr.toString());
    }

    private static Connect findSaved(String name) {
        for (Connect c : LocalDbRepository.getConnectLeafs()) {
            if (Objects.equals(c.getName(), name)) return c;
        }
        return null;
    }

    private static void ensureMySqlTestDb() throws Exception {
        Connect saved = null;
        for (Connect c : LocalDbRepository.getConnectLeafs()) {
            if (c.getDbtype() != null && c.getDbtype().equalsIgnoreCase("MYSQL") && c.getName().equals("[192.168.17.101_3306]")) {
                saved = new Connect(c);
                break;
            }
        }
        if (saved == null) return;
        try (Connection c = new ConnectionServiceImpl().getConnectionWithSessionInit(saved);
             Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE IF NOT EXISTS dbboys_mig_test DEFAULT CHARACTER SET utf8mb4");
        } catch (Exception e) {
            System.out.println("[MATRIX-SKIP] MySQL test database init skipped (MySQL unreachable): "
                    + e.getMessage());
        }
    }

    private static PairRun runOnePair(Profile sp, Profile tp, Path sqliteDir, boolean tablesOnly, Path failFile) throws Exception {
        long t0 = System.currentTimeMillis();
        Connect source = new Connect(sp.base());
        Connect target = new Connect(tp.base());
        if (PlatformResolvers.get().requirePlatform(source).catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA) {
            source.setSessionCatalog(PG_MATRIX_SCHEMA);
        }
        if (PlatformResolvers.get().requirePlatform(target).catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA) {
            target.setSessionCatalog(PG_MATRIX_SCHEMA);
        }
        if ("sqlite".equals(sp.id())) {
            source.setIp(sqliteDir.resolve("src_" + tp.id() + ".db").toString());
            Files.deleteIfExists(Path.of(source.getIp()));
        }
        if ("sqlite".equals(tp.id())) {
            target.setIp(sqliteDir.resolve("tgt_" + sp.id() + ".db").toString());
            Files.deleteIfExists(Path.of(target.getIp()));
        }

        String targetDb = targetDatabaseFor(target);
        String targetSchema = targetSchemaFor(target);
        String sourceDb = sourceDbFor(source);
        String sourceSchema = sourceSchemaFor(source);

        Set<String> sourceCreatedObjects = new LinkedHashSet<>();
        try {
            Fixture fixture = prepareSource(source, sp, sourceSchema, sourceDb);
            sourceCreatedObjects.addAll(fixture.objectNames());

            List<MigrationObjectRef> objects = new ArrayList<>();
            Set<String> fixtureTableLower = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (TableSnap ts : fixture.tables()) fixtureTableLower.add(ts.name());
            String refCatalog = sourceRefCatalog(source);
            String refSchema = sourceRefSchema(source, fixture.schemaName());
            for (TableSnap ts : fixture.tables()) {
                objects.add(new MigrationObjectRef(refCatalog, refSchema, MigrationObjectRef.Kind.TABLE, ts.name()));
            }

            Connect refSession = new Connect(source);
            refSession.setCatalog(sourceDb);
            refSession.setSessionCatalog(fixture.schemaName());
            if ("GBASE 8S".equalsIgnoreCase(source.getDbtype())) {
                refSession.setCatalog("gbasedb");
                refSession.setSessionCatalog("gbasedb");
            }
            if (sp.sqlModeTag() != null) refSession.setSqlmode("sqlmode=" + sp.sqlModeTag());
            MetadataRepository sRepo = PlatformResolvers.get().metadata(source);
            TolerancePlan tol = new TolerancePlan();
            try (Connection rc = new ConnectionServiceImpl().getConnectionWithSessionInit(refSession)) {
                if (sp.sqlModeTag() != null) setGbaseMode(rc, sp.sqlModeTag());
                String scopeName = refSchema != null ? refSchema : refCatalog;
                safeAddRefs(sRepo, rc, scopeName, objects, MetadataObjectKind.INDEX, refCatalog, refSchema, fixtureTableLower, true);
                safeAddRefs(sRepo, rc, scopeName, objects, MetadataObjectKind.FOREIGN_KEY, refCatalog, refSchema, fixtureTableLower, true);
                if (!tablesOnly) {
                    safeAddRefs(sRepo, rc, scopeName, objects, MetadataObjectKind.SEQUENCE, refCatalog, refSchema, null, false);
                    safeAddRefs(sRepo, rc, scopeName, objects, MetadataObjectKind.VIEW, refCatalog, refSchema, null, false);
                }
                if (sameEffectiveType(source, target)) {
                    for (MetadataObjectKind k : List.of(MetadataObjectKind.TRIGGER, MetadataObjectKind.FUNCTION,
                            MetadataObjectKind.PROCEDURE, MetadataObjectKind.PACKAGE, MetadataObjectKind.TYPE, MetadataObjectKind.SYNONYM)) {
                        safeAddRefs(sRepo, rc, scopeName, objects, k, refCatalog, refSchema, null, false);
                    }
                }

                // 目标端不支持且不能等价替代（归一为 OTHER 且落到兜底类型）的源类型：加入 excludedMappingTypes 保留源声明
                String sourceSemantic = targetMappingType(source);
                String targetSemantic = targetMappingType(target);
                for (TableSnap ts : fixture.tables()) {
                    List<ColumnsInfo> srcCols = loadTargetColumns(sRepo, rc, ts.name());
                    for (ColumnsInfo col : srcCols) {
                        if (col == null || GeneratedColumnPolicy.isGeneratedColumn(col) || col.isIsAutoincrement()) continue;
                        List<String> warn = new ArrayList<>();
                        String mapped = TypeMapper.mapDefaultType(sourceSemantic, targetSemantic,
                                source.getDbtype(), target.getDbtype(), col, warn);
                        TypeMapper.GenericType gt = TypeMapper.normalize(sourceSemantic, col);
                        // 仅在映射器明确给出兜底告警时才排除保留，避免 VARCHAR(255) 正常映射被误保留
                        boolean fallbackWarn = false;
                        for (String w : warn) {
                            if (w != null && (w.contains("已兜底") || w.contains("无法映射") || w.contains("无法精确映射"))) {
                                fallbackWarn = true;
                                break;
                            }
                        }
                        if (gt == TypeMapper.GenericType.OTHER && fallbackWarn) {
                            tol.excludedBaseTypes.add(ColumnType.baseName(col.getColType()));
                            tol.addPreserved(ts.name(), col.getColName());
                            System.out.println("[MATRIX-PRESERVE] " + ts.name() + "." + col.getColName()
                                    + " type=" + col.getColType() + " mapped=" + mapped + " warn=" + warn);
                        }
                    }
                }
            }

            objects.sort(Comparator.comparingInt(o -> o.kind() == MigrationObjectRef.Kind.TYPE ? 0
                    : o.kind() == MigrationObjectRef.Kind.TABLE ? 1
                    : o.kind() == MigrationObjectRef.Kind.VIEW ? 3 : 2));
            CharacterLengthDefaults.Values defaults = targetCharDefaults(target);
            MigrationRequestWrapper mw = new MigrationRequestWrapper(
                    source, target, targetDb, targetSchema, objects, defaults, tol.excludedBaseTypes);

            // Pre-clean target fixture objects (table/sequence/view/trigger names matching fixture)
            cleanupTargetBefore(target, fixture.objectNames(), targetDb, targetSchema, source);

            PROD_VERIFY_RESULTS.clear();
            PROD_VERIFY_DETAILS.clear();
            prodVerifyFinished = false;
            prodVerifyCancelled = false;
            TableMigrationService.MigrationSummary summary = invokeExecuteMigration(
                    new TableMigrationService(), mw.request());
            List<String> failures = new ArrayList<>();
            List<TableMigrationService.ItemResult> failedSeq = new ArrayList<>();
            for (TableMigrationService.ItemResult r : summary.results()) {
                if (r.status() != TableMigrationService.ItemStatus.SUCCESS) failedSeq.add(r);
            }
            boolean[] ignoredItem = new boolean[failedSeq.size()];
            for (int i = 0; i < failedSeq.size(); i++) {
                TableMigrationService.ItemResult r = failedSeq.get(i);
                if (isForeignKeyActionFailure(r)) {
                    ignoredItem[i] = true;
                    tol.ignoredFkFailures++;
                    if (r.object().kind() == MigrationObjectRef.Kind.TABLE && r.object().name() != null) {
                        tol.ignoredFailedTables.add(r.object().name().toLowerCase(Locale.ROOT));
                    }
                    tol.ignoredDetails.add("FK-RULE " + r.object().kind() + " " + r.object().name()
                            + " -> " + r.message());
                } else if (r.object().kind() == MigrationObjectRef.Kind.TABLE
                        && tol.hasPreservedForTable(r.object().name())) {
                    ignoredItem[i] = true;
                    tol.ignoredTypeFailures++;
                    if (r.object().name() != null) {
                        tol.ignoredFailedTables.add(r.object().name().toLowerCase(Locale.ROOT));
                    }
                    tol.ignoredDetails.add("UNSUPPORTED-TYPE " + r.object().name() + " -> " + r.message());
                    System.out.println("[MATRIX-IGNORE-SQL] " + r.object().name() + "\n" + r.errorSql());
                }
            }
            // 连带失败：因上述被忽略表未建成而失败的索引/视图/外键等（消息或 SQL 引用了该表名）一并忽略
            for (int i = 0; i < failedSeq.size(); i++) {
                if (ignoredItem[i]) continue;
                TableMigrationService.ItemResult r = failedSeq.get(i);
                if (r.object().kind() == MigrationObjectRef.Kind.TABLE) continue;
                String hay = ((r.message() == null ? "" : r.message()) + "\n"
                        + (r.errorSql() == null ? "" : r.errorSql())).toLowerCase(Locale.ROOT);
                for (String tbl : tol.ignoredFailedTables) {
                    if (!tbl.isBlank() && hay.contains(tbl)) {
                        ignoredItem[i] = true;
                        tol.ignoredTypeFailures++;
                        tol.ignoredDetails.add("CASCADE " + r.object().kind() + " " + r.object().name()
                                + " -> " + r.message());
                        break;
                    }
                }
            }
            for (int i = 0; i < failedSeq.size(); i++) {
                if (!ignoredItem[i]) {
                    TableMigrationService.ItemResult r = failedSeq.get(i);
                    failures.add(r.object().kind() + " " + r.object().name() + " -> "
                            + r.message() + " | SQL=" + r.errorSql());
                }
            }
            for (String detail : tol.ignoredDetails) {
                System.out.println("[MATRIX-IGNORE] " + detail);
            }

            StringBuilder verifyLog = new StringBuilder();
            verifyLog.append("ignoredFk=").append(tol.ignoredFkFailures)
                    .append(" ignoredTypeTbl=").append(tol.ignoredTypeFailures)
                    .append(" preservedCols=").append(tol.preservedColKeys.size()).append(' ');
            if (!failures.isEmpty()) {
                throw new AssertionError("Migration items failed (" + failures.size() + "):\n"
                        + String.join("\n", failures));
            }

            verifyTarget(source, target, fixture, targetDb, targetSchema, sourceDb, verifyLog, tol);

            if (PROD_VERIFY) {
                if (!prodVerifyFinished || prodVerifyCancelled) {
                    throw new AssertionError("Production TablePostVerifier did not finish cleanly: finished="
                            + prodVerifyFinished + " cancelled=" + prodVerifyCancelled);
                }
                List<String> bad = new ArrayList<>();
                for (Map.Entry<String, Boolean> e : PROD_VERIFY_RESULTS.entrySet()) {
                    if (!Boolean.TRUE.equals(e.getValue())) {
                        bad.add(e.getKey() + " -> " + abbrev(PROD_VERIFY_DETAILS.get(e.getKey()), 220));
                    }
                }
                if (!bad.isEmpty()) {
                    throw new AssertionError("Production TablePostVerifier failed (" + bad.size() + "/"
                            + PROD_VERIFY_RESULTS.size() + "): " + String.join(" | ", bad.stream().limit(5).toList()));
                }
                int expectedNonIgnored = Math.max(0, fixture.tables().size() - tol.ignoredFailedTables.size());
                if (expectedNonIgnored > 0 && PROD_VERIFY_RESULTS.size() < expectedNonIgnored) {
                    throw new AssertionError("Production TablePostVerifier covered " + PROD_VERIFY_RESULTS.size()
                            + " tables, expected >= " + expectedNonIgnored);
                }
                verifyLog.append(" prodVerify=").append(PROD_VERIFY_RESULTS.size());
            }

            long ms = System.currentTimeMillis() - t0;
            boolean clean = tol.ignoredFkFailures == 0 && tol.ignoredTypeFailures == 0
                    && tol.preservedColKeys.isEmpty() && tol.ignoredFailedTables.isEmpty();
            return new PairRun(clean, "tables=" + fixture.tables().size() + " objects=" + objects.size()
                    + " totalMs=" + ms + " checks=" + abbrev(verifyLog.toString(), 240));
        } finally {
            if (!NO_CLEANUP) {
            try { cleanupTargetBefore(source, sourceCreatedObjects, sourceDb, sourceSchema, source); } catch (Exception ignored) {}
            try {
                Set<String> allClean = new LinkedHashSet<>(sourceCreatedObjects);
                for (String n : new String[]{"test_parent", "test_all_type", "test_log", "test_extra", "test_mysql_tab",
                        "TEST_PARENT", "TEST_ALL_TYPE", "TEST_LOG", "TEST_EXTRA", "test_view", "test_view_2", "test_view_3",
                        "TEST_VIEW", "TEST_VIEW_2", "TEST_VIEW_3"}) allClean.add(n);
                cleanupTargetBefore(target, allClean, targetDb, targetSchema, target);
            } catch (Exception ignored) {}
            if ("sqlite".equals(sp.id())) {
                try { Files.deleteIfExists(Path.of(source.getIp())); } catch (Exception ignored) {}
            }
            if ("sqlite".equals(tp.id())) {
                try { Files.deleteIfExists(Path.of(target.getIp())); } catch (Exception ignored) {}
            }
            }
        }
    }

    private static boolean fixtureTablesKnown() { return true; }
    private static List<TableSnap> fallbackTableNames() { return List.of(); }

    private record MigrationRequestWrapper(TableMigrationService.MigrationRequest request) {
        MigrationRequestWrapper(Connect source, Connect target, String targetDb, String targetSchema,
                                List<MigrationObjectRef> objects, CharacterLengthDefaults.Values d,
                                Set<String> excludedMappingTypes) {
            this(new TableMigrationService.MigrationRequest(
                    source, target, targetDb, targetSchema, objects,
                    true, true, true, false, 2, 2,
                    Map.of(), Map.of(), 200, "N/A",
                    d.charMaxLength(), d.charOverflowType(), d.charIncludeLength(),
                    d.varcharMaxLength(), d.varcharOverflowType(), d.varcharIncludeLength(),
                    false, excludedMappingTypes == null ? Set.of() : excludedMappingTypes, Set.of(),
                    PROD_VERIFY, PROD_VERIFY));
        }
    }

    /** 矩阵测试的容错计划：无等价替代源类型保留原声明建列；相关建表/外键规则错误忽略，后续按列缺失/表缺失跳过。 */
    private static final class TolerancePlan {
        final Set<String> excludedBaseTypes = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        final Set<String> preservedColKeys = new HashSet<>();
        final Set<String> tablesWithPreserved = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        final Set<String> ignoredFailedTables = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        final List<String> ignoredDetails = new ArrayList<>();
        int ignoredFkFailures;
        int ignoredTypeFailures;

        static String key(String table, String col) {
            return (table == null ? "" : table.toLowerCase(Locale.ROOT)) + "\u0000"
                    + (col == null ? "" : col.toLowerCase(Locale.ROOT));
        }

        void addPreserved(String table, String col) {
            preservedColKeys.add(key(table, col));
            if (table != null) tablesWithPreserved.add(table.toLowerCase(Locale.ROOT));
        }

        boolean isPreserved(String table, String col) {
            return preservedColKeys.contains(key(table, col));
        }

        boolean hasPreservedForTable(String table) {
            return table != null && tablesWithPreserved.contains(table.toLowerCase(Locale.ROOT));
        }

        boolean isIgnoredTable(String table) {
            return table != null && ignoredFailedTables.contains(table.toLowerCase(Locale.ROOT));
        }
    }

    private static boolean isForeignKeyActionFailure(TableMigrationService.ItemResult r) {
        String msg = r.message() == null ? "" : r.message();
        String sql = r.errorSql() == null ? "" : r.errorSql();
        String hay = (msg + "\n" + sql).toLowerCase(Locale.ROOT);
        boolean mentionsAction = hay.contains("on update") || hay.contains("on delete");
        if (!mentionsAction) return false;
        return r.object().kind() == MigrationObjectRef.Kind.FOREIGN_KEY
                || hay.contains("foreign key") || hay.contains("references") || hay.contains("constraint");
    }

    private static CharacterLengthDefaults.Values targetCharDefaults(Connect target) {
        String sqlMode = target.getSqlmode();
        boolean hasMode = CharacterLengthDefaults.hasSqlModeValue(sqlMode)
                || "ORACLE".equalsIgnoreCase(sqlMode) || "MYSQL".equalsIgnoreCase(sqlMode);
        if ("DAMENG".equalsIgnoreCase(target.getDbtype()) || "ORACLE".equalsIgnoreCase(target.getDbtype())) hasMode = false;
        return CharacterLengthDefaults.forTarget(target.getDbtype(), hasMode);
    }

    private static boolean sameEffectiveType(Connect source, Connect target) {
        String s = effectiveTypeForCompare(source), t = effectiveTypeForCompare(target);
        return s.equalsIgnoreCase(t);
    }

    private static String physicalScope(Connect c) {
        return (c.getIp() == null ? "" : c.getIp()) + ":" + (c.getPort() == null ? "" : c.getPort())
                + "|" + (c.getDbtype() == null ? "" : c.getDbtype().toUpperCase(Locale.ROOT))
                + "|" + (c.getCatalog() == null ? "" : c.getCatalog());
    }

    private static String effectiveTypeForCompare(Connect c) {
        if (c.getDbtype() == null) return "";
        if ("GBASE 8S".equalsIgnoreCase(c.getDbtype())) {
            String sm = c.getSqlmode() == null ? "gbase" : c.getSqlmode().toLowerCase(Locale.ROOT);
            if (sm.contains("mysql")) return "GBASE8S_MYSQL";
            if (sm.contains("oracle")) return "GBASE8S_ORACLE";
            return "GBASE8S_GBASE";
        }
        return c.getDbtype().toUpperCase(Locale.ROOT);
    }

    private static String targetMappingType(Connect target) {
        String t = effectiveTypeForCompare(target);
        if (t.startsWith("GBASE8S_MYSQL")) return "MYSQL";
        if (t.startsWith("GBASE8S_ORACLE")) return "ORACLE";
        if (t.startsWith("GBASE8S")) return "GBASE 8S";
        return target.getDbtype();
    }

    private static void safeAddRefs(MetadataRepository repo, Connection conn, String scopeName,
                                    List<MigrationObjectRef> objects, MetadataObjectKind kind,
                                    String catalog, String schema, Set<String> tableFilter, boolean filterByParent) {
        try {
            addFilteredRefs(objects, repo.getObjectReferences(conn, scopeName, kind),
                    catalog, schema, MigrationObjectRef.Kind.valueOf(kind.name()), tableFilter, filterByParent);
        } catch (Exception e) {
            System.out.println("[REF-WARN] " + kind + " refs skipped: " + abbrev(e.getMessage(), 120));
        }
    }

    private static void addFilteredRefs(List<MigrationObjectRef> out, List<MetadataObjectRef> refs,
                                        String catalog, String schema, MigrationObjectRef.Kind kind,
                                        Set<String> tableFilter, boolean filterByParent) {
        if (refs == null) return;
        Set<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (MetadataObjectRef r : refs) {
            if (r == null || r.name() == null || r.name().isBlank()) continue;
            if (filterByParent && tableFilter != null && (r.parent() == null || !tableFilter.contains(r.parent()))) continue;
            if (!filterByParent && !r.name().toLowerCase(Locale.ROOT).startsWith("test_")) continue;
            String key = r.name() + "|" + (r.parent() == null ? "" : r.parent());
            if (seen.add(key)) {
                out.add(new MigrationObjectRef(catalog, schema, kind, r.name(), null, r.parent()));
            }
        }
    }

    private static String sourceRefCatalog(Connect source) {
        DatabasePlatform p = PlatformResolvers.get().requirePlatform(source);
        return switch (p.catalogModel()) {
            case SCHEMA -> "DB2".equalsIgnoreCase(source.getDbtype()) ? source.getCatalog() : null;
            default -> source.getCatalog();
        };
    }

    private static String sourceRefSchema(Connect source, String fixtureSchema) {
        DatabasePlatform p = PlatformResolvers.get().requirePlatform(source);
        return p.catalogModel() == DatabasePlatform.CatalogModel.DATABASE ? null : fixtureSchema;
    }

    private static String sourceDbFor(Connect source) {
        return source.getCatalog();
    }

    private static String sourceSchemaFor(Connect source) {
        DatabasePlatform p = PlatformResolvers.get().requirePlatform(source);
        if (p.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA) return PG_MATRIX_SCHEMA;
        return source.getSessionCatalog() != null && !source.getSessionCatalog().isBlank()
                ? source.getSessionCatalog() : source.getUsername();
    }

    private static String targetDatabaseFor(Connect target) {
        DatabasePlatform p = PlatformResolvers.get().requirePlatform(target);
        if ("SQLITE".equalsIgnoreCase(target.getDbtype())) return null;
        if ("DB2".equalsIgnoreCase(target.getDbtype()) || "ORACLE".equalsIgnoreCase(target.getDbtype())
                || "DAMENG".equalsIgnoreCase(target.getDbtype())) return null;
        return target.getCatalog();
    }

    private static String targetSchemaFor(Connect target) {
        DatabasePlatform p = PlatformResolvers.get().requirePlatform(target);
        if (p.catalogModel() == DatabasePlatform.CatalogModel.DATABASE) return null;
        return sourceSchemaFor(target);
    }

    private static void setGbaseMode(Connection conn, String mode) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("SET ENVIRONMENT SQLMODE '" + mode + "'");
        }
    }

    private static Fixture prepareSource(Connect source, Profile profile, String sourceSchema, String sourceDb) throws Exception {
        Connect fc = new Connect(source);
        fc.setCatalog(sourceDb);
        fc.setSessionCatalog(sourceSchema != null ? sourceSchema : sourceDb);
        if (source.getDbtype().equalsIgnoreCase("GBASE 8S")) {
            fc.setSessionCatalog("gbasedb");
        }
        ConnectionServiceImpl cs = new ConnectionServiceImpl();
        try (Connection conn = cs.getConnectionWithSessionInit(fc)) {
            conn.setAutoCommit(true);
            if (profile.sqlModeTag() != null) setGbaseMode(conn, "gbase");
            boolean pgSchemaIsolated = PlatformResolvers.get().requirePlatform(source).catalogModel()
                    == DatabasePlatform.CatalogModel.DATABASE_SCHEMA;
            if (pgSchemaIsolated) {
                try (Statement s = conn.createStatement()) {
                    s.execute("DROP SCHEMA IF EXISTS \"" + PG_MATRIX_SCHEMA + "\" CASCADE");
                    s.execute("CREATE SCHEMA \"" + PG_MATRIX_SCHEMA + "\"");
                    s.execute("SET search_path TO \"" + PG_MATRIX_SCHEMA + "\"");
                }
            }
            String schemaNow = pgSchemaIsolated ? PG_MATRIX_SCHEMA : currentSchemaOf(conn);

            String script = Files.readString(Path.of(profile.fixturePath()), StandardCharsets.UTF_8);
            if ("gbase8c".equals(profile.id())) {
                // GBase 8C 服务端不支持几何类型 LINE（建表报 type line is not yet supported），源 fixture 剔除该单列
                script = script.replaceAll("(?m)^\\s*t_line\\s+LINE\\s*,\\s*\\r?\\n", "");
            }
            Connect cleanupCfg = new Connect(fc);
            if (profile.sqlModeTag() != null) cleanupCfg.setSqlmode("sqlmode=" + profile.sqlModeTag());
            if (profile.sqlModeTag() != null) setGbaseMode(conn, "gbase");
            Set<String> candidateTables = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            Set<String> objNames = new LinkedHashSet<>();
            for (String t : List.of("test_parent", "test_all_type", "test_log", "test_extra", "test_mysql_tab")) {
                objNames.add(t);
                candidateTables.add(t);
            }

            List<String> statements = walkDialectScript(fc, profile.sqlModeTag(), script);
            for (String st0 : statements) {
                String sql = stripLeadingComments(st0).trim();
                Matcher m = OBJ_NAME_RE.matcher(sql);
                if (m.find()) objNames.add(unquote(m.group(2)));
                Matcher tm = CREATE_TABLE_RE.matcher(sql);
                if (tm.find()) candidateTables.add(unquote(tm.group(1)));
            }
            objNames.addAll(candidateTables);
            if (!pgSchemaIsolated) cleanupObjectsQuietly(conn, cleanupCfg, objNames, schemaNow);
            if (profile.sqlModeTag() != null) setGbaseMode(conn, "gbase");

            int failedDdl = 0, okCount = 0;
            for (String sql0 : statements) {
                String sql = stripLeadingComments(sql0).trim();
                if (sql.isEmpty()) continue;
                try {
                    execFixtureStatement(conn, sql);
                    okCount++;
                } catch (Exception e) {
                    failedDdl++;
                    if (failedDdl <= 14) {
                        System.out.println("[FIXTURE-ERR][" + profile.id() + "] " + abbrev(e.getMessage(), 180) + " | SQL=" + abbrev(sql, 180));
                    }
                }
            }
            if (profile.sqlModeTag() != null) setGbaseMode(conn, profile.sqlModeTag());

            List<String> actualTables = new ArrayList<>();
            Set<String> candidateLower = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (String c : candidateTables) candidateLower.add(unquote(c));
            try (ResultSet trs = conn.getMetaData().getTables(
                    jdbcCatalogForMeta(source, conn, sourceDb), jdbcSchemaForMeta(source, schemaNow), "%", new String[]{"TABLE"})) {
                while (trs.next()) {
                    String tn = trs.getString("TABLE_NAME");
                    if (tn != null && tn.toLowerCase(Locale.ROOT).startsWith("test_") && candidateLower.contains(tn)) {
                        if (actualTables.stream().noneMatch(x -> x.equalsIgnoreCase(tn))) actualTables.add(tn);
                    }
                }
            } catch (Exception e) {
                System.out.println("[FIXTURE] getTables probe fallback: " + e.getMessage());
            }
            for (String candRaw : candidateTables) {
                String cand = unquote(candRaw);
                if (!cand.toLowerCase(Locale.ROOT).startsWith("test_")) continue;
                if (actualTables.stream().anyMatch(x -> x.equalsIgnoreCase(cand))) continue;
                String found = probeTableName(conn, cleanupCfg, cand);
                if (found != null && actualTables.stream().noneMatch(x -> x.equals(found))) actualTables.add(found);
            }
            actualTables.sort(String.CASE_INSENSITIVE_ORDER);
            boolean hasAllType = actualTables.stream().anyMatch(t -> t.equalsIgnoreCase("test_all_type"));
            if (!hasAllType) {
                throw new IllegalStateException("Source fixture missing test_all_type: tables=" + actualTables
                        + " okStmt=" + okCount + " failedStmt=" + failedDdl);
            }

            MetadataRepository repo = PlatformResolvers.get().metadata(source);
            List<TableSnap> snaps = new ArrayList<>();
            for (String t : actualTables) {
                List<ColumnsInfo> cols = loadSourceColumns(repo, conn, t);
                Set<String> pks = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                try { pks.addAll(repo.getPrimaryKeyColumns(conn, t)); } catch (Exception ignored) {}
                List<ColSnap> colSnaps = new ArrayList<>();
                int ord = 0;
                for (ColumnsInfo c : cols) {
                    ord++;
                    colSnaps.add(new ColSnap(c.getColName(), c.getColType(), 0, c.getColLength(), c.isIsNullable(),
                            c.getColDef(), c.isIsAutoincrement(), GeneratedColumnPolicy.isGeneratedColumn(c), pks.contains(c.getColName()), ord));
                }
                snaps.add(new TableSnap(t, colSnaps));
            }


            Set<String> cleanupNames = new LinkedHashSet<>();
            for (String n : objNames) cleanupNames.add(n);
            for (String t : actualTables) cleanupNames.add(t);
            for (String t : List.of("test_parent", "test_all_type", "test_log", "test_extra", "test_mysql_tab")) {
                cleanupNames.add(t); cleanupNames.add(t.toUpperCase(Locale.ROOT));
            }
            return new Fixture(snaps, cleanupNames, schemaNow);
        }
    }

    private static String jdbcCatalogForMeta(Connect c, Connection conn, String fallback) throws SQLException {
        if ("SQLITE".equalsIgnoreCase(c.getDbtype())) return null;
        if ("MYSQL".equalsIgnoreCase(c.getDbtype()) || "POSTGRESQL".equalsIgnoreCase(c.getDbtype())
                || "KINGBASE".equalsIgnoreCase(c.getDbtype()) || "OPENGAUSS".equalsIgnoreCase(c.getDbtype())
                || "GBASE 8C".equalsIgnoreCase(c.getDbtype())) return conn.getCatalog();
        return null;
    }

    private static String jdbcSchemaForMeta(Connect c, String fallback) {
        if (c == null || c.getDbtype() == null) return fallback;
        String dt = c.getDbtype().toUpperCase(Locale.ROOT);
        if (dt.equals("ORACLE") || dt.equals("DAMENG") || dt.equals("DB2")) {
            return fallback != null ? fallback.toUpperCase(Locale.ROOT) : null;
        }
        DatabasePlatform p = PlatformResolvers.get().requirePlatform(c);
        if (p.catalogModel() == DatabasePlatform.CatalogModel.SCHEMA) return fallback;
        if (p.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA) {
            return fallback != null && !fallback.isBlank() ? fallback : "public";
        }
        return null;
    }

    private static List<String> walkDialectScript(Connect connect, String preferredMode, String script) {
        List<String> out = new ArrayList<>();
        com.dbboys.core.DatabasePlatformResolver resolver = PlatformResolvers.get();
        com.dbboys.core.SqlParser initialParser = com.dbboys.core.SqlParserSelector.resolve(resolver, connect, preferredMode);
        SqlWalkerState state = new SqlWalkerState();
        state.parser = initialParser;
        try {
            com.dbboys.infra.util.SqlParserUtil.forEachSegment(script, () -> false, segment -> {
                String chunk = segment.getText();
                while (chunk != null && !chunk.isBlank()) {
                    state.sql = state.parser.modifySql(state.sql, chunk);
                    if (!Boolean.TRUE.equals(state.sql.getSqlEnd())) break;
                    String stmt = state.sql.getSqlstr();
                    if (com.dbboys.infra.util.SqlParserUtil.isExecutableStatement(stmt)) {
                        String s = stmt.trim();
                        out.add(s);
                        String switched = com.dbboys.dialect.common.InformixFamilySqlParser.detectGbaseSqlmodeChange(s);
                        if (switched != null && !switched.equalsIgnoreCase(state.activeMode)) {
                            state.activeMode = switched;
                            state.parser = com.dbboys.core.SqlParserSelector.resolve(resolver, connect, switched);
                        }
                    }
                    chunk = state.sql.getSqlRemainder();
                    state.sql = new com.dbboys.model.Sql();
                }
                return true;
            });
            String rem = state.sql.getSqlstr();
            if (com.dbboys.infra.util.SqlParserUtil.isExecutableStatement(rem)) out.add(rem.trim());
        } catch (Exception e) {
            throw new RuntimeException("Failed to walk fixture script", e);
        }
        return splitResidualSimpleMultiCommands(out);
    }

    /**
     * 对 walkDialectScript 偶发把多条简单 DDL 合并成一条的情况（如 CREATE TYPE ...; -- 注释\\nCREATE DOMAIN ...）
     * 在顶层分号处二次切分；PL/SQL 块（过程/函数/包/触发器/BEGIN）不进入此切分，避免拆坏过程体。
     */
    private static List<String> splitResidualSimpleMultiCommands(List<String> stmts) {
        List<String> result = new ArrayList<>();
        for (String st : stmts) {
            if (st == null || st.isBlank()) continue;
            String cleanLead = stripLeadingComments(st).trim();
            if (!cleanLead.matches("(?is)^(?:(?:CREATE\\s+(?:OR\\s+REPLACE\\s+)?(?:PROCEDURE|FUNCTION|PACKAGE|TRIGGER|TYPE\\s+BODY)\\b)|BEGIN\\b|DECLARE\\b).*$")
                    && st.indexOf(';') >= 0) {
                List<String> parts = splitTopLevelSemicolons(st);
                if (parts.size() > 1) {
                    for (String p : parts) {
                        String ps = p.trim();
                        if (!ps.isEmpty() && com.dbboys.infra.util.SqlParserUtil.isExecutableStatement(ps)) result.add(ps);
                    }
                    continue;
                }
            }
            result.add(st);
        }
        return result;
    }

    private static List<String> splitTopLevelSemicolons(String s) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        String dollarTag = null;
        int blockDepth = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (dollarTag != null) {
                if (s.startsWith(dollarTag, i)) { i += dollarTag.length() - 1; dollarTag = null; }
                continue;
            }
            if (blockDepth > 0) {
                if (ch == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') { blockDepth++; i++; }
                else if (ch == '*' && i + 1 < s.length() && s.charAt(i + 1) == '/') { blockDepth--; i++; }
                continue;
            }
            if (ch == '-' && i + 1 < s.length() && s.charAt(i + 1) == '-') {
                int nl = s.indexOf('\n', i + 2);
                i = nl < 0 ? s.length() - 1 : nl;
                continue;
            }
            if (ch == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') { blockDepth = 1; i++; continue; }
            if (ch == '\'' || ch == '"' || ch == '`') {
                char q = ch;
                i++;
                while (i < s.length()) {
                    if (s.charAt(i) == q) {
                        if (i + 1 < s.length() && s.charAt(i + 1) == q) i += 2;
                        else break;
                    } else if (q != '"' && s.charAt(i) == '\\' && i + 1 < s.length()) i += 2;
                    else i++;
                }
                continue;
            }
            if (ch == '$') {
                int j = i + 1;
                while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
                if (j < s.length() && s.charAt(j) == '$') { dollarTag = s.substring(i, j + 1); i = j; }
                continue;
            }
            if (ch == ';') { parts.add(s.substring(start, i)); start = i + 1; }
        }
        parts.add(s.substring(start));
        return parts;
    }

    private static void cleanupRunSchemas() {
        Set<String> done = new TreeSet<>();
        ConnectionServiceImpl cs = new ConnectionServiceImpl();
        for (Profile p : PROFILES) {
            try {
                DatabasePlatform platform = PlatformResolvers.get().requirePlatform(p.base());
                if (platform.catalogModel() != DatabasePlatform.CatalogModel.DATABASE_SCHEMA) continue;
                String key = String.valueOf(p.base().getIp()) + "|" + p.base().getPort() + "|" + p.base().getCatalog();
                if (!done.add(key)) continue;
                Connect c = new Connect(p.base());
                c.setSessionCatalog("public");
                try (Connection conn = cs.getConnectionWithSessionInit(c); Statement st = conn.createStatement()) {
                    st.execute("DROP SCHEMA IF EXISTS \"" + PG_MATRIX_SCHEMA + "\" CASCADE");
                }
            } catch (Exception e) {
                System.out.println("[SCHEMA-CLEANUP-SKIP] " + p.id() + ": " + e.getMessage());
            }
        }
    }

    private static final class SqlWalkerState {
        com.dbboys.model.Sql sql = new com.dbboys.model.Sql();
        com.dbboys.core.SqlParser parser;
        String activeMode;
    }

    private static void execFixtureStatement(Connection conn, String raw) throws SQLException {
        String sql = raw.trim();
        while (sql.endsWith("/")) {
            sql = sql.substring(0, sql.length() - 1).stripTrailing();
        }
        String cleaned = stripLeadingComments(sql).trim();
        if (cleaned.isEmpty()) return;
        SQLException firstErr = null;
        try (Statement st = conn.createStatement()) {
            st.execute(cleaned);
            return;
        } catch (SQLException e) {
            firstErr = e;
        }
        if (cleaned.endsWith(";")) {
            String noSemi = cleaned.substring(0, cleaned.length() - 1).stripTrailing();
            try (Statement st = conn.createStatement()) {
                st.execute(noSemi);
                return;
            } catch (SQLException ignored) {}
        }
        throw firstErr;
    }

    private static String probeTableName(Connection conn, Connect cfg, String cand) {
        String[] tries = {cand, cand.toUpperCase(Locale.ROOT), cand.toLowerCase(Locale.ROOT)};
        for (String t : tries) {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + t)) {
                return t;
            } catch (Exception ignored) {}
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(
                    "SELECT COUNT(*) FROM " + SqlIdentifierUtil.quoteIdentifier(cfg, t))) {
                return t;
            } catch (Exception ignored) {}
        }
        return null;
    }

    private static List<ColumnsInfo> loadSourceColumns(MetadataRepository repo, Connection conn, String table) throws SQLException {
        List<ColumnsInfo> cols = repo.getColumns(conn, table);
        if (cols == null || cols.isEmpty()) cols = repo.getColumns(conn, table.toUpperCase(Locale.ROOT));
        if (cols == null || cols.isEmpty()) cols = repo.getColumns(conn, table.toLowerCase(Locale.ROOT));
        return cols == null ? List.of() : cols;
    }

    private static void insertExtraRows(Connection conn, Connect cfg, TableSnap table) {
        List<String> names = new ArrayList<>();
        List<Integer> types = new ArrayList<>();
        for (ColSnap c : table.cols()) {
            if (c.auto() || c.generated()) continue;
            if (!c.nullable() && c.def() != null && !c.def().isBlank()) continue;
            if (c.pk() || c.name().equalsIgnoreCase("parent_id")) continue; // avoid PK collisions and keep FK NULL
            names.add(c.name());
            types.add(c.sqlType() == 0 ? guessJdbcType(c.typeName()) : c.sqlType());
        }
        if (names.isEmpty()) return;
        StringBuilder qcols = new StringBuilder(), marks = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) { qcols.append(","); marks.append(","); }
            qcols.append(SqlIdentifierUtil.quoteIdentifier(cfg, names.get(i)));
            marks.append("?");
        }
        String insertSql = "INSERT INTO " + SqlIdentifierUtil.quoteIdentifier(cfg, table.name()) + " (" + qcols + ") VALUES (" + marks + ")";
        int inserted = 0;
        try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
            for (int r = 1; r <= 2; r++) {
                ps.clearParameters();
                for (int i = 0; i < names.size(); i++) setSampleValue(ps, i + 1, types.get(i), r);
                try { ps.executeUpdate(); inserted++; } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        if (inserted > 0) System.out.println("[FIXTURE] extra rows inserted into " + table.name() + ": " + inserted);
    }

    private static void setSampleValue(PreparedStatement ps, int idx, int jdbcType, int row) throws SQLException {
        switch (jdbcType) {
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER -> ps.setInt(idx, 10 + row);
            case Types.BIGINT -> ps.setLong(idx, 1000L + row);
            case Types.DECIMAL, Types.NUMERIC -> ps.setBigDecimal(idx, new BigDecimal("12.50"));
            case Types.FLOAT, Types.DOUBLE, Types.REAL -> ps.setDouble(idx, 1.25d);
            case Types.BOOLEAN, Types.BIT -> ps.setBoolean(idx, row == 1);
            case Types.DATE -> ps.setDate(idx, java.sql.Date.valueOf("2024-05-20"));
            case Types.TIME, Types.TIME_WITH_TIMEZONE -> ps.setTime(idx, Time.valueOf("10:20:30"));
            case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> ps.setTimestamp(idx, Timestamp.valueOf("2024-05-20 10:20:30"));
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY -> ps.setBytes(idx, new byte[]{1, 2, 3});
            case Types.BLOB -> ps.setBytes(idx, new byte[]{4, 5, 6});
            default -> ps.setString(idx, "s" + row + "v");
        }
    }

    private static int guessJdbcType(String t) {
        String u = t == null ? "" : t.toUpperCase(Locale.ROOT);
        if (u.contains("BIGINT")) return Types.BIGINT;
        if (u.contains("INT") || u.contains("NUMBER") && !u.contains(",")) return Types.INTEGER;
        if (u.contains("DEC") || u.contains("NUM") || u.contains("MONEY")) return Types.DECIMAL;
        if (u.contains("FLOAT") || u.contains("DOUBLE") || u.contains("REAL")) return Types.DOUBLE;
        if (u.contains("BOOL")) return Types.BOOLEAN;
        if (u.contains("TIMESTAMP") || u.contains("DATETIME")) return Types.TIMESTAMP;
        if (u.contains("DATE")) return Types.DATE;
        if (u.contains("BLOB")) return Types.BLOB;
        if (u.contains("CLOB")) return Types.CLOB;
        if (u.contains("BINARY") || u.contains("RAW") || u.contains("BYTE")) return Types.VARBINARY;
        return Types.VARCHAR;
    }

    private static String unquotedSafe(String n) { return n.replace("\"", ""); }
    private static String plainJoin(List<String> list) { StringBuilder s = new StringBuilder(); for (int i=0;i<list.size();i++){if(i>0)s.append(",");s.append(unquotedSafe(list.get(i)));} return s.toString(); }
    private static String plainMarks(int n) { StringBuilder s = new StringBuilder(); for (int i=0;i<n;i++){if(i>0)s.append(",");s.append("?");} return s.toString(); }
    private static String quoteIdent(Connect c, String id) { return id; }

    private static void verifyTarget(Connect source, Connect target, Fixture fixture,
                                     String targetDb, String targetSchema,
                                     String sourceDb, StringBuilder verifyLog,
                                     TolerancePlan tol) throws Exception {
        Connect ts = new Connect(target);
        DatabasePlatform tp = PlatformResolvers.get().requirePlatform(ts);
        switch (tp.catalogModel()) {
            case DATABASE -> { if (targetDb != null) ts.setSessionCatalog(targetDb); }
            case SCHEMA -> { if (targetSchema != null) ts.setSessionCatalog(targetSchema); }
            case DATABASE_SCHEMA -> {
                if (targetDb != null) ts.setCatalog(targetDb);
                if (targetSchema != null) ts.setSessionCatalog(targetSchema);
            }
        }
        if (target.getDbtype().equalsIgnoreCase("GBASE 8S")) {
            ts.setSessionCatalog("gbasedb");
            ts.setCatalog("gbasedb");
        }
        MetadataRepository tRepo = PlatformResolvers.get().metadata(target);
        try (Connection tconn = new ConnectionServiceImpl().getConnectionWithSessionInit(ts)) {
            tconn.setAutoCommit(true);
            if (target.getDbtype().equalsIgnoreCase("GBASE 8S")) setGbaseMode(tconn, target.getSqlmode() != null && target.getSqlmode().contains("mysql") ? "mysql" : target.getSqlmode() != null && target.getSqlmode().contains("oracle") ? "oracle" : "gbase");
            boolean gbase8cMysqlMode = false;
            if ("GBASE 8C".equalsIgnoreCase(target.getDbtype()) && targetDb != null) {
                try {
                    if (PlatformResolvers.get().sqlexe(ts) instanceof com.dbboys.core.SqlModeCapability cap) {
                        String m = cap.sqlModeOfDatabase(tconn, targetDb);
                        gbase8cMysqlMode = m != null && m.toLowerCase(Locale.ROOT).contains("mysql");
                    }
                } catch (Exception ignored) {}
            }
            Set<String> bModeNotNullCols = new HashSet<>();
            if (gbase8cMysqlMode && targetSchema != null) {
                // B 模式 NOT NULL 存为 *_not_null CHECK 约束，JDBC getColumns 的 IS_NULLABLE 恒报 YES；information_schema 准确
                try (PreparedStatement ps = tconn.prepareStatement(
                        "SELECT column_name FROM information_schema.columns WHERE lower(table_schema)=lower(?) AND is_nullable='NO'")) {
                    ps.setString(1, targetSchema);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) bModeNotNullCols.add(rs.getString(1).toLowerCase(Locale.ROOT));
                    }
                } catch (Exception e) {
                    System.out.println("[verify] B mode information_schema not-null probe skipped: " + e.getMessage());
                }
            }

            int checkedTables = 0, skippedTables = 0;
            for (TableSnap srcTable : fixture.tables()) {
                String srcName = srcTable.name();
                if (tol.isIgnoredTable(srcName)) {
                    skippedTables++;
                    verifyLog.append("[skipTbl:").append(srcName).append(']');
                    continue;
                }
                // row count source via source session
                long srcRows = queryCount(source, srcTable.name(), sourceDb, fixture.schemaName());
                long tgtRows = queryCountOnConn(tconn, target, srcName, targetDb, targetSchema);
                if (srcRows != tgtRows) {
                    throw new AssertionError("Row count mismatch for " + srcName + ": src=" + srcRows + " tgt=" + tgtRows);
                }

                List<ColumnsInfo> tCols = loadTargetColumns(tRepo, tconn, srcName);
                if (tCols == null || tCols.isEmpty()) {
                    if (tol.hasPreservedForTable(srcName)) {
                        skippedTables++;
                        verifyLog.append("[skipNoColsTbl:").append(srcName).append(']');
                        continue;
                    }
                    throw new AssertionError("Target getColumns returned empty for " + srcName);
                }
                for (ColSnap sc : srcTable.cols()) {
                    if (sc.generated() || tol.isPreserved(srcName, sc.name())) continue;
                    ColumnsInfo tc = findCol(tCols, sc.name());
                    if (tc == null) {
                        throw new AssertionError("Missing target column " + sc.name() + " in " + srcName + " (target cols=" + namesOf(tCols) + ")");
                    }
                    boolean targetNullable = gbase8cMysqlMode
                            ? !bModeNotNullCols.contains(sc.name().toLowerCase(Locale.ROOT))
                            : tc.isIsNullable();
                    if (!sc.nullable() && targetNullable && !tc.isIsPK()) {
                        throw new AssertionError("NOT NULL lost on " + srcName + "." + sc.name());
                    }
                    if (sc.def() != null && !sc.def().isBlank() && !sc.auto()
                            && shouldExpectDefaultPreserved(sc.def(), sc.typeName() + " " + tc.getColType())
                            && (tc.getColDef() == null || tc.getColDef().isBlank()) && !tc.isIsAutoincrement()) {
                        throw new AssertionError("Default lost on " + srcName + "." + sc.name() + " srcDef=" + sc.def());
                    }
                }

                compareData(source, tconn, target, srcTable, tCols, sourceDb, fixture.schemaName(), targetDb, targetSchema, tol);
                checkedTables++;
            }

            TableSnap main = fixture.tables().stream()
                    .filter(t -> t.name().equalsIgnoreCase("test_all_type") && !tol.isIgnoredTable(t.name())).findFirst()
                    .orElse(fixture.tables().stream().filter(t -> !tol.isIgnoredTable(t.name())).findFirst().orElse(null));
            if (main != null) {
                checkTargetDefaultsAndNotNull(tconn, target, main, loadTargetColumns(tRepo, tconn, main.name()), tol, gbase8cMysqlMode);
            }
            if (checkedTables + skippedTables != fixture.tables().size()) {
                throw new AssertionError("Verified table accounting mismatch: checked=" + checkedTables
                        + " skipped=" + skippedTables + " fixtureTables=" + fixture.tables().size());
            }
            verifyLog.append("checkedTables=").append(checkedTables).append(' ').append("all-ok");
        }
    }

    private static boolean shouldExpectDefaultPreserved(String def, String typeName) {
        String d = def.trim();
        if (d.isEmpty()) return false;
        String tn = typeName == null ? "" : typeName.toUpperCase(Locale.ROOT);
        if (tn.contains("BLOB") || tn.equals("BYTE") || tn.contains("TEXT") || tn.contains("CLOB")) return false;
        if (d.contains("0x")) return false;
        if (tn.contains("TEXT") && d.matches("(?i)^CURRENT_(DATE|TIMESTAMP)$")) return false;
        if (d.toUpperCase(Locale.ROOT).startsWith("ARRAY")) return false;
        if (d.contains("::")) return false;
        if (d.matches("(?i)^[A-Z_][A-Z0-9_]*\\s*\\(.*\\)$")
                && !d.matches("(?i)^(CURDATE|CURTIME|NOW|DATE|TIME|DATETIME|UUID_SHORT)\\s*\\(.*\\)$")
                && !d.matches("(?i)^CURRENT_(TIMESTAMP|DATE|TIME)\\s*\\(.*\\)$")) {
            return false;
        }
        if (d.matches("(?i)^CURRENT[ _]TIME$")) return false;
        return true;
    }

    private static ColumnsInfo findCol(List<ColumnsInfo> cols, String name) {
        for (ColumnsInfo c : cols) if (c.getColName() != null && c.getColName().equalsIgnoreCase(name)) return c;
        return null;
    }

    private static String namesOf(List<ColumnsInfo> cols) {
        StringBuilder sb = new StringBuilder();
        for (ColumnsInfo c : cols) { if (sb.length() > 0) sb.append(","); sb.append(c.getColName()); }
        return sb.toString();
    }

    private static List<ColumnsInfo> loadTargetColumns(MetadataRepository repo, Connection conn, String table) throws SQLException {
        List<ColumnsInfo> cols = repo.getColumns(conn, table);
        if (cols == null || cols.isEmpty()) cols = repo.getColumns(conn, table.toUpperCase(Locale.ROOT));
        if (cols == null || cols.isEmpty()) cols = repo.getColumns(conn, table.toLowerCase(Locale.ROOT));
        return cols;
    }

    private static long queryCount(Connect source, String table, String db, String schema) throws Exception {
        Connect fc = new Connect(source);
        if ("GBASE 8S".equalsIgnoreCase(source.getDbtype())) {
            fc.setCatalog("gbasedb");
            fc.setSessionCatalog("gbasedb");
        } else {
            fc.setCatalog(db);
            fc.setSessionCatalog(schema != null ? schema : db);
        }
        if ("SQLITE".equalsIgnoreCase(source.getDbtype())) { fc.setCatalog(null); fc.setSessionCatalog(null); }
        try (Connection c = new ConnectionServiceImpl().getConnectionWithSessionInit(fc)) {
            if ("GBASE 8S".equalsIgnoreCase(source.getDbtype())) setGbaseMode(c, source.getSqlmode() != null && source.getSqlmode().contains("mysql") ? "mysql" : source.getSqlmode() != null && source.getSqlmode().contains("oracle") ? "oracle" : "gbase");
            return queryCountOnConn(c, fc, table, db, schema);
        }
    }

    private static long queryCountOnConn(Connection c, Connect cfg, String table, String db, String schema) throws Exception {
        String ref = resolveTableRef(c, cfg, table);
        String q = "SELECT COUNT(*) FROM " + ref;
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(q)) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    private static String resolveTableRef(Connection c, Connect cfg, String table) {
        String[] candidates = {
                table,
                SqlIdentifierUtil.quoteIdentifier(cfg, table),
                SqlIdentifierUtil.quoteIdentifier(cfg, table.toUpperCase(Locale.ROOT)),
                SqlIdentifierUtil.quoteIdentifier(cfg, table.toLowerCase(Locale.ROOT)),
                table.toUpperCase(Locale.ROOT)
        };
        Exception last = null;
        for (String ref : candidates) {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + ref)) {
                rs.next();
                return ref;
            } catch (Exception e) {
                last = e;
            }
        }
        return SqlIdentifierUtil.quoteIdentifier(cfg, table);
    }

    private static void compareData(Connect source, Connection tconn, Connect target, TableSnap srcTable,
                                    List<ColumnsInfo> tCols, String sourceDb, String sourceSchema,
                                    String targetDb, String targetSchema, TolerancePlan tol) throws Exception {
        List<ColSnap> cols = new ArrayList<>();
        List<String> tActualNames = new ArrayList<>();
        for (ColSnap sc : srcTable.cols()) {
            if (sc.generated() || tol.isPreserved(srcTable.name(), sc.name())) continue;
            ColumnsInfo tc = findCol(tCols, sc.name());
            if (tc != null) {
                cols.add(sc);
                tActualNames.add(tc.getColName());
            }
        }
        if (cols.isEmpty()) return;
        // Oracle LONG / LONG RAW 流列必须按 SELECT 顺序优先读取，避免后续列读取导致流关闭
        Comparator<ColSnap> longFirst = Comparator.comparingInt(c -> {
            String tn = c.typeName() == null ? "" : c.typeName().toUpperCase(Locale.ROOT).trim();
            return tn.equals("LONG") || tn.startsWith("LONG RAW") ? 0 : 1;
        });
        List<ColSnap> ordered = new ArrayList<>(cols);
        ordered.sort(longFirst);
        List<String> orderedTNames = new ArrayList<>();
        for (ColSnap c : ordered) {
            for (int i = 0; i < cols.size(); i++) {
                if (cols.get(i) == c) { orderedTNames.add(tActualNames.get(i)); break; }
            }
        }
        cols = ordered;
        tActualNames = orderedTNames;

        Connect sc = new Connect(source);
        sc.setCatalog(sourceDb); sc.setSessionCatalog(sourceSchema != null ? sourceSchema : sourceDb);
        if ("GBASE 8S".equalsIgnoreCase(source.getDbtype())) { sc.setCatalog("gbasedb"); sc.setSessionCatalog("gbasedb"); }
        if ("SQLITE".equalsIgnoreCase(source.getDbtype())) { sc.setCatalog(null); sc.setSessionCatalog(null); }
        StringBuilder tsql = new StringBuilder("SELECT ");
        for (int i = 0; i < tActualNames.size(); i++) { if (i > 0) tsql.append(","); tsql.append(SqlIdentifierUtil.quoteIdentifier(target, tActualNames.get(i))); }
        tsql.append(" FROM ").append(resolveTableRef(tconn, target, srcTable.name()));
        String tgtSql = tsql.toString();
        int[] tgtScales = selectScales(tconn, tgtSql, tActualNames.size());

        List<List<String>> srcRows = new ArrayList<>();
        List<List<String>> tgtRows = new ArrayList<>();
        int[] tsCaps;
        try (Connection sconn = new ConnectionServiceImpl().getConnectionWithSessionInit(sc)) {
            if ("GBASE 8S".equalsIgnoreCase(source.getDbtype())) setGbaseMode(sconn, source.getSqlmode() != null && source.getSqlmode().contains("mysql") ? "mysql" : source.getSqlmode() != null && source.getSqlmode().contains("oracle") ? "oracle" : "gbase");
            StringBuilder sql = new StringBuilder("SELECT ");
            for (int i = 0; i < cols.size(); i++) { if (i > 0) sql.append(","); sql.append(SqlIdentifierUtil.quoteIdentifier(sc, cols.get(i).name())); }
            sql.append(" FROM ").append(resolveTableRef(sconn, sc, srcTable.name()));
            String srcSql = sql.toString();
            tsCaps = minScales(selectScales(sconn, srcSql, cols.size()), tgtScales);
            try (Statement st = sconn.createStatement(); ResultSet rs = st.executeQuery(srcSql)) {
                while (rs.next()) srcRows.add(rowValues(rs, cols, tsCaps));
            }
        }
        try (Statement st = tconn.createStatement(); ResultSet rs = st.executeQuery(tgtSql)) {
            while (rs.next()) tgtRows.add(rowValues(rs, cols, tsCaps));
        }
        if (!rowsMatch(srcRows, tgtRows)) {
            String diff = firstDiff(bagOf(srcRows), bagOf(tgtRows));
            StringBuilder colDiffs = new StringBuilder();
            int badCols = 0;
            for (int c = 0; c < cols.size(); c++) {
                Map<String, Integer> sb = new HashMap<>();
                Map<String, Integer> tb = new HashMap<>();
                for (List<String> r : srcRows) sb.merge(r.get(c), 1, Integer::sum);
                for (List<String> r : tgtRows) tb.merge(r.get(c), 1, Integer::sum);
                if (sb.equals(tb)) continue;
                if (badCols++ < 10) {
                    String sv = null, tv = null;
                    for (var e : sb.entrySet()) if (!Objects.equals(e.getValue(), tb.get(e.getKey()))) { sv = e.getKey(); break; }
                    for (var e : tb.entrySet()) if (!Objects.equals(e.getValue(), sb.get(e.getKey()))) { tv = e.getKey(); break; }
                    if (colDiffs.length() > 0) colDiffs.append(" ;; ");
                    colDiffs.append(cols.get(c).name()).append('[').append(cols.get(c).typeName()).append(']')
                            .append(" src=").append(abbrev(sv, 80)).append(" tgt=").append(abbrev(tv, 80));
                }
            }
            throw new AssertionError("Data mismatch on " + srcTable.name() + " (cols=" + cols.size()
                    + " badCols=" + badCols + "): " + colDiffs + " | rawDiff=" + abbrev(diff, 300));
        }
    }

    private static Map<String, Integer> bagOf(List<List<String>> rows) {
        Map<String, Integer> bag = new HashMap<>();
        for (List<String> r : rows) bag.merge(String.join("\u0001", r), 1, Integer::sum);
        return bag;
    }

    private static boolean rowsMatch(List<List<String>> src, List<List<String>> tgt) {
        if (src.size() != tgt.size()) return false;
        if (bagOf(src).equals(bagOf(tgt))) return true;
        boolean[] used = new boolean[tgt.size()];
        for (List<String> s : src) {
            int found = -1;
            for (int j = 0; j < tgt.size(); j++) {
                if (!used[j] && rowsCompatible(s, tgt.get(j))) { found = j; break; }
            }
            if (found < 0) return false;
            used[found] = true;
        }
        return true;
    }

    private static boolean rowsCompatible(List<String> a, List<String> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            String x = a.get(i), y = b.get(i);
            if (Objects.equals(x, y)) continue;
            if (x.startsWith("@e:") && y.startsWith("@e:")) {
                try {
                    if (Math.abs(Long.parseLong(x.substring(3)) - Long.parseLong(y.substring(3))) <= 1500L) continue;
                } catch (NumberFormatException ignored) {}
            }
            if (x.startsWith("@t:") && y.startsWith("@t:")) {
                try {
                    if (Math.abs(java.time.LocalTime.parse(x.substring(3)).toSecondOfDay()
                            - java.time.LocalTime.parse(y.substring(3)).toSecondOfDay()) <= 2) continue;
                } catch (Exception ignored) {}
            }
            return false;
        }
        return true;
    }

    private static List<String> rowValues(ResultSet rs, List<ColSnap> cols, int[] tsCaps) throws SQLException {
        List<String> out = new ArrayList<>(cols.size());
        for (int i = 0; i < cols.size(); i++) {
            String t = cols.get(i).typeName() == null ? "" : cols.get(i).typeName().toUpperCase(Locale.ROOT);
            Object raw = rs.getObject(i + 1);
            if (raw == null || rs.wasNull()) {
                out.add("<NULL>");
                continue;
            }
            if (t.equals("YEAR") || t.startsWith("YEAR(")) {
                int y = rs.getInt(i + 1);
                out.add(rs.wasNull() ? "<NULL>" : String.valueOf(y));
                continue;
            }
            if (t.contains("TIMESTAMP") || t.contains("DATETIME")) {
                Timestamp ts = rs.getTimestamp(i + 1);
                int cap = tsCaps != null && i < tsCaps.length ? tsCaps[i] : 5;
                out.add(ts == null ? "<NULL>" : formatTsNanoTag(ts, cap));
                continue;
            }
            if (t.contains("TIMESTAMP") || t.contains("DATETIME") || t.equals("DATE") || t.startsWith("DATE")) {
                Long ms = temporalMillis(rs, i + 1, raw);
                out.add(ms == null ? "<NULL>" : "@e:" + ms);
                continue;
            }
            if (t.startsWith("TIME") && !t.contains("STAMP")) {
                String ts = canonicalTimeString(rs, i + 1, raw);
                out.add(ts == null ? "<NULL>" : "@t:" + ts);
                continue;
            }
            out.add(normVal(raw, cols.get(i)));
        }
        return out;
    }

    private static String canonicalTimeString(ResultSet rs, int idx, Object raw) throws SQLException {
        String s = raw.toString();
        if (s != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d{1,2}:\\d{2}(?::\\d{2})?)").matcher(s);
            if (m.find()) {
                String t = m.group(1);
                String[] parts = t.split(":");
                int h = Integer.parseInt(parts[0]);
                if (h >= 24) h = h % 24;
                return String.format(Locale.ROOT, "%02d:%s:%s", h, parts[1],
                        parts.length > 2 ? parts[2] : "00");
            }
        }
        Time tm = rs.getTime(idx);
        if (tm != null) {
            String t = tm.toLocalTime().toString();
            return t.length() >= 8 ? t.substring(0, 8) : t + ":00".substring(0, 8 - t.length());
        }
        return null;
    }

    private static int[] selectScales(Connection conn, String selectSql, int expected) {
        int[] out = new int[expected];
        java.util.Arrays.fill(out, -1);
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(selectSql + " WHERE 1=0")) {
            ResultSetMetaData md = rs.getMetaData();
            for (int i = 0; i < expected && i < md.getColumnCount(); i++) {
                int s = md.getScale(i + 1);
                out[i] = s >= 0 && s <= 9 ? s : -1;
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static int[] minScales(int[] a, int[] b) {
        int n = Math.max(a.length, b.length);
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            int sa = i < a.length ? a[i] : -1;
            int sb = i < b.length ? b[i] : -1;
            out[i] = (sa < 0 || sb < 0) ? Math.max(sa, sb) : Math.min(sa, sb);
        }
        return out;
    }

    /** 时间小数秒取 min(共同精度, 5) 位并直接截断（超过五位取前五位，不四舍五入），输出统一纳秒时间戳标签。 */
    private static String formatTsNanoTag(Timestamp ts, int scale) {
        java.time.LocalDateTime ldt = ts.toLocalDateTime();
        int sc = scale >= 0 && scale <= 5 ? scale : 5;
        if (sc < 9) {
            long factor = 1L;
            for (int i = 0; i < 9 - sc; i++) factor *= 10L;
            ldt = ldt.withNano((int) ((ldt.getNano() / factor) * factor));
        }
        long totalNanos = ldt.toEpochSecond(java.time.ZoneOffset.UTC) * 1_000_000_000L + ldt.getNano();
        return "@ts:" + totalNanos;
    }

    private static Long temporalMillis(ResultSet rs, int idx, Object raw) throws SQLException {
        if (raw instanceof Timestamp ts) return ts.getTime();
        if (raw != null) {
            String s = raw.toString().trim();
            try {
                if (s.matches("\\d{12,}")) return Long.parseLong(s);
                if (s.length() == 10 && s.charAt(4) == '-') {
                    return Timestamp.valueOf(java.time.LocalDate.parse(s).atStartOfDay()).getTime();
                }
                java.time.LocalDateTime ldt = java.time.LocalDateTime.parse(s.replace(' ', 'T').replace("Z", ""));
                return Timestamp.valueOf(ldt).getTime();
            } catch (Exception ignored) {}
        }
        Timestamp ts = rs.getTimestamp(idx);
        return ts != null ? ts.getTime() : null;
    }

    private static String firstDiff(Map<String, Integer> a, Map<String, Integer> b) {
        StringBuilder sb = new StringBuilder();
        for (var e : a.entrySet()) {
            if (!Objects.equals(e.getValue(), b.get(e.getKey()))) {
                sb.append("src-only=").append(abbrev(e.getKey(), 300)).append(" (cnt ").append(e.getValue()).append(")");
                break;
            }
        }
        int shown = 0;
        for (var e : b.entrySet()) {
            if (!Objects.equals(e.getValue(), a.get(e.getKey()))) {
                sb.append(shown == 0 ? " || tgt-only=" : ", ").append(abbrev(e.getKey(), 300)).append(" (cnt ").append(e.getValue()).append(")");
                if (++shown >= 2) break;
            }
        }
        return sb.length() == 0 ? "bag mismatch" : sb.toString();
    }

    private static String rowKey(ResultSet rs, List<ColSnap> cols) throws SQLException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cols.size(); i++) {
            String t = cols.get(i).typeName() == null ? "" : cols.get(i).typeName().toUpperCase(Locale.ROOT);
            Object v;
            try {
                Object raw = rs.getObject(i + 1);
                if (t.contains("TIMESTAMP") || t.contains("DATETIME") || t.equals("DATE") || t.startsWith("DATE")) {
                    if (raw != null && !(raw instanceof Timestamp)) {
                        String s = raw.toString().trim();
                        if (s.matches("\\d{12,}")) {
                            Timestamp ts = new Timestamp(Long.parseLong(s));
                            sb.append(new Timestamp(Math.round(ts.getTime() / 1000.0) * 1000L).toLocalDateTime().toString().replace('T', ' ')).append('|');
                        } else {
                            try {
                                java.time.LocalDateTime ldt = java.time.LocalDateTime.parse(s.replace(' ', 'T').replace("Z", ""));
                                Timestamp ts = Timestamp.valueOf(ldt);
                                sb.append(new Timestamp(Math.round(ts.getTime() / 1000.0) * 1000L).toLocalDateTime().toString().replace('T', ' ')).append('|');
                            } catch (Exception pe) {
                                String sv = rs.getString(i + 1);
                                sb.append(sv == null ? "<NULL>" : abbrev(sv, 19)).append('|');
                            }
                        }
                        continue;
                    }
                }
                if (t.contains("YEAR")) {
                    int y = rs.getInt(i + 1);
                    sb.append(rs.wasNull() ? "<NULL>" : String.valueOf(y)).append('|');
                    continue;
                }
                if (t.contains("TIMESTAMP") || t.contains("DATETIME") || t.equals("DATE") || t.startsWith("DATE")) {
                    Timestamp ts = rs.getTimestamp(i + 1);
                    v = ts != null ? new Timestamp(Math.round(ts.getTime() / 1000.0) * 1000L).toLocalDateTime().toString().replace('T', ' ') : null;
                    sb.append(v == null ? "<NULL>" : v).append('|');
                    continue;
                }
                if (t.startsWith("TIME") && !t.contains("STAMP")) {
                    Time tm = rs.getTime(i + 1);
                    v = tm != null ? new Time(Math.round(tm.getTime() / 1000.0) * 1000L).toLocalTime().toString() : null;
                    sb.append(v == null ? "<NULL>" : v).append('|');
                    continue;
                }
            } catch (SQLException ignored) {}
            v = rs.getObject(i + 1);
            if (v != null && !(v instanceof byte[]) && !(v instanceof Blob)
                    && !(v instanceof Number) && !(v instanceof Boolean) && !(v instanceof java.util.Date)) {
                String sv = rs.getString(i + 1);
                v = sv;
            }
            sb.append(normVal(v, cols.get(i))).append('|');
        }
        return sb.toString();
    }

    private static String canonInterval(String raw) {
        if (raw == null) return "<NULL>";
        String s = raw.trim().replace("INTERVAL", "").replace("'", "").trim();
        s = s.replaceAll("(?i)\\s*(YEAR|MONTH|DAY|HOUR|MINUTE|SECOND|FRACTION)\\s*(\\(\\d+\\))?.*$", "").trim();
        try {
            boolean neg = false;
            while (s.startsWith("-") || s.startsWith("+")) { if (s.startsWith("-")) neg = !neg; s = s.substring(1).trim(); }
            java.math.BigDecimal total;
            int sp = s.indexOf(' ');
            if (sp > 0) {
                String d = s.substring(0, sp).trim();
                String[] hms = s.substring(sp + 1).trim().split(":");
                java.math.BigDecimal sec = new java.math.BigDecimal(hms[2]);
                total = new java.math.BigDecimal(d).abs().multiply(new java.math.BigDecimal(86400))
                        .add(new java.math.BigDecimal(hms[0].trim()).abs().multiply(new java.math.BigDecimal(3600)))
                        .add(new java.math.BigDecimal(hms[1].trim()).abs().multiply(new java.math.BigDecimal(60)))
                        .add(sec.abs());
            } else {
                String[] ym = s.split("-", -1);
                total = new java.math.BigDecimal(ym[0].replace("-", "")).multiply(new java.math.BigDecimal(12))
                        .add(ym.length > 1 ? new java.math.BigDecimal(ym[1]).abs() : java.math.BigDecimal.ZERO);
            }
            if (neg || s.startsWith("-")) total = total.negate();
            return "iv:" + total.stripTrailingZeros().toPlainString();
        } catch (Exception e) {
            return s;
        }
    }

    private static String normVal(Object v, ColSnap c) {
        if (v == null) return "<NULL>";
        String type = c.typeName() == null ? "" : c.typeName().toUpperCase(Locale.ROOT);
        if (type.contains("INTERVAL")) return canonInterval(v.toString());
        if (v instanceof byte[] b) return "hex:" + bytesHex(b);
        if (v instanceof Blob blob) {
            try { return "hex:" + bytesHex(blob.getBytes(1, (int) Math.min(blob.length(), 10000))); } catch (Exception e) { return "blob-err"; }
        }
        if (v instanceof Clob clob) {
            try { v = clob.getSubString(1, (int) Math.min(clob.length(), 10000)); } catch (Exception ignored) {}
        }
        if (v instanceof Boolean bo) return bo ? "1" : "0";
        if (type.contains("BOOL")) {
            if (v instanceof Number n) return n.intValue() == 0 ? "0" : "1";
            String bs = v.toString().trim();
            return (bs.equalsIgnoreCase("t") || bs.equalsIgnoreCase("true") || bs.equals("1")) ? "1" : "0";
        }
        if (v instanceof Number || v instanceof String) {
            String ns = v.toString().trim();
            if (v instanceof Number || ns.matches("-?\\d+(\\.\\d+)?")) {
                BigDecimal bd = v instanceof BigDecimal b ? b : new BigDecimal(ns);
                // 二进制浮点按有效位舍入消除跨驱动文本展开差异；定点小数精确比对不截 4 位小数
                if (type.contains("FLOAT") || type.contains("DOUBLE") || type.contains("REAL")) {
                    int digits = (type.contains("DOUBLE") || type.contains("BINARY_DOUBLE")) ? 12 : 7;
                    bd = new BigDecimal(bd.doubleValue(), new java.math.MathContext(digits, java.math.RoundingMode.HALF_UP));
                }
                bd = bd.stripTrailingZeros();
                return bd.signum() == 0 ? "0" : bd.toPlainString();
            }
        }
        String s = v.toString().trim();
        if (type.matches(".*(TIMESTAMP|DATETIME|DATE).*") && s.matches("\\d{12,}")) {
            s = new Timestamp(Long.parseLong(s)).toLocalDateTime().toString().replace('T', ' ');
        }
        if (type.contains("JSON")) return compactJson(s);
        if (type.contains("TIMESTAMP") || type.contains("DATETIME") || type.contains("DATE")) {
            s = s.replace('T', ' ').replace("Z", "");
            if (s.length() >= 19) s = s.substring(0, 19);
        }
        if (type.startsWith("CHAR") || type.contains("NCHAR") || type.startsWith("CHAR(") || type.contains("CHAR ")) {
            s = s.stripTrailing();
        }
        if (s.startsWith("\\x") && s.length() > 2 && s.substring(2).matches("[0-9a-fA-F]+")) {
            return "hex:" + s.substring(2).toLowerCase(Locale.ROOT);
        }
        return s;
    }

    private static String compactJson(String s) {
        StringBuilder out = new StringBuilder(s.length());
        boolean inStr = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"') { inStr = !inStr; out.append(ch); continue; }
            if (!inStr && Character.isWhitespace(ch)) continue;
            out.append(ch);
        }
        return out.toString();
    }

    private static String bytesHex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private static void checkTargetDefaultsAndNotNull(Connection tconn, Connect target, TableSnap main,
                                                     List<ColumnsInfo> tCols, TolerancePlan tol,
                                                     boolean gbase8cMysqlMode) throws Exception {
        // Pick a non-PK NOT NULL column for negative NULL insert
        ColSnap notNullCol = null, requiredCol = null;
        List<ColSnap> defaultCols = new ArrayList<>();
        for (ColSnap sc : main.cols()) {
            if (sc.generated() || sc.auto() || tol.isPreserved(main.name(), sc.name())) continue;
            ColumnsInfo tc = findCol(tCols, sc.name());
            if (tc == null) continue;
            String def = tc.getColDef();
            if (!sc.nullable() && (def == null || def.isBlank()) && notNullCol == null) notNullCol = sc;
            if (!sc.nullable() && requiredCol == null && !tc.isIsPK()) requiredCol = sc;
            if (def != null && !def.isBlank() && !tc.isIsPK()) defaultCols.add(sc);
        }
        if (notNullCol != null) {
            String tbl = resolveTableRef(tconn, target, main.name());
            String col = SqlIdentifierUtil.quoteIdentifier(target, notNullCol.name());
            try (Statement st = tconn.createStatement()) {
                st.executeUpdate("INSERT INTO " + tbl + " (" + col + ") VALUES (NULL)");
                throw new AssertionError("NOT NULL violation unexpectedly accepted on " + main.name() + "." + notNullCol.name());
            } catch (SQLException expected) {
                // expected
            }
        }

        String marker = "mxd" + Long.toString(System.nanoTime(), 36);
        String tbl = resolveTableRef(tconn, target, main.name());
        List<String> insCols = new ArrayList<>();
        List<String> insVals = new ArrayList<>();
        boolean safeOmit = true;
        for (ColSnap sc : main.cols()) {
            ColumnsInfo tc = findCol(tCols, sc.name());
            if (tc == null || GeneratedColumnPolicy.isGeneratedColumn(tc)) continue;
            boolean targetHasDefault = tc.getColDef() != null && !tc.getColDef().isBlank();
            if (tol.isPreserved(main.name(), sc.name())) {
                if (!(gbase8cMysqlMode ? sc.nullable() : tc.isIsNullable()) && !targetHasDefault && !tc.isIsAutoincrement()) return;
                continue;
            }
            boolean targetAuto = gbase8cMysqlMode ? (sc.auto() || tc.isIsAutoincrement()) : tc.isIsAutoincrement();
            if ((sc.pk() || tc.isIsPK()) && targetAuto) {
                long nextPk = 1;
                try (Statement st = tconn.createStatement(); ResultSet rs = st.executeQuery(
                        "SELECT COALESCE(MAX(" + SqlIdentifierUtil.quoteIdentifier(target, tc.getColName()) + "), 0) + 1000 FROM " + tbl)) {
                    if (rs.next()) nextPk = rs.getLong(1);
                } catch (Exception ignored) {}
                insCols.add(SqlIdentifierUtil.quoteIdentifier(target, tc.getColName()));
                insVals.add(String.valueOf(nextPk));
                continue;
            }
            if (targetHasDefault || targetAuto) continue;
            if (sc.pk() || tc.isIsPK()) { safeOmit = false; break; }
            int jt = guessJdbcType(tc.getColType());
            String colType = (tc.getColType() == null ? "" : tc.getColType()).toUpperCase(Locale.ROOT);
            insCols.add(SqlIdentifierUtil.quoteIdentifier(target, tc.getColName()));
            if (gbase8cMysqlMode ? sc.nullable() : tc.isIsNullable()) { insVals.add("NULL"); continue; }
            if (colType.contains("CHAR") || colType.contains("TEXT") || jt == Types.VARCHAR || jt == Types.CHAR) insVals.add("'" + marker + "'");
            else if (jt == Types.INTEGER || jt == Types.BIGINT || jt == Types.SMALLINT || jt == Types.TINYINT) insVals.add("1");
            else if (jt == Types.DECIMAL || jt == Types.NUMERIC) insVals.add("1.5");
            else if (colType.contains("BOOL") || jt == Types.BOOLEAN || jt == Types.BIT) insVals.add("true");
            else if (jt == Types.DATE || jt == Types.TIMESTAMP) insVals.add("'2024-05-20'");
            else if (jt == Types.TIME) insVals.add("'10:20:30'");
            else if (jt == Types.VARBINARY || jt == Types.BLOB || colType.contains("BLOB") || colType.contains("BYTE")) insVals.add("'1'");
            else insVals.add("'" + marker + "'");
        }
        if (!safeOmit) return;
        if (!defaultCols.isEmpty()) {
            StringBuilder where = new StringBuilder();
            for (int i = 0; i < insCols.size(); i++) {
                if (insVals.get(i).equals("NULL")) continue;
                if (where.length() > 0) where.append(" AND ");
                where.append(insCols.get(i)).append("=").append(insVals.get(i));
            }
            String insert = "INSERT INTO " + tbl + " (" + String.join(",", insCols) + ") VALUES (" + String.join(",", insVals) + ")";
            try (Statement st = tconn.createStatement()) {
                st.executeUpdate(insert);
            }
            if (where.length() > 0) {
                StringBuilder sel = new StringBuilder("SELECT ");
                List<String> checkNames = new ArrayList<>();
                for (ColSnap dc : defaultCols) {
                    ColumnsInfo tc = findCol(tCols, dc.name());
                    String def = tc.getColDef() == null ? "" : tc.getColDef().trim();
                    if (checkNames.size() < 6 && (def.startsWith("'") || def.matches("^-?\\d+(\\.\\d+)?$"))) {
                        sel.append(checkNames.isEmpty() ? "" : ",").append(SqlIdentifierUtil.quoteIdentifier(target, tc.getColName()));
                        checkNames.add(tc.getColName());
                    }
                }
                if (!checkNames.isEmpty()) {
                    sel.append(" FROM ").append(tbl).append(" WHERE ").append(where);
                    try (Statement st = tconn.createStatement(); ResultSet rs = st.executeQuery(sel.toString())) {
                        if (rs.next()) {
                            for (int i = 1; i <= checkNames.size(); i++) {
                                if (rs.getString(i) == null) throw new AssertionError("Default value evaluated to NULL for column " + checkNames.get(i - 1));
                            }
                        }
                    }
                }
                try (Statement st = tconn.createStatement()) {
                    st.executeUpdate("DELETE FROM " + tbl + " WHERE " + where);
                }
            }
        }
    }

    private static void cleanupTargetBefore(Connect target, Set<String> names, String targetDb, String targetSchema, Connect nameTemplate) {
        if (names == null || names.isEmpty()) return;
        if ("SQLITE".equalsIgnoreCase(target.getDbtype())) return; // file deleted externally
        Connect tc = new Connect(target);
        if (targetDb != null) tc.setCatalog(targetDb);
        if (targetSchema != null) tc.setSessionCatalog(targetSchema);
        boolean pgSchemaIsolated = PlatformResolvers.get().requirePlatform(target).catalogModel()
                == DatabasePlatform.CatalogModel.DATABASE_SCHEMA;
        if (pgSchemaIsolated) {
            tc.setSessionCatalog("public");
            try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(tc);
                 Statement st = conn.createStatement()) {
                st.execute("DROP SCHEMA IF EXISTS \"" + PG_MATRIX_SCHEMA + "\" CASCADE");
                st.execute("CREATE SCHEMA \"" + PG_MATRIX_SCHEMA + "\"");
            } catch (Exception e) {
                System.out.println("[CLEANUP-WARN][" + target.getDbtype() + "] " + abbrev(e.getMessage(), 140));
            }
            return;
        }
        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(tc)) {
            conn.setAutoCommit(true);
            if (tc.getDbtype() != null && tc.getDbtype().equalsIgnoreCase("GBASE 8S")) {
                String sm = tc.getSqlmode() != null && tc.getSqlmode().contains("mysql") ? "mysql"
                        : tc.getSqlmode() != null && tc.getSqlmode().contains("oracle") ? "oracle" : "gbase";
                setGbaseMode(conn, sm);
            }
            cleanupObjectsQuietly(conn, tc, names, targetSchema);
        } catch (Exception ignored) {}
    }

    private static void cleanupObjectsQuietly(Connection conn, Connect quoteCfg, Set<String> names, String schema) {
        String dt = quoteCfg.getDbtype() == null ? "" : quoteCfg.getDbtype().toUpperCase(Locale.ROOT);
        if (dt.equals("GBASE 8S")) {
            cleanupGbase8sCatalogObjects(conn, names);
            return;
        }
        try (Statement st = conn.createStatement()) {
            if (schema != null && !schema.isBlank() && (dt.equals("ORACLE") || dt.equals("DAMENG"))) {
                st.execute("ALTER SESSION SET CURRENT_SCHEMA = " + schema.toUpperCase(Locale.ROOT));
            } else if (schema != null && !schema.isBlank() && dt.equals("DB2")) {
                st.execute("SET CURRENT SCHEMA = " + schema.toUpperCase(Locale.ROOT));
            } else if (dt.equals("MYSQL")) {
                st.execute("SET FOREIGN_KEY_CHECKS=0");
            }
        } catch (Exception ignored) {}
        Set<String> simpleNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String n : names) {
            String u = unquote(n);
            if (u != null && !u.isBlank() && u.toLowerCase(Locale.ROOT).startsWith("test_")) simpleNames.add(u);
        }
        List<String> seqLike = new ArrayList<>();
        for (String u : simpleNames) if (u.toLowerCase(Locale.ROOT).startsWith("test_seq")) seqLike.add(u);

        for (String u : simpleNames) {
            String q = SqlIdentifierUtil.quoteIdentifier(quoteCfg, u);
            String qu = SqlIdentifierUtil.quoteIdentifier(quoteCfg, u.toUpperCase(Locale.ROOT));
            for (String id : new String[]{u, qu, q}) {
                try (Statement st = conn.createStatement()) {
                    st.setQueryTimeout(5);
                    st.execute("DROP VIEW " + id);
                } catch (Exception ignored) {}
            }
        }
        for (String u : seqLike) {
            String qu = SqlIdentifierUtil.quoteIdentifier(quoteCfg, u.toUpperCase(Locale.ROOT));
            try (Statement st = conn.createStatement()) { st.setQueryTimeout(5); st.execute("DROP SEQUENCE " + qu); } catch (Exception ignored) {}
            try (Statement st = conn.createStatement()) { st.setQueryTimeout(5); st.execute("DROP SEQUENCE " + u); } catch (Exception ignored) {}
        }
        for (int pass = 0; pass < 2; pass++) {
            for (String u : simpleNames) {
                String qu = SqlIdentifierUtil.quoteIdentifier(quoteCfg, u.toUpperCase(Locale.ROOT));
                String q = SqlIdentifierUtil.quoteIdentifier(quoteCfg, u);
                String[] drops = dt.equals("ORACLE") || dt.equals("DAMENG")
                        ? new String[]{"DROP TABLE " + qu + " CASCADE CONSTRAINTS", "DROP TABLE " + qu, "DROP TABLE " + q}
                        : new String[]{"DROP TABLE IF EXISTS " + q, "DROP TABLE " + q, "DROP TABLE IF EXISTS " + qu, "DROP TABLE " + qu};
                for (String sql : drops) {
                    try (Statement st = conn.createStatement()) {
                        st.setQueryTimeout(5);
                        st.execute(sql);
                        break;
                    } catch (Exception ignored) {}
                }
            }
        }
        try (Statement st = conn.createStatement()) {
            if (dt.equals("MYSQL")) st.execute("SET FOREIGN_KEY_CHECKS=1");
        } catch (Exception ignored) {}
    }

    private static void cleanupGbase8sCatalogObjects(Connection conn, Set<String> names) {
        Set<String> wantedLower = new HashSet<>();
        for (String n : names) {
            String u = unquote(n);
            if (u != null && u.toLowerCase(Locale.ROOT).startsWith("test_")) {
                wantedLower.add(u.toLowerCase(Locale.ROOT));
                wantedLower.add(u.toLowerCase(Locale.ROOT) + "_id_seq");
            }
        }
        // MySQL 模式建的表（含生成列）在 gbase 会话 DROP 可能报 -217，轮换三种 SQLMODE 会话删除。
        String[] modes = {"gbase", "mysql", "oracle"};
        String lastViewErr = null, lastTableErr = null, lastSeqErr = null;
        for (int pass = 0; pass < 9; pass++) {
            String mode = modes[pass % modes.length];
            try (Statement st = conn.createStatement()) { st.execute("SET ENVIRONMENT SQLMODE '" + mode + "'"); }
            catch (Exception ignored) {}
            if (pass == 0) {
                try (Statement st = conn.createStatement()) { st.execute("SET LOCK MODE TO WAIT 5"); }
                catch (Exception ignored) {}
            }
            List<String> views = new ArrayList<>(), seqs = new ArrayList<>(), tables = new ArrayList<>();
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(
                    "SELECT trim(tabname) AS tn, tabtype FROM systables")) {
                while (rs.next()) {
                    String tn = rs.getString("tn");
                    String tt = rs.getString("tabtype");
                    if (tn == null || tt == null || !wantedLower.contains(tn.toLowerCase(Locale.ROOT))) continue;
                    String t = tt.trim();
                    if ("V".equals(t)) views.add(tn);
                    else if ("Q".equals(t)) seqs.add(tn);
                    else if ("T".equals(t) || "R".equals(t)) tables.add(tn);
                }
            } catch (Exception ignored) {}
            if (views.isEmpty() && tables.isEmpty() && seqs.isEmpty()) {
                try (Statement st = conn.createStatement()) { st.execute("SET ENVIRONMENT SQLMODE 'gbase'"); }
                catch (Exception ignored) {}
                return;
            }
            for (String v : views) {
                try (Statement st = conn.createStatement()) { st.execute("DROP VIEW " + v + " CASCADE"); }
                catch (Exception e) {
                    try (Statement st = conn.createStatement()) { st.execute("DROP VIEW " + v); }
                    catch (Exception e2) { lastViewErr = e2.getMessage(); }
                }
            }
            for (String t : tables) {
                try (Statement st = conn.createStatement()) { st.execute("DROP TABLE " + t + " CASCADE"); }
                catch (Exception e) { lastTableErr = e.getMessage(); }
            }
            for (String sq : seqs) {
                try (Statement st = conn.createStatement()) { st.execute("DROP SEQUENCE " + sq); }
                catch (Exception e) { lastSeqErr = e.getMessage(); }
            }
            if (pass < 8) {
                try { Thread.sleep(120L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
            }
        }
        System.out.println("[G8-CLEAN-WARN] some objects not dropped viewErr=" + abbrev(String.valueOf(lastViewErr), 100)
                + " tableErr=" + abbrev(String.valueOf(lastTableErr), 100)
                + " seqErr=" + abbrev(String.valueOf(lastSeqErr), 100));
    }

    private static String connDialect(Connection conn) {
        try { return conn.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT); } catch (Exception e) { return ""; }
    }

    private static String stripLeadingComments(String sql) {
        String s = sql == null ? "" : sql;
        while (true) {
            String t = s.stripLeading();
            if (t.startsWith("--")) {
                int nl = t.indexOf('\n');
                if (nl < 0) return "";
                s = t.substring(nl + 1);
            } else if (t.startsWith("/*")) {
                int end = t.indexOf("*/");
                if (end < 0) return t;
                s = t.substring(end + 2);
            } else {
                return t;
            }
        }
    }

    private static String unquote(String s) {
        String t = s == null ? "" : s.trim();
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) return t.substring(1, t.length() - 1);
        return t;
    }

    private static String stripTerminator(String sql, Profile profile) {
        String text = sql == null ? "" : sql.trim();
        String upper = text.toUpperCase(Locale.ROOT);
        if (text.endsWith(";")) {
            String body = text.substring(0, text.length() - 1).stripTrailing();
            boolean plSql = upper.startsWith("BEGIN") || (upper.startsWith("CREATE")
                    && (upper.contains("FUNCTION") || upper.contains("PROCEDURE") || upper.contains("TRIGGER") || upper.contains("PACKAGE")));
            if (plSql && body.toUpperCase(Locale.ROOT).endsWith("END")
                    && (profile == null || !"mysql".equalsIgnoreCase(profile.sqlModeTag()))) {
                return text;
            }
            return body;
        }
        return text;
    }

    private static String currentSchemaOf(Connection conn) {
        try {
            String s = conn.getSchema();
            if (s != null && !s.isBlank()) return s.trim();
        } catch (Exception ignored) {}
        String product = connDialect(conn);
        String q = product.contains("db2") ? "SELECT CURRENT SCHEMA FROM SYSIBM.SYSDUMMY1" : "SELECT USER FROM DUAL";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(q)) {
            return rs.next() ? String.valueOf(rs.getObject(1)).trim() : null;
        } catch (Exception e) { return null; }
    }

    private static TableMigrationService.MigrationSummary invokeExecuteMigration(
            TableMigrationService service, TableMigrationService.MigrationRequest request) throws Exception {
        Class<?> sessionHolderClass = null;
        for (Class<?> candidate : TableMigrationService.class.getDeclaredClasses()) {
            if ("SessionHolder".equals(candidate.getSimpleName())) { sessionHolderClass = candidate; break; }
        }
        java.lang.reflect.Constructor<?> constructor = sessionHolderClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object sessionHolder = constructor.newInstance();
        java.lang.reflect.Method method = TableMigrationService.class.getDeclaredMethod(
                "executeMigration", TableMigrationService.MigrationRequest.class,
                TableMigrationService.ProgressListener.class,
                com.dbboys.model.BackgroundSqlTask.class, sessionHolderClass);
        method.setAccessible(true);
        try {
            return (TableMigrationService.MigrationSummary) method.invoke(service, request, PROD_VERIFY_LISTENER,
                    new com.dbboys.model.BackgroundSqlTask(), sessionHolder);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) throw ex;
            throw new Exception(cause);
        }
    }

    private static Map<String, String> loadProperties() throws Exception {
        Map<String, String> map = new HashMap<>();
        for (String line : Files.readAllLines(Path.of("test", "live-test", "live-test.properties"))) {
            int i = line.indexOf('=');
            if (i > 0 && !line.startsWith("#")) map.put(line.substring(0, i).trim(), line.substring(i + 1).trim().replace("\\:", ":"));
        }
        return map;
    }

    private static Set<String> argSet(String[] args, String key) {
        for (int i = 0; i < args.length - 1; i++) {
            if (key.equals(args[i])) return new HashSet<>(Arrays.asList(args[i + 1].split(",")));
        }
        return null;
    }

    private static boolean hasFlag(String[] args, String key) {
        for (String a : args) if (key.equals(a)) return true;
        return false;
    }

    private static String rootMessage(Throwable t) {
        Throwable cur = t, last = t;
        while (cur != null) { last = cur; cur = cur.getCause(); }
        String m = last.getMessage();
        return last.getClass().getSimpleName() + ": " + (m == null ? "" : m.replace('\n', ' '));
    }

    private static String abbrev(String s, int n) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= n ? t : t.substring(0, n) + "...";
    }
}
