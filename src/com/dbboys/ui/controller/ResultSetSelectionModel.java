package com.dbboys.ui.controller;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.ObservableListBase;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableColumnBase;
import javafx.scene.control.TablePosition;
import javafx.scene.control.TableView;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/**
 * 结果集表格专用轻量选择模型：按列 BitSet 存选中格，避免 JavaFX 默认模型在 cellSelectionEnabled=true
 * 全选时为每个单元格创建带 3 个 WeakReference 的 TablePosition（10w 行 × 12 列可达数百万对象）。
 */
public class ResultSetSelectionModel<S> extends TableView.TableViewSelectionModel<S> {
    private final TableView<S> table;
    private final CellSelectionState state = new CellSelectionState();
    private final ObservableList<Integer> selectedIndicesList = FXCollections.observableArrayList();
    private final ObservableList<S> selectedItemsList = FXCollections.observableArrayList();
    private final SelectedCellsView selectedCellsView = new SelectedCellsView();

    public ResultSetSelectionModel(TableView<S> tableView) {
        super(tableView);
        this.table = tableView;
    }

    private void ensureColumnsSynced() {
        int visibleCols = table.getVisibleLeafColumns().size();
        state.trimColumns(visibleCols);
        state.ensureColumns(visibleCols);
    }

    @SuppressWarnings("unchecked")
    private int visibleColIndex(TableColumnBase<?, ?> column) {
        if (column == null) {
            return -1;
        }
        int idx = table.getVisibleLeafIndex((TableColumn) column);
        if (idx < 0) {
            idx = table.getColumns().indexOf(column);
        }
        return idx;
    }

    @SuppressWarnings("unchecked")
    private TableColumn<S, ?> visibleColumnAt(int visibleIndex) {
        if (visibleIndex < 0 || visibleIndex >= table.getVisibleLeafColumns().size()) {
            return null;
        }
        return table.getVisibleLeafColumns().get(visibleIndex);
    }

    private int itemCount() {
        return table.getItems() == null ? 0 : table.getItems().size();
    }

    private boolean isSingleMode() {
        return getSelectionMode() == SelectionMode.SINGLE;
    }

    @Override
    public ObservableList<TablePosition> getSelectedCells() {
        return selectedCellsView;
    }

    @Override
    public ObservableList<Integer> getSelectedIndices() {
        return selectedIndicesList;
    }

    @Override
    public ObservableList<S> getSelectedItems() {
        return selectedItemsList;
    }

    @Override
    public boolean isSelected(int row, TableColumn<S, ?> column) {
        return state.isSelected(row, visibleColIndex(column));
    }

    @Override
    public boolean isSelected(int index) {
        return state.isRowSelected(index);
    }

    @Override
    public boolean isEmpty() {
        return state.isEmpty();
    }

    private boolean changeCell(int row, TableColumn<S, ?> col, boolean clearFirst) {
        ensureColumnsSynced();
        int c = visibleColIndex(col);
        if (row < 0 || row >= itemCount() || c < 0) {
            return false;
        }
        boolean single = isSingleMode() || clearFirst;
        return state.selectCell(row, c, single);
    }

    private boolean changeRow(int row, boolean clearFirst) {
        ensureColumnsSynced();
        if (row < 0 || row >= itemCount()) {
            return false;
        }
        return state.selectRow(row, isSingleMode() || clearFirst);
    }

    @Override
    public void select(int index, TableColumn<S, ?> column) {
        CellSelectionState.Snapshot old = state.snapshot();
        if (column == null) {
            changeRow(index, false);
        } else {
            changeCell(index, column, false);
        }
        afterChange(old, index);
    }

    @Override
    public void select(int index) {
        CellSelectionState.Snapshot old = state.snapshot();
        if (index == -1) {
            state.clearAll();
        } else {
            changeRow(index, false);
        }
        afterChange(old, index);
    }

    @Override
    public void select(S item) {
        if (item == null || table.getItems() == null) {
            return;
        }
        int idx = table.getItems().indexOf(item);
        if (idx >= 0) {
            clearAndSelect(idx);
        }
    }

    @Override
    public void clearAndSelect(int index, TableColumn<S, ?> column) {
        CellSelectionState.Snapshot old = state.snapshot();
        changeCell(index, column, true);
        afterChange(old, index);
        focusPosition(index, column);
    }

    @Override
    public void clearAndSelect(int index) {
        CellSelectionState.Snapshot old = state.snapshot();
        if (isSingleMode()) {
            changeRow(index, true);
        } else {
            changeRow(index, true);
        }
        afterChange(old, index);
        focusPosition(index, null);
    }

    @Override
    public void clearSelection(int index, TableColumn<S, ?> column) {
        CellSelectionState.Snapshot old = state.snapshot();
        if (column == null) {
            state.clearRow(index);
        } else {
            state.clearCell(index, visibleColIndex(column));
        }
        afterChange(old, getSelectedIndex());
    }

