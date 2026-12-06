package com.dbboys.ui.component;

import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import javafx.scene.Group;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;
import javafx.scene.shape.SVGPath;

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
        SVGPath iconPath = IconFactory.create(
                IconPaths.METADATA_DDL_MENU, 0.6, 0.6);
        iconPath.getStyleClass().remove("icon-button-default");
        iconPath.getStyleClass().add("icon-primary");
        Group icon = new Group(iconPath);
        icon.setTranslateY(2);
        setGraphic(icon);
        setTooltip(new Tooltip(file.getAbsolutePath()));
    }
}
