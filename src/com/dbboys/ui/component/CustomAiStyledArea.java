package com.dbboys.ui.component;

import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.Region;

/**
 * 专用于 AI 对话消息展示的区域：
 * - 显示 Markdown 标题（#、## 等），但不自动编号、不自动加文件名标题
 * - 代码块宽度与本区域一致，不单独出现内部滚动条
 * - Markdown 解析与渲染统一走 CommonMark AST（见 MarkdownAstRenderer）
 */
public class CustomAiStyledArea extends CustomGenericStyledArea {
    private volatile boolean heightUpdateScheduled = false;

    public CustomAiStyledArea() {
        super(new java.io.File("ai-inline.md"));
        getStyleClass().add("CustomAiStyledArea");
        setEditable(false);
        setWrapText(true);
        getStyleClass().add("ai-styled-area");
        contextMenu.getItems().setAll(copyItem);
        setContextMenu(contextMenu);
        final javafx.scene.control.IndexRange[] rightClickSelection = {null};
        addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> {
            if (event.getButton() == javafx.scene.input.MouseButton.SECONDARY) {
                javafx.scene.control.IndexRange sel = getSelection();
                rightClickSelection[0] = sel != null && sel.getLength() > 0 ? sel : null;
            }
        });
        contextMenu.setOnHidden(event -> rightClickSelection[0] = null);
        addEventFilter(ContextMenuEvent.CONTEXT_MENU_REQUESTED, event -> {
            if (isEmbeddedContextMenuTarget(event.getTarget(), this)) {
                return;
            }
            if (getSelectedText().isEmpty() && rightClickSelection[0] != null) {
                selectRange(rightClickSelection[0].getStart(), rightClickSelection[0].getEnd());
            }
            if (getSelectedText().isEmpty()) {
                contextMenu.hide();
                event.consume();
            }
        });

        // 关键：高度随内容变化
        setMinHeight(Region.USE_PREF_SIZE);
        setPrefHeight(Region.USE_COMPUTED_SIZE);
        // 监听内容总高度估算，动态设置 prefHeight
        totalHeightEstimateProperty().addListener((obs, oldVal, newVal) -> scheduleHeightUpdate());

        // 关键：宽度变化会触发自动换行，高度需要二次刷新
        widthProperty().addListener((obs, oldVal, newVal) -> scheduleHeightUpdate());

        // 不在自身消费滚轮事件，将滚动转发给父容器（如外层 ScrollPane）
        addEventFilter(ScrollEvent.SCROLL, event -> {
            Parent parent = getParent();
            if (parent != null) {
                parent.fireEvent(event.copyFor(parent, parent));
            }
            event.consume();
        });
    }

    private void scheduleHeightUpdate() {
        if (heightUpdateScheduled) {
            return;
        }
        heightUpdateScheduled = true;
        Platform.runLater(() -> {
            try {
                Object est = totalHeightEstimateProperty().getValue();
                if (est instanceof Number n) {
                    setPrefHeight(n.doubleValue() + 10);
                }
            } finally {
                heightUpdateScheduled = false;
            }
        });
    }

    @Override
    protected MarkdownAstRenderer.Options markdownRenderOptions() {
        return new MarkdownAstRenderer.Options(false, false, 6);
    }

    @Override
    protected void onMarkdownRendered() {
        scheduleHeightUpdate();
    }

    @Override
    protected void bindCodeBlockWidth(CustomInfoCodeArea codeArea) {
        codeArea.prefWidthProperty().bind(widthProperty().subtract(22));
    }

    @Override
    protected void onImageLoaded() {
        scheduleHeightUpdate();
    }
}
