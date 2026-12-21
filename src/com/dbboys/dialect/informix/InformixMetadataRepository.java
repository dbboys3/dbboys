package com.dbboys.dialect.informix;

import com.dbboys.core.MetadataRepository;
import com.dbboys.dialect.common.InformixFamilyMetadataRepository;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Table;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Informix metadata repository. All shared logic lives in {@link InformixFamilyMetadataRepository};
 * only Informix-specific SQL text remains here.
 */
public class InformixMetadataRepository extends InformixFamilyMetadataRepository {

    @Override
    protected String systemOwnerName() {
        return "informix";
    }

    @Override
    protected String idxFirstChar(String column) {
        return column + "[1,1]";
    }

    @Override
    protected String sqlTableComment() {
        return "";
    }

    @Override
    public ArrayList<ColumnsInfo> getColumns(Connection conn, String tableName) throws SQLException {
        ArrayList<ColumnsInfo> columns = InformixDdlRepository.getColInfo(conn, tableName);
        applyPrimaryKeyFlags(conn, tableName, columns);
        return columns;
    }

    @Override
    public Map<String, List<ColumnsInfo>> getColumnsForLobCheck(
            Connection conn, String databaseName, List<String> tableNames) throws SQLException {
        Map<String, List<ColumnsInfo>> columnsByBareLower = new HashMap<>();
        List<String> bareNames = new ArrayList<>();
        Set<String> seenBares = new HashSet<>();
        for (String tableName : tableNames == null ? List.<String>of() : tableNames) {
            String bare = MetadataRepository.unqualifiedTableName(tableName);
            String lower = bare.toLowerCase(Locale.ROOT);
            columnsByBareLower.computeIfAbsent(lower, k -> new ArrayList<>());
            if (!bare.isEmpty() && seenBares.add(lower)) {
                bareNames.add(bare);
            }
        }
        int dbVersion = InformixDdlRepository.getDataBaseProductVersionNumber(conn);
        Map<Integer, String> sqlModeByFlags = new HashMap<>();
        final int chunkSize = 200;
        for (int start = 0; start < bareNames.size(); start += chunkSize) {
            List<String> chunk = bareNames.subList(start, Math.min(start + chunkSize, bareNames.size()));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            String sql = "SELECT t.tabname AS tabname, t.flags AS flags, sc.colno AS colno, sc.colname AS colname, "
                    + "sc.coltype AS coltype, sc.collength AS collength, sx.name AS sxname "
                    + "FROM systables t "
                    + "JOIN syscolumns sc ON t.tabid = sc.tabid AND bitand(sc.colattr, 1) = 0 "
                    + "LEFT JOIN sysxtdtypes sx ON (sx.type = sc.coltype OR sx.type = mod(sc.coltype, 256)) "
                    + "AND sx.extended_id = sc.extended_id "
                    + "WHERE t.tabname IN (" + placeholders + ") ORDER BY t.tabname, sc.colno";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 0; i < chunk.size(); i++) {
                    ps.setString(i + 1, chunk.get(i));
                }
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        List<ColumnsInfo> list = columnsByBareLower.get(
                                rs.getString("tabname").trim().toLowerCase(Locale.ROOT));
                        if (list == null) {
                            continue;
                        }
                        int flags = rs.getInt("flags");
                        String sqlMode = sqlModeByFlags.computeIfAbsent(flags, f -> {
                            Table t = new Table();
                            t.setTableSqlMode(f);
                            return t.getTableSqlMode();
                        });
                        int collength = rs.getInt("collength");
                        String typeName = InformixDdlRepository.getColTypeName(
                                rs.getInt("coltype"), collength, 0, 0, rs.getString("sxname"), sqlMode);
                        ColumnsInfo ci = new ColumnsInfo();
                        ci.setColNo(rs.getInt("colno"));
                        ci.setColName(rs.getString("colname"));
                        ci.setColType(typeName);
                        ci.setColLength(collength);
                        ci.setColTypePS(collength, typeName, dbVersion);
                        list.add(ci);
                    }
                }
            }
        }
        Map<String, List<ColumnsInfo>> result = new LinkedHashMap<>();
        for (String tableName : tableNames == null ? List.<String>of() : tableNames) {
            String key = MetadataRepository.unqualifiedTableName(tableName).toLowerCase(Locale.ROOT);
            result.put(tableName, columnsByBareLower.getOrDefault(key, List.of()));
        }
        return result;
    }
}
