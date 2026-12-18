package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.MetaObjectService;
import com.dbboys.model.Connect;
import com.dbboys.model.ObjectList;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.SchedulerJob;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public class SchedulerJobService extends AbstractMetaObjectService {

    private final DatabasePlatformResolver platformResolver;

    public SchedulerJobService(ConnectionService connectionService, MetadataReferenceService metadataReferenceService,
                      DatabasePlatformResolver platformResolver) {
        super(connectionService, metadataReferenceService);
        this.platformResolver = platformResolver;
    }

    @Override
    public MetadataObjectKind metadataKind() {
        return MetadataObjectKind.JOB;
    }

    @Override
    public ObjectList loadObjects(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<SchedulerJob> result = new ArrayList<>();
        objectList.setItems(result);
        List<String> names = repo.getSchedulerJobNames(conn, databaseName);
        for (String n : names) {
            if (n != null && !n.isBlank()) {
                result.add(new SchedulerJob(n.trim()));
            }
        }
        objectList.setInfo(result.size() + "个");
        return objectList;
    }

    @Override
    public DdlFetcher ddlFetcher() {
        return (connect, conn, objectName) -> platformResolver.ddl(connect).printSchedulerJob(conn, objectName);
    }
}
