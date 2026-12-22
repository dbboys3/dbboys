package com.dbboys.core;

/**
 * 平台的声明式能力：对象树文件夹、导入导出、DDL 习惯、实例管理等开关。
 * 方言通过 {@link DatabasePlatform#capabilities()} 声明全集，
 * 消费方用 {@link DatabasePlatform#has(PlatformCapability)} 判断，
 * 新增能力时只需扩展本枚举，无需在接口上增加 default boolean 方法。
 */
public enum PlatformCapability {
    /** 包（Package）对象支持。 */
    SUPPORTS_PACKAGES,
    /** SQLMODE 兼容模式（GBase 8S、openGauss 系、达梦、人大金仓）。 */
    SUPPORTS_SQL_MODE,
    /** 模式/库对象树显示自定义类型文件夹。 */
    SUPPORTS_OBJECT_TYPES_FOLDER,
    /** 对象树显示队列为文件夹（如 Oracle AQ）。 */
    SUPPORTS_OBJECT_QUEUES_FOLDER,
    /** 模式树显示调度作业文件夹（如 Oracle ALL_SCHEDULER_JOBS 按 OWNER 过滤）。 */
    SUPPORTS_SCHEDULER_JOBS_FOLDER,
    /** 模式树显示回收站文件夹（如 Oracle USER_RECYCLEBIN）。 */
    SUPPORTS_RECYCLE_BIN_FOLDER,
    /** 对象树显示系统表/视图文件夹。 */
    SUPPORTS_SYSTEM_TABLES_FOLDER,
    /** 对象树显示序列文件夹。 */
    SUPPORTS_SEQUENCES_FOLDER,
    /** 对象树显示同义词文件夹。 */
    SUPPORTS_SYNONYMS_FOLDER,
    /** 对象树显示函数文件夹。 */
    SUPPORTS_FUNCTIONS_FOLDER,
    /** 对象树显示存储过程文件夹。 */
    SUPPORTS_PROCEDURES_FOLDER,
    /** 数据库级数据导入入口。 */
    SUPPORTS_DATABASE_IMPORT,
    /** 数据库级数据导出入口。 */
    SUPPORTS_DATABASE_EXPORT,
    /** 表列自增属性可编辑。 */
    SUPPORTS_EDITABLE_AUTO_INCREMENT,
    /** 无会话级模式切换的方言（SQL Server）：DDL 表名必须带模式限定。 */
    DDL_QUALIFIES_TABLE_WITH_SCHEMA,
    /** SQL 面板库下拉框直接列数据库而不是模式（如 SQL Server）。 */
    SQL_PANEL_COMBO_USES_DATABASES,
    /** 建模式对话框需要密码（oracle/dameng 的用户=模式模型需要）。 */
    CREATE_SCHEMA_WITH_PASSWORD,
    /** 支持新建数据库节点。 */
    CAN_CREATE_DATABASE,
    /** 建库对话框支持选择存储空间。 */
    SUPPORTS_CREATE_DATABASE_STORAGE_SPACE,
    /** 建库对话框支持选择字符集。 */
    SUPPORTS_CREATE_DATABASE_CHARSET,
    /** 建库对话框支持选择兼容模式。 */
    SUPPORTS_CREATE_DATABASE_COMPAT_MODE,
    /** 支持修改表类型（如 GBase 8S 的日志模式）。 */
    SUPPORTS_TABLE_TYPE_MODIFICATION,
    /** 支持将库/模式节点设为连接的默认数据库。 */
    SUPPORTS_SET_DEFAULT_DATABASE,
    /** 支持重命名数据库节点。 */
    SUPPORTS_RENAME_DATABASE_NODE,
    /** 表行数优先取表清单查询结果而非单独统计。 */
    PREFERS_TABLE_COUNT_FROM_TABLE_LIST_QUERY,
    /** 支持表日志模式切换。 */
    SUPPORTS_TABLE_LOGGING_TOGGLE,
    /** 支持模式级 SQL 脚本导入。 */
    SUPPORTS_SCHEMA_IMPORT_SCRIPT,
    /** 支持数据库级 SQL 脚本导入。 */
    SUPPORTS_DATABASE_IMPORT_SCRIPT,
    /** 支持模式导出。 */
    SUPPORTS_SCHEMA_EXPORT,
    /** 删除模式时连同其中对象一起删除。 */
    DELETE_SCHEMA_WITH_OBJECTS,
    /** 支持删除数据库节点。 */
    CAN_DROP_DATABASE,
    /** 元数据列表显示描述列。 */
    SHOW_METADATA_DESCRIPTIONS,
    /** 元数据列表显示警告列。 */
    SHOW_METADATA_WARNINGS,
    /** 元数据列表显示悬浮提示。 */
    SHOW_METADATA_TOOLTIPS
}
