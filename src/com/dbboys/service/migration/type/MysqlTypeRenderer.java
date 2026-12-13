package com.dbboys.service.migration.type;

import java.util.List;

final class MysqlTypeRenderer implements TargetTypeRenderer {

    @Override
    public String render(TypeMapper.GenericType type, ColumnType column,
                         String targetName, List<String> warnings) {
        int length = column.length();
        int precision = column.precision();
        int scale = column.scale();
        String name = column.name();

        return switch (type) {
            case TINYINT -> "TINYINT";
            case SMALLINT -> "SMALLINT";
            case INTEGER -> "INT";
            case BIGINT -> "BIGINT";
            case DECIMAL -> {
                if (precision <= 0) {
                    yield "DECIMAL";
                }
                int effectivePrecision = Math.min(precision, 65);
                int effectiveScale = Math.min(Math.max(scale, 0),
                        Math.min(30, effectivePrecision));
                if (effectivePrecision != precision || effectiveScale != Math.max(scale, 0)) {
                    warnings.add("目标平台 MYSQL 的 DECIMAL 精度/小数位超限，列 " + name
                            + " 已改为 DECIMAL(" + effectivePrecision + ","
                            + effectiveScale + ")");
                }
                yield "DECIMAL(" + effectivePrecision + "," + effectiveScale + ")";
            }
            case FLOAT -> "FLOAT";
            case DOUBLE -> "DOUBLE";
            case CHAR -> "CHAR(" + (length > 0 ? length : 1) + ")";
            case VARCHAR -> {
                if (length <= 0) {
                    yield "VARCHAR(255)";
                }
                if (length > 16383) {
                    warnings.add("目标平台 MYSQL 的 VARCHAR 长度 " + length
                            + " 超限（>16383），列 " + name + " 已改为 TEXT");
                    yield "TEXT";
                }
                yield "VARCHAR(" + length + ")";
            }
            case TEXT -> "TEXT";
            case CLOB -> "LONGTEXT";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case DATETIME -> "DATETIME";
            case TIMESTAMP -> "DATETIME";
            case BINARY -> {
                if (length <= 0) {
                    yield "VARBINARY(255)";
                }
                if (length > 65535) {
                    warnings.add("目标平台 MYSQL 的 VARBINARY 长度 " + length
                            + " 超限（>65535），列 " + name + " 已改为 BLOB");
                    yield "BLOB";
                }
                yield "VARBINARY(" + length + ")";
            }
            case BLOB -> "LONGBLOB";
            case BOOLEAN -> "TINYINT(1)";
            case JSON -> "JSON";
            default -> {
                warnings.add("列 " + name + " 的源类型无法映射到 MYSQL，已兜底为 VARCHAR(255)");
                yield "VARCHAR(255)";
            }
        };
    }
}
