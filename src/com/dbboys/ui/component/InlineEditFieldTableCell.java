package com.dbboys.ui.component;

import javafx.collections.FXCollections;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.TableCell;
import javafx.scene.control.TextField;

import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Inline editor for configuration tables whose row model is not an
 * {@code ObservableList<String>}. The editor control is always visible, so a
 * single click enters editing just like the connection-property editor.
 * Rows with options are rendered as the same editable mapping-type ComboBox
 * used by migration field mapping.
 */
public class InlineEditFieldTableCell<S> extends TableCell<S, Object> {
    private final Function<S, String> valueGetter;
    private final BiConsumer<S, String> valueSetter;
    private final Function<S, List<String>> optionsProvider;
    private final BiConsumer<S, String> commitHandler;
    private final TextField textField = new TextField();
    private final ComboBox<String> comboBox = new ComboBox<>();
    private S boundRow;
    private List<String> boundOptions = List.of();
    private TextField boundComboEditor;
    private boolean syncingModel;
    private String editStartValue = "";

    public InlineEditFieldTableCell(Function<S, String> valueGetter,
                                    BiConsumer<S, String> valueSetter) {
        this(valueGetter, valueSetter, row -> List.of(), null);
    }

    public InlineEditFieldTableCell(Function<S, String> valueGetter,
                                    BiConsumer<S, String> valueSetter,
                                    Function<S, List<String>> optionsProvider,
                                    BiConsumer<S, String> commitHandler) {
        this.valueGetter = valueGetter;
        this.valueSetter = valueSetter;
        this.optionsProvider = optionsProvider;
        this.commitHandler = commitHandler;

        textField.setMaxWidth(Double.MAX_VALUE);
        textField.textProperty().addListener((obs, oldValue, newValue) -> writeValue(newValue));
        textField.focusedProperty().addListener((obs, wasFocused, isFocused) -> {
            if (isFocused) {
                beginEditValue();
            } else {
                commitValue();
            }
        });
        textField.setOnAction(event -> commitValue());

        comboBox.setEditable(true);
        comboBox.setMaxWidth(Double.MAX_VALUE);
        comboBox.getStyleClass().add("mapping-type-combo");
        bindComboBoxEditor(comboBox.getEditor());
        comboBox.editorProperty().addListener((obs, oldEditor, newEditor) -> bindComboBoxEditor(newEditor));
        comboBox.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (newValue != null) {
                writeValue(newValue);
            }
        });
        comboBox.setOnShowing(event -> beginEditValue());
        comboBox.setOnHidden(event -> commitValue());
    }

    @Override
    public void startEdit() {
        // The inline editor is always visible; JavaFX edit mode is unnecessary.
    }

    @Override
    protected void updateItem(Object item, boolean empty) {
        super.updateItem(item, empty);
        S row = empty || getTableRow() == null ? null : getTableRow().getItem();
        if (row == null) {
            boundRow = null;
            setText("");
            setGraphic(null);
            return;
        }

        boolean rowChanged = row != boundRow;
        if (rowChanged) {
            boundRow = row;
            editStartValue = normalize(valueGetter.apply(row));
        }

        List<String> options = optionsProvider == null ? null : optionsProvider.apply(row);
        options = options == null ? List.of() : options;
        String modelValue = normalize(valueGetter.apply(row));
        syncingModel = true;
        try {
            if (!options.isEmpty()) {
                if (!options.equals(boundOptions)) {
                    boundOptions = List.copyOf(options);
                    comboBox.setItems(FXCollections.observableArrayList(boundOptions));
                }
                if (rowChanged || !Objects.equals(comboBoxEditorText(), modelValue)) {
                    setComboBoxValue(modelValue);
                }
                setText(null);
                setGraphic(comboBox);
            } else {
                if (rowChanged || !Objects.equals(textField.getText(), modelValue)) {
                    textField.setText(modelValue);
                }
                setText(null);
                setGraphic(textField);
            }
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        } finally {
            syncingModel = false;
        }
    }

    private void beginEditValue() {
        if (boundRow != null) {
            editStartValue = normalize(valueGetter.apply(boundRow));
        }
    }

    private void bindComboBoxEditor(TextField editor) {
        if (editor == null || editor == boundComboEditor) {
            return;
        }
        boundComboEditor = editor;
        editor.textProperty().addListener((obs, oldValue, newValue) -> writeValue(newValue));
        editor.focusedProperty().addListener((obs, wasFocused, isFocused) -> {
            if (isFocused) {
                beginEditValue();
            } else {
                commitValue();
            }
        });
        editor.setOnAction(event -> commitValue());
        if (boundRow != null) {
            syncingModel = true;
            try {
                editor.setText(normalize(valueGetter.apply(boundRow)));
            } finally {
                syncingModel = false;
            }
        }
    }

    private String comboBoxEditorText() {
        TextField editor = comboBox.getEditor();
        return editor == null ? normalize(comboBox.getValue()) : normalize(editor.getText());
    }

    private void setComboBoxValue(String value) {
        comboBox.setValue(value);
        TextField editor = comboBox.getEditor();
        if (editor != null) {
            editor.setText(value);
        }
    }

    private void writeValue(String value) {
        if (syncingModel || boundRow == null) {
            return;
        }
        valueSetter.accept(boundRow, normalize(value));
    }

    private void commitValue() {
        if (boundRow == null || commitHandler == null) {
            return;
        }
        String currentValue = normalize(valueGetter.apply(boundRow));
        if (!Objects.equals(editStartValue, currentValue)) {
            commitHandler.accept(boundRow, editStartValue);
        }
        editStartValue = normalize(valueGetter.apply(boundRow));
    }

    private static String normalize(String value) {
        return value == null ? "" : value;
    }
}
