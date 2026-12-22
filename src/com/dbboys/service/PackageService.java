package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.MetaObjectService;
import com.dbboys.core.MetaObjectService.DdlFetcher;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.dialect.common.OracleFamilySqlParser;
import com.dbboys.model.Connect;
import com.dbboys.model.DBPackage;
import com.dbboys.model.Database;
import com.dbboys.model.ObjectList;
import com.dbboys.model.MetadataObjectKind;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public class PackageService extends AbstractMetaObjectService {
    private final DatabasePlatformResolver platformResolver;

    public PackageService(ConnectionService connectionService, MetadataReferenceService metadataReferenceService,
                      DatabasePlatformResolver platformResolver) {
        super(connectionService, metadataReferenceService);
        this.platformResolver = platformResolver;
    }

    @Override
    public MetadataObjectKind metadataKind() {
        return MetadataObjectKind.PACKAGE;
    }

    @Override
    public ObjectList loadObjects(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<DBPackage> result = new ArrayList<>();
        objectList.setItems(result);
        result.addAll(repo.getPackages(conn, databaseName));
        return objectList;
    }

    @Override
    public ObjectList loadObjectDetails(Connect connect, Connection conn, String databaseName) throws SQLException {
        var repo = platformResolver.metadata(connect);
        ObjectList objectList = new ObjectList();
        List<DBPackage> result = new ArrayList<>();
        objectList.setItems(result);
        int count = repo.getPackageCount(conn, databaseName);
        objectList.setInfo(count + "个");
        return objectList;
    }
    @Override
    public DdlFetcher ddlFetcher() {
        return (connect, conn, objectName) -> platformResolver.ddl(connect).printPackage(conn, objectName);
    }

    public String getChildrenDDL(Connect connect, String packageDDL, String objectName) throws SQLException {
        SqlParser parser = SqlParserSelector.resolve(platformResolver, connect, null);
        if (parser instanceof OracleFamilySqlParser oracleFamilyParser) {
            return oracleFamilyParser.printPackageFunction(packageDDL, objectName);
        }
        throw new UnsupportedOperationException(
                "Package parsing requires an Oracle-compatible SQLMODE");
    }

}
