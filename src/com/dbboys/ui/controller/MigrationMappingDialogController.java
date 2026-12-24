package com.dbboys.ui.controller;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.service.migration.MigrationConnectInfo;
import com.dbboys.service.migration.type.TypeMapper;
import com.dbboys.ui.component.CustomTableView;
import com.dbboys.ui.component.CustomContextMenu;
import com.dbboys.ui.component.CustomShortcutMenuItem;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.ui.util.MenuItemUtil;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Rectangle2D;
import javafx.event.ActionEvent;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.input.Clipboard;
import javafx.stage.Screen;
import javafx.stage.Window;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 全局数据映射对话框：源类型基名 → 目标类型文本，对所有表生效，不再按表列出。
 * 编辑结果保存为任务级“源类型 → 目标类型”映射。
 */
public class MigrationMappingDialogController {
    private static final Logger log = LogManager.getLogger(MigrationMappingDialogController.class);
    private static final double DIALOG_W = 456;
    private static final double TABLE_PREFERRED_HEIGHT = 420;

    private CustomTableView<MappingRow> mappingTable;
    // 字段类型映射的源库实际类型
    private String sourceDbType;
    // 目标 SQLMODE 或数据库类型
    private String targetDbType;
    private String sourceProductDbType;
    private String targetProductDbType;
    private String sourceSqlMode;
    private String targetSqlMode;
    private boolean showTableSqlModeWarning;
    private final ObservableList<MappingRow> rows = FXCollections.observableArrayList();
    private List<String> sourceTypes = List.of();
    private List<String> targetTypes = List.of();
    private boolean mappingNotRequired;
    private boolean clearedAll;
    private boolean initiallyCleared;
    private Set<String> excludedTypes = new HashSet<>();
    private Map<String, String> result;

    /**
     * 打开全局数据映射对话框。
     * {@code initial} 为源类型 → 目标类型。
     * {@code sourceDbType} 为源连接数据库类型，用于字段类型映射；
     * {@code targetDbType} 为目标 SQLMODE 或目标连接数据库类型。
     */
    public Map<String, String> showAndWait(Window owner, String taskName,
                                           String sourceDbType, String targetDbType,
                                           Map<String, String> initial) {
        return showAndWait(owner, taskName, sourceDbType, targetDbType,
                sourceDbType, targetDbType, initial, false, Set.of());
    }

    public Map<String, String> showAndWait(Window owner, String taskName,
                                           String sourceDbType, String targetDbType,
                                           String sourceProductDbType,
                                           String targetProductDbType,
                                           Map<String, String> initial) {
        return showAndWait(owner, taskName, sourceDbType, targetDbType,
                sourceProductDbType, targetProductDbType, initial, false, Set.of());
    }

    public Map<String, String> showAndWait(Window owner, String taskName,
                                           String sourceDbType, String targetDbType,
                                           String sourceProductDbType,
                                           String targetProductDbType,
                                           Map<String, String> initial,
                                           boolean initiallyCleared,
                                           Set<String> initiallyExcludedTypes) {
        return showAndWait(owner, taskName, sourceDbType, targetDbType,
                sourceProductDbType, targetProductDbType, initial,
                initiallyCleared, initiallyExcludedTypes, null, null, false);
    }

