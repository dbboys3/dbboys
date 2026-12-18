package com.dbboys.ui.controller;

import com.dbboys.ui.component.CustomInfoCodeArea;
import com.dbboys.ui.component.CustomInfoStackPane;
import com.dbboys.ui.component.CustomLostFocusCommitTableCell;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.dialog.CustomWindowFrameUtil;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.Locale;

public class ResultSetColumnBuilder {
    private static final Logger log = LogManager.getLogger(ResultSetColumnBuilder.class);
    private static final String HEADER_KEY_BADGE = "resultset.header.keyBadge";
    private static final String HEADER_TOOLTIP = "resultset.header.tooltip";
    private static final String HEADER_NAME = "resultset.header.name";
    private static final String HEADER_TYPE = "resultset.header.type";
    private static final String HEADER_NAME_STYLE = "resultset-header-name";
    private static final String HEADER_TYPE_BADGE_STYLE = "resultset-header-type-badge";
    private static final String HEADER_PRI_BADGE_STYLE = "resultset-header-primary-badge";
    /** Matches CSS in cupertino-dark.css: unsaved UPDATE cells use same success green as INSERT. */
    private static final String CELL_PENDING_UPDATE_STYLE = "resultset-pending-update-cell";

    private static final String HEADER_ROWID_BADGE_STYLE = "resultset-header-rowid-badge";

    /** Column property keys: numeric type flags recorded at build time, reused by batch paste validation. */
    private static final String COL_INTEGRAL = "resultset.col.integral";
    private static final String COL_DECIMAL = "resultset.col.decimal";

    private final ResultSetTabController ctrl;

    public ResultSetColumnBuilder(ResultSetTabController ctrl) {
        this.ctrl = ctrl;
    }

