import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.MetadataObjectRef;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.service.GeneratedColumnPolicy;
import com.dbboys.service.migration.MigrationConnectInfo;
import com.dbboys.service.migration.TableMigrationService;
import com.dbboys.service.migration.type.CharacterLengthDefaults;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 在线全字段类型与数据互迁严格测试（MySQL、Oracle、GBase 8S 三种 SQLMODE）。
 *
 * <p>每个源 profile 用 JDBC 预置独立命名的 mig_ft_* / MIG_FT_* 表，所有类型列均写入非空样本值
 * （另含一行全 NULL 行）并包含 PK / UNIQUE / NOT NULL / FK / 自增 / 生成列。逐对通过
 * {@link TableMigrationService} 迁移 TABLE + INDEX + FOREIGN_KEY，不做任何表或列排除/容错跳过，
 * 然后独立逐行按主键匹配、逐列比对数据值并核对列存在性、NOT NULL、PK 集合与目标类型映射。</p>
 *
 * <p>CLI: [--pairs src:tgt,src:tgt] [--no-cleanup]</p>
 */
public final class MysqlOracleGbase8sTypeMigrationLiveTest {
    private static final Pattern DECIMAL_PAREN_RE = Pattern.compile(
            "(?:DECIMAL|NUMBER|NUMERIC)\\s*\\(\\s*(\\d+)\\s*,\\s*(-?\\d+)\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern FRAC_PAREN_RE = Pattern.compile(
            "FRACTION\\s*\\(\\s*(\\d+)\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TS_PAREN_RE = Pattern.compile(
            "^(?:TIMESTAMP|DATETIME)\\s*\\(\\s*(\\d+)\\s*\\)", Pattern.CASE_INSENSITIVE);

    private enum Kind { LONG, DEC, DOUBLE, STR, BYTES, DATE, TIME, TS, BOOL, INTERVAL }

    private record ColDef(String name, String ddlType, Kind kind, Object v1, Object v2,
                          boolean nullable, boolean pk, boolean unique, boolean generated) {}

    private record TableDef(String name, List<ColDef> cols, String extraDdl) {
        List<ColDef> insertCols() {
            return cols.stream().filter(c -> !c.generated).toList();
        }
    }

    private record Profile(String id, Connect base, String gbaseMode, String mappingType) {}

    private record ColMeta(String name, String typeName, int sqlType, int length, int precision,
                           int scale, boolean nullable, boolean auto, boolean generated, boolean pk) {}

    private record TableMeta(String name, List<ColMeta> cols, List<String> pkCols) {}

    private static final List<Profile> PROFILES = new ArrayList<>();
    private static boolean NO_CLEANUP = false;

    public static void main(String[] args) throws Exception {
        NO_CLEANUP = hasFlag(args, "--no-cleanup");
        AppContext.init();
        Path reportDir = Path.of("test", "build", "field-type-migration");
        Files.createDirectories(reportDir);
        Map<String, String> props = loadProperties();
        ensureMySqlTestDb(props);

        initProfiles(props);
        Map<String, List<TableDef>> sourceDefs = buildSourceDefs();
        Map<String, Map<String, TableMeta>> sourceMetas = new HashMap<>();

        for (Profile p : PROFILES) {
            List<TableDef> defs = sourceDefs.get(p.id());
            createSourceTables(p, defs);
            Map<String, TableMeta> metas = new LinkedHashMap<>();
            Connect sc = new Connect(p.base());
            if (p.gbaseMode() != null) setGbaseModeOnConn(sc, p.gbaseMode());
            MetadataRepository repo = PlatformResolvers.get().metadata(sc);
            try (Connection conn = openSession(sc, p.gbaseMode())) {
                for (TableDef td : defs) {
                    metas.put(td.name(), snapshotTable(repo, conn, td.name()));
                }
            }
            sourceMetas.put(p.id(), metas);
            long totalRows = 0;
            try (Connection conn = openSession(sc, p.gbaseMode())) {
                for (TableMeta tm : metas.values()) totalRows += countRows(conn, tm.name());
            }
            System.out.println("[SRC-READY] " + p.id() + " tables=" + metas.size() + " rows=" + totalRows);
        }

        Set<String> pairsFilter = argSet(args, "--pairs");
        List<String[]> pairs = new ArrayList<>();
        for (Profile s : PROFILES) {
            for (Profile t : PROFILES) {
                if (s.id().equals(t.id())) continue;
                String key = s.id() + ":" + t.id();
                if (pairsFilter != null && !pairsFilter.contains(key)) continue;
                pairs.add(new String[]{s.id(), t.id()});
            }
        }

        Map<String, Profile> byId = new HashMap<>();
        for (Profile p : PROFILES) byId.put(p.id(), p);

        Path summaryFile = reportDir.resolve("summary.txt");
        StringBuilder summary = new StringBuilder();
        StringBuilder mappingCsv = new StringBuilder("pair,table,column,source_type,target_type,status\n");
        int pass = 0, fail = 0;

        for (String[] pair : pairs) {
            Profile sp = byId.get(pair[0]);
            Profile tp = byId.get(pair[1]);
            String label = sp.id() + "->" + tp.id();
            long start = System.currentTimeMillis();
            String resultLine;
            try {
                String detail = runOnePair(sp, tp, sourceDefs.get(sp.id()),
                        sourceMetas.get(sp.id()), mappingCsv);
                long ms = System.currentTimeMillis() - start;
                pass++;
                resultLine = "PASS\t" + label + "\t" + ms + "ms\t" + detail;
            } catch (Throwable e) {
                long ms = System.currentTimeMillis() - start;
                fail++;
                String msg = String.valueOf(e.getMessage()).replace('\n', ' ').replace('\t', ' ');
                resultLine = "FAIL\t" + label + "\t" + ms + "ms\t" + abbrev(msg, 400);
                Path failFile = reportDir.resolve(label.replace('>', '_') + ".fail.log");
                StringBuilder sb = new StringBuilder();
                sb.append("PAIR ").append(label).append('\n');
                for (Throwable cur = e; cur != null; cur = cur.getCause()) {
                    sb.append("CAUSE ").append(cur.getClass().getName()).append(": ").append(cur.getMessage()).append('\n');
                    for (StackTraceElement el : cur.getStackTrace()) {
                        sb.append("  at ").append(el).append('\n');
                    }
                    if (sb.length() > 20000) break;
                }
                Files.writeString(failFile, sb.toString(), StandardCharsets.UTF_8);
            }
            System.out.println("[RESULT] " + resultLine);
            summary.append(resultLine).append('\n');
            Files.writeString(summaryFile, summary.toString(), StandardCharsets.UTF_8);
            Files.writeString(reportDir.resolve("column-mappings.csv"), mappingCsv.toString(), StandardCharsets.UTF_8);
        }

        for (Profile p : PROFILES) {
            try {
                cleanupTables(p.base(), p.gbaseMode(), sourceDefs.get(p.id()).stream().map(TableDef::name).toList());
            } catch (Exception e) {
                System.out.println("[SRC-CLEANUP-WARN] " + p.id() + ": " + e.getMessage());
            }
        }

        String finalLine = "SUMMARY total=" + pairs.size() + " PASS=" + pass + " FAIL=" + fail;
        System.out.println("[STRICT-MIG] " + finalLine);
        summary.append(finalLine).append('\n');
        Files.writeString(summaryFile, summary.toString(), StandardCharsets.UTF_8);
        Files.writeString(reportDir.resolve("column-mappings.csv"), mappingCsv.toString(), StandardCharsets.UTF_8);
        if (fail > 0) System.exit(2);
    }