    public Map<String, String> showAndWait(Window owner, String taskName,
                                           String sourceDbType, String targetDbType,
                                           String sourceProductDbType,
                                           String targetProductDbType,
                                           Map<String, String> initial,
                                           boolean initiallyCleared,
                                           Set<String> initiallyExcludedTypes,
                                           String sourceSqlMode,
                                           String targetSqlMode,
                                           boolean showTableSqlModeWarning) {
        this.sourceDbType = sourceDbType;
        this.targetDbType = targetDbType;
        this.sourceProductDbType = blankTo(sourceProductDbType, sourceDbType);
        this.targetProductDbType = blankTo(targetProductDbType, targetDbType);
        this.sourceSqlMode = sourceSqlMode;
        this.targetSqlMode = targetSqlMode;
        this.showTableSqlModeWarning = showTableSqlModeWarning;
        this.sourceTypes = sortedTypes(columnTypes(sourceDbType, this.sourceProductDbType));
        this.targetTypes = sortedTypes(columnTypes(targetDbType, this.targetProductDbType));
        this.mappingNotRequired = !MigrationConnectInfo.requiresTypeMapping(
                sourceDbType, targetDbType)
                && sameProduct(this.sourceProductDbType, this.targetProductDbType);
        this.initiallyCleared = initiallyCleared;
        this.clearedAll = initiallyCleared;
        this.excludedTypes = new HashSet<>();
        if (initiallyExcludedTypes != null) {
            for (String type : initiallyExcludedTypes) {
                if (type != null && !type.isBlank()) {
                    this.excludedTypes.add(normalizeType(type));
                }
            }
        }
        this.result = null;

        VBox content = buildContent(initial == null ? Map.of() : initial);
        Rectangle2D screenBounds = screenVisualBounds(owner);
        double availableWidth = Math.max(320, screenBounds.getWidth() - 32);
        double availableHeight = Math.max(280, screenBounds.getHeight() - 32);
        double dialogWidth = Math.min(DIALOG_W, availableWidth);
        double wrapWidth = Math.max(120, dialogWidth - 24);
        double headerHeight = 0;
        for (javafx.scene.Node node : content.getChildren()) {
            if (node instanceof Label label) {
                headerHeight += label.prefHeight(wrapWidth);
            }
        }
        double spacings = Math.max(0, content.getChildren().size() - 1) * content.getSpacing();
        double preferredHeight = TABLE_PREFERRED_HEIGHT + headerHeight + spacings + 46;
        double dialogHeight = Math.min(availableHeight, Math.max(280, preferredHeight));
        ButtonType okType = new ButtonType(
                I18n.t("common.confirm", "Confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(
                I18n.t("common.cancel", "Cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                String.format(I18n.t("migration.mapping.title", "Custom Data Mapping - %s"),
                        taskName == null ? "" : taskName),
                content,
                dialogWidth,
                dialogHeight,
                owner,
                okType,
                cancelType);
        Button okButton = dialog.getButton(okType);
        okButton.addEventFilter(ActionEvent.ACTION, e -> result = collectResult());
        ButtonType pickedType = dialog.showAndWait();
        return pickedType == okType ? result : null;
    }

    /** True when the user explicitly removed every mapping row. */
    public boolean isClearedAll() {
        return clearedAll;
    }

    public Set<String> getExcludedTypes() {
        return Set.copyOf(excludedTypes);
    }

    private VBox buildContent(Map<String, String> initial) {
        mappingTable = new CustomTableView<>();
        mappingTable.setItems(rows);
        // This table is a configuration form, not a result grid.
        mappingTable.setContextMenu(null);
        mappingTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        mappingTable.setPlaceholder(new Label(""));

        TableColumn<MappingRow, ComboBox<String>> sourceCol = new TableColumn<>();
        sourceCol.textProperty().bind(
                I18n.bind("migration.mapping.column.source_type", "Source Type"));
        sourceCol.setPrefWidth(190);
        sourceCol.setCellValueFactory(
                cell -> new ReadOnlyObjectWrapper<>(cell.getValue().sourceType));
        sourceCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(ComboBox<String> item, boolean empty) {
                super.updateItem(item, empty);
                setGraphic(empty || item == null ? null : item);
            }
        });