    public void buildColumns(ResultSetMetaData metaData,
                             boolean allowEdit,
                             SimpleStringProperty sqlTransactionText,
                             ChoiceBox<?> commitmode) throws SQLException {
        ctrl.setEditCommitContext(sqlTransactionText, commitmode);
        ctrl.colList.clear();
        int columnCount = metaData.getColumnCount();
        double avgColWidth = (ctrl.resultSetTableView.getWidth() - 30) / columnCount;
        for (int j = 1; j <= columnCount; j++) {
            final int columnIndex = j;
            String rawTypeName = metaData.getColumnTypeName(j);
            String normalizedTypeName = rawTypeName == null ? "" : rawTypeName.trim();
            final String colTypeNameFinal = normalizedTypeName;
            final String headerTypeFinal = buildDisplayType(metaData, j, normalizedTypeName);
            final ResultSetFetchHelper.LobKind lobKind = ResultSetFetchHelper.lobKindOf(normalizedTypeName);
            if (lobKind != ResultSetFetchHelper.LobKind.NONE) {
                ctrl.lobColumnIndices.add(j);
            }
            String colName = metaData.getColumnLabel(j);
            if (colName == null || colName.isBlank()) {
                colName = metaData.getColumnName(j);
            }
            if (colName == null || colName.isBlank()) {
                colName = "COLUMN_" + j;
            }
            boolean rowIdColumn = isRowIdKey(colName);

            TableColumn<ObservableList<String>, Object> column = new TableColumn<>();
            if (isIntegralType(normalizedTypeName)) {
                column.setCellValueFactory(data -> Bindings.createObjectBinding(() ->
                        parseIntegralCell(data.getValue().get(columnIndex))));
            } else if (isDecimalType(normalizedTypeName)) {
                column.setCellValueFactory(data -> Bindings.createObjectBinding(() ->
                        parseDecimalCell(data.getValue().get(columnIndex))));
            } else {
                column.setCellValueFactory(data -> Bindings.createObjectBinding(() -> data.getValue().get(columnIndex)));
                column.setComparator((str1, str2) -> {
                    if (str1 == null && str2 == null) return 0;
                    if (str1 == null) return -1;
                    if (str2 == null) return 1;
                    return str1.toString().compareToIgnoreCase(str2.toString());
                });
            }

            column.setCellFactory(col -> new CustomLostFocusCommitTableCell<ObservableList<String>, Object>() {
                {
                    setOnMouseClicked(ev -> {
                        if (lobKind != ResultSetFetchHelper.LobKind.NONE && ev.getClickCount() == 1
                                && !isEmpty() && getItem() != null) {
                            if (lobKind == ResultSetFetchHelper.LobKind.BINARY) {
                                Platform.runLater(() -> buildBinaryLobPopup(columnIndex, colTypeNameFinal));
                            } else {
                                Platform.runLater(() -> buildLobPopup(columnIndex, colTypeNameFinal, sqlTransactionText, commitmode));
                            }
                            ev.consume();
                        }
                    });
                }

                @Override
                protected void updateItem(Object item, boolean empty) {
                    getStyleClass().remove(CELL_PENDING_UPDATE_STYLE);
                    super.updateItem(item, empty);
                    if (empty) {
                        return;
                    }
                    if (item == null) {
                        setText(ctrl.getNullLabel());
                        setTooltip(null);
                    } else if (lobKind != ResultSetFetchHelper.LobKind.NONE) {
                        // 大对象表格只显示前 100 个字符预览，点击单元格弹框查看全部/字节编码
                        setText(ResultSetFetchHelper.lobPreview(item.toString()));
                    } else {
                        setText(item.toString().replace("\n", "\u21B5"));
                        setTooltip(null);
                    }
                    if (getTableRow() != null && getTableRow().getItem() != null) {
                        ObservableList<String> dataRow = (ObservableList<String>) getTableRow().getItem();
                        if (ctrl.isPendingUpdatedDataCell(dataRow, columnIndex)) {
                            getStyleClass().add(CELL_PENDING_UPDATE_STYLE);
                        }
                    }
                }

                /** 字节型大对象弹框：hex 展示当前内容；可编辑结果集支持从文件加载字节后保存。 */
                private void buildBinaryLobPopup(int colIdx, String typeName) {
                    Stage lobDataPopupStage = new Stage();
                    lobDataPopupStage.setTitle(typeName.toUpperCase(Locale.ROOT));
                    CustomInfoCodeArea customInfoCodeArea = new CustomInfoCodeArea();
                    CustomInfoStackPane customInfoStackPane = new CustomInfoStackPane(customInfoCodeArea);
                    customInfoCodeArea.setWrapText(false);
                    customInfoCodeArea.setEditable(false);
                    customInfoStackPane.codeAreaSnapshotButton.setVisible(false);
                    VBox root = new VBox(customInfoStackPane);
                    VBox.setVgrow(customInfoStackPane, Priority.ALWAYS);
                    root.setPrefHeight(Double.MAX_VALUE);
                    ObservableList<String> row = getTableView().getItems().get(getIndex());
                    java.util.concurrent.atomic.AtomicReference<byte[]> fileBytes =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    if (ctrl.getResultSetEditAllowed()) {
                        Label fileStatus = new Label();
                        HBox.setHgrow(fileStatus, Priority.ALWAYS);
                        Button loadFileBtn = new Button();
                        loadFileBtn.textProperty().bind(I18n.bind("resultset.binary.load_file", "从文件加载..."));
                        Button saveBtn = new Button();
                        saveBtn.textProperty().bind(I18n.bind("common.save", "保存"));
                        saveBtn.getStyleClass().add("accent");
                        saveBtn.setDisable(true);
                        loadFileBtn.setOnAction(e -> {
                            FileChooser fileChooser = new FileChooser();
                            fileChooser.setTitle(I18n.t("resultset.binary.load_file", "从文件加载..."));
                            fileChooser.getExtensionFilters().add(
                                    new FileChooser.ExtensionFilter(
                                            I18n.t("genericstyled.filechooser.all_files", "所有文件"), "*.*"));
                            java.io.File file = fileChooser.showOpenDialog(lobDataPopupStage);
                            if (file == null) {
                                return;
                            }
                            try {
                                long size = java.nio.file.Files.size(file.toPath());
                                if (size > com.dbboys.infra.db.LobValueReader.POPUP_CONTENT_MAX) {
                                    AlertUtil.CustomAlert(I18n.t("common.error"),
                                            I18n.t("resultset.lob.file_too_large", "文件过大，超过 10MB 上限"));
                                    return;
                                }
                                fileBytes.set(java.nio.file.Files.readAllBytes(file.toPath()));
                                fileStatus.setText(I18n.t("resultset.binary.file_loaded", "已选择: %s (%d 字节)")
                                        .formatted(file.getName(), size));
                                saveBtn.setDisable(false);
                            } catch (Exception ex) {
                                log.error(ex.getMessage(), ex);
                                AlertUtil.CustomAlert(I18n.t("common.error"), ex.getMessage());
                            }
                        });
                        saveBtn.setOnAction(e -> {
                            try {
                                ctrl.applyBinaryCellEdit(colIdx, row, fileBytes.get());
                                lobDataPopupStage.close();
                            } catch (Exception ex) {
                                log.error(ex.getMessage(), ex);
                                AlertUtil.CustomAlert(I18n.t("common.error"), ex.getMessage());
                            }
                        });
                        HBox buttonBar = new HBox(8, fileStatus, loadFileBtn, saveBtn);
                        buttonBar.setAlignment(Pos.CENTER_LEFT);
                        root.getChildren().add(buttonBar);
                    }
                    CustomWindowFrameUtil.createModalPopup(
                            lobDataPopupStage,
                            lobDataPopupStage.titleProperty(),
                            root,
                            800,
                            400,
                            true
                    );
                    if (ctrl.hasPendingBinaryEdit(row, colIdx)) {
                        // 已有待保存的文件内容：显示行内标记，不回查覆盖
                        customInfoCodeArea.replaceText(getItem().toString());
                    } else if (LobCellLoader.canReload(ctrl)) {
                        // 行内只存预览字节：按主键/ROWID 回查全量后再显示 hex；从文件加载后不再覆盖
                        customInfoCodeArea.replaceText(I18n.t("resultset.lob.loading", "正在加载完整内容..."));
                        com.dbboys.app.AppExecutor.runAsync(() -> {
                            try {
                                byte[] full = LobCellLoader.loadBytes(ctrl, row, colIdx);
                                Platform.runLater(() -> {
                                    if (fileBytes.get() != null) {
                                        return;
                                    }
                                    customInfoCodeArea.replaceText(
                                            full == null ? ctrl.getNullLabel() : com.dbboys.infra.db.LobValueReader.toHexDump(full));
                                });
                            } catch (Exception ex) {
                                Platform.runLater(() -> {
                                    if (fileBytes.get() == null) {
                                        customInfoCodeArea.replaceText(
                                                I18n.t("resultset.lob.reload_failed", "加载失败: ") + ex.getMessage());
                                    }
                                });
                            }
                        });
                    } else {
                        byte[] bytes = ctrl.binaryLobCellBytes(row, colIdx);
                        String text = bytes == null ? getItem().toString() : com.dbboys.infra.db.LobValueReader.toHexDump(bytes);
                        if (bytes != null && bytes.length >= com.dbboys.infra.db.LobValueReader.BINARY_PREVIEW_BYTES) {
                            text += "\n" + I18n.t("resultset.lob.preview_only", "(仅预览，完整内容需结果集含主键或 ROWID)");
                        }
                        customInfoCodeArea.replaceText(text);
                    }
                    lobDataPopupStage.showAndWait();
                }

                private void buildLobPopup(int colIdx, String typeName,
                                           SimpleStringProperty txText, ChoiceBox<?> cm) {
                    Stage lobDataPopupStage = new Stage();
                    lobDataPopupStage.setTitle(typeName.toUpperCase(Locale.ROOT));
                    CustomInfoCodeArea customInfoCodeArea = new CustomInfoCodeArea();
                    CustomInfoStackPane customInfoStackPane = new CustomInfoStackPane(customInfoCodeArea);
                    customInfoCodeArea.setWrapText(false);
                    customInfoCodeArea.setEditable(ctrl.getResultSetEditAllowed());
                    customInfoStackPane.codeAreaSnapshotButton.setVisible(false);
                    Button saveBtn = new Button();
                    saveBtn.textProperty().bind(I18n.bind("common.save", "保存"));
                    saveBtn.getStyleClass().add("accent");
                    // 从文件加载后禁止回查填充覆盖文件内容
                    java.util.concurrent.atomic.AtomicBoolean contentFromFile =
                            new java.util.concurrent.atomic.AtomicBoolean();
                    VBox root = new VBox();
                    if (ctrl.getResultSetEditAllowed()) {
                        saveBtn.setOnAction(e -> {
                            try {
                                ObservableList<String> row = getTableView().getItems().get(getIndex());
                                String oldVal = row.get(colIdx);
                                ctrl.applyLocalCellEdit(colIdx, row, oldVal, customInfoCodeArea.getText());
                                lobDataPopupStage.close();
                            } catch (Exception ex) {
                                log.error(ex.getMessage(), ex);
                                AlertUtil.CustomAlert(I18n.t("common.error"), ex.getMessage());
                            }
                        });
                        saveBtn.setMaxWidth(Double.MAX_VALUE);
                    }
                    VBox.setVgrow(customInfoStackPane, Priority.ALWAYS);
                    root.getChildren().add(customInfoStackPane);
                    if (ctrl.getResultSetEditAllowed()) {
                        Button loadFileBtn = new Button();
                        loadFileBtn.textProperty().bind(I18n.bind("resultset.lob.load_file", "从文件加载..."));
                        loadFileBtn.setMaxWidth(Double.MAX_VALUE);
                        loadFileBtn.setOnAction(e -> {
                            FileChooser fileChooser = new FileChooser();
                            fileChooser.setTitle(I18n.t("resultset.lob.load_file", "从文件加载..."));
                            fileChooser.getExtensionFilters().add(
                                    new FileChooser.ExtensionFilter(
                                            I18n.t("genericstyled.filechooser.all_files", "所有文件"), "*.*"));
                            java.io.File file = fileChooser.showOpenDialog(lobDataPopupStage);
                            if (file == null) {
                                return;
                            }
                            try {
                                long size = java.nio.file.Files.size(file.toPath());
                                if (size > com.dbboys.infra.db.LobValueReader.POPUP_CONTENT_MAX) {
                                    AlertUtil.CustomAlert(I18n.t("common.error"),
                                            I18n.t("resultset.lob.file_too_large", "文件过大，超过 10MB 上限"));
                                    return;
                                }
                                String text = java.nio.file.Files.readString(
                                        file.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                                if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
                                    text = text.substring(1);
                                }
                                contentFromFile.set(true);
                                customInfoCodeArea.replaceText(text);
                                saveBtn.setDisable(false);
                            } catch (Exception ex) {
                                log.error(ex.getMessage(), ex);
                                AlertUtil.CustomAlert(I18n.t("common.error"), ex.getMessage());
                            }
                        });
                        HBox buttonBar = new HBox(8, loadFileBtn, saveBtn);
                        HBox.setHgrow(loadFileBtn, Priority.ALWAYS);
                        HBox.setHgrow(saveBtn, Priority.ALWAYS);
                        root.getChildren().add(buttonBar);
                    }
                    root.setPrefHeight(Double.MAX_VALUE);
                    CustomWindowFrameUtil.createModalPopup(
                            lobDataPopupStage,
                            lobDataPopupStage.titleProperty(),
                            root,
                            800,
                            400,
                            true
                    );
                    ObservableList<String> row = getTableView().getItems().get(getIndex());
                    if (LobCellLoader.canReload(ctrl) && !ctrl.isPendingUpdatedDataCell(row, colIdx)) {
                        // 行内只有预览：按主键/ROWID 回查全量；加载完成前禁用保存，防止把加载提示写回
                        saveBtn.setDisable(true);
                        customInfoCodeArea.replaceText(I18n.t("resultset.lob.loading", "正在加载完整内容..."));
                        com.dbboys.app.AppExecutor.runAsync(() -> {
                            try {
                                String content = LobCellLoader.loadText(ctrl, row, colIdx);
                                Platform.runLater(() -> {
                                    if (contentFromFile.get()) {
                                        return; // 用户已从文件加载，回查结果不再覆盖
                                    }
                                    customInfoCodeArea.replaceText(content == null ? "" : content);
                                    saveBtn.setDisable(false);
                                });
                            } catch (Exception ex) {
                                Platform.runLater(() -> {
                                    if (contentFromFile.get()) {
                                        return;
                                    }
                                    customInfoCodeArea.replaceText(
                                            I18n.t("resultset.lob.reload_failed", "加载失败: ") + ex.getMessage());
                                });
                            }
                        });
                    } else {
                        // 无行定位（无主键/ROWID）或该单元格有未保存编辑：显示行内容（预览或已编辑文本）
                        String cellText = getItem().toString();
                        if (!ctrl.isPendingUpdatedDataCell(row, colIdx)
                                && cellText.length() > ResultSetFetchHelper.LOB_PREVIEW_CHARS) {
                            cellText += "\n" + I18n.t("resultset.lob.preview_only", "(仅预览，完整内容需结果集含主键或 ROWID)");
                        }
                        customInfoCodeArea.replaceText(cellText);
                    }
                    lobDataPopupStage.showAndWait();
                }
            });

            column.setEditable(!rowIdColumn);
            if (allowEdit && !rowIdColumn && sqlTransactionText != null && commitmode != null) {
                bindEditableColumn(column, columnIndex, isIntegralType(normalizedTypeName), isDecimalType(normalizedTypeName));
            }
            ctrl.colList.add(column);

            VBox headerBox = buildColumnHeader(column, colName, headerTypeFinal);
            double preferredWidth = Math.max(
                    Math.max(colName.length() * 15.0, headerTypeFinal.length() * 7.0 + 28),
                    avgColWidth
            );
            column.setPrefWidth(preferredWidth);
            column.setReorderable(false);
            column.setGraphic(headerBox);
            column.getGraphic().addEventHandler(MouseEvent.MOUSE_CLICKED, event -> {
                ctrl.resultSetTableView.getSelectionModel().clearSelection();
                for (int rowIndex = 0; rowIndex < ctrl.resultRowCount(); rowIndex++) {
                    ctrl.resultSetTableView.getSelectionModel().select(rowIndex, column);
                }
                event.consume();
            });
        }
    }

