package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.MetaObjectService;
import com.dbboys.core.MetaObjectService.DdlFetcher;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.Connect;
import com.dbboys.model.Index;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.ObjectList;
import javafx.concurrent.Task;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public class IndexService extends AbstractMetaObjectService {
    private final DatabasePlatformResolver platformResolver;

    public IndexService(ConnectionService connectionService, MetadataReferenceService metadataReferenceService,
                      DatabasePlatformResolver platformResolver) {
        super(connectionService, metadataReferenceService);
        this.platformResolver = platformResolver;
    }

    @Override
    public MetadataObjectKind metadataKind() {
        return MetadataObjectKind.INDEX;
    }

    public Index getIndex(Connect connect, CatalogNode database,String objectName) throws Exception {
        return withMetaSession(connect, database, conn -> platformResolver.metadata(connect).getIndex(conn, database.getName(), objectName));
    }
    @Override
    public DdlFetcher ddlFetcher() {
        return (connect, conn, objectName) -> platformResolver.ddl(connect).printIndex(conn, objectName);
    }
    @Override
    public ObjectList loadObjects(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<Index> result = new ArrayList<>();
        objectList.setItems(result);
        result.addAll(repo.getIndexes(conn, databaseName));
        return objectList;
    }

    @Override
    public ObjectList loadObjectDetails(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<Index> result = new ArrayList<>();
        objectList.setItems(result);
        int count = repo.getIndexCount(conn, databaseName);
        String size = repo.getIndexSize(conn, databaseName);
        String info = count + "个";
        if (size != null) {
            info = info + "/" + size;
        }
        objectList.setInfo(info);
        return objectList;
    }

    public void refreshIndexMeta(Connect connect,
                                 CatalogNode database,
                                 String indexName,
                                 Consumer<Index> onLoadedUi,
                                 Runnable onFinishedUi) {
        Task<Index> indexMetaTask = new Task<>() {
            @Override
            protected Index call() throws Exception {
                return getIndex(connect, database, indexName);
            }
        };
        indexMetaTask.setOnSucceeded(event -> {
            Index index = indexMetaTask.getValue();
            if (index != null && index.getName() != null && onLoadedUi != null) {
                onLoadedUi.accept(index);
            }
            if (onFinishedUi != null) {
                onFinishedUi.run();
            }
        });
        indexMetaTask.setOnFailed(event -> {
            AppErrorHandler.handle(indexMetaTask.getException());
            if (onFinishedUi != null) {
                onFinishedUi.run();
            }
        });
        connect.executeSqlTask(indexMetaTask);
    }

    public void disableIndex(Connect connect, String sql, Runnable onSucceededUi) {
        executeObjectSql(connect, sql, onSucceededUi);
    }
    public void enableIndex(Connect connect, String sql, Runnable onSucceededUi) {
        executeObjectSql(connect, sql, onSucceededUi);
    }
}
