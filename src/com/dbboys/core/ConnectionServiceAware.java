package com.dbboys.core;

/**
 * 需要访问 {@link ConnectionService} 的平台组件（方言、仓储等）实现本接口，
 * 由组合根（AppContext）在连接服务创建后统一注入，代替在服务定位器中静态查找。
 */
public interface ConnectionServiceAware {

    void setConnectionService(ConnectionService connectionService);
}