    public void markColumnKey(int columnIndex, String keyText) {
        if (columnIndex < 0 || columnIndex + 1 >= ctrl.resultSetTableView.getColumns().size()) {
            return;
        }
        @SuppressWarnings("unchecked")
        TableColumn<ObservableList<String>, Object> column =
                (TableColumn<ObservableList<String>, Object>) ctrl.resultSetTableView.getColumns().get(columnIndex + 1);
        Object badgeValue = column.getProperties().get(HEADER_KEY_BADGE);
        if (badgeValue instanceof Label keyBadge) {
            keyBadge.setText(keyText);
            keyBadge.getStyleClass().removeAll(HEADER_PRI_BADGE_STYLE, HEADER_ROWID_BADGE_STYLE);
            keyBadge.getStyleClass().add(resolveKeyBadgeStyle(keyText));
            keyBadge.setManaged(true);
            keyBadge.setVisible(true);
        }
        if (isRowIdKey(keyText)) {
            column.setEditable(false);
            column.setOnEditCommit(null);
        }
        updateHeaderTooltip(column, keyText);
    }

    private VBox buildColumnHeader(TableColumn<ObservableList<String>, Object> column,
                                   String colName,
                                   String headerType) {
        Label nameLabel = new Label(colName);
        nameLabel.getStyleClass().add(HEADER_NAME_STYLE);
        nameLabel.setMaxWidth(Double.MAX_VALUE);
        nameLabel.setTextOverrun(OverrunStyle.ELLIPSIS);

        Label keyBadge = createBadge("", HEADER_PRI_BADGE_STYLE, false);
        Label typeBadge = createBadge(headerType, HEADER_TYPE_BADGE_STYLE, true);
        HBox metaRow = new HBox(4, keyBadge, typeBadge);
        metaRow.setAlignment(Pos.CENTER_LEFT);

        VBox headerBox = new VBox(2, nameLabel, metaRow);
        headerBox.setAlignment(Pos.CENTER_LEFT);
        headerBox.setFillWidth(true);
        headerBox.setMaxWidth(Double.MAX_VALUE);

        Tooltip tooltip = new Tooltip(buildHeaderTooltip(colName, headerType, null));
        tooltip.setShowDelay(Duration.millis(100));
        nameLabel.setTooltip(tooltip);
        keyBadge.setTooltip(tooltip);
        typeBadge.setTooltip(tooltip);
        Tooltip.install(headerBox, tooltip);

        column.getProperties().put(HEADER_KEY_BADGE, keyBadge);
        column.getProperties().put(HEADER_TOOLTIP, tooltip);
        column.getProperties().put(HEADER_NAME, colName);
        column.getProperties().put(HEADER_TYPE, headerType);
        return headerBox;
    }

