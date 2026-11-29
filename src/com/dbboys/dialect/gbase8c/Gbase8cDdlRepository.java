package com.dbboys.dialect.gbase8c;

import com.dbboys.dialect.common.OpenGaussFamilyDdlRepository;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * GBase 8c DDL export repository. All shared logic lives in {@link OpenGaussFamilyDdlRepository}
 * (including the {@code public} default schema); only GBase 8c-specific hooks would remain here.
 */
public final class Gbase8cDdlRepository extends OpenGaussFamilyDdlRepository {

    @Override
    protected List<String> listUserDefinedTypes(Connection conn, String schema) throws SQLException {
        return super.listUserDefinedTypes(conn, schema).stream()
                .filter(typeName -> !Gbase8cMetadataRepository.isSystemObjectType(typeName))
                .toList();
    }

    @Override
    protected List<String> listSchemaObjects(Connection conn, String schema, String tableType) throws SQLException {
        return super.listSchemaObjects(conn, schema, tableType).stream()
                .filter(name -> "BASE TABLE".equalsIgnoreCase(tableType)
                        ? !Gbase8cMetadataRepository.isSystemTable(name)
                        : !Gbase8cMetadataRepository.isSystemView(name))
                .toList();
    }

    @Override
    protected boolean includeRoutineInExport(String routineName, String routineType) {
        return !"f".equalsIgnoreCase(routineType)
                || !Gbase8cMetadataRepository.isSystemFunction(routineName);
    }
}