    @Override
    public void clearSelection(int index) {
        CellSelectionState.Snapshot old = state.snapshot();
        state.clearRow(index);
        afterChange(old, getSelectedIndex());
    }

    @Override
    public void clearSelection() {
        CellSelectionState.Snapshot old = state.snapshot();
        state.clearAll();
        afterChange(old, -1);
    }

    @Override
    public void selectAll() {
        CellSelectionState.Snapshot old = state.snapshot();
        ensureColumnsSynced();
        int count = itemCount();
        if (isSingleMode()) {
            int one = Math.min(count - 1, Math.max(0, getFocusedIndexSafe()));
            state.selectRow(one, true);
            afterChange(old, one);
        } else {
            state.selectAll(count);
            afterChange(old, count - 1);
        }
    }

    @Override
    public void selectIndices(int leadSelectionIndex, int... indices) {
        BitSet rows = new BitSet();
        if (indices != null) {
            for (int r : indices) {
                if (r >= 0 && r < itemCount()) rows.set(r);
            }
        }
        CellSelectionState.Snapshot old = state.snapshot();
        ensureColumnsSynced();
        state.selectRowBitSet(rows, true);
        afterChange(old, leadSelectionIndex >= 0 ? leadSelectionIndex : -1);
        if (leadSelectionIndex >= 0) {
            focusPosition(leadSelectionIndex, null);
        }
    }

    @Override
    public void selectRange(int min, int max) {
        if (itemCount() == 0) {
            return;
        }
        int lo = Math.max(0, Math.min(min, max));
        int hi = Math.min(itemCount() - 1, Math.max(min, max));
        if (hi < lo) return;
        CellSelectionState.Snapshot old = state.snapshot();
        ensureColumnsSynced();
        state.selectCellRange(lo, hi, 0, state.columnCount() - 1, true);
        afterChange(old, isSingleMode() ? lo : max);
        focusPosition(isSingleMode() ? lo : max, null);
    }

    @Override
    public void selectRange(int min, TableColumnBase<S, ?> minColumn,
                            int max, TableColumnBase<S, ?> maxColumn) {
        if (itemCount() == 0) return;
        int r1 = Math.max(0, Math.min(min, max));
        int r2 = Math.min(itemCount() - 1, Math.max(min, max));
        int c1 = minColumn == null ? 0 : visibleColIndex(minColumn);
        int c2 = maxColumn == null ? c1 : visibleColIndex(maxColumn);
        if (c1 < 0 || c2 < 0 || r1 > r2) {
            return;
        }
        ensureColumnsSynced();
        int colMin = Math.min(c1, c2);
        int colMax = Math.min(state.columnCount() - 1, Math.max(c1, c2));
        CellSelectionState.Snapshot old = state.snapshot();
        if (isSingleMode()) {
            state.selectCell(r1, colMin, true);
        } else {
            state.selectCellRange(r1, r2, colMin, colMax, true);
        }
        afterChange(old, max);
    }

    private void selectRelative(int rowDelta, int colDelta) {
        TablePosition focusedCell = table.getFocusModel() != null ? table.getFocusModel().getFocusedCell() : null;
        int baseRow = focusedCell != null ? focusedCell.getRow() : getSelectedIndex();
        if (baseRow < 0) baseRow = 0;
        int baseCol = focusedCell != null ? visibleColIndex(focusedCell.getTableColumn()) : 0;
        if (baseCol < 0) baseCol = 0;
        ensureColumnsSynced();
        int targetRow = Math.max(0, Math.min(itemCount() - 1, baseRow + rowDelta));
        int targetCol = Math.max(0, Math.min(state.columnCount() - 1, baseCol + colDelta));
        if (itemCount() == 0 || state.columnCount() == 0) return;
        TableColumn<S, ?> colObj = visibleColumnAt(targetCol);
        clearAndSelect(targetRow, colObj);
    }

    @Override
    public void selectAboveCell() {
        selectRelative(-1, 0);
    }

    @Override
    public void selectBelowCell() {
        selectRelative(1, 0);
    }

    @Override
    public void selectLeftCell() {
        selectRelative(0, -1);
    }

    @Override
    public void selectRightCell() {
        selectRelative(0, 1);
    }

    @Override
    public void selectFirst() {
        clearAndSelect(0);
    }

    @Override
    public void selectLast() {
        clearAndSelect(itemCount() - 1);
    }

    @Override
    public void selectNext() {
        int next = Math.min(itemCount() - 1, Math.max(0, getSelectedIndex()) + 1);
        if (itemCount() > 0) clearAndSelect(next);
    }