    private Label createBadge(String text, String style, boolean visible) {
        Label badge = new Label(text);
        badge.getStyleClass().add(style);
        badge.setVisible(visible);
        badge.setManaged(visible);
        return badge;
    }

    private void updateHeaderTooltip(TableColumn<?, ?> column, String keyText) {
        Object tooltipValue = column.getProperties().get(HEADER_TOOLTIP);
        if (!(tooltipValue instanceof Tooltip tooltip)) {
            return;
        }
        String name = String.valueOf(column.getProperties().getOrDefault(HEADER_NAME, column.getText()));
        String type = String.valueOf(column.getProperties().getOrDefault(HEADER_TYPE, ""));
        tooltip.setText(buildHeaderTooltip(name, type, keyText));
    }

    private String buildHeaderTooltip(String colName, String headerType, String keyText) {
        if (keyText == null || keyText.isBlank()) {
            return colName + "\n" + headerType;
        }
        return colName + "\n" + keyText + "\n" + headerType;
    }

    private String resolveKeyBadgeStyle(String keyText) {
        return isRowIdKey(keyText) ? HEADER_ROWID_BADGE_STYLE : HEADER_PRI_BADGE_STYLE;
    }

    private boolean isRowIdKey(String keyText) {
        String trimmed = keyText == null ? "" : keyText.trim();
        return "ROWID".equalsIgnoreCase(trimmed)
                || "IFX_ROW_ID".equalsIgnoreCase(trimmed);
    }

