package com.dbboys.dialect.kingbase;

import com.dbboys.dialect.common.PostgreSqlFamilyDdlRepository;
import com.dbboys.infra.db.SqlRunner;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * KingbaseES DDL export repository. All shared logic lives in {@link PostgreSqlFamilyDdlRepository};
 * only KingbaseES-specific hook values remain here.
 */
public final class KingbaseDdlRepository extends PostgreSqlFamilyDdlRepository {
    private static final Logger log = LogManager.getLogger(KingbaseDdlRepository.class);
    private static final Pattern LEADING_COMMENTS = Pattern.compile(
            "(?is)^\\s*(?:(?:--[^\\r\\n]*(?:\\r?\\n|$))|(?:/\\*.*?\\*/\\s*))*");
    private static final Pattern PACKAGE_END_NAME = Pattern.compile(
            "(?is)\\bEND\\s+([A-Za-z_][A-Za-z0-9_$#]*)\\s*;");
    private static final Pattern CREATE_PACKAGE = Pattern.compile(
            "(?is)^CREATE\\s+(?:OR\\s+REPLACE\\s+)?"
                    + "(?:EDITIONABLE\\s+|EDITIONING\\s+|NONEDITIONABLE\\s+)?"
                    + "PACKAGE(\\s+BODY)?\\b");

    @Override
    protected String defaultSchemaName() {
        return "public";
    }

    @Override
    protected List<String> listSchemaObjects(Connection conn, String schema, String tableType) throws SQLException {
        return super.listSchemaObjects(conn, schema, tableType).stream()
                .filter(name -> !"VIEW".equalsIgnoreCase(tableType)
                        || !KingbaseMetadataRepository.isSystemViewName(name))
                .toList();
    }

    @Override
    protected boolean includeRoutineInExport(String routineName, String routineType,
                                             List<String> triggerNames) {
        if (!"f".equalsIgnoreCase(routineType)) {
            return true;
        }
        return !KingbaseMetadataRepository.isSystemFunctionName(routineName)
                && !KingbaseMetadataRepository.isTriggerGeneratedFunction(routineName, triggerNames);
    }