    @Override
    public void selectPrevious() {
        int prev = Math.max(0, getSelectedIndex() - 1);
        if (itemCount() > 0) clearAndSelect(prev);
    }

    private int getFocusedIndexSafe() {
        return table.getFocusModel() != null ? table.getFocusModel().getFocusedIndex() : -1;
    }

    private void focusPosition(int row, TableColumn<S, ?> col) {
        if (table.getFocusModel() == null || row < 0 || row >= itemCount()) return;
        if (col != null) table.getFocusModel().focus(row, col);
        else table.getFocusModel().focus(row);
    }

    private S itemAt(int index) {
        return index >= 0 && index < itemCount() ? table.getItems().get(index) : null;
    }

    private void afterChange(CellSelectionState.Snapshot oldSnapshot, int preferredRow) {
        boolean rowsChanged = !oldSnapshot.sameRowsAs(state);
        if (rowsChanged) {
            List<Integer> rows = state.selectedRowIndicesList();
            selectedIndicesList.setAll(rows);
            List<S> items = new ArrayList<>(rows.size());
            for (Integer r : rows) {
                if (r != null && r >= 0 && r < itemCount()) {
                    items.add(table.getItems().get(r));
                }
            }
            selectedItemsList.setAll(items);
        }

        int newSelectedIndex = -1;
        if (!state.isEmpty() && !selectedIndicesList.isEmpty()) {
            int current = getSelectedIndex();
            if (current >= 0 && state.isRowSelected(current)) {
                newSelectedIndex = current;
            } else if (preferredRow >= 0 && state.isRowSelected(preferredRow)) {
                newSelectedIndex = preferredRow;
            } else {
                newSelectedIndex = selectedIndicesList.get(selectedIndicesList.size() - 1);
            }
        }
        setSelectedIndex(newSelectedIndex);
        setSelectedItem(newSelectedIndex >= 0 ? itemAt(newSelectedIndex) : null);

        selectedCellsView.fireSelectionChange(oldSnapshot);
    }

    private final class SelectedCellsView extends ObservableListBase<TablePosition> {
        @Override
        public TablePosition get(int index) {
            int[] pos = state.positionAt(index);
            return new TablePosition<>(table, pos[0], visibleColumnAt(pos[1]));
        }

        @Override
        public int size() {
            long n = state.size();
            return n > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) n;
        }

        @Override
        public boolean isEmpty() {
            return state.isEmpty();
        }

        @Override
        public boolean contains(Object o) {
            if (!(o instanceof TablePosition p)) {
                return false;
            }
            TableColumnBase<?, ?> colObj = p.getTableColumn();
            if (colObj == null) {
                return state.isRowSelected(p.getRow());
            }
            return state.isSelected(p.getRow(), visibleColIndex(colObj));
        }

        @Override
        public int indexOf(Object o) {
            int n = size();
            if (!contains(o)) return -1;
            for (int i = 0; i < n; i++) {
                if (get(i).equals(o)) {
                    return i;
                }
            }
            return -1;
        }

        void fireSelectionChange(CellSelectionState.Snapshot removedSnapshot) {
            fireChange(SelectionRefreshChange.create(this));
        }
    }

    /**
     * 选区状态刷新事件：报告为移除型变更（wasAdded=false, from==to=0, 空 addedSubList）。
     * 原因：JavaFX TableViewBehaviorBase 的 selectedCellsListener 只要 wasAdded=true 就会遍历整个
     * getAddedSubList()（120万格时必卡死），而 TableCell/TableRow 监听器只判断 wasAdded||wasRemoved
     * 后调 updateSelection() 走 isSelected 逐格刷新，用本事件形态两边都高效且高亮正常。
     */
    static final class SelectionRefreshChange extends javafx.collections.ListChangeListener.Change<TablePosition> {
        private final List<TablePosition> removedMarker = java.util.Collections.singletonList(null);
        private boolean called;

        static SelectionRefreshChange create(ObservableList<TablePosition> sourceList) {
            return new SelectionRefreshChange(sourceList);
        }

        private SelectionRefreshChange(ObservableList<TablePosition> sourceList) {
            super(sourceList);
        }

        @Override
        public boolean next() {
            if (called) return false;
            called = true;
            return true;
        }

        @Override
        public void reset() {
            called = false;
        }

        @Override
        public int getFrom() {
            return 0;
        }

        @Override
        public int getTo() {
            return 0;
        }

        @Override
        public List<TablePosition> getRemoved() {
            return removedMarker;
        }

        @Override
        public List<TablePosition> getAddedSubList() {
            return List.of();
        }

        @Override
        public boolean wasAdded() {
            return false;
        }

        @Override
        public boolean wasRemoved() {
            return true;
        }

        @Override
        public boolean wasReplaced() {
            return false;
        }

        @Override
        protected int[] getPermutation() {
            return new int[0];
        }
    }
}
