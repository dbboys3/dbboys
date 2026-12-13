package com.dbboys.service.migration.type;

import java.util.List;
import java.util.Locale;

final class PostgresTypeRenderer implements TargetTypeRenderer {

    @Override
    public String render(TypeMapper.GenericType type, ColumnType column,
                         String targetName, List<String> warnings) {
        int length = column.length();
        int precision = column.precision();
        int scale = column.scale();
        String name = column.name();

        return switch (type) {
            case TINYINT, SMALLINT -> "SMALLINT";
            case INTEGER -> "INTEGER";
            case BIGINT -> "BIGINT";
            case DECIMAL -> precision > 0
                    ? "NUMERIC(" + precision + "," + Math.max(scale, 0) + ")"
                    : "NUMERIC";
            case FLOAT -> "REAL";
            case DOUBLE -> "DOUBLE PRECISION";
            case CHAR -> "CHAR(" + (length > 0 ? length : 1) + ")";
            case VARCHAR -> length <= 0 || length > 10485760
                    ? "TEXT" : "VARCHAR(" + length + ")";
            case TEXT, CLOB -> "TEXT";
            case DATE -> "DATE";
            case TIME -> "TIME";
            case DATETIME, TIMESTAMP -> "TIMESTAMP";
            case BINARY, BLOB -> "BYTEA";
            case BOOLEAN -> "BOOLEAN";
            case JSON -> "JSON";
            default -> {
                warnings.add("列 " + name + " 的源类型无法映射到 "
                        + (targetName == null ? "" : targetName.toUpperCase(Locale.ROOT))
                        + "，已兜底为 TEXT");
                yield "TEXT";
            }
        };
    }
}