        TableColumn<MappingRow, ComboBox<String>> targetCol = new TableColumn<>();
        targetCol.textProperty().bind(
                I18n.bind("migration.mapping.column.target_type", "Target Type"));
        targetCol.setPrefWidth(180);
        targetCol.setCellValueFactory(
                cell -> new ReadOnlyObjectWrapper<>(cell.getValue().targetType));
        targetCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(ComboBox<String> item, boolean empty) {
                super.updateItem(item, empty);
                setGraphic(empty || item == null ? null : item);
            }
        });

        TableColumn<MappingRow, Button> removeCol = new TableColumn<>();
        removeCol.setSortable(false);
        removeCol.setPrefWidth(44);
        removeCol.setCellValueFactory(
                cell -> new ReadOnlyObjectWrapper<>(cell.getValue().removeButton));
        removeCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(Button item, boolean empty) {
                super.updateItem(item, empty);
                setGraphic(empty || item == null ? null : item);
            }
        });

        mappingTable.getColumns().addAll(sourceCol, targetCol, removeCol);
        // 映射表不需要排序，也不允许拖动列
        mappingTable.setSortPolicy(param -> false);
        mappingTable.getColumns().forEach(column -> column.setReorderable(false));
        VBox.setVgrow(mappingTable, Priority.ALWAYS);
        VBox content = new VBox(8);
        Label sourceInfoLabel = infoLabel(
                dbInfoText("migration.label.source_dbtype", "Source DB", sourceProductDbType, sourceSqlMode));
        Label targetInfoLabel = infoLabel(
                dbInfoText("migration.label.target_dbtype", "Target DB", targetProductDbType, targetSqlMode));
        sourceInfoLabel.prefWidthProperty().bind(content.widthProperty());
        targetInfoLabel.prefWidthProperty().bind(content.widthProperty());
        content.getChildren().addAll(sourceInfoLabel, targetInfoLabel);
        if (showTableSqlModeWarning) {
            Label warningLabel = infoLabel(I18n.t(
                    "migration.mapping.table_sqlmode_warning",
                    "如果表sqlmode与当前连接sqlmode不一致，将忽略自定义映射关系按默认sqlmode映射迁移"));
            warningLabel.getStyleClass().add("mapping-sqlmode-warning-label");
            warningLabel.prefWidthProperty().bind(content.widthProperty());
            warningLabel.setMaxWidth(Double.MAX_VALUE);
            content.getChildren().add(warningLabel);
        }
        content.getChildren().add(mappingTable);

        javafx.scene.layout.HBox actionButtonBar = new javafx.scene.layout.HBox();
        actionButtonBar.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        actionButtonBar.setSpacing(6);
        actionButtonBar.setPadding(new javafx.geometry.Insets(6, 0, 0, 0));
        Button addButton = new Button(I18n.t("migration.mapping.add", "Add Mapping"));
        addButton.getStyleClass().add("small");
        addButton.setOnAction(e -> {
            clearedAll = false;
            addRow("", "", "");
            scrollToBottom();
        });
        Button resetButton = new Button(I18n.t("migration.mapping.reset", "Reset"));
        resetButton.getStyleClass().add("small");
        resetButton.setOnAction(e -> resetRows());
        Button clearButton = new Button(I18n.t("migration.mapping.clear", "清空"));
        clearButton.getStyleClass().add("small");
        clearButton.setOnAction(e -> {
            rows.clear();
            clearedAll = true;
        });
        actionButtonBar.getChildren().addAll(addButton, resetButton, clearButton);
        content.getChildren().add(actionButtonBar);

        populateRows(initial);
        return content;
    }

    private static Label infoLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("mapping-rule-label");
        label.setWrapText(true);
        label.setMinWidth(0);
        label.setMinHeight(Region.USE_PREF_SIZE);
        label.setMaxWidth(Double.MAX_VALUE);
        return label;
    }

    private static String dbInfoText(String labelKey, String defaultLabel,
                                     String productDbType, String sqlMode) {
        String base = I18n.t(labelKey, defaultLabel) + ": "
                + (productDbType == null ? "" : productDbType);
        String mode = cleanSqlMode(sqlMode);
        return mode.isEmpty() ? base : base + "    SQLMODE: " + mode;
    }

    private static String cleanSqlMode(String sqlMode) {
        if (sqlMode == null || sqlMode.isBlank()) {
            return "";
        }
        String value = sqlMode.trim();
        if (value.toLowerCase(java.util.Locale.ROOT).startsWith("sqlmode=")) {
            value = value.substring("sqlmode=".length()).trim();
        }
        if (value.isEmpty() || "none".equalsIgnoreCase(value)) {
            return "";
        }
        return value;
    }

    private static Rectangle2D screenVisualBounds(Window owner) {
        Window resolved = owner != null && owner.isShowing() ? owner : null;
        if (resolved != null) {
            List<Screen> screens = Screen.getScreensForRectangle(
                    resolved.getX(), resolved.getY(),
                    resolved.getWidth(), resolved.getHeight());
            if (!screens.isEmpty()) {
                return screens.get(0).getVisualBounds();
            }
        }
        return Screen.getPrimary().getVisualBounds();
    }

    private void populateRows(Map<String, String> initial) {
        if (initiallyCleared) {
            return;
        }
        Map<String, String> overrides = initial;
        List<String> mappedSourceTypes = sourceTypes;
        boolean prefilled = !mappingNotRequired && !mappedSourceTypes.isEmpty();
        Set<String> listedTypes = new HashSet<>();
        if (prefilled) {
            for (String sourceType : mappedSourceTypes) {
                if (isExcluded(sourceType)) {
                    continue;
                }
                String defaultTarget = defaultTargetType(sourceType);
                String override = getIgnoreCase(overrides, sourceType);
                if (override == null && !hasMappingDifference(sourceType, defaultTarget)) {
                    continue;
                }
                addRow(sourceType, override != null ? override : defaultTarget, defaultTarget);
                listedTypes.add(normalizeType(sourceType));
            }
        } else if (!mappingNotRequired && sourceTypes.isEmpty()) {
            addRow("", "", "");
        }
        // 数据库保存的覆盖类型未在预填行中回显时也要补回（否则编辑后会丢值）
        for (Map.Entry<String, String> entry : overrides.entrySet()) {
            String savedType = entry.getKey();
            if (savedType == null || savedType.isBlank()) {
                continue;
            }
            if (!listedTypes.contains(normalizeType(savedType))) {
                addRow(savedType, entry.getValue(), defaultTargetType(savedType));
            }
        }
        sortRowsBySourceType();
    }

    private void addRow(String sourceType, String targetType, String defaultTarget) {
        MappingRow row = new MappingRow();
        row.defaultTarget = defaultTarget;
        row.sourceType = typeComboBox(sourceTypes);
        row.sourceType.setValue(sourceType);
        row.targetType = typeComboBox(targetTypes);
        row.targetType.setValue(targetType);
        row.removeButton = new Button("✕");
        row.removeButton.getStyleClass().add("small");
        row.removeButton.setOnAction(e -> {
            String removedType = row.sourceType.getValue();
            if (removedType != null && !removedType.isBlank()) {
                excludedTypes.add(normalizeType(removedType));
            }
            rows.remove(row);
            if (rows.isEmpty()) {
                clearedAll = true;
            }
        });
        rows.add(row);
    }

    private static ComboBox<String> typeComboBox(List<String> types) {
        ComboBox<String> combo = new ComboBox<>(FXCollections.observableArrayList(types));
        combo.setEditable(true);
        combo.getStyleClass().add("mapping-type-combo");
        combo.setMaxWidth(Double.MAX_VALUE);
        if (combo.getEditor() != null) {
            ContextMenu contextMenu = createTextContextMenu(combo.getEditor());
            combo.getEditor().setContextMenu(contextMenu);
            combo.setContextMenu(contextMenu);
        }
        return combo;
    }

    private static ContextMenu createTextContextMenu(TextField editor) {
        CustomShortcutMenuItem copyMenuItem = MenuItemUtil.createMenuItemI18n(
                "menu.copy",
                "Ctrl+C",
                IconFactory.group(IconPaths.COPY, 0.7)
        );
        CustomShortcutMenuItem cutMenuItem = MenuItemUtil.createMenuItemI18n(
                "menu.cut",
                "Ctrl+X",
                IconFactory.group(IconPaths.CUT, 0.65)
        );
        CustomShortcutMenuItem pasteMenuItem = MenuItemUtil.createMenuItemI18n(
                "menu.paste",
                "Ctrl+V",
                IconFactory.group(IconPaths.PASTE, 0.65)
        );

        copyMenuItem.setOnAction(e -> editor.copy());
        cutMenuItem.setOnAction(e -> editor.cut());
        pasteMenuItem.setOnAction(e -> editor.paste());

        ContextMenu menu = new CustomContextMenu(copyMenuItem, cutMenuItem, pasteMenuItem);
        menu.getStyleClass().add("mapping-type-context-menu");
        menu.setOnShowing(e -> {
            boolean hasSelection = editor.getSelection().getLength() > 0;
            boolean editable = editor.isEditable();
            copyMenuItem.setDisable(!hasSelection);
            cutMenuItem.setDisable(!editable || !hasSelection);
            pasteMenuItem.setDisable(!editable || !Clipboard.getSystemClipboard().hasString());
        });
        return menu;
    }

    private void resetRows() {
        rows.clear();
        clearedAll = false;
        excludedTypes.clear();
        if (mappingNotRequired) {
            return;
        }
        if (sourceTypes.isEmpty()) {
            addRow("", "", "");
        } else {
            for (String sourceType : sourceTypes) {
                String defaultTarget = defaultTargetType(sourceType);
                if (hasMappingDifference(sourceType, defaultTarget)) {
                    addRow(sourceType, defaultTarget, defaultTarget);
                }
            }
        }
        sortRowsBySourceType();
    }

    private static boolean hasMappingDifference(String sourceType, String defaultTarget) {
        return defaultTarget != null && !defaultTarget.isBlank()
                && (sourceType == null
                || !defaultTarget.trim().equalsIgnoreCase(sourceType.trim()));
    }

    private void sortRowsBySourceType() {
        rows.sort((first, second) -> {
            String firstType = first.sourceType.getValue();
            String secondType = second.sourceType.getValue();
            boolean firstBlank = firstType == null || firstType.isBlank();
            boolean secondBlank = secondType == null || secondType.isBlank();
            if (firstBlank != secondBlank) {
                return firstBlank ? 1 : -1;
            }
            if (firstBlank) {
                return 0;
            }
            return firstType.trim().compareToIgnoreCase(secondType.trim());
        });
    }

    private void scrollToBottom() {
        if (mappingTable == null) {
            return;
        }
        javafx.application.Platform.runLater(() -> {
            if (!rows.isEmpty()) {
                mappingTable.scrollTo(rows.size() - 1);
            }
        });
    }

    private Map<String, String> collectResult() {
        Map<String, String> overrides = new LinkedHashMap<>();
        for (MappingRow row : rows) {
            String sourceType = row.sourceType.getValue();
            String targetType = row.targetType.getValue();
            if (sourceType != null && !sourceType.isBlank()) {
                excludedTypes.remove(normalizeType(sourceType));
            }
            if (sourceType == null || sourceType.isBlank()
                    || targetType == null || targetType.isBlank()) {
                continue;
            }
            overrides.put(sourceType.trim(), targetType.trim());
        }
        return overrides;
    }

    private boolean isExcluded(String sourceType) {
        return sourceType != null && excludedTypes.contains(normalizeType(sourceType));
    }

    private static String normalizeType(String type) {
        return type == null ? "" : type.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private static List<String> columnTypes(String mappingType, String productDbType) {
        Map<String, String> types = new LinkedHashMap<>();
        addPlatformColumnTypes(types, mappingType);
        addPlatformColumnTypes(types, productDbType);
        return new ArrayList<>(types.values());
    }

    private static List<String> sortedTypes(List<String> types) {
        List<String> sorted = new ArrayList<>(types);
        sorted.sort(String.CASE_INSENSITIVE_ORDER);
        return sorted;
    }

    private static void addPlatformColumnTypes(Map<String, String> target, String platformType) {
        if (platformType == null || platformType.isBlank()) {
            return;
        }
        try {
            DatabasePlatform platform = PlatformResolvers.get().requirePlatform(platformType);
            List<String> types = platform.getColumnTypes();
            if (types != null) {
                for (String type : types) {
                    addColumnType(target, type);
                }
            }
        } catch (Exception e) {
            log.debug("load column types failed for {}", platformType, e);
        }
    }

    private static void addColumnType(Map<String, String> target, String type) {
        if (type != null && !type.isBlank()) {
            target.putIfAbsent(normalizeType(type), type);
        }
    }

    private String defaultTargetType(String sourceType) {
        try {
            ColumnsInfo column = new ColumnsInfo();
            column.setColName("c");
            column.setColType(sourceType);
            return TypeMapper.mapDefaultTypeForMappingTable(
                    sourceDbType, targetDbType, sourceProductDbType, targetProductDbType,
                    column, new ArrayList<>());
        } catch (Exception e) {
            log.debug("default target type failed for {}", sourceType, e);
            return "";
        }
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static boolean sameProduct(String first, String second) {
        if (first == null || first.isBlank() || second == null || second.isBlank()) {
            return true;
        }
        return first.equalsIgnoreCase(second);
    }

    private static String getIgnoreCase(Map<String, String> map, String key) {
        if (map == null || key == null) {
            return null;
        }
        String exact = map.get(key);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static final class MappingRow {
        String defaultTarget;
        ComboBox<String> sourceType;
        ComboBox<String> targetType;
        Button removeButton;
    }
}