    private boolean isIntegralType(String typeName) {
        String normalized = normalizeTypeName(typeName);
        return normalized.equals("int")
                || normalized.equals("integer")
                || normalized.equals("serial")
                || normalized.equals("smallint")
                || normalized.equals("bigint");
    }

    private boolean isDecimalType(String typeName) {
        String normalized = normalizeTypeName(typeName);
        return normalized.equals("float")
                || normalized.equals("decimal")
                || normalized.equals("numeric")
                || normalized.equals("number")
                || normalized.equals("double")
                || normalized.equals("real");
    }

    private String buildDisplayType(ResultSetMetaData metaData, int columnIndex, String typeName) throws SQLException {
        String normalized = normalizeTypeName(typeName);
        if (normalized.isEmpty()) {
            return "";
        }

        int precision = metaData.getPrecision(columnIndex);
        int scale = metaData.getScale(columnIndex);
        int displaySize = metaData.getColumnDisplaySize(columnIndex);

        if (normalized.equals("decimal") || normalized.equals("numeric") || normalized.equals("number")) {
            if (precision > 0 && scale > 0) {
                return typeName + "(" + precision + "," + scale + ")";
            }
            if (precision > 0) {
                return typeName + "(" + precision + ")";
            }
            return typeName;
        }

        if (normalized.matches(".*(char|varchar|nvarchar|nchar|binary|varbinary|raw).*")) {
            int size = precision > 0 ? precision : displaySize;
            if (size > 0) {
                return typeName + "(" + size + ")";
            }
        }

        if (normalized.startsWith("datetime")
                || normalized.startsWith("timestamp")
                || normalized.startsWith("date")
                || normalized.startsWith("time")) {
            return typeName;
        }

        return typeName;
    }

