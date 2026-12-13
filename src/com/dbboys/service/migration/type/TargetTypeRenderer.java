package com.dbboys.service.migration.type;

import java.util.List;

/**
 * Renders a generic type as a target column type declaration.
 */
public interface TargetTypeRenderer {

    String render(TypeMapper.GenericType type, ColumnType column,
                  String targetName, List<String> warnings);
}
