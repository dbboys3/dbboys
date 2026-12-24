package com.dbboys.ui.component;

import com.dbboys.app.AppExecutor;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.TextFileDecoder;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;
import javafx.scene.control.OverrunStyle;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.shape.SVGPath;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class CustomScriptTreeCell extends TreeCell<File> {
    private static final int MAX_CACHED_FILES = 256;
    private static final Map<String, Long> LINE_COUNT_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > MAX_CACHED_FILES;
                }
            });
    private static final Set<String> IN_FLIGHT = ConcurrentHashMap.newKeySet();

    private final TreeCellHoverSupport hoverSupport = new TreeCellHoverSupport(this);
    private final HBox graphicHbox = new HBox(6);
    private final Label nameLabel = new Label();
    private final Label descripLabel = new Label();

    public CustomScriptTreeCell() {
        graphicHbox.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(nameLabel, Priority.ALWAYS);
        nameLabel.setMaxWidth(Double.MAX_VALUE);
        nameLabel.setMinWidth(0);
        nameLabel.setTextOverrun(OverrunStyle.ELLIPSIS);

        descripLabel.getStyleClass().add("tree-cell-description");
        descripLabel.setMinWidth(Label.USE_PREF_SIZE);

        SVGPath iconPath = IconFactory.create(IconPaths.METADATA_DDL_MENU, 0.6, 0.6);
        iconPath.getStyleClass().remove("icon-button-default");
        iconPath.getStyleClass().add("icon-primary");
        Group icon = new Group(iconPath);
        icon.setTranslateY(2);
        graphicHbox.getChildren().setAll(icon, nameLabel, descripLabel);
        setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
    }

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
        setText(null);
        nameLabel.setText(file.getName());
        Long cachedLines = LINE_COUNT_CACHE.get(cacheKey(file));
        descripLabel.setText(cachedLines != null
                ? formatDescription(file, cachedLines)
                : TextFileDecoder.formatFileSize(file.length()));
        setGraphic(graphicHbox);
        setTooltip(new Tooltip(file.getAbsolutePath()));

        if (cachedLines == null) {
            loadLineCountAsync(file);
        }
    }

    private void loadLineCountAsync(File file) {
        String key = cacheKey(file);
        if (!IN_FLIGHT.add(key)) {
            return;
        }
        long modified = file.lastModified();
        AppExecutor.submit(() -> {
            Long result = null;
            try {
                result = TextFileDecoder.countLines(file.toPath());
                LINE_COUNT_CACHE.put(key, result);
            } catch (IOException ignored) {
                // 文件可能在读取期间被删除或暂时锁定，保留仅显示大小的描述
            } finally {
                IN_FLIGHT.remove(key);
            }
            final Long lines = result;
            if (lines != null) {
                Platform.runLater(() -> {
                    File current = getItem();
                    if (!isEmpty() && current != null && current.equals(file)
                            && current.lastModified() == modified) {
                        descripLabel.setText(formatDescription(current, lines));
                    }
                });
            }
        });
    }

    private static String cacheKey(File file) {
        return file.getAbsolutePath() + "|" + file.lastModified() + "|" + file.length();
    }

    private static String formatDescription(File file, long lines) {
        return TextFileDecoder.formatFileSize(file.length())
                + "/" + lines + I18n.t("scripts.line_unit", "行");
    }
}
