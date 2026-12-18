package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.MetaObjectService;
import com.dbboys.core.MetaObjectService.DdlFetcher;
import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.model.ObjectList;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.Sequence;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public class SequenceService extends AbstractMetaObjectService {
    private final DatabasePlatformResolver platformResolver;

    public SequenceService(ConnectionService connectionService, MetadataReferenceService metadataReferenceService,
                      DatabasePlatformResolver platformResolver) {
        super(connectionService, metadataReferenceService);
        this.platformResolver = platformResolver;
    }

    @Override
    public MetadataObjectKind metadataKind() {
        return MetadataObjectKind.SEQUENCE;
    }

    @Override
    public ObjectList loadObjects(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<Sequence> result = new ArrayList<>();
        objectList.setItems(result);
        result.addAll(repo.getSequences(conn, databaseName));
        return objectList;
    }

    @Override
    public ObjectList loadObjectDetails(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<Sequence> result = new ArrayList<>();
        objectList.setItems(result);
        int count = repo.getSequenceCount(conn, databaseName);
        objectList.setInfo(count + "个");
        return objectList;
    }
    @Override
    public DdlFetcher ddlFetcher() {
        return (connect, conn, objectName) -> platformResolver.ddl(connect).printSequence(conn, objectName);
    }
}
