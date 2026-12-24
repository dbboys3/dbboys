package com.dbboys.ui.component;

import javafx.event.Event;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TablePosition;
import javafx.scene.control.TableView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;

public class CustomLostFocusCommitTableCell<S,T> extends CustomTableCell<S, T> {
    private CustomUserTextField hookedField;
    private int editRowIndex = -1;
    private TableColumn<S, T> editColumn;
    private String editInitialText;
    private boolean cancelling;
    private boolean committing;

    @Override
    public void commitEdit(T item) {
        commitOnceFromEditor();
    }

    @Override
    public void startEdit() {
        super.startEdit();
        if (!isEditing()) {
            return;
        }
        editRowIndex = getIndex();
        editColumn = getTableColumn();
        CustomUserTextField tf = getTextField();
        editInitialText = tf != null ? tf.getText() : null;

        // 每个 textField 实例只挂一次监听器，避免复用单元格时监听器叠加触发多次提交
        if (tf != null && tf != hookedField) {
            hookedField = tf;
            tf.focusedProperty().addListener((obs, oldFocus, newFocus) -> {
                if (!newFocus) {
                    commitOnceFromEditor();
                }
            });
            tf.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
                if (event.getCode() == KeyCode.ESCAPE) {
                    cancelling = true;
                    try {
                        cancelEdit();
                    } finally {
                        editRowIndex = -1;
                        editColumn = null;
                        editInitialText = null;
                        cancelling = false;
                    }
                    event.consume();
                }
            });
        }
    }

    /** 用 startEdit 时固定的行列位置提交一次；随后用取消态收尾编辑状态，避免重复触发提交事件。 */
    private void commitOnceFromEditor() {
        if (cancelling || committing) {
            return;
        }
        CustomUserTextField tf = getTextField();
        String text = tf != null ? tf.getText() : null;
        TableView<S> table = getTableView();
        TableColumn<S, T> col = editColumn != null ? editColumn : getTableColumn();
        int row = editRowIndex >= 0 ? editRowIndex : -1;
        if (row < 0 && isEditing()) {
            row = getIndex();
        }
        if (row < 0) {
            return;
        }

        committing = true;
        try {
            if (table != null && col != null && row < table.getItems().size() && text != null
                    && (editInitialText == null || !text.equals(editInitialText))) {
                TableColumn.CellEditEvent<S, T> event = new TableColumn.CellEditEvent<>(
                        table, new TablePosition<S, T>(table, row, col),
                        TableColumn.editCommitEvent(), (T) text
                );
                Event.fireEvent(col, event);
            }
            editRowIndex = -1;
            editColumn = null;
            editInitialText = null;
            if (isEditing()) {
                super.cancelEdit();
            }
        } finally {
            committing = false;
        }
    }
}