    private String normalizeTypeName(String typeName) {
        return typeName == null ? "" : typeName.trim().toLowerCase(Locale.ROOT);
    }

    /** Empty or blank strings (e.g. new insert row) must not go through parseInt — avoids binding errors. */
    private static Integer parseIntegralCell(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.trim();
        if (t.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Float parseDecimalCell(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.trim();
        if (t.isEmpty()) {
            return null;
        }
        try {
            return Float.parseFloat(t);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private void bindEditableColumn(TableColumn<ObservableList<String>, Object> column,
                                    int columnIndex,
                                    boolean integralColumn,
                                    boolean decimalColumn) {
        column.getProperties().put(COL_INTEGRAL, integralColumn);
        column.getProperties().put(COL_DECIMAL, decimalColumn);
        column.setOnEditCommit(event -> {
            ObservableList<String> row = event.getRowValue();
            String oldValue = row == null ? null : row.get(columnIndex);
            Object newValue = event.getNewValue();
            String colValue = newValue == null ? null : newValue.toString().replaceAll("\u21B5", "\n");
            if (!isValidNumericEdit(colValue, integralColumn, decimalColumn)) {
                ctrl.resultSetTableView.refresh();
                return;
            }
            ctrl.applyLocalCellEdit(columnIndex, row, oldValue, colValue);
        });
    }

    /** Paste-path numeric check: reads the type flags recorded by bindEditableColumn from the column itself. */
    boolean isValidNumericPasteValue(TableColumn<ObservableList<String>, Object> column, String value) {
        boolean integral = Boolean.TRUE.equals(column.getProperties().get(COL_INTEGRAL));
        boolean decimal = Boolean.TRUE.equals(column.getProperties().get(COL_DECIMAL));
        return isValidNumericEdit(value, integral, decimal);
    }

    private boolean isValidNumericEdit(String value, boolean integralColumn, boolean decimalColumn) {
        if (!integralColumn && !decimalColumn) {
            return true;
        }
        if (value == null || ctrl.getNullLabel().equals(value)) {
            return true;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        try {
            if (integralColumn) {
                new BigInteger(trimmed);
            } else {
                new BigDecimal(trimmed);
            }
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }
}
