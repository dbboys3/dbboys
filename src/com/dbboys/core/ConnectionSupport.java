package com.dbboys.core;

import com.dbboys.model.Connect;
import org.json.JSONArray;
import org.json.JSONObject;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * 数据库平台的连接能力集合：建连参数、默认连接信息、连接属性处理、会话初始化与错误分类。
 */
public interface ConnectionSupport {
    Logger log = LogManager.getLogger(ConnectionSupport.class);

    ConnectionParams getConnectionParams(Connect connect) throws Exception;

    void sessionInit(Connection conn, Connect connect) throws Exception;

    default boolean supportsSessionInit() {
        return true;
    }

    default String defaultPort() {
        return "";
    }

    default String defaultDatabase() {
        return "";
    }

    default String defaultUsername() {
        return "";
    }

    default String defaultConnectionProps() {
        return "[]";
    }

    // ── 连接模型 / UI 提示 ──

    default ConnectionAddressType connectionAddressType() {
        return ConnectionAddressType.HOST_PORT;
    }

    default boolean supportsCredentials() {
        return true;
    }

    default java.util.List<String> excludedDriverJars() {
        return java.util.List.of();
    }

    default java.util.List<String> fileBrowserExtensions() {
        return java.util.List.of();
    }

    default String fileBrowserExtensionDescription() {
        return "";
    }

    default String fileBrowserDialogTitle() {
        return "";
    }

    default boolean supportsServiceName() {
        return false;
    }

    /** 连接时是否必须指定数据库名称（如 DB2 的 JDBC URL 必须包含库名）。 */
    default boolean requiresDatabaseName() {
        return false;
    }

    default String getServiceNameLabelI18nKey() {
        return "createconnect.label.service_name";
    }

    default String getServiceNameLabelDefault() {
        return "实例名/服务名";
    }

    default String getServiceNamePromptI18nKey() {
        return "createconnect.prompt.service_name";
    }

    default String getServiceNamePromptDefault() {
        return "实例名或服务名，例如 ORCLPDB";
    }

    default String getSessionCatalog(Connect connect) {
        if (connect == null) {
            return "";
        }
        String sessionCatalog = connect.getSessionCatalog();
        if (sessionCatalog != null && !sessionCatalog.isBlank()) {
            return sessionCatalog;
        }
        String catalog = connect.getCatalog();
        return catalog == null ? "" : catalog;
    }

    default void setSessionCatalog(Connect connect, String catalogName) {
        if (connect == null) {
            return;
        }
        connect.setSessionCatalog(catalogName);
        connect.setCatalog(catalogName);
    }

    default boolean supportsConnectionProperties() {
        String props = defaultConnectionProps();
        return props != null && !props.isBlank() && new JSONArray(props).length() > 0;
    }

    default String testConnectionSql() {
        return "SELECT 1";
    }

