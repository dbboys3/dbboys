package com.dbboys.service.migration.type;

import java.util.List;

final class SqliteTypeRenderer implements TargetTypeRenderer {

    @Override
    public String render(TypeMapper.GenericType type, ColumnType column,
                         String targetName, List<String> warnings) {
        return switch (type) {
            case TINYINT, SMALLINT, INTEGER, BIGINT -> "INTEGER";
            case DECIMAL, FLOAT, DOUBLE -> "REAL";
            case BINARY, BLOB -> "BLOB";
            default -> "TEXT";
        };
    }
}