    private static String runOnePair(Profile sp, Profile tp, List<TableDef> defs,
                                     Map<String, TableMeta> sourceMetas,
                                     StringBuilder mappingCsv) throws Exception {
        long t0 = System.currentTimeMillis();
        List<String> srcTableNames = defs.stream().map(TableDef::name).toList();

        Connect target = new Connect(tp.base());
        String targetDb = targetCatalog(target, tp.gbaseMode(), sp.gbaseMode() != null);
        if ("GBASE 8S".equalsIgnoreCase(target.getDbtype())) {
            // 同物理实例跨 SQLMODE 互迁时目标落到 testdb（其 DB_LOCALE 为 zh_CN.GB18030-2000），避免与源库 gbasedb 同名表冲突
            if (sp.gbaseMode() != null) {
                targetDb = "testdb";
                target.setProps(setProp(target.getProps(), "DB_LOCALE", "zh_CN.GB18030-2000"));
            }
            target.setCatalog(targetDb);
            target.setSessionCatalog(targetDb);
        }
        String targetSchema = "ORACLE".equalsIgnoreCase(target.getDbtype())
                ? target.getSessionCatalog() : null;

        cleanupTables(target, tp.gbaseMode(), srcTableNames);

        try {
            List<MigrationObjectRef> objects = new ArrayList<>();
            Set<String> tableFilter = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (String t : srcTableNames) tableFilter.add(t);
            MetadataRepository sRepo = PlatformResolvers.get().metadata(sp.base());
            String refCatalog = sourceRefCatalog(sp.base());
            String refSchema = sourceRefSchema(sp.base());
            String scopeName = refSchema != null ? refSchema : refCatalog;
            for (String t : sourceMetas.keySet()) {
                String actualName = sourceMetas.get(t).name();
                objects.add(new MigrationObjectRef(refCatalog, refSchema, MigrationObjectRef.Kind.TABLE, actualName));
            }
            try (Connection rc = openSession(sp.base(), sp.gbaseMode())) {
                addObjectRefs(sRepo, rc, scopeName, objects, MetadataObjectKind.INDEX, refCatalog, refSchema, tableFilter);
                addObjectRefs(sRepo, rc, scopeName, objects, MetadataObjectKind.FOREIGN_KEY, refCatalog, refSchema, tableFilter);
            }
            objects.sort(Comparator.comparingInt(o -> o.kind() == MigrationObjectRef.Kind.TABLE ? 1 : 2));

            CharacterLengthDefaults.Values cd = targetCharDefaults(target, tp.gbaseMode());
            String targetMappingType = tp.mappingType();
            String targetCatalog = "ORACLE".equalsIgnoreCase(target.getDbtype()) ? null : targetDb;
            String targetSchemaArg = "ORACLE".equalsIgnoreCase(target.getDbtype()) ? targetSchema : targetCatalog;

            TableMigrationService.MigrationRequest req = new TableMigrationService.MigrationRequest(
                    sp.base(), target, targetCatalog, targetSchemaArg, objects,
                    true, true, true, false, 2, 2,
                    Map.of(), Map.of(), 200, "N/A",
                    cd.charMaxLength(), cd.charOverflowType(), cd.charIncludeLength(),
                    cd.varcharMaxLength(), cd.varcharOverflowType(), cd.varcharIncludeLength(),
                    false, Set.of(), Set.of(), false, false);
            TableMigrationService.MigrationSummary summary = invokeExecuteMigration(new TableMigrationService(), req);
            List<String> failures = new ArrayList<>();
            int successCount = 0;
            for (TableMigrationService.ItemResult r : summary.results()) {
                if (r.status() == TableMigrationService.ItemStatus.SUCCESS) successCount++;
                else failures.add(r.object().kind() + " " + r.object().name() + " -> " + r.message()
                        + " | SQL=" + abbrev(r.errorSql(), 500));
            }
            if (!failures.isEmpty()) {
                throw new AssertionError("Migration items failed (" + failures.size() + "):\n"
                        + String.join("\n", failures));
            }

            String verifyLog = verifyPair(sp, tp, target, targetDb, targetSchema,
                    srcTableNames, sourceMetas, mappingCsv);
            Path pairLog = Path.of("test", "build", "field-type-migration",
                    (sp.id() + "_to_" + tp.id() + ".log"));
            StringBuilder detail = new StringBuilder();
            detail.append("objects=").append(objects.size()).append(" itemsOk=").append(successCount)
                    .append(" ").append(verifyLog)
                    .append(" totalMs=").append(System.currentTimeMillis() - t0).append('\n');
            Files.writeString(pairLog, detail.toString(), StandardCharsets.UTF_8);
            return detail.toString().trim();
        } finally {
            if (!NO_CLEANUP) {
                try {
                    cleanupTables(target, tp.gbaseMode(), srcTableNames);
                } catch (Exception e) {
                    System.out.println("[TGT-CLEANUP-WARN] " + e.getMessage());
                }
            }
        }
    }

    private static String verifyPair(Profile sp, Profile tp, Connect targetCfg, String targetDb,
                                     String targetSchema, List<String> srcTableNames,
                                     Map<String, TableMeta> sourceMetas, StringBuilder mappingCsv) throws Exception {
        MetadataRepository tRepo = PlatformResolvers.get().metadata(targetCfg);
        MetadataRepository sRepo = PlatformResolvers.get().metadata(sp.base());
        int totalTables = 0, totalCols = 0;
        long totalRows = 0;
        StringBuilder report = new StringBuilder();

        try (Connection sconn = openSession(sp.base(), sp.gbaseMode());
             Connection tconn = openSession(targetCfg, tp.gbaseMode())) {
            for (String srcName : srcTableNames) {
                TableMeta sm = sourceMetas.get(srcName);
                String srcRef = resolveTableRef(sconn, sm.name());
                long srcCount = countByRef(sconn, srcRef);
                String tgtRef = resolveTableRef(tconn, sm.name());
                long tgtCount = countByRef(tconn, tgtRef);
                if (srcCount != tgtCount) {
                    throw new AssertionError("Row count mismatch on " + sm.name() + ": src=" + srcCount + " tgt=" + tgtCount);
                }

                List<ColumnsInfo> tColsRaw = loadTargetColumns(tRepo, tconn, sm.name());
                Map<String, ColumnsInfo> tColByLower = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                for (ColumnsInfo c : tColsRaw) tColByLower.put(c.getColName(), c);

                List<String> srcSelectNames = new ArrayList<>();
                List<String> tgtSelectNames = new ArrayList<>();
                List<ColMeta> cmpCols = new ArrayList<>();
                List<ColumnsInfo> cmpTCols = new ArrayList<>();
                for (ColMeta sc : sm.cols()) {
                    ColumnsInfo tc = tColByLower.get(sc.name().toLowerCase(Locale.ROOT));
                    if (tc == null) {
                        throw new AssertionError("Missing target column " + sc.name() + " in " + sm.name()
                                + " targetCols=" + tColByLower.keySet());
                    }
                    if (!sc.nullable() && tc.isIsNullable() && !tc.isIsPK() && !sc.pk()) {
                        throw new AssertionError("NOT NULL lost on " + sm.name() + "." + sc.name());
                    }
                    srcSelectNames.add(sc.name());
                    tgtSelectNames.add(tc.getColName());
                    cmpCols.add(sc);
                    cmpTCols.add(tc);
                    mappingCsv.append(csv(sp.id() + "->" + tp.id())).append(',')
                            .append(csv(sm.name())).append(',').append(csv(sc.name())).append(',')
                            .append(csv(sc.typeName())).append(',')
                            .append(csv(tc.getColType() + (tc.getTypeP() > 0 && tc.getColType() != null
                                    && !tc.getColType().contains("(") && isLengthType(tc.getColType())
                                    ? "(" + tc.getTypeP() + (tc.getTypeS() > 0 ? "," + tc.getTypeS() : "") + ")" : "")))
                            .append(",OK\n");
                }
                List<String> tPks = loadPks(tRepo, tconn, sm.name());
                Set<String> sPkSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                sPkSet.addAll(sm.pkCols());
                if (!sPkSet.equals(new TreeSet<>(String.CASE_INSENSITIVE_ORDER) {{
                    addAll(tPks);
                }})) {
                    throw new AssertionError("PK mismatch on " + sm.name() + ": src=" + sm.pkCols() + " tgt=" + tPks);
                }

                // 流式 LONG / LONG RAW 列优先排列在 SELECT 列表最前
                List<Integer> order = new ArrayList<>();
                for (int i = 0; i < cmpCols.size(); i++) order.add(i);
                order.sort(Comparator.comparingInt(i -> isLongStreamType(cmpCols.get(i).typeName()) ? 0 : 1));
                List<String> sColsOrdered = new ArrayList<>();
                List<String> tColsOrdered = new ArrayList<>();
                List<ColMeta> sMetaOrdered = new ArrayList<>();
                List<ColumnsInfo> tMetaOrdered = new ArrayList<>();
                for (int idx : order) {
                    sColsOrdered.add(srcSelectNames.get(idx));
                    tColsOrdered.add(tgtSelectNames.get(idx));
                    sMetaOrdered.add(cmpCols.get(idx));
                    tMetaOrdered.add(cmpTCols.get(idx));
                }
                int pkPos = -1;
                for (int i = 0; i < sMetaOrdered.size(); i++) {
                    if (!sMetaOrdered.get(i).pk()) continue;
                    pkPos = i;
                    break;
                }

                List<String> sTypesOrdered = sMetaOrdered.stream().map(ColMeta::typeName).toList();
                List<String> tTypesOrdered = tMetaOrdered.stream().map(ColumnsInfo::getColType).toList();
                Map<String, Object[]> srcRows = readRowsByPk(sconn, srcRef, sColsOrdered, sTypesOrdered, sMetaOrdered, pkPos);
                Map<String, Object[]> tgtRows = readRowsByPk(tconn, tgtRef, tColsOrdered, tTypesOrdered, sMetaOrdered, pkPos);
                if (srcRows.size() != srcCount || tgtRows.size() != tgtCount || !srcRows.keySet().equals(tgtRows.keySet())) {
                    throw new AssertionError("PK-keyed row set mismatch on " + sm.name() + ": srcKeys=" + srcRows.size()
                            + " tgtKeys=" + tgtRows.size() + " srcCount=" + srcCount + " tgtCount=" + tgtCount
                            + " missing=" + diffKeys(srcRows.keySet(), tgtRows.keySet()));
                }
                for (Map.Entry<String, Object[]> e : srcRows.entrySet()) {
                    Object[] sr = e.getValue();
                    Object[] tr = tgtRows.get(e.getKey());
                    for (int i = 0; i < sMetaOrdered.size(); i++) {
                        ColMeta sc = sMetaOrdered.get(i);
                        ColumnsInfo tc = tMetaOrdered.get(i);
                        String err = compareCell(sr[i], tr[i], sc, tc, sp.gbaseMode() != null);
                        if (err != null) {
                            throw new AssertionError("Data mismatch on " + sm.name() + " pk=" + e.getKey()
                                    + " col=" + sc.name() + " [" + sc.typeName() + " -> " + tc.getColType() + "] "
                                    + err);
                        }
                    }
                }
                totalTables++;
                totalCols += cmpCols.size();
                totalRows += srcCount;
                report.append(sm.name()).append("(cols=").append(cmpCols.size()).append(",rows=").append(srcCount).append(") ");
            }
        }
        return "tables=" + totalTables + " cols=" + totalCols + " rows=" + totalRows + " checks=[count,cols,notnull,pk,cellDataAllMatch] "
                + report;
    }

