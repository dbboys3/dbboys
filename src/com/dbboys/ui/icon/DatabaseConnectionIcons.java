package com.dbboys.ui.icon;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.model.Connect;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.ListCell;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/** Shared database type icon rendering for connection lists. */
public final class DatabaseConnectionIcons {
    private static final Logger log = LogManager.getLogger(DatabaseConnectionIcons.class);

    private static final String FALLBACK_COLOR = "#64748B";
    private static final String CONNECTING_PROPERTY = "dbboys.connection.connecting";

    private DatabaseConnectionIcons() {
    }

    public static void install(ComboBox<Connect> comboBox) {
        if (comboBox == null) {
            return;
        }
        comboBox.setCellFactory(list -> createConnectCell(comboBox, false));
        comboBox.setButtonCell(createConnectCell(comboBox, true));
    }

    public static void installDropdown(ComboBox<Connect> comboBox) {
        if (comboBox != null) {
            comboBox.setCellFactory(list -> createConnectCell(comboBox, false));
        }
    }

    public static void setConnecting(ComboBox<Connect> comboBox, boolean connecting) {
        if (comboBox == null || isConnecting(comboBox) == connecting) {
            return;
        }
        comboBox.getProperties().put(CONNECTING_PROPERTY, connecting);
        comboBox.setButtonCell(createConnectCell(comboBox, true));
    }

    public static Node createDatabaseTypeGraphic(String databaseType) {
        DatabasePlatform platform = DatabasePlatformResolver.getInstance().getPlatform(databaseType);
        DatabasePlatform.IconInfo info = platform == null ? null : platform.iconInfo();
        if (info != null && info.raster()) {
            ImageView image = IconFactory.imageView(
                    info.path(),
                    IconFactory.DATABASE_ICON_SLOT_SIZE,
                    IconFactory.DATABASE_ICON_SLOT_SIZE,
                    true);
            image.setSmooth(true);
            return createDatabaseIconSlot(image);
        }
        SVGPath icon;
        if (info == null) {
            icon = IconFactory.create(IconPaths.CONNECTION_LINK, 0.55, 0.55,
                    Color.web(FALLBACK_COLOR));
        } else {
            icon = IconFactory.create(info.path(), info.scaleX(), info.scaleY(),
                    resolveColor(info.color()));
        }
        return createDatabaseIconSlot(new Group(icon));
    }

    private static StackPane createDatabaseIconSlot(Node icon) {
        StackPane slot = new StackPane(icon);
        slot.setAlignment(javafx.geometry.Pos.CENTER);
        slot.setMinSize(
                IconFactory.DATABASE_ICON_SLOT_SIZE,
                IconFactory.DATABASE_ICON_SLOT_SIZE);
        slot.setPrefSize(
                IconFactory.DATABASE_ICON_SLOT_SIZE,
                IconFactory.DATABASE_ICON_SLOT_SIZE);
        slot.setMaxSize(
                IconFactory.DATABASE_ICON_SLOT_SIZE,
                IconFactory.DATABASE_ICON_SLOT_SIZE);
        return slot;
    }

    private static ListCell<Connect> createConnectCell(
            ComboBox<Connect> owner, boolean buttonCell) {
        ListCell<Connect> cell = new ListCell<>() {
            @Override
            protected void updateItem(Connect item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                    return;
                }
                setText(item.toString());
                setGraphic(buttonCell && isConnecting(owner)
                        ? IconFactory.loadingImageView(0.7)
                        : createDatabaseTypeGraphic(item.getDbtype()));
            }
        };
        cell.setContentDisplay(ContentDisplay.LEFT);
        cell.setGraphicTextGap(6);
        return cell;
    }

    private static boolean isConnecting(ComboBox<Connect> comboBox) {
        return comboBox != null
                && Boolean.TRUE.equals(comboBox.getProperties().get(CONNECTING_PROPERTY));
    }

    private static Color resolveColor(String value) {
        if (value == null || value.isBlank()) {
            return Color.web(FALLBACK_COLOR);
        }
        try {
            return Color.web(value);
        } catch (IllegalArgumentException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return Color.web(FALLBACK_COLOR);
        }
    }
}
