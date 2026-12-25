package com.dbboys.dialect.opengauss;

import com.dbboys.dialect.common.OpenGaussFamilyMetadataRepository;
import com.dbboys.model.Function;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;
import com.dbboys.model.Schema;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * openGauss metadata repository. All shared logic lives in {@link OpenGaussFamilyMetadataRepository}
 * (including the DBCOMPATIBILITY-aware database listing and {@code getTableSqlMode}).
 */
public final class OpenGaussMetadataRepository extends OpenGaussFamilyMetadataRepository {

    @Override
    protected List<Schema> filterSchemaList(List<Schema> schemas) {
        return com.dbboys.infra.config.SystemMetadataFilter.isShowSystemMetadata()
                ? schemas : filterSystemSchemas(schemas);
    }

    static List<Schema> filterSystemSchemas(Collection<Schema> schemas) {
        return filterExcludedSchemas("OPENGAUSS", schemas);
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType) throws SQLException {
        return getFunctionCount(conn, filterType, null);
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType,
                                String databaseName) throws SQLException {
        return getObjectReferences(conn, databaseName, MetadataObjectKind.FUNCTION).size();
    }

    @Override
    public List<MetadataObjectRef> getObjectReferences(Connection conn, String databaseName,
                                                        MetadataObjectKind kind) throws SQLException {
        List<MetadataObjectRef> refs = super.getObjectReferences(conn, databaseName, kind);
        if (kind == MetadataObjectKind.FUNCTION) {
            return refs.stream().filter(ref -> ref != null && !isSystemFunction(ref.name())).toList();
        }
        return refs;
    }

    @Override
    public List<Function> getFunctions(Connection conn, String databaseName,
                                       boolean filterType) throws SQLException {
        String schema = databaseName == null || databaseName.isBlank()
                ? currentSchema(conn) : databaseName;
        return super.getFunctions(conn, schema, filterType).stream()
                .filter(function -> function != null
                        && !isSystemFunction(function.getName()))
                .toList();
    }

    static boolean isSystemFunction(String functionName) {
        if (functionName == null) {
            return false;
        }
        String name = functionName.trim().toLowerCase(Locale.ROOT);
        return "dblink".equals(name) || name.startsWith("dblink_");
    }
}