    private static boolean isLengthType(String type) {
        String u = type.toUpperCase(Locale.ROOT);
        return u.startsWith("VARCHAR") || u.equals("CHAR") || u.startsWith("NCHAR") || u.startsWith("RAW");
    }

    private static String compareCell(Object sv, Object tv, ColMeta sc, ColumnsInfo tc, boolean gbaseSrc) {
        if (sv == null || tv == null) {
            return sv == tv ? null : "src=" + sv + " tgt=" + tv + " (null mismatch)";
        }
        String st = sc.typeName() == null ? "" : sc.typeName().toUpperCase(Locale.ROOT);
        String tt = tc.getColType() == null ? "" : tc.getColType().toUpperCase(Locale.ROOT);

        if (sv instanceof Timestamp sTs && tv instanceof Timestamp tTs) {
            int scale = targetFracScale(tt, tc);
            long unitNanos = scale <= 0 ? 1_000_000_000L : pow10(Math.max(0, 9 - Math.min(scale, 9)));
            long sn = epochNanos(sTs), tn = epochNanos(tTs);
            if (Math.abs(sn - tn) > unitNanos) {
                return "temporal diffNanos=" + Math.abs(sn - tn) + " tolUnit=" + unitNanos + " src=" + sTs + " tgt=" + tTs;
            }
            return null;
        }
        if (st.contains("TIMESTAMP") || st.startsWith("DATETIME") || st.equals("DATE") || st.startsWith("DATE(")) {
            Timestamp sT = asTimestamp(sv), tT = asTimestamp(tv);
            if (sT == null || tT == null) return "unparseable temporal src=" + sv + " tgt=" + tv;
            int scale = targetFracScale(tt, tc);
            long unitNanos = scale <= 0 ? 1_000_000_000L : pow10(Math.max(0, 9 - Math.min(scale, 9)));
            long diff = Math.abs(epochNanos(sT) - epochNanos(tT));
            if (diff > unitNanos) {
                return "temporal diffNanos=" + diff + " tolUnit=" + unitNanos + " src=" + sT + " tgt=" + tT;
            }
            return null;
        }
        if (st.startsWith("TIME") && !st.contains("STAMP")) {
            String s = canonicalTime(String.valueOf(sv));
            String t = canonicalTime(String.valueOf(tv));
            if (!s.equals(t)) return "time src=" + s + " tgt=" + t + " (raw " + sv + " vs " + tv + ")";
            return null;
        }
        if (st.equals("YEAR") || st.startsWith("YEAR(")) {
            BigDecimal s = toBigDecimal(sv), t = toBigDecimal(tv);
            return s != null && t != null && s.intValue() == t.intValue() ? null : "year src=" + sv + " tgt=" + tv;
        }
        if (st.contains("INTERVAL")) {
            String s = canonInterval(sv.toString());
            String t = canonInterval(tv.toString());
            try {
                if (new BigDecimal(s).compareTo(new BigDecimal(t)) == 0) return null;
            } catch (Exception ignored) {
                if (s.equals(t)) return null;
            }
            return "interval src=" + sv + " (" + s + ") tgt=" + tv + " (" + t + ")";
        }
        if (st.equals("BOOLEAN") || st.equals("BOOL") || st.startsWith("BIT(1)") || st.equals("BIT")) {
            String s = boolNorm(sv), t = boolNorm(tv);
            return Objects.equals(s, t) ? null : "bool src=" + sv + " tgt=" + tv;
        }
        if (tt.equals("BOOLEAN") || tt.equals("BOOL") || tt.startsWith("BOOLEAN")) {
            String s = boolNorm(sv), t = boolNorm(tv);
            return Objects.equals(s, t) ? null : "bool->bool src=" + sv + " tgt=" + tv;
        }
        if (st.startsWith("BIT")) {
            BigDecimal s = sv instanceof byte[] b ? BigDecimal.valueOf(bytesToLong(b)) : toBigDecimal(sv);
            BigDecimal t = tv instanceof byte[] b ? BigDecimal.valueOf(bytesToLong(b)) : toBigDecimal(tv);
            if (s != null && t != null) return s.compareTo(t) == 0 ? null : "bit src=" + s + " tgt=" + t;
        }
        if (sv instanceof Boolean || tv instanceof Boolean) {
            return boolNorm(sv).equals(boolNorm(tv)) ? null : "bool src=" + sv + " tgt=" + tv;
        }
        if (sv instanceof byte[] sb && tv instanceof byte[] tb) {
            return Arrays.equals(sb, tb) ? null : "bytes src=" + hex(sb) + " tgt=" + hex(tb);
        }
        if (sv instanceof Number || tv instanceof Number) {
            BigDecimal s = toBigDecimal(sv), t = toBigDecimal(tv);
            if (s == null || t == null) return "non-numeric src=" + sv + " tgt=" + tv;
            if (st.contains("FLOAT") || st.contains("DOUBLE") || st.contains("REAL")
                    || st.contains("SMALLFLOAT") || st.contains("BINARY_FLOAT")) {
                double diff = Math.abs(s.doubleValue() - t.doubleValue());
                double tol = Math.max(1e-5, Math.abs(s.doubleValue()) * 1e-5);
                return diff <= tol ? null : "float diff=" + diff + " src=" + s + " tgt=" + t;
            }
            int tgtScale = targetDecimalScale(tt, tc);
            if (tgtScale >= 0 && s.scale() > tgtScale) {
                BigDecimal rounded = s.setScale(tgtScale, RoundingMode.HALF_UP);
                if (rounded.compareTo(t) == 0 || s.subtract(t).abs().compareTo(halfUnit(tgtScale)) <= 0) return null;
                return "decimal scale-trim mismatch src=" + s + " tgt=" + t + " tgtScale=" + tgtScale;
            }
            return s.compareTo(t) == 0 ? null : "number src=" + s + " tgt=" + t;
        }
        String s = String.valueOf(sv), t = String.valueOf(tv);
        if (st.contains("JSON")) {
            return compactJson(s).equals(compactJson(t)) ? null : "json src=" + abbrev(s, 120) + " tgt=" + abbrev(t, 120);
        }
        if (st.startsWith("CHAR") || st.startsWith("NCHAR")) {
            s = s.stripTrailing();
            t = t.stripTrailing();
        }
        if (!s.equals(t)) {
            return "str src=" + abbrev(s, 150) + " tgt=" + abbrev(t, 150);
        }
        return null;
    }

