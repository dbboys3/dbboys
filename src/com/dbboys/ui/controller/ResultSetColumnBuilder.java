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
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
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

    private enum LobViewMode {
        TEXT, BYTES, IMAGE
    }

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
                        if (lobKind != ResultSetFetchHelper.LobKind.NONE
                                && ev.getButton() == MouseButton.PRIMARY
                                && ev.getClickCount() == 1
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
                        setText(null);
                        setGraphic(null);
                        return;
                    }
                    if (item == null) {
                        setGraphic(null);
                        setText(ctrl.getNullLabel());
                        setTooltip(null);
                    } else if (lobKind != ResultSetFetchHelper.LobKind.NONE) {
                        setGraphic(null);
                        setText(ResultSetFetchHelper.lobPreview(
                                item.toString(), lobKind));
                    } else {
                        setGraphic(null);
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

                /** 字节型大对象弹框：支持文字、hex 字节和图片预览；可编辑结果集支持从文件加载字节后保存。 */
                private void buildBinaryLobPopup(int colIdx, String typeName) {
                    boolean byteLob = "BYTE".equalsIgnoreCase(
                            typeName == null ? "" : typeName.trim());
                    Stage lobDataPopupStage = new Stage();
                    lobDataPopupStage.setTitle(typeName.toUpperCase(Locale.ROOT));
                    CustomInfoCodeArea customInfoCodeArea = new CustomInfoCodeArea();
                    CustomInfoStackPane customInfoStackPane = new CustomInfoStackPane(customInfoCodeArea);
                    customInfoCodeArea.setWrapText(false);
                    customInfoCodeArea.setEditable(false);
                    customInfoStackPane.codeAreaSnapshotButton.setVisible(false);

                    ImageView imageView = new ImageView();
                    imageView.setPreserveRatio(true);
                    imageView.setSmooth(true);
                    StackPane imagePane = new StackPane(imageView);
                    imagePane.setAlignment(Pos.CENTER);
                    imagePane.setVisible(false);
                    imagePane.setManaged(false);

                    StackPane contentHost = new StackPane(customInfoStackPane, imagePane);
                    contentHost.setMaxHeight(Double.MAX_VALUE);
                    VBox root = new VBox(contentHost);
                    VBox.setVgrow(contentHost, Priority.ALWAYS);
                    root.setPrefHeight(Double.MAX_VALUE);
                    ObservableList<String> row = getTableView().getItems().get(getIndex());
                    java.util.concurrent.atomic.AtomicReference<LobViewMode> viewMode =
                            new java.util.concurrent.atomic.AtomicReference<>(
                                    LobViewMode.BYTES);
                    java.util.concurrent.atomic.AtomicReference<byte[]> displayedBytes =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    java.util.concurrent.atomic.AtomicReference<byte[]> pendingFileBytes =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    java.util.concurrent.atomic.AtomicBoolean previewOnly =
                            new java.util.concurrent.atomic.AtomicBoolean();
                    java.util.concurrent.atomic.AtomicReference<Runnable> renderCurrent =
                            new java.util.concurrent.atomic.AtomicReference<>();

                    Button textModeButton = createLobButton(
                            "resultset.binary.mode_text", "文字");
                    Button bytesModeButton = createLobButton(
                            "resultset.binary.mode_bytes", "字节");
                    Button imageModeButton = createLobButton(
                            "resultset.binary.mode_image", "图片");
                    renderCurrent.set(() -> renderLobContent(
                            customInfoCodeArea,
                            customInfoStackPane,
                            imagePane,
                            imageView,
                            displayedBytes.get(),
                            viewMode.get(),
                            previewOnly.get(),
                            ctrl.getNullLabel()));
                    textModeButton.setOnAction(e -> {
                        viewMode.set(LobViewMode.TEXT);
                        renderCurrent.get().run();
                    });
                    bytesModeButton.setOnAction(e -> {
                        viewMode.set(LobViewMode.BYTES);
                        renderCurrent.get().run();
                    });
                    imageModeButton.setOnAction(e -> {
                        viewMode.set(LobViewMode.IMAGE);
                        renderCurrent.get().run();
                    });

                    Label fileStatus = new Label();
                    Button loadFileBtn = createLobButton(
                            "resultset.binary.load_file", "从文件加载...");
                    Button saveBtn = createLobButton(
                            "common.save", "保存");
                    Button exportBtn = createLobButton(
                            "resultset.lob.export", "导出");
                    loadFileBtn.setDisable(!ctrl.getResultSetEditAllowed());
                    saveBtn.setDisable(true);
                    exportBtn.setDisable(true);
                    saveBtn.getStyleClass().add("save-hover-accent");
                    Region spacer = new Region();
                    HBox.setHgrow(spacer, Priority.ALWAYS);
                    HBox footerBar = new HBox(8,
                            loadFileBtn, fileStatus, spacer,
                            saveBtn, textModeButton, bytesModeButton,
                            imageModeButton, exportBtn);
                    footerBar.setAlignment(Pos.CENTER_LEFT);
                    footerBar.setPadding(new Insets(8, 0, 0, 0));
                    loadFileBtn.setOnAction(e -> {
                        FileChooser fileChooser = new FileChooser();
                        fileChooser.setTitle(I18n.t(
                                "resultset.binary.load_file", "从文件加载..."));
                        fileChooser.getExtensionFilters().add(
                                new FileChooser.ExtensionFilter(
                                        I18n.t("genericstyled.filechooser.all_files",
                                                "所有文件"), "*.*"));
                        java.io.File file = fileChooser.showOpenDialog(lobDataPopupStage);
                        if (file == null) {
                            return;
                        }
                        try {
                            long size = java.nio.file.Files.size(file.toPath());
                            if (size > com.dbboys.infra.db.LobValueReader.POPUP_CONTENT_MAX) {
                                AlertUtil.CustomAlert(I18n.t("common.error"),
                                        I18n.t("resultset.lob.file_too_large",
                                                "文件过大，超过 10MB 上限"));
                                return;
                            }
                            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
                            pendingFileBytes.set(bytes);
                            displayedBytes.set(bytes);
                            previewOnly.set(false);
                            viewMode.set(defaultBinaryViewMode(
                                    bytes, false, byteLob));
                            setLobModeButtonsDisabled(false,
                                    textModeButton, bytesModeButton, imageModeButton);
                            exportBtn.setDisable(false);
                            fileStatus.setText(I18n.t(
                                            "resultset.binary.file_loaded",
                                            "已选择: %s (%d 字节)")
                                    .formatted(file.getName(), size));
                            saveBtn.setDisable(false);
                            renderCurrent.get().run();
                        } catch (Exception ex) {
                            log.error(ex.getMessage(), ex);
                            AlertUtil.CustomAlert(I18n.t("common.error"), ex.getMessage());
                        }
                    });
                    saveBtn.setOnAction(e -> {
                        try {
                            ctrl.applyBinaryCellEdit(colIdx, row,
                                    pendingFileBytes.get());
                            lobDataPopupStage.close();
                        } catch (Exception ex) {
                            log.error(ex.getMessage(), ex);
                            AlertUtil.CustomAlert(I18n.t("common.error"), ex.getMessage());
                        }
                    });
                    exportBtn.setOnAction(e -> {
                        if (previewOnly.get()) {
                            AlertUtil.CustomAlert(I18n.t("common.error"),
                                    I18n.t("resultset.lob.export_preview_only",
                                            "当前仅有预览内容，无法导出完整文件"));
                            return;
                        }
                        exportLobFile(lobDataPopupStage, typeName,
                                displayedBytes.get(), true, fileStatus);
                    });
                    root.getChildren().add(footerBar);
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
                        byte[] pending = ctrl.pendingBinaryEdit(row, colIdx);
                        if (pending != null) {
                            displayedBytes.set(pending);
                            viewMode.set(defaultBinaryViewMode(
                                    pending, false, byteLob));
                            exportBtn.setDisable(false);
                            renderCurrent.get().run();
                        } else {
                            customInfoCodeArea.replaceText(getItem().toString());
                        }
                    } else if (LobCellLoader.canReload(ctrl)) {
                        // 行内只存预览字节：按主键/ROWID 回查全量后再显示 hex；从文件加载后不再覆盖
                        setLobModeButtonsDisabled(true,
                                textModeButton, bytesModeButton, imageModeButton);
                        customInfoCodeArea.replaceText(I18n.t("resultset.lob.loading", "正在加载完整内容..."));
                        com.dbboys.app.AppExecutor.runAsync(() -> {
                            try {
                                byte[] full = LobCellLoader.loadBytes(ctrl, row, colIdx);
                                Platform.runLater(() -> {
                                    if (pendingFileBytes.get() != null) {
                                        return;
                                    }
                                    displayedBytes.set(full);
                                    previewOnly.set(false);
                                    viewMode.set(defaultBinaryViewMode(
                                            full, false, byteLob));
                                    exportBtn.setDisable(full == null);
                                    setLobModeButtonsDisabled(false,
                                            textModeButton, bytesModeButton, imageModeButton);
                                    renderCurrent.get().run();
                                });
                            } catch (Exception ex) {
                                Platform.runLater(() -> {
                                    if (pendingFileBytes.get() != null) {
                                        return;
                                    }
                                    byte[] preview = ctrl.binaryLobCellBytes(row, colIdx);
                                    if (preview != null) {
                                        displayedBytes.set(preview);
                                        previewOnly.set(true);
                                        viewMode.set(LobViewMode.BYTES);
                                        exportBtn.setDisable(false);
                                        setLobModeButtonsDisabled(false,
                                                textModeButton, bytesModeButton, imageModeButton);
                                        renderCurrent.get().run();
                                    } else {
                                        customInfoCodeArea.replaceText(I18n.t(
                                                        "resultset.lob.reload_failed",
                                                        "加载失败: ")
                                                + ex.getMessage());
                                    }
                                });
                            }
                        });
                    } else {
                        byte[] bytes = ctrl.binaryLobCellBytes(row, colIdx);
                        displayedBytes.set(bytes);
                        previewOnly.set(bytes != null && bytes.length
                                >= com.dbboys.infra.db.LobValueReader.BINARY_PREVIEW_BYTES);
                        viewMode.set(defaultBinaryViewMode(
                                bytes, previewOnly.get(), byteLob));
                        exportBtn.setDisable(bytes == null);
                        renderCurrent.get().run();
                    }
                    lobDataPopupStage.showAndWait();
                }

                private static Button createLobButton(
                        String i18nKey, String defaultText) {
                    Button button = new Button();
                    button.textProperty().bind(I18n.bind(i18nKey, defaultText));
                    button.getStyleClass().add("custom-button-with-radius");
                    button.setAlignment(Pos.CENTER);
                    button.setFocusTraversable(false);
                    return button;
                }

                private static void setLobModeButtonsDisabled(
                        boolean disabled, Button... buttons) {
                    for (Button button : buttons) {
                        button.setDisable(disabled);
                    }
                }

                private static void renderLobContent(
                        CustomInfoCodeArea codeArea,
                        CustomInfoStackPane codePane,
                        StackPane imagePane,
                        ImageView imageView,
                        byte[] bytes,
                        LobViewMode mode,
                        boolean previewOnly,
                        String nullLabel) {
                    if (bytes == null) {
                        showLobText(codePane, imagePane, imageView, codeArea,
                                nullLabel == null ? "" : nullLabel);
                        return;
                    }
                    if (mode == LobViewMode.IMAGE) {
                        if (previewOnly) {
                            showLobText(codePane, imagePane, imageView, codeArea,
                                    I18n.t("resultset.binary.image_preview_unavailable",
                                            "仅加载了前 100 字节，无法预览图片"));
                            return;
                        }
                        try {
                            Image image = previewableImage(bytes);
                            if (image == null) {
                                throw new IllegalArgumentException(
                                        "Unsupported image data");
                            }
                            double scale = Math.min(1.0, Math.min(
                                    740.0 / image.getWidth(),
                                    320.0 / image.getHeight()));
                            imageView.setImage(image);
                            imageView.setFitWidth(
                                    Math.max(1.0, image.getWidth() * scale));
                            imageView.setFitHeight(
                                    Math.max(1.0, image.getHeight() * scale));
                            codePane.setVisible(false);
                            codePane.setManaged(false);
                            imagePane.setVisible(true);
                            imagePane.setManaged(true);
                            return;
                        } catch (RuntimeException ex) {
                            showLobText(codePane, imagePane, imageView, codeArea,
                                    I18n.t("resultset.binary.image_unavailable",
                                            "当前二进制内容不是可预览的图片"));
                            return;
                        }
                    }
                    String text = mode == LobViewMode.TEXT
                            ? new String(bytes, StandardCharsets.UTF_8)
                            : com.dbboys.infra.db.LobValueReader.toHexDump(bytes);
                    if (previewOnly) {
                        text += "\n" + I18n.t(
                                "resultset.lob.preview_only",
                                "(仅预览，完整内容需结果集含主键或 ROWID)");
                    }
                    showLobText(codePane, imagePane, imageView, codeArea, text);
                }

                private static LobViewMode defaultBinaryViewMode(
                        byte[] bytes, boolean previewOnly, boolean byteLob) {
                    if (byteLob) {
                        return LobViewMode.TEXT;
                    }
                    return !previewOnly && previewableImage(bytes) != null
                            ? LobViewMode.IMAGE : LobViewMode.BYTES;
                }

                private static Image previewableImage(byte[] bytes) {
                    if (bytes == null || bytes.length == 0) {
                        return null;
                    }
                    try {
                        Image image = new Image(
                                new ByteArrayInputStream(bytes),
                                0, 0, true, true);
                        return image.isError() || image.getWidth() <= 0
                                || image.getHeight() <= 0 ? null : image;
                    } catch (RuntimeException ex) {
                        return null;
                    }
                }

                private static void exportLobFile(
                        Stage owner,
                        String typeName,
                        byte[] bytes,
                        boolean binary,
                        Label fileStatus) {
                    if (bytes == null) {
                        AlertUtil.CustomAlert(I18n.t("common.error"),
                                I18n.t("resultset.lob.export_empty",
                                        "当前没有可导出的内容"));
                        return;
                    }
                    FileChooser fileChooser = new FileChooser();
                    fileChooser.setTitle(I18n.t(
                            "resultset.lob.export", "导出"));
                    String baseName = typeName == null || typeName.isBlank()
                            ? "lob_export"
                            : typeName.trim().toLowerCase(Locale.ROOT)
                                    .replaceAll("[^a-z0-9_$.-]", "_");
                    fileChooser.setInitialFileName(
                            baseName + (binary ? ".bin" : ".txt"));
                    fileChooser.getExtensionFilters().add(
                            new FileChooser.ExtensionFilter(
                                    I18n.t("genericstyled.filechooser.all_files",
                                            "所有文件"), "*.*"));
                    java.io.File file = fileChooser.showSaveDialog(owner);
                    if (file == null) {
                        return;
                    }
                    try {
                        java.nio.file.Files.write(file.toPath(), bytes);
                        fileStatus.setText(I18n.t(
                                        "resultset.lob.exported",
                                        "已导出: %s")
                                .formatted(file.getName()));
                    } catch (Exception ex) {
                        log.error(ex.getMessage(), ex);
                        AlertUtil.CustomAlert(I18n.t("common.error"), ex.getMessage());
                    }
                }

                private static void showLobText(
                        CustomInfoStackPane codePane,
                        StackPane imagePane,
                        ImageView imageView,
                        CustomInfoCodeArea codeArea,
                        String text) {
                    imagePane.setVisible(false);
                    imagePane.setManaged(false);
                    imageView.setImage(null);
                    codePane.setVisible(true);
                    codePane.setManaged(true);
                    codeArea.replaceText(text == null ? "" : text);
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
                    saveBtn.getStyleClass().addAll(
                            "custom-button-with-radius", "save-hover-accent");
                    saveBtn.setAlignment(Pos.CENTER);
                    // 从文件加载后禁止回查填充覆盖文件内容
                    java.util.concurrent.atomic.AtomicBoolean contentFromFile =
                            new java.util.concurrent.atomic.AtomicBoolean();
                    ImageView imageView = new ImageView();
                    imageView.setPreserveRatio(true);
                    imageView.setSmooth(true);
                    StackPane imagePane = new StackPane(imageView);
                    imagePane.setAlignment(Pos.CENTER);
                    imagePane.setVisible(false);
                    imagePane.setManaged(false);
                    StackPane contentHost = new StackPane(
                            customInfoStackPane, imagePane);
                    VBox root = new VBox(contentHost);
                    VBox.setVgrow(contentHost, Priority.ALWAYS);
                    java.util.concurrent.atomic.AtomicReference<LobViewMode> viewMode =
                            new java.util.concurrent.atomic.AtomicReference<>(
                                    LobViewMode.TEXT);
                    java.util.concurrent.atomic.AtomicReference<String> textContent =
                            new java.util.concurrent.atomic.AtomicReference<>("");
                    java.util.concurrent.atomic.AtomicReference<byte[]> displayedBytes =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    java.util.concurrent.atomic.AtomicBoolean previewOnly =
                            new java.util.concurrent.atomic.AtomicBoolean();
                    java.util.concurrent.atomic.AtomicReference<Runnable> renderCurrent =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    Button loadFileBtn = createLobButton(
                            "resultset.lob.load_file", "从文件加载...");
                    Button textModeButton = createLobButton(
                            "resultset.binary.mode_text", "文字");
                    Button bytesModeButton = createLobButton(
                            "resultset.binary.mode_bytes", "字节");
                    Button imageModeButton = createLobButton(
                            "resultset.binary.mode_image", "图片");
                    Button exportBtn = createLobButton(
                            "resultset.lob.export", "导出");
                    renderCurrent.set(() -> renderLobContent(
                            customInfoCodeArea,
                            customInfoStackPane,
                            imagePane,
                            imageView,
                            displayedBytes.get(),
                            viewMode.get(),
                            previewOnly.get(),
                            ctrl.getNullLabel()));
                    Runnable syncTextContent = () -> {
                        if (viewMode.get() == LobViewMode.TEXT
                                && customInfoCodeArea.isEditable()) {
                            textContent.set(customInfoCodeArea.getText());
                            displayedBytes.set(textContent.get().getBytes(
                                    StandardCharsets.UTF_8));
                        }
                    };
                    textModeButton.setOnAction(e -> {
                        viewMode.set(LobViewMode.TEXT);
                        customInfoCodeArea.setEditable(
                                ctrl.getResultSetEditAllowed());
                        renderCurrent.get().run();
                    });
                    bytesModeButton.setOnAction(e -> {
                        syncTextContent.run();
                        viewMode.set(LobViewMode.BYTES);
                        customInfoCodeArea.setEditable(false);
                        renderCurrent.get().run();
                    });
                    imageModeButton.setOnAction(e -> {
                        syncTextContent.run();
                        viewMode.set(LobViewMode.IMAGE);
                        customInfoCodeArea.setEditable(false);
                        renderCurrent.get().run();
                    });

                    loadFileBtn.setDisable(!ctrl.getResultSetEditAllowed());
                    saveBtn.setDisable(true);
                    exportBtn.setDisable(true);
                    Label fileStatus = new Label();
                    Region spacer = new Region();
                    HBox.setHgrow(spacer, Priority.ALWAYS);
                    HBox footerBar = new HBox(8,
                            loadFileBtn, fileStatus, spacer,
                            saveBtn, textModeButton, bytesModeButton,
                            imageModeButton, exportBtn);
                    footerBar.setAlignment(Pos.CENTER_LEFT);
                    footerBar.setPadding(new Insets(8, 0, 0, 0));
                    loadFileBtn.setOnAction(e -> {
                        FileChooser fileChooser = new FileChooser();
                        fileChooser.setTitle(I18n.t(
                                "resultset.lob.load_file", "从文件加载..."));
                        fileChooser.getExtensionFilters().add(
                                new FileChooser.ExtensionFilter(
                                        I18n.t("genericstyled.filechooser.all_files",
                                                "所有文件"), "*.*"));
                        java.io.File file = fileChooser.showOpenDialog(lobDataPopupStage);
                        if (file == null) {
                            return;
                        }
                        try {
                            long size = java.nio.file.Files.size(file.toPath());
                            if (size > com.dbboys.infra.db.LobValueReader.POPUP_CONTENT_MAX) {
                                AlertUtil.CustomAlert(I18n.t("common.error"),
                                        I18n.t("resultset.lob.file_too_large",
                                                "文件过大，超过 10MB 上限"));
                                return;
                            }
                            String text = java.nio.file.Files.readString(
                                    file.toPath(), StandardCharsets.UTF_8);
                            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
                                text = text.substring(1);
                            }
                            contentFromFile.set(true);
                            textContent.set(text);
                            displayedBytes.set(text.getBytes(StandardCharsets.UTF_8));
                            previewOnly.set(false);
                            viewMode.set(LobViewMode.TEXT);
                            customInfoCodeArea.setEditable(
                                    ctrl.getResultSetEditAllowed());
                            setLobModeButtonsDisabled(false,
                                    textModeButton, bytesModeButton, imageModeButton);
                            exportBtn.setDisable(false);
                            saveBtn.setDisable(false);
                            fileStatus.setText(I18n.t(
                                            "resultset.binary.file_loaded",
                                            "已选择: %s (%d 字节)")
                                    .formatted(file.getName(), size));
                            renderCurrent.get().run();
                        } catch (Exception ex) {
                            log.error(ex.getMessage(), ex);
                            AlertUtil.CustomAlert(I18n.t("common.error"), ex.getMessage());
                        }
                    });
                    saveBtn.setOnAction(e -> {
                        if (!ctrl.getResultSetEditAllowed()) {
                            return;
                        }
                        syncTextContent.run();
                        try {
                            ObservableList<String> row =
                                    getTableView().getItems().get(getIndex());
                            String oldVal = row.get(colIdx);
                            ctrl.applyLocalCellEdit(colIdx, row, oldVal,
                                    textContent.get());
                            lobDataPopupStage.close();
                        } catch (Exception ex) {
                            log.error(ex.getMessage(), ex);
                            AlertUtil.CustomAlert(I18n.t("common.error"), ex.getMessage());
                        }
                    });
                    exportBtn.setOnAction(e -> {
                        syncTextContent.run();
                        if (previewOnly.get()) {
                            AlertUtil.CustomAlert(I18n.t("common.error"),
                                    I18n.t("resultset.lob.export_preview_only",
                                            "当前仅有预览内容，无法导出完整文件"));
                            return;
                        }
                        byte[] exportBytes = textContent.get().getBytes(
                                StandardCharsets.UTF_8);
                        exportLobFile(lobDataPopupStage, typeName,
                                exportBytes, false, fileStatus);
                    });
                    root.getChildren().add(footerBar);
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
                        exportBtn.setDisable(true);
                        setLobModeButtonsDisabled(true,
                                textModeButton, bytesModeButton, imageModeButton);
                        customInfoCodeArea.replaceText(I18n.t("resultset.lob.loading", "正在加载完整内容..."));
                        com.dbboys.app.AppExecutor.runAsync(() -> {
                            try {
                                String content = LobCellLoader.loadText(ctrl, row, colIdx);
                                Platform.runLater(() -> {
                                    if (contentFromFile.get()) {
                                        return; // 用户已从文件加载，回查结果不再覆盖
                                    }
                                    String text = content == null ? "" : content;
                                    textContent.set(text);
                                    displayedBytes.set(text.getBytes(StandardCharsets.UTF_8));
                                    previewOnly.set(false);
                                    viewMode.set(LobViewMode.TEXT);
                                    customInfoCodeArea.setEditable(
                                            ctrl.getResultSetEditAllowed());
                                    setLobModeButtonsDisabled(false,
                                            textModeButton, bytesModeButton, imageModeButton);
                                    exportBtn.setDisable(false);
                                    saveBtn.setDisable(!ctrl.getResultSetEditAllowed());
                                    renderCurrent.get().run();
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
                        previewOnly.set(!ctrl.isPendingUpdatedDataCell(row, colIdx)
                                && cellText.length()
                                > ResultSetFetchHelper.LOB_PREVIEW_CHARS);
                        String truncationHint =
                                ResultSetFetchHelper.lobTruncationHint(
                                        ResultSetFetchHelper.LobKind.CHAR);
                        if (!ctrl.isPendingUpdatedDataCell(row, colIdx)
                                && cellText.endsWith(truncationHint)) {
                            cellText = cellText.substring(
                                    0, cellText.length() - truncationHint.length());
                        }
                        textContent.set(cellText);
                        displayedBytes.set(cellText.getBytes(StandardCharsets.UTF_8));
                        viewMode.set(LobViewMode.TEXT);
                        exportBtn.setDisable(false);
                        saveBtn.setDisable(!ctrl.getResultSetEditAllowed());
                        setLobModeButtonsDisabled(false,
                                textModeButton, bytesModeButton, imageModeButton);
                        renderCurrent.get().run();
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
