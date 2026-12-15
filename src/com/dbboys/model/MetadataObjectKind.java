package com.dbboys.model;

/** 元数据树和迁移对象选择共用的轻量对象类型。 */
public enum MetadataObjectKind {
    SYSTEM_TABLE,
    TABLE,
    VIEW,
    INDEX,
    SEQUENCE,
    SYNONYM,
    TRIGGER,
    FUNCTION,
    PROCEDURE,
    PACKAGE,
    TYPE,
    QUEUE,
    JOB,
    RECYCLE_BIN,
    FOREIGN_KEY
}
