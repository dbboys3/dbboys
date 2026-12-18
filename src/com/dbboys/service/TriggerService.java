package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.MetaObjectService;
import com.dbboys.core.MetaObjectService.DdlFetcher;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.Connect;
import com.dbboys.model.ObjectList;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.Trigger;
import javafx.concurrent.Task;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public class TriggerService extends AbstractMetaObjectService {
    private final DatabasePlatformResolver platformResolver;

    public TriggerService(ConnectionService connectionService, MetadataReferenceService metadataReferenceService,
                      DatabasePlatformResolver platformResolver) {
        super(connectionService, metadataReferenceService);
        this.platformResolver = platformResolver;
    }

    @Override
    public MetadataObjectKind metadataKind() {
        return MetadataObjectKind.TRIGGER;
    }

    public Trigger getTrigger(Connect connect, CatalogNode database,String objectName) throws Exception {
        return withMetaSession(connect, database, conn -> platformResolver.metadata(connect).getTrigger(conn, database.getName(), objectName));
    }

    @Override
    public ObjectList loadObjects(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<Trigger> result = new ArrayList<>();
        objectList.setItems(result);
        result.addAll(repo.getTriggers(conn, databaseName));
        return objectList;
    }

    @Override
    public ObjectList loadObjectDetails(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<Trigger> result = new ArrayList<>();
        objectList.setItems(result);
        int count = repo.getTriggerCount(conn, databaseName);
        objectList.setInfo(count + "个");
        return objectList;
    }
    @Override
    public DdlFetcher ddlFetcher() {
        return (connect, conn, objectName) -> platformResolver.ddl(connect).printTrigger(conn, objectName);
    }

    public void refreshTriggerMeta(Connect connect,
                                   CatalogNode database,
                                   String triggerName,
                                   Consumer<Trigger> onLoadedUi,
                                   Runnable onFinishedUi) {
        Task<Trigger> triggerMetaTask = new Task<>() {
            @Override
            protected Trigger call() throws Exception {
                return getTrigger(connect, database, triggerName);
            }
        };
        triggerMetaTask.setOnSucceeded(event -> {
            Trigger trigger = triggerMetaTask.getValue();
            if (trigger != null && trigger.getName() != null && onLoadedUi != null) {
                onLoadedUi.accept(trigger);
            }
            if (onFinishedUi != null) {
                onFinishedUi.run();
            }
        });
        triggerMetaTask.setOnFailed(event -> {
            AppErrorHandler.handle(triggerMetaTask.getException());
            if (onFinishedUi != null) {
                onFinishedUi.run();
            }
        });
        connect.executeSqlTask(triggerMetaTask);
    }


    public void disableTrigger(Connect connect, String sql, Runnable onSucceededUi) {
        executeObjectSql(connect, sql, onSucceededUi);
    }
    public void enableTrigger(Connect connect, String sql, Runnable onSucceededUi) {
        executeObjectSql(connect, sql, onSucceededUi);
    }
}
