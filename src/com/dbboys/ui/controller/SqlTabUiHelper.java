package com.dbboys.ui.controller;

import com.dbboys.app.AppState;
import com.dbboys.ui.component.*;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.fxml.FXMLLoader;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.util.Duration;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;

public class SqlTabUiHelper {
    private static final Logger log = LogManager.getLogger(SqlTabUiHelper.class);
    /** Same slot as {@link com.dbboys.ui.component.CustomTreeCell} connect icons — stable toolbar alignment. */
    private static final double SQL_HEADER_ICON_SLOT = IconFactory.DATABASE_ICON_SLOT_SIZE;
    private static final String SQL_HEADER_ICON_STYLE = "sql-header-icon";
    private static final String ICON_BUTTON_DEFAULT_STYLE = "icon-button-default";
    private static final String ICON_WARN_STYLE = "icon-warn";
    static final String SQL_HEADER_ICON_CONNECTED_STYLE = "sql-header-icon-connected";
    static final String SQL_HEADER_ICON_DISCONNECTED_STYLE = "sql-header-icon-disconnected";

    private final SqlTabController ctrl;

    public SqlTabUiHelper(SqlTabController ctrl) {
        this.ctrl = ctrl;
    }

    public void setupTransactionTooltips() {
        ctrl.commitButtonTooltip.textProperty().bind(ctrl.sqlTransactionText);
        ctrl.commitButtonTooltip.setShowDelay(Duration.millis(100));
        ctrl.transactionCommitButton.setTooltip(ctrl.commitButtonTooltip);
        ctrl.transactionRollbackButton.setTooltip(ctrl.commitButtonTooltip);
        // 与成功/失败筛选按钮保持一致的风格：图标 10px 圆角正方形 + 文字
        ctrl.transactionCommitButton.getStyleClass().add("result-filter-button");
        ctrl.transactionRollbackButton.getStyleClass().add("result-filter-button");
        Region commitDot = new Region();
        commitDot.getStyleClass().addAll("result-filter-dot", "result-filter-dot-success");
        ctrl.transactionCommitButton.setGraphic(commitDot);
        ctrl.transactionCommitButton.setContentDisplay(ContentDisplay.LEFT);
        Region rollbackDot = new Region();
        rollbackDot.getStyleClass().addAll("result-filter-dot", "result-filter-dot-failure");
        ctrl.transactionRollbackButton.setGraphic(rollbackDot);
        ctrl.transactionRollbackButton.setContentDisplay(ContentDisplay.LEFT);
    }

