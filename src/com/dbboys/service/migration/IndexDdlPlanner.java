package com.dbboys.service.migration;

import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Index;
import com.dbboys.model.TableConstraint;
import com.dbboys.service.migration.type.TypeMapper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 索引 DDL 统一规划：迁移与粘贴共用同一套主键/唯一约束重叠跳过、列集合去重、
 * LOB 索引跳过及 MySQL 文本索引前缀规则。列/主键/约束元数据由调用方一次性提供，
 * 方法内部不查库、纯计算生成目标索引 DDL。
 */
public final class IndexDdlPlanner {
    private static final Logger log = LogManager.getLogger(IndexDdlPlanner.class);

    /** 一张表的索引相关元数据快照，供该表全部索引复用。 */
    public record TableIndexMeta(List<ColumnsInfo> columns,
                                 List<String> primaryKeyColumns,
                                 List<TableConstraint> constraints) {
        public static TableIndexMeta empty() {
            return new TableIndexMeta(List.of(), List.of(), List.of());
        }
    }

    private IndexDdlPlanner() {
    }

    /**
     * 生成单条索引的目标 CREATE INDEX 语句；按规则无需单独创建的索引返回空字符串。
     * 列集合去重通过 {@code columnSetTracker} 在调用方表级范围内跟踪（传 null 则不做跨索引去重）。
     */
    public static String buildIndexStatement(Index index, String indexName,
                                             String sourceTableName, String targetTableName,
                                             String columns, String targetType,
                                             boolean oracleQuoteIdentifiers,
                                             String sourceMappingType,
                                             String sourceProductDbType, String targetProductDbType,
                                             TableIndexMeta meta, Set<String> columnSetTracker) throws SQLException {
        if (index == null || indexName == null || indexName.isBlank()) return "";
        if (IndexDdlConverter.isPrimary(index)) return "";
        String srcCols = columns != null && !columns.isBlank()
                ? columns : (index.getIndexCols() == null ? "" : index.getIndexCols());
        if ((targetTableName == null || targetTableName.isBlank()) && sourceTableName == null) {
            throw new SQLException("index " + indexName + " has no table or columns");
        }
        String outColumns = srcCols;
        if (outColumns == null || outColumns.isBlank()) {
            throw new SQLException("index " + indexName + " has no table or columns");
        }
        if (columnSetTracker != null) {
            String dedupKey = columnSetDedupKey(targetTableName, outColumns);
            if (dedupKey != null && !columnSetTracker.add(dedupKey)) return "";
        }
        List<ColumnsInfo> metaCols = meta != null && meta.columns() != null ? meta.columns() : List.of();
        if (isColumnsAlreadyUniquelyConstrained(
                meta != null ? meta.primaryKeyColumns() : null,
                meta != null ? meta.constraints() : null, outColumns)) {
            return "";
        }
        if (isUnindexableLobIndexTarget(metaCols, sourceMappingType, sourceProductDbType,
                targetType, targetProductDbType, outColumns)) {
            return "";
        }
        if ("MYSQL".equalsIgnoreCase(targetType)) {
            outColumns = mysqlTextIndexPrefixes(metaCols, sourceMappingType, outColumns);
        }
        String effectiveIndexName = indexNameForTarget(indexName, targetType);
        return IndexDdlConverter.convert(
                index, effectiveIndexName, targetTableName, outColumns, targetType, oracleQuoteIdentifiers);
    }

    /** 已生成或即将生成的索引目标表列集合去重 key。 */
    public static String columnSetDedupKey(String targetTableName, String columns) {
        Set<String> colSetKey = normalizeColumnSet(columns);
        return colSetKey.isEmpty() ? null : targetTableName.toLowerCase(Locale.ROOT) + "|" + colSetKey;
    }