    /** KingbaseES 支持包：按模式列出包名（与元数据包列表同口径）。 */
    @Override
    protected List<String> listPackageNames(Connection conn, String schema) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
        return runner.query("""
                SELECT p.pkgname
                FROM sys_package p
                JOIN sys_namespace n ON n.oid = p.pkgnamespace
                WHERE n.nspname = ?
                ORDER BY p.pkgname
                """, List.of(schema), rs -> rs.getString(1));
    }

    @Override
    public String printPackage(Connection conn, String objectName) {
        try {
            String schema = parseSchema(objectName, conn);
            String name = parseObjectName(objectName);
            schema = normalizeIdentifierPart(schema);
            name = normalizeIdentifierPart(name);
            String spec = getMetadataDdl(conn, "PACKAGE", name, schema);
            String body = getMetadataDdl(conn, "PACKAGE BODY", name, schema);
            if (spec == null || spec.isBlank()) {
                String[] fallback = getPackageSource(conn, schema, name);
                spec = fallback[0];
                if (body == null || body.isBlank()) {
                    body = fallback[1];
                }
            }
            String combined = combinePackageDdl(spec, body, name);
            if (combined.isBlank()) {
                return "-- Package " + schema + "." + name + " not found";
            }
            return com.dbboys.service.ddl.DdlTextSupport.stripSchemaQualifier(combined, schema);
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return "-- Error: " + e.getMessage();
        }
    }

    @Override
    public String printType(Connection conn, String objectName) throws Exception {
        String schema = parseSchema(objectName, conn);
        String name = parseObjectName(objectName);
        schema = normalizeIdentifierPart(schema);
        name = normalizeIdentifierPart(name);
        String ddl = getMetadataDdl(conn, "OBJECT TYPE", name, schema);
        if (ddl == null || ddl.isBlank()) {
            ddl = getMetadataDdl(conn, "TYPE", name, schema);
        }
        if (ddl != null && !ddl.isBlank()) {
            return com.dbboys.service.ddl.DdlTextSupport.stripSchemaQualifier(ddl, schema);
        }
        String fallback = super.printType(conn, schema + "." + name);
        return fallback;
    }

    static String combinePackageDdl(String spec, String body) {
        return combinePackageDdl(spec, body, inferPackageName(spec, body));
    }

    static String combinePackageDdl(String spec, String body, String packageName) {
        StringBuilder result = new StringBuilder();
        String name = normalizePackageName(packageName);
        if (name.isBlank()) {
            name = inferPackageName(spec, body);
        }
        appendPackageUnit(result, spec, name, false);
        if (body != null && !body.isBlank()
                && (spec == null || !spec.toUpperCase(Locale.ROOT)
                .contains("PACKAGE BODY"))) {
            appendPackageUnit(result, body, name, true);
        }
        return result.toString().stripTrailing();
    }

    private static void appendPackageUnit(StringBuilder result, String ddl,
                                          String packageName, boolean body) {
        if (ddl == null || ddl.isBlank()) {
            return;
        }
        String unit = ddl.strip();
        while (unit.endsWith("/")) {
            unit = unit.substring(0, unit.length() - 1).stripTrailing();
        }
        if (!unit.endsWith(";")) {
            unit += ";";
        }
        unit = ensurePackageHeader(unit, packageName, body);
        if (result.length() > 0) {
            result.append('\n');
        }
        result.append(unit).append("\n/");
    }

    private static String ensurePackageHeader(String ddl, String packageName, boolean body) {
        String withoutLeadingComments = LEADING_COMMENTS.matcher(ddl).replaceFirst("").stripLeading();
        Matcher createMatcher = CREATE_PACKAGE.matcher(withoutLeadingComments);
        if (createMatcher.find()) {
            boolean hasBody = createMatcher.group(1) != null;
            if (hasBody == body) {
                return ddl;
            }
        }
        if (withoutLeadingComments.regionMatches(true, 0, "PACKAGE BODY ", 0, "PACKAGE BODY ".length())) {
            return "CREATE OR REPLACE " + ddl.stripLeading();
        }
        if (withoutLeadingComments.regionMatches(true, 0, "PACKAGE ", 0, "PACKAGE ".length())) {
            return "CREATE OR REPLACE " + ddl.stripLeading();
        }
        String header = "CREATE OR REPLACE PACKAGE "
                + (body ? "BODY " : "") + packageName + " AS\n";
        return header + ddl;
    }

    private static String inferPackageName(String spec, String body) {
        for (String source : new String[]{body, spec}) {
            if (source == null || source.isBlank()) {
                continue;
            }
            Matcher matcher = PACKAGE_END_NAME.matcher(source);
            String name = "";
            while (matcher.find()) {
                name = matcher.group(1);
            }
            if (!name.isBlank()) {
                return name;
            }
        }
        return "";
    }

    private static String normalizePackageName(String packageName) {
        if (packageName == null || packageName.isBlank()) {
            return "";
        }
        String name = packageName.trim();
        int dot = name.lastIndexOf('.');
        if (dot >= 0) {
            name = name.substring(dot + 1);
        }
        if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
            name = name.substring(1, name.length() - 1);
        }
        return name;
    }

    private static String normalizeIdentifierPart(String identifier) {
        if (identifier == null) {
            return "";
        }
        String value = identifier.trim();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1).replace("\"\"", "\"");
        }
        return value;
    }

    private String getMetadataDdl(Connection conn, String objectType,
                                  String objectName, String schema) {
        try {
            SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
            return runner.queryOne(
                    "SELECT DBMS_METADATA.GET_DDL(?, ?, ?)",
                    List.of(objectType, objectName, schema),
                    rs -> rs.getString(1));
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    private String[] getPackageSource(Connection conn, String schema, String name) {
        try {
            SqlRunner runner = new SqlRunner(conn, QUERY_TIMEOUT);
            String[] source = runner.queryOne("""
                    SELECT p.pkgspecsrc, p.pkgbodysrc
                    FROM sys_package p
                    JOIN sys_namespace n ON n.oid = p.pkgnamespace
                    WHERE n.nspname = ?
                      AND p.pkgname = ?
                    """, List.of(schema, name), rs ->
                    new String[]{rs.getString(1), rs.getString(2)});
            return source == null ? new String[]{null, null} : source;
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return new String[]{null, null};
        }
    }
}
