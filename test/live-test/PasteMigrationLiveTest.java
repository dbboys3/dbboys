import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.model.Connect;
import com.dbboys.service.ddl.TableDdlConverter;
import com.dbboys.service.migration.MigrationConnectInfo;
import com.dbboys.service.migration.TableMigrationService;
import com.dbboys.model.MigrationObjectRef;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 粘贴/迁移 live 测试：
 * 源 [192.168.17.150_1521]_19c（Oracle 19c）、[192.168.17.111_9088]_mysq（mysql 模式库）；
 * 目标 [..]_gbase/[..]_oracle/[..]_mysq（GBase 8S 三种模式库）。
 * P1-P3 走粘贴转换链路（TableDdlConverter + 执行）；M1-M4 走迁移引擎（TableMigrationService）。
 * 在每个目标库会 DROP/重建 DD_LT_* 测试表，测试结束保留供人工检查。
 */
public class PasteMigrationLiveTest {

    private static ConnectionServiceImpl CS;

    public static void main(String[] args) throws Exception {
        Map<String, Connect> connects = new LinkedHashMap<>();
        for (Connect c : LocalDbRepository.getConnectLeafs()) {
            if (c.getName() != null) {
                connects.put(c.getName(), c);
            }
        }
        Connect oracle = connects.get("[192.168.17.150_1521]_19c");
        Connect gbase = connects.get("[192.168.17.111_9088]_gbase");
        Connect gOracle = connects.get("[192.168.17.111_9088]_oracle");
        Connect mysq = connects.get("[192.168.17.111_9088]_mysql");
        if (oracle == null || gbase == null || gOracle == null || mysq == null) {
            System.out.println("missing connects, found: " + connects.keySet());
            return;
        }
        AppContext.init();
        CS = new ConnectionServiceImpl();

        System.out.println("[catalog] oracle=" + catalogOf(oracle)
                + " gbase=" + catalogOf(gbase)
                + " oracle-mode=" + catalogOf(gOracle)
                + " mysq=" + catalogOf(mysq));

        setupOracleSource(oracle);
        setupMysqlSource(mysq);

        pasteFlow("P1 oracle->oracle-mode", oracle, gOracle, "DB_LT_EMP", "DD_LT_P1");
        pasteFlow("P2 oracle->mysql-mode", oracle, mysq, "DB_LT_EMP", "DD_LT_P2");
        pasteFlow("P3 oracle->gbase-mode", oracle, gbase, "DB_LT_EMP", "DD_LT_P3");

        migrate("M1 oracle->oracle-mode", oracle, gOracle, "DB_LT_EMP", "DD_LT_M1");
        migrate("M2 oracle->mysql-mode", oracle, mysq, "DB_LT_EMP", "DD_LT_M2");
        migrate("M3 mysq->oracle-mode", mysq, gOracle, "dd_lt_emp", "dd_lt_m3");
        migrate("M4 mysq->mysq", mysq, mysq, "dd_lt_emp", "dd_lt_m4");
        System.exit(0);
    }

