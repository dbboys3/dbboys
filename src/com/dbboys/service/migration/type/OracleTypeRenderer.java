package com.dbboys.service.migration.type;

import java.util.List;
import java.util.Locale;

final class OracleTypeRenderer implements TargetTypeRenderer {

    @Override
    public String render(TypeMapper.GenericType type, ColumnType column,
                         String targetName, List<String> warnings) {
        int length = column.length();
        int precision = column.precision();
        int scale = column.scale();
        String name = column.name();
        String target = targetName == null ? "" : targetName.toUpperCase(Locale.ROOT);

        return switch (type) {
            case TINYINT -> "NUMBER(3)";
            case SMALLINT -> "NUMBER(5)";
            case INTEGER -> "NUMBER(10)";
            case BIGINT -> "NUMBER(19)";
            case DECIMAL -> {
                if (precision > 0) {
                    int effectivePrecision = Math.min(precision, 38);
                    int effectiveScale = Math.min(Math.max(scale, 0), 127);
                    if (effectivePrecision != precision || effectiveScale != Math.max(scale, 0)) {
                        warnings.add("目标平台 " + target + " 的 NUMBER 精度/小数位超限，列 " + name
                                + " 已改为 NUMBER(" + effectivePrecision + ","
                                + effectiveScale + ")");
                    }
                    yield "NUMBER(" + effectivePrecision + "," + effectiveScale + ")";
                }
                yield "NUMBER";
            }
            case FLOAT -> "FLOAT";
            case DOUBLE -> "DOUBLE PRECISION";
            case CHAR -> "CHAR(" + (length > 0 ? length : 1) + ")";
            case VARCHAR -> {
                if (length <= 0) {
                    yield "VARCHAR2(255)";
                }
                if (length > 4000) {
                    warnings.add("目标平台 " + target + " 不支持 VARCHAR 长度 " + length
                            + "（>4000），列 " + name + " 已改为 CLOB");
                    yield "CLOB";
                }
                yield "VARCHAR2(" + length + ")";
            }
            case TEXT, CLOB -> "CLOB";
            case JSON -> {
                warnings.add("目标平台 " + target + " 无原生 JSON 类型，列 " + name + " 已改为 CLOB");
                yield "CLOB";
            }
            case DATE -> "DATE";
            case TIME -> {
                warnings.add("目标平台 " + target + " 无独立 TIME 类型，列 " + name
                        + " 已改为 VARCHAR2(8)（HH24:MI:SS 文本）");
                yield "VARCHAR2(8)";
            }
            case DATETIME -> "DATE";
            case TIMESTAMP -> "TIMESTAMP";
            case BINARY -> {
                if (length > 0 && length <= 2000) {
                    yield "RAW(" + length + ")";
                }
                warnings.add("目标平台 " + target + " 的 RAW 最长 2000 字节，列 " + name
                        + " 已改为 BLOB");
                yield "BLOB";
            }
            case BLOB -> "BLOB";
            case BOOLEAN -> {
                warnings.add("目标平台 " + target + " 无原生布尔类型，列 " + name
                        + " 已改为 NUMBER(1)（1/0）");
                yield "NUMBER(1)";
            }
            default -> {
                warnings.add("列 " + name + " 的源类型无法映射到 " + target
                        + "，已兜底为 VARCHAR2(255)");
                yield "VARCHAR2(255)";
            }
        };
    }
}
