package com.dbboys.ui.component;

import com.dbboys.app.AppExecutor;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.Connect;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.MigrationRunItem;
import com.dbboys.model.MigrationTask;
import com.dbboys.service.migration.MigrationTaskRunner;
import com.dbboys.ui.controller.MigrationDialogController;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.icon.DatabaseConnectionIcons;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.ui.util.MenuItemUtil;
import com.dbboys.ui.util.SnapshotUtil;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ChangeListener;
import javafx.collections.ListChangeListener;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Region;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 迁移任务明细中央 tab（仿 {@link CustomSshTab}，纯代码 content）。
 * <p>
 * 头部：启动/停止按钮（直接调 {@link MigrationTaskRunner}）、源→目标描述
 * （连接名/库·模式，连接名按 sourceId/targetId 从
 * {@link LocalDbRepository#getConnectLeafs()} 解析，解析失败显示 "?"）、
 * 对象名过滤框（忽略大小写）、右端编辑按钮（打开任务编辑框，保存后同步路由与明细预览）。
 * <p>
 * 主体：明细 TableView，items 直接绑定 {@link MigrationTask#getRunItems()}（瞬时，
 * 由 {@link MigrationTaskRunner} 在 FX 线程维护）；列宽不压缩、超出可横向滚动；
 * 成功/失败筛选按钮与表格父节点同层，悬浮于整个内容区右下角；双击错误单元格弹出出错 SQL + 具体错误。
 * <p>
 * 底部：总进度、运行状态、开始/完成时间和执行耗时。
 * <p>
 * 进度刷新：监听 runItems 列表变化 + 每行 statusProperty 变化；
 * tab 关闭（setOnClosed）时移除全部监听并解绑标题，防止任务对象长期持有 tab 引用。
 */
public class CustomMigrationTaskTab extends CustomTab {
    private static final Logger log = LogManager.getLogger(CustomMigrationTaskTab.class);

    private final MigrationTask task;

    private final Label progressLabel = new Label();
    private final Label timeLabel = new Label();
    private final Label executionDurationLabel = new Label();
    private final Label verifyProgressLabel = new Label();
    private final ImageView verifyRunningIcon = IconFactory.loadingImageView(0.55);
    private final Label verifyDurationLabel = new Label();
    private final ImageView runningIcon = IconFactory.loadingImageView(0.55);
    private final StackPane runningIconSlot = new StackPane(runningIcon);
    private final Label routeLabel = new Label();
    private final TextField objectFilterField = new TextField();
    /** 标题行类型标签：源/目标数据库类型（+sqlmode，后台探测补齐）。 */
    private final Label sourceTypeLabel = new Label();
    private final Label targetTypeLabel = new Label();
    private final Label typeArrowLabel = new Label("→");
    private final HBox typeBox = new HBox(6, sourceTypeLabel, typeArrowLabel, targetTypeLabel);
    private final FilteredList<MigrationRunItem> filteredItems;
    private final TableView<MigrationRunItem> detailTable;
    private final BooleanProperty startPending = new SimpleBooleanProperty(false);
    private final BooleanProperty editOpening = new SimpleBooleanProperty(false);
    private boolean progressRefreshScheduled;
    private final ImageView detailLoadingIcon = IconFactory.loadingImageView(0.8);
    private final Label detailLoadingLabel = new Label();
    private final HBox detailLoadingIndicator = new HBox(6, detailLoadingIcon, detailLoadingLabel);
    /** 每秒把实时进度（volatile 字段）搬进 FX 属性，驱动明细表刷新。 */
    private final javafx.animation.Timeline refreshTimeline = new javafx.animation.Timeline(
            new javafx.animation.KeyFrame(javafx.util.Duration.seconds(1), event -> {
                tickLiveProgress();
                refreshExecutionDuration();
                refreshVerifyFooter();
            }));
    private static final DateTimeFormatter MIGRATION_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final List<MigrationObjectRef.Kind> MIGRATION_KIND_ORDER = List.of(
            MigrationObjectRef.Kind.TABLE,
            MigrationObjectRef.Kind.INDEX,
            MigrationObjectRef.Kind.FOREIGN_KEY,
            MigrationObjectRef.Kind.VIEW,
            MigrationObjectRef.Kind.SEQUENCE,
            MigrationObjectRef.Kind.SYNONYM,
            MigrationObjectRef.Kind.TRIGGER,
            MigrationObjectRef.Kind.FUNCTION,
            MigrationObjectRef.Kind.PROCEDURE,
            MigrationObjectRef.Kind.PACKAGE,
            MigrationObjectRef.Kind.TYPE,
            MigrationObjectRef.Kind.QUEUE,
            MigrationObjectRef.Kind.JOB);
    private Button successFilterButton;
    private Button failureFilterButton;
    private Button verifyFailureFilterButton;
    private FilterMode filterMode = FilterMode.ALL;

    private final javafx.beans.InvalidationListener verifyFooterListener =
            obs -> refreshVerifyFooter();
    private final javafx.beans.InvalidationListener localeTextListener =
            obs -> {
                refreshProgress();
                refreshExecutionDuration();
                refreshVerifyFooter();
            };

    private enum FilterMode {
        ALL, SUCCESS, FAILURE, VERIFY_FAILURE
    }

    private record MigrationTypeStatistics(
            MigrationObjectRef.Kind kind, long success, long failed) {
        private long total() {
            return success + failed;
        }

        private double successRate() {
            return total() == 0 ? 0 : success * 100.0 / total();
        }
    }

    /** 成功率单元格：上方百分比文字，下方 5px 横向绿/红占比条。 */
    /** 对象名后附浅灰色、缩小 30% 的 WHERE 条件，脱敏标记紧跟其后。 */
    private static final class ObjectNameWhereCell
            extends CustomTableCell<MigrationRunItem, String> {
        private final Label nameLabel = new Label();
        private final Label whereLabel = new Label();
        private final Label maskLabel = new Label();
        private final HBox content = new HBox(6, nameLabel, whereLabel, maskLabel);
        private final Tooltip tooltip = new Tooltip();

        private ObjectNameWhereCell() {
            nameLabel.getStyleClass().add("migration-detail-object-name");
            whereLabel.getStyleClass().add("migration-detail-where");
            maskLabel.getStyleClass().add("migration-detail-where");
            content.setAlignment(Pos.CENTER_LEFT);
        }

        @Override
        protected void updateItem(String item, boolean empty) {
            super.updateItem(item, empty);
            setGraphic(null);
            setTooltip(null);
            if (empty || item == null || getIndex() < 0
                    || getIndex() >= getTableView().getItems().size()) {
                setText("");
                return;
            }
            MigrationRunItem row = getTableView().getItems().get(getIndex());
            String where = row == null || row.getObjectRef() == null
                    ? "" : row.getObjectRef().where();
            String condition = where == null ? "" : where.trim();
            boolean masked = row != null && row.isMask();
            if (condition.isEmpty() && !masked) {
                setText(item);
                return;
            }
            if (!condition.isEmpty()) {
                if (!condition.regionMatches(true, 0, "WHERE", 0, "WHERE".length())) {
                    condition = "WHERE " + condition;
                }
                condition = "(" + condition + ")";
            }
            String maskText = masked
                    ? "(" + I18n.t("migration.editor.mask_checkbox", "脱敏") + ")" : "";
            nameLabel.setText(item);
            whereLabel.setText(condition);
            maskLabel.setText(maskText);
            StringBuilder tip = new StringBuilder(item);
            if (!condition.isEmpty()) tip.append("  ").append(condition);
            if (!maskText.isEmpty()) tip.append("  ").append(maskText);
            tooltip.setText(tip.toString());
            setText(null);
            setGraphic(content);
            setTooltip(tooltip);
        }
    }

    private static final class MigrationSuccessRateCell
            extends TableCell<MigrationTypeStatistics, String> {
        private final Label percentLabel = new Label();
        private final Region successBar = new Region();
        private final Region failureBar = new Region();
        private final HBox barParts = new HBox(successBar, failureBar);
        private final StackPane bar = new StackPane(barParts);
        private final VBox content = new VBox(2, percentLabel, bar);

        private MigrationSuccessRateCell() {
            getStyleClass().add("migration-stats-rate-cell");
            percentLabel.getStyleClass().add("migration-stats-rate-label");
            successBar.getStyleClass().add("migration-stats-rate-success");
            failureBar.getStyleClass().add("migration-stats-rate-failure");
            bar.getStyleClass().add("migration-stats-rate-bar");
            bar.setMaxWidth(Double.MAX_VALUE);
            bar.setMinWidth(80);
            bar.setPrefWidth(120);
            bar.setMinHeight(5);
            bar.setPrefHeight(5);
            bar.setMaxHeight(5);
            barParts.setFillHeight(true);
            barParts.setMaxWidth(Double.MAX_VALUE);
            StackPane.setAlignment(barParts, Pos.CENTER_LEFT);
            content.setAlignment(Pos.CENTER_LEFT);
            setText(null);
        }

        @Override
        protected void updateItem(String item, boolean empty) {
            super.updateItem(item, empty);
            successBar.prefWidthProperty().unbind();
            failureBar.prefWidthProperty().unbind();
            if (empty || item == null || getIndex() < 0
                    || getIndex() >= getTableView().getItems().size()) {
                setGraphic(null);
                return;
            }
            MigrationTypeStatistics row = getTableView().getItems().get(getIndex());
            percentLabel.setText(item);
            long total = row.total();
            if (total == 0) {
                successBar.setPrefWidth(0);
                failureBar.setPrefWidth(0);
            } else {
                double successRatio = row.successRate() / 100.0;
                successBar.prefWidthProperty().bind(
                        bar.widthProperty().multiply(successRatio));
                failureBar.prefWidthProperty().bind(
                        bar.widthProperty().multiply(1.0 - successRatio));
            }
            setGraphic(content);
        }
    }

    /** 单行状态变化 → 刷新进度/计数；随 runItems 增删挂接/摘除。 */
    private final ChangeListener<MigrationRunItem.Status> rowStatusListener =
            (obs, oldStatus, newStatus) -> scheduleProgressRefresh();
    private final ChangeListener<MigrationRunItem.VerifyState> rowVerifyStateListener =
            (obs, oldState, newState) -> scheduleProgressRefresh();
    private final ListChangeListener<MigrationRunItem> runItemsListener = change -> {
        while (change.next()) {
            for (MigrationRunItem removed : change.getRemoved()) {
                removed.statusProperty().removeListener(rowStatusListener);
                removed.verifyStateProperty().removeListener(rowVerifyStateListener);
            }
            for (MigrationRunItem added : change.getAddedSubList()) {
                added.statusProperty().addListener(rowStatusListener);
                added.verifyStateProperty().addListener(rowVerifyStateListener);
            }
        }
        scheduleProgressRefresh();
    };

    public CustomMigrationTaskTab(MigrationTask task) {
        super(task.getName());
        this.task = task;
        // 与 TabpaneUtil.addCustomMigrationTaskTab 的去重键一致
        setUserData("migration_task_" + task.getId());
        setTabIcon(IconPaths.MIGRATION_TAB_TOGGLE, 0.6);
        textProperty().bind(task.nameProperty());

        // ---- 头部信息区 ----
        routeLabel.setText(buildRouteText());
        refreshTypeLabel();

        Button startButton = new Button();
        startButton.textProperty().bind(I18n.bind("migration.menu.start", "Start"));
        startButton.disableProperty().bind(
                task.runStateProperty().isEqualTo(MigrationTask.RunState.RUNNING)
                        .or(startPending));
        startButton.setOnAction(event -> requestStart());

        Button stopButton = new Button();
        stopButton.textProperty().bind(I18n.bind("migration.menu.stop", "Stop"));
        stopButton.disableProperty().bind(
                task.runStateProperty().isNotEqualTo(MigrationTask.RunState.RUNNING));
        stopButton.setOnAction(event -> MigrationTaskRunner.stop(task));

        // 图标规格与 SQL 页运行/停止按钮一致；按钮不可获取焦点
        startButton.setGraphic(IconFactory.group(IconPaths.SQL_RUN, 0.85, Color.valueOf("#51dd66")));
        startButton.getStyleClass().add("custom-button");
        startButton.setFocusTraversable(false);
        Tooltip startTip = new Tooltip();
        startTip.textProperty().bind(I18n.bind("migration.menu.start", "Start"));
        startButton.setTooltip(startTip);

        stopButton.setGraphic(IconFactory.groupFixedColor(IconPaths.SQL_STOP, 0.7, IconFactory.stopColor()));
        stopButton.getStyleClass().add("custom-button");
        stopButton.setFocusTraversable(false);
        Tooltip stopTip = new Tooltip();
        stopTip.textProperty().bind(I18n.bind("migration.menu.stop", "Stop"));
        stopButton.setTooltip(stopTip);

        successFilterButton = createFilterButton(true);
        failureFilterButton = createFilterButton(false);
        verifyFailureFilterButton = createVerifyFailureFilterButton();

        // 编辑任务（头部右端图标按钮）：运行中禁用，与树右键菜单一致
        Button editButton = new Button();
        editButton.setGraphic(IconFactory.group(IconPaths.METADATA_RENAME_ITEM, 0.63));
        editButton.getStyleClass().add("custom-button");
        editButton.setFocusTraversable(false);
        editButton.disableProperty().bind(
                task.runStateProperty().isEqualTo(MigrationTask.RunState.RUNNING)
                        .or(editOpening));
        Tooltip editTip = new Tooltip();
        editTip.textProperty().bind(I18n.bind("migration.menu.edit", "Edit"));
        editButton.setTooltip(editTip);
        editButton.setOnAction(event -> editTask());

        Region headerSpacer = new Region();
        HBox.setHgrow(headerSpacer, Priority.ALWAYS);
        sourceTypeLabel.setContentDisplay(ContentDisplay.LEFT);
        sourceTypeLabel.setGraphicTextGap(6);
        targetTypeLabel.setContentDisplay(ContentDisplay.LEFT);
        targetTypeLabel.setGraphicTextGap(6);
        typeBox.setAlignment(Pos.CENTER_LEFT);
        objectFilterField.promptTextProperty().bind(
                I18n.bind("migration.editor.pick_search", "搜索对象名"));
        objectFilterField.setPrefWidth(180);
        objectFilterField.setMinWidth(100);
        objectFilterField.textProperty().addListener((obs, o, n) -> applyFilter());
        HBox headerRow = new HBox(10, startButton, stopButton, routeLabel, typeBox,
                objectFilterField, headerSpacer, editButton);
        headerRow.setAlignment(Pos.CENTER_LEFT);

        javafx.beans.binding.BooleanBinding showMainRunIcon =
                task.runStateProperty().isEqualTo(MigrationTask.RunState.RUNNING)
                        .and(task.verifyRunningProperty().not());
        runningIcon.visibleProperty().bind(showMainRunIcon);
        runningIcon.managedProperty().bind(showMainRunIcon);
        runningIconSlot.visibleProperty().bind(showMainRunIcon);
        runningIconSlot.managedProperty().bind(showMainRunIcon);
        runningIconSlot.setMinSize(16, 16);
        runningIconSlot.setPrefSize(16, 16);
        runningIconSlot.setMaxSize(16, 16);
        runningIconSlot.setAlignment(Pos.CENTER);
        Button statisticsButton = new Button();
        statisticsButton.setGraphic(IconFactory.group(IconPaths.MAIN_STATUS_LIST, 0.45));
        statisticsButton.getStyleClass().add("small");
        statisticsButton.setFocusTraversable(false);
        Tooltip statisticsTip = new Tooltip();
        statisticsTip.textProperty().bind(
                I18n.bind("migration.detail.stats.button", "详情"));
        statisticsButton.setTooltip(statisticsTip);
        statisticsButton.setOnAction(event -> showMigrationStatistics(task));
        // 总进度后始终显示开始时间（有记录时），完成后再追加完成时间；运行中不显示上一轮残留的完成时间
        timeLabel.textProperty().bind(Bindings.createStringBinding(() -> {
            StringBuilder text = new StringBuilder();
            String start = task.getLastStartTime();
            if (start != null && !start.isBlank()) {
                text.append(String.format(I18n.t("migration.detail.started_at", "Started: %s"), start));
            }
            String end = task.getLastEndTime();
            // 完成时间必须等任务与校验都结束后才显示
            if (task.getRunState() != MigrationTask.RunState.RUNNING
                    && !task.isVerifyRunning()
                    && end != null && !end.isBlank()) {
                if (text.length() > 0) {
                    text.append("  ");
                }
                text.append(String.format(I18n.t("migration.detail.finished_at", "Finished: %s"), end));
            }
            return text.toString();
        }, task.runStateProperty(), task.lastStartTimeProperty(), task.lastEndTimeProperty(),
                task.verifyRunningProperty(), I18n.localeProperty()));
        refreshExecutionDuration();
        HBox bottomRow = new HBox(10, statisticsButton, progressLabel, runningIconSlot,
                timeLabel, executionDurationLabel,
                verifyProgressLabel, verifyRunningIcon, verifyDurationLabel);
        // 整行子节点统一上下居中（开始/完成时间所在行）
        bottomRow.setFillHeight(false);
        bottomRow.setAlignment(Pos.CENTER_LEFT);
        for (javafx.scene.Node child : bottomRow.getChildren()) {
            if (child instanceof Label lbl) {
                lbl.setAlignment(Pos.CENTER_LEFT);
            } else if (child instanceof Button btn) {
                btn.setAlignment(Pos.CENTER);
            }
        }
        // 行高增加约 20%（上下各加 2px）
        bottomRow.setPadding(new Insets(2, 0, 2, 0));
        verifyProgressLabel.getStyleClass().add("migration-detail-verify-footer");
        verifyDurationLabel.getStyleClass().add("migration-detail-verify-footer");
        verifyRunningIcon.setManaged(false);
        verifyRunningIcon.setVisible(false);
        verifyProgressLabel.visibleProperty().bind(verifyProgressLabel.managedProperty());
        verifyDurationLabel.visibleProperty().bind(verifyDurationLabel.managedProperty());
        task.verifyRunningProperty().addListener(verifyFooterListener);
        task.verifyDoneProperty().addListener(verifyFooterListener);
        task.verifyTotalProperty().addListener(verifyFooterListener);
        task.verifyElapsedMillisProperty().addListener(verifyFooterListener);
        task.verifyRowsProperty().addListener(verifyFooterListener);
        task.verifyDataProperty().addListener(verifyFooterListener);
        I18n.localeProperty().addListener(localeTextListener);
        refreshVerifyFooter();

        // ---- 明细 TableView ----
        filteredItems = new FilteredList<>(task.getRunItems(), item -> true);
        detailTable = buildDetailTable();
        detailLoadingLabel.textProperty().bind(I18n.bind(
                "migration.status.loading_source_objects",
                "正在获取源端对象列表..."));
        detailLoadingIndicator.setAlignment(Pos.CENTER);
        detailLoadingIndicator.setMouseTransparent(true);
        detailLoadingIndicator.setVisible(false);
        detailLoadingIndicator.setManaged(false);
        StackPane detailArea = new StackPane(detailTable, detailLoadingIndicator);
        detailArea.setAlignment(Pos.CENTER);
        VBox.setVgrow(detailArea, Priority.ALWAYS);

        // 表格上下不留间距
        VBox contentBox = new VBox(0, headerRow, detailArea, bottomRow);
        contentBox.setPadding(new Insets(0));

        // 成功/失败筛选按钮与表格父节点同层：悬浮于整个内容区右下角；空白处不拦截鼠标事件
        HBox filterOverlay = new HBox(6, successFilterButton, failureFilterButton, verifyFailureFilterButton);
        filterOverlay.setAlignment(Pos.BOTTOM_RIGHT);
        filterOverlay.setPickOnBounds(false);
        filterOverlay.setPadding(new Insets(0, 8, 1, 0));
        StackPane root = new StackPane(contentBox, filterOverlay);
        StackPane.setAlignment(filterOverlay, Pos.BOTTOM_RIGHT);
        setContent(root);

        // ---- 进度/计数监听（关闭时移除，防泄漏） ----
        for (MigrationRunItem item : task.getRunItems()) {
            item.statusProperty().addListener(rowStatusListener);
            item.verifyStateProperty().addListener(rowVerifyStateListener);
        }
        task.getRunItems().addListener(runItemsListener);
        refreshProgress();

        // 每秒刷新一次明细表（实时行数/速度）
        refreshTimeline.setCycleCount(javafx.animation.Animation.INDEFINITE);
        refreshTimeline.play();

        setOnClosed(event -> dispose());

        // 从未运行的任务：后台展开对象清单，预填 PENDING 明细行（不启动迁移）
        loadRunItems(false);
    }

    /** 关闭时移除监听/解绑，防止任务对象持有已关闭 tab。 */
    private void dispose() {
        refreshTimeline.stop();
        task.getRunItems().removeListener(runItemsListener);
        for (MigrationRunItem item : task.getRunItems()) {
            item.statusProperty().removeListener(rowStatusListener);
            item.verifyStateProperty().removeListener(rowVerifyStateListener);
        }
        task.verifyRunningProperty().removeListener(verifyFooterListener);
        task.verifyDoneProperty().removeListener(verifyFooterListener);
        task.verifyTotalProperty().removeListener(verifyFooterListener);
        task.verifyElapsedMillisProperty().removeListener(verifyFooterListener);
        task.verifyRowsProperty().removeListener(verifyFooterListener);
        task.verifyDataProperty().removeListener(verifyFooterListener);
        I18n.localeProperty().removeListener(localeTextListener);
        detailLoadingLabel.textProperty().unbind();
        textProperty().unbind();
    }

    /** 头部编辑按钮：打开任务编辑框；保存后落库、重置运行状态并刷新本页。 */
    private void editTask() {
        long editStarted = System.nanoTime();
        log.info("Migration tab edit clicked: taskId={}, thread={}",
                task.getId(), Thread.currentThread().getName());
        if (task.isRunning()) {
            AlertUtil.CustomAlert(I18n.t("common.hint", "Hint"),
                    I18n.t("migration.error.task_running", "Task is running, stop it first"));
            return;
        }
        if (editOpening.get()) {
            return;
        }
        editOpening.set(true);
        AppExecutor.runAsync(() -> {
            long connectsStarted = System.nanoTime();
            log.info("Migration tab edit loading connections: taskId={}, thread={}",
                    task.getId(), Thread.currentThread().getName());
            List<Connect> connects = LocalDbRepository.getConnectLeafs();
            log.info("Migration tab edit connections loaded: taskId={}, connects={}, elapsedMs={}",
                    task.getId(), connects.size(), elapsedMillis(connectsStarted));
            Platform.runLater(() -> {
                editOpening.set(false);
                if (!task.isRunning()) {
                    log.info("Migration tab edit opening dialog on FX: taskId={}, sinceClickMs={}",
                            task.getId(), elapsedMillis(editStarted));
                    editTaskWithConnects(connects);
                }
            });
        });
    }

    private void editTaskWithConnects(List<Connect> connects) {
        long dialogStarted = System.nanoTime();
        MigrationDialogController dialog = new MigrationDialogController();
        MigrationTask result = dialog.showAndWait(task, connects);
        log.info("Migration tab edit dialog returned: taskId={}, saved={}, elapsedMs={}",
                task.getId(), result != null, elapsedMillis(dialogStarted));
        if (result == null) {
            return;
        }
        // 编辑框在同一任务对象上原地修改，直接落库；运行状态重置为与新建任务一致
        List<MigrationObjectRef> pendingPreview =
                result.getSavePreviewObjects() == null
                        ? List.of()
                        : List.copyOf(result.getSavePreviewObjects());
        boolean previewReady = !pendingPreview.isEmpty();
        MigrationTask persistTask = result.copyForPersistence();
        if (previewReady) {
            long previewStarted = System.nanoTime();
            MigrationTaskRunner.resetRunStateUi(task, false);
            refreshAfterEdit(pendingPreview);
            log.info("Migration tab preview refreshed: taskId={}, rows={}, elapsedMs={}",
                    task.getId(), pendingPreview.size(), elapsedMillis(previewStarted));
        }
        LocalDbRepository.submitMigrationWrite(() -> {
            long saveStarted = System.nanoTime();
            log.info("Migration task save started: taskId={}, rows={}, thread={}",
                    persistTask.getId(), pendingPreview.size(), Thread.currentThread().getName());
            boolean saved = LocalDbRepository.updateMigrationTask(persistTask);
            if (saved && previewReady) {
                MigrationTaskRunner.persistPendingPreview(persistTask, pendingPreview);
                LocalDbRepository.updateMigrationTaskRunInfo(
                        persistTask.getId(), "", "", persistTask.getRunCountsJson());
            }
            log.info("Migration task save finished: taskId={}, saved={}, elapsedMs={}",
                    persistTask.getId(), saved, elapsedMillis(saveStarted));
            Platform.runLater(() -> {
                if (!saved) {
                    AlertUtil.CustomAlert(I18n.t("common.error", "Error"),
                            I18n.t("migration.error.save_failed", "Failed to save migration task"));
                    return;
                }
                if (!previewReady) {
                    MigrationTaskRunner.resetRunState(task);
                    refreshAfterEdit();
                }
                deactivateActiveResultFilter();
                if (dialog.isStartRequested()) {
                    requestStart();
                }
            });
        });
    }

    /** 任务编辑保存后同步本页：路由描述重建，并直接重新读取 SQLite 中刚保存的明细。 */
    public void refreshAfterEdit() {
        refreshAfterEdit(List.of());
    }

    public void refreshAfterEdit(List<MigrationObjectRef> savedPreview) {
        if (task.isRunning()) {
            return;
        }
        routeLabel.setText(buildRouteText());
        refreshTypeLabel();
        if (savedPreview != null && !savedPreview.isEmpty()) {
            MigrationTaskRunner.showPendingPreview(task, savedPreview);
        } else {
            task.getRunItems().clear();
            MigrationTaskRunner.restoreLatestRunItems(task);
        }
        detailLoadingIndicator.setVisible(false);
        detailLoadingIndicator.setManaged(false);
    }

    /** 点击后先锁定按钮；启动校验/通配展开失败或任务已进入运行态后释放临时锁定。 */
    private void requestStart() {
        if (startPending.get() || task.isRunning()) {
            return;
        }
        startPending.set(true);
        detailLoadingIndicator.setVisible(false);
        detailLoadingIndicator.setManaged(false);
        try {
            MigrationTaskRunner.start(task, () -> startPending.set(false));
        } catch (RuntimeException e) {
            startPending.set(false);
            throw e;
        }
    }

    /** 首次展示时显示通用 loading 图标，历史恢复或对象清单展开结束后隐藏。 */
    private void loadRunItems(boolean forcePreview) {
        if (!task.isRunning() && task.getRunItems().isEmpty()
                && task.getSavePreviewObjects() != null
                && !task.getSavePreviewObjects().isEmpty()) {
            MigrationTaskRunner.showPendingPreview(task, task.getSavePreviewObjects());
        }
        if (task.isRunning() || (!forcePreview && !task.getRunItems().isEmpty())) {
            detailLoadingIndicator.setVisible(false);
            detailLoadingIndicator.setManaged(false);
            return;
        }
        detailLoadingIndicator.setVisible(true);
        detailLoadingIndicator.setManaged(true);
        MigrationTaskRunner.prepareRunItems(task, forcePreview, () -> {
            detailLoadingIndicator.setVisible(false);
            detailLoadingIndicator.setManaged(false);
        });
    }

    // ==================================================================
    // 头部
    // ==================================================================

    /** 标题行类型标签：读取任务保存的 SQLMODE，缺失时只显示数据库类型。 */
    private void refreshTypeLabel() {
        Connect source = findConnect(task.getSourceId());
        Connect target = findConnect(task.getTargetId());
        String sourceText = source == null ? "" : typeWithSavedSqlMode(
                source.getDbtype(), task.getSourceSqlmode());
        String targetText = target == null ? "" : typeWithSavedSqlMode(
                target.getDbtype(), task.getTargetSqlmode());
        boolean visible = !sourceText.isBlank() || !targetText.isBlank();
        typeBox.setVisible(visible);
        typeBox.setManaged(visible);
        sourceTypeLabel.setText(sourceText);
        sourceTypeLabel.setGraphic(source == null || source.getDbtype() == null
                ? null
                : DatabaseConnectionIcons.createDatabaseTypeGraphic(source.getDbtype()));
        targetTypeLabel.setText(targetText);
        targetTypeLabel.setGraphic(target == null || target.getDbtype() == null
                ? null
                : DatabaseConnectionIcons.createDatabaseTypeGraphic(target.getDbtype()));
        if (!visible) {
            sourceTypeLabel.setGraphic(null);
            targetTypeLabel.setGraphic(null);
        }
    }

    private static String typeWithSavedSqlMode(String dbtype, String sqlmode) {
        String type = dbtype == null ? "" : dbtype;
        return sqlmode == null || sqlmode.isBlank()
                ? type : type + "（" + sqlmode + "）";
    }

    private static Connect findConnect(int connectId) {
        for (Connect connect : LocalDbRepository.getConnectLeafs()) {
            if (connect != null && connect.getId() == connectId) {
                return connect;
            }
        }
        return null;
    }

    private static double elapsedMillis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000.0;
    }

    /** 源连接名/库·模式 → 目标连接名/库·模式。 */
    private String buildRouteText() {
        StringBuilder sb = new StringBuilder(connectName(task.getSourceId()));
        String sourceScope = sourceScope(task.getObjectRefs());
        if (!sourceScope.isBlank()) {
            sb.append(" / ").append(sourceScope);
        }
        sb.append("  →  ").append(connectName(task.getTargetId()));
        StringBuilder targetScope = new StringBuilder();
        if (task.getTargetDatabase() != null && !task.getTargetDatabase().isBlank()) {
            targetScope.append(task.getTargetDatabase());
        }
        if (task.getTargetSchema() != null && !task.getTargetSchema().isBlank()) {
            if (targetScope.length() > 0) {
                targetScope.append('.');
            }
            targetScope.append(task.getTargetSchema());
        }
        if (targetScope.length() > 0) {
            sb.append(" / ").append(targetScope);
        }
        return sb.toString();
    }

    private static String connectName(int connectId) {
        for (Connect connect : LocalDbRepository.getConnectLeafs()) {
            if (connect != null && connect.getId() == connectId) {
                return connect.getName();
            }
        }
        return "?";
    }

    /** 源端库·模式：对象 refs 中去重后的 catalog.schema 组合。 */
    private static String sourceScope(List<MigrationObjectRef> refs) {
        Set<String> scopes = new LinkedHashSet<>();
        for (MigrationObjectRef ref : refs) {
            if (ref == null) {
                continue;
            }
            StringBuilder sb = new StringBuilder();
            if (ref.catalog() != null) {
                sb.append(ref.catalog());
            }
            if (ref.schema() != null) {
                if (sb.length() > 0) {
                    sb.append('.');
                }
                sb.append(ref.schema());
            }
            if (sb.length() > 0) {
                scopes.add(sb.toString());
            }
        }
        return String.join(", ", scopes);
    }

    // ==================================================================
    // 明细 TableView
    // ==================================================================

    private TableView<MigrationRunItem> buildDetailTable() {
        // CustomTableView 自带行号列、多选/单元格选择、复制菜单
        CustomTableView<MigrationRunItem> table = new CustomTableView<>();
        table.setSuppressInitialSelectionAndFocus(true);
        table.setItems(filteredItems);
        // 迁移明细为空时不显示 JavaFX 默认的“表中无内容”占位文本。
        table.setPlaceholder(new Label());
        // 移除与本场景无关的"生成SQL"菜单及分隔符，保留复制
        table.getContextMenu().getItems().removeIf(
                mi -> mi == table.generateSqlMenu || mi instanceof javafx.scene.control.SeparatorMenuItem);
        // 失败行红色文字（CSS 类，运行中状态变化时同步刷新）
        table.setRowFactory(tv -> new javafx.scene.control.TableRow<>() {
            private MigrationRunItem listened;
            private final Tooltip rowTooltip = new Tooltip();
            private final javafx.beans.InvalidationListener rowStyleListener = o -> {
                refreshStyle();
                refreshRowTooltip();
            };
            {
                rowTooltip.setWrapText(true);
                rowTooltip.setMaxWidth(680);
                itemProperty().addListener((obs, oldItem, newItem) -> {
                    if (listened != null) {
                        listened.statusProperty().removeListener(rowStyleListener);
                        listened.verifyStateProperty().removeListener(rowStyleListener);
                        listened.checksumProperty().removeListener(rowStyleListener);
                    }
                    listened = newItem;
                    if (newItem != null) {
                        newItem.statusProperty().addListener(rowStyleListener);
                        newItem.verifyStateProperty().addListener(rowStyleListener);
                        newItem.checksumProperty().addListener(rowStyleListener);
                    }
                    refreshStyle();
                    refreshRowTooltip();
                });
            }

            @Override
            protected void updateItem(MigrationRunItem item, boolean empty) {
                super.updateItem(item, empty);
                refreshStyle();
                refreshRowTooltip();
            }

            private void refreshStyle() {
                MigrationRunItem it = getItem();
                boolean failed = it != null && it.getStatus() == MigrationRunItem.Status.FAILED;
                boolean verifyFailed = it != null
                        && it.getVerifyState() == MigrationRunItem.VerifyState.FAILED;
                if (failed) {
                    if (!getStyleClass().contains("migration-row-failed")) {
                        getStyleClass().add("migration-row-failed");
                    }
                } else {
                    getStyleClass().remove("migration-row-failed");
                }
                if (verifyFailed) {
                    if (!getStyleClass().contains("migration-row-verify-failed")) {
                        getStyleClass().add("migration-row-verify-failed");
                    }
                } else {
                    getStyleClass().remove("migration-row-verify-failed");
                }
            }

            private void refreshRowTooltip() {
                MigrationRunItem row = getItem();
                if (isEmpty() || row == null) {
                    setTooltip(null);
                    return;
                }
                if (row.getVerifyState() == MigrationRunItem.VerifyState.FAILED) {
                    // 校验失败行：悬停展示校验结论与失败明细
                    String summary = row.getChecksum() == null ? "" : row.getChecksum().trim();
                    String detail = row.getVerifyDetail() == null ? "" : row.getVerifyDetail().trim();
                    String text;
                    if (!detail.isEmpty()) {
                        text = summary.isEmpty() || detail.contains(summary)
                                ? detail : summary + "\n" + detail;
                    } else {
                        text = summary.isEmpty()
                                ? I18n.t("migration.verify.failed", "校验失败") : summary;
                    }
                    rowTooltip.setText(text);
                    setTooltip(rowTooltip);
                } else if (row.getStatus() == MigrationRunItem.Status.FAILED) {
                    // 迁移错误行：悬停展示错误号、错误信息与出错 SQL
                    String code = row.getErrorCode() == null ? "" : row.getErrorCode().trim();
                    String msg = row.getErrorMessage() == null ? "" : row.getErrorMessage().trim();
                    StringBuilder sb = new StringBuilder();
                    if (!code.isEmpty()) sb.append(code).append(": ");
                    sb.append(msg);
                    String sqlText = row.getErrorSql();
                    if (sqlText != null && !sqlText.isBlank()) {
                        String trimmed = sqlText.trim();
                        sb.append("\nSQL: ").append(
                                trimmed.length() > 800 ? trimmed.substring(0, 800) + "..." : trimmed);
                    }
                    String text = sb.toString().trim();
                    if (!text.isEmpty()) {
                        rowTooltip.setText(text);
                        setTooltip(rowTooltip);
                    } else {
                        setTooltip(null);
                    }
                } else {
                    setTooltip(null);
                }
            }

            {
                setOnMouseClicked(event -> {
                    if (event.getClickCount() == 2) {
                        MigrationRunItem item = getItem();
                        if (item == null) return;
                        if (item.getVerifyState() == MigrationRunItem.VerifyState.FAILED) {
                            showVerifyResultDetail(item);
                            event.consume();
                        } else if (item.getStatus() == MigrationRunItem.Status.FAILED) {
                            showErrorDetail(item);
                        }
                    }
                });
            }
        });

        TableColumn<MigrationRunItem, String> kindColumn = new TableColumn<>();
        kindColumn.textProperty().bind(I18n.bind("migration.detail.column.kind", "Kind"));
        // 与状态列一样绑定 locale，语言切换时同步刷新
        kindColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> kindLabel(cell.getValue().getKind()),
                I18n.localeProperty()));
        kindColumn.setCellFactory(col -> new CustomTableCell<MigrationRunItem, String>());
        kindColumn.setPrefWidth(80);

        TableColumn<MigrationRunItem, String> nameColumn = new TableColumn<>();
        nameColumn.textProperty().bind(I18n.bind("migration.detail.column.name", "Object"));
        nameColumn.setCellValueFactory(cell -> cell.getValue().nameProperty());
        nameColumn.setCellFactory(col -> new ObjectNameWhereCell());
        nameColumn.setPrefWidth(180);

        TableColumn<MigrationRunItem, String> statusColumn = new TableColumn<>();
        statusColumn.textProperty().bind(I18n.bind("migration.detail.column.status", "Status"));
        statusColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> statusDisplayText(cell.getValue()),
                cell.getValue().statusProperty(), cell.getValue().verifyStateProperty(),
                I18n.localeProperty()));
        statusColumn.setCellFactory(col -> new CustomTableCell<MigrationRunItem, String>());
        statusColumn.setPrefWidth(90);

        TableColumn<MigrationRunItem, String> startColumn = new TableColumn<>();
        startColumn.textProperty().bind(I18n.bind("migration.detail.column.start", "Start"));
        startColumn.setCellValueFactory(cell -> cell.getValue().startTimeProperty());
        startColumn.setCellFactory(col -> new CustomTableCell<MigrationRunItem, String>());
        startColumn.setPrefWidth(150);

        TableColumn<MigrationRunItem, String> endColumn = new TableColumn<>();
        endColumn.textProperty().bind(I18n.bind("migration.detail.column.end", "End"));
        endColumn.setCellValueFactory(cell -> cell.getValue().endTimeProperty());
        endColumn.setCellFactory(col -> new CustomTableCell<MigrationRunItem, String>());
        endColumn.setPrefWidth(150);

        TableColumn<MigrationRunItem, String> durationColumn = new TableColumn<>();
        durationColumn.textProperty().bind(I18n.bind("migration.detail.column.duration", "Duration"));
        durationColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> formatDuration(cell.getValue().getDurationMillis()),
                cell.getValue().durationMillisProperty()));
        durationColumn.setCellFactory(col -> new CustomTableCell<MigrationRunItem, String>());
        durationColumn.setPrefWidth(90);

        TableColumn<MigrationRunItem, String> speedColumn = new TableColumn<>();
        speedColumn.textProperty().bind(I18n.bind("migration.detail.column.speed", "Speed"));
        // 速度存数值（行/秒，-1 未知），单元格按当前语言格式化，语言切换即时刷新
        speedColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> {
                    long speed = cell.getValue().getSpeed();
                    return speed < 0 ? "" : String.format(I18n.t("migration.detail.speed", "%s rows/s"),
                            formatMigrationNumber(speed));
                },
                cell.getValue().speedProperty(), I18n.localeProperty()));
        speedColumn.setCellFactory(col -> new CustomTableCell<MigrationRunItem, String>());
        speedColumn.setPrefWidth(90);

        TableColumn<MigrationRunItem, String> progressColumn = new TableColumn<>();
        progressColumn.textProperty().bind(I18n.bind("migration.detail.column.progress", "Progress"));
        progressColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> {
                    double progress = cell.getValue().getProgress();
                    if (progress < 0 && cell.getValue().getStatus() == MigrationRunItem.Status.SUCCESS) {
                        progress = 100;
                    }
                    return progress < 0 ? "" : String.format("%.1f%%", progress);
                },
                cell.getValue().progressProperty(), cell.getValue().statusProperty()));
        progressColumn.setCellFactory(col -> new CustomTableCell<MigrationRunItem, String>());
        progressColumn.setPrefWidth(90);

        TableColumn<MigrationRunItem, String> rowsColumn = new TableColumn<>();
        rowsColumn.textProperty().bind(I18n.bind("migration.detail.column.rows", "Rows"));
        // 行数=源表行数；未知（-1）显示空白
        rowsColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> cell.getValue().getRows() < 0
                        ? "" : formatMigrationNumber(cell.getValue().getRows()),
                cell.getValue().rowsProperty()));
        rowsColumn.setCellFactory(col -> new CustomTableCell<MigrationRunItem, String>());
        rowsColumn.setPrefWidth(90);

        TableColumn<MigrationRunItem, String> migratedColumn = new TableColumn<>();
        migratedColumn.textProperty().bind(I18n.bind("migration.detail.column.migrated_rows", "Migrated Rows"));
        // 迁移行数=实际复制行数；未知（-1）显示空白
        migratedColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> cell.getValue().getMigratedRows() < 0
                        ? "" : formatMigrationNumber(cell.getValue().getMigratedRows()),
                cell.getValue().migratedRowsProperty()));
        migratedColumn.setCellFactory(col -> new CustomTableCell<MigrationRunItem, String>());
        migratedColumn.setPrefWidth(90);

        TableColumn<MigrationRunItem, String> errorColumn = new TableColumn<>();
        errorColumn.textProperty().bind(I18n.bind("migration.detail.column.error", "Error"));
        // 错误列只显示"错误号: 错误信息"（SQL 不显示，双击查看）
        errorColumn.setCellValueFactory(cell -> Bindings.createStringBinding(() -> {
            String error = cell.getValue().getErrorMessage() == null ? "" : cell.getValue().getErrorMessage();
            String code = cell.getValue().getErrorCode() == null ? "" : cell.getValue().getErrorCode().trim();
            return code.isEmpty() ? error : code + ": " + error;
        }, cell.getValue().errorMessageProperty(), cell.getValue().errorCodeProperty()));
        // 双击错误单元格：弹出出错 SQL + 具体错误
        errorColumn.setCellFactory(column -> new CustomTableCell<MigrationRunItem, String>() {
            {
                setOnMouseClicked(event -> {
                    if (event.getClickCount() == 2 && !isEmpty()) {
                        MigrationRunItem item = getTableView().getItems().get(getIndex());
                        if (item != null) {
                            showErrorDetail(item);
                        }
                        event.consume();
                    }
                });
            }
        });
        // 错误信息列固定初始宽度：列总宽超出表格时允许横向滚动（CustomTableView 为 UNCONSTRAINED 策略）
        errorColumn.setPrefWidth(300);

        table.getColumns().addAll(java.util.List.<TableColumn<MigrationRunItem, ?>>of(
                kindColumn, nameColumn, statusColumn,
                startColumn, endColumn, durationColumn,
                rowsColumn, migratedColumn, speedColumn, progressColumn,
                errorColumn));
        // 详情表不需要排序，也不允许拖动列
        table.setSortPolicy(param -> false);
        table.getColumns().forEach(column -> column.setReorderable(false));
        return table;
    }

    /** 从右向左每 4 位插入一个逗号。 */
    private static String formatMigrationNumber(long value) {
        String digits = Long.toString(value);
        int start = digits.startsWith("-") ? 1 : 0;
        int digitCount = digits.length() - start;
        if (digitCount <= 4) {
            return digits;
        }
        StringBuilder result = new StringBuilder(digits.length() + (digitCount - 1) / 4);
        if (start == 1) {
            result.append('-');
        }
        for (int i = 0; i < digitCount; i++) {
            if (i > 0 && (digitCount - i) % 4 == 0) {
                result.append(',');
            }
            result.append(digits.charAt(start + i));
        }
        return result.toString();
    }

    private static String formatDuration(long millis) {
        if (millis < 0) {
            return "";
        }
        long totalSeconds = millis / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        if (hours > 0) {
            return String.format("%d:%02d:%02d", hours, minutes, seconds);
        }
        if (minutes > 0) {
            return String.format("%d:%02d", minutes, seconds);
        }
        return seconds + "s";
    }

    /** 底部状态栏执行耗时后的校验进度、运行图标与校验耗时。 */
    private void refreshVerifyFooter() {
        boolean enabled = task.isVerifyRows() || task.isVerifyData()
                || task.getVerifyTotal() > 0 || task.isVerifyRunning();
        verifyProgressLabel.setManaged(enabled);
        verifyDurationLabel.setManaged(enabled);
        boolean running = task.isVerifyRunning();
        verifyRunningIcon.setVisible(running);
        verifyRunningIcon.setManaged(running);
        if (!enabled) {
            return;
        }
        verifyProgressLabel.setText(String.format(
                I18n.t("migration.verify.progress_text", "校验进度：%d/%d"),
                task.getVerifyDone(), task.getVerifyTotal()));
        // 未执行过校验（含任务未执行/刚重跑未进校验）时与执行耗时一样不显示文本
        if (!running && task.getVerifyStartMillis() <= 0L && task.getVerifyElapsedMillis() <= 0L) {
            verifyDurationLabel.setText("");
            return;
        }
        long elapsed = running
                ? Math.max(0L, System.currentTimeMillis() - task.getVerifyStartMillis())
                : task.getVerifyElapsedMillis();
        verifyDurationLabel.setText(String.format(
                I18n.t("migration.verify.duration_text", "校验耗时：%s"),
                formatDuration(Math.max(0L, elapsed))));
    }

    private static String statusDisplayText(MigrationRunItem row) {
        if (row == null) return "";
        MigrationRunItem.VerifyState vs = row.getVerifyState();
        if (vs != null) {
            switch (vs) {
                case VERIFYING -> {
                    return I18n.t("migration.status.verifying", "正在校验");
                }
                case PASSED -> {
                    return I18n.t("migration.status.verify_success", "校验成功");
                }
                case FAILED -> {
                    return I18n.t("migration.verify.failed", "校验失败");
                }
                default -> {
                    // 回退原迁移状态文字
                }
            }
        }
        return statusLabel(row.getStatus());
    }

    /** 运行中显示实时执行耗时；结束后按保存的开始/结束时间显示最终耗时。 */
    private void refreshExecutionDuration() {
        executionDurationLabel.setText(executionDurationText(task));
    }

    private static String executionDurationText(MigrationTask task) {
        String startText = task.getLastStartTime();
        if (startText == null || startText.isBlank()) {
            return "";
        }
        try {
            long startMs = LocalDateTime.parse(startText, MIGRATION_TIME_FORMAT)
                    .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            long endMs;
            if (task.getVerifyStartMillis() > 0) {
                // 进入校验后执行耗时冻结在迁移完成（校验开始）时刻，只继续计算校验耗时
                endMs = task.getVerifyStartMillis();
            } else if (task.isRunning()) {
                endMs = System.currentTimeMillis();
            } else {
                String endText = task.getLastEndTime();
                if (endText == null || endText.isBlank()) {
                    return "";
                }
                endMs = LocalDateTime.parse(endText, MIGRATION_TIME_FORMAT)
                        .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            }
            long millis = endMs - startMs;
            return String.format(
                    I18n.t("migration.detail.execution_duration", "执行耗时：%s"),
                    formatDuration(Math.max(0L, millis)));
        } catch (RuntimeException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return "";
        }
    }

    // ==================================================================
    // 进度/计数刷新
    // ==================================================================

    /** 批量取消/失败会产生数千次状态事件，合并到下一轮 FX 只计算一次。 */
    private void scheduleProgressRefresh() {
        if (progressRefreshScheduled) {
            return;
        }
        progressRefreshScheduled = true;
        Platform.runLater(() -> {
            progressRefreshScheduled = false;
            refreshProgress();
        });
    }

    private void refreshProgress() {
        ObservableList<MigrationRunItem> items = task.getRunItems();
        int total = items.size();
        long success = 0;
        long failed = 0;
        long verifyFailed = 0;
        for (MigrationRunItem item : items) {
            if (item == null) {
                continue;
            }
            if (item.getVerifyState() == MigrationRunItem.VerifyState.FAILED) {
                verifyFailed++;
            }
            if (item.getStatus() == null) {
                continue;
            }
            switch (item.getStatus()) {
                case SUCCESS -> success++;
                case FAILED -> failed++;
                case RUNNING, PENDING, CANCELLED -> {
                    // 已取消/待执行/运行中均不计入完成数
                }
            }
        }
        long done = success + failed;
        progressLabel.setText(String.format(
                I18n.t("migration.detail.progress", "%d / %d"), done, total));
        refreshFilterButtons(success, failed, verifyFailed);
    }

    /** 每秒 tick：运行中把各行的实时进度（工作线程写入的 volatile 字段）同步到 FX 属性。 */
    private void tickLiveProgress() {
        if (!task.isRunning()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (MigrationRunItem item : task.getRunItems()) {
            long sourceRows = item.getSourceRowsLive();
            if (sourceRows >= 0 && item.getRows() != sourceRows) {
                item.setRows(sourceRows);
            }
            long copiedRows = item.getCopiedRowsLive();
            if (copiedRows >= 0 && item.getMigratedRows() != copiedRows) {
                item.setMigratedRows(copiedRows);
            }
            // 运行中的行实时耗时：当前时间 - 开始时间
            if (item.getStatus() == MigrationRunItem.Status.RUNNING && item.getStartMillis() > 0) {
                item.setDurationMillis(now - item.getStartMillis());
            }
            // 运行中的行实时进度：已复制行数 / 源表行数
            if (item.getStatus() == MigrationRunItem.Status.RUNNING && sourceRows > 0 && copiedRows >= 0) {
                double currentProgress = Math.min(100.0, copiedRows * 100.0 / sourceRows);
                if (item.getProgress() != currentProgress) {
                    item.setProgress(currentProgress);
                }
            }
            // 运行中的行实时速度：已迁移行数 / 已耗时
            if (item.getStatus() == MigrationRunItem.Status.RUNNING
                    && copiedRows > 0 && item.getStartMillis() > 0) {
                item.setSpeed(MigrationTaskRunner.computeSpeed(copiedRows, item.getStartMillis(), now));
            }
        }
    }

    private Button createFilterButton(boolean success) {
        Button button = new Button();
        button.getStyleClass().addAll("result-filter-button",
                success ? "result-filter-success" : "result-filter-failure");
        button.setFocusTraversable(false);
        Region dot = new Region();
        dot.getStyleClass().addAll("result-filter-dot",
                success ? "result-filter-dot-success" : "result-filter-dot-failure");
        button.setGraphic(dot);
        button.setOnAction(e -> {
            FilterMode next = filterMode == (success ? FilterMode.SUCCESS : FilterMode.FAILURE)
                    ? FilterMode.ALL
                    : (success ? FilterMode.SUCCESS : FilterMode.FAILURE);
            setFilterMode(next);
        });
        return button;
    }

    private Button createVerifyFailureFilterButton() {
        Button button = new Button();
        button.getStyleClass().addAll("result-filter-button", "result-filter-failure");
        button.setFocusTraversable(false);
        Region dot = new Region();
        dot.getStyleClass().add("result-filter-dot");
        dot.setStyle("-fx-background-color: -color-warning-fg;");
        button.setGraphic(dot);
        button.setOnAction(e -> {
            FilterMode next = filterMode == FilterMode.VERIFY_FAILURE
                    ? FilterMode.ALL : FilterMode.VERIFY_FAILURE;
            setFilterMode(next);
        });
        return button;
    }

    private void setFilterMode(FilterMode mode) {
        filterMode = mode;
        applyFilter();
        refreshProgress();
    }

    /**
     * 编辑保存后模拟点击当前激活的结果筛选按钮，使其切回未激活状态。
     */
    private void deactivateActiveResultFilter() {
        Button activeButton = switch (filterMode) {
            case SUCCESS -> successFilterButton;
            case FAILURE -> failureFilterButton;
            case VERIFY_FAILURE -> verifyFailureFilterButton;
            case ALL -> null;
        };
        if (activeButton != null) {
            activeButton.fire();
        }
    }

    private void refreshFilterButtons(long success, long failed, long verifyFailed) {
        if (successFilterButton != null) {
            successFilterButton.setText(
                    I18n.t("migration.status.success", "Success") + " " + success);
        }
        if (failureFilterButton != null) {
            failureFilterButton.setText(
                    I18n.t("migration.status.failed", "Failed") + " " + failed);
        }
        if (verifyFailureFilterButton != null) {
            verifyFailureFilterButton.setText(
                    I18n.t("migration.verify.failed", "校验失败") + " " + verifyFailed);
        }
        applyFilter();
    }

    private void applyFilter() {
        if (filteredItems == null) {
            return;
        }
        String needle = objectFilterField.getText() == null
                ? "" : objectFilterField.getText().trim().toLowerCase(java.util.Locale.ROOT);
        filteredItems.setPredicate(item -> {
            boolean statusMatch = switch (filterMode) {
                case ALL -> true;
                case SUCCESS -> item != null && item.getStatus() == MigrationRunItem.Status.SUCCESS;
                case FAILURE -> item != null && item.getStatus() == MigrationRunItem.Status.FAILED;
                case VERIFY_FAILURE -> item != null
                        && item.getVerifyState() == MigrationRunItem.VerifyState.FAILED;
            };
            if (!statusMatch) {
                return false;
            }
            if (needle.isEmpty()) {
                return true;
            }
            return item.getName() != null
                    && item.getName().toLowerCase(java.util.Locale.ROOT).contains(needle);
        });
        if (successFilterButton != null) {
            successFilterButton.getStyleClass().remove("result-filter-active");
            if (filterMode == FilterMode.SUCCESS) {
                successFilterButton.getStyleClass().add("result-filter-active");
            }
        }
        if (failureFilterButton != null) {
            failureFilterButton.getStyleClass().remove("result-filter-active");
            if (filterMode == FilterMode.FAILURE) {
                failureFilterButton.getStyleClass().add("result-filter-active");
            }
        }
        if (verifyFailureFilterButton != null) {
            verifyFailureFilterButton.getStyleClass().remove("result-filter-active");
            if (filterMode == FilterMode.VERIFY_FAILURE) {
                verifyFailureFilterButton.getStyleClass().add("result-filter-active");
            }
        }
    }

    /** 按迁移对象类型汇总成功/失败数量；详情按钮与任务右键菜单共用。 */
    public static void showMigrationStatistics(MigrationTask task) {
        if (task == null) {
            return;
        }
        MigrationTaskRunner.restoreLatestRunItems(task);
        EnumMap<MigrationObjectRef.Kind, long[]> statistics =
                new EnumMap<>(MigrationObjectRef.Kind.class);
        long migratedRows = 0;
        for (MigrationRunItem item : task.getRunItems()) {
            if (item == null || item.getKind() == null) {
                continue;
            }
            migratedRows += Math.max(0L, item.getMigratedRows());
            long[] counts = statistics.computeIfAbsent(item.getKind(), key -> new long[2]);
            if (item.getStatus() == MigrationRunItem.Status.SUCCESS) {
                counts[0]++;
            } else if (item.getStatus() == MigrationRunItem.Status.FAILED) {
                counts[1]++;
            }
        }

        VBox content = new VBox(12);
        content.setPadding(new Insets(8, 12, 8, 12));
        content.getStyleClass().add("bg-content");
        if (statistics.isEmpty()) {
            content.getChildren().addAll(
                    new Label(I18n.t("migration.detail.stats.empty", "暂无可统计数据")),
                    buildStatisticsTypeMapping(task));
        } else {
            long successTotal = statistics.values().stream()
                    .mapToLong(counts -> counts[0]).sum();
            long failedTotal = statistics.values().stream()
                    .mapToLong(counts -> counts[1]).sum();
            long completedTotal = successTotal + failedTotal;
            double successRate = completedTotal == 0
                    ? 0 : successTotal * 100.0 / completedTotal;

            HBox summary = new HBox(16,
                    styledStatisticLabel(
                            String.format(I18n.t(
                                    "migration.detail.stats.success_total",
                                    "成功总数：%d"), successTotal),
                            "migration-stats-success-text"),
                    styledStatisticLabel(
                            String.format(I18n.t(
                                    "migration.detail.stats.failed_total",
                                    "失败总数：%d"), failedTotal),
                            "migration-stats-failure-text"),
                    styledStatisticLabel(
                            String.format(I18n.t(
                                    "migration.detail.stats.total_count",
                                    "总数：%d"), completedTotal),
                            "migration-stats-total-text"),
                    styledStatisticLabel(
                            String.format(I18n.t(
                                    "migration.detail.stats.success_rate",
                                    "成功率：%.1f%%"), successRate),
                            "migration-stats-rate-text"),
                    styledStatisticLabel(
                            String.format(I18n.t(
                                    "migration.detail.stats.migrated_rows",
                                    "迁移行数：%d"),
                                    migratedRows),
                            "migration-stats-rows-text"),
                    styledStatisticLabel(
                            executionDurationText(task),
                            "migration-stats-duration-text"));
            summary.setAlignment(Pos.CENTER_LEFT);

            content.getChildren().addAll(
                    summary,
                    buildStatisticsTable(statistics),
                    buildStatisticsTypeMapping(task));
        }

        StackPane contentRoot = new StackPane(content);
        StackPane popupNoticePane = new StackPane();
        popupNoticePane.setMouseTransparent(true);
        popupNoticePane.setPickOnBounds(false);
        StackPane.setAlignment(popupNoticePane, Pos.TOP_CENTER);
        StackPane.setMargin(popupNoticePane, new Insets(8, 8, 0, 8));
        Button screenshotButton = new Button();
        screenshotButton.setGraphic(IconFactory.group(IconPaths.MAIN_SNAPSHOT, 0.35));
        screenshotButton.setFocusTraversable(false);
        screenshotButton.setId("codearea-camera-button");
        Tooltip screenshotTip = new Tooltip();
        screenshotTip.textProperty().bind(
                I18n.bind("migration.detail.stats.screenshot", "截图"));
        screenshotButton.setTooltip(screenshotTip);
        screenshotButton.setOnAction(event -> SnapshotUtil.snapshotNode(content, popupNoticePane));
        contentRoot.getChildren().addAll(popupNoticePane, screenshotButton);
        StackPane.setAlignment(screenshotButton, Pos.TOP_RIGHT);
        StackPane.setMargin(screenshotButton, new Insets(2, 6, 0, 0));

        ButtonType closeButton = new ButtonType(
                I18n.t("migration.button.close", "关闭"),
                ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.createContentDialog(
                String.format(I18n.t("migration.detail.stats.title", "迁移统计 - %s"),
                        task.getName()),
                contentRoot, 900, Region.USE_COMPUTED_SIZE, closeButton).showAndWait();
    }

    private static HBox buildStatisticsTypeMapping(MigrationTask task) {
        Connect source = findConnect(task.getSourceId());
        Connect target = findConnect(task.getTargetId());
        Label sourceType = statisticsTypeLabel(
                source, task.getSourceSqlmode());
        Label targetType = statisticsTypeLabel(
                target, task.getTargetSqlmode());
        Label arrow = new Label("→");
        HBox row = new HBox(8, sourceType, arrow, targetType);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static Label statisticsTypeLabel(Connect connect, String sqlmode) {
        Label label = new Label(connect == null
                ? "?"
                : typeWithSavedSqlMode(connect.getDbtype(), sqlmode));
        label.setContentDisplay(ContentDisplay.LEFT);
        label.setGraphicTextGap(6);
        if (connect != null && connect.getDbtype() != null) {
            label.setGraphic(DatabaseConnectionIcons.createDatabaseTypeGraphic(
                    connect.getDbtype()));
        }
        return label;
    }

    private static Label styledStatisticLabel(String text, String styleClass) {
        Label label = new Label(text);
        label.getStyleClass().addAll("migration-stats-summary", styleClass);
        return label;
    }

    private static CustomTableView<MigrationTypeStatistics> buildStatisticsTable(
            Map<MigrationObjectRef.Kind, long[]> statistics) {
        ObservableList<MigrationTypeStatistics> rows = FXCollections.observableArrayList();
        for (MigrationObjectRef.Kind kind : MIGRATION_KIND_ORDER) {
            long[] counts = statistics.get(kind);
            if (counts != null) {
                rows.add(new MigrationTypeStatistics(kind, counts[0], counts[1]));
            }
        }
        long successTotal = statistics.values().stream()
                .mapToLong(counts -> counts[0]).sum();
        long failedTotal = statistics.values().stream()
                .mapToLong(counts -> counts[1]).sum();
        rows.add(new MigrationTypeStatistics(null, successTotal, failedTotal));

        CustomTableView<MigrationTypeStatistics> table = new CustomTableView<>();
        table.getStyleClass().addAll("edge-to-edge-table", "bg-content");
        table.setItems(rows);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        table.setFixedCellSize(28);
        double tableHeight = 44 + Math.max(1, rows.size()) * 28;
        table.setMinHeight(tableHeight);
        table.setPrefHeight(tableHeight);
        table.setMaxHeight(tableHeight);
        table.setSortPolicy(param -> false);

        TableColumn<MigrationTypeStatistics, String> kindColumn = new TableColumn<>();
        kindColumn.textProperty().bind(
                I18n.bind("migration.detail.stats.column.kind", "数据类型"));
        kindColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> cell.getValue().kind() == null
                        ? I18n.t("migration.detail.stats.total_row", "总计")
                        : kindLabel(cell.getValue().kind()),
                I18n.localeProperty()));
        kindColumn.setCellFactory(column -> new CustomTableCell<>());
        kindColumn.setPrefWidth(180);

        TableColumn<MigrationTypeStatistics, String> successColumn = new TableColumn<>();
        successColumn.textProperty().bind(
                I18n.bind("migration.detail.stats.column.success", "成功"));
        successColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> formatMigrationNumber(cell.getValue().success())));
        successColumn.setCellFactory(column -> new CustomTableCell<>());
        successColumn.setPrefWidth(100);

        TableColumn<MigrationTypeStatistics, String> failedColumn = new TableColumn<>();
        failedColumn.textProperty().bind(
                I18n.bind("migration.detail.stats.column.failed", "失败"));
        failedColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> formatMigrationNumber(cell.getValue().failed())));
        failedColumn.setCellFactory(column -> new CustomTableCell<>());
        failedColumn.setPrefWidth(100);

        TableColumn<MigrationTypeStatistics, String> totalColumn = new TableColumn<>();
        totalColumn.textProperty().bind(
                I18n.bind("migration.detail.stats.column.total", "总数"));
        totalColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> formatMigrationNumber(cell.getValue().total())));
        totalColumn.setCellFactory(column -> new CustomTableCell<>());
        totalColumn.setPrefWidth(100);

        TableColumn<MigrationTypeStatistics, String> rateColumn = new TableColumn<>();
        rateColumn.textProperty().bind(
                I18n.bind("migration.detail.stats.column.success_rate", "成功率"));
        rateColumn.setCellValueFactory(cell -> Bindings.createStringBinding(
                () -> String.format("%.1f%%", cell.getValue().successRate())));
        rateColumn.setCellFactory(column -> new MigrationSuccessRateCell());
        rateColumn.setPrefWidth(190);

        table.getColumns().addAll(List.of(
                kindColumn, totalColumn, successColumn, failedColumn, rateColumn));
        table.getColumns().forEach(column -> {
            column.setReorderable(false);
            column.setSortable(false);
        });
        return table;
    }

    // ==================================================================
    // 错误详情弹窗
    // ==================================================================

    /** 双击错误单元格：单框展示出错 SQL + 具体错误（SQL 在前、错误在后；SQL 仅本次运行内存中有）。 */
    private static void showErrorDetail(MigrationRunItem item) {
        String sql = item.getErrorSql() == null ? "" : item.getErrorSql().trim();
        String error = item.getErrorMessage() == null ? "" : item.getErrorMessage();
        String code = item.getErrorCode() == null ? "" : item.getErrorCode().trim();
        // 错误号及错误信息（历史恢复的行错误号已并入错误文本，无需重复拼接）
        String codeAndError = code.isEmpty() ? error : code + ": " + error;
        String sqlLabel = I18n.t("migration.detail.error_sql", "Error SQL:");
        String content = sql.isEmpty() ? codeAndError
                : (codeAndError.isEmpty() ? sqlLabel + "\n" + sql
                        : codeAndError + "\n\n" + sqlLabel + "\n" + sql);
        TextArea area = new TextArea(content);
        area.setEditable(false);
        area.setWrapText(true);
        // 错误详情只读：右键菜单仅保留复制
        CustomShortcutMenuItem copyMenuItem = MenuItemUtil.createMenuItemI18n(
                "menu.copy", "Ctrl+C", IconFactory.group(IconPaths.COPY, 0.7));
        copyMenuItem.setOnAction(event -> area.copy());
        javafx.scene.control.ContextMenu contextMenu =
                new CustomContextMenu(copyMenuItem);
        contextMenu.setOnShowing(event -> {
            copyMenuItem.setDisable(area.getSelectedText().isEmpty());
        });
        area.setContextMenu(contextMenu);

        ButtonType closeButton = new ButtonType(
                I18n.t("migration.button.close", "Close"), ButtonBar.ButtonData.OK_DONE);
        String title = String.format(I18n.t("migration.detail.error_title", "Error Details - %s"),
                item.getName());
        AlertUtil.createContentDialog(title, area, 560, 320, closeButton).showAndWait();
    }

    /** 双击校验失败行：只读展示校验结论与校验明细（摘要数值、行数或异常原因）。 */
    private static void showVerifyResultDetail(MigrationRunItem item) {
        String summary = item.getChecksum() == null ? "" : item.getChecksum().trim();
        String detail = item.getVerifyDetail() == null ? "" : item.getVerifyDetail().trim();
        StringBuilder content = new StringBuilder();
        content.append(I18n.t("migration.verify.failed", "校验失败"));
        if (!summary.isEmpty()) content.append(": ").append(summary);
        if (!detail.isEmpty()) content.append("\n\n").append(detail);
        TextArea area = new TextArea(content.toString());
        area.setEditable(false);
        area.setWrapText(true);
        CustomShortcutMenuItem copyMenuItem = MenuItemUtil.createMenuItemI18n(
                "menu.copy", "Ctrl+C", IconFactory.group(IconPaths.COPY, 0.7));
        copyMenuItem.setOnAction(event -> area.copy());
        javafx.scene.control.ContextMenu contextMenu = new CustomContextMenu(copyMenuItem);
        contextMenu.setOnShowing(event ->
                copyMenuItem.setDisable(area.getSelectedText().isEmpty()));
        area.setContextMenu(contextMenu);

        ButtonType closeButton = new ButtonType(
                I18n.t("migration.button.close", "Close"), ButtonBar.ButtonData.OK_DONE);
        String title = String.format(I18n.t("migration.detail.verify_result_title", "校验结果 - %s"),
                item.getName());
        AlertUtil.createContentDialog(title, area, 600, 380, closeButton).showAndWait();
    }

    // ==================================================================
    // i18n 文本
    // ==================================================================

    private static String kindLabel(MigrationObjectRef.Kind kind) {
        if (kind == null) {
            return "";
        }
        return switch (kind) {
            case TABLE -> I18n.t("migration.kind.table", "Table");
            case VIEW -> I18n.t("migration.kind.view", "View");
            case SEQUENCE -> I18n.t("migration.kind.sequence", "Sequence");
            case SYNONYM -> I18n.t("migration.kind.synonym", "Synonym");
            case TRIGGER -> I18n.t("migration.kind.trigger", "Trigger");
            case FUNCTION -> I18n.t("migration.kind.function", "Function");
            case PROCEDURE -> I18n.t("migration.kind.procedure", "Procedure");
            case PACKAGE -> I18n.t("migration.kind.package", "Package");
            case TYPE -> I18n.t("migration.kind.type", "Type");
            case INDEX -> I18n.t("migration.kind.index", "Index");
            case FOREIGN_KEY -> I18n.t("migration.kind.foreign_key", "Foreign Key");
            case QUEUE -> I18n.t("migration.kind.queue", "Queue");
            case JOB -> I18n.t("migration.kind.job", "Job");
            case ALL -> I18n.t("migration.kind.all", "All");
        };
    }

    private static String statusLabel(MigrationRunItem.Status status) {
        if (status == null) {
            return "";
        }
        return switch (status) {
            case PENDING -> I18n.t("migration.status.pending", "Pending");
            case RUNNING -> I18n.t("migration.status.running", "Running");
            case SUCCESS -> I18n.t("migration.status.success", "Success");
            case FAILED -> I18n.t("migration.status.failed", "Failed");
            case CANCELLED -> I18n.t("migration.status.cancelled", "Cancelled");
        };
    }
}
