package com.dbboys.ui.controller;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

public class CellSelectionStateTest {

    @Test
    public void selectAllUsesBitSetsAndPositionMappingMatches() {
        CellSelectionState s = new CellSelectionState();
        s.ensureColumns(12);
        s.selectAll(100000);
        Assert.assertEquals(1_200_000L, s.size(), "100k rows x 12 cols = 1.2M cells counted");
        Assert.assertEquals(100000, s.selectedRowCount(), "all 100k rows selected");
        Assert.assertTrue(s.isSelected(99999, 11), "last row last col selected");
        Assert.assertTrue(s.isRowSelected(50000), "middle row selected");
        Assert.assertFalse(s.isSelected(100000, 0), "out of range row false");

        // 抽查位置映射（列优先顺序）
        Assert.assertEquals(0, s.positionAt(0)[0], "first cell row 0");
        Assert.assertEquals(0, s.positionAt(0)[1], "first cell col 0");
        Assert.assertEquals(1, s.positionAt(1)[0], "second cell row 1 (column-major)");
        Assert.assertEquals(1, s.positionAt(100000)[1], "100001th cell is col 1 row 0");
        Assert.assertEquals(0, s.positionAt(100000)[0], "100001th cell row 0");

        // 清掉其中一格后元数据同步更新
        s.clearCell(0, 0);
        Assert.assertEquals(1_199_999L, s.size(), "cell count decremented by one");
        Assert.assertTrue(s.isRowSelected(0), "row 0 still selected via other columns");
        Assert.assertFalse(s.isSelected(0, 0), "cleared cell no longer selected");

        // 清空某行所有列 -> 行不再选中
        for (int c = 0; c < 12; c++) s.clearCell(0, c);
        Assert.assertFalse(s.isRowSelected(0), "row 0 no longer selected after all cells cleared");
        Assert.assertEquals(99999, s.selectedRowCount(), "selected row count decremented");
    }

    @Test
    public void cellAndRangeOperationsAndSingleClearSemantics() {
        CellSelectionState s = new CellSelectionState();
        s.ensureColumns(10);
        s.selectCell(3, 4, true);
        Assert.assertEquals(1L, s.size(), "single cell select size 1");
        s.selectCell(5, 2, false);
        Assert.assertEquals(2L, s.size(), "additive select size 2");

        s.selectCell(8, 7, true);
        Assert.assertEquals(1L, s.size(), "clearFirst replaces previous selection");
        Assert.assertFalse(s.isSelected(3, 4), "previous cell deselected");

        s.selectCellRange(1, 3, 2, 4, true);
        Assert.assertEquals(9L, s.size(), "3x3 range = 9 cells");
        Assert.assertTrue(s.isRowSelected(1) && s.isRowSelected(3), "boundary rows selected");
        Assert.assertFalse(s.isRowSelected(4), "outside row not selected");

        s.clearRow(2);
        Assert.assertEquals(6L, s.size(), "clearing middle row removes 3 cells");
        Assert.assertFalse(s.isRowSelected(2), "middle row unselected");

        // selectColumnRange additive 不覆盖已有选择
        s.selectColumnRange(0, 5, false);
        Assert.assertTrue(s.isSelected(0, 0) && s.isSelected(4, 0), "column range set");
        Assert.assertTrue(s.isSelected(1, 2), "existing selection preserved");
    }

    @Test
    public void snapshotLazyRemovedPositionsAreIndependentAndRowMaskCompareWorks() {
        CellSelectionState s = new CellSelectionState();
        s.ensureColumns(3);
        s.selectCell(1, 0, true);
        s.selectCell(2, 2, false);
        CellSelectionState.Snapshot snap = s.snapshot();

        s.clearAll();
        Assert.assertEquals(2L, snap.size(), "snapshot retains old size");
        Assert.assertFalse(snap.sameRowsAs(s), "snapshot rows differ after clear");
        Assert.assertEquals(1, snap.positionAt(0)[0], "index0 row=1");
        Assert.assertEquals(0, snap.positionAt(0)[1], "index0 col=0 first in column-major order");
        Assert.assertEquals(2, snap.positionAt(1)[0], "index1 row=2");
        Assert.assertEquals(2, snap.positionAt(1)[1], "index1 col=2");

        BitSet rows = new BitSet();
        rows.set(10, 15);
        s.selectRowBitSet(rows, true);
        Assert.assertEquals(15L, s.size(), "5 rows x 3 cols = 15 cells");
        Assert.assertEquals(List.of(10, 11, 12, 13, 14), s.selectedRowIndicesList(), "selected row indices ascending");
    }

    @Test
    public void memorySizeOfBitSetRepresentationFor100kRowsIsTiny() throws Exception {
        Runtime rt = Runtime.getRuntime();
        CellSelectionState warm = new CellSelectionState();
        warm.ensureColumns(20);
        warm.selectAll(100000);
        warm = null;
        System.gc(); Thread.sleep(200);

        long before = rt.totalMemory() - rt.freeMemory();
        CellSelectionState s = new CellSelectionState();
        s.ensureColumns(20);
        s.selectAll(100000);
        System.gc(); Thread.sleep(200);
        long after = rt.totalMemory() - rt.freeMemory();
        double mb = (after - before) / 1048576.0;
        System.out.printf("CellSelectionState selectAll 100k x 20 retained ~%.2f MB%n", mb);
        Assert.assertTrue(s.size() == 2_000_000L, "2M cells selected");
        Assert.assertTrue(mb < 5.0, "selectAll state footprint should be under 5 MB, actual=" + mb);
        Assert.assertTrue(new ArrayList<>(s.selectedRowIndicesList()).size() == 100000, "row index list build works");

        // 顺序遍历 100k×20 全部 positionAt(i) 必须是 O(N) 总耗时（毫秒级而非分钟级），且清选后缓存失效重建正确
        long t0 = System.nanoTime();
        long checksum = 0;
        for (int i = 0; i < s.size(); i++) {
            int[] rc = s.positionAt(i);
            checksum += rc[0] * 31L + rc[1];
        }
        long seqMs = (System.nanoTime() - t0) / 1_000_000L;
        System.out.printf("positionAt sequential scan of 2,000,000 cells took %d ms%n", seqMs);
        Assert.assertTrue(seqMs < 3000, "sequential positionAt over 2M cells should be <3s, took=" + seqMs);
        Assert.assertTrue(checksum > 0, "positions checksum non-zero");

        s.clearAll();
        Assert.assertTrue(s.isEmpty(), "state empty after clear");
        s.selectCell(12345, 3, true);
        Assert.assertEquals(12345, s.positionAt(0)[0], "after clear+reselect cache rebuilt at correct row");
        Assert.assertEquals(3, s.positionAt(0)[1], "after clear+reselect cache rebuilt at correct col");
    }
}
