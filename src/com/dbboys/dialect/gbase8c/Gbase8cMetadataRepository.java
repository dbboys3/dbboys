package com.dbboys.dialect.gbase8c;

import com.dbboys.dialect.common.OpenGaussFamilyMetadataRepository;
import com.dbboys.model.Function;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;
import com.dbboys.model.Schema;
import com.dbboys.model.Table;
import com.dbboys.model.Type;
import com.dbboys.model.View;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * GBase 8c metadata repository. All shared logic lives in {@link OpenGaussFamilyMetadataRepository}.
 */
public final class Gbase8cMetadataRepository extends OpenGaussFamilyMetadataRepository {

    private static final Set<String> SYSTEM_TABLES = Set.of("all_db_links");
    private static final Set<String> SYSTEM_VIEWS = Set.of("dual");

    private static final Set<String> SYSTEM_FUNCTIONS = Set.of(
            "bitand", "chartorowid", "cosh", "decode",
            "domnodelist_in", "domnodelist_out", "dump", "nanvl",
            "nls_lower", "nls_upper", "nvarchar2_transform", "nvarchar2send",
            "nvarchar2typmodin", "nvarchar2typmodout", "nvl2",
            "pg_get_expr_array",
            "raise_application_error", "rowid_cmp", "rowid_sortsupport",
            "rowideq", "rowidge", "rowidgt", "rowidin", "rowidle", "rowidlt",
            "rowidne", "rowidout", "rowidrecv", "rowidsend", "rowidtochar",
            "sinh", "tanh", "to_multi_byte", "to_single_byte",
            "varchar2_transform", "varchar2in", "varchar2out", "varchar2recv",
            "varchar2send", "varchar2typmodin", "varchar2typmodout");

    @Override
    protected List<Schema> filterSchemaList(List<Schema> schemas) {
        return com.dbboys.infra.config.SystemMetadataFilter.isShowSystemMetadata()
                ? schemas : filterSystemSchemas(schemas);
    }

    static List<Schema> filterSystemSchemas(Collection<Schema> schemas) {
        return filterExcludedSchemas("GBASE 8C", schemas);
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
        return switch (kind) {
            case TABLE -> refs.stream().filter(ref -> ref != null && !isSystemTable(ref.name())).toList();
            case VIEW -> refs.stream().filter(ref -> ref != null && !isSystemView(ref.name())).toList();
            case FUNCTION -> refs.stream().filter(ref -> ref != null && !isSystemFunction(ref.name())).toList();
            case TYPE -> refs.stream().filter(ref -> ref != null && !isSystemObjectType(ref.name())).toList();
            default -> refs;
        };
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

    @Override
    public int getUserTablesCount(Connection conn) throws SQLException {
        return getUserTablesCount(conn, null);
    }

    @Override
    public int getUserTablesCount(Connection conn, String databaseName) throws SQLException {
        return getObjectReferences(conn, databaseName, MetadataObjectKind.TABLE).size();
    }

    @Override
    public List<Table> getUserTables(Connection conn, String databaseName) throws SQLException {
        return super.getUserTables(conn, databaseName).stream()
                .filter(table -> table != null && !isSystemTable(table.getName()))
                .toList();
    }

    @Override
    public int getViewCount(Connection conn) throws SQLException {
        return getViewCount(conn, null);
    }

    @Override
    public int getViewCount(Connection conn, String databaseName) throws SQLException {
        return getObjectReferences(conn, databaseName, MetadataObjectKind.VIEW).size();
    }

    @Override
    public int getObjectTypeCount(Connection conn, String databaseName) throws SQLException {
        return getObjectReferences(conn, databaseName, MetadataObjectKind.TYPE).size();
    }

    @Override
    public List<View> getViews(Connection conn, String databaseName) throws SQLException {
        return super.getViews(conn, databaseName).stream()
                .filter(view -> view != null && !isSystemView(view.getName()))
                .toList();
    }

    @Override
    public List<Type> getObjectTypes(Connection conn, String databaseName) throws SQLException {
        return super.getObjectTypes(conn, databaseName).stream()
                .filter(type -> type != null && !isSystemObjectType(type.getName()))
                .toList();
    }

    static boolean isSystemObjectType(String typeName) {
        return typeName != null
                && "objecttab".equals(typeName.trim().toLowerCase(Locale.ROOT));
    }

    static boolean isSystemTable(String tableName) {
        return tableName != null
                && SYSTEM_TABLES.contains(tableName.trim().toLowerCase(Locale.ROOT));
    }

    static boolean isSystemView(String viewName) {
        return viewName != null
                && SYSTEM_VIEWS.contains(viewName.trim().toLowerCase(Locale.ROOT));
    }

    static boolean isSystemFunction(String functionName) {
        if (functionName == null) {
            return false;
        }
        String name = functionName.trim().toLowerCase(Locale.ROOT);
        return SYSTEM_FUNCTIONS.contains(name)
                || "dblink".equals(name)
                || name.startsWith("dblink_");
    }
}
