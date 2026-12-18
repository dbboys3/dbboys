import com.dbboys.app.AppContext;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.Connect;
import com.dbboys.service.DatabaseService;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

/**
 * GBase 8s Oracle 模式「导入SQL脚本」实机测试：在
 * {@code db.gbase8s.oracle.connection} 上重建 testdb 库，通过生产代码
 * {@link DatabaseService#importSqlScriptSync} 导入
 * {@code config/testdb.sql}，再校验导入的对象与数据。
 *
 * <p>针对「导入SQL脚本卡住没动」的问题：导入在独立线程中执行，主线程
 * 周期性打印导入线程的栈顶位置；超过 {@link #IMPORT_TIMEOUT_MS} 判定为
 * 卡住，打印完整堆栈与当前 Statement 后以退出码 2 失败。</p>
 */
public final class Gbase8sOracleImportSqlScriptLiveTest {

    private static final Path SCRIPT = Path.of(
            "test", "live-test", "gbase8s", "config", "testdb.sql");
    private static final String TARGET_DB = "testdb";
    private static final long IMPORT_TIMEOUT_MS = 180_000;
    private static final long PROGRESS_POLL_MS = 3_000;

    private Gbase8sOracleImportSqlScriptLiveTest() {
    }

    public static void main(String[] args) throws Exception {
        AppContext.init();
        Connect base = new Connect(LiveTestConfig.savedConnection("gbase8s.oracle"));
        recreateDatabase(base);

        Connect importConnect = new Connect(base);
        importConnect.setCatalog(TARGET_DB);
        importConnect.setSessionCatalog(TARGET_DB);

        try {
            BackgroundSqlTask task = new BackgroundSqlTask();
            AtomicReference<Thread> importerRef = new AtomicReference<>();
            ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "import-sql-script-worker");
                thread.setDaemon(true);
                return thread;
            });
            Future<Integer> future = executor.submit(() -> {
                importerRef.set(Thread.currentThread());
                return AppContext.get(DatabaseService.class)
                        .importSqlScriptSync(importConnect, SCRIPT.toFile(), task);
            });

            long deadline = System.currentTimeMillis() + IMPORT_TIMEOUT_MS;
            while (!future.isDone()) {
                Thread.sleep(PROGRESS_POLL_MS);
                Thread importer = importerRef.get();
                if (importer != null) {
                    StackTraceElement[] stack = importer.getStackTrace();
                    System.out.println("[PROGRESS] importer at "
                            + (stack.length == 0 ? "<no stack>" : stack[0]));
                }
                if (System.currentTimeMillis() > deadline) {
                    dumpHangDiagnostics(importerRef.get(), task);
                    executor.shutdownNow();
                    System.exit(2);
                }
            }
            int affectedRows = future.get();
            System.out.println("[PASS] import finished, affectedRows=" + affectedRows);
            executor.shutdownNow();

            verify(importConnect);
            System.out.println("[PASS] all checks passed");
        } finally {
            dropDatabase(base);
        }
        System.exit(0);
    }

    private static void recreateDatabase(Connect base) throws Exception {
        printDatabaseLocales(base);
        String collate = queryDatabaseLocale(base, TARGET_DB);
        Connect dropConnect = new Connect(base);
        if (collate != null) {
            System.out.println("[INFO] existing " + TARGET_DB + " locale=" + collate
                    + ", drop via sysmaster with matching DB_LOCALE");
            dropConnect.setProps(PlatformResolvers.get().requirePlatform(dropConnect)
                    .connection().modifyProps(dropConnect, "DB_LOCALE", collate));
            // DROP 时服务器按目标库 locale 校验客户端 DB_LOCALE；会话改挂系统库，
            // 避免 locale 与默认库（如 gbasedb）不一致导致无法登录
            dropConnect.setCatalog("sysmaster");
            dropConnect.setSessionCatalog("sysmaster");
        }
        try (Connection conn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(dropConnect)) {
            conn.setAutoCommit(true);
            try {
                execute(conn, "DROP DATABASE IF EXISTS " + TARGET_DB);
                System.out.println("[INFO] dropped old " + TARGET_DB);
            } catch (SQLException e) {
                System.out.println("[INFO] drop-if-exists failed: " + describe(e));
                try {
                    execute(conn, "DROP DATABASE " + TARGET_DB);
                    System.out.println("[INFO] dropped old " + TARGET_DB);
                } catch (SQLException e2) {
                    System.out.println("[INFO] drop skipped: " + describe(e2));
                }
            }
        }
        try (Connection conn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(new Connect(base))) {
            conn.setAutoCommit(true);
            try {
                execute(conn, "CREATE DATABASE " + TARGET_DB + " WITH BUFFERED LOG");
            } catch (SQLException bufferedLogUnsupported) {
                System.out.println("[INFO] buffered log create failed: "
                        + describe(bufferedLogUnsupported));
                execute(conn, "CREATE DATABASE " + TARGET_DB);
            }
            System.out.println("[INFO] created database " + TARGET_DB);
        }
    }

    private static String queryDatabaseLocale(Connect base, String database) throws Exception {
        try (Connection conn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(new Connect(base));
             Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT trim(dbs_collate) FROM sysmaster:sysdbslocale"
                             + " WHERE dbs_dbsname = '" + database + "'")) {
            return rs.next() ? rs.getString(1) : null;
        } catch (SQLException e) {
            System.out.println("[INFO] locale query failed: " + describe(e));
            return null;
        }
    }

    private static void printDatabaseLocales(Connect base) throws Exception {
        try (Connection conn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(new Connect(base));
             Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT trim(dbs_dbsname), trim(dbs_collate)"
                             + " FROM sysmaster:sysdbslocale ORDER BY 1")) {
            StringBuilder text = new StringBuilder("[INFO] database locales:");
            while (rs.next()) {
                text.append(' ').append(rs.getString(1)).append('=').append(rs.getString(2));
            }
            System.out.println(text);
        } catch (SQLException e) {
            System.out.println("[INFO] locale list failed: " + describe(e));
        }
    }

    private static void dropDatabase(Connect base) {
        try (Connection conn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(new Connect(base))) {
            conn.setAutoCommit(true);
            execute(conn, "DROP DATABASE IF EXISTS " + TARGET_DB);
            System.out.println("[INFO] cleanup: dropped " + TARGET_DB);
        } catch (Exception e) {
            System.out.println("[INFO] cleanup drop failed: " + e.getMessage());
        }
    }

    private static String describe(SQLException e) {
        StringBuilder text = new StringBuilder();
        Throwable current = e;
        while (current != null) {
            if (current instanceof SQLException sqlException) {
                if (text.length() > 0) {
                    text.append(" | ");
                }
                text.append("sqlState=").append(sqlException.getSQLState())
                        .append(" code=").append(sqlException.getErrorCode())
                        .append(" msg=").append(sqlException.getMessage());
            }
            current = current.getCause();
        }
        return text.toString();
    }

    private static void verify(Connect importConnect) throws Exception {
        try (Connection conn = new ConnectionServiceImpl()
                .getConnectionWithSessionInit(new Connect(importConnect))) {
            conn.setAutoCommit(true);
            // sessionInit 固定 set environment sqlmode 'gbase'，校验会话需切回 oracle
            execute(conn, "SET ENVIRONMENT SQLMODE 'oracle'");
            checkValue("employees row count", 3,
                    queryInt(conn, "SELECT COUNT(*) FROM employees"));
            checkValue("departments row count", 2,
                    queryInt(conn, "SELECT COUNT(*) FROM departments"));
            checkValue("sp_raise applied", "4950.00",
                    queryDecimal(conn,
                            "SELECT salary FROM employees WHERE emp_id = 101"));
            checkValue("v_emp_rich row count", 2,
                    queryInt(conn, "SELECT COUNT(*) FROM v_emp_rich"));
            checkValue("fn_bonus result", "10.00",
                    queryDecimal(conn,
                            "SELECT fn_bonus(100) FROM systables WHERE tabid = 1"));
            checkValue("sequence advanced", true,
                    queryInt(conn, "SELECT seq_emp.NEXTVAL FROM systables WHERE tabid = 1") >= 103);

            execute(conn, "INSERT INTO employees (emp_id, dept_id, emp_name, salary) "
                    + "VALUES (seq_emp.NEXTVAL, 2, 'dave', 7000)");
            String upperName = queryString(conn,
                    "SELECT emp_name FROM employees WHERE emp_name = 'DAVE'");
            checkValue("trigger uppercased emp_name", "DAVE", upperName);
        }
    }

    private static void dumpHangDiagnostics(Thread importer, BackgroundSqlTask task) {
        System.out.println("[HANG] 导入超过 " + (IMPORT_TIMEOUT_MS / 1000)
                + "s 未完成，判定卡住");
        if (task != null && task.getSql() != null) {
            System.out.println("[HANG] last task sql: " + abbreviate(task.getSql()));
        }
        if (importer != null) {
            System.out.println("[HANG] importer thread stack:");
            for (StackTraceElement element : importer.getStackTrace()) {
                System.out.println("    at " + element);
            }
        }
    }

    private static void execute(Connection conn, String sql) throws SQLException {
        try (Statement statement = conn.createStatement()) {
            statement.execute(sql);
        }
    }

    private static int queryInt(Connection conn, String sql) throws SQLException {
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private static String queryString(Connection conn, String sql) throws SQLException {
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static String queryDecimal(Connection conn, String sql) throws SQLException {
        try (Statement statement = conn.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            if (!rs.next()) {
                return null;
            }
            BigDecimal value = rs.getBigDecimal(1);
            return value == null ? null : value.setScale(2).toPlainString();
        }
    }

    private static void checkValue(String label, Object expected, Object actual) {
        if (!String.valueOf(expected).equals(String.valueOf(actual))) {
            throw new IllegalStateException(
                    label + ": expected=" + expected + ", actual=" + actual);
        }
        System.out.println("[PASS] " + label + " = " + actual);
    }

    private static String abbreviate(String sql) {
        String text = sql == null ? "" : sql.replaceAll("\\s+", " ").trim();
        return text.length() <= 300 ? text : text.substring(0, 300) + "...";
    }
}