    public void setupSqlTabIcons() {
        ctrl.sqlExecuteLoadingLabel.setGraphic(IconFactory.imageView(IconPaths.LOADING_GIF, 11, 11, true));
        ctrl.sqlRunButton.setGraphic(IconFactory.group(IconPaths.SQL_RUN, 0.85, Color.valueOf("#51dd66")));
        ctrl.sqlExplainButton.setGraphic(IconFactory.group(IconPaths.SQL_EXPLAIN, 0.45));
        ctrl.sqlStopButton.setGraphic(IconFactory.groupFixedColor(IconPaths.SQL_STOP, 0.7, IconFactory.stopColor()));
        ctrl.sqlRecordButton.setGraphic(IconFactory.group(IconPaths.SQL_HISTORY, 0.8));
        SVGPath readOnlyIcon = IconFactory.create(IconPaths.SQL_READONLY, 0.5, 0.5);
        readOnlyIcon.getStyleClass().remove(ICON_BUTTON_DEFAULT_STYLE);
        readOnlyIcon.getStyleClass().add(ICON_WARN_STYLE);
        ctrl.sqlReadOnlyLabel.setGraphic(new Group(readOnlyIcon));

        BooleanBinding sqlHeaderDbUserDimmed = Bindings.createBooleanBinding(
                () -> ctrl.sqlConnectChoiceBox.isDisable() || ctrl.isGeneralJdbcToolbarSelection(),
                ctrl.sqlConnectChoiceBox.disableProperty(),
                ctrl.sqlConnectChoiceBox.valueProperty());
        if (ctrl.sqlDbIconPane != null) {
            ctrl.sqlDbIconPane.setMinSize(SQL_HEADER_ICON_SLOT, SQL_HEADER_ICON_SLOT);
            ctrl.sqlDbIconPane.setPrefSize(SQL_HEADER_ICON_SLOT, SQL_HEADER_ICON_SLOT);
            ctrl.sqlDbIconPane.setMaxSize(SQL_HEADER_ICON_SLOT, SQL_HEADER_ICON_SLOT);
            ctrl.sqlDbIconPane.setAlignment(Pos.CENTER);
            ctrl.sqlDbIconPath = IconFactory.create(IconPaths.SQL_DATABASE, 0.4, 0.4);
            applySqlHeaderIconState(ctrl.sqlDbIconPath, false);
            ctrl.sqlDbIconPane.getChildren().setAll(new Group(ctrl.sqlDbIconPath));
            ctrl.sqlDbIconPane.opacityProperty().bind(
                    Bindings.when(sqlHeaderDbUserDimmed).then(0.4).otherwise(1.0)
            );
        }
        if (ctrl.sqlUserIconPane != null) {
            ctrl.sqlUserIconPath = IconFactory.create(IconPaths.SQL_USER, 0.55, 0.55);
            applySqlHeaderIconState(ctrl.sqlUserIconPath, false);
            ctrl.sqlUserIconPane.getChildren().setAll(new Group(ctrl.sqlUserIconPath));
            ctrl.sqlUserIconPane.opacityProperty().bind(
                    Bindings.when(sqlHeaderDbUserDimmed).then(0.4).otherwise(1.0)
            );
        }
    }

    public void setupSearchReplacePanel() {
        ctrl.searchReplaceBox.setMaxWidth(CustomSearchReplaceVbox.EDIT_PANEL_WIDTH);
        ctrl.searchReplaceBox.setMaxHeight(Region.USE_PREF_SIZE);
        StackPane.setAlignment(ctrl.searchReplaceBox, Pos.TOP_RIGHT);
        StackPane.setMargin(ctrl.searchReplaceBox, new Insets(2, 17, 0, 0));
        ctrl.sqlEditStackPane.getChildren().add(ctrl.searchReplaceBox);
        ctrl.sqlEditCodeArea.setOnShowFindPanel(ctrl.searchReplaceBox::showFindPanel);
        ctrl.sqlEditCodeArea.setOnShowReplacePanel(ctrl.searchReplaceBox::showReplacePanel);
    }

