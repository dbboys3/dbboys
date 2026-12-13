package com.dbboys.service.migration.type;

import java.util.List;
import java.util.Locale;

final class InformixTypeRenderer implements TargetTypeRenderer {

    @Override
    public String render(TypeMapper.GenericType type, ColumnType column,
                         String targetName, List<String> warnings) {
        int length = column.length();
        int precision = column.precision();
        int scale = column.scale();
        String name = column.name();
        String target = targetName == null ? "" : targetName.toUpperCase(Locale.ROOT);

        return switch (type) {
            case TINYINT, SMALLINT -> "SMALLINT";
            case INTEGER -> "INTEGER";
            case BIGINT -> "BIGINT";
            case DECIMAL -> {
                if (precision > 0) {
                    int maxPrecision = "GBASE 8S".equals(target) ? 126 : 32;
                    int effectivePrecision = Math.min(precision, maxPrecision);
                    int maxScale = "GBASE 8S".equals(target) ? 30 : effectivePrecision;
                    int effectiveScale = Math.min(Math.max(scale, 0),
                            Math.min(maxScale, effectivePrecision));
                    if (effectivePrecision != precision || effectiveScale != Math.max(scale, 0)) {
                        warnings.add("目标平台 " + target + " 的 DECIMAL 精度/小数位超限，列 " + name
                                + " 已改为 DECIMAL(" + effectivePrecision + ","
                                + effectiveScale + ")");
                    }
                    yield "DECIMAL(" + effectivePrecision + "," + effectiveScale + ")";
                }
                yield "DECIMAL";
            }
            case FLOAT -> "SMALLFLOAT";
            case DOUBLE -> "FLOAT";
            case CHAR -> "CHAR(" + (length > 0 ? length : 1) + ")";
            case VARCHAR -> {
                if (length <= 0) {
                    yield "VARCHAR(255)";
                }
                if (length > 32739) {
                    warnings.add("目标平台 " + target + " 的 LVARCHAR 长度 " + length
                            + " 超限（>32739），列 " + name + " 已改为 TEXT");
                    yield "TEXT";
                }
                if (length > 255) {
                    yield "LVARCHAR(" + length + ")";
                }
                yield "VARCHAR(" + length + ")";
            }
            case TEXT, CLOB -> "TEXT";
            case DATE -> "DATE";
            case TIME -> {
                warnings.add("目标平台 " + target + " 无独立 TIME 类型，列 " + name
                        + " 已改为 DATETIME HOUR TO SECOND");
                yield "DATETIME HOUR TO SECOND";
            }
            case DATETIME -> "DATETIME YEAR TO SECOND";
            case TIMESTAMP -> "DATETIME YEAR TO FRACTION(3)";
            case BINARY, BLOB -> "BYTE";
            case BOOLEAN -> "BOOLEAN";
            case JSON -> {
                warnings.add("目标平台 " + target + " 无原生 JSON 类型，列 " + name + " 已改为 TEXT");
                yield "TEXT";
            }
            default -> {
                warnings.add("列 " + name + " 的源类型无法映射到 " + target
                        + "，已兜底为 VARCHAR(255)");
                yield "VARCHAR(255)";
            }
        };
    }
}
