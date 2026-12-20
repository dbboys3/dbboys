package com.dbboys.service.export;

public record MaskColumnInfo(String name, boolean lob, MaskColumnCategory category, String dataType) {
    public MaskColumnInfo {
        name = name == null ? "" : name;
        category = lob ? MaskColumnCategory.LOB
                : category == null ? MaskColumnCategory.OTHER : category;
        dataType = dataType == null ? "" : dataType.trim();
    }

    public MaskColumnInfo(String name, boolean lob, MaskColumnCategory category) {
        this(name, lob, category, "");
    }

    /** 兼容只关心 LOB 标记的调用方。 */
    public MaskColumnInfo(String name, boolean lob) {
        this(name, lob, MaskColumnCategory.OTHER, "");
    }

    /** 兼容旧调用：只区分字符串与其他类型。 */
    public MaskColumnInfo(String name, boolean lob, boolean string) {
        this(name, lob, string ? MaskColumnCategory.STRING : MaskColumnCategory.OTHER, "");
    }

    public boolean string() {
        return category == MaskColumnCategory.STRING;
    }

    public MaskColumnInfo mergeWith(MaskColumnInfo other) {
        if (other == null) {
            return this;
        }
        MaskColumnCategory mergedCategory = category == other.category
                ? category : MaskColumnCategory.OTHER;
        if (lob || other.lob) {
            mergedCategory = MaskColumnCategory.LOB;
        }
        String mergedType = mergeDataType(dataType, other.dataType);
        return new MaskColumnInfo(name, lob || other.lob, mergedCategory, mergedType);
    }

    private static String mergeDataType(String left, String right) {
        if (left == null || left.isBlank()) {
            return right == null ? "" : right;
        }
        if (right == null || right.isBlank() || left.equalsIgnoreCase(right)) {
            return left;
        }
        for (String part : left.split(" / ")) {
            if (part.trim().equalsIgnoreCase(right.trim())) {
                return left;
            }
        }
        return left + " / " + right;
    }
}