    public void setupResultSetView() throws IOException {
        ctrl.sqlSqlModeChoiceBox.setVisible(false);

        FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/ResultSetTab.fxml"));
        loader.setControllerFactory(clazz -> {
            if (clazz == ResultSetTabController.class) {
                ResultSetTabController controller =
                        new ResultSetTabController(ctrl.sqlConnect, ctrl.sqlExecuteProcessStackPane);
                controller.setChangeResultSink(ctrl::appendUpdateResults);
                controller.setSqlTabTaskOwner(ctrl);
                return controller;
            }
            try {
                return clazz.getDeclaredConstructor().newInstance();
            } catch (Exception e) {
                log.error(e.getMessage(), e);
                throw new RuntimeException(e);
            }
        });
        ctrl.resultSetVBox = loader.load();
        ctrl.currentResultSetTabController = loader.getController();
        ctrl.currentResultSetTabController.hiddenDisconnectedButton.setOnAction(event -> ctrl.connectionDisconnected());
        ctrl.currentResultSetTabController.lastSqlRefreshButton.setOnAction(event -> {
            ctrl.isSqlRefresh = true;
            ctrl.sqlRunButton.fire();
        });

        ctrl.primaryResultTab = new Tab();
        ctrl.primaryResultTab.getStyleClass().add("resultset-summary-tab");
        ctrl.primaryResultTab.textProperty().bind(I18n.bind("sql.tab.resultset_prefix"));
        ctrl.primaryResultTab.setContent(ctrl.resultSetVBox);
        ctrl.primaryResultTab.setClosable(true);
        ctrl.primaryResultTab.setOnCloseRequest(event -> {
            ctrl.primaryResultShown = false;
            ctrl.currentResultSetTabController.cancel();
        });

        ctrl.resultSuccessFilterButton = createResultFilterButton(SqlTabController.RESULT_SUCCESS_BUTTON_COLOR);
        ctrl.resultFailureFilterButton = createResultFilterButton(SqlTabController.RESULT_FAILURE_BUTTON_COLOR);
        ctrl.resultSuccessFilterButton.setOnAction(event -> ctrl.toggleResultFilterSuccess());
        ctrl.resultFailureFilterButton.setOnAction(event -> ctrl.toggleResultFilterFailure());
        ctrl.resultFilterButtonBox = new HBox(8, ctrl.resultSuccessFilterButton, ctrl.resultFailureFilterButton);
        ctrl.resultFilterButtonBox.setAlignment(Pos.CENTER_RIGHT);
        ctrl.resultSummaryToolbar.getChildren().add(ctrl.resultFilterButtonBox);
        ctrl.resultSummaryToolbar.setPadding(new Insets(4, 10, 6, 10));
        ctrl.refreshResultFilterButtons();
        ctrl.resultFilterLocaleListener = (obs, oldLocale, newLocale) -> ctrl.refreshResultFilterButtons();
        I18n.localeProperty().addListener(ctrl.resultFilterLocaleListener);

        ctrl.explain_result_stackpane = new CustomInfoStackPane(new CustomInfoCodeArea());
        ctrl.explain_result_stackpane.getStyleClass().add("explain-result-pane");
        ctrl.explain_result_stackpane.codeArea.setWrapText(false);
        ctrl.explainTab = new Tab();
        ctrl.explainTab.getStyleClass().add("resultset-summary-tab");
        ctrl.explainTab.textProperty().bind(I18n.bind("sql.tab.explain"));
        ctrl.explainTab.setContent(ctrl.explain_result_stackpane);
        ctrl.explainTab.setClosable(true);
    }

    private Button createResultFilterButton(String backgroundColor) {
        Button button = new Button();
        button.setFocusTraversable(false);
        button.getStyleClass().add("result-filter-button");
        button.getStyleClass().add(SqlTabController.RESULT_SUCCESS_BUTTON_COLOR.equals(backgroundColor)
                ? "result-filter-success"
                : "result-filter-failure");
        Region dot = new Region();
        dot.getStyleClass().add("result-filter-dot");
        dot.getStyleClass().add(SqlTabController.RESULT_SUCCESS_BUTTON_COLOR.equals(backgroundColor)
                ? "result-filter-dot-success"
                : "result-filter-dot-failure");
        button.setGraphic(dot);
        button.setContentDisplay(ContentDisplay.LEFT);
        return button;
    }

    public void setupSplitPaneBehavior() {
        Platform.runLater(() -> ctrl.sqlSplitPane.setDividerPositions(
                AppState.getSqlEditCodeAreaIsMax() == 1 ? 1 : ctrl.sqlSplitPaneDividerPosition));
        if (!ctrl.sqlSplitPane.getDividers().isEmpty()) {
            ctrl.sqlSplitPane.getDividers().get(0).positionProperty().addListener((obs, oldPos, newPos) -> {
                if (AppState.getSqlEditCodeAreaIsMax() != 1 && newPos.doubleValue() < 1.0) {
                    ctrl.sqlSplitPaneDividerPosition = newPos.doubleValue();
                }
            });
        }
    }

