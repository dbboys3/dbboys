package com.dbboys.dialect.gbase8c;

public final class Gbase8cRemoteFields {
    public static final String GC_PASSWORD = "gc_password";
    public static final String GC_INSTALL_PATH = "gc_install_path";
    public static final String GC_PORT = "gc_port";
    public static final String GC_LISTEN_ADDRESSES = "gc_listen_addresses";

    /** Detected GBase 8c bin directory on the remote host (set during install). */
    public static final String GC_BINDIR = "gc_bindir";
    /** Detected data directory (dataNode1 in cluster_config.xml). */
    public static final String GC_DATADIR = "gc_datadir";

    /** 官方部署文档：groupadd gbase; useradd -m -d /home/gbase gbase -g gbase。 */
    public static final String OS_USER_NAME = "gbase";
    public static final String OS_GROUP_NAME = "gbase";
    /** GBase 8c 初始数据库超级用户 = 执行安装的 OS 用户。 */
    public static final String LOGIN_USERNAME = "gbase";
    /** 初始用户禁止远程连接，安装后为远程访问单独创建的 SYSADMIN 用户。 */
    public static final String DB_USER_NAME = "dbadmin";
    public static final String DEFAULT_DATABASE = "postgres";

    private Gbase8cRemoteFields() {
    }
}