    // ------------------------------------------------------------------
    // 粘贴链路：TableDdlConverter 转换 + 裸连接执行（与 TableCopyPasteHandler 同口径）
    // ------------------------------------------------------------------
    private static void pasteFlow(String label, Connect src, Connect dst,
                                  String srcTable, String dstTable) {
        try {
            DatabasePlatform sourcePlatform = PlatformResolvers.get().requirePlatform(src);
            String sourceDbName = sourceDbName(src);
            String sourceType = MigrationConnectInfo.sourceMappingType(src);
            String targetType = MigrationConnectInfo.resolveTargetMappingType(dst, catalogOf(dst), null);
            TableDdlConverter.ConvertedDdl conv;
            try (Connection srcConn = CS.getConnectionWithSessionInit(new Connect(src))) {
                String srcEffective = MigrationConnectInfo.resolveSourceEffectiveType(src, srcConn);
                boolean nativeReplay = MigrationConnectInfo.canReplayNativeTableDdl(
                        src, dst, targetType, srcEffective);
                conv = TableDdlConverter.convert(srcConn, sourcePlatform, sourceDbName,
                        sourceType, targetType, srcEffective, nativeReplay, srcTable, dstTable,
                        MigrationConnectInfo.usesOracleQuotedIdentifiers(dst, targetType));
            }
            String oneLine = conv.script().replaceAll("\\s+", " ").trim();
            System.out.println("[" + label + "] targetType=" + targetType
                    + " script=" + abbrev(oneLine, 160));
            dropQuietly(dst, dstTable);
            try (Connection dstConn = CS.createConnection(new Connect(dst))) {
                for (String st : TableDdlConverter.executableStatements(conv.script())) {
                    execute(dstConn, st);
                }
                for (String st : conv.deferredStatements()) {
                    execute(dstConn, st);
                }
                String type = columnTypeName(dstConn, dstTable, 2);
                int rows = countRows(dstConn, dstTable);
                System.out.println("[" + label + "] PASS create ok, col2Type=" + type + ", rows=" + rows);
            }
        } catch (Exception e) {
            System.out.println("[" + label + "] FAIL " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 迁移链路：完整引擎（DDL + 数据）
    // ------------------------------------------------------------------
    private static void migrate(String label, Connect src, Connect dst,
                                String srcTable, String dstTable) {
        try {
            String targetDb = catalogOf(dst);
            dropQuietly(dst, dstTable);
            String refCatalog = isSchemaModel(src) ? null : catalogOf(src);
            String refSchema = isSchemaModel(src) ? src.getUsername() : null;
            MigrationObjectRef ref = new MigrationObjectRef(
                    refCatalog, refSchema, MigrationObjectRef.Kind.TABLE, srcTable, null);
            TableMigrationService.MigrationRequest request = new TableMigrationService.MigrationRequest(
                    src, dst, targetDb, null, List.of(ref),
                    true, true, true, false, 4, 4, Map.of(),
                    Map.of(srcTable, dstTable));
            TableMigrationService service = new TableMigrationService();
            TableMigrationService.MigrationSummary summary = invokeExecuteMigration(service, request);
            for (TableMigrationService.ItemResult r : summary.results()) {
                System.out.println("    [engine] " + r.status() + " " + r.object().displayName()
                        + " rows=" + r.rowsCopied()
                        + (r.message() == null ? "" : " msg=" + abbrev(r.message(), 200))
                        + (r.errorSql() == null ? "" : " sql=" + abbrev(r.errorSql(), 120)));
            }
            // headless 环境 Task.getValue/getException 需要 FX toolkit，不可用；
            // 直接以目标库状态验证：表不存在抛异常走 FAIL，行数与类型打印出来人工核对
            try (Connection dstConn = CS.createConnection(new Connect(dst))) {
                int rows = countRows(dstConn, dstTable);
                String type = columnTypeName(dstConn, dstTable, 2);
                System.out.println("[" + label + "] " + (rows == 2 ? "PASS" : "FAIL")
                        + " rows=" + rows + " col2Type=" + type);
            }
        } catch (Exception e) {
            System.out.println("[" + label + "] FAIL " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 源表准备
    // ------------------------------------------------------------------
    private static void setupOracleSource(Connect oracle) throws Exception {
        try (Connection conn = CS.createConnection(new Connect(oracle))) {
            execQuietly(conn, "DROP TABLE DB_LT_EMP");
            execute(conn, "CREATE TABLE DB_LT_EMP ("
                    + "ID NUMBER PRIMARY KEY, "
                    + "NAME VARCHAR2(50), "
                    + "SAL NUMBER(10,2), "
                    + "HIRE_DATE DATE)");
            execute(conn, "INSERT INTO DB_LT_EMP VALUES (1,'alice',1000.5,SYSDATE)");
            execute(conn, "INSERT INTO DB_LT_EMP VALUES (2,'bob',2000.75,SYSDATE)");
        }
        System.out.println("[setup] oracle DB_LT_EMP ready");
    }

    private static void setupMysqlSource(Connect mysq) throws Exception {
        try (Connection conn = CS.createConnection(new Connect(mysq))) {
            execQuietly(conn, "DROP TABLE dd_lt_emp");
            execute(conn, "CREATE TABLE dd_lt_emp ("
                    + "id DECIMAL(8) NOT NULL, "
                    + "name VARCHAR(50), "
                    + "note VARCHAR(100), "
                    + "PRIMARY KEY(id))");
            execute(conn, "INSERT INTO dd_lt_emp VALUES (1,'alice','n1')");
            execute(conn, "INSERT INTO dd_lt_emp VALUES (2,'bob','n2')");
        }
        System.out.println("[setup] mysq dd_lt_emp ready");
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------
    private static boolean isSchemaModel(Connect connect) {
        try {
            return PlatformResolvers.get().requirePlatform(connect).catalogModel()
                    != DatabasePlatform.CatalogModel.DATABASE;
        } catch (Exception e) {
            return false;
        }
    }

    private static String sourceDbName(Connect connect) {
        return isSchemaModel(connect) ? connect.getUsername() : catalogOf(connect);
    }

    private static String catalogOf(Connect connect) {
        // GBase 8S 的 URL 库由 sessionCatalog 承载，conn.getCatalog 未必可靠，取连接配置值
        String session = connect.getSessionCatalog();
        if (session != null && !session.isBlank()) {
            return session.trim();
        }
        String catalog = connect.getCatalog();
        return catalog == null ? "" : catalog.trim();
    }

    private static void dropQuietly(Connect connect, String table) {
        try (Connection conn = CS.createConnection(new Connect(connect))) {
            execQuietly(conn, "DROP TABLE " + table);
            if (!conn.getAutoCommit()) {
                conn.commit();
            }
        } catch (Exception ignored) {
        }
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
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private static String columnTypeName(Connection conn, String table, int columnIndex) throws Exception {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM " + table + " WHERE 1=0")) {
            return rs.getMetaData().getColumnTypeName(columnIndex);
        }
    }

    private static String abbrev(String s, int max) {
        if (s == null) {
            return "null";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...(len=" + s.length() + ")";
    }

    /** headless 下 JavaFX Task 不可用，反射直接调用引擎私有 executeMigration（同步、异常透传）。 */
    private static TableMigrationService.MigrationSummary invokeExecuteMigration(
            TableMigrationService service,
            TableMigrationService.MigrationRequest request) throws Exception {
        Class<?> inner = null;
        for (Class<?> c : TableMigrationService.class.getDeclaredClasses()) {
            if ("SessionHolder".equals(c.getSimpleName())) {
                inner = c;
                break;
            }
        }
        if (inner == null) {
            throw new IllegalStateException("SessionHolder not found");
        }
        java.lang.reflect.Constructor<?> ctor = inner.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object sessionHolder = ctor.newInstance();
        java.lang.reflect.Method method = TableMigrationService.class.getDeclaredMethod(
                "executeMigration",
                TableMigrationService.MigrationRequest.class,
                TableMigrationService.ProgressListener.class,
                com.dbboys.model.BackgroundSqlTask.class,
                inner);
        method.setAccessible(true);
        try {
            Object result = method.invoke(service, request, null,
                    new com.dbboys.model.BackgroundSqlTask(), sessionHolder);
            return (TableMigrationService.MigrationSummary) result;
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) {
                throw ex;
            }
            throw new Exception(cause);
        }
    }
}
