package com.dbboys.ui.component;

import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.ui.util.MenuItemUtil;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.geometry.Point2D;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.text.Text;
import javafx.util.Callback;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class CustomTableView<S> extends TableView<S> {
    private static final double DRAG_AUTO_SCROLL_EDGE = 24;
    private static final Duration DRAG_AUTO_SCROLL_INTERVAL = Duration.millis(55);
    private static final double ROW_NUMBER_MIN_WIDTH = 36;
    private static final double ROW_NUMBER_HORIZONTAL_PADDING = 24;

    public final CustomShortcutMenuItem copyMenuItem;
    /** Created here for consistent i18n/icon, but not added to the context menu by default:
     *  paste only makes sense for editable tables (the result set tab wires it up itself). */
    public final CustomShortcutMenuItem pasteMenuItem;
    public final Menu generateSqlMenu;
    public final CustomShortcutMenuItem generateInsertSqlMenuItem;
    public final CustomShortcutMenuItem generateUpdateSqlMenuItem;
    public final CustomShortcutMenuItem generateDeleteSqlMenuItem;
    public final CustomShortcutMenuItem generateSelectSqlMenuItem;

    private int dragAnchorRow = -1;
    private int dragAnchorColumn = -1;
    private int dragCurrentRow = -1;
    private int dragCurrentColumn = -1;
    private int dragSelectedStartRow = -1;
    private int dragSelectedEndRow = -1;
    private int dragSelectedStartColumn = -1;
    private int dragSelectedEndColumn = -1;
    private int dragAutoScrollDirection;
    private Timeline dragAutoScrollTimeline;

    private final TableColumn<S, Object> rowNumberColumn;
    private double lastAutoRowNumberWidth = ROW_NUMBER_MIN_WIDTH;
    private final ListChangeListener<S> rowNumberItemsListener = change -> updateRowNumberColumnWidth();

    public CustomTableView() {
        super();
        getStyleClass().add("custom-table-view");
        rowNumberColumn = new TableColumn<>("");
        rowNumberColumn.setCellFactory(new Callback<>() {
            @Override
            public TableCell<S, Object> call(TableColumn<S, Object> param) {
                return new TableCell<>() {
                    {
                        setStyle("-fx-alignment: center;");
                        setOnMouseClicked(event -> {
                            if (!isEmpty() && getTableView() != null) {
                                getTableView().getSelectionModel().clearAndSelect(getIndex());
                            }
                        });
                    }

                    @Override
                    protected void updateItem(Object item, boolean empty) {
                        super.updateItem(item, empty);
                        setText(empty ? null : String.valueOf(getIndex() + 1));
                        if (!empty) {
                            updateRowNumberColumnWidth();
                        }
                    }
                };
            }
        });

        rowNumberColumn.setGraphic(IconFactory.group(IconPaths.RESULTSET_ROW_NUMBER, 0.65));
        rowNumberColumn.setReorderable(false);

        setSelectionModel(new CustomTableSelectionModel<>(this));
        getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        getSelectionModel().setCellSelectionEnabled(true);
        setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        rowNumberColumn.setSortable(false);
        rowNumberColumn.setResizable(false);
        rowNumberColumn.setMinWidth(ROW_NUMBER_MIN_WIDTH);
        rowNumberColumn.setPrefWidth(ROW_NUMBER_MIN_WIDTH);
        rowNumberColumn.setMaxWidth(ROW_NUMBER_MIN_WIDTH);
        getColumns().add(rowNumberColumn);

        itemsProperty().addListener((obs, oldItems, newItems) -> {
            if (oldItems != null) {
                oldItems.removeListener(rowNumberItemsListener);
            }
            if (newItems != null) {
                newItems.addListener(rowNumberItemsListener);
            }
            updateRowNumberColumnWidth();
        });
        if (getItems() != null) {
            getItems().addListener(rowNumberItemsListener);
        }
        updateRowNumberColumnWidth();

        skinProperty().addListener((obs, oldSkin, newSkin) -> {
            if (newSkin != null) {
                javafx.application.Platform.runLater(this::centerRowNumberHeaderIcon);
            }
        });

        copyMenuItem = MenuItemUtil.createMenuItemI18n(
                "resultset.table.menu.copy",
                "Ctrl+C",
                IconFactory.group(IconPaths.COPY, 0.7)
        );
        copyMenuItem.setOnAction(e -> copySelectionToClipboard());

        pasteMenuItem = MenuItemUtil.createMenuItemI18n(
                "resultset.table.menu.paste",
                "Ctrl+V",
                IconFactory.group(IconPaths.PASTE, 0.62)
        );

        generateInsertSqlMenuItem = MenuItemUtil.createMenuItemI18n(
                "resultset.table.menu.generateInsertSql",
                null
        );
        generateUpdateSqlMenuItem = MenuItemUtil.createMenuItemI18n(
                "resultset.table.menu.generateUpdateSql",
                null
        );
        generateDeleteSqlMenuItem = MenuItemUtil.createMenuItemI18n(
                "resultset.table.menu.generateDeleteSql",
                null
        );
        generateSelectSqlMenuItem = MenuItemUtil.createMenuItemI18n(
                "resultset.table.menu.generateSelectSql",
                null
        );

        generateSqlMenu = new CustomMenu();
        generateSqlMenu.textProperty().bind(com.dbboys.infra.i18n.I18n.bind("resultset.table.menu.generateSql", "生成SQL"));
        generateSqlMenu.setGraphic(IconFactory.group(IconPaths.METADATA_DDL_MENU, 0.65, 0.65));
        generateSqlMenu.getGraphic().setTranslateY(2);
        generateSqlMenu.getItems().addAll(
                generateInsertSqlMenuItem,
                generateUpdateSqlMenuItem,
                generateDeleteSqlMenuItem,
                generateSelectSqlMenuItem
        );

        ContextMenu contextMenu = new CustomContextMenu();
        contextMenu.getItems().addAll(
                copyMenuItem,
                new SeparatorMenuItem(),
                generateSqlMenu
        );
        setContextMenu(contextMenu);

        addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.isControlDown() && event.getCode() == KeyCode.C) {
                if (isEventFromTextInput(event.getTarget())) {
                    return;
                }
                copySelectionToClipboard();
                event.consume();
            }
        });

        contextMenu.setOnShowing(e -> {
            boolean hasSelection = !getSelectionModel().getSelectedCells().isEmpty();
            copyMenuItem.setDisable(!hasSelection);
        });

        // 捕获阶段统一处理：点击单元格内嵌的输入框/可编辑下拉框时，让表格选中框与焦点跟随该格（不消费事件）
        addEventFilter(MouseEvent.MOUSE_PRESSED, this::syncSelectionOnEmbeddedEditorPress);

        addEventFilter(MouseEvent.MOUSE_DRAGGED, this::trackCellDrag);
        addEventFilter(MouseDragEvent.MOUSE_DRAG_OVER, this::trackCellDrag);
        addEventFilter(MouseEvent.MOUSE_RELEASED, event -> {
            if (dragAnchorRow >= 0) {
                finishCellDrag();
            }
        });
        addEventFilter(MouseDragEvent.MOUSE_DRAG_RELEASED, event -> finishCellDrag());
        suppressUnscrollableVerticalWheel();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void syncSelectionOnEmbeddedEditorPress(MouseEvent event) {
        if (event.getButton() != MouseButton.PRIMARY
                || event.isShiftDown() || event.isShortcutDown()) {
            return;
        }
        Object target = event.getTarget();
        if (!isEventFromEmbeddedEditor(target)) {
            return;
        }
        javafx.scene.Node node = (javafx.scene.Node) target;
        while (node != null && node != this && !(node instanceof TableCell)) {
            node = node.getParent();
        }
        if (!(node instanceof TableCell cell) || cell.getTableView() != this
                || cell.getIndex() < 0 || cell.getTableColumn() == null) {
            return;
        }
        TableColumn column = cell.getTableColumn();
        getSelectionModel().clearAndSelect(cell.getIndex(), column);
        if (getFocusModel() != null) {
            getFocusModel().focus(cell.getIndex(), column);
        }
    }

    private static boolean isEventFromEmbeddedEditor(Object target) {
        if (isEventFromTextInput(target) || target instanceof ComboBoxBase) {
            return true;
        }
        if (target instanceof javafx.scene.Node node) {
            javafx.scene.Node current = node.getParent();
            while (current != null) {
                if (current instanceof ComboBoxBase) {
                    return true;
                }
                if (current instanceof TableCell) {
                    break;
                }
                current = current.getParent();
            }
        }
        return false;
    }

    private boolean suppressInitialSelectionAndFocus = false;
    private boolean initialFocusUserInteracted = false;
    private boolean initialFocusListenersAttached = false;
    private ObservableList<S> initialFocusItemsRef;
    private final ListChangeListener<S> initialFocusItemsListener = change -> {
        if (suppressInitialSelectionAndFocus && !initialFocusUserInteracted) {
            clearInitialSelectionAndFocus();
            javafx.application.Platform.runLater(this::clearInitialSelectionAndFocus);
        }
    };

    /** 开启后数据加载/排序/筛选默认不选中任何行或单元格，用户首次点击或按键后恢复正常选中与焦点。 */
    public void setSuppressInitialSelectionAndFocus(boolean suppress) {
        suppressInitialSelectionAndFocus = suppress;
        if (suppress && !initialFocusListenersAttached) {
            initialFocusListenersAttached = true;
            itemsProperty().addListener((obs, oldItems, newItems) -> {
                attachInitialFocusItemsListener(newItems);
                clearInitialSelectionAndFocus();
            });
            addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
                if (suppressInitialSelectionAndFocus) {
                    initialFocusUserInteracted = true;
                }
            });
            addEventFilter(KeyEvent.KEY_PRESSED, e -> {
                if (suppressInitialSelectionAndFocus) {
                    initialFocusUserInteracted = true;
                }
            });
            focusedProperty().addListener((obs, wasFocused, isFocused) -> {
                if (isFocused && suppressInitialSelectionAndFocus && !initialFocusUserInteracted) {
                    javafx.application.Platform.runLater(this::clearInitialSelectionAndFocus);
                }
            });
        }
        if (suppress) {
            initialFocusUserInteracted = false;
            attachInitialFocusItemsListener(getItems());
            clearInitialSelectionAndFocus();
            javafx.application.Platform.runLater(this::clearInitialSelectionAndFocus);
        }
    }

    private void attachInitialFocusItemsListener(ObservableList<S> items) {
        if (initialFocusItemsRef != null && initialFocusItemsListener != null) {
            initialFocusItemsRef.removeListener(initialFocusItemsListener);
        }
        initialFocusItemsRef = items;
        if (initialFocusItemsRef != null) {
            initialFocusItemsRef.addListener(initialFocusItemsListener);
        }
    }

    private void clearInitialSelectionAndFocus() {
        if (!suppressInitialSelectionAndFocus || initialFocusUserInteracted) {
            return;
        }
        getSelectionModel().clearSelection();
        if (getFocusModel() != null) {
            getFocusModel().focus(-1, null);
        }
    }

    /** 按键事件来自内部输入框（TextField 等）时，由输入框自行处理复制/粘贴，表格不拦截。 */
    public static boolean isEventFromTextInput(Object target) {
        if (target instanceof TextInputControl) {
            return true;
        }
        if (target instanceof javafx.scene.Node node) {
            javafx.scene.Node current = node.getParent();
            while (current != null) {
                if (current instanceof TextInputControl) {
                    return true;
                }
                current = current.getParent();
            }
        }
        return false;
    }

    private void centerRowNumberHeaderIcon() {
        for (javafx.scene.Node node : lookupAll(".column-header")) {
            if (node instanceof javafx.scene.control.skin.TableColumnHeader header
                    && header.getTableColumn() == rowNumberColumn
                    && header.lookup(".label") instanceof Label headerLabel) {
                headerLabel.setStyle("-fx-alignment: center; -fx-padding: 0;");
            }
        }
    }

    public double getRowNumberColumnPreferredWidth() {
        int rowCount = getItems() == null ? 0 : getItems().size();
        Text probe = new Text(String.valueOf(Math.max(1, rowCount)));
        double textWidth = probe.getLayoutBounds().getWidth();
        return Math.max(ROW_NUMBER_MIN_WIDTH, Math.ceil(textWidth) + ROW_NUMBER_HORIZONTAL_PADDING);
    }

    private void updateRowNumberColumnWidth() {
        double needed = getRowNumberColumnPreferredWidth();
        if (Math.abs(needed - lastAutoRowNumberWidth) < 0.01
                && Math.abs(rowNumberColumn.getWidth() - needed) < 0.5
                && Math.abs(rowNumberColumn.getMaxWidth() - needed) < 0.01
                && Math.abs(rowNumberColumn.getPrefWidth() - needed) < 0.01) {
            return;
        }
        // 固定 min/max 在自适应宽度内：避免 CONSTRAINED_RESIZE_POLICY 把剩余宽度全塞给行号列而挤没数据列。
        // min/max 先设、prefWidth 最后设：OpenJFX prefWidth 变更会把 column.width 直接设为 boundedSize(prefWidth)，
        // 此时 [min,max] 已等于 needed，width 被精确收敛到 needed。
        rowNumberColumn.setMinWidth(needed);
        rowNumberColumn.setMaxWidth(needed);
        rowNumberColumn.setPrefWidth(needed);
        lastAutoRowNumberWidth = needed;
    }

    /** Consume vertical wheel events when VirtualFlow has no real scrollable space. */
    public void suppressUnscrollableVerticalWheel() {
        addEventFilter(ScrollEvent.SCROLL, event -> {
            if (event.getDeltaY() == 0) {
                return;
            }
            ScrollBar vertical = findVerticalScrollBar();
            double range = vertical == null ? 0 : vertical.getMax() - vertical.getMin();
            if (vertical == null
                    || !vertical.isVisible()
                    || range <= 0
                    || vertical.getVisibleAmount() >= range) {
                event.consume();
            }
        });
    }

    private ScrollBar findVerticalScrollBar() {
        javafx.scene.Node virtualFlow = lookup(".virtual-flow");
        if (virtualFlow instanceof javafx.scene.Parent vf) {
            for (javafx.scene.Node child : vf.getChildrenUnmodifiable()) {
                if (child instanceof ScrollBar bar
                        && bar.getOrientation() == javafx.geometry.Orientation.VERTICAL) {
                    return bar;
                }
            }
        }
        for (javafx.scene.Node node : lookupAll(".scroll-bar")) {
            if (node instanceof ScrollBar bar
                    && bar.getOrientation() == javafx.geometry.Orientation.VERTICAL
                    && node.getParent() == virtualFlow) {
                return bar;
            }
        }
        return null;
    }

    void beginCellDrag(int row, int column) {
        if (row < 0 || column < 0) {
            return;
        }
        finishCellDrag();
        getSelectionModel().clearSelection();
        dragAnchorRow = row;
        dragAnchorColumn = column;
        dragCurrentRow = row;
        dragCurrentColumn = column;
        updateCellDragSelection();
    }

    void extendCellDrag(int row, int column) {
        if (dragAnchorRow < 0 || row < 0 || column < 0) {
            return;
        }
        dragCurrentRow = row;
        dragCurrentColumn = column;
        updateCellDragSelection();
    }

    void finishCellDrag() {
        dragAutoScrollDirection = 0;
        if (dragAutoScrollTimeline != null) {
            dragAutoScrollTimeline.stop();
        }
        dragAnchorRow = -1;
        dragAnchorColumn = -1;
        dragCurrentRow = -1;
        dragCurrentColumn = -1;
        resetDragSelectedRange();
        if (getScene() != null) {
            getScene().setCursor(javafx.scene.Cursor.DEFAULT);
        }
    }

    private void trackCellDrag(MouseEvent event) {
        if (dragAnchorRow < 0 || !event.isPrimaryButtonDown()) {
            return;
        }
        Point2D local = sceneToLocal(event.getSceneX(), event.getSceneY());
        int direction = local.getY() < DRAG_AUTO_SCROLL_EDGE
                ? -1
                : local.getY() > getHeight() - DRAG_AUTO_SCROLL_EDGE ? 1 : 0;
        setDragAutoScrollDirection(direction);
    }

    private void setDragAutoScrollDirection(int direction) {
        if (dragAutoScrollDirection == direction) {
            return;
        }
        dragAutoScrollDirection = direction;
        if (direction == 0) {
            if (dragAutoScrollTimeline != null) {
                dragAutoScrollTimeline.stop();
            }
            return;
        }
        if (dragAutoScrollTimeline == null) {
            dragAutoScrollTimeline = new Timeline(new KeyFrame(DRAG_AUTO_SCROLL_INTERVAL, event ->
                    extendCellDragByRow(dragAutoScrollDirection)));
            dragAutoScrollTimeline.setCycleCount(Animation.INDEFINITE);
        }
        dragAutoScrollTimeline.playFromStart();
    }

    private void extendCellDragByRow(int direction) {
        if (direction == 0 || dragAnchorRow < 0 || getItems() == null || getItems().isEmpty()) {
            return;
        }
        int nextRow = Math.max(0, Math.min(getItems().size() - 1, dragCurrentRow + direction));
        if (nextRow == dragCurrentRow) {
            return;
        }
        dragCurrentRow = nextRow;
        updateCellDragSelection();
        scrollTo(nextRow);
    }

    private void updateCellDragSelection() {
        int startRow = Math.min(dragAnchorRow, dragCurrentRow);
        int endRow = Math.max(dragAnchorRow, dragCurrentRow);
        int startColumn = Math.min(dragAnchorColumn, dragCurrentColumn);
        int endColumn = Math.max(dragAnchorColumn, dragCurrentColumn);
        if (startRow == dragSelectedStartRow
                && endRow == dragSelectedEndRow
                && startColumn == dragSelectedStartColumn
                && endColumn == dragSelectedEndColumn) {
            return;
        }

        TableViewSelectionModel<S> selectionModel = getSelectionModel();
        if (dragSelectedStartRow >= 0) {
            updateRectDifference(selectionModel,
                    dragSelectedStartRow, dragSelectedEndRow,
                    dragSelectedStartColumn, dragSelectedEndColumn,
                    startRow, endRow, startColumn, endColumn,
                    false);
        }
        updateRectDifference(selectionModel,
                startRow, endRow, startColumn, endColumn,
                dragSelectedStartRow, dragSelectedEndRow,
                dragSelectedStartColumn, dragSelectedEndColumn,
                true);
        dragSelectedStartRow = startRow;
        dragSelectedEndRow = endRow;
        dragSelectedStartColumn = startColumn;
        dragSelectedEndColumn = endColumn;
    }

    private void updateRectDifference(TableViewSelectionModel<S> selectionModel,
                                      int baseStartRow, int baseEndRow,
                                      int baseStartColumn, int baseEndColumn,
                                      int otherStartRow, int otherEndRow,
                                      int otherStartColumn, int otherEndColumn,
                                      boolean select) {
        if (baseStartRow < 0 || baseStartColumn < 0) {
            return;
        }
        int overlapStartRow = Math.max(baseStartRow, otherStartRow);
        int overlapEndRow = Math.min(baseEndRow, otherEndRow);
        int overlapStartColumn = Math.max(baseStartColumn, otherStartColumn);
        int overlapEndColumn = Math.min(baseEndColumn, otherEndColumn);
        if (overlapStartRow > overlapEndRow || overlapStartColumn > overlapEndColumn) {
            updateCellRectangle(selectionModel, baseStartRow, baseEndRow,
                    baseStartColumn, baseEndColumn, select);
            return;
        }
        if (otherStartColumn > baseStartColumn) {
            updateCellRectangle(selectionModel, baseStartRow, baseEndRow,
                    baseStartColumn, Math.min(baseEndColumn, otherStartColumn - 1), select);
        }
        if (otherEndColumn < baseEndColumn) {
            updateCellRectangle(selectionModel, baseStartRow, baseEndRow,
                    Math.max(baseStartColumn, otherEndColumn + 1), baseEndColumn, select);
        }
        if (otherStartRow > baseStartRow) {
            updateCellRectangle(selectionModel, baseStartRow, Math.min(baseEndRow, otherStartRow - 1),
                    overlapStartColumn, overlapEndColumn, select);
        }
        if (otherEndRow < baseEndRow) {
            updateCellRectangle(selectionModel, Math.max(baseStartRow, otherEndRow + 1), baseEndRow,
                    overlapStartColumn, overlapEndColumn, select);
        }
    }

    private void updateCellRectangle(TableViewSelectionModel<S> selectionModel,
                                     int startRow, int endRow,
                                     int startColumn, int endColumn,
                                     boolean select) {
        for (int row = startRow; row <= endRow; row++) {
            for (int column = startColumn; column <= endColumn; column++) {
                if (column >= 0 && column < getColumns().size()) {
                    TableColumn<S, ?> tableColumn = getColumns().get(column);
                    if (select) {
                        selectionModel.select(row, tableColumn);
                    } else {
                        selectionModel.clearSelection(row, tableColumn);
                    }
                }
            }
        }
    }

    private void resetDragSelectedRange() {
        dragSelectedStartRow = -1;
        dragSelectedEndRow = -1;
        dragSelectedStartColumn = -1;
        dragSelectedEndColumn = -1;
    }

    public void copySelectionToClipboard() {
        copySelectionToClipboard(this);
    }

    static <T> void copySelectionToClipboard(TableView<T> table) {
        ObservableList<TablePosition> selectedCells = table.getSelectionModel().getSelectedCells();
        if (selectedCells.isEmpty()) return;

        if (selectedCells.size() > 5000) {
            // 大选区不构造/排序 TablePosition 列表，直接按选中行与列流式拼 TSV
            StringBuilder sb = new StringBuilder();
            ObservableList<Integer> rows = table.getSelectionModel().getSelectedIndices();
            int colCount = table.getVisibleLeafColumns().size();
            boolean firstRow = true;
            for (Integer rObj : rows) {
                int r = rObj;
                StringBuilder line = new StringBuilder();
                boolean any = false;
                for (int c = 0; c < colCount; c++) {
                    TableColumn<?, ?> colObj = table.getVisibleLeafColumns().get(c);
                    boolean selected = table.getSelectionModel().isSelected(r, (TableColumn) colObj)
                            || !table.getSelectionModel().isCellSelectionEnabled();
                    if (!selected) continue;
                    if (any) line.append('\t');
                    Object cell = ((TableColumn) table.getColumns().get(c)).getCellData(r);
                    if (cell != null) line.append(cell);
                    any = true;
                }
                if (any) {
                    if (!firstRow) sb.append('\n');
                    sb.append(line);
                    firstRow = false;
                }
            }
            ClipboardContent content = new ClipboardContent();
            content.putString(sb.toString());
            Clipboard.getSystemClipboard().setContent(content);
            return;
        }

        List<TablePosition> posList = new ArrayList<>(selectedCells);
        posList.sort(
                Comparator.comparingInt((TablePosition pos) -> pos.getRow())
                        .thenComparingInt(pos -> pos.getColumn())
        );

        StringBuilder sb = new StringBuilder();
        int prevRow = -1;

        for (int i = 0; i < posList.size(); i++) {
            TablePosition<?, ?> pos = posList.get(i);
            int row = pos.getRow();
            int col = pos.getColumn();

            Object cell = table.getColumns().get(col).getCellData(row);
            if (cell == null) cell = "";

            if (prevRow == row) {
                sb.append('\t');
            } else if (prevRow != -1) {
                sb.append('\n');
            }

            sb.append(cell.toString());
            prevRow = row;
        }

        ClipboardContent content = new ClipboardContent();
        content.putString(sb.toString());
        Clipboard.getSystemClipboard().setContent(content);
    }
}
