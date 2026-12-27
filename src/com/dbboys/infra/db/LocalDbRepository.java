package com.dbboys.infra.db;

import com.dbboys.infra.util.SecretCipher;
import com.dbboys.ui.treemodel.ConnectFolder;
import com.dbboys.model.Connect;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.MigrationTask;
import com.dbboys.model.MigrationTaskRunItem;
import com.dbboys.ui.treemodel.MigrationFolder;
import com.dbboys.ui.treemodel.SshFolder;
import com.dbboys.model.UpdateResult;
import com.dbboys.model.SshConnect;
import com.dbboys.core.ConnectionService;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.ReentrantLock;

public  class LocalDbRepository {
    private static final Logger log = LogManager.getLogger(LocalDbRepository.class);
    private static final ReentrantLock SQLITE_LOCK = new ReentrantLock(true);
    private static final ExecutorService MIGRATION_WRITE_EXECUTOR =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "dbboys-migration-save");
                thread.setDaemon(true);
                return thread;
            });

    private static <T> T withSqliteLock(java.util.function.Supplier<T> action) {
        long waitStarted = System.nanoTime();
        SQLITE_LOCK.lock();
        long waitMs = (System.nanoTime() - waitStarted) / 1_000_000L;
        if (waitMs >= 100) {
            log.warn("SQLite shared-connection lock wait: elapsedMs={}, thread={}",
                    waitMs, Thread.currentThread().getName());
        }
        try {
            return action.get();
        } finally {
            SQLITE_LOCK.unlock();
        }
    }

    public static Future<?> submitMigrationWrite(Runnable action) {
        return MIGRATION_WRITE_EXECUTOR.submit(action);
    }

    /** @deprecated Use {@link com.dbboys.infra.db.LocalDbConnection#get()} */
    @Deprecated
    private static Connection conn = com.dbboys.infra.db.LocalDbConnection.get();

    /*老版本升级后ssh/migration相关表可能没有，需要创建。
      每条语句独立执行互不影响——历史版本把默认分类 INSERT 与建表放在同一个 try 里，
      默认分类重复插入的约束异常会导致后续建表/补列语句全部不执行。 */
    public static void migrateTConnectTable() {
        execIgnore("CREATE TABLE IF NOT EXISTS t_ssh_folder ("
                + "c_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "c_name VARCHAR(100),"
                + "c_expand INT)");
        execIgnore("INSERT INTO t_ssh_folder(c_id,c_name,c_expand) values(1,'SSH连接分类[1级系统]',1)");
        execIgnore("CREATE TABLE IF NOT EXISTS t_ssh ("
                + "c_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "c_parentid INTEGER DEFAULT 0,"
                + "c_name VARCHAR(100),"
                + "c_host VARCHAR(100),"
                + "c_port VARCHAR(10),"
                + "c_username VARCHAR(100),"
                + "c_password VARCHAR(100),"
                + "c_auth_type VARCHAR(10),"
                + "c_key_path VARCHAR(500),"
                + "c_key_passphrase VARCHAR(100),"
                + "c_charset VARCHAR(20) DEFAULT 'UTF-8',"
                + "c_info VARCHAR(3200))");
        execIgnore("CREATE TABLE IF NOT EXISTS t_migration_folder ("
                + "c_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "c_name VARCHAR(100),"
                + "c_expand INT)");
        execIgnore("INSERT INTO t_migration_folder(c_id,c_name,c_expand) values(1,'迁移任务分类[1级系统]',1)");
     
        execIgnore("CREATE TABLE IF NOT EXISTS t_migration_task ("
                + "c_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "c_parentid INTEGER DEFAULT 0,"
                + "c_name VARCHAR(100),"
                + "c_source_id INTEGER,"
                + "c_target_id INTEGER,"
                + "c_target_database VARCHAR(200),"
                + "c_target_schema VARCHAR(200),"
                + "c_options TEXT,"
                + "c_objects TEXT,"
                + "c_mappings TEXT,"
                + "c_info VARCHAR(3200),"
                + "c_last_start_time VARCHAR(20),"
                + "c_last_end_time VARCHAR(20),"
                + "c_run_counts TEXT)");
        
        execIgnore("create table if not exists t_migration_task_run_item(c_id INTEGER PRIMARY KEY AUTOINCREMENT,c_task_id INTEGER,c_kind varchar(20),c_name varchar(500),c_status varchar(20),c_start_time varchar(20),c_end_time varchar(20),c_source_rows INTEGER,c_target_rows INTEGER,c_speed INTEGER,c_elapsed INTEGER,c_progress REAL,c_error varchar(3200),c_error_sql varchar(3200),c_checksum varchar(100),c_info varchar(3200))");

        /*老版本升级后t_connect可能少了ssh相关字段，需要加上 */
        String[][] sshColumns = {
            {"c_ssh_host", "varchar(100)"},
            {"c_ssh_port", "varchar(10)"},
            {"c_ssh_user", "varchar(100)"},
            {"c_ssh_password", "varchar(100)"},
            {"c_ssh_enabled", "varchar(2)"},
            {"c_ssh_auth_type", "varchar(10)"},
            {"c_ssh_key_path", "varchar(500)"},
            {"c_ssh_key_passphrase", "varchar(100)"},
        };
        for (String[] col : sshColumns) {
            try (Statement stmt = conn.createStatement()) {
                stmt.executeUpdate("ALTER TABLE t_connect ADD COLUMN " + col[0] + " " + col[1]);
            } catch (Exception ignored) {
                log.debug("Skip adding t_connect column {}: {}", col[0], ignored.getMessage());
            }
        }

        try {
            migratePlaintextSecrets();
        } catch (Exception e) {
            log.error("Plaintext secret migration failed", e);
        }
    }

    /** 历史版本密码/密钥明文落盘：逐列扫描并加密未加密的敏感值。幂等，可重复执行。 */
    private static void migratePlaintextSecrets() {
        migrateSecretColumn("t_connect", "c_password");
        migrateSecretColumn("t_connect", "c_ssh_password");
        migrateSecretColumn("t_connect", "c_ssh_key_passphrase");
        migrateSecretColumn("t_ssh", "c_password");
        migrateSecretColumn("t_ssh", "c_key_passphrase");
    }

    private static void migrateSecretColumn(String table, String column) {
        String select = "SELECT c_id, " + column + " FROM " + table
                + " WHERE " + column + " IS NOT NULL AND " + column + " != ''";
        String update = "UPDATE " + table + " SET " + column + "=? WHERE c_id=?";
        List<Object[]> pending = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             java.sql.ResultSet rs = stmt.executeQuery(select)) {
            while (rs.next()) {
                String stored = rs.getString(2);
                if (!SecretCipher.isEncrypted(stored)) {
                    pending.add(new Object[]{rs.getInt(1), SecretCipher.encryptIfPlain(stored)});
                }
            }
        } catch (Exception e) {
            log.error("Plaintext secret scan failed for {}.{}", table, column, e);
            return;
        }
        if (pending.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement(update)) {
            for (Object[] row : pending) {
                ps.setString(1, (String) row[1]);
                ps.setInt(2, (Integer) row[0]);
                ps.addBatch();
            }
            ps.executeBatch();
            log.info("Encrypted {} plaintext secret(s) in {}.{}", pending.size(), table, column);
        } catch (Exception e) {
            log.error("Plaintext secret update failed for {}.{}", table, column, e);
        }
    }

    

    

    /** 执行单条 SQL 并忽略异常（建表/补列/默认数据等幂等迁移语句用）。 */
    private static void execIgnore(String sql) {
        try (Statement stmt = conn.createStatement()) {
            stmt.executeUpdate(sql);
        } catch (Exception ignored) {
            log.debug("Skip startup migration SQL [{}]: {}", sql, ignored.getMessage());
        }
    }

    public static boolean initDB()   {
        boolean success = false;
        try {
            Statement statement = null;
            statement = conn.createStatement();
            statement.executeUpdate("drop table if exists t_connect");
            statement.executeUpdate("drop table if exists t_connect_folder");
            statement.executeUpdate("drop table if exists t_sqlhistory");
            statement.executeUpdate("drop table if exists t_ssh_folder");
            statement.executeUpdate("drop table if exists t_ssh");
            statement.executeUpdate("drop table if exists t_migration_folder");
            statement.executeUpdate("drop table if exists t_migration_task");
            statement.executeUpdate("drop table if exists t_migration_task_run_item");
            statement.executeUpdate("create table if not exists t_connect_folder(c_id INTEGER PRIMARY KEY AUTOINCREMENT,c_name varchar(100),c_expand int)");
            statement.executeUpdate("create table if not exists t_connect(c_id INTEGER PRIMARY KEY AUTOINCREMENT,c_parentid int,c_name varchar(100),c_dbtype varchar(50),c_dbversion varchar(100),c_driver varchar(100),c_drivermd5 varchar(100),c_ip varchar(50),c_port varchar(50),c_database varchar(100),c_readonly varchar(2),c_username varchar(50),c_password varchar(50),c_props varchar(3200),c_info varchar(3200),c_ssh_host varchar(100),c_ssh_port varchar(10),c_ssh_user varchar(100),c_ssh_password varchar(100),c_ssh_enabled varchar(2),c_ssh_auth_type varchar(10),c_ssh_key_path varchar(500),c_ssh_key_passphrase varchar(100))");
            statement.executeUpdate("create table if not exists t_sqlhistory(c_connectid INTEGER,c_database varchar(50),c_sql varchar(32000),c_starttime varchar(20),c_endtime varchar(20),c_elapsedtime varchar(20),c_affect int,c_mark varchar(100))");
            statement.executeUpdate("create table if not exists t_ssh_folder(c_id INTEGER PRIMARY KEY AUTOINCREMENT,c_name varchar(100),c_expand int)");
            statement.executeUpdate("create table if not exists t_ssh(c_id INTEGER PRIMARY KEY AUTOINCREMENT,c_parentid INTEGER DEFAULT 0,c_name varchar(100),c_host varchar(100),c_port varchar(10),c_username varchar(100),c_password varchar(100),c_auth_type varchar(10),c_key_path varchar(500),c_key_passphrase varchar(100),c_charset varchar(20) DEFAULT 'UTF-8',c_info varchar(3200))");
            statement.executeUpdate("create table if not exists t_migration_folder(c_id INTEGER PRIMARY KEY AUTOINCREMENT,c_name varchar(100),c_expand int)");
            statement.executeUpdate("create table if not exists t_migration_task(c_id INTEGER PRIMARY KEY AUTOINCREMENT,c_parentid INTEGER DEFAULT 0,c_name varchar(100),c_source_id INTEGER,c_target_id INTEGER,c_target_database varchar(200),c_target_schema varchar(200),c_options TEXT,c_objects TEXT,c_mappings TEXT,c_info varchar(3200),c_last_start_time varchar(20),c_last_end_time varchar(20),c_run_counts TEXT)");
            statement.executeUpdate("create table if not exists t_migration_task_run_item(c_id INTEGER PRIMARY KEY AUTOINCREMENT,c_task_id INTEGER,c_kind varchar(20),c_name varchar(500),c_status varchar(20),c_start_time varchar(20),c_end_time varchar(20),c_source_rows INTEGER,c_target_rows INTEGER,c_speed INTEGER,c_elapsed INTEGER,c_progress REAL,c_error varchar(3200),c_error_sql varchar(3200),c_checksum varchar(100),c_info varchar(3200))");
            statement.executeUpdate("INSERT INTO t_connect_folder(c_name,c_expand) VALUES ('数据库连接分类[1级系统]',1)");
            statement.executeUpdate("INSERT INTO t_ssh_folder(c_name,c_expand) VALUES ('SSH连接分类[1级系统]',1)");
            statement.executeUpdate("INSERT INTO t_migration_folder(c_name,c_expand) VALUES ('迁移任务分类[1级系统]',1)");
            //statement.executeUpdate("INSERT INTO t_connect(c_parentid,c_level,c_name,c_expand,c_dbtype,c_ip,c_port,c_username,c_password) VALUES (2,3, '核心业务系统',0,'GBASE 8S','192.168.17.123','9088','gbasedbt','GBase123')");
            success = true;
        }catch (Exception e) {
            log.error("SQLite operation failed", e);
        }
        return success;
    }

    //获取系统分类
    public static List<ConnectFolder> getConnectFolders()  {
        List<ConnectFolder> connectFolders = new ArrayList<>();
        Statement statement = null;
        try {
            statement = conn.createStatement();
            ResultSet rs = statement.executeQuery("select c_id,c_name,c_expand from t_connect_folder order by c_name");
            while (rs.next()) {
                ConnectFolder connectFolder = new ConnectFolder();
                connectFolder.setId(rs.getInt(1));
                connectFolder.setName(rs.getString(2));
                connectFolder.setExpand(rs.getInt(3));
                connectFolders.add(connectFolder);
            }
        }catch (Exception e) {
            log.error("SQLite operation failed", e);
        }
        return connectFolders;
    }

    //清除历史记录
    public static boolean deleteSqlHistory()   {
        boolean success = false;
        try {
            PreparedStatement psmt = null;
            psmt=conn.prepareStatement("""
                    DELETE FROM t_sqlhistory
                    WHERE (c_connectid, c_endtime) NOT IN (
                      SELECT c_connectid, c_endtime
                      FROM (
                        SELECT
                          c_connectid,
                          c_endtime,
                          ROW_NUMBER() OVER (PARTITION BY c_connectid ORDER BY c_endtime DESC) AS rn
                        FROM t_sqlhistory
                      ) AS ranked
                      WHERE rn <= 1000)
""");
            psmt.executeUpdate();
            success = true;
        }catch (Exception e) {
            log.error("SQLite operation failed", e);
        }
        return success;
    }

    //创建系统分类
    public static boolean createConnectFolder(ConnectFolder connectFolder)   {
        boolean success = false;
        try {
            PreparedStatement psmt = null;
            psmt=conn.prepareStatement("insert into t_connect_folder(c_name,c_expand) values(?,?)");
            psmt.setObject(1,connectFolder.getName());
            psmt.setObject(2,connectFolder.getExpand());
            psmt.executeUpdate();
            //给新增的分类设置ID，避免新增分类因为没有ID，无法显示新建在该分类下的连接
            psmt=conn.prepareStatement("select max(c_id) from t_connect_folder");
            ResultSet rs=psmt.executeQuery();
            while (rs.next()) {
                connectFolder.setId(rs.getInt(1)); //获取到ID赋值给connectFolder对象
            }
            rs.close();
            success = true;
        }catch (Exception e) {
            log.error("SQLite operation failed", e);
        }
        return success;
    }

    //更新系统分类
    public static boolean updateConnectFolder(ConnectFolder connectFolder)   {
        boolean success = false;
        try {
            PreparedStatement psmt = null;
            psmt=conn.prepareStatement("update t_connect_folder set c_name=?,c_expand=? where c_id=?");
            psmt.setObject(1,connectFolder.getName());
            psmt.setObject(2,connectFolder.getExpand());
            psmt.setObject(3,connectFolder.getId());
            psmt.executeUpdate();
            success = true;
        }catch (Exception e) {
            log.error("SQLite operation failed", e);
        }
        return success;
    }


    //删除系统分类
    public static boolean deleteConnectFolder(ConnectFolder connectFolder)   {
        boolean success = false;
        try {
            PreparedStatement psmt = null;
            psmt=conn.prepareStatement("delete from t_connect_folder where c_id=?");
            psmt.setObject(1,connectFolder.getId());
            psmt.executeUpdate();
            success = true;
        }catch (Exception e) {
            log.error("SQLite operation failed", e);
        }
        return success;
    }

    //获取系统分类
    //获取connect对象分类
    public static String getConnectType(Connect connect)  {
        String connectFolderName = null;
        PreparedStatement psmt ;
        try {
            psmt= conn.prepareStatement("select c_name from t_connect_folder where c_id=?");
            psmt.setInt(1, connect.getParentId());
            ResultSet rs=psmt.executeQuery();
            while(rs.next()){
                connectFolderName=rs.getString(1);
            }
            rs.close();
            psmt.close();
        } catch (SQLException e) {
            log.error("SQLite operation failed", e);
        }
        return connectFolderName;
    }

    //检查连接名是否已存在
    public static boolean checkConnectLeafNameExists(Connect connect)  {
        Boolean nameExists = false;
        PreparedStatement psmt = null;
        try {
            psmt= conn.prepareStatement("select c_name from t_connect where c_name=? and c_id!=?");
            psmt.setString(1, connect.getName());
            psmt.setInt(2, connect.getId());
            ResultSet rs=psmt.executeQuery();
            while(rs.next()){
                nameExists=true;
            }
            rs.close();
            psmt.close();
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            System.out.println(e);
        }
        return nameExists;
    }

    //创建连接
    //创建连接，如果错误返回错误信息，在调用出弹出提示
    public static String createConnectLeaf(Connect connect, com.dbboys.core.ConnectionService connectionService)  {
        String result = "";
        PreparedStatement psmt = null;
        try {
            connectionService.setConnectInfo(connect);
            psmt=conn.prepareStatement("insert into t_connect(c_parentid,c_name,c_dbtype,c_driver,c_ip,c_port,c_database,c_readonly,c_username,c_password,c_props,c_info,c_drivermd5,c_dbversion,c_ssh_host,c_ssh_port,c_ssh_user,c_ssh_password,c_ssh_auth_type,c_ssh_key_path,c_ssh_key_passphrase,c_ssh_enabled) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
            psmt.setObject(1, connect.getParentId());
            psmt.setObject(2, connect.getName());
            psmt.setObject(3, connect.getDbtype());
            psmt.setObject(4, connect.getDriver());
            psmt.setObject(5, connect.getIp());
            psmt.setObject(6, connect.getPort());
            psmt.setObject(7, connect.getCatalog());
            psmt.setObject(8, connect.getReadonly()?"1":"0");
            psmt.setObject(9, connect.getUsername());
            psmt.setObject(10, SecretCipher.encryptIfPlain(connect.getPassword()));
            psmt.setObject(11, connect.getProps());
            psmt.setObject(12, connect.getInfo());
            psmt.setObject(13, connect.getDrivermd5());
            psmt.setObject(14, connect.getDbversion());
            psmt.setObject(15, connect.getSshHost());
            psmt.setObject(16, connect.getSshPort());
            psmt.setObject(17, connect.getSshUser());
            psmt.setObject(18, SecretCipher.encryptIfPlain(connect.getSshPassword()));
            psmt.setObject(19, connect.getSshAuthType());
            psmt.setObject(20, connect.getSshKeyPath());
            psmt.setObject(21, SecretCipher.encryptIfPlain(connect.getSshKeyPassphrase()));
            psmt.setObject(22, connect.getSshEnabled()?"1":"0");

            psmt.executeUpdate();
            psmt=conn.prepareStatement("select max(c_id) from t_connect");
            ResultSet rs=psmt.executeQuery();
            while (rs.next()) {
                connect.setId(rs.getInt(1)); //获取到ID赋值给connect对象
            }
            rs.close();
            psmt.close();
        } catch (Exception e) {
            log.error("SQLite operation failed", e);
            result=e.getMessage();
        }
        return result;
    }

    //编辑连接：直接 UPDATE 原行（保持 c_id 不变），与 createConnectLeaf 列集一致；错误返回错误信息
    public static String updateConnectLeaf(Connect connect, com.dbboys.core.ConnectionService connectionService)  {
        String result = "";
        try {
            connectionService.setConnectInfo(connect);
            try (PreparedStatement psmt=conn.prepareStatement("update t_connect set c_parentid=?,c_name=?,c_dbtype=?,c_driver=?,c_ip=?,c_port=?,c_database=?,c_readonly=?,c_username=?,c_password=?,c_props=?,c_info=?,c_drivermd5=?,c_dbversion=?,c_ssh_host=?,c_ssh_port=?,c_ssh_user=?,c_ssh_password=?,c_ssh_auth_type=?,c_ssh_key_path=?,c_ssh_key_passphrase=?,c_ssh_enabled=? where c_id=?")) {
                psmt.setObject(1, connect.getParentId());
                psmt.setObject(2, connect.getName());
                psmt.setObject(3, connect.getDbtype());
                psmt.setObject(4, connect.getDriver());
                psmt.setObject(5, connect.getIp());
                psmt.setObject(6, connect.getPort());
                psmt.setObject(7, connect.getCatalog());
                psmt.setObject(8, connect.getReadonly()?"1":"0");
                psmt.setObject(9, connect.getUsername());
                psmt.setObject(10, SecretCipher.encryptIfPlain(connect.getPassword()));
                psmt.setObject(11, connect.getProps());
                psmt.setObject(12, connect.getInfo());
                psmt.setObject(13, connect.getDrivermd5());
                psmt.setObject(14, connect.getDbversion());
                psmt.setObject(15, connect.getSshHost());
                psmt.setObject(16, connect.getSshPort());
                psmt.setObject(17, connect.getSshUser());
                psmt.setObject(18, SecretCipher.encryptIfPlain(connect.getSshPassword()));
                psmt.setObject(19, connect.getSshAuthType());
                psmt.setObject(20, connect.getSshKeyPath());
                psmt.setObject(21, SecretCipher.encryptIfPlain(connect.getSshKeyPassphrase()));
                psmt.setObject(22, connect.getSshEnabled()?"1":"0");
                psmt.setObject(23, connect.getId());
                psmt.executeUpdate();
            }
        } catch (Exception e) {
            log.error("SQLite operation failed", e);
            result=e.getMessage();
        }
        return result;
    }

    //删除连接
    public static boolean deleteConnectLeaf(Connect connect)  {
        boolean success = false;
        PreparedStatement psmt = null;
        try {
            psmt= conn.prepareStatement("delete from t_connect where c_id=?");
            psmt.setInt(1, connect.getId());
            psmt.executeUpdate();
            psmt= conn.prepareStatement("delete from t_sqlhistory where c_connectid=?");
            psmt.setInt(1, connect.getId());
            psmt.executeUpdate();
            success = true;
        } catch (SQLException e) {
            log.error("SQLite operation failed", e);
        }
        return success;
    }

    //检查驱动是否有连接在使用
    public static boolean checkDriverInUse(String jarName)  {
        Boolean success = false;
        PreparedStatement psmt = null;
        try {
            psmt= conn.prepareStatement("select 1 from t_connect where c_driver=?");
            psmt.setString(1,jarName);
            ResultSet rs=psmt.executeQuery();
            while(rs.next()){
                success=true;
            }
            rs.close();
            psmt.close();
        } catch (SQLException e) {
            log.error("SQLite operation failed", e);
        }
        return success;
    }

    //获取所有连接
    public static List<Connect> getConnectLeafs()  {
        return withSqliteLock(LocalDbRepository::getConnectLeafsLocked);
    }

    private static List<Connect> getConnectLeafsLocked()  {
        // Always query SQLite so connection changes (including passwords) are visible immediately.
        long started = System.nanoTime();
        List<Connect> connectLeafList = new ArrayList<>();
        Statement statement = null;
        try{
            statement = conn.createStatement();
            ResultSet rs=statement.executeQuery("select c_id,c_parentid,c_name,c_ip,c_port,c_database,c_username,c_dbtype,c_password,c_driver,c_props,c_info,c_drivermd5,c_dbversion,c_readonly,c_ssh_host,c_ssh_port,c_ssh_user,c_ssh_password,c_ssh_auth_type,c_ssh_key_path,c_ssh_key_passphrase,c_ssh_enabled from t_connect order by c_name");
            while (rs.next()){
                Connect connect =new Connect();
                connect.setId(rs.getInt(1));
                connect.setParentId(rs.getInt(2));
                connect.setName(rs.getString(3));
                connect.setIp(rs.getString(4));
                connect.setPort(rs.getString(5));
                connect.setCatalog(rs.getString(6));
                connect.setUsername(rs.getString(7));
                connect.setDbtype(rs.getString(8));
                connect.setPassword(SecretCipher.decryptIfEncrypted(rs.getString(9)));
                connect.setDriver(rs.getString(10));
                connect.setProps(rs.getString(11));
                connect.setInfo(rs.getString(12));
                connect.setDrivermd5(rs.getString(13));
                connect.setDbversion(rs.getString(14));
                connect.setReadonly(Boolean.valueOf(String.valueOf(rs.getString(15).equals("1")?true:false)));
                // SSH columns may not exist yet (migration done in initDB)
                try { connect.setSshHost(rs.getString(16)); } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
                try { connect.setSshPort(rs.getString(17)); } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
                try { connect.setSshUser(rs.getString(18)); } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
                try { connect.setSshPassword(SecretCipher.decryptIfEncrypted(rs.getString(19))); } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
                try { connect.setSshAuthType(rs.getString(20) != null ? rs.getString(20) : "password"); } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
                try { connect.setSshKeyPath(rs.getString(21)); } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
                try { connect.setSshKeyPassphrase(SecretCipher.decryptIfEncrypted(rs.getString(22))); } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
                try { connect.setSshEnabled(rs.getString(23) != null && rs.getString(23).equals("1")); } catch (Exception ignored) {
                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                }
                connectLeafList.add(connect);
            }
        } catch (Exception e) {
            log.error("SQLite operation failed", e);
        }
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        if (elapsedMs >= 100) {
            log.warn("SQLite getConnectLeafs slow: rows={}, elapsedMs={}, thread={}",
                    connectLeafList.size(), elapsedMs, Thread.currentThread().getName());
        } else {
            log.debug("SQLite getConnectLeafs: rows={}, elapsedMs={}",
                    connectLeafList.size(), elapsedMs);
        }
        return connectLeafList;
    }




        //获取分类的所有连接
        public static List<Connect> getFolderConnect(ConnectFolder connectParm)  {
            List<Connect> connectLeafList = new ArrayList<>();
            PreparedStatement psmt = null;
            try{
                psmt= conn.prepareStatement("select c_id,c_parentid,c_name,c_dbtype,c_ip,c_port,c_database,c_readonly,c_username,c_password,c_driver,c_props,c_info,c_drivermd5,c_dbversion,c_ssh_host,c_ssh_port,c_ssh_user,c_ssh_password,c_ssh_auth_type,c_ssh_key_path,c_ssh_key_passphrase,c_ssh_enabled from t_connect where c_parentid=? order by c_name");
                psmt.setInt(1,connectParm.getId());
                ResultSet rs=psmt.executeQuery();
                while (rs.next()){
                    Connect connect=new Connect();
                    connect.setId(rs.getInt(1));
                    connect.setParentId(rs.getInt(2));
                    connect.setName(rs.getString(3));
                    connect.setDbtype(rs.getString(4));
                    connect.setIp(rs.getString(5));
                    connect.setPort(rs.getString(6));
                    connect.setCatalog(rs.getString(7));
                    connect.setReadonly(rs.getString(8).equals("1")?true:false);
                    connect.setUsername(rs.getString(9));
                    connect.setPassword(SecretCipher.decryptIfEncrypted(rs.getString(10)));
                    connect.setDriver(rs.getString(11));
                    connect.setProps(rs.getString(12));
                    connect.setInfo(rs.getString(13));
                    connect.setDrivermd5(rs.getString(14));
                    connect.setDbversion(rs.getString(15));
                    try { connect.setSshHost(rs.getString(16)); } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                    try { connect.setSshPort(rs.getString(17)); } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                    try { connect.setSshUser(rs.getString(18)); } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                    try { connect.setSshPassword(SecretCipher.decryptIfEncrypted(rs.getString(19))); } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                    try { connect.setSshAuthType(rs.getString(20) != null ? rs.getString(20) : "password"); } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                    try { connect.setSshKeyPath(rs.getString(21)); } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                    try { connect.setSshKeyPassphrase(SecretCipher.decryptIfEncrypted(rs.getString(22))); } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                    try { connect.setSshEnabled(rs.getString(23) != null && rs.getString(23).equals("1")); } catch (Exception ignored) {
                        log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                    }
                    connectLeafList.add(connect);
                }
            } catch (Exception e) {
                log.error("SQLite operation failed", e);
            }
            return connectLeafList;
        }

    /*
           //获取根节点
           public static Connect getRootSystemLevel()  {
               Connect return_sl=new Connect();
               Statement statement = null;
               try {
                   statement = conn.createStatement();
                   ResultSet rs=statement.executeQuery("select c_id,c_parentid,c_level,c_name,c_expand from t_connect where c_id=1");
                   while (rs.next()){
                       return_sl.setId(rs.getInt(1));
                       return_sl.setParentId(rs.getInt(2));
                       return_sl.setLevel(rs.getInt(3));
                       return_sl.setName(rs.getString(4));
                       return_sl.setExpand(rs.getInt(5));
                   }
               } catch (Exception e) {
                   log.error("SQLite operation failed", e);
               }
               return return_sl;
           }
*/
           //跟新连接信息，重命名，默认展开，移动等地方调用
           public static boolean updateConnect(Connect connect)  {
               boolean success = false;
               PreparedStatement psmt = null;
               try {
                   psmt= conn.prepareStatement("update t_connect set c_parentid=?,c_name=?,c_database=?,c_props=?,c_ssh_host=?,c_ssh_port=?,c_ssh_user=?,c_ssh_password=?,c_ssh_auth_type=?,c_ssh_key_path=?,c_ssh_key_passphrase=?,c_ssh_enabled=? where c_id=?");
                   psmt.setInt(1,connect.getParentId());
                   psmt.setString(2,connect.getName());
                   psmt.setString(3,connect.getCatalog());
                   psmt.setString(4,connect.getProps());
                   psmt.setString(5,connect.getSshHost());
                   psmt.setString(6,connect.getSshPort());
                   psmt.setString(7,connect.getSshUser());
                   psmt.setString(8,SecretCipher.encryptIfPlain(connect.getSshPassword()));
                   psmt.setString(9,connect.getSshAuthType());
                   psmt.setString(10,connect.getSshKeyPath());
                   psmt.setString(11,SecretCipher.encryptIfPlain(connect.getSshKeyPassphrase()));
                   psmt.setString(12,connect.getSshEnabled()?"1":"0");
                   psmt.setInt(13,connect.getId());
                   psmt.executeUpdate();
                   success = true;
               } catch (Exception e) {
                   log.error("SQLite operation failed", e);
               }
               return success;
           }

/*
           //删除连接
           public static boolean deleteConnect(Connect connect)  {
               boolean return_val = false;
               PreparedStatement psmt = null;
               try {
                   psmt= conn.prepareStatement("delete from t_connect where c_id=?");
                   psmt.setInt(1,connect.getId());
                   psmt.executeUpdate();
                   psmt= conn.prepareStatement("delete from t_sqlhistory where c_connectid=?");
                   psmt.setInt(1,connect.getId());
                   psmt.executeUpdate();
                   if(connect.getLevel()==2){
                       psmt= conn.prepareStatement("delete from t_connect where c_parentid=?");
                       psmt.setInt(1,connect.getId());
                       psmt.executeUpdate();
                   }
                   return_val = true;
               } catch (SQLException e) {
                   System.out.println(e);
               }
               return return_val;
           }


           //获取connect对象分类
           public static String getConnectType(Connect connect)  {
               String return_val = null;
               PreparedStatement psmt = null;
               try {
                   psmt= conn.prepareStatement("select c_name from t_connect where c_id=?");
                   psmt.setInt(1,connect.getParentId());
                   ResultSet rs=psmt.executeQuery();
                   while(rs.next()){
                       return_val=rs.getString(1);
                   }
                   rs.close();
                   psmt.close();
               } catch (SQLException e) {
                   System.out.println(e);
               }
               return return_val;
           }

           //检查连接名是否已存在
           public static boolean checkNameExists(Connect connect)  {
               Boolean return_val = false;
               PreparedStatement psmt = null;
               try {
                   psmt= conn.prepareStatement("select c_name from t_connect where c_name=? and c_id!=?");
                   psmt.setString(1,connect.getName());
                   psmt.setInt(2,connect.getId());
                   ResultSet rs=psmt.executeQuery();
                   while(rs.next()){
                       return_val=true;
                   }
                   rs.close();
                   psmt.close();
               } catch (SQLException e) {
                   System.out.println(e);
               }
               return return_val;
           }


*/
           //检查连接名是否已存在
           public static String getCopyName(Connect connect)  {
               String return_val = null;
               PreparedStatement psmt = null;
               List<String> name_list =new ArrayList<String>();
               try {
                   psmt= conn.prepareStatement("select c_name from t_connect");
                   ResultSet rs=psmt.executeQuery();
                   while(rs.next()){
                       name_list.add(rs.getString(1));
                   }
                   rs.close();
                   psmt.close();
               } catch (SQLException e) {
                   log.error("Exception caught and handled by fallback (no rethrow)", e);
                   System.out.println(e);
               }
               int i=1;
               while(true){
                   return_val=connect.getName()+"_"+i;
                   if(name_list.contains(return_val)){
                       i=i+1;
                   }else{
                       break;
                   }
               }
               return return_val;
           }
           /*
           //创建连接，如果错误返回错误信息，在调用出弹出提示
           public static String createConnect(Connect connect)  {
               String return_val = "";
               PreparedStatement psmt = null;
               Connection connection=null;
               try {
                   if(connect.getIp()!=null){ //如果是增加系统分类，没有IP,也不需要测试连接
                        // connection = AppContext.get(ConnectionService.class).createConnection(connect);

                       //查询数据库信息，包括版本，启动环境，系统配置
                       ResultSet rs=null;
                       String dbversion=null;
                       if(connect.getUsername().equals("gbasedbt")){
                           //connection.createStatement().executeUpdate("set environment sqlmode 'gbase'");
                           rs=connection.createStatement().executeQuery("EXECUTE FUNCTION sysadmin:task('onstat','-V');");
                           rs.next();
                           dbversion=rs.getString(1).replace("GBase Database Server Version 12.10.FC4G1","").replace(" Software Serial Number AAA#B000000","");
                           if(!dbversion.contains("GBase8s")){
                               DatabaseMetaData metaData = connection.getMetaData();
                               String databaseProductVersion = metaData.getDatabaseProductVersion();
                               dbversion="GBase8sV"+databaseProductVersion+"_"+dbversion;
                           }
                       }else{
                           dbversion="当前用户无权限获取版本信息，请使用gbasedbt用户连接获取\n";
                       }
                       connect.setDbversion(dbversion); //保存数据库版本,最后有换行
                       String info="##########################################################################################\n";
                       info+="Instance Boot Information\n";
                       info+="##########################################################################################\n";
                       //rs=connection.createStatement().executeQuery("select env_name,case upper(trim(env_value)) when 'ZH_CN.GB18030-2000' then 'zh_CN.5488' when 'ZH_CN.UTF8' then 'zh_CN.57372' else trim(env_value) end from sysmaster:sysenv");
                       rs=connection.createStatement().executeQuery("select env_name,trim(env_value) from sysmaster:sysenv");

                       while(rs.next()){
                           info+=String.format("%-30s",rs.getString(1))+rs.getString(2)+"\n";
                           if(rs.getString(1).equals("DB_LOCALE")){
                               //if(connect.getDatabase().equals("gbasedbt")||connect.getDatabase().equals("sys")||connect.getDatabase().equals("sysadmin")||connect.getDatabase().equals("sysmaster")||connect.getDatabase().equals("sysutils")||connect.getDatabase().equals("syscdcv1")){
                                   //如果连接默认库是系统表，不设置DB_LOCALE
                               //}else{
                                   //编辑连接属性propName在前
                                   connect.setProps(connect.getProps().replace("{\"propValue\":\"\",\"propName\":\"DB_LOCALE\"}","{\"propValue\":\""+rs.getString(2).toUpperCase().trim().replace("ZH_CN.GB18030-2000","zh_CN.5488").replace("ZH_CN.UTF8","zh_CN.57372")+"\",\"propName\":\"DB_LOCALE\"}"));
                                   //新连接顺序propName在前
                                   connect.setProps(connect.getProps().replace("{\"propName\":\"DB_LOCALE\",\"propValue\":\"\"}","{\"propName\":\"DB_LOCALE\",\"propValue\":\""+rs.getString(2).toUpperCase().trim().replace("ZH_CN.GB18030-2000","zh_CN.5488").replace("ZH_CN.UTF8","zh_CN.57372")+"\"}"));
                               //}

                           }
                       };
                       info+="\n##########################################################################################\n";
                       info+="System Information\n";
                       info+="##########################################################################################\n";
                       rs=connection.createStatement().executeQuery("SELECT * from sysmaster:sysmachineinfo ");
                       rs.next();
                       for(int i=1;i<=24;i++){
                           info+=String.format("%-30s",rs.getMetaData().getColumnName(i));
                           info+=rs.getString(i)+"\n";
                       }

                       connect.setInfo(info);

                       //设置连接驱动的MD5码
                       connect.setDrivermd5(new MD5Util().getMD5Checksum(Paths.get("extlib/"+connect.getDbtype()+"/"+connect.getDriver()).toFile().getAbsolutePath()));

                   }
                   psmt=conn.prepareStatement("insert into t_connect(c_parentid,c_level,c_expand,c_name,c_dbtype,c_driver,c_ip,c_port,c_database,c_readonly,c_username,c_password,c_props,c_info,c_drivermd5,c_dbversion) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
                   psmt.setObject(1,connect.getParentId());
                   psmt.setObject(2,connect.getLevel());
                   psmt.setObject(3,connect.getExpand());
                   psmt.setObject(4,connect.getName());
                   psmt.setObject(5,connect.getDbtype());
                   psmt.setObject(6,connect.getDriver());
                   psmt.setObject(7,connect.getIp());
                   psmt.setObject(8,connect.getPort());
                   psmt.setObject(9,connect.getCatalog());
                   psmt.setObject(10,connect.getReadonly());
                   psmt.setObject(11,connect.getUsername());
                   psmt.setObject(12,SecretCipher.encryptIfPlain(connect.getPassword()));
                   psmt.setObject(13,connect.getProps());
                   psmt.setObject(14,connect.getInfo());
                   psmt.setObject(15,connect.getDrivermd5());
                   psmt.setObject(16,connect.getDbversion());

                   psmt.executeUpdate();
                   psmt=conn.prepareStatement("select max(c_id) from t_connect");
                   ResultSet rs=psmt.executeQuery();
                   while (rs.next()) {
                       connect.setId(rs.getInt(1)); //获取到ID赋值给connect对象
                   }
                   rs.close();
                   psmt.close();
                   if(connection!=null){
                       connection.close(); //测试连接完成后关闭释放
                   }
               } catch (Exception e) {
                   log.error("SQLite operation failed", e);
                   return_val=e.getMessage();
               }
               return return_val;
           }

   */
    //创建连接，如果错误返回错误信息，在调用出弹出提示
    public static String saveSqlHistory(UpdateResult updateResult)  {
        String return_val = "";
        PreparedStatement psmt = null;
        try {
            psmt=conn.prepareStatement("insert into t_sqlhistory values(?,?,?,?,?,?,?,?)");
            psmt.setObject(1,updateResult.getConnectId());
            psmt.setObject(2,updateResult.getDatabase());
            psmt.setObject(3,updateResult.getUpdateSql());
            psmt.setObject(4,updateResult.getStartTime());
            psmt.setObject(5,updateResult.getEndTime());
            psmt.setObject(6,updateResult.getElapsedTime());
            psmt.setObject(7,updateResult.getAffectedRows());
            psmt.setObject(8,updateResult.getMark());
            psmt.executeUpdate();
            psmt.close();
        } catch (Exception e) {
            log.error("SQLite operation failed", e);
            return_val=e.getMessage();
        }
        return return_val;
    }



    //创建连接，如果错误返回错误信息，在调用出弹出提示
    public static List<UpdateResult> getSqlHistoryList(Integer Id)  {
        List<UpdateResult> return_val = new ArrayList<>();
        PreparedStatement psmt = null;
        ResultSet rs = null;
        UpdateResult updateResult=new UpdateResult();
        try {
            psmt=conn.prepareStatement("select * from t_sqlhistory where c_connectid=?");
            psmt.setObject(1,Id);
            rs=psmt.executeQuery();
            while (rs.next()) {
                updateResult=new UpdateResult();
                updateResult.setDatabase(rs.getString(2));
                updateResult.setUpdateSql(rs.getString(3));
                updateResult.setStartTime(rs.getString(4));
                updateResult.setEndTime(rs.getString(5));
                updateResult.setElapsedTime(rs.getString(6));
                updateResult.setAffectedRows(rs.getInt(7));
                updateResult.setMark(rs.getString(8));
                return_val.add(updateResult);
            }
            rs.close();
            psmt.close();
        } catch (Exception e) {
            log.error("SQLite operation failed", e);
        }
        return return_val;
    }



    // ---- SSH FOLDER CRUD ----
    public static List<SshFolder> getSshFolders() {
        List<SshFolder> list = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT c_id, c_name, c_expand FROM t_ssh_folder ORDER BY c_name")) {
            while (rs.next()) {
                SshFolder f = new SshFolder();
                f.setId(rs.getInt(1));
                f.setName(rs.getString(2));
                f.setExpand(rs.getInt(3));
                list.add(f);
            }
        } catch (Exception e) {
            log.error("Failed to load SSH folders", e);
        }
        return list;
    }

    public static boolean createSshFolder(SshFolder folder) {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO t_ssh_folder (c_name, c_expand) VALUES (?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, folder.getName());
            ps.setInt(2, folder.getExpand());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) folder.setId(keys.getInt(1));
            }
            return true;
        } catch (Exception e) {
            log.error("Failed to create SSH folder", e);
            return false;
        }
    }

    public static boolean updateSshFolder(SshFolder folder) {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE t_ssh_folder SET c_name=?, c_expand=? WHERE c_id=?")) {
            ps.setString(1, folder.getName());
            ps.setInt(2, folder.getExpand());
            ps.setInt(3, folder.getId());
            ps.executeUpdate();
            return true;
        } catch (Exception e) {
            log.error("Failed to update SSH folder", e);
            return false;
        }
    }

    public static boolean deleteSshFolder(SshFolder folder) {
        // 级联删除分类下的所有连接（c_parentid 指向分类），再删分类本身
        try (PreparedStatement psChildren = conn.prepareStatement("DELETE FROM t_ssh WHERE c_parentid=?");
             PreparedStatement ps = conn.prepareStatement("DELETE FROM t_ssh_folder WHERE c_id=?")) {
            psChildren.setInt(1, folder.getId());
            psChildren.executeUpdate();
            ps.setInt(1, folder.getId());
            ps.executeUpdate();
            return true;
        } catch (Exception e) {
            log.error("Failed to delete SSH folder", e);
            return false;
        }
    }

    // ---- SSH CRUD ----
    public static java.util.List<SshConnect> getAllSsh() {
        java.util.List<SshConnect> list = new java.util.ArrayList<>();
        String sql = "SELECT c_id, c_parentid, c_name, c_host, c_port, c_username, c_password, "
                + "c_auth_type, c_key_path, c_key_passphrase, c_charset, c_info FROM t_ssh ORDER BY c_name";
        try (java.sql.Statement stmt = conn.createStatement();
             java.sql.ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                SshConnect sc = new SshConnect();
                sc.setId(rs.getInt("c_id"));
                sc.setParentId(rs.getInt("c_parentid"));
                sc.setName(rs.getString("c_name"));
                sc.setHost(rs.getString("c_host"));
                sc.setPort(rs.getString("c_port"));
                sc.setUsername(rs.getString("c_username"));
                sc.setPassword(SecretCipher.decryptIfEncrypted(rs.getString("c_password")));
                sc.setAuthType(rs.getString("c_auth_type") != null ? rs.getString("c_auth_type") : SshConnect.AUTH_PASSWORD);
                sc.setKeyPath(rs.getString("c_key_path") != null ? rs.getString("c_key_path") : "");
                sc.setKeyPassphrase(SecretCipher.decryptIfEncrypted(rs.getString("c_key_passphrase") != null ? rs.getString("c_key_passphrase") : ""));
                sc.setCharset(rs.getString("c_charset") != null ? rs.getString("c_charset") : "UTF-8");
                sc.setInfo(rs.getString("c_info") != null ? rs.getString("c_info") : "");
                list.add(sc);
            }
        } catch (Exception e) {
            log.error("Failed to load SSH connections", e);
        }
        return list;
    }

    public static String createSsh(SshConnect sc) {
        String sql = "INSERT INTO t_ssh (c_parentid, c_name, c_host, c_port, c_username, c_password, "
                + "c_auth_type, c_key_path, c_key_passphrase, c_charset, c_info) VALUES (?,?,?,?,?,?,?,?,?,?,?)";
        try (java.sql.PreparedStatement ps = conn.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, sc.getParentId());
            ps.setString(2, sc.getName());
            ps.setString(3, sc.getHost());
            ps.setString(4, sc.getPort());
            ps.setString(5, sc.getUsername());
            ps.setString(6, SecretCipher.encryptIfPlain(sc.getPassword()));
            ps.setString(7, sc.getAuthType());
            ps.setString(8, sc.getKeyPath());
            ps.setString(9, SecretCipher.encryptIfPlain(sc.getKeyPassphrase()));
            ps.setString(10, sc.getCharset());
            ps.setString(11, sc.getInfo());
            ps.executeUpdate();
            try (java.sql.ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    sc.setId(keys.getInt(1));
                }
            }
            return "";
        } catch (Exception e) {
            log.error("Failed to create SSH connection", e);
            return e.getMessage();
        }
    }

    public static String updateSsh(SshConnect sc) {
        String sql = "UPDATE t_ssh SET c_parentid=?, c_name=?, c_host=?, c_port=?, c_username=?, c_password=?, "
                + "c_auth_type=?, c_key_path=?, c_key_passphrase=?, c_charset=?, c_info=? WHERE c_id=?";
        try (java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, sc.getParentId());
            ps.setString(2, sc.getName());
            ps.setString(3, sc.getHost());
            ps.setString(4, sc.getPort());
            ps.setString(5, sc.getUsername());
            ps.setString(6, SecretCipher.encryptIfPlain(sc.getPassword()));
            ps.setString(7, sc.getAuthType());
            ps.setString(8, sc.getKeyPath());
            ps.setString(9, SecretCipher.encryptIfPlain(sc.getKeyPassphrase()));
            ps.setString(10, sc.getCharset());
            ps.setString(11, sc.getInfo());
            ps.setInt(12, sc.getId());
            ps.executeUpdate();
            return "";
        } catch (Exception e) {
            log.error("Failed to update SSH connection", e);
            return e.getMessage();
        }
    }

    public static boolean deleteSsh(SshConnect sc) {
        try (java.sql.PreparedStatement ps = conn.prepareStatement("DELETE FROM t_ssh WHERE c_id=?")) {
            ps.setInt(1, sc.getId());
            ps.executeUpdate();
            return true;
        } catch (Exception e) {
            log.error("Failed to delete SSH connection", e);
            return false;
        }
    }

    // ---- MIGRATION FOLDER CRUD ----
    public static List<MigrationFolder> getMigrationFolders() {
        List<MigrationFolder> list = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT c_id, c_name, c_expand FROM t_migration_folder ORDER BY c_name")) {
            while (rs.next()) {
                MigrationFolder f = new MigrationFolder();
                f.setId(rs.getInt(1));
                f.setName(rs.getString(2));
                f.setExpand(rs.getInt(3));
                list.add(f);
            }
        } catch (Exception e) {
            log.error("Failed to load migration folders", e);
        }
        return list;
    }

    public static boolean createMigrationFolder(MigrationFolder folder) {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO t_migration_folder (c_name, c_expand) VALUES (?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, folder.getName());
            ps.setInt(2, folder.getExpand());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) folder.setId(keys.getInt(1));
            }
            return true;
        } catch (Exception e) {
            log.error("Failed to create migration folder", e);
            return false;
        }
    }

    public static boolean updateMigrationFolder(MigrationFolder folder) {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE t_migration_folder SET c_name=?, c_expand=? WHERE c_id=?")) {
            ps.setString(1, folder.getName());
            ps.setInt(2, folder.getExpand());
            ps.setInt(3, folder.getId());
            ps.executeUpdate();
            return true;
        } catch (Exception e) {
            log.error("Failed to update migration folder", e);
            return false;
        }
    }

    public static boolean deleteMigrationFolder(MigrationFolder folder) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM t_migration_folder WHERE c_id=?")) {
            ps.setInt(1, folder.getId());
            ps.executeUpdate();
            return true;
        } catch (Exception e) {
            log.error("Failed to delete migration folder", e);
            return false;
        }
    }

    // ---- MIGRATION TASK CRUD ----
    /** 检查迁移任务名是否已被其他任务占用（大小写不敏感，excludeId 用于重命名时排除自身）。 */
    public static boolean checkMigrationTaskNameExists(String name, long excludeId) {
        if (name == null || name.trim().isEmpty()) {
            return false;
        }
        String sql = "SELECT 1 FROM t_migration_task WHERE lower(c_name) = lower(?) AND c_id != ? LIMIT 1";
        return Boolean.TRUE.equals(withSqliteLock(() -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, name.trim());
                ps.setLong(2, excludeId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            } catch (SQLException e) {
                log.error("Failed to check migration task name", e);
                return false;
            }
        }));
    }

    public static List<MigrationTask> getAllMigrationTasks() {
        List<MigrationTask> list = new ArrayList<>();
        String sql = "SELECT c_id, c_parentid, c_name, c_source_id, c_target_id, c_target_database, c_target_schema, "
                + "c_options, c_objects, c_mappings, c_info, "
                + "c_last_start_time, c_last_end_time, c_run_counts FROM t_migration_task ORDER BY c_name";
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                MigrationTask task = new MigrationTask();
                task.setId(rs.getInt("c_id"));
                task.setParentId(rs.getInt("c_parentid"));
                task.setName(rs.getString("c_name"));
                task.setSourceId(rs.getInt("c_source_id"));
                task.setTargetId(rs.getInt("c_target_id"));
                task.setTargetDatabase(rs.getString("c_target_database") != null ? rs.getString("c_target_database") : "");
                task.setTargetSchema(rs.getString("c_target_schema") != null ? rs.getString("c_target_schema") : "");
                // 五个迁移参数（结构/数据/覆盖/清空表/线程数）存于单列 c_options JSON
                task.decodeOptions(rs.getString("c_options"));
                task.setObjectsJson(rs.getString("c_objects") != null ? rs.getString("c_objects") : "[]");
                task.setMappingsJson(rs.getString("c_mappings") != null ? rs.getString("c_mappings") : "{}");
                task.setInfo(rs.getString("c_info") != null ? rs.getString("c_info") : "");
                task.setLastStartTime(rs.getString("c_last_start_time") != null ? rs.getString("c_last_start_time") : "");
                task.setLastEndTime(rs.getString("c_last_end_time") != null ? rs.getString("c_last_end_time") : "");
                task.setRunCountsJson(rs.getString("c_run_counts") != null ? rs.getString("c_run_counts") : "{}");
                // 从最近运行结果恢复任务状态着色：有失败→FAILED，跑过且无失败→SUCCESS
                long[] runTotals = MigrationTask.totalRunCounts(task.getRunCountsJson());
                String runCounts = task.getRunCountsJson();
                if (runCounts.contains("\"CANCELLED\"")) {
                    task.setLastRunResult(MigrationTask.RunResult.CANCELLED);
                } else if (runCounts.contains("\"FAILED\"")) {
                    task.setLastRunResult(MigrationTask.RunResult.FAILED);
                } else if (runTotals[1] > 0) {
                    task.setLastRunResult(MigrationTask.RunResult.FAILED);
                } else if (!task.getLastStartTime().isBlank()) {
                    task.setLastRunResult(MigrationTask.RunResult.SUCCESS);
                }
                list.add(task);
            }
        } catch (Exception e) {
            log.error("Failed to load migration tasks", e);
        }
        return list;
    }

    public static boolean createMigrationTask(MigrationTask task) {
        return withSqliteLock(() -> createMigrationTaskLocked(task));
    }

    private static boolean createMigrationTaskLocked(MigrationTask task) {
        String sql = "INSERT INTO t_migration_task (c_parentid, c_name, c_source_id, c_target_id, c_target_database, "
                + "c_target_schema, c_options, c_objects, c_mappings, c_info, "
                + "c_last_start_time, c_last_end_time, c_run_counts) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, task.getParentId());
            ps.setString(2, task.getName());
            ps.setInt(3, task.getSourceId());
            ps.setInt(4, task.getTargetId());
            ps.setString(5, task.getTargetDatabase());
            ps.setString(6, task.getTargetSchema());
            ps.setString(7, task.encodeOptions());
            ps.setString(8, task.getObjectsJson());
            ps.setString(9, task.getMappingsJson());
            ps.setString(10, task.getInfo());
            ps.setString(11, task.getLastStartTime());
            ps.setString(12, task.getLastEndTime());
            ps.setString(13, task.getRunCountsJson());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) task.setId(keys.getInt(1));
            }
            return true;
        } catch (Exception e) {
            log.error("Failed to create migration task", e);
            return false;
        }
    }

    public static boolean updateMigrationTask(MigrationTask task) {
        return withSqliteLock(() -> updateMigrationTaskLocked(task));
    }

    /**
     * 窄更新任务的 targetModeId：在 SQLite 共享锁内只改 c_options JSON 的 targetModeId 键，
     * 避免迁移工作线程用内存 task 整行覆盖并发修改的其他列/选项。
     */
    public static boolean updateMigrationTaskTargetModeId(int taskId, String modeId) {
        if (taskId <= 0) return false;
        return withSqliteLock(() -> {
            try {
                String currentOptions = null;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT c_options FROM t_migration_task WHERE c_id=?")) {
                    ps.setInt(1, taskId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) currentOptions = rs.getString(1);
                    }
                }
                org.json.JSONObject obj = currentOptions == null || currentOptions.isBlank()
                        ? new org.json.JSONObject() : new org.json.JSONObject(currentOptions);
                obj.put("targetModeId", modeId == null ? "" : modeId);
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE t_migration_task SET c_options=? WHERE c_id=?")) {
                    ps.setString(1, obj.toString());
                    ps.setInt(2, taskId);
                    ps.executeUpdate();
                    return true;
                }
            } catch (Exception e) {
                log.error("Failed to update targetModeId for migration task {}", taskId, e);
                return false;
            }
        });
    }

    private static boolean updateMigrationTaskLocked(MigrationTask task) {
        String sql = "UPDATE t_migration_task SET c_parentid=?, c_name=?, c_source_id=?, c_target_id=?, "
                + "c_target_database=?, c_target_schema=?, c_options=?, c_objects=?, c_mappings=?, c_info=? WHERE c_id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, task.getParentId());
            ps.setString(2, task.getName());
            ps.setInt(3, task.getSourceId());
            ps.setInt(4, task.getTargetId());
            ps.setString(5, task.getTargetDatabase());
            ps.setString(6, task.getTargetSchema());
            ps.setString(7, task.encodeOptions());
            ps.setString(8, task.getObjectsJson());
            ps.setString(9, task.getMappingsJson());
            ps.setString(10, task.getInfo());
            ps.setInt(11, task.getId());
            ps.executeUpdate();
            return true;
        } catch (Exception e) {
            log.error("Failed to update migration task", e);
            return false;
        }
    }

    public static boolean deleteMigrationTask(MigrationTask task) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM t_migration_task WHERE c_id=?")) {
            deleteMigrationTaskRunItemsByTask(task.getId());
            ps.setInt(1, task.getId());
            ps.executeUpdate();
            return true;
        } catch (Exception e) {
            log.error("Failed to delete migration task", e);
            return false;
        }
    }

    public static boolean deleteMigrationTasksByParent(int folderId) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM t_migration_task WHERE c_parentid=?")) {
            deleteMigrationTaskRunItemsByParent(folderId);
            ps.setInt(1, folderId);
            ps.executeUpdate();
            return true;
        } catch (Exception e) {
            log.error("Failed to delete migration tasks by parent", e);
            return false;
        }
    }

    /** 更新任务最近一次运行结果（起止时间+按类型成功失败计数 JSON），不影响任务配置列。 */
    public static boolean updateMigrationTaskRunInfo(int taskId, String startTime, String endTime, String runCountsJson) {
        return updateMigrationTaskRunInfo(taskId, startTime, endTime, runCountsJson, null);
    }

    public static boolean updateMigrationTaskRunInfo(int taskId, String startTime, String endTime,
                                                     String runCountsJson, String verifySummaryJson) {
        return withSqliteLock(() -> updateMigrationTaskRunInfoLocked(
                taskId, startTime, endTime, runCountsJson, verifySummaryJson));
    }

    private static boolean updateMigrationTaskRunInfoLocked(int taskId, String startTime,
                                                             String endTime, String runCountsJson,
                                                             String verifySummaryJson) {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE t_migration_task SET c_last_start_time=?, c_last_end_time=?, c_run_counts=?, c_info=COALESCE(?, c_info) WHERE c_id=?")) {
            ps.setString(1, startTime);
            ps.setString(2, endTime);
            ps.setString(3, runCountsJson);
            ps.setString(4, verifySummaryJson);
            ps.setInt(5, taskId);
            ps.executeUpdate();
            return true;
        } catch (Exception e) {
            log.error("Failed to update migration task run info", e);
            return false;
        }
    }

    public static boolean deleteMigrationTaskRunItemsByTask(int taskId) {
        return withSqliteLock(() -> deleteMigrationTaskRunItemsByTaskLocked(taskId));
    }

    private static boolean deleteMigrationTaskRunItemsByTaskLocked(int taskId) {
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM t_migration_task_run_item WHERE c_task_id=?")) {
            ps.setInt(1, taskId);
            ps.executeUpdate();
            return true;
        } catch (Exception e) {
            log.error("Failed to delete migration task run items", e);
            return false;
        }
    }

    public static boolean deleteMigrationTaskRunItemsByParent(int folderId) {
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM t_migration_task_run_item WHERE c_task_id IN "
                        + "(SELECT c_id FROM t_migration_task WHERE c_parentid=?)")) {
            ps.setInt(1, folderId);
            ps.executeUpdate();
            return true;
        } catch (Exception e) {
            log.error("Failed to delete migration task run items by parent", e);
            return false;
        }
    }

    // ---- MIGRATION TASK RUN ITEM（逐对象明细，每次运行整批替换） ----
    /** 保存任务时先删除原详情行，再按当前设置完整重写。 */
    public static boolean createMigrationTaskRunItems(List<MigrationTaskRunItem> items) {
        return withSqliteLock(() -> createMigrationTaskRunItemsLocked(items));
    }

    private static boolean createMigrationTaskRunItemsLocked(List<MigrationTaskRunItem> items) {
        if (items == null || items.isEmpty()) {
            return true;
        }
        String sql = "INSERT INTO t_migration_task_run_item (c_task_id, c_kind, c_name, c_status, "
                + "c_start_time, c_end_time, c_source_rows, c_target_rows, c_speed, c_elapsed, c_progress, "
                + "c_error, c_error_sql, c_checksum, c_info) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        boolean restoreAutoCommit = false;
        try {
            restoreAutoCommit = conn.getAutoCommit();
            if (restoreAutoCommit) {
                conn.setAutoCommit(false);
            }
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (MigrationTaskRunItem item : items) {
                    ps.setInt(1, item.getTaskId());
                    ps.setString(2, item.getKind());
                    ps.setString(3, item.getName());
                    ps.setString(4, item.getStatus());
                    ps.setString(5, item.getStartTime());
                    ps.setString(6, item.getEndTime());
                    ps.setLong(7, item.getSourceRows());
                    ps.setLong(8, item.getTargetRows());
                    ps.setLong(9, item.getSpeed());
                    ps.setLong(10, item.getElapsed());
                    ps.setDouble(11, item.getProgress());
                    ps.setString(12, item.getError());
                    ps.setString(13, item.getErrorSql());
                    ps.setString(14, item.getChecksum());
                    ps.setString(15, item.getInfo());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            if (restoreAutoCommit) {
                conn.commit();
            }
            return true;
        } catch (Exception e) {
            try {
                if (restoreAutoCommit && !conn.getAutoCommit()) {
                    conn.rollback();
                }
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            log.error("Failed to create migration task run items", e);
            return false;
        } finally {
            if (restoreAutoCommit) {
                try {
                    conn.setAutoCommit(true);
                } catch (Exception e) {
                    log.warn("Restore SQLite auto-commit failed", e);
                }
            }
        }
    }

    /** 任务最近一次运行的逐对象明细（无记录返回空列表）。 */
    public static List<MigrationTaskRunItem> getMigrationTaskRunItems(int taskId) {
        return withSqliteLock(() -> getMigrationTaskRunItemsLocked(taskId));
    }

    private static List<MigrationTaskRunItem> getMigrationTaskRunItemsLocked(int taskId) {
        List<MigrationTaskRunItem> list = new ArrayList<>();
        String sql = "SELECT c_id, c_task_id, c_kind, c_name, c_status, c_start_time, c_end_time, "
                + "c_source_rows, c_target_rows, c_speed, c_elapsed, c_progress, c_error, c_error_sql, c_checksum, c_info "
                + "FROM t_migration_task_run_item WHERE c_task_id=? ORDER BY c_id";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, taskId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    MigrationTaskRunItem item = new MigrationTaskRunItem();
                    item.setId(rs.getInt("c_id"));
                    item.setTaskId(rs.getInt("c_task_id"));
                    item.setKind(rs.getString("c_kind") != null ? rs.getString("c_kind") : "");
                    item.setName(rs.getString("c_name") != null ? rs.getString("c_name") : "");
                    item.setStatus(rs.getString("c_status") != null ? rs.getString("c_status") : "");
                    item.setStartTime(rs.getString("c_start_time") != null ? rs.getString("c_start_time") : "");
                    item.setEndTime(rs.getString("c_end_time") != null ? rs.getString("c_end_time") : "");
                    item.setSourceRows(rs.getLong("c_source_rows"));
                    item.setTargetRows(rs.getLong("c_target_rows"));
                    item.setSpeed(rs.getLong("c_speed"));
                    long elapsed = rs.getLong("c_elapsed");
                    item.setElapsed(rs.wasNull() ? -1 : elapsed);
                    double progress = rs.getDouble("c_progress");
                    item.setProgress(rs.wasNull() ? -1 : progress);
                    item.setError(rs.getString("c_error") != null ? rs.getString("c_error") : "");
                    item.setErrorSql(rs.getString("c_error_sql") != null ? rs.getString("c_error_sql") : "");
                    item.setChecksum(rs.getString("c_checksum") != null ? rs.getString("c_checksum") : "");
                    item.setInfo(rs.getString("c_info") != null ? rs.getString("c_info") : "");
                    list.add(item);
                }
            }
        } catch (Exception e) {
            log.error("Failed to load migration task run items", e);
        }
        return list;
    }

}
