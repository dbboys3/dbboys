package com.dbboys.service;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.MetaObjectService;

/**
 * {@link MetaObjectService} 的基类：由组合根通过构造器注入连接服务与轻量引用服务，
 * 各对象服务不再依赖静态服务定位。
 */
public abstract class AbstractMetaObjectService implements MetaObjectService {
    private final ConnectionService connectionService;
    private final MetadataReferenceService metadataReferenceService;

    protected AbstractMetaObjectService(ConnectionService connectionService,
                                        MetadataReferenceService metadataReferenceService) {
        this.connectionService = connectionService;
        this.metadataReferenceService = metadataReferenceService;
    }

    @Override
    public ConnectionService connectionService() {
        return connectionService;
    }

    @Override
    public MetadataReferenceService metadataReferenceService() {
        return metadataReferenceService;
    }
}
