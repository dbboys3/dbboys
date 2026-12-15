package com.dbboys.model;

/**
 * 元数据列表的最小单元。{@code parent} 只用于索引、触发器和外键等
 * 必须依附宿主对象的条目，不包含描述、大小或提示字段。
 */
public record MetadataObjectRef(String name, String parent) {

    public MetadataObjectRef(String name) {
        this(name, "");
    }
}
