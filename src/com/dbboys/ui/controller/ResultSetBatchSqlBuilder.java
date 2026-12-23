package com.dbboys.ui.controller;

import com.dbboys.infra.i18n.I18n;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Builds batched DML plans for result-set editing: DELETE rows are merged into OR-chained
 * statements, UPDATE / INSERT rows are grouped by identical SQL template for addBatch.
 */
final class ResultSetBatchSqlBuilder {
    static final int MAX_DELETE_PARAMS = 1000;
    static final int MAX_DELETE_ROWS_PER_STMT = 200;

    private ResultSetBatchSqlBuilder() {
    }

    static final class RowData {
        final List<String> row;
        final List<String> snapshot;
        final Map<Integer, byte[]> binaryEdits;

        RowData(List<String> row, List<String> snapshot, Map<Integer, byte[]> binaryEdits) {
            this.row = row == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(row));
            this.snapshot = snapshot == null ? null : Collections.unmodifiableList(new ArrayList<>(snapshot));
            this.binaryEdits = binaryEdits == null
                    ? Map.of() : Collections.unmodifiableMap(new HashMap<>(binaryEdits));
        }
    }

    static final class Param {
        final Object value;
        final byte[] binary;

        private Param(Object value, byte[] binary) {
            this.value = value;
            this.binary = binary;
        }

        static Param of(Object value) {
            return new Param(value, null);
        }

        static Param ofBytes(byte[] binary) {
            return new Param(null, binary);
        }
    }

    static final class StatementPlan {
        final String kind;
        final String sql;
        final List<List<Param>> batches;
        final boolean batch;
        final int sourceRowCount;

        StatementPlan(String kind, String sql, List<List<Param>> batches, boolean batch, int sourceRowCount) {
            this.kind = kind;
            this.sql = sql;
            this.batches = batches;
            this.batch = batch;
            this.sourceRowCount = sourceRowCount;
        }
    }

    static List<StatementPlan> buildPlans(
            String table,
            List<String> tableCols,
            List<Integer> pkIndices,
            List<RowData> deletes,
            List<RowData> updates,
            List<RowData> inserts,
            Function<String, String> colNormalizer) throws SQLException {
        if (table == null || table.isBlank()) {
            throw new SQLException(I18n.t("resultset.edit.no_table", "无法解析目标表，不能删除。"));
        }
        if (tableCols == null || tableCols.isEmpty()) {
            throw new SQLException(I18n.t("resultset.edit.no_columns", "无法解析列，不能插入。"));
        }
        Function<String, String> normalizer = colNormalizer != null ? colNormalizer : c -> c;
        List<StatementPlan> plans = new ArrayList<>();
        boolean needsPk = (deletes != null && !deletes.isEmpty()) || (updates != null && !updates.isEmpty());
        if (needsPk && (pkIndices == null || pkIndices.isEmpty())) {
            throw new SQLException(I18n.t("resultset.edit.delete_no_pk", "无主键或 ROWID，不能删除。"));
        }

        if (deletes != null && !deletes.isEmpty()) {
            int pkCount = pkIndices.size();
            int maxRowsByParams = Math.max(1, MAX_DELETE_PARAMS / pkCount);
            int chunkSize = Math.min(MAX_DELETE_ROWS_PER_STMT, maxRowsByParams);
            if (pkCount == 1) {
                String pkCol = columnName(tableCols, pkIndices.get(0), normalizer);
                for (int from = 0; from < deletes.size(); from += chunkSize) {
                    int to = Math.min(deletes.size(), from + chunkSize);
                    StringBuilder sql = new StringBuilder("delete from ").append(table)
                            .append(" where ").append(pkCol).append(" in (");
                    List<Param> params = new ArrayList<>();
                    for (int i = from; i < to; i++) {
                        if (i > from) {
                            sql.append(", ");
                        }
                        sql.append('?');
                        params.addAll(pkParams(deletes.get(i).row, pkIndices));
                    }
                    sql.append(')');
                    plans.add(new StatementPlan("DELETE", sql.toString(), List.of(params), false, to - from));
                }
            } else {
                String pkCond = pkCondition(tableCols, pkIndices, normalizer);
                for (int from = 0; from < deletes.size(); from += chunkSize) {
                    int to = Math.min(deletes.size(), from + chunkSize);
                    StringBuilder sql = new StringBuilder("delete from ").append(table).append(" where ");
                    List<Param> params = new ArrayList<>();
                    for (int i = from; i < to; i++) {
                        if (i > from) {
                            sql.append(" or ");
                        }
                        sql.append('(').append(pkCond).append(')');
                        params.addAll(pkParams(deletes.get(i).row, pkIndices));
                    }
                    plans.add(new StatementPlan("DELETE", sql.toString(), List.of(params), false, to - from));
                }
            }
        }

        if (updates != null && !updates.isEmpty()) {
            String pkCond = pkCondition(tableCols, pkIndices, normalizer);
            Map<String, List<List<Param>>> groups = new LinkedHashMap<>();
            for (RowData u : updates) {
                if (u == null || u.snapshot == null || u.row.size() != u.snapshot.size()) {
                    continue;
                }
                List<Integer> changedCols = new ArrayList<>();
                for (int col = 1; col < u.row.size(); col++) {
                    if (col - 1 >= tableCols.size()) {
                        throw new SQLException(I18n.t("resultset.edit.no_columns", "无法解析列，不能插入。"));
                    }
                    if (!Objects.equals(u.row.get(col), u.snapshot.get(col))) {
                        changedCols.add(col);
                    }
                }
                if (changedCols.isEmpty()) {
                    continue;
                }
                StringBuilder sql = new StringBuilder("update ").append(table).append(" set ");
                for (int i = 0; i < changedCols.size(); i++) {
                    if (i > 0) {
                        sql.append(", ");
                    }
                    sql.append(columnName(tableCols, changedCols.get(i) - 1, normalizer)).append("=?");
                }
                sql.append(" where ").append(pkCond);
                List<Param> params = new ArrayList<>();
                for (Integer col : changedCols) {
                    byte[] binary = u.binaryEdits.get(col);
                    if (binary != null) {
                        params.add(Param.ofBytes(binary));
                    } else {
                        params.add(Param.of(sqlValue(u.row.get(col))));
                    }
                }
                params.addAll(pkParams(u.snapshot, pkIndices));
                groups.computeIfAbsent(sql.toString(), k -> new ArrayList<>()).add(params);
            }
            for (Map.Entry<String, List<List<Param>>> e : groups.entrySet()) {
                List<List<Param>> batches = new ArrayList<>(e.getValue());
                plans.add(new StatementPlan("UPDATE", e.getKey(), batches, true, batches.size()));
            }
        }

        if (inserts != null && !inserts.isEmpty()) {
            List<Integer> dataColIndices = new ArrayList<>();
            List<String> insertCols = new ArrayList<>();
            for (int i = 0; i < tableCols.size(); i++) {
                String col = columnName(tableCols, i, normalizer);
                String trimmed = col.trim();
                if ("ROWID".equalsIgnoreCase(trimmed) || "IFX_ROW_ID".equalsIgnoreCase(trimmed)) {
                    continue;
                }
                dataColIndices.add(i);
                insertCols.add(col);
            }
            if (!dataColIndices.isEmpty()) {
                StringBuilder sql = new StringBuilder("insert into ").append(table).append(" (");
                StringBuilder placeholders = new StringBuilder();
                for (int i = 0; i < insertCols.size(); i++) {
                    if (i > 0) {
                        sql.append(", ");
                        placeholders.append(", ");
                    }
                    sql.append(insertCols.get(i));
                    placeholders.append('?');
                }
                sql.append(") values (").append(placeholders).append(')');
                Map<String, List<List<Param>>> groups = new LinkedHashMap<>();
                for (RowData ins : inserts) {
                    if (ins == null) {
                        continue;
                    }
                    List<Param> params = new ArrayList<>();
                    for (Integer colIdx : dataColIndices) {
                        int cellIndex = colIdx + 1;
                        byte[] binary = ins.binaryEdits.get(cellIndex);
                        if (binary != null) {
                            params.add(Param.ofBytes(binary));
                            continue;
                        }
                        String cell = cellIndex < ins.row.size() ? ins.row.get(cellIndex) : null;
                        boolean isNull = cell == null || cell.isBlank() || "[NULL]".equals(cell);
                        params.add(Param.of(isNull ? null : cell));
                    }
                    groups.computeIfAbsent(sql.toString(), k -> new ArrayList<>()).add(params);
                }
                for (Map.Entry<String, List<List<Param>>> e : groups.entrySet()) {
                    List<List<Param>> batches = new ArrayList<>(e.getValue());
                    plans.add(new StatementPlan("INSERT", e.getKey(), batches, true, batches.size()));
                }
            }
        }
        return plans;
    }

    static int sumBatchCounts(int[] counts) throws SQLException {
        int total = 0;
        if (counts == null) {
            return 0;
        }
        for (int c : counts) {
            if (c == Statement.EXECUTE_FAILED) {
                throw new SQLException("Batch statement execution failed");
            }
            if (c >= 0) {
                total += c;
            } else if (c == Statement.SUCCESS_NO_INFO) {
                total += 1;
            }
        }
        return total;
    }

    private static String pkCondition(List<String> tableCols, List<Integer> pkIndices,
                                      Function<String, String> normalizer) throws SQLException {
        StringBuilder cond = new StringBuilder();
        for (int i = 0; i < pkIndices.size(); i++) {
            if (i > 0) {
                cond.append(" and ");
            }
            cond.append(columnName(tableCols, pkIndices.get(i), normalizer)).append("=?");
        }
        return cond.toString();
    }

    private static List<Param> pkParams(List<String> row, List<Integer> pkIndices) {
        List<Param> params = new ArrayList<>();
        for (Integer pkIdx : pkIndices) {
            int idx = pkIdx + 1;
            Object v = row != null && idx < row.size() ? row.get(idx) : null;
            params.add(Param.of(sqlValue(v)));
        }
        return params;
    }

    private static String columnName(List<String> tableCols, int index,
                                     Function<String, String> normalizer) throws SQLException {
        if (index < 0 || index >= tableCols.size()) {
            throw new SQLException(I18n.t("resultset.edit.no_columns", "无法解析列，不能插入。"));
        }
        String col = normalizer.apply(tableCols.get(index));
        if ("*".equals(col)) {
            throw new SQLException(
                    "结果集列名无法解析为物理列（例如 SELECT 中的 t.* 未展开）；请改用显式列名或重新执行查询。");
        }
        return col;
    }

    private static Object sqlValue(Object value) {
        return value == null || "[NULL]".equals(value) ? null : value;
    }
}
