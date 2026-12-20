package com.dbboys.ui.component;

import javafx.collections.ObservableList;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.TableCell;
import javafx.scene.control.TextField;

import java.util.List;
import java.util.function.Predicate;

public class InlineEditTextTableCell extends TableCell<ObservableList<String>, Object> {
    private final int valueIndex;
    private final Predicate<List<String>> editablePredicate;
    private final TextField textField = new TextField();
    private ObservableList<String> boundRow;
    private boolean syncingModel;

    public InlineEditTextTableCell(int valueIndex) {
        this(valueIndex, row -> true);
    }

    public InlineEditTextTableCell(int valueIndex, Predicate<List<String>> editablePredicate) {
        this.valueIndex = valueIndex;
        this.editablePredicate = editablePredicate;
        textField.setMaxWidth(Double.MAX_VALUE);
        textField.textProperty().addListener((obs, oldValue, newValue) -> {
            if (syncingModel || boundRow == null) {
                return;
            }
            InlineTableEditSupport.writeFieldText(boundRow, valueIndex, newValue);
        });
    }

    @Override
    public void startEdit() {
    }

    @Override
    protected void updateItem(Object item, boolean empty) {
        super.updateItem(item, empty);
        ObservableList<String> row = empty || getTableRow() == null ? null : getTableRow().getItem();
        ObservableList<String> previousRow = boundRow;
        syncingModel = true;
        try {
            if (row == null || !editablePredicate.test(row)) {
                boundRow = null;
                textField.setText("");
                setGraphic(null);
                setText(InlineTableEditSupport.readFieldText(row, valueIndex));
                setContentDisplay(ContentDisplay.TEXT_ONLY);
            } else {
                String modelText = InlineTableEditSupport.readFieldText(row, valueIndex);
                String currentText = textField.getText();
                if ((currentText == null || !currentText.equals(modelText))
                        && (!textField.isFocused() || previousRow != row)) {
                    textField.setText(modelText);
                }
                boundRow = row;
                setText(null);
                setGraphic(textField);
                setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            }
        } finally {
            syncingModel = false;
        }
    }
}
