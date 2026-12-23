package com.dbboys.ui.controller;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * Compact cell-selection state backed by per-column BitSets instead of per-cell TablePosition objects.
 * O(cols) isSelected/contains and bit-fill selectAll; positions materialized lazily on demand.
 */
final class CellSelectionState {
    private final List<BitSet> columnBits = new ArrayList<>();
    private final BitSet rowMask = new BitSet();
    private long selectedCellCount;
    private int selectedRowCount;
    private long[] flatPositionsCache;

    int columnCount() {
        return columnBits.size();
    }

    void ensureColumns(int count) {
        while (columnBits.size() < count) {
            columnBits.add(null);
        }
    }

    void trimColumns(int count) {
        if (count >= columnBits.size()) {
            return;
        }
        for (int i = count; i < columnBits.size(); i++) {
            BitSet extra = columnBits.get(i);
            if (extra != null) {
                extra.clear();
                columnBits.set(i, null);
            }
        }
        recomputeMeta();
    }

    long size() {
        return selectedCellCount;
    }

    int selectedRowCount() {
        return selectedRowCount;
    }

    boolean isEmpty() {
        return selectedCellCount == 0;
    }

    boolean isSelected(int row, int col) {
        if (row < 0 || col < 0 || col >= columnBits.size()) {
            return false;
        }
        BitSet bits = columnBits.get(col);
        return bits != null && bits.get(row);
    }

    boolean isRowSelected(int row) {
        return row >= 0 && rowMask.get(row);
    }

    private BitSet ensureBitSet(int col) {
        BitSet existing = columnBits.get(col);
        if (existing == null) {
            BitSet created = new BitSet();
            columnBits.set(col, created);
            return created;
        }
        return existing;
    }

    boolean selectCell(int row, int col, boolean clearFirst) {
        if (row < 0 || col < 0) {
            return false;
        }
        ensureColumns(col + 1);
        if (clearFirst) {
            clearInternal();
        }
        ensureBitSet(col).set(row);
        recomputeMeta();
        return true;
    }

    boolean clearCell(int row, int col) {
        if (row < 0 || col < 0 || col >= columnBits.size()) {
            return false;
        }
        BitSet bits = columnBits.get(col);
        if (bits == null || !bits.get(row)) {
            return false;
        }
        bits.clear(row);
        recomputeMeta();
        return true;
    }

    boolean selectRow(int row, boolean clearFirst) {
        if (row < 0 || columnBits.isEmpty()) {
            return false;
        }
        if (clearFirst) {
            clearInternal();
        }
        for (int c = 0; c < columnBits.size(); c++) {
            ensureBitSet(c).set(row);
        }
        recomputeMeta();
        return true;
    }

    boolean clearRow(int row) {
        if (row < 0 || !rowMask.get(row)) {
            return false;
        }
        for (BitSet bits : columnBits) {
            if (bits != null) {
                bits.clear(row);
            }
        }
        recomputeMeta();
        return true;
    }

    void selectCellRange(int rowMin, int rowMax, int colMin, int colMax, boolean clearFirst) {
        if (rowMin < 0 || colMin < 0 || rowMax < rowMin || colMax < colMin) {
            return;
        }
        ensureColumns(colMax + 1);
        if (clearFirst) {
            clearInternal();
        }
        for (int c = colMin; c <= colMax; c++) {
            ensureBitSet(c).set(rowMin, rowMax + 1);
        }
        recomputeMeta();
    }

    void selectColumnRange(int col, int rowCount, boolean clearFirst) {
        if (col < 0 || rowCount <= 0) {
            return;
        }
        ensureColumns(col + 1);
        if (clearFirst) {
            clearInternal();
        }
        ensureBitSet(col).set(0, rowCount);
        recomputeMeta();
    }

    void selectAll(int rowCount) {
        if (rowCount <= 0 || columnBits.isEmpty()) {
            clearAll();
            return;
        }
        clearInternal();
        for (int c = 0; c < columnBits.size(); c++) {
            ensureBitSet(c).set(0, rowCount);
        }
        recomputeMeta();
    }

    void selectRowBitSet(BitSet rows, boolean clearFirst) {
        if (rows == null || rows.isEmpty() || columnBits.isEmpty()) {
            if (clearFirst) {
                clearAll();
            }
            return;
        }
        if (clearFirst) {
            clearInternal();
        }
        for (int c = 0; c < columnBits.size(); c++) {
            ensureBitSet(c).or(rows);
        }
        recomputeMeta();
    }

