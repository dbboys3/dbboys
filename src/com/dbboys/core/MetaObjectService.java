package com.dbboys.core;

import com.dbboys.core.PlatformCapability;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.service.BackgroundSqlService;
import com.dbboys.ui.util.ReadOnlyGuard;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.db.MetadataLoadTimeout;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.Connect;
import com.dbboys.model.ForeignKey;
import com.dbboys.model.Index;
import com.dbboys.model.MetadataObjectRef;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.ObjectList;
import com.dbboys.model.Trigger;
import com.dbboys.model.UpdateResult;
import javafx.concurrent.Task;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public interface MetaObjectService {
    Logger LOG = LogManager.getLogger(MetaObjectService.class);

    @FunctionalInterface
    interface DdlFetcher {
        String fetch(Connect connect, Connection conn, String objectName) throws Exception;
    }

    @FunctionalInterface
    interface ObjectSqlPreparation {
        String prepare(Connect connect, Connection conn) throws Exception;
    }

    DdlFetcher ddlFetcher();

    ObjectList loadObjects(Connect connect, Connection conn, String databaseName) throws Exception;

    /**
     * 列表展示需要的描述和提示字段。默认实现兼容尚未拆分详情查询的服务；
     * 新实现应避免在这里重新读取对象清单。
     */
    default ObjectList loadObjectDetails(Connect connect, Connection conn, String databaseName) throws Exception {
        return loadObjects(connect, conn, databaseName);
    }

    /** 由实现类注入的连接服务，供各默认方法获取会话。 */
    ConnectionService connectionService();

    /** 由实现类注入的轻量引用服务，供 {@link #loadObjectReferences} 默认实现使用。 */
    com.dbboys.service.MetadataReferenceService metadataReferenceService();

    default <T> T withMetaSession(Connect connect,
                                  CatalogNode database,
                                  ConnectionService.SqlWork<T> work) throws Exception {
        return connectionService().withMetaSession(connect, database,
                conn -> work.apply(MetadataLoadTimeout.manageStatements(conn)));
    }

    default <T> T withDedicatedMetaSession(Connect connect,
                                           CatalogNode database,
                                           ConnectionService.SqlWork<T> work) throws Exception {
        return connectionService().withDedicatedMetaSession(connect, database,
                conn -> work.apply(MetadataLoadTimeout.manageStatements(conn)));
    }

    default String getDDL(Connect connect, CatalogNode database, String objectName) throws Exception {
        return withDedicatedMetaSession(connect, database,
                conn -> ddlFetcher().fetch(connect, conn, qualifyDdlObjectName(connect, database, objectName)));
    }

    /**
     * 无会话级模式切换的方言（SQL Server）：DDL 查询的对象名必须带模式限定，
     * 否则按登录默认模式（dbo）解析。其余方言原样返回。
     */
    static String qualifyDdlObjectName(Connect connect, CatalogNode database, String objectName) {
        try {
            if (connect == null || objectName == null || objectName.isBlank() || objectName.contains(".")
                    || !(database instanceof com.dbboys.model.Schema)
                    || !com.dbboys.core.DatabasePlatformResolver.getInstance()
                            .requirePlatform(connect).has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA)) {
                return objectName;
            }
        } catch (Exception e) {
            LOG.error("Exception caught and handled by fallback (no rethrow)", e);
            return objectName;
        }
        String schema = database.getName() == null ? "" : database.getName().trim();
        return schema.isEmpty() ? objectName : schema + "." + objectName.trim();
    }

    default ObjectList loadObjects(Connect connect, CatalogNode database) throws Exception {
        return withDedicatedMetaSession(connect, database,
                conn -> loadObjects(connect, conn, database.getName()));
    }

    /**
     * Loads item-level metadata in a separate asynchronous phase after names are shown,
     * for example table row counts, comments and sizes. Folder totals must stay in
     * {@link #loadObjectDetails(Connect, CatalogNode)}.
     */
    default ObjectList loadObjectItemDetails(Connect connect, CatalogNode database) throws Exception {
        return loadObjects(connect, database);
    }

    default ObjectList loadObjectDetails(Connect connect, CatalogNode database) throws Exception {
        return withDedicatedMetaSession(connect, database,
                conn -> loadObjectDetails(connect, conn, database.getName()));
    }

    /** 主树列表阶段只保留对象名和父对象名，并使用服务原有的会话切换逻辑。 */
    default List<MetadataObjectRef> loadObjectReferences(Connect connect, Connection conn,
                                                         String databaseName) throws Exception {
        MetadataObjectKind kind = metadataKind();
        if (kind != null) {
            return metadataReferenceService().load(connect, conn, databaseName, kind);
        }
        ObjectList list = loadObjects(connect, conn, databaseName);
        List<MetadataObjectRef> result = new ArrayList<>();
        if (list == null || list.getItems() == null) {
            return result;
        }
        for (Object value : list.getItems()) {
            if (!(value instanceof com.dbboys.model.TreeData object)
                    || object.getName() == null || object.getName().isBlank()) {
                continue;
            }
            String parent = "";
            if (object instanceof Index index) {
                parent = index.getTableName();
                if (parent == null || parent.isBlank()) {
                    parent = index.getTabname();
                }
            } else if (object instanceof ForeignKey foreignKey) {
                parent = foreignKey.getTableName();
            } else if (object instanceof Trigger trigger) {
                parent = trigger.getTableName();
            }
            result.add(new MetadataObjectRef(object.getName(), parent == null ? "" : parent));
        }
        return result;
    }

    /** 对象服务对应的轻量列表类型；非对象列表服务返回 null。 */
    default MetadataObjectKind metadataKind() {
        return null;
    }

    default List<MetadataObjectRef> loadObjectReferences(Connect connect, CatalogNode database) throws Exception {
        return withDedicatedMetaSession(connect, database,
                conn -> loadObjectReferences(connect, conn, database.getName()));
    }

    default void renameObject(Connect connect, String sql, Runnable onSucceededUi) {
        executeObjectSql(connect, sql, onSucceededUi);
    }

    default void deleteObject(Connect connect, String sql, Runnable onSucceededUi) {
        executeObjectSql(connect, sql, onSucceededUi);
    }

    default void executeObjectSql(Connect connect, String sql, Runnable onSucceededUi) {
        executeObjectSql(connect, (ignored, conn) -> sql, onSucceededUi);
    }

    /**
     * Execute an object-maintenance SQL after preparing it on the same
     * background connection. This lets dialects query index metadata in a
     * scoped mode and then execute their statement without opening a second
     * connection.
     */
    default void executeObjectSql(Connect connect, ObjectSqlPreparation preparation,
                                  Runnable onSucceededUi) {
        if (ReadOnlyGuard.showBlockedAlertIfReadOnly(connect)) {
            return;
        }
        BackgroundSqlTask backSqlTask = new BackgroundSqlTask();
        Task<Void> bgTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                UpdateResult updateResult = new UpdateResult();
                backSqlTask.setConnect(connect);
                long beginTime = System.currentTimeMillis();
                SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");
                try (Connection conn = connectionService().getConnectionWithSessionInit(connect)) {
                    if (conn == null) {
                        throw new Exception("ERROR");
                    }
                    backSqlTask.setConnection(conn);
                    String sql = preparation.prepare(connect, conn);

                    String effectiveDb = connect.getEffectiveCatalog();
                    updateResult.setConnectId(connect.getId());
                    updateResult.setDatabase(effectiveDb);
                    updateResult.setUpdateSql(sql);
                    updateResult.setStartTime(sdf.format(beginTime));

                    backSqlTask.setBeginTime(sdf.format(beginTime));
                    backSqlTask.setConnectName(connect.getName());
                    backSqlTask.setDatabaseName(effectiveDb);
                    backSqlTask.setSql(sql);
                    BackgroundSqlService.backSqlTaskList.add(backSqlTask);
                    BackgroundSqlService.updateBackSqlUIOnStart();

                    String execSql = stripTrailingSemicolon(sql);
                    backSqlTask.setFailedSql(execSql);
                    throwIfObjectSqlCancelled(backSqlTask, isCancelled());
                    try (Statement stmt = conn.createStatement()) {
                        backSqlTask.setStmt(stmt);
                        int affectRows = executeMaintenanceSql(stmt, execSql);
                        updateResult.setAffectedRows(affectRows);
                    }
                    long endtime = System.currentTimeMillis();
                    updateResult.setElapsedTime(String.format("%.3f", (endtime - beginTime) / 1000.0) + " sec");
                    updateResult.setEndTime(sdf.format(endtime));
                    updateResult.setMark(I18n.t("backsql.history.mark.ui_task", "界面操作任务,独立事务"));
                    LocalDbRepository.saveSqlHistory(updateResult);
                    throwIfObjectSqlCancelled(backSqlTask, isCancelled());
                } catch (CancellationException e) {
                    throw e;
                } catch (SQLException e) {
                    BackgroundSqlService.handleBackgroundSqlError(backSqlTask, e);
                    throw new Exception("error");
                } catch (Exception e) {
                    BackgroundSqlService.handleBackgroundSqlError(backSqlTask, e);
                    throw new Exception("error");
                } finally {
                    backSqlTask.setStmt(null);
                    backSqlTask.setConnection(null);
                    BackgroundSqlService.backSqlTaskList.remove(backSqlTask);
                    BackgroundSqlService.updateBackSqlUIOnFinish();
                }
                return null;
            }
        };
        bgTask.setOnSucceeded(event -> {
            if (onSucceededUi != null) {
                onSucceededUi.run();
            }
        });
        backSqlTask.setCancelAction(() -> bgTask.cancel(true));
        backSqlTask.setFuture(BackgroundSqlService.backSqlExecutor.submit(bgTask));
    }

    default void executeObjectSqls(Connect connect, List<String> sqlList, Runnable onSucceededUi) {
        executeObjectSqls(connect, sqlList, onSucceededUi, null);
    }

    default void executeObjectSqls(Connect connect, List<String> sqlList, Runnable onSucceededUi, Runnable onNotSucceededUi) {
        if (ReadOnlyGuard.showBlockedAlertIfReadOnly(connect)) {
            if (onNotSucceededUi != null) {
                onNotSucceededUi.run();
            }
            return;
        }
        if (sqlList == null || sqlList.isEmpty()) {
            return;
        }
        List<String> orderedSqlList = new ArrayList<>();
        for (String sql : sqlList) {
            if (sql == null) {
                continue;
            }
            String trimmed = sql.trim();
            if (!trimmed.isEmpty()) {
                orderedSqlList.add(trimmed);
            }
        }
        if (orderedSqlList.isEmpty()) {
            return;
        }

        BackgroundSqlTask backSqlTask = new BackgroundSqlTask();
        Task<Void> bgTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                backSqlTask.setConnect(connect);
                SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");
                long batchBeginTime = System.currentTimeMillis();
                String taskDatabase = connect.getEffectiveCatalog();
                String firstSql = stripTrailingSemicolon(orderedSqlList.get(0));
                backSqlTask.setBeginTime(sdf.format(batchBeginTime));
                backSqlTask.setConnectName(connect.getName());
                backSqlTask.setDatabaseName(taskDatabase);
                backSqlTask.setSql(firstSql);
                backSqlTask.setFailedSql(firstSql);
                backSqlTask.setProgress("0/" + orderedSqlList.size());
                BackgroundSqlService.backSqlTaskList.add(backSqlTask);
                BackgroundSqlService.updateBackSqlUIOnStart();
                try (Connection conn = connectionService().getConnectionWithSessionInit(connect)) {
                    if (conn == null) {
                        throw new Exception("ERROR");
                    }
                    backSqlTask.setConnection(conn);
                    for (int sqlIndex = 0; sqlIndex < orderedSqlList.size(); sqlIndex++) {
                        throwIfObjectSqlCancelled(backSqlTask, isCancelled());
                        String sql = orderedSqlList.get(sqlIndex);
                        String execSql = stripTrailingSemicolon(sql);
                        backSqlTask.setFailedSql(execSql);
                        long beginTime = System.currentTimeMillis();
                        UpdateResult updateResult = new UpdateResult();
                        updateResult.setConnectId(connect.getId());
                        updateResult.setDatabase(taskDatabase);
                        updateResult.setUpdateSql(execSql);
                        updateResult.setStartTime(sdf.format(beginTime));

                        backSqlTask.setSql(execSql);
                        BackgroundSqlService.updateTaskProgress(backSqlTask,
                                (sqlIndex + 1) + "/" + orderedSqlList.size());

                        try (Statement stmt = conn.createStatement()) {
                            backSqlTask.setStmt(stmt);
                            int affectRows = executeMaintenanceSql(stmt, execSql);
                            updateResult.setAffectedRows(affectRows);
                        } finally {
                            backSqlTask.setStmt(null);
                        }

                        long endtime = System.currentTimeMillis();
                        updateResult.setElapsedTime(String.format("%.3f", (endtime - beginTime) / 1000.0) + " sec");
                        updateResult.setEndTime(sdf.format(endtime));
                        updateResult.setMark(I18n.t("backsql.history.mark.ui_task", "界面操作任务,独立事务"));
                        LocalDbRepository.saveSqlHistory(updateResult);
                    }
                    throwIfObjectSqlCancelled(backSqlTask, isCancelled());
                } catch (CancellationException e) {
                    throw e;
                } catch (SQLException e) {
                    BackgroundSqlService.handleBackgroundSqlError(backSqlTask, e);
                    throw new Exception("error");
                } catch (Exception e) {
                    BackgroundSqlService.handleBackgroundSqlError(backSqlTask, e);
                    throw new Exception("error");
                } finally {
                    backSqlTask.setStmt(null);
                    backSqlTask.setConnection(null);
                    BackgroundSqlService.backSqlTaskList.remove(backSqlTask);
                    BackgroundSqlService.updateBackSqlUIOnFinish();
                }
                return null;
            }
        };
        bgTask.setOnSucceeded(event -> {
            if (onSucceededUi != null) {
                onSucceededUi.run();
            }
        });
        bgTask.setOnFailed(event -> {
            if (onNotSucceededUi != null) {
                onNotSucceededUi.run();
            }
        });
        bgTask.setOnCancelled(event -> {
            if (onNotSucceededUi != null) {
                onNotSucceededUi.run();
            }
        });
        backSqlTask.setCancelAction(() -> bgTask.cancel(true));
        backSqlTask.setFuture(BackgroundSqlService.backSqlExecutor.submit(bgTask));
    }

    private static void throwIfObjectSqlCancelled(BackgroundSqlTask task, boolean fxTaskCancelled) {
        if (task.isCancelled() || fxTaskCancelled || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("object operation cancelled");
        }
    }


    private static int executeMaintenanceSql(Statement stmt, String execSql) throws SQLException {
        boolean hasResultSet = stmt.execute(execSql);
        int affectedRows = stmt.getUpdateCount();
        int lastAffectedRows = affectedRows >= 0 ? affectedRows : 0;
        while (hasResultSet || affectedRows != -1) {
            if (hasResultSet) {
                try (ResultSet ignored = stmt.getResultSet()) {
                    // Some maintenance statements, such as MySQL ANALYZE TABLE, return a result set.
                }
            }
            hasResultSet = stmt.getMoreResults();
            affectedRows = stmt.getUpdateCount();
            if (affectedRows >= 0) {
                lastAffectedRows = affectedRows;
            }
        }
        return lastAffectedRows;
    }

    private static String stripTrailingSemicolon(String sql) {
        if (sql == null) return sql;
        String trimmed = sql.stripTrailing();
        String upper = trimmed.stripLeading().toUpperCase();
        if (upper.startsWith("BEGIN") || upper.startsWith("DECLARE")) {
            return trimmed;
        }
        if (trimmed.endsWith(";")) {
            return trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
