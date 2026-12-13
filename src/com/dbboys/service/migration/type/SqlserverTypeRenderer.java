package com.dbboys.service.migration.type;

import java.util.List;

final class SqlserverTypeRenderer implements TargetTypeRenderer {

    @Override
    public String render(TypeMapper.GenericType type, ColumnType column,
                         String targetName, List<String> warnings) {
        int length = column.length();
        int precision = column.precision();
        int scale = column.scale();
        String name = column.name();

        return switch (type) {
            case TINYINT -> "SMALLINT";
            case SMALLINT -> "SMALLINT";
            case INTEGER -> "INT";
            case BIGINT -> "BIGINT";
            case DECIMAL -> {
                if (precision > 0) {
                    int effectivePrecision = Math.min(precision, 38);
                    int effectiveScale = Math.min(Math.max(scale, 0), effectivePrecision);
                    if (effectivePrecision != precision || effectiveScale != Math.max(scale, 0)) {
                        warnings.add("目标平台 SQLSERVER 的 DECIMAL 精度/小数位超限，列 " + name
                                + " 已改为 DECIMAL(" + effectivePrecision + ","
                                + effectiveScale + ")");
                    }
                    yield "DECIMAL(" + effectivePrecision + "," + effectiveScale + ")";
                }
                warnings.add("目标平台 SQLSERVER 未提供 DECIMAL 精度，列 " + name
                        + " 已使用 DECIMAL(38,10)");
                yield "DECIMAL(38,10)";
            }
            case FLOAT -> "REAL";
            case DOUBLE -> "FLOAT";
            case CHAR -> length > 4000
                    ? "NVARCHAR(MAX)" : "NCHAR(" + (length > 0 ? length : 1) + ")";
            case VARCHAR -> {
                if (length <= 0) {
                    yield "NVARCHAR(255)";
                }
                yield length > 4000 ? "NVARCHAR(MAX)" : "NVARCHAR(" + length + ")";
            }
            case TEXT, CLOB, JSON -> "NVARCHAR(MAX)";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case DATETIME, TIMESTAMP -> "DATETIME2";
            case BINARY -> {
                if (length <= 0) {
                    yield "VARBINARY(255)";
                }
                yield length > 8000 ? "VARBINARY(MAX)" : "VARBINARY(" + length + ")";
            }
            case BLOB -> "VARBINARY(MAX)";
            case BOOLEAN -> "BIT";
            default -> {
                warnings.add("列 " + name + " 的源类型无法精确映射到 SQLSERVER，已兜底为 NVARCHAR(255)");
                yield "NVARCHAR(255)";
            }
        };
    }
}
