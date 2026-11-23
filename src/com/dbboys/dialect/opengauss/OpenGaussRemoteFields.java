package com.dbboys.dialect.opengauss;

public final class OpenGaussRemoteFields {
    public static final String OG_PASSWORD = "og_password";
    public static final String OG_INSTALL_PATH = "og_install_path";
    public static final String OG_PORT = "og_port";
    public static final String OG_LISTEN_ADDRESSES = "og_listen_addresses";

    /** Detected openGauss bin directory on the remote host (set during install). */
    public static final String OG_BINDIR = "og_bindir";
    /** Detected data directory (dataNode1 in cluster_config.xml). */
    public static final String OG_DATADIR = "og_datadir";

    /** 官方部署文档惯例：groupadd dbgrp; useradd -g dbgrp -m -d /home/omm omm。 */
    public static final String OS_USER_NAME = "omm";
    public static final String OS_GROUP_NAME = "dbgrp";
    /** openGauss 初始数据库超级用户 = 执行安装的 OS 用户。 */
    public static final String LOGIN_USERNAME = "omm";
    /** 初始用户禁止远程连接，安装后为远程访问单独创建的 SYSADMIN 用户。 */
    public static final String DB_USER_NAME = "dbadmin";
    public static final String DEFAULT_DATABASE = "postgres";

    private OpenGaussRemoteFields() {
    }
}
