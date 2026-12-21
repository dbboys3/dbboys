package com.dbboys.ui.controller.tree;

import com.dbboys.model.Table;
import com.dbboys.model.TreeData;
import com.dbboys.test.Assert;
import com.dbboys.test.LogCapture;
import com.dbboys.test.Test;
import javafx.scene.control.TreeItem;

public class TreeNavigatorLoggingTest {

    @Test
    public void resolvePlatformWithoutMetaConnectionReturnsNullWithoutErrorLog() {
        TreeItem<TreeData> orphan = new TreeItem<>(new Table("orphan_table"));
        try (LogCapture capture = LogCapture.start("com.dbboys.ui.controller.tree.TreeNavigator")) {
            Assert.assertNull(TreeNavigator.resolvePlatform(orphan),
                    "node without meta connection parent resolves platform to null");
            Assert.assertNull(TreeNavigator.resolvePlatform(null), "null tree item resolves platform to null");
            Assert.assertEquals(0, capture.errorEvents().size(),
                    "transient tree node without meta connection emits no ERROR logs");
        }
    }
}
