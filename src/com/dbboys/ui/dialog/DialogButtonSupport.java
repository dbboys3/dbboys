package com.dbboys.ui.dialog;

import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;

import java.util.List;

/**
 * 统一所有弹窗 ButtonBar 的最小按钮宽度与动作按钮样式类。
 * 组内等宽与长文案自适应由 ButtonBar 原生负责，不写死像素宽，避免高 DPI 或长文案下截断。
 */
public final class DialogButtonSupport {
    public static final double MIN_BUTTON_WIDTH = 84;
    public static final String ACTION_STYLE_CLASS = "dialog-action-button";

    private static final String ATTACHED_KEY = "dialogButtonSupport.attached";

    private DialogButtonSupport() {
    }

    public static void applyTo(Node root) {
        if (root == null) {
            return;
        }
        applyNow(root);
        Platform.runLater(() -> applyNow(root));
    }

    private static void applyNow(Node root) {
        for (Node node : root.lookupAll(".button-bar")) {
            if (node instanceof ButtonBar bar) {
                applyToButtonBar(bar);
            }
        }
    }

    public static void applyToButtonBar(ButtonBar bar) {
        if (bar == null) {
            return;
        }
        bar.setButtonMinWidth(MIN_BUTTON_WIDTH);
        tagButtons(bar.getButtons());
        if (!bar.getProperties().containsKey(ATTACHED_KEY)) {
            bar.getProperties().put(ATTACHED_KEY, Boolean.TRUE);
            bar.getButtons().addListener((ListChangeListener<Node>) change -> {
                bar.setButtonMinWidth(MIN_BUTTON_WIDTH);
                tagButtons(bar.getButtons());
            });
        }
    }

    private static void tagButtons(List<? extends Node> nodes) {
        for (Node node : nodes) {
            if (node instanceof Button b
                    && !b.getStyleClass().contains("small")
                    && !b.getStyleClass().contains("custom-button")
                    && !b.getStyleClass().contains("details-button")
                    && !b.getStyleClass().contains(ACTION_STYLE_CLASS)) {
                b.getStyleClass().add(ACTION_STYLE_CLASS);
            }
        }
    }
}
