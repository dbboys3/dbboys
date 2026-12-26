package com.dbboys.service.migration.type;

import java.util.List;
import java.util.Locale;

final class AnsiTypeRenderer implements TargetTypeRenderer {

    @Override
    public String render(TypeMapper.GenericType type, ColumnType column,
                         String targetName, List<String> warnings) {
        int length = column.length();
        int precision = column.precision();
        int scale = column.scale();
        String name = column.name();
        String target = targetName == null ? "" : targetName.toUpperCase(Locale.ROOT);
        String displayTarget = target.isEmpty() ? "?" : target;

        return switch (type) {
            case TINYINT -> {
                warnings.add("目标平台 " + displayTarget
                        + " 按 ANSI 近似映射，列 " + name + " 的 TINYINT 已改为 SMALLINT");
                yield "SMALLINT";
            }
            case SMALLINT -> "SMALLINT";
            case INTEGER -> "INTEGER";
            case BIGINT -> "BIGINT";
            case DECIMAL -> precision > 0
                    ? "DECIMAL(" + precision + "," + Math.max(scale, 0) + ")"
                    : ("DB2".equals(target)
                        ? "DECIMAL(31," + Math.min(Math.max(scale, 0), 30) + ")" // DB2 裸 DECIMAL 默认仅 (5,0)，易溢出
                        : "DECIMAL");
            case FLOAT -> "FLOAT";
            case DOUBLE -> "DOUBLE PRECISION";
            case CHAR -> "CHAR(" + (length > 0 ? length : 1) + ")";
            case VARCHAR -> "VARCHAR(" + (length > 0 ? length : 255) + ")";
            case TEXT, CLOB -> "CLOB";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case DATETIME -> {
                warnings.add("目标平台 " + displayTarget
                        + " 按 ANSI 近似映射，列 " + name + " 的 DATETIME 已改为 TIMESTAMP");
                yield "TIMESTAMP";
            }
            case TIMESTAMP -> "TIMESTAMP";
            case BINARY -> {
                warnings.add("目标平台 " + displayTarget
                        + " 按 ANSI 近似映射，列 " + name + " 的二进制类型已改为 BLOB");
                yield "BLOB";
            }
            case BLOB -> "BLOB";
            case BOOLEAN -> {
                warnings.add("目标平台 " + displayTarget
                        + " 按 ANSI 近似映射，列 " + name + " 使用 BOOLEAN，具体支持取决于驱动");
                yield "BOOLEAN";
            }
            case JSON -> {
                warnings.add("目标平台 " + displayTarget
                        + " 按 ANSI 近似映射，列 " + name + " 的 JSON 已改为 CLOB");
                yield "CLOB";
            }
            default -> {
                warnings.add("列 " + name + " 的源类型无法映射，已兜底为 VARCHAR(255)");
                yield "VARCHAR(255)";
            }
        };
    }
}
