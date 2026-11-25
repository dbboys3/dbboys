package com.dbboys.ui.component;

import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import javafx.scene.Group;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;

import java.io.File;

public class CustomScriptTreeCell extends TreeCell<File> {
    private final TreeCellHoverSupport hoverSupport = new TreeCellHoverSupport(this);

    @Override
    protected void updateItem(File file, boolean empty) {
        hoverSupport.reset();
        super.updateItem(file, empty);
        if (empty || file == null) {
            setText(null);
            setGraphic(null);
            setTooltip(null);
            return;
        }
        setText(file.getName());
        Group icon = IconFactory.group(IconPaths.METADATA_DDL_MENU, 0.6, 0.6);
        icon.setTranslateY(2);
        setGraphic(icon);
        setTooltip(new Tooltip(file.getAbsolutePath()));
    }
}