    static boolean isUnindexableLobIndexTarget(List<ColumnsInfo> cols, String srcType, String srcProd,
                                               String targetType, String tgtProd, String columns) {
        if (targetType == null || targetType.equalsIgnoreCase("MYSQL")
                || targetType.equalsIgnoreCase("SQLITE") || targetType.equalsIgnoreCase("POSTGRESQL")
                || targetType.equalsIgnoreCase("KINGBASE") || targetType.equalsIgnoreCase("OPENGAUSS")
                || targetType.equalsIgnoreCase("GBASE 8C")) {
            return false;
        }
        if (cols == null || cols.isEmpty()) return false;
        try {
            Map<String, ColumnsInfo> byName = new HashMap<>();
            for (ColumnsInfo c : cols) {
                if (c != null && c.getColName() != null) byName.put(c.getColName().toLowerCase(Locale.ROOT), c);
            }
            for (String part : columns.split(",")) {
                String clean = part.replace("`", "").replace("\"", "").trim();
                clean = clean.replaceFirst("(?i)\\s+(ASC|DESC)$", "").trim();
                ColumnsInfo c = byName.get(clean.toLowerCase(Locale.ROOT));
                if (c == null) continue;
                String mapped = TypeMapper.mapDefaultType(srcType, targetType,
                        srcProd, tgtProd, c, new ArrayList<>());
                String mt = mapped == null ? "" : mapped.toUpperCase(Locale.ROOT);
                if (mt.startsWith("CLOB") || mt.startsWith("BLOB") || mt.startsWith("BYTE")
                        || mt.startsWith("TEXT")) return true;
            }
        } catch (Exception e) {
            log.debug("LOB index target check skipped: {}", e.getMessage());
        }
        return false;
    }

    static String mysqlTextIndexPrefixes(List<ColumnsInfo> cols, String srcType, String columns) {
        if (cols == null || cols.isEmpty()) return columns;
        try {
            Set<String> textCols = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (ColumnsInfo c : cols) {
                if (c == null || c.getColName() == null) continue;
                TypeMapper.GenericType gt = TypeMapper.normalize(srcType, c);
                if (gt == TypeMapper.GenericType.TEXT || gt == TypeMapper.GenericType.CLOB
                        || gt == TypeMapper.GenericType.BLOB) textCols.add(c.getColName().trim());
            }
            if (textCols.isEmpty()) return columns;
            String[] parts = columns.split(",");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                String p = parts[i].trim();
                String clean = p.replace("`", "").replace("\"", "").trim();
                if (!p.contains("(") && textCols.contains(clean)) p = clean + "(191)";
                if (i > 0) sb.append(", ");
                sb.append(p);
            }
            return sb.toString();
        } catch (Exception e) {
            return columns;
        }
    }

    static boolean isColumnsAlreadyUniquelyConstrained(List<String> pkCols,
                                                       List<TableConstraint> constraints,
                                                       String columns) {
        try {
            Set<String> colSet = normalizeColumnSet(columns);
            if (colSet.isEmpty()) return false;
            if (pkCols != null && !pkCols.isEmpty()) {
                Set<String> pkSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                for (String c : pkCols) pkSet.add(unquotedIdentifierPart(c));
                if (pkSet.equals(colSet)) return true;
            }
            if (constraints != null) {
                for (TableConstraint tc : constraints) {
                    if (tc == null || tc.definition() == null) continue;
                    String def = tc.definition().trim();
                    if (!def.toUpperCase(Locale.ROOT).startsWith("UNIQUE")) continue;
                    String inner = "";
                    int open = def.indexOf('('), close = def.lastIndexOf(')');
                    if (open >= 0 && close > open) inner = def.substring(open + 1, close);
                    Set<String> uqSet = normalizeColumnSet(inner);
                    if (!uqSet.isEmpty() && uqSet.equals(colSet)) return true;
                }
            }
        } catch (Exception e) {
            log.debug("unique index overlap check skipped", e);
        }
        return false;
    }

    static Set<String> normalizeColumnSet(String csv) {
        Set<String> set = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (csv == null) return set;
        for (String part : csv.split(",")) {
            String id = unquotedIdentifierPart(part);
            if (!id.isEmpty()) set.add(id);
        }
        return set;
    }

    static String unquotedIdentifierPart(String s) {
        if (s == null) return "";
        String t = s.trim().replaceFirst("(?i)\\s+(ASC|DESC)$", "").trim();
        int paren = t.lastIndexOf('(');
        if (paren > 0 && t.endsWith(")")) t = t.substring(0, paren).trim();
        if (t.startsWith("\"") && t.endsWith("\"") && t.length() >= 2) t = t.substring(1, t.length() - 1);
        else if (t.startsWith("`") && t.endsWith("`") && t.length() >= 2) t = t.substring(1, t.length() - 1);
        else if (t.startsWith("[") && t.endsWith("]") && t.length() >= 2) t = t.substring(1, t.length() - 1);
        return t.trim();
    }

    static String indexNameForTarget(String indexName, String targetType) {
        if ("MYSQL".equalsIgnoreCase(targetType) && indexName != null) {
            int separator = indexName.lastIndexOf("$$");
            if (separator >= 0 && separator + 2 < indexName.length()) {
                return indexName.substring(separator + 2);
            }
        }
        return indexName;
    }
}