    private static Timestamp asTimestamp(Object v) {
        if (v instanceof Timestamp ts) return ts;
        try {
            String s = String.valueOf(v).trim().replace('T', ' ');
            if (s.length() == 10) return Timestamp.valueOf(s + " 00:00:00");
            if (s.length() > 26) s = s.substring(0, 26);
            return Timestamp.valueOf(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static long epochNanos(Timestamp ts) {
        return ts.getTime() * 1_000_000L + (ts.getNanos() % 1_000_000L);
    }

    private static long pow10(int n) {
        long r = 1;
        for (int i = 0; i < n; i++) r *= 10;
        return r;
    }

    private static int targetFracScale(String tt, ColumnsInfo tc) {
        Matcher m = FRAC_PAREN_RE.matcher(tt);
        if (m.find()) return Integer.parseInt(m.group(1));
        Matcher m2 = TS_PAREN_RE.matcher(tt.trim());
        if (m2.find()) return Integer.parseInt(m2.group(1));
        if (tt.contains("TO SECOND") && !tt.contains("FRACTION")) return 0;
        if (tt.equals("DATE") || tt.startsWith("DATE(")) return 0;
        if (tt.startsWith("TIMESTAMP") || tt.startsWith("DATETIME")) {
            return tc.getTypeS() > 0 ? Math.min(tc.getTypeS(), 9) : 6;
        }
        return 0;
    }

    private static int targetDecimalScale(String tt, ColumnsInfo tc) {
        Matcher m = DECIMAL_PAREN_RE.matcher(tt);
        if (m.find()) return Math.max(0, Integer.parseInt(m.group(2)));
        if (tt.startsWith("DECIMAL") || tt.startsWith("NUMBER") || tt.startsWith("NUMERIC")) {
            return tc.getTypeS() >= 0 ? tc.getTypeS() : 0;
        }
        return -1;
    }

    private static BigDecimal halfUnit(int scale) {
        return BigDecimal.ONE.divide(BigDecimal.TEN.pow(Math.max(scale, 0)), 10, RoundingMode.HALF_UP)
                .divide(BigDecimal.valueOf(2));
    }

    private static BigDecimal toBigDecimal(Object v) {
        if (v instanceof BigDecimal bd) return bd;
        if (v instanceof Number n) return new BigDecimal(n.toString());
        try { return new BigDecimal(String.valueOf(v).trim()); } catch (Exception e) { return null; }
    }

    private static String boolNorm(Object v) {
        if (v instanceof Boolean b) return b ? "1" : "0";
        if (v instanceof byte[] b) {
            int val = 0;
            for (byte x : b) val = (val << 8) | (x & 0xFF);
            return val != 0 ? "1" : "0";
        }
        if (v instanceof Number n) return n.doubleValue() != 0 ? "1" : "0";
        String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
        return (s.equals("t") || s.equals("true") || s.equals("1")) ? "1" : "0";
    }

    private static String canonicalTime(String s) {
        Matcher m = Pattern.compile("(\\d{1,2}):(\\d{2})(?::(\\d{2}))?").matcher(s);
        if (m.find()) {
            return String.format(Locale.ROOT, "%02d:%s:%s", Integer.parseInt(m.group(1)), m.group(2),
                    m.group(3) != null ? m.group(3) : "00");
        }
        return s.trim();
    }

    static String canonInterval(String raw) {
        if (raw == null) return "0";
        String s = raw.trim();
        if (s.regionMatches(true, 0, "INTERVAL", 0, 8)) s = s.substring(8).trim();
        s = s.replace("'", "").trim();
        s = s.replaceAll("(?i)\\s+(YEAR|MONTH|DAY|HOUR|MINUTE|SECOND|FRACTION)\\s*(\\(\\d+\\))?(\\s+TO\\s+.*)?$", "").trim();
        boolean neg = false;
        while (s.startsWith("-") || s.startsWith("+")) { if (s.startsWith("-")) neg = !neg; s = s.substring(1).trim(); }
        try {
            BigDecimal total;
            int sp = s.indexOf(' ');
            if (sp > 0) {
                BigDecimal days = new BigDecimal(s.substring(0, sp).replace("-", "")).abs();
                String[] hms = s.substring(sp + 1).trim().split(":");
                total = days.multiply(BigDecimal.valueOf(86400))
                        .add(new BigDecimal(hms[0].trim()).abs().multiply(BigDecimal.valueOf(3600)))
                        .add(new BigDecimal(hms[1].trim()).abs().multiply(BigDecimal.valueOf(60)))
                        .add(new BigDecimal(hms[2].trim()).abs());
            } else {
                String[] ym = s.split("-", -1);
                total = new BigDecimal(ym[0]).abs().multiply(BigDecimal.valueOf(12))
                        .add(ym.length > 1 ? new BigDecimal(ym[1]).abs() : BigDecimal.ZERO);
            }
            return neg ? total.negate().stripTrailingZeros().toPlainString() : total.stripTrailingZeros().toPlainString();
        } catch (Exception e) {
            return s;
        }
    }

    private static Map<String, Object[]> readRowsByPk(Connection conn, String tableRef,
                                                      List<String> colNames, List<String> typeNames,
                                                      List<ColMeta> cols, int pkPos) throws Exception {
        Map<String, Object[]> map = new HashMap<>();
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < colNames.size(); i++) {
            if (i > 0) sql.append(", ");
            sql.append(quoteCol(conn, colNames.get(i)));
        }
        sql.append(" FROM ").append(tableRef);
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql.toString())) {
            while (rs.next()) {
                Object[] row = new Object[colNames.size()];
                StringBuilder key = new StringBuilder();
                for (int i = 0; i < colNames.size(); i++) {
                    String tn = typeNames.get(i) == null ? "" : typeNames.get(i).toUpperCase(Locale.ROOT).trim();
                    Object v;
                    if (isLongRawType(tn) || isBlobType(tn) || tn.startsWith("RAW")) {
                        v = rs.getBytes(i + 1);
                    } else if (tn.equals("LONG") || tn.equals("LONG VARCHAR") || isClobType(tn)) {
                        v = rs.getString(i + 1);
                    } else if (tn.equals("YEAR") || tn.startsWith("YEAR(")) {
                        String ys = rs.getString(i + 1);
                        v = ys == null ? null : new BigDecimal(ys.trim().substring(0, 4));
                    } else if (tn.contains("TIMESTAMP") || tn.startsWith("DATETIME")
                            || tn.equals("DATE") || tn.startsWith("DATE(")) {
                        v = rs.getTimestamp(i + 1);
                    } else if (tn.startsWith("TIME") && !tn.contains("STAMP")) {
                        v = rs.getString(i + 1);
                    } else if (tn.startsWith("INTERVAL")) {
                        v = rs.getString(i + 1);
                    } else if (tn.equals("BOOLEAN") || tn.equals("BOOL")) {
                        boolean b = rs.getBoolean(i + 1);
                        v = rs.wasNull() ? null : b;
                    } else if (tn.startsWith("BIT")) {
                        byte[] b = rs.getBytes(i + 1);
                        v = b == null ? null : BigDecimal.valueOf(bytesToLong(b));
                    } else if (isNumericType(tn)) {
                        v = rs.getBigDecimal(i + 1);
                    } else {
                        Object raw = rs.getObject(i + 1);
                        if (raw instanceof byte[] b) v = b;
                        else if (raw instanceof Clob c) v = c.getSubString(1, (int) c.length());
                        else if (raw instanceof Blob b) v = b.getBytes(1, (int) b.length());
                        else if (raw instanceof Number || raw instanceof Boolean) v = raw;
                        else v = raw == null ? null : String.valueOf(raw);
                    }
                    row[i] = v;
                    if (cols.get(i).pk()) {
                        String ks = v instanceof BigDecimal bd ? bd.stripTrailingZeros().toPlainString() : String.valueOf(v);
                        key.append(ks).append('|');
                    }
                }
                if (pkPos < 0 && key.length() == 0) key.append(map.size());
                map.put(key.toString(), row);
            }
        }
        return map;
    }

    private static long bytesToLong(byte[] b) {
        long r = 0;
        for (byte x : b) r = (r << 8) | (x & 0xFFL);
        return r;
    }

    private static byte[] bytesOrNull(byte[] b) { return b; }

    private static boolean isLongRawType(String tn) { return tn.startsWith("LONG RAW"); }
    private static boolean isLongStreamType(String tn) {
        String u = tn.trim().toUpperCase(Locale.ROOT);
        return u.equals("LONG") || u.startsWith("LONG RAW");
    }
    private static boolean isBlobType(String tn) {
        return tn.equals("BLOB") || tn.equals("BYTE") || tn.equals("TINYBLOB") || tn.equals("MEDIUMBLOB")
                || tn.equals("LONGBLOB") || tn.equals("BINARY") || tn.startsWith("VARBINARY") || tn.startsWith("BINARY(");
    }
    private static boolean isClobType(String tn) {
        return tn.equals("CLOB") || tn.equals("NCLOB") || tn.equals("CLOB2") || tn.contains("TEXT");
    }
    private static boolean isNumericType(String tn) {
        if (tn.startsWith("INTERVAL")) return false;
        return tn.startsWith("NUMBER") || tn.startsWith("DECIMAL") || tn.startsWith("NUMERIC")
                || tn.startsWith("TINYINT") || tn.startsWith("SMALLINT") || tn.startsWith("MEDIUMINT")
                || tn.startsWith("INT") || tn.startsWith("BIGINT") || tn.contains("FLOAT")
                || tn.startsWith("DOUBLE") || tn.equals("REAL") || tn.startsWith("MONEY");
    }

    private static String quoteCol(Connection conn, String name) throws SQLException {
        if (name.matches("^[A-Za-z_][A-Za-z0-9_$#]*$")) return name;
        String q = conn.getMetaData().getIdentifierQuoteString();
        return q + name + q;
    }

