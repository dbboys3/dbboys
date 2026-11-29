package com.dbboys.dialect.gbase8c;

import com.dbboys.dialect.common.OpenGaussFamilyMetadataRepository;
import com.dbboys.model.Function;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * GBase 8c metadata repository. All shared logic lives in {@link OpenGaussFamilyMetadataRepository}.
 */
public final class Gbase8cMetadataRepository extends OpenGaussFamilyMetadataRepository {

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
    public int getFunctionCount(Connection conn, boolean filterType) throws SQLException {
        return getFunctions(conn, currentSchema(conn), filterType).size();
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType,
                                String databaseName) throws SQLException {
        return getFunctions(conn, databaseName, filterType).size();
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
        return SYSTEM_FUNCTIONS.contains(name)
                || "dblink".equals(name)
                || name.startsWith("dblink_");
    }
}
