package com.dbboys.ui.component;

import com.dbboys.test.Assert;
import com.dbboys.test.Test;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.collections.ObservableListBase;
import javafx.scene.control.TablePosition;

public class CustomTableSelectionChangeTest {

    private static final class CountingList extends ObservableListBase<TablePosition> {
        int getCalls = 0;

        @Override
        public TablePosition get(int index) {
            getCalls++;
            return new TablePosition<>(null, 0, null);
        }

        @Override
        public int size() {
            return 1_200_000;
        }
    }

    @Test
    public void selectionRefreshChangeSkipsBehaviorAddedLoopAndStillTriggersCellUpdate() {
        CountingList list = new CountingList();
        ListChangeListener.Change<? extends TablePosition> change =
                CustomTableSelectionModel.SelectionRefreshChange.create(list);

        long start = System.nanoTime();
        int behaviorAddedLoopIterations = 0;
        int cellUpdateCalls = 0;

        // 模拟 TableViewBehaviorBase.selectedCellsListener 的字节码逻辑
        change.reset();
        while (change.next()) {
            if (change.wasReplaced()) {
                // resetSelectionHistory path
            }
            if (!change.wasAdded()) {
                continue;
            }
            for (TablePosition ignored : change.getAddedSubList()) {
                behaviorAddedLoopIterations++;
            }
            int addedSize = change.getAddedSize();
            for (int i = 0; i < addedSize; i++) {
                change.getAddedSubList().get(i);
                behaviorAddedLoopIterations++;
            }
        }

        // 模拟 TableCell 的 selectedListener：wasAdded || wasRemoved -> updateSelection()
        change.reset();
        while (change.next()) {
            if (change.wasAdded() || change.wasRemoved()) {
                cellUpdateCalls++;
            }
        }

        long ms = (System.nanoTime() - start) / 1_000_000L;
        Assert.assertEquals(0, behaviorAddedLoopIterations, "behavior must not iterate added sublist");
        Assert.assertEquals(0, list.getCalls, "getSelectedCells().get(i) never called during event");
        Assert.assertTrue(cellUpdateCalls >= 1, "TableCell condition wasAdded||wasRemoved still triggers updateSelection");
        Assert.assertEquals(0, change.getTo(), "getTo must equal 0 so addedSize is 0");
        Assert.assertTrue(ms < 100, "selection change dispatch should be <100ms, actual=" + ms);
    }

    @Test
    public void changeNextAndResetContractIsSingleSubchange() {
        CountingList list = new CountingList();
        ListChangeListener.Change<? extends TablePosition> c =
                CustomTableSelectionModel.SelectionRefreshChange.create(list);
        Assert.assertTrue(c.next(), "first next returns true");
        Assert.assertFalse(c.next(), "second next returns false");
        c.reset();
        Assert.assertTrue(c.next(), "after reset next returns true again");
        Assert.assertFalse(c.wasReplaced(), "not marked replaced");
        Assert.assertTrue(c.getRemoved().size() >= 1, "removed list non-empty so wasRemoved valid");
    }
}
