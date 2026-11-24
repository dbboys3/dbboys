package com.dbboys.dialect.kingbase;

public final class KingbaseRemoteFields {
    public static final String KB_PASSWORD = "kb_password";
    public static final String KB_INSTALL_PATH = "kb_install_path";
    public static final String KB_DATADIR = "kb_datadir";
    public static final String KB_PORT = "kb_port";
    public static final String KB_LISTEN_ADDRESSES = "kb_listen_addresses";
    public static final String KB_ENCODING = "kb_encoding";
    /** Default compatibility mode passed to initdb via --dbmode (e.g. oracle/mysql/pg). */
    public static final String KB_DBMODE = "kb_dbmode";
    public static final String KB_LICENSE_PATH = "kb_license_path";
    /** Detected KingbaseES bin directory on the remote host (set during install). */
    public static final String KB_BINDIR = "kb_bindir";

    public static final String OS_USER_NAME = "kingbase";
    public static final String OS_GROUP_NAME = "kingbase";
    public static final String LOGIN_USERNAME = "system";
    public static final String DEFAULT_DATABASE = "test";

    private KingbaseRemoteFields() {
    }
}