    public void bindEditorSizeToPane() {
        // 只固定外层容器与滚动容器尺寸，内层 CodeArea 交由 VirtualizedScrollPane 视口自适应，
        // 避免内层 pref 尺寸叠加上滚动条外框后超出外层容器造成偏移/首行与前列被挤出可视区
        javafx.scene.layout.StackPane.setAlignment(ctrl.sqlEditScrollPane, javafx.geometry.Pos.TOP_LEFT);
        ctrl.sqlEditStackPane.prefWidthProperty().unbind();
        ctrl.sqlEditStackPane.prefHeightProperty().unbind();
        ctrl.sqlEditCodeArea.prefWidthProperty().unbind();
        ctrl.sqlEditCodeArea.prefHeightProperty().unbind();
        ctrl.sqlEditStackPane.prefWidthProperty().bind(ctrl.topPane.widthProperty());
        ctrl.sqlEditStackPane.prefHeightProperty().bind(ctrl.topPane.heightProperty());
        ctrl.sqlEditScrollPane.prefWidthProperty().bind(ctrl.topPane.widthProperty());
        ctrl.sqlEditScrollPane.prefHeightProperty().bind(ctrl.topPane.heightProperty());
    }

    public void setupConnectIcons() {
        ctrl.sqlConnectChoiceBoxDbIcon = new Label();
        ctrl.sqlConnectChoiceBoxLoadingIcon = new Label();
        ctrl.sqlConnectChoiceBoxLoadingIcon.setVisible(false);
        ctrl.sqlConnectChoiceBoxIconStackPane.getChildren().addAll(ctrl.sqlConnectChoiceBoxDbIcon, ctrl.sqlConnectChoiceBoxLoadingIcon);

        ctrl.sqlConnectIconPath = IconFactory.create(IconPaths.CONNECTION_LINK, 0.6, 0.6);
        applySqlHeaderIconState(ctrl.sqlConnectIconPath, false);
        ctrl.sqlConnectIconImage = new ImageView();
        ctrl.sqlConnectIconImage.setFitWidth(SQL_HEADER_ICON_SLOT);
        ctrl.sqlConnectIconImage.setFitHeight(SQL_HEADER_ICON_SLOT);
        ctrl.sqlConnectIconImage.setPreserveRatio(true);
        ctrl.sqlConnectIconImage.setSmooth(true);
        ctrl.sqlConnectIconImage.setVisible(false);
        Group connectGraphic = new Group(ctrl.sqlConnectIconPath, ctrl.sqlConnectIconImage);
        StackPane connectSlot = new StackPane(connectGraphic);
        connectSlot.setMinSize(SQL_HEADER_ICON_SLOT, SQL_HEADER_ICON_SLOT);
        connectSlot.setPrefSize(SQL_HEADER_ICON_SLOT, SQL_HEADER_ICON_SLOT);
        connectSlot.setMaxSize(SQL_HEADER_ICON_SLOT, SQL_HEADER_ICON_SLOT);
        connectSlot.setAlignment(Pos.CENTER);
        ctrl.sqlConnectChoiceBoxDbIcon.setGraphic(connectSlot);

        ImageView loadingIcon = IconFactory.loadingImageView(0.7);
        ctrl.sqlConnectChoiceBoxLoadingIcon.setGraphic(loadingIcon);
        Tooltip tooltip = new Tooltip();
        tooltip.textProperty().bind(I18n.bind("sql.tooltip.connecting"));
        tooltip.setShowDelay(Duration.millis(100));
        ctrl.sqlConnectChoiceBoxLoadingIcon.setTooltip(tooltip);
    }

    static void applySqlHeaderIconState(SVGPath icon, boolean connected) {
        if (icon == null) {
            return;
        }
        if (!icon.getStyleClass().contains(SQL_HEADER_ICON_STYLE)) {
            icon.getStyleClass().add(SQL_HEADER_ICON_STYLE);
        }
        icon.getStyleClass().removeAll(SQL_HEADER_ICON_CONNECTED_STYLE, SQL_HEADER_ICON_DISCONNECTED_STYLE);
        icon.getStyleClass().add(connected ? SQL_HEADER_ICON_CONNECTED_STYLE : SQL_HEADER_ICON_DISCONNECTED_STYLE);
    }

}