    default boolean testConnection(Connection conn) {
        if (conn == null) {
            return false;
        }
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(testConnectionSql())) {
            return rs.next();
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return false;
        }
    }

    default ChangeDatabaseFailureKind classifyChangeDatabaseFailure(SQLException e) {
        return ChangeDatabaseFailureKind.OTHER;
    }

    default String modifyProps(Connect connect, String propName, String propValue) {
        if (connect == null) {
            return null;
        }
        if (propName == null || propName.isBlank() || propValue == null) {
            return connect.getProps();
        }

        JSONArray jsonArray = new JSONArray(connect.getProps());
        boolean updated = false;
        for (int i = 0; i < jsonArray.length(); i++) {
            JSONObject jsonObject = jsonArray.getJSONObject(i);
            if (propName.equals(jsonObject.optString("propName"))) {
                jsonObject.put("propValue", propValue);
                updated = true;
            }
        }
        if (!updated) {
            JSONObject jsonObject = new JSONObject();
            jsonObject.put("propName", propName);
            jsonObject.put("propValue", propValue);
            jsonArray.put(jsonObject);
        }
        return jsonArray.toString();
    }

    /**
     * Normalize a connection property before comparing or applying it.
     * Dialects with aliases override this so comparisons use one representation.
     */
    default String normalizeConnectionPropertyValue(String propName, String propValue) {
        return propValue == null ? null : propValue.trim();
    }

    /**
     * Whether changing this property for another database requires a new JDBC
     * connection (GBase 8s DB_LOCALE is fixed for the lifetime of a connection).
     */
    default boolean reconnectWhenConnectionPropertyChanges(String propName) {
        return false;
    }

    /**
     * 建连前最后调整 JDBC 连接属性的方言钩子（默认不改动）。
     * 典型用途：Oracle 以 SYS 用户登录时自动附加 {@code internal_logon=sysdba}（ORA-28009）。
     */
    default void customizeConnectionProperties(Connect connect, java.util.Properties info) {
    }



    // === ALTER TABLE capability hints and platform-specific SQL ===

    default boolean supportsModifyColumn() {
        return true;
    }

    /** Whether ALTER TABLE ADD COLUMN supports BEFORE/AFTER position clauses (MySQL). */
    default boolean supportsColumnPosition() {
        return false;
    }

    default boolean supportsCommentOnTable() {
        return true;
    }

    default String renameColumnSql(String tableName, String oldName, String newName) {
        return "RENAME COLUMN " + tableName + "." + oldName + " TO " + newName;
    }

    default String renameTableSql(String oldName, String newName) {
        return "RENAME TABLE " + oldName + " TO " + newName;
    }

   default String dropColumnSql(String tableName, String columnName) {
       return "ALTER TABLE " + tableName + " DROP " + columnName;
   }
    /**
     * Returns the ALTER TABLE ADD statement(s) for adding multiple columns.
     * Default implementation merges columns into a single ADD clause (Informix/GBase style).
     * Override for dialects with different syntax (e.g. SQLite requires individual statements).
     */
    default String addColumnsSql(String tableName, java.util.List<String> columnDefs) {
        if (columnDefs == null || columnDefs.isEmpty()) {
            return "";
        }
        if (columnDefs.size() == 1) {
            return "ALTER TABLE " + tableName + " ADD " + columnDefs.get(0);
        }
       return "ALTER TABLE " + tableName + " ADD (" + String.join(", ", columnDefs) + ")";
   }
    /**
     * Returns the ALTER TABLE DROP statement(s) for dropping multiple columns.
     * Default implementation merges columns into a single DROP clause (Informix/GBase style).
     * Override for dialects with different syntax (e.g. SQLite requires individual statements).
     */
    default String dropColumnsSql(String tableName, java.util.List<String> columnNames) {
        if (columnNames == null || columnNames.isEmpty()) {
            return "";
        }
        if (columnNames.size() == 1) {
            return "ALTER TABLE " + tableName + " DROP " + columnNames.get(0);
        }
       return "ALTER TABLE " + tableName + " DROP (" + String.join(", ", columnNames) + ")";
   }
    /**
     * Returns the ALTER TABLE MODIFY statement(s) for modifying multiple column definitions.
     * Default implementation uses Informix/GBase style: ALTER TABLE t MODIFY (col1 type, col2 type).
     * Override for dialects with different syntax (e.g. MySQL uses MODIFY COLUMN, SQLite not supported).
     */
    default String modifyColumnsSql(String tableName, java.util.List<String> columnDefs) {
        if (columnDefs == null || columnDefs.isEmpty()) {
            return "";
        }
        return "ALTER TABLE " + tableName + " MODIFY (" + String.join(", ", columnDefs) + ")";
    }

    final class ConnectionParams {
        private final String url;
        private final String driverClassName;
        private final String jarFilePath;
        private final java.util.List<String> extraJarPaths;

        public ConnectionParams(String url, String driverClassName, String jarFilePath) {
            this(url, driverClassName, jarFilePath, java.util.List.of());
        }

        public ConnectionParams(String url, String driverClassName, String jarFilePath, java.util.List<String> extraJarPaths) {
            this.url = url;
            this.driverClassName = driverClassName;
            this.jarFilePath = jarFilePath;
            this.extraJarPaths = extraJarPaths != null ? extraJarPaths : java.util.List.of();
        }

        public String getUrl() {
            return url;
        }

        public String getDriverClassName() {
            return driverClassName;
        }

        public String getJarFilePath() {
            return jarFilePath;
        }

        public java.util.List<String> getExtraJarPaths() {
            return extraJarPaths;
        }
    }
}
