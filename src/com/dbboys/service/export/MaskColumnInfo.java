package com.dbboys.service.export;

public record MaskColumnInfo(String name, boolean lob) {
    public MaskColumnInfo {
        name = name == null ? "" : name;
    }
}