    void clearAll() {
        clearInternal();
        recomputeMeta();
    }

    private void clearInternal() {
        for (int i = 0; i < columnBits.size(); i++) {
            BitSet bits = columnBits.get(i);
            if (bits != null) {
                bits.clear();
                columnBits.set(i, null);
            }
        }
    }

    private void recomputeMeta() {
        rowMask.clear();
        long total = 0;
        for (BitSet bits : columnBits) {
            if (bits != null && !bits.isEmpty()) {
                rowMask.or(bits);
                total += bits.cardinality();
            }
        }
        selectedCellCount = total;
        selectedRowCount = rowMask.cardinality();
        flatPositionsCache = null;
    }

    /** 当前选中行掩码的快照（内部用，不修改）。 */
    BitSet rowMaskCopy() {
        return (BitSet) rowMask.clone();
    }

    Snapshot snapshot() {
        BitSet[] cols = new BitSet[columnBits.size()];
        for (int i = 0; i < cols.length; i++) {
            BitSet bs = columnBits.get(i);
            if (bs != null && !bs.isEmpty()) {
                cols[i] = (BitSet) bs.clone();
            }
        }
        return new Snapshot(cols, selectedCellCount, rowMaskCopy());
    }

    /** 惰性一次性按列顺序游标扫描构建扁平位置缓存（long: 高32位row 低32位col），后续 get(i) 为 O(1)。 */
    private void ensureFlatPositions() {
        if (flatPositionsCache != null) return;
        int total = selectedCellCount > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) selectedCellCount;
        long[] arr = new long[total];
        int p = 0;
        for (int c = 0; c < columnBits.size(); c++) {
            BitSet bs = columnBits.get(c);
            if (bs == null || bs.isEmpty()) continue;
            long colBits = c & 0xffffffffL;
            for (int r = bs.nextSetBit(0); r >= 0 && p < total; r = bs.nextSetBit(r + 1)) {
                arr[p++] = ((long) r << 32) | colBits;
            }
        }
        flatPositionsCache = arr;
    }

    /** 按列优先顺序取第 index 个选中格的位置（row, col），O(1) 读取。 */
    int[] positionAt(int index) {
        ensureFlatPositions();
        if (flatPositionsCache == null || index < 0 || index >= flatPositionsCache.length) {
            throw new IndexOutOfBoundsException("index=" + index + " size=" + selectedCellCount);
        }
        long packed = flatPositionsCache[index];
        return new int[]{(int) (packed >> 32), (int) packed};
    }

    List<Integer> selectedRowIndicesList() {
        List<Integer> result = new ArrayList<>(selectedRowCount);
        for (int r = rowMask.nextSetBit(0); r >= 0; r = rowMask.nextSetBit(r + 1)) {
            result.add(r);
        }
        return result;
    }

    static final class Snapshot {
        private final BitSet[] cols;
        private final long size;
        private final BitSet rowMask;
        private long[] offsets;

        Snapshot(BitSet[] cols, long size, BitSet rowMask) {
            this.cols = cols;
            this.size = size;
            this.rowMask = rowMask;
        }

        long size() {
            return size;
        }

        boolean sameRowsAs(CellSelectionState state) {
            return rowMask.equals(state.rowMask);
        }

        int[] positionAt(int index) {
            if (index < 0 || index >= size) {
                throw new IndexOutOfBoundsException();
            }
            if (offsets == null) {
                offsets = new long[cols.length + 1];
                long acc = 0;
                for (int c = 0; c < cols.length; c++) {
                    offsets[c] = acc;
                    if (cols[c] != null) {
                        acc += cols[c].cardinality();
                    }
                }
                offsets[cols.length] = acc;
            }
            int lo = 0, hi = cols.length - 1, foundCol = 0;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (offsets[mid] <= index) {
                    foundCol = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            long rank = index - offsets[foundCol];
            BitSet bs = cols[foundCol];
            int row = bs.nextSetBit(0);
            for (long n = 0; n < rank && row >= 0; n++) {
                row = bs.nextSetBit(row + 1);
            }
            return new int[]{row, foundCol};
        }
    }

}
