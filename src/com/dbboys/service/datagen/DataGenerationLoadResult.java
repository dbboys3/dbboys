package com.dbboys.service.datagen;

import com.dbboys.model.ColumnsInfo;

import java.util.List;

/** 列加载会话返回的列信息及该会话实际生效的 SQLMODE。 */
public record DataGenerationLoadResult(List<ColumnsInfo> columns, String sqlMode) {

    public DataGenerationLoadResult {
        columns = columns == null ? List.of() : List.copyOf(columns);
        sqlMode = sqlMode == null ? "" : sqlMode;
    }
}