    private static String resolveTableRef(Connection conn, String table) throws Exception {
        String[] candidates = {table, table.toUpperCase(Locale.ROOT), table.toLowerCase(Locale.ROOT)};
        Exception last = null;
        for (String c : candidates) {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + quoteCol(conn, c))) {
                rs.next();
                return quoteCol(conn, c);
            } catch (Exception e) { last = e; }
        }
        throw new SQLException("Cannot resolve table " + table + ": " + (last == null ? "" : last.getMessage()));
    }

    private static long countByRef(Connection conn, String ref) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + ref)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static long countRows(Connection conn, String table) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + quoteCol(conn, table))) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static TableMeta snapshotTable(MetadataRepository repo, Connection conn, String table) throws Exception {
        List<ColumnsInfo> cols = loadSourceCols(repo, conn, table);
        List<String> pks = loadPks(repo, conn, table);
        Set<String> pkLower = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        pkLower.addAll(pks);
        String realName = table;
        for (ColumnsInfo c : cols) { if (c.getColName() != null) { break; } }
        List<ColMeta> list = new ArrayList<>();
        for (ColumnsInfo c : cols) {
            boolean auto = c.isIsAutoincrement();
            boolean gen = GeneratedColumnPolicy.isGeneratedColumn(c);
            list.add(new ColMeta(c.getColName(), c.getColType(), 0, c.getColLength(), c.getTypeP(),
                    c.getTypeS(), c.isIsNullable(), auto, gen, pkLower.contains(c.getColName().toLowerCase(Locale.ROOT))));
        }
        String foundName = findActualTableName(conn, table);
        if (foundName != null) realName = foundName;
        return new TableMeta(realName, list, pks);
    }

    private static String findActualTableName(Connection conn, String cand) throws SQLException {
        String[] tries = {cand, cand.toUpperCase(Locale.ROOT), cand.toLowerCase(Locale.ROOT)};
        for (String t : tries) {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT 1 FROM " + quoteCol(conn, t) + " WHERE 1=0")) {
                return t;
            } catch (SQLException ignored) {}
        }
        return null;
    }

    private static List<ColumnsInfo> loadTargetColumns(MetadataRepository repo, Connection conn, String table) throws SQLException {
        return loadSourceCols(repo, conn, table);
    }

    private static List<ColumnsInfo> loadSourceCols(MetadataRepository repo, Connection conn, String table) throws SQLException {
        for (String t : new String[]{table, table.toUpperCase(Locale.ROOT), table.toLowerCase(Locale.ROOT)}) {
            List<ColumnsInfo> c = repo.getColumns(conn, t);
            if (c != null && !c.isEmpty()) return c;
        }
        return List.of();
    }

    private static List<String> loadPks(MetadataRepository repo, Connection conn, String table) throws Exception {
        for (String t : new String[]{table, table.toUpperCase(Locale.ROOT), table.toLowerCase(Locale.ROOT)}) {
            List<String> p = repo.getPrimaryKeyColumns(conn, t);
            if (p != null && !p.isEmpty()) return p;
        }
        return List.of();
    }

    private static String diffKeys(Set<String> a, Set<String> b) {
        Set<String> d = new TreeSet<>(a);
        d.removeAll(b);
        return abbrev(d.toString(), 200);
    }

    private static void createSourceTables(Profile p, List<TableDef> defs) throws Exception {
        cleanupTables(p.base(), p.gbaseMode(), defs.stream().map(TableDef::name).toList());
        Connect sc = new Connect(p.base());
        if (p.gbaseMode() != null) setGbaseModeOnConn(sc, p.gbaseMode());
        try (Connection conn = openSession(sc, p.gbaseMode())) {
            conn.setAutoCommit(true);
            for (TableDef td : defs) {
                List<String> parts = new ArrayList<>();
                for (ColDef c : td.cols()) {
                    String line = c.name() + " " + c.ddlType();
                    if (!c.nullable() && !c.pk() && !c.generated()) line += " NOT NULL";
                    parts.add(line);
                }
                List<String> pkCols = td.cols().stream().filter(ColDef::pk).map(ColDef::name).toList();
                if (!pkCols.isEmpty()) parts.add("PRIMARY KEY (" + String.join(", ", pkCols) + ")");
                for (ColDef c : td.cols()) {
                    if (c.unique()) parts.add("UNIQUE (" + c.name() + ")");
                }
                if (td.extraDdl() != null && !td.extraDdl().isBlank()) parts.add(td.extraDdl());
                String sql = "CREATE TABLE " + td.name() + " (\n  " + String.join(",\n  ", parts) + "\n)";
                try (Statement st = conn.createStatement()) { st.execute(sql); }
                insertRows(conn, td);
            }
        }
    }

    private static void insertRows(Connection conn, TableDef td) throws SQLException {
        List<ColDef> insCols = td.insertCols();
        List<ColDef> nullableNone = insCols.stream().filter(c -> !c.nullable() && !c.pk()).toList();
        List<String> colNames = insCols.stream().map(ColDef::name).toList();
        StringBuilder q = new StringBuilder();
        for (int i = 0; i < colNames.size(); i++) { if (i > 0) q.append(','); q.append(quoteCol(conn, colNames.get(i))); }
        StringBuilder marks = new StringBuilder();
        for (int i = 0; i < colNames.size(); i++) { if (i > 0) marks.append(','); marks.append('?'); }
        String sql = "INSERT INTO " + quoteCol(conn, td.name()) + " (" + q + ") VALUES (" + marks + ")";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int rowIdx = 1; rowIdx <= 3; rowIdx++) {
                ps.clearParameters();
                for (int i = 0; i < insCols.size(); i++) {
                    ColDef c = insCols.get(i);
                    Object val;
                    if (rowIdx == 1) val = c.v1();
                    else if (rowIdx == 2) val = c.v2();
                    else {
                        if (c.pk() || !c.nullable()) val = c.pk() ? (c.kind() == Kind.DEC ? new BigDecimal(3) : 3L)
                                : (c.kind() == Kind.STR ? c.name().substring(0, Math.min(c.name().length(), 8)) + "_3"
                                : c.kind() == Kind.DEC ? new BigDecimal("3.5") : 3L);
                        else val = null;
                    }
                    if (val != null && c.kind() == Kind.LONG && val instanceof Long lv && lv > Integer.MAX_VALUE
                            && c.name().equalsIgnoreCase("id")) val = 3L;
                    bindInsert(ps, i + 1, c.kind(), val);
                }
                ps.executeUpdate();
            }
        }
    }

    private static void bindInsert(PreparedStatement ps, int idx, Kind kind, Object val) throws SQLException {
        if (val == null) { ps.setObject(idx, null); return; }
        switch (kind) {
            case LONG -> {
                if (val instanceof BigDecimal bd) ps.setBigDecimal(idx, bd);
                else ps.setLong(idx, ((Number) val).longValue());
            }
            case DEC -> ps.setBigDecimal(idx, val instanceof BigDecimal bd ? bd : new BigDecimal(val.toString()));
            case DOUBLE -> ps.setDouble(idx, ((Number) val).doubleValue());
            case STR, TIME -> ps.setString(idx, String.valueOf(val));
            case BYTES -> ps.setBytes(idx, (byte[]) val);
            case DATE -> ps.setDate(idx, val instanceof java.sql.Date d ? d : java.sql.Date.valueOf((LocalDate) val));
            case TS -> ps.setTimestamp(idx, val instanceof Timestamp t ? t : Timestamp.valueOf(val.toString()));
            case BOOL -> ps.setBoolean(idx, (Boolean) val);
            case INTERVAL -> ps.setString(idx, String.valueOf(val));
        }
    }

    private static void cleanupTables(Connect base, String gbaseMode, List<String> tableNames) throws Exception {
        Connect c = new Connect(base);
        if (gbaseMode != null) setGbaseModeOnConn(c, gbaseMode);
        List<String> rev = new ArrayList<>(tableNames);
        Collections.reverse(rev);
        try (Connection conn = openSession(c, gbaseMode)) {
            conn.setAutoCommit(true);
            for (String t : rev) {
                for (String cand : new String[]{t, t.toUpperCase(Locale.ROOT), t.toLowerCase(Locale.ROOT)}) {
                    try (Statement st = conn.createStatement()) {
                        st.execute("DROP TABLE " + cand);
                        break;
                    } catch (SQLException ignored) {}
                }
            }
        }
    }

    private static Connection openSession(Connect cfg, String gbaseMode) throws Exception {
        Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(new Connect(cfg));
        if (gbaseMode != null) setGbaseMode(conn, gbaseMode);
        return conn;
    }

    private static void setGbaseModeOnConn(Connect c, String mode) {
        c.setSqlmode("sqlmode=" + mode);
    }

    private static void setGbaseMode(Connection conn, String mode) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("SET ENVIRONMENT SQLMODE '" + mode + "'");
        }
    }

    private static String targetCatalog(Connect target, String gbaseMode, boolean srcIsGbase) {
        if ("GBASE 8S".equalsIgnoreCase(target.getDbtype())) return target.getCatalog();
        if ("MYSQL".equalsIgnoreCase(target.getDbtype())) return target.getCatalog();
        return null;
    }

    private static String sourceRefCatalog(Connect source) {
        DatabasePlatform p = PlatformResolvers.get().requirePlatform(source);
        return switch (p.catalogModel()) {
            case SCHEMA -> null;
            default -> source.getCatalog();
        };
    }

    private static String sourceRefSchema(Connect source) {
        DatabasePlatform p = PlatformResolvers.get().requirePlatform(source);
        if (p.catalogModel() == DatabasePlatform.CatalogModel.DATABASE) return null;
        String sc = source.getSessionCatalog();
        if (sc != null && !sc.isBlank()) return sc;
        return "ORACLE".equalsIgnoreCase(source.getDbtype()) && source.getUsername() != null
                ? source.getUsername().toUpperCase(Locale.ROOT) : source.getUsername();
    }

    private static void addObjectRefs(MetadataRepository repo, Connection conn, String scopeName,
                                      List<MigrationObjectRef> out, MetadataObjectKind kind,
                                      String catalog, String schema, Set<String> tableFilter) {
        try {
            List<MetadataObjectRef> refs = repo.getObjectReferences(conn, scopeName, kind);
            Set<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            if (refs == null) return;
            for (MetadataObjectRef r : refs) {
                if (r == null || r.name() == null || r.parent() == null) continue;
                if (!tableFilter.contains(r.parent().toLowerCase(Locale.ROOT))) continue;
                if (seen.add(r.name().toLowerCase(Locale.ROOT) + "|" + r.parent().toLowerCase(Locale.ROOT))) {
                    out.add(new MigrationObjectRef(catalog, schema, MigrationObjectRef.Kind.valueOf(kind.name()),
                            r.name(), null, r.parent()));
                }
            }
        } catch (Exception e) {
            System.out.println("[REF-WARN] " + kind + " refs: " + e.getMessage());
        }
    }

    private static CharacterLengthDefaults.Values targetCharDefaults(Connect target, String gbaseMode) {
        boolean hasMode = gbaseMode != null || CharacterLengthDefaults.hasSqlModeValue(target.getSqlmode())
                || "ORACLE".equalsIgnoreCase(target.getSqlmode()) || "MYSQL".equalsIgnoreCase(target.getSqlmode());
        return CharacterLengthDefaults.forTarget(target.getDbtype(), hasMode);
    }

    private static TableMigrationService.MigrationSummary invokeExecuteMigration(
            TableMigrationService service, TableMigrationService.MigrationRequest request) throws Exception {
        Class<?> sessionHolderClass = null;
        for (Class<?> candidate : TableMigrationService.class.getDeclaredClasses()) {
            if ("SessionHolder".equals(candidate.getSimpleName())) { sessionHolderClass = candidate; break; }
        }
        var constructor = sessionHolderClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object sessionHolder = constructor.newInstance();
        Method method = TableMigrationService.class.getDeclaredMethod(
                "executeMigration", TableMigrationService.MigrationRequest.class,
                TableMigrationService.ProgressListener.class, BackgroundSqlTask.class, sessionHolderClass);
        method.setAccessible(true);
        try {
            return (TableMigrationService.MigrationSummary) method.invoke(service, request, null,
                    new BackgroundSqlTask(), sessionHolder);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) throw ex;
            throw new Exception(cause);
        }
    }

    private static void initProfiles(Map<String, String> props) throws Exception {
        ConnectionServiceImpl cs = new ConnectionServiceImpl();
        Object[][] defs = {
                {"mysql", "db.mysql.connection", null, "MYSQL", "dbboys_mig_test"},
                {"oracle", "db.oracle.connection", null, "ORACLE", null},
                {"gbase8s_gbase", "db.gbase8s.connection", "gbase", "GBASE 8S", "gbasedb"},
                {"gbase8s_mysql", "db.gbase8s.mysql.connection", "mysql", "MYSQL", "gbasedb"},
                {"gbase8s_oracle", "db.gbase8s.oracle.connection", "oracle", "ORACLE", "gbasedb"}
        };
        for (Object[] d : defs) {
            String savedName = props.get(d[1]);
            Connect saved = null;
            for (Connect c : LocalDbRepository.getConnectLeafs()) {
                if (Objects.equals(c.getName(), savedName)) { saved = new Connect(c); break; }
            }
            if (saved == null) throw new IllegalStateException("Missing saved connection " + savedName);
            if (d[2] != null) clearDbLocale(saved);
            if (d[4] != null) { saved.setCatalog((String) d[4]); saved.setSessionCatalog((String) d[4]); }
            if (d[2] != null) saved.setSqlmode("sqlmode=" + d[2]);
            else if ("ORACLE".equals(d[3])) {
                try (Connection c = cs.getConnectionWithSessionInit(new Connect(saved))) {
                    String cur = c.getSchema();
                    saved.setSessionCatalog(cur != null ? cur : saved.getUsername());
                }
            }
            PROFILES.add(new Profile((String) d[0], saved, (String) d[2], (String) d[3]));
        }
    }

    private static String setProp(String propsJson, String name, String value) {
        org.json.JSONArray arr = new org.json.JSONArray(propsJson == null ? "[]" : propsJson);
        boolean found = false;
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o != null && name.equalsIgnoreCase(o.optString("propName"))) {
                o.put("propValue", value);
                found = true;
            }
        }
        if (!found) arr.put(new org.json.JSONObject().put("propName", name).put("propValue", value));
        return arr.toString();
    }

    private static void clearDbLocale(Connect c) {
        org.json.JSONArray arr = new org.json.JSONArray(c.getProps() == null ? "[]" : c.getProps());
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o != null && "DB_LOCALE".equalsIgnoreCase(o.optString("propName"))) o.put("propValue", "");
        }
        c.setProps(arr.toString());
    }

    private static void ensureMySqlTestDb(Map<String, String> props) throws Exception {
        String name = props.get("db.mysql.connection");
        for (Connect c : LocalDbRepository.getConnectLeafs()) {
            if (Objects.equals(c.getName(), name)) {
                try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(new Connect(c)); Statement st = conn.createStatement()) {
                    st.execute("CREATE DATABASE IF NOT EXISTS dbboys_mig_test DEFAULT CHARACTER SET utf8mb4");
                }
                return;
            }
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

    private static Map<String, List<TableDef>> buildSourceDefs() {
        Map<String, List<TableDef>> map = new HashMap<>();
        map.put("mysql", List.of(mysqlParent(), mysqlAllType(), mysqlAuto()));
        map.put("oracle", List.of(oracleParent(), oracleAllType(), oracleLongRaw()));
        map.put("gbase8s_gbase", List.of(gbaseParentFor("mig_ft_gg_parent"), gbaseGbaseType(), gbaseGbaseExt()));
        map.put("gbase8s_mysql", List.of(gbaseParentFor("mig_ft_gm_parent"), renameTable(gbaseMysqlType(), "mig_ft_gm_type")));
        map.put("gbase8s_oracle", List.of(renameTable(gbaseOracleType(), "mig_ft_go_type")));
        return map;
    }

    private static TableDef mysqlParent() {
        return new TableDef("mig_ft_my_parent", List.of(
                cd("id", "INT", Kind.LONG, 1L, 2L, false, true),
                cd("p_name", "VARCHAR(32)", Kind.STR, "p甲", "p乙", false, false)
        ), null);
    }

    private static TableDef mysqlAllType() {
        List<ColDef> c = new ArrayList<>();
        c.add(cd("id", "BIGINT", Kind.LONG, 1L, 2L, false, true));
        c.add(cd("p_id", "INT", Kind.LONG, 1L, 2L, true, false));
        c.add(cd("u_code", "VARCHAR(32)", Kind.STR, "U001", "U002", false, false));
        c.add(cd("t_tinyint", "TINYINT", Kind.LONG, -12L, 120L, true, false));
        c.add(cd("t_utinyint", "TINYINT UNSIGNED", Kind.DEC, new BigDecimal(200), new BigDecimal(255), true, false));
        c.add(cd("t_smallint", "SMALLINT", Kind.LONG, -32000L, 32767L, true, false));
        c.add(cd("t_usmallint", "SMALLINT UNSIGNED", Kind.DEC, new BigDecimal(65000), new BigDecimal(65535), true, false));
        c.add(cd("t_mediumint", "MEDIUMINT", Kind.LONG, -8000000L, 8000000L, true, false));
        c.add(cd("t_umediumint", "MEDIUMINT UNSIGNED", Kind.DEC, new BigDecimal(16000000), new BigDecimal(16777215), true, false));
        c.add(cd("t_int", "INT", Kind.LONG, -123456L, 987654L, true, false));
        c.add(cd("t_uint", "INT UNSIGNED", Kind.DEC, new BigDecimal(4000000000L), new BigDecimal(4294967295L), true, false));
        c.add(cd("t_bigint", "BIGINT", Kind.LONG, -9000000000000L, 9000000000000L, true, false));
        c.add(cd("t_ubigint", "BIGINT UNSIGNED", Kind.DEC, new BigDecimal("18446744073709551615"), new BigDecimal("18000000000000000000"), true, false));
        c.add(cd("t_float", "FLOAT", Kind.DOUBLE, 3.25d, -7.5d, true, false));
        c.add(cd("t_double", "DOUBLE", Kind.DOUBLE, 2.718281828, -3.14159265, true, false));
        c.add(cd("t_dec", "DECIMAL(18,4)", Kind.DEC, new BigDecimal("123456.7890"), new BigDecimal("-123.0001"), true, false));
        c.add(cd("t_dec30", "DECIMAL(30,8)", Kind.DEC, new BigDecimal("123456789012.12345678"), new BigDecimal("-42.50000001"), true, false));
        c.add(cd("t_bit1", "BIT(1)", Kind.BYTES, new byte[]{1}, new byte[]{0}, true, false));
        c.add(cd("t_bit8", "BIT(8)", Kind.BYTES, new byte[]{(byte) 0xAA}, new byte[]{0x0F}, true, false));
        c.add(cd("t_bool", "BOOLEAN", Kind.BOOL, true, false, true, false));
        c.add(cd("t_char", "CHAR(10)", Kind.STR, "中文Char", "abc", true, false));
        c.add(cd("t_varchar", "VARCHAR(64)", Kind.STR, "中文VARCHAR'引号'", "second value", true, false));
        c.add(cd("t_binary", "BINARY(8)", Kind.BYTES, new byte[]{0x42, 0x49, 0x4E, 1, 2, 3, 4, 5}, new byte[]{9, 8, 7, 6, 5, 4, 3, 2}, true, false));
        c.add(cd("t_varbinary", "VARBINARY(32)", Kind.BYTES, new byte[]{1, (byte) 255, 127}, new byte[]{85, 17}, true, false));
        c.add(cd("t_tinytext", "TINYTEXT", Kind.STR, "tiny-文本", "tiny-2", true, false));
        c.add(cd("t_text", "TEXT", Kind.STR, "text body 中文", "text body 2", true, false));
        c.add(cd("t_mediumtext", "MEDIUMTEXT", Kind.STR, "medium text body", "medium 2", true, false));
        c.add(cd("t_longtext", "LONGTEXT", Kind.STR, repeat("LONG文本ABC123", 1500), "long text 2", true, false));
        c.add(cd("t_tinyblob", "TINYBLOB", Kind.BYTES, new byte[]{1, 2, 3}, new byte[]{4, 5}, true, false));
        c.add(cd("t_blob", "BLOB", Kind.BYTES, patternBytes(6000), new byte[]{1, 2, 3, 4}, true, false));
        c.add(cd("t_mediumblob", "MEDIUMBLOB", Kind.BYTES, new byte[]{9, 9, 1}, new byte[]{8, 8, 2}, true, false));
        c.add(cd("t_longblob", "LONGBLOB", Kind.BYTES, patternBytes(15000), new byte[]{7, 6, 5}, true, false));
        c.add(cd("t_enum", "ENUM('small','medium','large')", Kind.STR, "medium", "large", true, false));
        c.add(cd("t_set", "SET('read','write','exec')", Kind.STR, "read,write", "exec", true, false));
        c.add(cd("t_date", "DATE", Kind.DATE, LocalDate.of(2024, 2, 29), LocalDate.of(2099, 12, 31), true, false));
        c.add(cd("t_time", "TIME", Kind.TIME, "10:20:30", "23:59:59", true, false));
        c.add(cd("t_time6", "TIME(6)", Kind.TIME, "01:02:03.123456", "23:59:58.999999", true, false));
        c.add(cd("t_dt", "DATETIME", Kind.TS, "2024-05-20 10:20:30", "2099-12-31 23:59:58", true, false));
        c.add(cd("t_dt3", "DATETIME(3)", Kind.TS, "2024-05-20 10:20:30.123", "2099-12-31 23:59:58.456", true, false));
        c.add(cd("t_dt6", "DATETIME(6)", Kind.TS, "2024-05-20 10:20:30.123456", "2099-12-31 23:59:58.654321", true, false));
        c.add(cd("t_ts", "TIMESTAMP", Kind.TS, "2024-05-20 10:20:30", "2030-12-31 23:59:58", true, false));
        c.add(cd("t_ts6", "TIMESTAMP(6)", Kind.TS, "2024-05-20 10:20:30.123456", "2030-12-31 23:59:58.654321", true, false));
        c.add(cd("t_year", "YEAR", Kind.LONG, 2024L, 2026L, true, false));
        c.add(cd("t_json", "JSON", Kind.STR, "{\"k\":1,\"n\":2}", "{\"k\":3,\"n\":-4}", true, false));
        c.add(new ColDef("t_sum", "INT GENERATED ALWAYS AS (t_int + t_smallint) STORED",
                Kind.LONG, null, null, true, false, false, true));
        return new TableDef("mig_ft_my_type", c, "FOREIGN KEY (p_id) REFERENCES mig_ft_my_parent(id) ON DELETE SET NULL");
    }

    private static TableDef mysqlAuto() {
        return new TableDef("mig_ft_my_auto", List.of(
                cd("id", "BIGINT AUTO_INCREMENT", Kind.LONG, 11L, 12L, false, true),
                cd("v", "VARCHAR(32)", Kind.STR, "auto-1", "auto-2", false, false)
        ), null);
    }

    private static TableDef oracleParent() {
        return new TableDef("MIG_FT_OR_PARENT", List.of(
                cd("ID", "NUMBER(10)", Kind.LONG, 1L, 2L, false, true),
                cd("P_NAME", "VARCHAR2(32)", Kind.STR, "p甲", "p乙", false, false)
        ), null);
    }

    private static TableDef oracleAllType() {
        List<ColDef> c = new ArrayList<>();
        c.add(cd("ID", "NUMBER(19)", Kind.LONG, 1L, 2L, false, true));
        c.add(cd("P_ID", "NUMBER(10)", Kind.LONG, 1L, 2L, true, false));
        c.add(cd("U_CODE", "VARCHAR2(32)", Kind.STR, "U001", "U002", false, false));
        c.add(cd("N_P4", "NUMBER(4)", Kind.LONG, -1234L, 2345L, true, false));
        c.add(cd("N_P10", "NUMBER(10)", Kind.LONG, 123456L, -987654L, true, false));
        c.add(cd("N_P18", "NUMBER(18)", Kind.LONG, 123456789012345L, -123456789012345L, true, false));
        c.add(cd("N_DEC", "NUMBER(18,4)", Kind.DEC, new BigDecimal("98765.4321"), new BigDecimal("-0.0001"), true, false));
        c.add(cd("N_FREE", "NUMBER", Kind.DEC, new BigDecimal("-123456.789"), new BigDecimal("0.00098765"), true, false));
        c.add(cd("N_NEG", "NUMBER(5,-2)", Kind.DEC, new BigDecimal("12300"), new BigDecimal("-45600"), true, false));
        c.add(cd("N_3838", "NUMBER(38,38)", Kind.DEC, new BigDecimal("0.125"), new BigDecimal("-0.375"), true, false));
        c.add(cd("T_BF", "BINARY_FLOAT", Kind.DOUBLE, 1.5d, -3.25d, true, false));
        c.add(cd("T_BD", "BINARY_DOUBLE", Kind.DOUBLE, 2.5d, -7.75d, true, false));
        c.add(cd("T_FLOAT10", "FLOAT(10)", Kind.DOUBLE, 3.5d, -1.5d, true, false));
        c.add(cd("T_DP", "DOUBLE PRECISION", Kind.DOUBLE, 6.25d, -0.625d, true, false));
        c.add(cd("T_REAL", "REAL", Kind.DOUBLE, 1.75d, 0.75d, true, false));
        c.add(cd("T_CHAR", "CHAR(10)", Kind.STR, "甲乙丙", "Edge", true, false));
        c.add(cd("T_NCHAR", "NCHAR(10)", Kind.STR, "丁戊己", "EdgeN", true, false));
        c.add(cd("T_VC2", "VARCHAR2(64)", Kind.STR, "中文VARCHAR与英文abc", "Quotes 'inside' value", true, false));
        c.add(cd("T_NVC2", "NVARCHAR2(64)", Kind.STR, "中文NVARCHAR混排", "Unicode-NCHAR-123", true, false));
        c.add(cd("T_VC_CHAR", "VARCHAR2(64 CHAR)", Kind.STR, "字符语义中文", "Char length value", true, false));
        c.add(cd("T_VC_BYTE", "VARCHAR2(100 BYTE)", Kind.STR, "字节语义中文", "Byte length value", true, false));
        c.add(cd("T_RAW", "RAW(32)", Kind.BYTES, new byte[]{0, (byte) 255, (byte) 222, (byte) 173}, new byte[]{(byte) 255, (byte) 255, 1, 2}, true, false));
        c.add(cd("T_BLOB", "BLOB", Kind.BYTES, patternBytes(10000), new byte[]{(byte) 255, (byte) 238, 0, 0, (byte) 170}, true, false));
        c.add(cd("T_CLOB", "CLOB", Kind.STR, repeat("CLOB中文O'Reilly", 1400), "Multi-line CLOB\nsecond line", true, false));
        c.add(cd("T_NCLOB", "NCLOB", Kind.STR, "NCLOB国家字符内容", "NCLOB-line2\nline3", true, false));
        c.add(cd("T_LONG", "LONG", Kind.STR, "LONG遗留大文本中文 12345", "Another LONG value 67890", true, false));
        c.add(cd("T_DATE", "DATE", Kind.TS, "2024-02-29 13:24:35", "2099-12-31 23:59:58", true, false));
        c.add(cd("T_TS", "TIMESTAMP", Kind.TS, "2024-02-29 12:34:56", "2099-12-31 23:59:58", true, false));
        c.add(cd("T_TS1", "TIMESTAMP(1)", Kind.TS, "2024-02-29 12:34:56.1", "2099-12-31 23:59:58.9", true, false));
        c.add(cd("T_TS6", "TIMESTAMP(6)", Kind.TS, "2024-02-29 12:34:56.123456", "2099-12-31 23:59:58.123456", true, false));
        c.add(cd("T_TS9", "TIMESTAMP(9)", Kind.TS, "2024-02-29 12:34:56.123456", "2099-12-31 23:59:59.000000001", true, false));
        c.add(cd("T_TSTZ", "TIMESTAMP WITH TIME ZONE", Kind.TS, "2024-05-20 10:20:30.123456", "2024-01-15 08:15:00.5", true, false));
        c.add(cd("T_TSLTZ", "TIMESTAMP WITH LOCAL TIME ZONE", Kind.TS, "2024-05-20 14:30:00", "2024-01-15 08:15:00", true, false));
        c.add(cd("T_IYM", "INTERVAL YEAR TO MONTH", Kind.INTERVAL, "2-6", "-1-11", true, false));
        c.add(cd("T_IDS", "INTERVAL DAY(2) TO SECOND(3)", Kind.INTERVAL, "12 23:59:59.125", "-3 04:05:06.5", true, false));
        c.add(new ColDef("T_GEN", "NUMBER GENERATED ALWAYS AS (N_P10 + 100) VIRTUAL",
                Kind.DEC, null, null, true, false, false, true));
        return new TableDef("MIG_FT_OR_TYPE", c,
                "CONSTRAINT FK_MFT_TYPE_P FOREIGN KEY (P_ID) REFERENCES MIG_FT_OR_PARENT(ID)");
    }

    private static TableDef oracleLongRaw() {
        return new TableDef("MIG_FT_OR_LRAW", List.of(
                cd("ID", "NUMBER(10)", Kind.LONG, 1L, 2L, false, true),
                cd("CODE", "VARCHAR2(32)", Kind.STR, "lr-a", "lr-b", false, false),
                cd("T_LONG_RAW", "LONG RAW", Kind.BYTES, new byte[]{0, 17, 34, 51, (byte) 255}, new byte[]{(byte) 254, (byte) 237, 12}, true, false)
        ), null);
    }

    private static TableDef gbaseParentFor(String tableName) {
        return new TableDef(tableName, List.of(
                cd("id", "INT", Kind.LONG, 1L, 2L, false, true),
                cd("p_name", "VARCHAR(32)", Kind.STR, "p1", "p2", false, false)
        ), null);
    }

    private static TableDef gbaseGbaseType() {
        List<ColDef> c = new ArrayList<>();
        c.add(cd("id", "INT", Kind.LONG, 1L, 2L, false, true));
        c.add(cd("u_code", "VARCHAR(32)", Kind.STR, "U001", "U002", false, false));
        c.add(cd("t_tinyint", "TINYINT", Kind.LONG, 5L, 120L, true, false));
        c.add(cd("t_smallint", "SMALLINT", Kind.LONG, 12345L, -32000L, true, false));
        c.add(cd("t_int", "INTEGER", Kind.LONG, 1000L, -2000L, true, false));
        c.add(cd("t_bigint", "BIGINT", Kind.LONG, 9223372036854770000L, -9223372036854770000L, true, false));
        c.add(cd("t_int8", "INT8", Kind.LONG, 1234567890123L, -1234567890123L, true, false));
        c.add(cd("t_dec", "DECIMAL(18,4)", Kind.DEC, new BigDecimal("99999.1234"), new BigDecimal("-12.0001"), true, false));
        c.add(cd("t_num", "NUMERIC(12,3)", Kind.DEC, new BigDecimal("123.456"), new BigDecimal("-45.125"), true, false));
        c.add(cd("t_money", "MONEY", Kind.DEC, new BigDecimal("12.34"), new BigDecimal("99.01"), true, false));
        c.add(cd("t_float", "FLOAT", Kind.DOUBLE, 3.25d, -8.5d, true, false));
        c.add(cd("t_smallfloat", "SMALLFLOAT", Kind.DOUBLE, 2.5d, -1.25d, true, false));
        c.add(cd("t_char", "CHAR(10)", Kind.STR, "中文Char", "abc", true, false));
        c.add(cd("t_varchar", "VARCHAR(64)", Kind.STR, "中文VARCHAR", "varchar b", true, false));
        c.add(cd("t_lvarchar", "LVARCHAR(64)", Kind.STR, "lvarchar a", "lvarchar b", true, false));
        c.add(cd("t_varchar2", "VARCHAR2(64)", Kind.STR, "vc2-a", "vc2-b", true, false));
        c.add(cd("t_nchar", "NCHAR(10)", Kind.STR, "国字", "NCH", true, false));
        c.add(cd("t_nvarchar", "NVARCHAR(64)", Kind.STR, "nv-a", "nv-b", true, false));
        c.add(cd("t_nvarchar2", "NVARCHAR2(64)", Kind.STR, "nv2-a", "nv2-b", true, false));
        c.add(cd("t_date", "DATE", Kind.DATE, LocalDate.of(2024, 5, 20), LocalDate.of(2025, 1, 1), true, false));
        c.add(cd("t_dt", "DATETIME YEAR TO SECOND", Kind.TS, "2024-05-20 10:20:30", "2025-12-31 23:59:59", true, false));
        c.add(cd("t_dtf5", "DATETIME YEAR TO FRACTION(5)", Kind.TS, "2024-05-20 10:20:30.12345", "2025-12-31 23:59:59.54321", true, false));
        c.add(cd("t_bool", "BOOLEAN", Kind.BOOL, true, false, true, false));
        c.add(cd("t_text", "TEXT", Kind.STR, "gbase text 中文 a", "gbase text b", true, false));
        c.add(cd("t_byte", "BYTE", Kind.BYTES, new byte[]{1, 2, 3, 4}, new byte[]{(byte) 254, (byte) 253}, true, false));
        c.add(cd("t_blob", "BLOB", Kind.BYTES, patternBytes(6000), new byte[]{5, 6, 7}, true, false));
        c.add(cd("t_json", "JSON", Kind.STR, "{\"k\":1}", "{\"k\":2}", true, false));
        return new TableDef("mig_ft_gg_type", c, null);
    }

    private static TableDef gbaseGbaseExt() {
        return new TableDef("mig_ft_gg_ext", List.of(
                cd("id", "INT", Kind.LONG, 1L, 2L, false, true),
                cd("t_dt3", "DATETIME YEAR TO FRACTION(3)", Kind.TS, "2024-05-20 10:20:30.123", "2024-12-31 23:59:59.999", true, false),
                cd("t_clob", "CLOB", Kind.STR, "clob text a", "clob text b", true, false),
                cd("t_clob2", "CLOB2", Kind.STR, "clob2 text a", "clob2 text b", true, false),
                cd("t_iym", "INTERVAL YEAR TO MONTH", Kind.INTERVAL, "2-6", "-1-11", true, false),
                cd("t_ids", "INTERVAL DAY(4) TO FRACTION(3)", Kind.INTERVAL, "12 23:59:59.125", "-3 04:05:06.500", true, false),
                cd("t_bson", "BSON", Kind.STR, null, null, true, false)
        ), null);
    }

    private static TableDef gbaseMysqlType() {
        List<ColDef> c = new ArrayList<>();
        c.add(cd("id", "INT", Kind.LONG, 1L, 2L, false, true));
        c.add(cd("u_code", "VARCHAR(32)", Kind.STR, "U001", "U002", false, false));
        c.add(cd("t_tinyint", "TINYINT", Kind.LONG, 3L, 120L, true, false));
        c.add(cd("t_ubigint", "BIGINT UNSIGNED", Kind.DEC, new BigDecimal("18446744073709551615"), new BigDecimal("123456789"), true, false));
        c.add(cd("t_int", "INT", Kind.LONG, 12345L, -54321L, true, false));
        c.add(cd("t_dec", "DECIMAL(10,2)", Kind.DEC, new BigDecimal("12.50"), new BigDecimal("25.75"), true, false));
        c.add(cd("t_float", "FLOAT", Kind.DOUBLE, 1.25d, 3.5d, true, false));
        c.add(cd("t_double", "DOUBLE", Kind.DOUBLE, 2.5d, -4.75d, true, false));
        c.add(cd("t_varchar", "VARCHAR(64)", Kind.STR, "m-a", "m-b", true, false));
        c.add(cd("t_time", "TIME", Kind.TIME, "08:30:00", "19:45:30", true, false));
        c.add(cd("t_time6", "TIME(6)", Kind.TIME, "08:30:00.123456", "19:45:30.654321", true, false));
        c.add(cd("t_dt", "DATETIME", Kind.TS, "2024-05-20 10:20:30", "2025-06-21 11:21:31", true, false));
        c.add(cd("t_dt6", "DATETIME(6)", Kind.TS, "2024-05-20 10:20:30.123456", "2025-06-21 11:21:31.654321", true, false));
        c.add(cd("t_year", "YEAR", Kind.LONG, 2024L, 2025L, true, false));
        c.add(cd("t_longtext", "LONGTEXT", Kind.STR, repeat("mysql-mode-text-", 800), "mt2", true, false));
        c.add(cd("t_blob", "BLOB", Kind.BYTES, patternBytes(5000), new byte[]{1, 3, 5}, true, false));
        c.add(cd("t_bool", "BOOLEAN", Kind.BOOL, true, false, true, false));
        c.add(cd("t_json", "JSON", Kind.STR, "{\"m\":1}", "{\"m\":2}", true, false));
        return new TableDef("mig_ft_type", c, null);
    }

    private static TableDef gbaseOracleType() {
        List<ColDef> c = new ArrayList<>();
        c.add(cd("id", "NUMBER(10)", Kind.LONG, 1L, 2L, false, true));
        c.add(cd("u_code", "VARCHAR2(32)", Kind.STR, "U001", "U002", false, false));
        c.add(cd("t_num", "NUMBER(18,4)", Kind.DEC, new BigDecimal("12345.6789"), new BigDecimal("-12.34"), true, false));
        c.add(cd("t_int", "INT", Kind.LONG, 100L, 200L, true, false));
        c.add(cd("t_dec", "DECIMAL(12,3)", Kind.DEC, new BigDecimal("123.456"), new BigDecimal("789.012"), true, false));
        c.add(cd("t_float", "FLOAT", Kind.DOUBLE, 3.5d, 6.25d, true, false));
        c.add(cd("t_vc", "VARCHAR2(64)", Kind.STR, "ora-mode-vc-a", "ora-mode-vc-b", true, false));
        c.add(cd("t_nvc", "NVARCHAR2(64)", Kind.STR, "中文nvc", "中文nvc2", true, false));
        c.add(cd("t_ch", "CHAR(10)", Kind.STR, "abc", "def", true, false));
        c.add(cd("t_date", "DATE", Kind.DATE, LocalDate.of(2024, 5, 20), LocalDate.of(2024, 6, 1), true, false));
        c.add(cd("t_dt", "DATETIME YEAR TO SECOND", Kind.TS, "2024-05-20 10:20:30", "2024-06-01 12:00:00", true, false));
        c.add(cd("t_dtf", "DATETIME YEAR TO FRACTION(5)", Kind.TS, "2024-05-20 10:20:30.12345", "2024-06-01 12:00:00.00001", true, false));
        c.add(cd("t_byte", "BYTE", Kind.BYTES, new byte[]{1, 2, 3}, new byte[]{4, 5}, true, false));
        c.add(cd("t_blob", "BLOB", Kind.BYTES, patternBytes(5000), new byte[]{9, 8}, true, false));
        c.add(cd("t_clob", "CLOB", Kind.STR, "ora-mode-clob-a", "ora-mode-clob-b", true, false));
        c.add(cd("t_bool", "BOOLEAN", Kind.BOOL, true, false, true, false));
        c.add(cd("t_json", "JSON", Kind.STR, "{\"o\":1}", "{\"o\":2}", true, false));
        c.add(cd("t_iym", "INTERVAL YEAR TO MONTH", Kind.INTERVAL, "1-6", "-2-3", true, false));
        c.add(cd("t_ids", "INTERVAL DAY(4) TO FRACTION(3)", Kind.INTERVAL, "5 10:20:30.250", "-1 02:03:04.125", true, false));
        return new TableDef("mig_ft_type", c, null);
    }

    private static TableDef renameTable(TableDef t, String name) {
        return new TableDef(name, t.cols(), t.extraDdl());
    }

    private static ColDef cd(String name, String ddlType, Kind kind, Object v1, Object v2, boolean nullable, boolean pk) {
        return new ColDef(name, ddlType, kind, v1, v2, nullable, pk, false, false);
    }

    private static String repeat(String s, int times) {
        StringBuilder sb = new StringBuilder(s.length() * times);
        for (int i = 0; i < times; i++) sb.append(s);
        return sb.toString();
    }

    private static byte[] patternBytes(int len) {
        byte[] b = new byte[len];
        for (int i = 0; i < len; i++) b[i] = (byte) ((i * 31 + 7) & 0xFF);
        return b;
    }

    private static String compactJson(String s) {
        StringBuilder out = new StringBuilder(s.length());
        boolean inStr = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"' && (i == 0 || s.charAt(i - 1) != '\\')) inStr = !inStr;
            if (!inStr && Character.isWhitespace(ch)) continue;
            out.append(ch);
        }
        return out.toString();
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
        return sb.toString();
    }

    private static String csv(String s) {
        if (s == null) return "";
        String t = s.replace("\"", "\"\"");
        return t.contains(",") || t.contains("\"") || t.contains("\n") ? "\"" + t + "\"" : t;
    }

    private static String abbrev(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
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
}
