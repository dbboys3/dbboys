package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.MetaObjectService;
import com.dbboys.core.MetaObjectService.DdlFetcher;
import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.model.ObjectList;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.View;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public class ViewService extends AbstractMetaObjectService {
    private final DatabasePlatformResolver platformResolver;

    public ViewService(ConnectionService connectionService, MetadataReferenceService metadataReferenceService,
                      DatabasePlatformResolver platformResolver) {
        super(connectionService, metadataReferenceService);
        this.platformResolver = platformResolver;
    }

    @Override
    public MetadataObjectKind metadataKind() {
        return MetadataObjectKind.VIEW;
    }

    @Override
    public ObjectList loadObjects(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<View> result = new ArrayList<>();
        objectList.setItems(result);
        result.addAll(repo.getViews(conn, databaseName));
        return objectList;
    }

    @Override
    public ObjectList loadObjectDetails(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<View> result = new ArrayList<>();
        objectList.setItems(result);
        int count = repo.getViewCount(conn, databaseName);
        objectList.setInfo(count + "个");
        return objectList;
    }
    @Override
    public DdlFetcher ddlFetcher() {
        return (connect, conn, objectName) -> platformResolver.ddl(connect).printView(conn, objectName);
    }

}
