package com.dbboys.ui.controller;

import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.MetadataRepository;
import com.dbboys.core.PlatformCapability;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.db.MetadataLoadTimeout;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.ConnectionPropertyUtil;
import com.dbboys.ui.icon.DatabaseConnectionIcons;
import com.dbboys.model.Connect;
import com.dbboys.model.Database;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.MigrationTask;
import com.dbboys.model.Schema;
import com.dbboys.model.TreeData;
import com.dbboys.service.BackgroundSqlService;
import com.dbboys.service.migration.MigrationConnectInfo;
import com.dbboys.service.migration.type.CharacterLengthDefaults;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.dialog.CustomWindowFrameUtil;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Separator;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Screen;
import javafx.stage.Window;
import javafx.util.StringConverter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * 数据迁移任务编辑器对话框（纯代码范式，参照 {@link SshConnectDialogController}）。
 * <p>
 * 一个任务只迁一个源库/模式：三层结构（DATABASE_SCHEMA）选一个库下的一个模式，
 * 两层结构选一个库（DATABASE）或一个模式（SCHEMA，源库位置显示模式列表）。
 * 源范围选定后下方按对象类型列出数量，用户勾选要迁移的类型；
 * 每种类型默认"全部"，可"自定义"挑选具体对象。
 * "迁移数据"旁的"编辑"按钮弹出自定义数据映射对话框（见 {@link MigrationMappingDialogController}）。
 * <p>
 * 编辑结果只写回传入（或新建的）{@link MigrationTask}，不落库，由调用方持久化。
 * 对象 ref 定位约定：DATABASE 模型 catalog=库名、schema=null；SCHEMA 模型 catalog=模式名、
 * schema=null；DATABASE_SCHEMA 模型 catalog=库名、schema=模式名。
 * 元数据读取全部走独立复制 Connect 会话，不用主树连接。刷新时一次性读取完整对象列表，
 * 数量直接取列表大小；保存任务时对象写入迁移明细，首次打开任务不再查询源库列表。
 */
public class MigrationDialogController {
    private static final Logger log = LogManager.getLogger(MigrationDialogController.class);
    private static final Comparator<MigrationObjectRef> MIGRATION_OBJECT_ORDER =
            Comparator.comparing(MigrationDialogController::sortableName,
                            String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(MigrationDialogController::sortableName)
                    .thenComparing(ref -> ref.parent() == null ? "" : ref.parent(),
                            String.CASE_INSENSITIVE_ORDER);
    private static final double DIALOG_W = 720;
    private static final double DIALOG_MIN_W = 558;
    private static final double DIALOG_H = 612;
    private static final double DIALOG_MIN_H = 480;
    private static final double TYPE_SELECTION_WIDTH = 300;
    private static final double SETTING_INPUT_WIDTH = 100;
    private static final double CHARACTER_LENGTH_INPUT_WIDTH = 49;
    private static final double CHARACTER_TYPE_INPUT_WIDTH = 57;
    private static final double OPTION_LABEL_WIDTH = 90;
    private static final double SOURCE_READ_LABEL_WIDTH = OPTION_LABEL_WIDTH;

    private Stage dialogStage;
    private TextField nameField;
    private ComboBox<Connect> sourceChoiceBox;
    private ComboBox<Connect> targetChoiceBox;
    private ChoiceBox<String> sourceDbChoiceBox;
    private ChoiceBox<String> sourceSchemaChoiceBox;
    private ChoiceBox<String> targetDbChoiceBox;
    private ChoiceBox<String> targetSchemaChoiceBox;
    private Label sourceDbLabel;
    private Label sourceSchemaLabel;
    private Label targetDbLabel;
    private Label targetSchemaLabel;
    // 源/目标数据库类型（+sqlmode）显示：dbtype 即时上屏，sqlmode 后台探测补齐
    private Label sourceDbTypeValue;
    private Label targetDbTypeValue;
    private int sourceDbTypeProbeGeneration;
    private int targetDbTypeProbeGeneration;
    private CheckBox ddlCheckBox;
    private CheckBox dataCheckBox;
    private CheckBox truncateCheckBox;
    private CheckBox overwriteCheckBox;
    private CheckBox verifyRowsCheckBox;
    private CheckBox verifyDataCheckBox;
    private CheckBox tableCheckBox;
    private TextField readThreadCountField;
    private TextField writeThreadCountField;
    private TextField commitBatchSizeField;
    private ComboBox<String> characterLengthChangeComboBox;
    private TextField charMaxLengthField;
    private TextField charOverflowTypeField;
    private CheckBox charOverflowIncludeLengthCheckBox;
    private TextField varcharMaxLengthField;
    private TextField varcharOverflowTypeField;
    private CheckBox varcharOverflowIncludeLengthCheckBox;
    private Button editMappingButton;
    private Button saveButton;
    private VBox typeRowsBox;
    private final Set<String> maskTableNames = new LinkedHashSet<>();
    private CheckBox selectAllTypesCheckBox;

    /** 各支持对象类型的选择状态（随源连接/平台重建）。 */
    private final List<TypeSelection> typeSelections = new ArrayList<>();
    /** 任务级类型映射（源类型→目标类型），编辑回显自 task，保存时写回。 */
    private Map<String, String> mappings = new LinkedHashMap<>();
    /** 用户主动清空映射列表时，本次迁移保留源类型。 */
    private boolean skipTypeMapping;
    /** 用户从映射列表删除的源类型；这些类型保持源端声明。 */
    private Set<String> excludedMappingTypes = new LinkedHashSet<>();
    /** 当前映射列表对应的源/目标连接、数据库类型和 SQLMODE。 */
    private String mappingScopeKey;

    /** 正在编辑的任务；null 表示新建。 */
    private MigrationTask editingTask;
    /** 保存结果（startRequested 区分 保存/保存并启动）；取消为 null。 */
    private MigrationTask resultTask;
    private boolean startRequested;
    /** 初始回显期间不清理 echo 状态。 */
    private boolean applyingEcho;
    /** 编辑回显的源/目标库模式（优先于"与连接同名"的默认选中）。 */
    private String echoSourceCatalog;
    private String echoSourceSchema;
    private String echoTargetDatabase;
    private String echoTargetSchema;
    /** 当前自定义挑选所属的源范围 key（scope 变更后旧挑选失效）。 */
    private String picksScopeKey;
    /** 对象列表加载代数：源范围变化时取消旧任务并丢弃其回调。 */
    private int objectListLoadGeneration;
    /** 当前源范围完整对象列表（类型 → 对象引用）。 */
    private final Map<MigrationObjectRef.Kind, List<MigrationObjectRef>> objectLists =
            new EnumMap<>(MigrationObjectRef.Kind.class);
    private int objectListSourceId = -1;
    private String objectListCatalog;
    private String objectListSchema;
    private boolean objectListsLoaded;
    private boolean sourceObjectListLoading;
    private int sourceCatalogGeneration;
    private int sourceSchemaGeneration;
    private Future<?> sourceCatalogFuture;
    private Future<?> sourceSchemaFuture;
    private int targetCatalogGeneration;
    private int targetSchemaGeneration;
    private Future<?> targetCatalogFuture;
    private Future<?> targetSchemaFuture;
    private boolean sourceConnectionBusy;
    private boolean sourceShowDb = true;
    private boolean sourceShowSchema = true;
    private boolean targetConnectionBusy;
    private boolean targetShowDb = true;
    private boolean targetShowSchema = true;
    private boolean sourceConnectionFailureShown;
    private boolean targetConnectionFailureShown;
    private Future<?> sourceObjectListFuture;
    private final AtomicReference<Connection> sourceCatalogConnection = new AtomicReference<>();
    private final AtomicReference<Connection> sourceSchemaConnection = new AtomicReference<>();
    private final AtomicReference<Connection> sourceObjectListConnection = new AtomicReference<>();
    /** GBase 8s 等按库保存 DB_LOCALE；切换库时必须同步更新会话属性。 */
    private final Map<String, String> sourceDatabaseLocales = new LinkedHashMap<>();
    private final Map<String, String> targetDatabaseLocales = new LinkedHashMap<>();
    /** 编辑任务打开时只恢复本地总数；用户变更源范围或点击刷新按钮时才获取对象列表。 */
    private boolean manualCountRefreshOnly;
    /** 索引/外键/触发器按宿主表过滤的加载代数与当前范围缓存。 */
    private int parentSelectionGeneration;
    private String parentSelectionScopeKey;
    private String initialDetailScopeKey;
    private boolean suppressParentSelectionSync;
    private final Map<MigrationObjectRef.Kind, Map<String, String>> parentObjectCache =
            new EnumMap<>(MigrationObjectRef.Kind.class);
    private String sourceTaskSqlmode = "";
    private String targetTaskSqlmode = "";
    private String lastCharDefaultsScopeKey;
    private int charDefaultsGeneration;

    /**
     * 打开任务编辑器。taskOrNull=null 为新建；返回配置好的任务（不落库，由调用方持久化），
     * 取消/关闭返回 null。点了"保存并启动"时 {@link #isStartRequested()} 为 true。
     */
    public MigrationTask showAndWait(MigrationTask taskOrNull, List<Connect> connects) {
        long dialogStarted = System.nanoTime();
        log.info("Migration dialog open requested: taskId={}, thread={}",
                taskOrNull == null ? null : taskOrNull.getId(),
                Thread.currentThread().getName());
        cancelSourceCatalogLoad();
        cancelSourceSchemaLoad();
        cancelTargetCatalogLoad();
        cancelTargetSchemaLoad();
        cancelSourceObjectListLoad();
        objectLists.clear();
        objectListsLoaded = false;
        objectListSourceId = -1;
        objectListCatalog = null;
        objectListSchema = null;
        editingTask = taskOrNull;
        initialDetailScopeKey = taskOrNull == null
                ? null : taskSourceScopeKey(taskOrNull);
        resultTask = null;
        startRequested = false;
        mappings = new LinkedHashMap<>();
        skipTypeMapping = false;
        excludedMappingTypes = new LinkedHashSet<>();
        mappingScopeKey = null;
        picksScopeKey = null;
        sourceTaskSqlmode = taskOrNull == null ? "" : taskOrNull.getSourceSqlmode();
        targetTaskSqlmode = taskOrNull == null ? "" : taskOrNull.getTargetSqlmode();
        lastCharDefaultsScopeKey = null;
        charDefaultsGeneration = 0;
        manualCountRefreshOnly = taskOrNull != null && taskOrNull.getId() != 0;

        dialogStage = new Stage();
        long buildStarted = System.nanoTime();
        DialogPane dialogPane = buildDialogPane(connects == null ? List.of() : connects);
        log.info("Migration dialog pane built: taskId={}, elapsedMs={}",
                taskOrNull == null ? null : taskOrNull.getId(),
                elapsedMillis(buildStarted));
        Rectangle2D screenBounds = availableScreenBounds();
        double availableWidth = Math.max(320, screenBounds.getWidth() - 32);
        double availableHeight = Math.max(320, screenBounds.getHeight() - 32);
        double dialogWidth = Math.min(DIALOG_W, availableWidth);
        double dialogHeight = Math.min(DIALOG_H, availableHeight);
        int titleBarHeight = 28;
        double minimumHeight = Math.max(320,
                Math.min(DIALOG_MIN_H, dialogHeight));
        dialogPane.setMinSize(
                Math.min(DIALOG_MIN_W, dialogWidth),
                Math.max(280, minimumHeight - titleBarHeight));
        dialogPane.setPrefSize(
                dialogWidth, Math.max(280, dialogHeight - titleBarHeight));
        dialogPane.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        CustomWindowFrameUtil.createModalPopup(
                dialogStage,
                I18n.bind("migration.title", "Data Migration"),
                dialogPane,
                dialogWidth,
                dialogHeight,
                false);
        dialogStage.setResizable(false);
        dialogStage.sizeToScene();

        dialogStage.setOnShown(event -> Platform.runLater(
                () -> centerOnScreen(dialogStage, screenBounds)));
        dialogStage.setOnHidden(event -> {
            log.info("Migration dialog hidden: taskId={}, elapsedSinceOpenMs={}",
                    taskOrNull == null ? null : taskOrNull.getId(),
                    elapsedMillis(dialogStarted));
            cancelSourceCatalogLoad();
            cancelSourceSchemaLoad();
            cancelTargetCatalogLoad();
            cancelTargetSchemaLoad();
            cancelSourceObjectListLoad();
        });
        log.info("Migration dialog showing modal: taskId={}, elapsedSinceOpenMs={}",
                taskOrNull == null ? null : taskOrNull.getId(),
                elapsedMillis(dialogStarted));
        dialogStage.showAndWait();
        log.info("Migration dialog closed: taskId={}, elapsedMs={}",
                taskOrNull == null ? null : taskOrNull.getId(),
                elapsedMillis(dialogStarted));
        return resultTask;
    }

    /** 是否点了"保存并启动"（仅在 {@link #showAndWait} 返回非 null 时有意义）。 */
    public boolean isStartRequested() {
        return startRequested;
    }

    /** 是否新建任务（未持久化过）：新建入口传入的是 id=0 的新对象，编辑入口为已持久化任务。 */
    private boolean isNewTask() {
        return editingTask == null || editingTask.getId() == 0;
    }

    private static Rectangle2D availableScreenBounds() {
        Window owner = AppState.getWindow();
        if (owner != null && owner.isShowing()) {
            List<Screen> screens = Screen.getScreensForRectangle(
                    owner.getX(), owner.getY(),
                    owner.getWidth(), owner.getHeight());
            if (!screens.isEmpty()) {
                return screens.get(0).getVisualBounds();
            }
        }
        return Screen.getPrimary().getVisualBounds();
    }

    private static void centerOnScreen(
            Stage stage, Rectangle2D screenBounds) {
        double width = stage.getWidth();
        double height = stage.getHeight();
        stage.setX(screenBounds.getMinX()
                + Math.max(0, (screenBounds.getWidth() - width) / 2));
        stage.setY(screenBounds.getMinY()
                + Math.max(0, (screenBounds.getHeight() - height) / 2));
    }

    // ==================================================================
    // UI 构建
    // ==================================================================

    private DialogPane buildDialogPane(List<Connect> connects) {
        DialogPane dialogPane = new DialogPane();
        dialogPane.setHeader(null);
        VBox content = new VBox(8);
        content.setPadding(new Insets(10, 14, 10, 14));

        // ---- 顶部表单 ----
        GridPane form = new GridPane();
        form.setHgap(10);
        form.setVgap(6);
        ColumnConstraints leftLabel = new ColumnConstraints();
        leftLabel.setMinWidth(Region.USE_PREF_SIZE);
        ColumnConstraints leftInput = new ColumnConstraints();
        leftInput.setHgrow(Priority.ALWAYS);
        leftInput.setFillWidth(true);
        ColumnConstraints rightLabel = new ColumnConstraints();
        rightLabel.setMinWidth(Region.USE_PREF_SIZE);
        ColumnConstraints rightInput = new ColumnConstraints();
        rightInput.setHgrow(Priority.ALWAYS);
        rightInput.setFillWidth(true);
        form.getColumnConstraints().addAll(
                leftLabel, leftInput, rightLabel, rightInput);

        nameField = new TextField();
        nameField.setPrefWidth(260);
        sourceChoiceBox = connectChoiceBox();
        targetChoiceBox = connectChoiceBox();
        sourceDbChoiceBox = stringChoiceBox();
        sourceSchemaChoiceBox = stringChoiceBox();
        targetDbChoiceBox = stringChoiceBox();
        targetSchemaChoiceBox = stringChoiceBox();

        sourceChoiceBox.setItems(FXCollections.observableArrayList(connects));
        List<Connect> targetConnects = new ArrayList<>();
        for (Connect connect : connects) {
            if (connect == null || !Boolean.TRUE.equals(connect.getReadonly())) {
                targetConnects.add(connect);
            }
        }
        // 编辑旧任务时目标若已变成只读：仍保留当前目标，保证回显与保存不丢
        if (editingTask != null && editingTask.getTargetId() > 0) {
            boolean present = targetConnects.stream()
                    .anyMatch(c -> c != null && c.getId() == editingTask.getTargetId());
            if (!present) {
                for (Connect connect : connects) {
                    if (connect != null && connect.getId() == editingTask.getTargetId()) {
                        targetConnects.add(connect);
                        break;
                    }
                }
            }
        }
        targetChoiceBox.setItems(FXCollections.observableArrayList(targetConnects));

        Button sourceRefreshButton = connectionRefreshButton(() -> {
            invalidateObjectListState();
            reloadSourceCatalogs();
        });
        Button targetRefreshButton = connectionRefreshButton(this::reloadTargetCatalogs);
        HBox sourceConnectionBox = new HBox(4, sourceChoiceBox, sourceRefreshButton);
        HBox targetConnectionBox = new HBox(4, targetChoiceBox, targetRefreshButton);
        sourceConnectionBox.setAlignment(Pos.CENTER_LEFT);
        targetConnectionBox.setAlignment(Pos.CENTER_LEFT);

        Label nameLabel = boundLabel("migration.task.name", "Task Name");
        Label sourceLabel = boundLabel("migration.label.source_connection", "Source Connection");
        Label targetLabel = boundLabel("migration.label.target_connection", "Target Connection");
        // 源连接/目标连接的说明 label 加宽 10px（输入框相应收窄 10px，见 connectChoiceBox）
        sourceLabel.setPadding(new Insets(0, 10, 0, 0));
        targetLabel.setPadding(new Insets(0, 10, 0, 0));
        sourceDbLabel = boundLabel("migration.label.source_database", "Source Database");
        sourceSchemaLabel = boundLabel("migration.label.source_schema", "Source Schema");
        targetDbLabel = boundLabel("migration.label.target_database", "Target Database");
        targetSchemaLabel = boundLabel("migration.label.target_schema", "Target Schema");

        form.add(nameLabel, 0, 0);
        form.add(nameField, 1, 0, 3, 1);
        form.add(sourceLabel, 0, 1);
        form.add(sourceConnectionBox, 1, 1);
        form.add(targetLabel, 2, 1);
        form.add(targetConnectionBox, 3, 1);
        form.add(sourceDbLabel, 0, 2);
        form.add(sourceDbChoiceBox, 1, 2);
        form.add(targetDbLabel, 2, 2);
        form.add(targetDbChoiceBox, 3, 2);
        form.add(sourceSchemaLabel, 0, 3);
        form.add(sourceSchemaChoiceBox, 1, 3);
        form.add(targetSchemaLabel, 2, 3);
        form.add(targetSchemaChoiceBox, 3, 3);

        // ---- 源/目标数据库类型（模式行下方；有 sqlmode 的平台探测后一并显示）----
        Label sourceDbTypeLabel = boundLabel("migration.label.source_dbtype", "Source DB Type");
        Label targetDbTypeLabel = boundLabel("migration.label.target_dbtype", "Target DB Type");
        sourceDbTypeValue = new Label();
        targetDbTypeValue = new Label();
        form.add(sourceDbTypeLabel, 0, 4);
        form.add(sourceDbTypeValue, 1, 4);
        form.add(targetDbTypeLabel, 2, 4);
        form.add(targetDbTypeValue, 3, 4);
        Separator typeSeparator = new Separator();
        typeSeparator.getStyleClass().add("migration-type-separator");
        typeSeparator.setMaxWidth(Double.MAX_VALUE);
        form.add(typeSeparator, 0, 5, 4, 1);

        // ---- 中部：对象类型选择 ----
        Label objectsLabel = boundLabel("migration.label.objects", "Objects to Migrate");
        Button refreshObjectListButton = new Button();
        refreshObjectListButton.setGraphic(IconFactory.group(IconPaths.METADATA_REFRESH_ITEM, 0.63));
        refreshObjectListButton.getStyleClass().add("small");
        preventButtonShrink(refreshObjectListButton);
        Tooltip refreshObjectListTip = new Tooltip();
        refreshObjectListTip.textProperty().bind(
                I18n.bind("migration.editor.refresh_counts", "Refresh object list"));
        refreshObjectListButton.setTooltip(refreshObjectListTip);
        refreshObjectListButton.setOnAction(e -> {
            if (sourceScopeComplete()) {
                reloadObjectLists(true);
            }
        });
        selectAllTypesCheckBox = boundCheckBox(
                "migration.editor.select_all", "Select all", false);
        selectAllTypesCheckBox.setAllowIndeterminate(false);
        selectAllTypesCheckBox.setOnAction(e -> setAllTypeSelections(
                selectAllTypesCheckBox.isSelected()));
        HBox objectsHeader = new HBox(8, objectsLabel, selectAllTypesCheckBox,
                refreshObjectListButton);
        objectsHeader.setAlignment(Pos.CENTER_LEFT);
        typeRowsBox = new VBox(6);
        typeRowsBox.setPadding(new Insets(4, 0, 0, 12));

        // ---- 选项（对象列表右侧，与目标库标签同列）----
        Label optionsLabel = boundLabel("migration.label.options", "Options");
        ddlCheckBox = boundCheckBox("migration.check.ddl", "Migrate table structure (DDL)", true);
        dataCheckBox = boundCheckBox("migration.check.data", "Migrate data", true);
        // 默认勾选：清空表、覆盖目标已存在的对象
        truncateCheckBox = boundCheckBox("migration.check.truncate", "Clear table", true);
        overwriteCheckBox = boundCheckBox("migration.check.overwrite", "Overwrite existing tables", true);
        verifyRowsCheckBox = boundCheckBox("migration.check.verify_rows", "行数校验", true);
        verifyDataCheckBox = boundCheckBox("migration.check.verify_data", "数据校验", false);
        verifyDataCheckBox.selectedProperty().addListener((obs, oldVal, newVal) -> {
            if (Boolean.TRUE.equals(newVal)) {
                verifyRowsCheckBox.setSelected(true);
            }
        });
        editMappingButton = new Button();
        editMappingButton.setGraphic(IconFactory.group(IconPaths.RESULTSET_EDITABLE, 0.63));
        editMappingButton.getStyleClass().add("small");
        preventButtonShrink(editMappingButton);
        Tooltip mappingTip = new Tooltip();
        mappingTip.textProperty().bind(I18n.bind("migration.mapping.edit", "Edit"));
        editMappingButton.setTooltip(mappingTip);
        editMappingButton.setOnAction(e -> openMappingDialog());
        Label readThreadCountLabel = boundLabel("migration.label.read_threads", "Read threads");
        Label writeThreadCountLabel = boundLabel("migration.label.write_threads", "Write threads");
        Label commitBatchSizeLabel = boundLabel(
                "migration.label.commit_batch_size", "Rows per commit");
        Label characterLengthChangeLabel = boundLabel(
                "migration.label.character_length_change", "Character length change");
        Label charMaxLengthLabel = boundLabel("migration.label.char_max_length", "CHAR max");
        Label charOverflowTypeLabel = boundLabel(
                "migration.label.overflow_use", "Use when max exceeded");
        Label varcharMaxLengthLabel = boundLabel(
                "migration.label.varchar_max_length", "VARCHAR max");
        Label varcharOverflowTypeLabel = boundLabel(
                "migration.label.overflow_use", "Use when max exceeded");
        setFixedWidth(readThreadCountLabel, SOURCE_READ_LABEL_WIDTH);
        setOptionLabelWidth(writeThreadCountLabel);
        setOptionLabelWidth(commitBatchSizeLabel);
        setOptionLabelWidth(characterLengthChangeLabel);
        setFixedWidth(charMaxLengthLabel, SOURCE_READ_LABEL_WIDTH);
        setFixedWidth(varcharMaxLengthLabel, SOURCE_READ_LABEL_WIDTH);
        // 读/写线程数用普通输入框：默认 10，仅允许数字，保存时解析（非法输入回退 10）
        readThreadCountField = new TextField("10");
        readThreadCountField.setPrefWidth(SETTING_INPUT_WIDTH);
        readThreadCountField.setTextFormatter(new TextFormatter<>(change ->
                change.getControlNewText().matches("\\d*") ? change : null));
        writeThreadCountField = new TextField("10");
        writeThreadCountField.setPrefWidth(SETTING_INPUT_WIDTH);
        writeThreadCountField.setTextFormatter(new TextFormatter<>(change ->
                change.getControlNewText().matches("\\d*") ? change : null));
        commitBatchSizeField = new TextField("500");
        commitBatchSizeField.setPrefWidth(SETTING_INPUT_WIDTH);
        commitBatchSizeField.setTextFormatter(new TextFormatter<>(change ->
                change.getControlNewText().matches("\\d*") ? change : null));
        characterLengthChangeComboBox = new ComboBox<>(FXCollections.observableArrayList(
                "N/A", "100", "*2", "*4", "/2", "/4", "+10", "-10"));
        characterLengthChangeComboBox.setEditable(true);
        characterLengthChangeComboBox.getStyleClass().addAll(
                "choice-box-with-border", "migration-length-change-combo");
        characterLengthChangeComboBox.setPrefWidth(SETTING_INPUT_WIDTH);
        characterLengthChangeComboBox.getEditor().setTextFormatter(
                new TextFormatter<>(change -> change.getControlNewText()
                        .matches("[0-9*/+\\-NnAa]*") ? change : null));
        setCharacterLengthChangeValue("N/A");
        TextFormatter<String> maxLengthFormatter = new TextFormatter<>(change ->
                change.getControlNewText().matches("\\d*") ? change : null);
        charMaxLengthField = new TextField("");
        setFixedWidth(charMaxLengthField, CHARACTER_LENGTH_INPUT_WIDTH);
        charMaxLengthField.setTextFormatter(maxLengthFormatter);
        charOverflowTypeField = new TextField("");
        setFixedWidth(charOverflowTypeField, CHARACTER_TYPE_INPUT_WIDTH);
        charOverflowIncludeLengthCheckBox = boundCheckBox(
                "migration.check.include_length", "Length", true);
        varcharMaxLengthField = new TextField("");
        setFixedWidth(varcharMaxLengthField, CHARACTER_LENGTH_INPUT_WIDTH);
        varcharMaxLengthField.setTextFormatter(new TextFormatter<>(change ->
                change.getControlNewText().matches("\\d*") ? change : null));
        varcharOverflowTypeField = new TextField("");
        setFixedWidth(varcharOverflowTypeField, CHARACTER_TYPE_INPUT_WIDTH);
        varcharOverflowIncludeLengthCheckBox = boundCheckBox(
                "migration.check.include_length", "Length", true);
        Label mappingLabel = boundLabel("migration.label.mapping", "Mapping");
        mappingLabel.setLabelFor(editMappingButton);
        HBox mappingBox = new HBox(4, mappingLabel, editMappingButton);
        mappingBox.setAlignment(Pos.CENTER_LEFT);
        FlowPane ddlRow = new FlowPane(10, 6);
        ddlRow.getChildren().addAll(
                ddlCheckBox, dataCheckBox, truncateCheckBox, mappingBox);
        ddlRow.setAlignment(Pos.CENTER_LEFT);
        ddlRow.setPrefWrapLength(360);
        HBox overwriteRow = new HBox(10, overwriteCheckBox);
        overwriteRow.setAlignment(Pos.CENTER_LEFT);
        HBox verifyRow = new HBox(16, verifyRowsCheckBox, verifyDataCheckBox);
        verifyRow.setAlignment(Pos.CENTER_LEFT);
        Label verifyNoteLabel = boundLabel("migration.verify.note",
                "注意：带where条件或脱敏的表不校验行数及数据");
        verifyNoteLabel.setWrapText(true);
        verifyNoteLabel.setStyle("-fx-text-fill: -color-fg-muted; -fx-font-size: 12px;");
        HBox readThreadRow = new HBox(10, readThreadCountLabel, readThreadCountField);
        readThreadRow.setAlignment(Pos.CENTER_LEFT);
        HBox writeThreadRow = new HBox(10, writeThreadCountLabel, writeThreadCountField);
        writeThreadRow.setAlignment(Pos.CENTER_LEFT);
        HBox commitBatchRow = new HBox(10, commitBatchSizeLabel, commitBatchSizeField);
        commitBatchRow.setAlignment(Pos.CENTER_LEFT);
        HBox characterLengthChangeRow = new HBox(10,
                characterLengthChangeLabel, characterLengthChangeComboBox);
        characterLengthChangeRow.setAlignment(Pos.CENTER_LEFT);
        FlowPane charLengthRuleRow = new FlowPane(6, 4);
        charLengthRuleRow.getChildren().addAll(
                charMaxLengthLabel, charMaxLengthField,
                charOverflowTypeLabel, charOverflowTypeField,
                charOverflowIncludeLengthCheckBox);
        charLengthRuleRow.setAlignment(Pos.CENTER_LEFT);
        charLengthRuleRow.setPrefWrapLength(360);
        FlowPane varcharLengthRuleRow = new FlowPane(6, 4);
        varcharLengthRuleRow.getChildren().addAll(
                varcharMaxLengthLabel, varcharMaxLengthField,
                varcharOverflowTypeLabel, varcharOverflowTypeField,
                varcharOverflowIncludeLengthCheckBox);
        varcharLengthRuleRow.setAlignment(Pos.CENTER_LEFT);
        varcharLengthRuleRow.setPrefWrapLength(360);
        Button resetButton = new Button();
        resetButton.setGraphic(IconFactory.group(IconPaths.METADATA_REFRESH_ITEM, 0.63));
        resetButton.getStyleClass().addAll("small", "migration-reset-button");
        preventButtonShrink(resetButton);
        Tooltip resetTip = new Tooltip();
        resetTip.textProperty().bind(
                I18n.bind("migration.button.reset", "Reset"));
        resetButton.setTooltip(resetTip);
        resetButton.setOnAction(e -> resetMigrationSettings());
        HBox optionsHeader = new HBox(6, optionsLabel, resetButton);
        optionsHeader.setAlignment(Pos.CENTER_LEFT);
        VBox optionsContent = new VBox(8, ddlRow, overwriteRow,
                readThreadRow, writeThreadRow, commitBatchRow,
                characterLengthChangeRow, charLengthRuleRow, varcharLengthRuleRow,
                verifyRow, verifyNoteLabel);
        optionsContent.setPadding(new Insets(4, 0, 0, 0));

        form.add(objectsHeader, 0, 6, 2, 1);
        form.add(optionsHeader, 2, 6, 2, 1);
        form.add(typeRowsBox, 0, 7, 2, 1);
        form.add(optionsContent, 2, 7, 2, 1);
        VBox.setVgrow(typeRowsBox, Priority.ALWAYS);
        GridPane.setVgrow(typeRowsBox, Priority.ALWAYS);

        VBox.setVgrow(form, Priority.ALWAYS);
        content.getChildren().add(form);
        dialogPane.setContent(content);

        // ---- 联动 ----
        sourceChoiceBox.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            if (!applyingEcho) {
                echoSourceCatalog = null;
                echoSourceSchema = null;
                invalidateObjectListState();
            }
            reloadSourceCatalogs();
            refreshSourceDbTypeLabel();
            refreshMappingScope();
            scheduleCharacterLengthDefaultsRule(false);
        });
        sourceDbChoiceBox.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            if (!applyingEcho) {
                echoSourceCatalog = null;
                echoSourceSchema = null;
                cancelSourceSchemaLoad();
            }
            Connect source = sourceChoiceBox.getValue();
            if (source != null && n != null && isCatalogSchemaModel(source)) {
                loadSourceSchemas(n);
            }
            cancelSourceObjectListLoad();
            reloadObjectLists(!applyingEcho);
            refreshSourceDbTypeLabel();
            scheduleCharacterLengthDefaultsRule(false);
        });
        sourceSchemaChoiceBox.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            if (!applyingEcho) {
                echoSourceSchema = null;
            }
            cancelSourceObjectListLoad();
            reloadObjectLists(!applyingEcho);
            // SCHEMA 模型（Oracle/Dameng）的源范围在模式行，变更同样刷新类型显示
            refreshSourceDbTypeLabel();
        });
        targetChoiceBox.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            if (!applyingEcho) {
                echoTargetDatabase = null;
                echoTargetSchema = null;
            }
            reloadTargetCatalogs();
            refreshMappingEditButton();
            refreshTargetDbTypeLabel();
            refreshMappingScope();
            scheduleCharacterLengthDefaultsRule(false);
        });
        targetDbChoiceBox.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            Connect target = targetChoiceBox.getValue();
            if (target != null && n != null && isCatalogSchemaModel(target)) {
                loadTargetSchemas(n);
            }
            refreshTargetDbTypeLabel();
        });
        targetSchemaChoiceBox.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            refreshTargetDbTypeLabel();
            refreshMappingScope();
        });
        dataCheckBox.selectedProperty().addListener((obs, o, n) -> refreshMappingEditButton());
        rebuildTypeRows(null);
        applyInitialState(connects);
        rememberMappingScope();
        refreshMappingEditButton();
        wireDialogButtons(dialogPane);
        return dialogPane;
    }

    private void wireDialogButtons(DialogPane dialogPane) {
        ButtonType saveType = new ButtonType(
                I18n.t("migration.button.save", "Save"), ButtonBar.ButtonData.OK_DONE);
        ButtonType closeType = new ButtonType(
                I18n.t("migration.button.close", "Close"), ButtonBar.ButtonData.CANCEL_CLOSE);
        dialogPane.getButtonTypes().addAll(saveType, closeType);

        saveButton = (Button) dialogPane.lookupButton(saveType);
        saveButton.getStyleClass().add("accent");
        saveButton.setOnAction(e -> save(false));
        refreshSaveButtonState();

        Button closeButton = (Button) dialogPane.lookupButton(closeType);
        closeButton.setCancelButton(true);
        closeButton.setOnAction(e -> dialogStage.close());
    }

    /** 新建默认选中 / 编辑回显。 */
    private void applyInitialState(List<Connect> connects) {
        if (editingTask == null) {
            if (!connects.isEmpty()) {
                sourceChoiceBox.getSelectionModel().select(0);
                targetChoiceBox.getSelectionModel().select(connects.size() > 1 ? 1 : 0);
            }
            return;
        }
        applyingEcho = true;
        try {
            nameField.setText(editingTask.getName());
            // 先解析 refs 得出源范围/类型回显值，再选连接（选择会同步重建类型行、异步加载库列表）
            List<MigrationObjectRef> refs = editingTask.getObjectRefs();
            MigrationObjectRef first = refs.isEmpty() ? null : refs.get(0);
            echoSourceCatalog = first == null ? null : first.catalog();
            echoSourceSchema = first == null ? null : first.schema();
            picksScopeKey = scopeKey(echoSourceCatalog, echoSourceSchema);
            echoTargetDatabase = editingTask.getTargetDatabase();
            echoTargetSchema = editingTask.getTargetSchema();
            mappings = new LinkedHashMap<>(editingTask.getMappings());
            skipTypeMapping = editingTask.isSkipTypeMapping();
            excludedMappingTypes = new LinkedHashSet<>(
                    editingTask.getExcludedMappingTypes());
            maskTableNames.clear();
            maskTableNames.addAll(editingTask.getMaskTables());
            ddlCheckBox.setSelected(editingTask.isMigrateDdl());
            dataCheckBox.setSelected(editingTask.isMigrateData());
            truncateCheckBox.setSelected(editingTask.isTruncateTable());
            overwriteCheckBox.setSelected(editingTask.isOverwrite());
            verifyRowsCheckBox.setSelected(editingTask.isVerifyRows());
            verifyDataCheckBox.setSelected(editingTask.isVerifyData());
            readThreadCountField.setText(String.valueOf(Math.max(1, editingTask.getReadThreadCount())));
            writeThreadCountField.setText(String.valueOf(Math.max(1, editingTask.getWriteThreadCount())));
            commitBatchSizeField.setText(String.valueOf(Math.max(1, editingTask.getCommitBatchSize())));
            setCharacterLengthChangeValue(editingTask.getCharacterLengthChange());
            charMaxLengthField.setText(editingTask.getCharMaxLength());
            charOverflowTypeField.setText(editingTask.getCharOverflowType());
            charOverflowIncludeLengthCheckBox.setSelected(
                    editingTask.isCharOverflowIncludeLength());
            varcharMaxLengthField.setText(editingTask.getVarcharMaxLength());
            varcharOverflowTypeField.setText(editingTask.getVarcharOverflowType());
            varcharOverflowIncludeLengthCheckBox.setSelected(
                    editingTask.isVarcharOverflowIncludeLength());
            selectConnectById(sourceChoiceBox, editingTask.getSourceId());
            selectConnectById(targetChoiceBox, editingTask.getTargetId());
            // 类型行已在源连接选择监听器里同步重建，这里按 refs 勾选/恢复自定义集
            for (MigrationObjectRef ref : refs) {
                if (ref == null) {
                    continue;
                }
                if (ref.kind() == MigrationObjectRef.Kind.ALL) {
                    // 旧版整节点通配：升级为全部类型勾选 + 全部范围
                    for (TypeSelection ts : typeSelections) {
                        ts.checkBox.setSelected(true);
                        ts.custom = false;
                        ts.customObjects.clear();
                    }
                    continue;
                }
                TypeSelection ts = typeSelectionFor(ref.kind());
                if (ts == null) {
                    continue;
                }
                ts.checkBox.setSelected(true);
                if (ref.name() == null) {
                    ts.custom = false;
                    ts.customObjects.clear();
                } else {
                    ts.custom = true;
                    ts.customObjects.put(ref.name(), slotValue(ref));
                }
            }
            // 编辑回显不触发数量查询，但选中数量和对象必须立即按任务原有 refs 显示。
            for (TypeSelection ts : typeSelections) {
                applyLocalTypeTotal(ts);
            }
            refreshMappingEditButton();
        } finally {
            applyingEcho = false;
        }
        if (isNewTask()) {
            scheduleCharacterLengthDefaultsRule(true);
        }
    }

    private static void selectConnectById(ComboBox<Connect> choiceBox, int connectId) {
        for (Connect connect : choiceBox.getItems()) {
            if (connect != null && connect.getId() == connectId) {
                choiceBox.getSelectionModel().select(connect);
                return;
            }
        }
    }

    private static ComboBox<Connect> connectChoiceBox() {
        ComboBox<Connect> choiceBox = new ComboBox<>();
        choiceBox.setPrefWidth(255);
        choiceBox.setFocusTraversable(false);
        choiceBox.setStyle("-fx-pref-width: 255px;");   

        // 与 SQL 编辑面板连接选择器一致（SqlTab.fxml）
        choiceBox.getStyleClass().addAll(
                "custom-connectname-choicebox", "choice-box-with-border");
        DatabaseConnectionIcons.install(choiceBox);
        choiceBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(Connect object) {
                return object == null ? "" : object.toString();
            }

            @Override
            public Connect fromString(String string) {
                return null;
            }
        });
        return choiceBox;
    }

    private static Button connectionRefreshButton(Runnable reconnect) {
        Button button = new Button();
        button.setGraphic(IconFactory.group(IconPaths.METADATA_REFRESH_ITEM, 0.63));
        button.getStyleClass().add("small");
        preventButtonShrink(button);
        button.setFocusTraversable(false);
        Tooltip tooltip = new Tooltip();
        tooltip.textProperty().bind(I18n.bind(
                "migration.editor.refresh_connection", "Reconnect and refresh"));
        button.setTooltip(tooltip);
        button.setOnAction(event -> reconnect.run());
        return button;
    }

    private static ChoiceBox<String> stringChoiceBox() {
        ChoiceBox<String> choiceBox = new ChoiceBox<>();
        choiceBox.setPrefWidth(255);
        choiceBox.setStyle("-fx-pref-width: 255px;");   
        choiceBox.setFocusTraversable(false);
        // 与 SQL 编辑面板库/模式选择器一致（SqlTab.fxml）
        choiceBox.getStyleClass().add("custom-dbname-choicebox");
        return choiceBox;
    }

    private static Label boundLabel(String key, String fallback) {
        Label label = new Label();
        label.textProperty().bind(I18n.bind(key, fallback));
        return label;
    }

    private static CheckBox boundCheckBox(String key, String fallback, boolean selected) {
        CheckBox checkBox = new CheckBox();
        checkBox.textProperty().bind(I18n.bind(key, fallback));
        checkBox.setSelected(selected);
        checkBox.setFocusTraversable(false);
        return checkBox;
    }

    // ==================================================================
    // 源库/模式（一个任务只迁一个库/模式）
    // ==================================================================

    private static boolean isCatalogSchemaModel(Connect connect) {
        try {
            return PlatformResolvers.get().requirePlatform(connect).catalogModel()
                    == DatabasePlatform.CatalogModel.DATABASE_SCHEMA;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return false;
        }
    }

    private static boolean isSchemaModel(Connect connect) {
        try {
            return PlatformResolvers.get().requirePlatform(connect).catalogModel()
                    == DatabasePlatform.CatalogModel.SCHEMA;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return false;
        }
    }

    private void setObjectListScope(int sourceId, String catalog, String schema) {
        objectListSourceId = sourceId;
        objectListCatalog = blankToNull(catalog);
        objectListSchema = blankToNull(schema);
    }

    private boolean objectListsMatch(int sourceId, String catalog, String schema) {
        return objectListsLoaded
                && objectListSourceId == sourceId
                && Objects.equals(objectListCatalog, blankToNull(catalog))
                && Objects.equals(objectListSchema, blankToNull(schema));
    }

    private void invalidateObjectListState() {
        cancelSourceObjectListLoad();
        objectLists.clear();
        objectListsLoaded = false;
        objectListSourceId = -1;
        objectListCatalog = null;
        objectListSchema = null;
    }

    private void applyObjectListCounts() {
        for (TypeSelection ts : typeSelections) {
            ts.count = objectLists.getOrDefault(ts.kind, List.of()).size();
            ts.countLabel.setText("(" + ts.count + ")");
            setCountLoading(ts, false);
            updateSelectedLabel(ts);
        }
        updateParentObjectCacheFromObjectLists();
        refreshMappingEditButton();
    }

    private void updateParentObjectCacheFromObjectLists() {
        parentObjectCache.clear();
        for (MigrationObjectRef.Kind kind : List.of(
                MigrationObjectRef.Kind.INDEX,
                MigrationObjectRef.Kind.FOREIGN_KEY,
                MigrationObjectRef.Kind.TRIGGER)) {
            Map<String, String> parents = new LinkedHashMap<>();
            for (MigrationObjectRef ref : objectLists.getOrDefault(kind, List.of())) {
                if (ref.name() != null) {
                    parents.put(ref.name(), ref.parent() == null ? "" : ref.parent());
                }
            }
            parentObjectCache.put(kind, parents);
        }
        parentSelectionScopeKey = scopeKey(objectListCatalog, objectListSchema);
    }

    private void applyLocalTypeTotals() {
        for (TypeSelection ts : typeSelections) {
            applyLocalTypeTotal(ts);
            setCountLoading(ts, false);
        }
        refreshMappingEditButton();
    }

    private void pruneCustomObjectsForLoadedLists() {
        for (TypeSelection ts : typeSelections) {
            if (!ts.custom || ts.customObjects.isEmpty()) {
                continue;
            }
            Set<String> available = new java.util.HashSet<>();
            for (MigrationObjectRef ref : objectLists.getOrDefault(ts.kind, List.of())) {
                available.add(ref.name());
            }
            ts.customObjects.keySet().removeIf(name -> !available.contains(name));
            updateSelectedLabel(ts);
        }
    }

    private void setObjectListLoading(boolean loading) {
        sourceObjectListLoading = loading;
        refreshSaveButtonState();
    }

    /**
     * 只有当前源范围的完整对象列表已刷新完成才允许保存。
     * 刷新失败、源范围刚切换或仍在加载时都保持禁用。
     */
    private void refreshSaveButtonState() {
        if (saveButton == null) {
            return;
        }
        Connect source = sourceChoiceBox.getValue();
        boolean ready = source != null && objectListsMatch(
                source.getId(), currentSourceCatalog(), currentSourceSchema());
        saveButton.setDisable(sourceObjectListLoading || !ready);
    }

    private void cancelSourceCatalogLoad() {
        sourceCatalogGeneration++;
        Future<?> future = sourceCatalogFuture;
        sourceCatalogFuture = null;
        if (future != null) {
            future.cancel(true);
        }
        closeQuietly(sourceCatalogConnection.getAndSet(null));
    }

    private void cancelSourceSchemaLoad() {
        sourceSchemaGeneration++;
        Future<?> future = sourceSchemaFuture;
        sourceSchemaFuture = null;
        if (future != null) {
            future.cancel(true);
        }
        closeQuietly(sourceSchemaConnection.getAndSet(null));
    }

    private void cancelTargetCatalogLoad() {
        targetCatalogGeneration++;
        Future<?> future = targetCatalogFuture;
        targetCatalogFuture = null;
        if (future != null) {
            future.cancel(true);
        }
    }

    private void cancelTargetSchemaLoad() {
        targetSchemaGeneration++;
        Future<?> future = targetSchemaFuture;
        targetSchemaFuture = null;
        if (future != null) {
            future.cancel(true);
        }
    }

    private void refreshSourceConnectionState() {
        boolean busy = sourceCatalogFuture != null || sourceSchemaFuture != null;
        sourceConnectionBusy = busy;
        DatabaseConnectionIcons.setConnecting(sourceChoiceBox, busy);
        sourceDbChoiceBox.setDisable(busy || !sourceShowDb || sourceDbChoiceBox.getItems().isEmpty());
        sourceSchemaChoiceBox.setDisable(
                busy || !sourceShowSchema || sourceSchemaChoiceBox.getItems().isEmpty());
    }

    private void refreshTargetConnectionState() {
        boolean busy = targetCatalogFuture != null || targetSchemaFuture != null;
        targetConnectionBusy = busy;
        DatabaseConnectionIcons.setConnecting(targetChoiceBox, busy);
        targetDbChoiceBox.setDisable(busy || !targetShowDb || targetDbChoiceBox.getItems().isEmpty());
        targetSchemaChoiceBox.setDisable(
                busy || !targetShowSchema || targetSchemaChoiceBox.getItems().isEmpty());
    }

    private void cancelSourceObjectListLoad() {
        objectListLoadGeneration++;
        Future<?> future = sourceObjectListFuture;
        sourceObjectListFuture = null;
        if (future != null) {
            future.cancel(true);
        }
        closeQuietly(sourceObjectListConnection.getAndSet(null));
        setObjectListLoading(false);
    }

    private static void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        /*
         * GBase JDBC 的 close() 在查询仍执行时会等待驱动/网络收尾。
         * 对话框 onHidden 回调运行在 JavaFX 线程，必须异步关闭连接。
         */
        AppExecutor.runAsync(() -> {
            try {
                connection.close();
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        });
    }

    private static double elapsedMillis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000.0;
    }

    private static void setNoDataState(ChoiceBox<String> choiceBox) {
        choiceBox.getItems().clear();
        choiceBox.setValue(null);
        choiceBox.setDisable(true);
    }

    private static void setDataState(ChoiceBox<String> choiceBox, List<String> names, String preferred) {
        choiceBox.setDisable(false);
        if (names == null || names.isEmpty()) {
            setNoDataState(choiceBox);
            return;
        }
        choiceBox.getItems().setAll(names);
        selectMatching(choiceBox, preferred);
    }

    private void reloadSourceCatalogs() {
        cancelSourceCatalogLoad();
        cancelSourceSchemaLoad();
        sourceConnectionFailureShown = false;
        sourceDatabaseLocales.clear();
        refreshSourceConnectionState();
        Connect source = sourceChoiceBox.getValue();
        sourceDbChoiceBox.getItems().clear();
        sourceSchemaChoiceBox.getItems().clear();
        if (source == null) {
            setSourceCatalogRowsVisible(true, false);
            setNoDataState(sourceDbChoiceBox);
            setNoDataState(sourceSchemaChoiceBox);
            rebuildTypeRows(null);
            return;
        }
        DatabasePlatform platform;
        try {
            platform = PlatformResolvers.get().requirePlatform(source);
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            setSourceCatalogRowsVisible(true, false);
            setNoDataState(sourceDbChoiceBox);
            setNoDataState(sourceSchemaChoiceBox);
            rebuildTypeRows(null);
            return;
        }
        // 与目标端同口径：SCHEMA 模型（Oracle/Dameng）库行禁用、模式行承载范围选择
        DatabasePlatform.CatalogModel model = platform.catalogModel();
        boolean showDb = model != DatabasePlatform.CatalogModel.SCHEMA;
        boolean showSchema = model != DatabasePlatform.CatalogModel.DATABASE;
        setSourceCatalogRowsVisible(showDb, showSchema);
        if (!showDb) {
            setNoDataState(sourceDbChoiceBox);
        }
        if (!showSchema) {
            setNoDataState(sourceSchemaChoiceBox);
        }
        rebuildTypeRows(platform);

        String preferred = firstNonBlank(echoSourceCatalog, preferredCatalogName());
        setNoDataState(sourceDbChoiceBox);
        setNoDataState(sourceSchemaChoiceBox);
        final int generation = sourceCatalogGeneration;
        sourceCatalogFuture = AppExecutor.submit(() -> {
            List<String> names = new ArrayList<>();
            Map<String, String> databaseLocales = new LinkedHashMap<>();
            try (MetadataLoadTimeout timeout = MetadataLoadTimeout.start();
                 Connection conn = BackgroundSqlService.getConnectionService().getConnectionWithSessionInit(new Connect(source))) {
                sourceCatalogConnection.set(conn);
                if (generation != sourceCatalogGeneration) {
                    return;
                }
                // SCHEMA 模型：一层模式经 getDatabases 适配返回，装入模式行；系统库/模式不排除，允许选择
                for (Database db : PlatformResolvers.get().metadata(source).getDatabases(conn)) {
                    names.add(db.getName());
                    if (db.getDbLocale() != null && !db.getDbLocale().isBlank()) {
                        databaseLocales.put(db.getName(), db.getDbLocale().trim());
                    }
                }
            } catch (Exception e) {
                if (generation == sourceCatalogGeneration) {
                    log.warn("load source catalogs failed", e);
                }
                showConnectionFailureAsync(true, e,
                        () -> generation == sourceCatalogGeneration
                                && sourceChoiceBox.getValue() == source);
            }
            Platform.runLater(() -> {
                if (generation != sourceCatalogGeneration
                        || sourceChoiceBox.getValue() != source) {
                    return;
                }
                sourceDatabaseLocales.clear();
                sourceDatabaseLocales.putAll(databaseLocales);
                if (showDb) {
                    setDataState(sourceDbChoiceBox, names, preferred);
                } else if (showSchema) {
                    setDataState(sourceSchemaChoiceBox, names, preferred);
                }
            });
            Platform.runLater(() -> {
                if (generation == sourceCatalogGeneration) {
                    sourceCatalogFuture = null;
                    sourceCatalogConnection.set(null);
                    refreshSourceConnectionState();
                }
            });
        });
        refreshSourceConnectionState();
    }

    private void selectSourceCatalogValue(ChoiceBox<String> choiceBox) {
        choiceBox.getSelectionModel().select(0);
    }

    /** DATABASE_SCHEMA：选源库后联动加载该库下的模式。 */
    private void loadSourceSchemas(String dbName) {
        cancelSourceSchemaLoad();
        refreshSourceConnectionState();
        int generation = sourceSchemaGeneration;
        Connect source = sourceChoiceBox.getValue();
        if (source == null || dbName == null || dbName.isBlank()) {
            setNoDataState(sourceSchemaChoiceBox);
            return;
        }
        String preferred = firstNonBlank(echoSourceSchema,
                platformDefaultSchemaName(source));
        setNoDataState(sourceSchemaChoiceBox);
        sourceSchemaFuture = AppExecutor.submit(() -> {
            List<String> names = new ArrayList<>();
            try {
                Connect sessionConnect = new Connect(source);
                sessionConnect.setCatalog(dbName);
                sessionConnect.setSessionCatalog("");
                applySourceDatabaseLocale(sessionConnect, dbName);
                try (MetadataLoadTimeout timeout = MetadataLoadTimeout.start();
                     Connection conn = BackgroundSqlService.getConnectionService().getConnectionWithSessionInit(sessionConnect)) {
                    sourceSchemaConnection.set(conn);
                    if (generation != sourceSchemaGeneration) {
                        return;
                    }
                    names.addAll(PlatformResolvers.get().metadata(sessionConnect).getSchemaNames(conn));
                }
            } catch (Exception e) {
                if (generation == sourceSchemaGeneration) {
                    log.warn("load source schemas failed", e);
                }
                showConnectionFailureAsync(true, e,
                        () -> generation == sourceSchemaGeneration
                                && sourceChoiceBox.getValue() == source
                                && dbName.equals(sourceDbChoiceBox.getValue()));
            }
            Platform.runLater(() -> {
                if (generation != sourceSchemaGeneration
                        || sourceChoiceBox.getValue() != source
                        || !dbName.equals(sourceDbChoiceBox.getValue())) {
                    return;
                }
                setDataState(sourceSchemaChoiceBox, names, preferred);
            });
            Platform.runLater(() -> {
                if (generation == sourceSchemaGeneration) {
                    sourceSchemaFuture = null;
                    sourceSchemaConnection.set(null);
                    refreshSourceConnectionState();
                }
            });
        });
        refreshSourceConnectionState();
    }

    private void setSourceCatalogRowsVisible(boolean showDb, boolean showSchema) {
        sourceShowDb = showDb;
        sourceShowSchema = showSchema;
        sourceDbLabel.setVisible(true);
        sourceDbLabel.setManaged(true);
        sourceDbChoiceBox.setVisible(true);
        sourceDbChoiceBox.setManaged(true);
        sourceDbChoiceBox.setDisable(!showDb);
        sourceSchemaLabel.setVisible(true);
        sourceSchemaLabel.setManaged(true);
        sourceSchemaChoiceBox.setVisible(true);
        sourceSchemaChoiceBox.setManaged(true);
        sourceSchemaChoiceBox.setDisable(!showSchema);
    }

    /** 当前源范围 catalog（DATABASE=库名；SCHEMA=模式名，与目标端同在模式行；DATABASE_SCHEMA=库名），未选为 null。 */
    private String currentSourceCatalog() {
        Connect source = sourceChoiceBox.getValue();
        if (source != null && isSchemaModel(source)) {
            return blankToNull(sourceSchemaChoiceBox.getValue());
        }
        return blankToNull(sourceDbChoiceBox.getValue());
    }

    /** 当前源范围 schema（仅 DATABASE_SCHEMA），其余模型为 null。 */
    private String currentSourceSchema() {
        Connect source = sourceChoiceBox.getValue();
        if (source == null || !isCatalogSchemaModel(source)) {
            return null;
        }
        return blankToNull(sourceSchemaChoiceBox.getValue());
    }

    /** 源/目标库与模式是否都一致（N/A 视为空，忽略大小写）。 */
    private boolean sameSourceTargetScope() {
        return sameScopeValue(sourceDbChoiceBox.getValue(), targetDbChoiceBox.getValue())
                && sameScopeValue(sourceSchemaChoiceBox.getValue(), targetSchemaChoiceBox.getValue());
    }

    private static boolean sameScopeValue(String left, String right) {
        left = blankToNull(left);
        right = blankToNull(right);
        if (left == null || right == null) {
            return left == null && right == null;
        }
        return left.equalsIgnoreCase(right);
    }

    /** 源范围是否已选完整（DATABASE_SCHEMA 需库+模式，其余只需库/模式一项）。 */
    private boolean sourceScopeComplete() {
        if (currentSourceCatalog() == null) {
            return false;
        }
        Connect source = sourceChoiceBox.getValue();
        return source == null || !isCatalogSchemaModel(source) || currentSourceSchema() != null;
    }

    private boolean targetScopeComplete() {
        Connect target = targetChoiceBox.getValue();
        if (target == null) {
            return false;
        }
        if (isSchemaModel(target)) {
            return blankToNull(targetSchemaChoiceBox.getValue()) != null;
        }
        if (blankToNull(targetDbChoiceBox.getValue()) == null) {
            return false;
        }
        return !isCatalogSchemaModel(target)
                || blankToNull(targetSchemaChoiceBox.getValue()) != null;
    }

    private static String scopeKey(String catalog, String schema) {
        return (catalog == null ? "" : catalog) + '\n' + (schema == null ? "" : schema);
    }

    // ==================================================================
    // 目标库/模式
    // ==================================================================

    private void reloadTargetCatalogs() {
        cancelTargetCatalogLoad();
        cancelTargetSchemaLoad();
        targetDatabaseLocales.clear();
        targetConnectionFailureShown = false;
        refreshTargetConnectionState();
        int generation = targetCatalogGeneration;
        Connect target = targetChoiceBox.getValue();
        targetDbChoiceBox.getItems().clear();
        targetSchemaChoiceBox.getItems().clear();
        if (target == null) {
            setCatalogRowsVisible(true, true);
            setNoDataState(targetDbChoiceBox);
            setNoDataState(targetSchemaChoiceBox);
            return;
        }
        DatabasePlatform platform;
        try {
            platform = PlatformResolvers.get().requirePlatform(target);
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            setCatalogRowsVisible(true, true);
            setNoDataState(targetDbChoiceBox);
            setNoDataState(targetSchemaChoiceBox);
            return;
        }
        DatabasePlatform.CatalogModel model = platform.catalogModel();
        boolean showDb = model != DatabasePlatform.CatalogModel.SCHEMA;
        boolean showSchema = model != DatabasePlatform.CatalogModel.DATABASE;
        setCatalogRowsVisible(showDb, showSchema);
        if (!showDb) {
            setNoDataState(targetDbChoiceBox);
        }
        if (!showSchema) {
            setNoDataState(targetSchemaChoiceBox);
        }

        String preferredTarget = preferredTargetCatalogName();
        String preferredDb = firstNonBlank(echoTargetDatabase, preferredTarget);
        String preferredSchemaImmediate = firstNonBlank(echoTargetSchema, preferredTarget);
        setNoDataState(targetDbChoiceBox);
        setNoDataState(targetSchemaChoiceBox);
        // SCHEMA 模型（Oracle/Dameng）一层是模式：回显用任务保存的目标模式
        String preferredSchema = firstNonBlank(preferredSchemaImmediate, preferredTarget);
        targetCatalogFuture = AppExecutor.submit(() -> {
            try {
                List<String> names = new ArrayList<>();
                Map<String, String> databaseLocales = new LinkedHashMap<>();
                try (MetadataLoadTimeout timeout = MetadataLoadTimeout.start();
                     Connection conn = BackgroundSqlService.getConnectionService().getConnectionWithSessionInit(new Connect(target))) {
                    if (generation != targetCatalogGeneration) {
                        return;
                    }
                    MetadataRepository meta = PlatformResolvers.get().metadata(target);
                    for (Database db : meta.getDatabases(conn)) {
                        names.add(db.getName());
                        if (db.getDbLocale() != null && !db.getDbLocale().isBlank()) {
                            databaseLocales.put(db.getName(), db.getDbLocale().trim());
                        }
                    }
                } catch (Exception e) {
                    if (generation == targetCatalogGeneration) {
                        log.warn("load target catalogs failed", e);
                    }
                    showConnectionFailureAsync(false, e,
                            () -> generation == targetCatalogGeneration
                                    && targetChoiceBox.getValue() == target);
                }
                Platform.runLater(() -> {
                    if (generation != targetCatalogGeneration
                            || targetChoiceBox.getValue() != target) {
                        return;
                    }
                    targetDatabaseLocales.clear();
                    targetDatabaseLocales.putAll(databaseLocales);
                    if (showDb) {
                        setDataState(targetDbChoiceBox, names, preferredDb);
                    } else if (showSchema) {
                        setDataState(targetSchemaChoiceBox, names, preferredSchema);
                    }
                });
            } finally {
                Platform.runLater(() -> {
                    if (generation == targetCatalogGeneration) {
                        targetCatalogFuture = null;
                        refreshTargetConnectionState();
                    }
                });
            }
        });
        refreshTargetConnectionState();
    }

    /** DATABASE_SCHEMA：选库后联动加载该库下的模式。 */
    private void loadTargetSchemas(String dbName) {
        cancelTargetSchemaLoad();
        refreshTargetConnectionState();
        int generation = targetSchemaGeneration;
        Connect target = targetChoiceBox.getValue();
        if (target == null || dbName == null || dbName.isBlank()) {
            setNoDataState(targetSchemaChoiceBox);
            return;
        }
        String preferred = firstNonBlank(echoTargetSchema,
                firstNonBlank(platformDefaultSchemaName(target),
                        preferredTargetCatalogName()));
        setNoDataState(targetSchemaChoiceBox);
        targetSchemaFuture = AppExecutor.submit(() -> {
            try {
                List<String> names = new ArrayList<>();
                try {
                    Connect sessionConnect = new Connect(target);
                    sessionConnect.setCatalog(dbName);
                    sessionConnect.setSessionCatalog("");
                    try (MetadataLoadTimeout timeout = MetadataLoadTimeout.start();
                         Connection conn = BackgroundSqlService.getConnectionService().getConnectionWithSessionInit(sessionConnect)) {
                        if (generation != targetSchemaGeneration) {
                            return;
                        }
                        names.addAll(PlatformResolvers.get().metadata(sessionConnect).getSchemaNames(conn));
                    }
                } catch (Exception e) {
                    if (generation == targetSchemaGeneration) {
                        log.warn("load target schemas failed", e);
                    }
                    showConnectionFailureAsync(false, e,
                            () -> generation == targetSchemaGeneration
                                    && targetChoiceBox.getValue() == target
                                    && dbName.equals(targetDbChoiceBox.getValue()));
                }
                Platform.runLater(() -> {
                    if (generation != targetSchemaGeneration
                            || targetChoiceBox.getValue() != target
                            || !dbName.equals(targetDbChoiceBox.getValue())) {
                        return;
                    }
                    setDataState(targetSchemaChoiceBox, names, preferred);
                });
            } finally {
                Platform.runLater(() -> {
                    if (generation == targetSchemaGeneration) {
                        targetSchemaFuture = null;
                        refreshTargetConnectionState();
                    }
                });
            }
        });
        refreshTargetConnectionState();
    }

    private void setCatalogRowsVisible(boolean showDb, boolean showSchema) {
        targetShowDb = showDb;
        targetShowSchema = showSchema;
        targetDbLabel.setVisible(true);
        targetDbLabel.setManaged(true);
        targetDbChoiceBox.setVisible(true);
        targetDbChoiceBox.setManaged(true);
        targetDbChoiceBox.setDisable(!showDb);
        targetSchemaLabel.setVisible(true);
        targetSchemaLabel.setManaged(true);
        targetSchemaChoiceBox.setVisible(true);
        targetSchemaChoiceBox.setManaged(true);
        targetSchemaChoiceBox.setDisable(!showSchema);
    }

    /** 源/目标库模式默认选中与源连接同名项。 */
    private String preferredCatalogName() {
        Connect source = sourceChoiceBox.getValue();
        if (source == null) {
            return null;
        }
        String sessionCatalog = source.getSessionCatalog();
        if (sessionCatalog != null && !sessionCatalog.isBlank()) {
            return sessionCatalog;
        }
        String catalog = source.getCatalog();
        return catalog == null || catalog.isBlank() ? null : catalog;
    }

    private static String platformDefaultSchemaName(Connect connect) {
        if (connect == null) {
            return null;
        }
        try {
            return PlatformResolvers.get().requirePlatform(connect).defaultSchemaName();
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            return null;
        }
    }

    /**
     * 新任务的目标范围优先使用目标连接自身保存的默认库/模式；
     * 目标连接未配置范围时才回退到源范围同名项。
     */
    private String preferredTargetCatalogName() {
        Connect target = targetChoiceBox.getValue();
        if (target != null) {
            String sessionCatalog = target.getSessionCatalog();
            if (sessionCatalog != null && !sessionCatalog.isBlank()) {
                return sessionCatalog;
            }
            String catalog = target.getCatalog();
            if (catalog != null && !catalog.isBlank()) {
                return catalog;
            }
        }
        return preferredCatalogName();
    }

    private static void selectMatching(ChoiceBox<String> choiceBox, String preferred) {
        if (preferred == null) {
            if (!choiceBox.getItems().isEmpty()) {
                choiceBox.getSelectionModel().select(0);
            }
            return;
        }
        for (String item : choiceBox.getItems()) {
            if (item != null && item.equalsIgnoreCase(preferred)) {
                choiceBox.getSelectionModel().select(item);
                return;
            }
        }
        if (!choiceBox.getItems().isEmpty()) {
            choiceBox.getSelectionModel().select(0);
        }
    }

    private static String firstNonBlank(String first, String second) {
        return first == null || first.isBlank() ? second : first;
    }

    // ==================================================================
    // 对象类型选择区（勾选类型 + 数量 + 全部/自定义范围）
    // ==================================================================

    /** 单个对象类型的选择状态与行控件。 */
    private static final class TypeSelection {
        final MigrationObjectRef.Kind kind;
        CheckBox checkBox;
        Label countLabel;
        ImageView loadingIcon;
        Label selectedLabel;
        int count;
        Button editButton;
        /** false=全部（类型级通配），true=自定义挑选。 */
        boolean custom;
        /** 自定义挑选的对象：对象名 → WHERE 条件（可为空串）。 */
        final java.util.Map<String, String> customObjects = new java.util.LinkedHashMap<>();

        TypeSelection(MigrationObjectRef.Kind kind) {
            this.kind = kind;
        }
    }

    /** 源连接/平台变化时重建全部迁移对象类型，不再按平台能力隐藏或跳过。 */
    private void rebuildTypeRows(DatabasePlatform platform) {
        typeSelections.clear();
        typeRowsBox.getChildren().clear();
        parentSelectionGeneration++;
        parentSelectionScopeKey = null;
        parentObjectCache.clear();
        for (MigrationObjectRef.Kind kind : allKinds()) {
            TypeSelection ts = new TypeSelection(kind);
            ts.checkBox = new CheckBox();
            // 新建任务默认勾选全部对象类型；编辑已有任务时由 refs 回显覆盖。
            boolean defaultSelected = isNewTask();
            ts.checkBox.setSelected(defaultSelected);
            ts.checkBox.textProperty().bind(I18n.bind(kindKey(kind), kindFallback(kind)));
            ts.checkBox.setFocusTraversable(false);
            ts.checkBox.selectedProperty().addListener(
                    (obs, o, n) -> {
                        refreshMappingEditButton();
                        updateSelectedLabel(ts);
                        refreshSelectAllState();
                        if (ts.kind == MigrationObjectRef.Kind.TABLE
                                && !applyingEcho && !suppressParentSelectionSync) {
                            syncParentedSelectionsToTables(true);
                        }
                    });
            // 数量未加载前显示 0，源范围选定后后台刷新真实数量
            ts.countLabel = new Label("(0)");
            ts.loadingIcon = IconFactory.imageView(IconPaths.LOADING_GIF, 12, 12, true);
            ts.loadingIcon.setVisible(false);
            ts.loadingIcon.setManaged(false);
            ts.editButton = new Button();
            ts.editButton.setGraphic(IconFactory.group(IconPaths.RESULTSET_EDITABLE, 0.63));
            ts.editButton.getStyleClass().add("small");
            preventButtonShrink(ts.editButton);
            Tooltip editTip = new Tooltip();
            editTip.textProperty().bind(I18n.bind("migration.editor.type_scope_edit", "Edit"));
            ts.editButton.setTooltip(editTip);
            ts.editButton.disableProperty().bind(ts.checkBox.selectedProperty().not());
            ts.editButton.setOnAction(e -> openPicker(ts));
            ts.selectedLabel = new Label("0/0");
            ts.count = 0;
            HBox row = new HBox(8, ts.checkBox, ts.countLabel,
                    ts.selectedLabel, ts.editButton, ts.loadingIcon);
            row.setMinWidth(TYPE_SELECTION_WIDTH);
            row.setPrefWidth(TYPE_SELECTION_WIDTH);
            row.setMaxWidth(TYPE_SELECTION_WIDTH);
            if (kind == MigrationObjectRef.Kind.TABLE) {
                tableCheckBox = ts.checkBox;
                ddlCheckBox.disableProperty().bind(tableCheckBox.selectedProperty().not());
                dataCheckBox.disableProperty().bind(tableCheckBox.selectedProperty().not());
                // 表未勾选或未迁移数据时，"清空表"都无意义
                truncateCheckBox.disableProperty().bind(
                        tableCheckBox.selectedProperty().not().or(dataCheckBox.selectedProperty().not()));
            }
            row.setAlignment(Pos.CENTER_LEFT);
            typeSelections.add(ts);
            typeRowsBox.getChildren().add(row);
        }
        TypeSelection tableSelection = typeSelectionFor(MigrationObjectRef.Kind.TABLE);
        if (tableSelection != null) {
            for (MigrationObjectRef.Kind kind : List.of(
                    MigrationObjectRef.Kind.INDEX,
                    MigrationObjectRef.Kind.FOREIGN_KEY,
                    MigrationObjectRef.Kind.TRIGGER)) {
                TypeSelection parented = typeSelectionFor(kind);
                if (parented != null) {
                    parented.checkBox.disableProperty().bind(
                            tableSelection.checkBox.selectedProperty().not());
                }
            }
        }
        reloadObjectLists();
        refreshMappingEditButton();
        refreshSelectAllState();
    }

    private void setAllTypeSelections(boolean selected) {
        suppressParentSelectionSync = true;
        try {
            for (TypeSelection ts : typeSelections) {
                ts.checkBox.setSelected(selected);
            }
        } finally {
            suppressParentSelectionSync = false;
        }
        refreshMappingEditButton();
        refreshSelectAllState();
    }

    /**
     * 异步解析两端 SQLMODE 后回填字符长度输入框：两端数据库类型一致则置空，
     * 否则填目标默认规则。scopeKey 去重保证程序性刷新不会覆盖用户手动修改。
     */
    private void scheduleCharacterLengthDefaultsRule(boolean force) {
        Connect source = sourceChoiceBox == null ? null : sourceChoiceBox.getValue();
        Connect target = targetChoiceBox == null ? null : targetChoiceBox.getValue();
        if (source == null || target == null || charMaxLengthField == null) {
            return;
        }
        String sourceDb = currentSourceCatalog();
        String sourceSchema = currentSourceSchema();
        String targetDb = targetDbChoiceBox.getValue();
        String targetSchema = targetSchemaChoiceBox.getValue();
        int generation = ++charDefaultsGeneration;
        AppExecutor.runAsync(() -> {
            String sourceSqlMode = MigrationConnectInfo.resolveSqlMode(
                    source, sourceDb, sourceSchema);
            String targetSqlMode = MigrationConnectInfo.resolveSqlMode(
                    target, targetDb, targetSchema);
            String sourceMappingType = MigrationConnectInfo.resolveDbTypeFromSqlMode(
                    sourceSqlMode, source.getDbtype());
            String targetMappingType = MigrationConnectInfo.resolveDbTypeFromSqlMode(
                    targetSqlMode, target.getDbtype());
            boolean sameDbType = source.getDbtype() != null && target.getDbtype() != null
                    && source.getDbtype().equalsIgnoreCase(target.getDbtype());
            boolean sourceHasSqlMode = CharacterLengthDefaults.hasSqlModeValue(sourceSqlMode);
            boolean targetHasSqlMode = CharacterLengthDefaults.hasSqlModeValue(targetSqlMode);
            String scopeKey = source.getId() + "|" + source.getDbtype() + "|" + sourceMappingType
                    + "|" + sourceHasSqlMode + "|" + target.getId() + "|" + target.getDbtype()
                    + "|" + targetMappingType + "|" + targetHasSqlMode;
            Platform.runLater(() -> {
                if (generation != charDefaultsGeneration
                        || sourceChoiceBox.getValue() != source
                        || targetChoiceBox.getValue() != target) {
                    return;
                }
                if (!force) {
                    if (lastCharDefaultsScopeKey == null) {
                        lastCharDefaultsScopeKey = scopeKey;
                        if (!isNewTask()) {
                            return;
                        }
                    } else if (scopeKey.equals(lastCharDefaultsScopeKey)) {
                        return;
                    } else {
                        lastCharDefaultsScopeKey = scopeKey;
                    }
                } else {
                    lastCharDefaultsScopeKey = scopeKey;
                }
                if (sameDbType) {
                    charMaxLengthField.setText("");
                    charOverflowTypeField.setText("");
                    charOverflowIncludeLengthCheckBox.setSelected(true);
                    varcharMaxLengthField.setText("");
                    varcharOverflowTypeField.setText("");
                    varcharOverflowIncludeLengthCheckBox.setSelected(true);
                } else {
                    CharacterLengthDefaults.Values defaults = CharacterLengthDefaults.forTarget(
                            target.getDbtype(), targetHasSqlMode);
                    charMaxLengthField.setText(defaults.charMaxLength());
                    charOverflowTypeField.setText(defaults.charOverflowType());
                    charOverflowIncludeLengthCheckBox.setSelected(defaults.charIncludeLength());
                    varcharMaxLengthField.setText(defaults.varcharMaxLength());
                    varcharOverflowTypeField.setText(defaults.varcharOverflowType());
                    varcharOverflowIncludeLengthCheckBox.setSelected(defaults.varcharIncludeLength());
                }
            });
        });
    }

    /** 重置迁移参数，保留源/目标范围、对象列表和对象选择。 */
    private void resetMigrationSettings() {
        ddlCheckBox.setSelected(true);
        dataCheckBox.setSelected(true);
        truncateCheckBox.setSelected(true);
        overwriteCheckBox.setSelected(true);
        verifyRowsCheckBox.setSelected(true);
        verifyDataCheckBox.setSelected(false);
        readThreadCountField.setText("10");
        writeThreadCountField.setText("10");
        commitBatchSizeField.setText("500");
        setCharacterLengthChangeValue("N/A");
        scheduleCharacterLengthDefaultsRule(true);
        mappings = new LinkedHashMap<>();
        skipTypeMapping = false;
        excludedMappingTypes = new LinkedHashSet<>();
        refreshMappingEditButton();
    }

    private void refreshSelectAllState() {
        if (selectAllTypesCheckBox == null) {
            return;
        }
        int selected = 0;
        for (TypeSelection ts : typeSelections) {
            if (ts.checkBox != null && ts.checkBox.isSelected()) {
                selected++;
            }
        }
        selectAllTypesCheckBox.setIndeterminate(false);
        selectAllTypesCheckBox.setSelected(
                !typeSelections.isEmpty() && selected == typeSelections.size());
    }

    private TypeSelection typeSelectionFor(MigrationObjectRef.Kind kind) {
        for (TypeSelection ts : typeSelections) {
            if (ts.kind == kind) {
                return ts;
            }
        }
        return null;
    }

    /** 源范围变化后后台加载完整对象列表；数量直接取列表大小，不执行 SQL COUNT。 */
    private void reloadObjectLists() {
        reloadObjectLists(false);
    }

    private void reloadObjectLists(boolean manual) {
        if (manualCountRefreshOnly && !manual) {
            if (objectListsMatch(sourceChoiceBox.getValue() == null ? -1
                            : sourceChoiceBox.getValue().getId(),
                    currentSourceCatalog(), currentSourceSchema())) {
                applyObjectListCounts();
                refreshSaveButtonState();
            } else {
                applyLocalTypeTotals();
                refreshSaveButtonState();
            }
            return;
        }
        String catalog = currentSourceCatalog();
        String schema = currentSourceSchema();
        boolean complete = sourceScopeComplete();
        if (complete) {
            String scopeKey = scopeKey(catalog, schema);
            if (!Objects.equals(scopeKey, picksScopeKey)) {
                for (TypeSelection ts : typeSelections) {
                    ts.custom = false;
                    ts.customObjects.clear();
                }
                parentSelectionGeneration++;
                parentObjectCache.clear();
                parentSelectionScopeKey = null;
                picksScopeKey = scopeKey;
            }
        }
        Connect source = sourceChoiceBox.getValue();
        if (source == null || !complete || typeSelections.isEmpty()) {
            for (TypeSelection ts : typeSelections) {
                ts.countLabel.setText("(0)");
                ts.count = 0;
                setCountLoading(ts, false);
                updateSelectedLabel(ts);
            }
            refreshMappingEditButton();
            refreshSaveButtonState();
            return;
        }
        if (!manual && objectListsLoaded && objectListsMatch(source.getId(), catalog, schema)) {
            applyObjectListCounts();
            refreshSaveButtonState();
            return;
        }
        int generation = ++objectListLoadGeneration;
        long objectListStarted = System.nanoTime();
        List<MigrationObjectRef.Kind> kinds = new ArrayList<>();
        for (TypeSelection ts : typeSelections) {
            kinds.add(ts.kind);
        }
        if (kinds.isEmpty()) {
            objectLists.clear();
            objectListsLoaded = true;
            setObjectListScope(source.getId(), catalog, schema);
            applyLocalTypeTotals();
            refreshSaveButtonState();
            return;
        }
        log.info("Migration object-list load started: sourceId={}, catalog={}, schema={}, kinds={}",
                source.getId(), catalog, schema, kinds.size());
        objectListsLoaded = false;
        setObjectListLoading(true);
        for (TypeSelection ts : typeSelections) {
            setCountLoading(ts, kinds.contains(ts.kind));
        }
        String databaseLocale = sourceDatabaseLocales.get(catalog);
        sourceObjectListFuture = AppExecutor.submit(() -> {
            Map<MigrationObjectRef.Kind, List<MigrationObjectRef>> loaded =
                    new EnumMap<>(MigrationObjectRef.Kind.class);
            java.util.concurrent.atomic.AtomicBoolean loadedAll =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            try {
                Connect sessionConnect = buildSessionConnect(
                        source, catalog, schema, databaseLocale);
                String dbName = schema != null && !schema.isBlank() ? schema : catalog;
                try (MetadataLoadTimeout timeout = MetadataLoadTimeout.start();
                     Connection conn = BackgroundSqlService.getConnectionService().getConnectionWithSessionInit(sessionConnect)) {
                    sourceObjectListConnection.set(conn);
                    if (generation != objectListLoadGeneration) {
                        return;
                    }
                    for (MigrationObjectRef.Kind kind : kinds) {
                        timeout.check();
                        List<MigrationObjectRef> refs = toObjectRefs(
                                fetchObjectReferences(sessionConnect, conn, dbName, kind),
                                catalog, schema, kind);
                        loaded.put(kind, refs);
                    }
                    loadedAll.set(true);
                }
            } catch (Exception e) {
                if (generation == objectListLoadGeneration) {
                    log.warn("Migration object-list load failed: elapsedMs={}",
                            elapsedMillis(objectListStarted), e);
                }
            }
            Platform.runLater(() -> {
                if (generation != objectListLoadGeneration) {
                    return;
                }
                sourceObjectListFuture = null;
                sourceObjectListConnection.set(null);
                setObjectListLoading(false);
                if (!loadedAll.get()) {
                    for (TypeSelection ts : typeSelections) {
                        setCountLoading(ts, false);
                    }
                    return;
                }
                objectLists.clear();
                objectLists.putAll(loaded);
                int loadedObjects = loaded.values().stream().mapToInt(List::size).sum();
                log.info("Migration object-list load finished: sourceId={}, kinds={}, objects={}, elapsedMs={}",
                        source.getId(), loaded.size(), loadedObjects,
                        elapsedMillis(objectListStarted));
                objectListsLoaded = true;
                setObjectListScope(source.getId(), catalog, schema);
                applyObjectListCounts();
                pruneCustomObjectsForLoadedLists();
                if (tableCheckBox != null && tableCheckBox.isSelected()) {
                    syncParentedSelectionsToTables(false);
                }
                refreshSaveButtonState();
                for (TypeSelection ts : typeSelections) {
                    setCountLoading(ts, false);
                }
            });
        });
    }

    private static void setCountLoading(TypeSelection selection, boolean loading) {
        if (selection == null || selection.loadingIcon == null) {
            return;
        }
        selection.loadingIcon.setVisible(loading);
        selection.loadingIcon.setManaged(loading);
    }

    private static List<MigrationObjectRef> toObjectRefs(List<MetadataObjectRef> objects,
                                                         String catalog, String schema,
                                                         MigrationObjectRef.Kind kind) {
        List<MigrationObjectRef> refs = new ArrayList<>();
        if (objects == null) {
            return refs;
        }
        for (MetadataObjectRef object : objects) {
            if (object == null || object.name() == null || object.name().isBlank()) {
                continue;
            }
            refs.add(new MigrationObjectRef(
                    catalog, schema, kind, object.name(), null,
                    object.parent() == null ? "" : object.parent()));
        }
        refs.sort(MIGRATION_OBJECT_ORDER);
        return refs;
    }

    private static String sortableName(MigrationObjectRef reference) {
        if (reference == null || reference.name() == null) {
            return "";
        }
        return reference.name().trim();
    }

    /** 对象挑选子对话框：确认返回选中的对象 ref（含 WHERE 条件），取消返回 null。 */
    private void openPicker(TypeSelection ts) {
        Connect source = sourceChoiceBox.getValue();
        if (source == null) {
            return;
        }
        // 范围按钮任何时候可点：源范围缺失时打开空列表（显示 (0)）
        boolean complete = sourceScopeComplete();
        List<MigrationObjectRef> cachedObjects = objectListsLoaded
                && objectListsMatch(source.getId(), currentSourceCatalog(), currentSourceSchema())
                ? objectLists.getOrDefault(ts.kind, List.of())
                : persistedDetailObjectsForPicker(ts.kind);
        String sourceCatalog = complete ? currentSourceCatalog() : null;
        String sourceSchema = complete ? currentSourceSchema() : null;
        List<MigrationObjectRef> picked = ObjectPickerDialog.showAndWait(dialogStage, ts.kind,
                source,
                sourceCatalog,
                sourceSchema,
                sourceCatalog == null ? null : sourceDatabaseLocales.get(sourceCatalog),
                ts.customObjects,
                cachedObjects,
                !ts.custom,
                ts.kind == MigrationObjectRef.Kind.TABLE ? maskTableNames : null);
        if (picked == null) {
            return;
        }
        java.util.Set<String> previousTables = ts.kind == MigrationObjectRef.Kind.TABLE
                ? normalizedTableNames(ts.customObjects.keySet()) : java.util.Set.of();
        ts.customObjects.clear();
        for (MigrationObjectRef ref : picked) {
            ts.customObjects.put(ref.name(), slotValue(ref));
        }
        ts.custom = true;
        if (!picked.isEmpty()) {
            suppressParentSelectionSync = true;
            try {
                ts.checkBox.setSelected(true);
            } finally {
                suppressParentSelectionSync = false;
            }
        }
        updateSelectedLabel(ts);
        refreshMappingEditButton();
        if (ts.kind == MigrationObjectRef.Kind.TABLE
                && !previousTables.equals(normalizedTableNames(ts.customObjects.keySet()))) {
            syncParentedSelectionsToTables(false);
        }
    }

    /** 当前编辑会话未刷新列表时，对象挑选直接读取 SQLite 中已保存的迁移明细。 */
    private List<MigrationObjectRef> persistedDetailObjectsForPicker(
            MigrationObjectRef.Kind targetKind) {
        List<MigrationObjectRef> all = persistedDetailObjects();
        if (all == null) {
            return null;
        }
        List<MigrationObjectRef> refs = new ArrayList<>();
        for (MigrationObjectRef ref : all) {
            if (ref.kind() == targetKind) {
                refs.add(ref);
            }
        }
        return refs;
    }

    private List<MigrationObjectRef> persistedDetailObjects() {
        if (editingTask == null || editingTask.getId() <= 0) {
            return null;
        }
        List<com.dbboys.model.MigrationTaskRunItem> rows =
                LocalDbRepository.getMigrationTaskRunItems(editingTask.getId());
        if (rows.isEmpty()) {
            return null;
        }
        List<MigrationObjectRef> refs = new ArrayList<>();
        for (com.dbboys.model.MigrationTaskRunItem row : rows) {
            MigrationObjectRef.Kind kind;
            try {
                kind = MigrationObjectRef.Kind.valueOf(
                        row.getKind() == null ? "" : row.getKind().trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                continue;
            }
            String parent = "";
            String where = "";
            try {
                org.json.JSONObject info = new org.json.JSONObject(
                        row.getInfo() == null || row.getInfo().isBlank() ? "{}" : row.getInfo());
                parent = info.optString("parent", "");
                where = info.optString("where", "");
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                where = row.getInfo() == null ? "" : row.getInfo();
            }
            refs.add(new MigrationObjectRef(
                    editingTask.getSourceDatabase(),
                    editingTask.getSourceSchema(),
                    kind,
                    row.getName(),
                    where,
                    parent));
        }
        return refs;
    }

    /**
     * 表选择变化后同步索引/外键/触发器的对象范围。
     * syncCheckboxState=true 仅用于表类型复选框变化；表列表改选时只更新数量。
     */
    private void syncParentedSelectionsToTables(boolean syncCheckboxState) {
        TypeSelection tableSelection = typeSelectionFor(MigrationObjectRef.Kind.TABLE);
        List<TypeSelection> parented = new ArrayList<>();
        for (MigrationObjectRef.Kind kind : List.of(
                MigrationObjectRef.Kind.INDEX,
                MigrationObjectRef.Kind.FOREIGN_KEY,
                MigrationObjectRef.Kind.TRIGGER)) {
            TypeSelection ts = typeSelectionFor(kind);
            if (ts != null) {
                parented.add(ts);
            }
        }
        if (tableSelection == null || parented.isEmpty()) {
            return;
        }
        int generation = ++parentSelectionGeneration;
        if (!tableSelection.checkBox.isSelected()) {
            for (TypeSelection ts : parented) {
                if (syncCheckboxState) {
                    ts.checkBox.setSelected(false);
                }
                ts.custom = true;
                ts.customObjects.clear();
                updateSelectedLabel(ts);
            }
            refreshMappingEditButton();
            return;
        }
        if (!tableSelection.custom) {
            // 表为“全部”时，三类对象也使用当前范围的类型级全量选择。
            for (TypeSelection ts : parented) {
                if (syncCheckboxState) {
                    ts.checkBox.setSelected(true);
                }
                ts.custom = false;
                ts.customObjects.clear();
                updateSelectedLabel(ts);
            }
            refreshMappingEditButton();
            return;
        }

        java.util.Set<String> selectedTables =
                normalizedTableNames(tableSelection.customObjects.keySet());
        if (selectedTables.isEmpty() || !sourceScopeComplete()) {
            for (TypeSelection ts : parented) {
                if (syncCheckboxState) {
                    ts.checkBox.setSelected(false);
                }
                ts.custom = true;
                ts.customObjects.clear();
                updateSelectedLabel(ts);
            }
            refreshMappingEditButton();
            return;
        }

        Connect source = sourceChoiceBox.getValue();
        String catalog = currentSourceCatalog();
        String schema = currentSourceSchema();
        String scopeKey = scopeKey(catalog, schema);
        boolean cacheMatches = Objects.equals(scopeKey, parentSelectionScopeKey)
                && parentObjectCache.keySet().containsAll(List.of(
                        MigrationObjectRef.Kind.INDEX,
                        MigrationObjectRef.Kind.FOREIGN_KEY,
                        MigrationObjectRef.Kind.TRIGGER));
        if (cacheMatches) {
            applyParentedSelections(parented, selectedTables, parentObjectCache,
                    syncCheckboxState);
            return;
        }

        /*
         * 全选对象时，外键/索引/触发器清单刚刚已经加载完成。直接复用其中的
         * name→parent，不再另开连接重复查询这三类对象。
         */
        if (objectListsLoaded
                && objectListsMatch(source.getId(), catalog, schema)) {
            Map<MigrationObjectRef.Kind, Map<String, String>> loaded =
                    new EnumMap<>(MigrationObjectRef.Kind.class);
            for (TypeSelection ts : parented) {
                Map<String, String> parents = new LinkedHashMap<>();
                for (MigrationObjectRef ref : objectLists.getOrDefault(ts.kind, List.of())) {
                    if (ref != null && ref.name() != null && !ref.name().isBlank()) {
                        parents.put(ref.name(),
                                ref.parent() == null ? "" : ref.parent());
                    }
                }
                loaded.put(ts.kind, parents);
            }
            parentSelectionScopeKey = scopeKey;
            parentObjectCache.clear();
            parentObjectCache.putAll(loaded);
            applyParentedSelections(parented, selectedTables, loaded,
                    syncCheckboxState);
            return;
        }

        String databaseLocale = sourceDatabaseLocales.get(catalog);
        AppExecutor.runAsync(() -> {
            Map<MigrationObjectRef.Kind, Map<String, String>> loaded =
                    new EnumMap<>(MigrationObjectRef.Kind.class);
            try {
                Connect sessionConnect = buildSessionConnect(source, catalog, schema, databaseLocale);
                String dbName = schema != null && !schema.isBlank() ? schema : catalog;
                try (MetadataLoadTimeout timeout = MetadataLoadTimeout.start();
                     Connection conn = BackgroundSqlService.getConnectionService()
                             .getConnectionWithSessionInit(sessionConnect)) {
                    for (MigrationObjectRef.Kind kind : List.of(
                            MigrationObjectRef.Kind.INDEX,
                            MigrationObjectRef.Kind.FOREIGN_KEY,
                            MigrationObjectRef.Kind.TRIGGER)) {
                        timeout.check();
                        loaded.put(kind, toParentMap(
                                fetchObjectReferences(sessionConnect, conn, dbName, kind), kind));
                    }
                }
            } catch (Exception e) {
                log.warn("load parented migration objects failed", e);
            }
            Platform.runLater(() -> {
                if (generation != parentSelectionGeneration
                        || !Objects.equals(scopeKey,
                        scopeKey(currentSourceCatalog(), currentSourceSchema()))) {
                    return;
                }
                parentSelectionScopeKey = scopeKey;
                parentObjectCache.clear();
                parentObjectCache.putAll(loaded);
                applyParentedSelections(parented, selectedTables, loaded,
                        syncCheckboxState);
            });
        });
    }

    private void applyParentedSelections(List<TypeSelection> parented,
                                         java.util.Set<String> selectedTables,
                                         Map<MigrationObjectRef.Kind, Map<String, String>> parentMaps,
                                         boolean syncCheckboxState) {
        for (TypeSelection ts : parented) {
            Map<String, String> filtered = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry
                    : parentMaps.getOrDefault(ts.kind, Map.of()).entrySet()) {
                if (selectedTables.contains(normalizedTableName(entry.getValue()))) {
                    filtered.put(entry.getKey(), entry.getValue());
                }
            }
            if (syncCheckboxState) {
                ts.checkBox.setSelected(!filtered.isEmpty());
            }
            ts.custom = true;
            ts.customObjects.clear();
            ts.customObjects.putAll(filtered);
            updateSelectedLabel(ts);
        }
        refreshMappingEditButton();
    }

    private static java.util.Set<String> normalizedTableNames(
            java.util.Collection<String> tableNames) {
        java.util.Set<String> result = new java.util.LinkedHashSet<>();
        if (tableNames != null) {
            for (String tableName : tableNames) {
                String normalized = normalizedTableName(tableName);
                if (!normalized.isEmpty()) {
                    result.add(normalized);
                }
            }
        }
        return result;
    }

    private static String normalizedTableName(String tableName) {
        if (tableName == null || tableName.isBlank()) {
            return "";
        }
        String value = tableName.trim();
        int dot = value.lastIndexOf('.');
        if (dot >= 0) {
            value = value.substring(dot + 1).trim();
        }
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"')
                    || (first == '`' && last == '`')
                    || (first == '[' && last == ']')) {
                value = value.substring(1, value.length() - 1);
            }
        }
        return value.replace("\"\"", "\"")
                .replace("``", "`")
                .replace("]]", "]")
                .toLowerCase(Locale.ROOT);
    }

    private void updateSelectedLabel(TypeSelection ts) {
        if (ts == null || ts.selectedLabel == null) {
            return;
        }
        int selected = ts.checkBox.isSelected()
                ? (ts.custom ? ts.customObjects.size() : ts.count)
                : 0;
        ts.selectedLabel.setText(String.format(
                I18n.t("migration.editor.selected_count", "Selected %d/%d"),
                selected, ts.count));
    }

    /** 编辑任务时优先用当前已加载列表；未刷新时回退到已保存数量。 */
    private void applyLocalTypeTotal(TypeSelection selection) {
        if (selection == null) {
            return;
        }
        selection.count = localTypeTotal(selection.kind);
        selection.countLabel.setText("(" + selection.count + ")");
        updateSelectedLabel(selection);
    }

    private int localTypeTotal(MigrationObjectRef.Kind kind) {
        if (editingTask == null) {
            return 0;
        }
        if (objectListsLoaded) {
            return objectLists.getOrDefault(kind, List.of()).size();
        }
        int savedTotal = editingTask.getObjectTotal(kind);
        if (savedTotal >= 0) {
            return savedTotal;
        }
        if (editingTask.getRunCountsJson() == null || editingTask.getRunCountsJson().isBlank()) {
            return 0;
        }
        try {
            org.json.JSONObject root = new org.json.JSONObject(editingTask.getRunCountsJson());
            org.json.JSONObject counts = root.optJSONObject(kind.name());
            if (counts == null) {
                return 0;
            }
            long total = counts.optLong("s", 0) + counts.optLong("f", 0);
            return (int) Math.min(Integer.MAX_VALUE, Math.max(0, total));
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            return 0;
        }
    }

    // ==================================================================
    // 自定义数据映射（全局类型映射，对所有表生效）
    // ==================================================================

    private void openMappingDialog() {
        Connect source = sourceChoiceBox.getValue();
        Connect target = targetChoiceBox.getValue();
        if (source == null || target == null) {
            return;
        }
        String taskName = nameField.getText() == null ? "" : nameField.getText().trim();
        String targetDatabase = targetDbChoiceBox.getValue();
        String targetSchema = targetSchemaChoiceBox.getValue();
        // 字段类型映射看源/目标所选库的 SQLMODE（库级属性按所选库直读）与库类型
        String sourceDatabase = currentSourceCatalog();
        String sourceSchema = currentSourceSchema();
        AppExecutor.runAsync(() -> {
            String sourceDbType = MigrationConnectInfo.resolveSourceEffectiveType(
                    source, sourceDatabase, sourceSchema);
            String targetDbType = MigrationConnectInfo.resolveTargetMappingType(
                    target, targetDatabase, targetSchema);
            String sourceSqlMode = MigrationConnectInfo.resolveSqlMode(source);
            String targetSqlMode = MigrationConnectInfo.resolveSqlMode(target);
            boolean sourceSupportsSqlMode = sourceSqlMode != null && !sourceSqlMode.isBlank()
                    && !"sqlmode=none".equalsIgnoreCase(sourceSqlMode.trim())
                    && PlatformResolvers.get().requirePlatform(source)
                    .has(PlatformCapability.SUPPORTS_SQL_MODE);
            boolean showTableSqlModeWarning = source.getDbtype() != null
                    && "GBASE 8S".equalsIgnoreCase(source.getDbtype())
                    && sourceSupportsSqlMode;
            Platform.runLater(() -> {
                MigrationMappingDialogController dialogController =
                        new MigrationMappingDialogController();
                Map<String, String> result = dialogController.showAndWait(
                        dialogStage, taskName, sourceDbType, targetDbType,
                        source.getDbtype(), target.getDbtype(), mappings,
                        skipTypeMapping, excludedMappingTypes,
                        sourceSqlMode, targetSqlMode, showTableSqlModeWarning);
                if (result != null) {
                    mappings = result;
                    skipTypeMapping = dialogController.isClearedAll();
                    excludedMappingTypes = new LinkedHashSet<>(
                            dialogController.getExcludedTypes());
                }
            });
        });
    }

    /** "编辑"映射按钮在源/目标连接已选时可用（全局映射不再要求表类型勾选/源范围）。 */
    private void refreshMappingEditButton() {
        if (editMappingButton == null) {
            return;
        }
        boolean enabled = sourceChoiceBox != null && sourceChoiceBox.getValue() != null
                && targetChoiceBox != null && targetChoiceBox.getValue() != null;
        boolean tableSelected = tableCheckBox == null || tableCheckBox.isSelected();
        editMappingButton.setDisable(!enabled || !tableSelected);
    }

    private void rememberMappingScope() {
        mappingScopeKey = currentMappingScopeKey();
    }

    /**
     * Clears task-level mappings when the source/target product or effective
     * SQLMODE changes. Database/schema changes only take effect through their
     * resolved SQLMODE, so unchanged type scopes keep the user's mappings.
     */
    private void refreshMappingScope() {
        if (applyingEcho) {
            return;
        }
        String current = currentMappingScopeKey();
        if (mappingScopeKey == null) {
            mappingScopeKey = current;
            return;
        }
        if (!mappingScopeKey.equals(current)) {
            mappingScopeKey = current;
            mappings = new LinkedHashMap<>();
            skipTypeMapping = false;
            excludedMappingTypes = new LinkedHashSet<>();
        }
    }

    private String currentMappingScopeKey() {
        return connectionScope(sourceChoiceBox) + "|" + sourceTaskSqlmode
                + "|" + connectionScope(targetChoiceBox) + "|" + targetTaskSqlmode;
    }

    private static String connectionScope(ComboBox<Connect> choiceBox) {
        Connect connect = choiceBox == null ? null : choiceBox.getValue();
        if (connect == null) {
            return "";
        }
        return connect.getId() + "|" + (connect.getDbtype() == null
                ? "" : connect.getDbtype());
    }

    /** 源数据库类型显示：dbtype 即时上屏；支持 sqlmode 的平台后台探测后补齐显示（与目标端同口径）。 */
    private void refreshSourceDbTypeLabel() {
        Connect source = sourceChoiceBox.getValue();
        int generation = ++sourceDbTypeProbeGeneration;
        if (source == null) {
            sourceDbTypeValue.setText("");
            return;
        }
        if (manualCountRefreshOnly && applyingEcho) {
            sourceDbTypeValue.setText(dbTypeDisplay(source.getDbtype(), sourceTaskSqlmode));
            return;
        }
        if (!sourceScopeComplete()) {
            return;
        }
        String sourceDatabase = currentSourceCatalog();
        String sourceSchema = currentSourceSchema();
        AppExecutor.runAsync(() -> {
            String sqlMode = MigrationConnectInfo.liveSqlModeForDisplay(
                    source, sourceDatabase, sourceSchema);
            String dbtype = source.getDbtype() == null ? "" : source.getDbtype();
            String text = dbTypeDisplay(dbtype, sqlMode);
            Platform.runLater(() -> {
                if (generation != sourceDbTypeProbeGeneration
                        || sourceChoiceBox.getValue() != source
                        || !Objects.equals(sourceDatabase, currentSourceCatalog())
                        || !Objects.equals(sourceSchema, currentSourceSchema())) {
                    return;
                }
                sourceTaskSqlmode = sqlMode == null ? "" : sqlMode;
                if (!Objects.equals(text, sourceDbTypeValue.getText())) {
                    sourceDbTypeValue.setText(text);
                }
                refreshMappingScope();
            });
        });
    }

    /** 目标数据库类型显示：dbtype 即时上屏；支持 sqlmode 的平台后台探测后补齐显示。 */
    private void refreshTargetDbTypeLabel() {
        Connect target = targetChoiceBox.getValue();
        int generation = ++targetDbTypeProbeGeneration;
        if (target == null) {
            targetDbTypeValue.setText("");
            return;
        }
        if (manualCountRefreshOnly && applyingEcho) {
            targetDbTypeValue.setText(dbTypeDisplay(target.getDbtype(), targetTaskSqlmode));
            return;
        }
        if (!targetScopeComplete()) {
            return;
        }
        String targetDatabase = targetDbChoiceBox.getValue();
        String targetSchema = targetSchemaChoiceBox.getValue();
        AppExecutor.runAsync(() -> {
            String sqlMode = MigrationConnectInfo.liveSqlModeForDisplay(
                    target, targetDatabase, targetSchema);
            String dbtype = target.getDbtype() == null ? "" : target.getDbtype();
            String text = dbTypeDisplay(dbtype, sqlMode);
            Platform.runLater(() -> {
                if (generation != targetDbTypeProbeGeneration
                        || targetChoiceBox.getValue() != target
                        || !Objects.equals(targetDatabase, targetDbChoiceBox.getValue())
                        || !Objects.equals(targetSchema, targetSchemaChoiceBox.getValue())) {
                    return;
                }
                targetTaskSqlmode = sqlMode == null ? "" : sqlMode;
                if (!Objects.equals(text, targetDbTypeValue.getText())) {
                    targetDbTypeValue.setText(text);
                }
                scheduleCharacterLengthDefaultsRule(false);
                refreshMappingScope();
            });
        });
    }

    private static String dbTypeDisplay(String dbtype, String sqlmode) {
        String type = dbtype == null ? "" : dbtype;
        return sqlmode == null || sqlmode.isBlank()
                ? type : type + " (" + sqlmode + ")";
    }

    // ==================================================================
    // 元数据读取（独立复制 Connect 会话，不用主树连接）
    // ==================================================================

    /** 可迁移对象类型；是否可读取、生成和执行由实际数据库结果决定。 */
    private static List<MigrationObjectRef.Kind> allKinds() {
        return MigrationObjectRef.allKinds();
    }

    /** 源端会话：schema 非空→catalog=库 + sessionCatalog=模式；否则走方言 setSessionCatalog。 */
    private static Connect buildSessionConnect(Connect source,
                                               String catalogName,
                                               String schemaName,
                                               String databaseLocale) {
        Connect sessionConnect = new Connect(source);
        DatabasePlatform platform = PlatformResolvers.get().requirePlatform(sessionConnect);
        if (schemaName != null && !schemaName.isBlank()) {
            sessionConnect.setCatalog(catalogName);
            sessionConnect.setSessionCatalog(schemaName);
        } else if (catalogName != null && !catalogName.isBlank()) {
            platform.connection().setSessionCatalog(sessionConnect, catalogName);
        }
        applyDatabaseLocale(sessionConnect, databaseLocale);
        return sessionConnect;
    }

    private void applySourceDatabaseLocale(Connect connect, String catalogName) {
        applyDatabaseLocale(connect, sourceDatabaseLocales.get(catalogName));
    }

    private static void applyDatabaseLocale(Connect connect, String databaseLocale) {
        if (connect == null || databaseLocale == null || databaseLocale.isBlank()) {
            return;
        }
        ConnectionPropertyUtil.applySupportedConnectionProperty(
                BackgroundSqlService.getConnectionService(),
                PlatformResolvers.get(),
                connect,
                "DB_LOCALE",
                databaseLocale.trim());
    }

    private static List<MetadataObjectRef> fetchObjectReferences(Connect connect,
                                                                  Connection conn,
                                                                  String dbName,
                                                                  MigrationObjectRef.Kind kind) throws Exception {
        if (kind == null || kind == MigrationObjectRef.Kind.ALL) {
            return List.of();
        }
        return com.dbboys.app.AppContext
                .get(com.dbboys.service.MetadataReferenceService.class)
                .load(connect, conn, dbName, MetadataObjectKind.valueOf(kind.name()));
    }

    /** 后台线程用：列出指定范围下某类型的全部对象名。 */
    private static List<String> loadObjectNames(Connect source, String catalog, String schema,
                                                String databaseLocale,
                                                MigrationObjectRef.Kind kind) throws Exception {
        Connect sessionConnect = buildSessionConnect(
                source, catalog, schema, databaseLocale);
        String dbName = schema != null && !schema.isBlank() ? schema : catalog;
        try (MetadataLoadTimeout timeout = MetadataLoadTimeout.start();
             Connection conn = BackgroundSqlService.getConnectionService().getConnectionWithSessionInit(sessionConnect)) {
            return com.dbboys.app.AppContext
                    .get(com.dbboys.service.MetadataReferenceService.class)
                    .loadNames(
                            sessionConnect, conn, dbName,
                            MetadataObjectKind.valueOf(kind.name()));
        }
    }

    /** 后台线程用：索引/外键/触发器的 对象名→宿主表 映射（一次元数据读取同时得到清单与宿主表）。 */
    private static java.util.Map<String, String> loadObjectParents(Connect source, String catalog,
                                                                   String schema,
                                                                   String databaseLocale,
                                                                   MigrationObjectRef.Kind kind) throws Exception {
        Connect sessionConnect = buildSessionConnect(
                source, catalog, schema, databaseLocale);
        String dbName = schema != null && !schema.isBlank() ? schema : catalog;
        try (MetadataLoadTimeout timeout = MetadataLoadTimeout.start();
             Connection conn = BackgroundSqlService.getConnectionService().getConnectionWithSessionInit(sessionConnect)) {
            List<MetadataObjectRef> objects = fetchObjectReferences(
                    sessionConnect, conn, dbName, kind);
            return toParentMap(objects, kind);
        }
    }

    private static java.util.Map<String, String> toParentMap(List<MetadataObjectRef> objects,
                                                             MigrationObjectRef.Kind kind) {
        java.util.Map<String, String> parents = new LinkedHashMap<>();
        if (objects == null) {
            return parents;
        }
        for (MetadataObjectRef object : objects) {
            if (object == null || object.name() == null || object.name().isBlank()) {
                continue;
            }
            if (isParentedKind(kind)) {
                parents.put(object.name(),
                        object.parent() == null ? "" : object.parent());
            }
        }
        return parents;
    }

    private static String kindKey(MigrationObjectRef.Kind kind) {
        return "migration.kind." + kind.name().toLowerCase(Locale.ROOT);
    }

    private static String kindFallback(MigrationObjectRef.Kind kind) {
        return switch (kind) {
            case TABLE -> "Tables";
            case VIEW -> "Views";
            case SEQUENCE -> "Sequences";
            case SYNONYM -> "Synonyms";
            case TRIGGER -> "Triggers";
            case FUNCTION -> "Functions";
            case PROCEDURE -> "Procedures";
            case PACKAGE -> "Packages";
            case TYPE -> "Types";
            case INDEX -> "Indexes";
            case FOREIGN_KEY -> "Foreign Keys";
            case QUEUE -> "Queues";
            case JOB -> "Jobs";
            case ALL -> "All";
        };
    }

    /** 索引/外键/触发器没有 WHERE 条件，refs/自定义挑选的 value 槽借存宿主表名（parent）。 */
    private static boolean isParentedKind(MigrationObjectRef.Kind kind) {
        return kind == MigrationObjectRef.Kind.INDEX
                || kind == MigrationObjectRef.Kind.FOREIGN_KEY
                || kind == MigrationObjectRef.Kind.TRIGGER;
    }

    /** ref → customObjects 的 value：索引/外键/触发器取宿主表名，其余取 WHERE 条件。 */
    private static String slotValue(MigrationObjectRef ref) {
        if (isParentedKind(ref.kind())) {
            return ref.parent() == null ? "" : ref.parent();
        }
        return ref.where() == null ? "" : ref.where();
    }

    // ==================================================================
    // 勾选编码为 List<MigrationObjectRef>
    // ==================================================================

    /**
     * 勾选且范围为全部 → 类型级通配 ref；自定义 → 每个选中对象一条显式 ref；
     * 未勾选类型不产生 ref。源范围未选完整时返回空（校验会报"至少一个对象"）。
     */
    private List<MigrationObjectRef> collectObjectRefs() {
        List<MigrationObjectRef> refs = new ArrayList<>();
        if (!sourceScopeComplete()) {
            return refs;
        }
        String catalog = currentSourceCatalog();
        String schema = currentSourceSchema();
        for (TypeSelection ts : typeSelections) {
            if (!ts.checkBox.isSelected()) {
                continue;
            }
            if (ts.custom) {
                for (java.util.Map.Entry<String, String> entry : ts.customObjects.entrySet()) {
                    if (isParentedKind(ts.kind)) {
                        // value 槽存的是宿主表名
                        refs.add(new MigrationObjectRef(catalog, schema, ts.kind,
                                entry.getKey(), null, entry.getValue()));
                    } else {
                        refs.add(new MigrationObjectRef(catalog, schema, ts.kind,
                                entry.getKey(), entry.getValue()));
                    }
                }
            } else {
                refs.add(MigrationObjectRef.kindWildcard(catalog, schema, ts.kind));
            }
        }
        return refs;
    }

    /** 勾选类型下实际可迁移对象数量：自定义按已选对象数，全量按已加载数量。 */
    private int selectedObjectCount() {
        int total = 0;
        for (TypeSelection ts : typeSelections) {
            if (!ts.checkBox.isSelected()) {
                continue;
            }
            total += ts.custom
                    ? ts.customObjects.size()
                    : Math.max(1, ts.count);
        }
        return total;
    }

    // ==================================================================
    // 校验与保存
    // ==================================================================

    private boolean validateInput() {
        if (!isValidCharacterLengthChange(
                characterLengthChangeComboBox.getEditor().getText())) {
            showError(I18n.t("migration.error.invalid_character_length_change",
                    "Character length change must be N/A or an operator followed by a positive integer"));
            return false;
        }
        if (!isValidCharacterMaxLength(charMaxLengthField.getText())) {
            showError(I18n.t("migration.error.invalid_character_max_length",
                    "Maximum character length must be empty or a positive integer"));
            return false;
        }
        if (!isValidCharacterMaxLength(varcharMaxLengthField.getText())) {
            showError(I18n.t("migration.error.invalid_character_max_length",
                    "Maximum character length must be empty or a positive integer"));
            return false;
        }
        if (!normalizeCharacterOverflowType(charOverflowTypeField.getText()).isEmpty()
                && normalizeCharacterMaxLength(charMaxLengthField.getText()).isEmpty()) {
            showError(String.format(I18n.t("migration.error.overflow_requires_max",
                    "A maximum length is required when an overflow type is configured for %s"),
                    "CHAR"));
            return false;
        }
        if (!normalizeCharacterOverflowType(varcharOverflowTypeField.getText()).isEmpty()
                && normalizeCharacterMaxLength(varcharMaxLengthField.getText()).isEmpty()) {
            showError(String.format(I18n.t("migration.error.overflow_requires_max",
                    "A maximum length is required when an overflow type is configured for %s"),
                    "VARCHAR"));
            return false;
        }
        if (nameField.getText() == null || nameField.getText().isBlank()) {
            showError(I18n.t("migration.error.no_name", "Please enter a task name"));
            return false;
        }
        // 新建/编辑重命名：任务名不能与除自身外的现有任务重复（大小写不敏感，直接查库）
        String newName = nameField.getText().trim();
        long excludeTaskId = editingTask == null ? 0L : editingTask.getId();
        if (LocalDbRepository.checkMigrationTaskNameExists(newName, excludeTaskId)) {
            showError(String.format(I18n.t("migration.error.name_exists",
                    "Task name \"%s\" is already in use"), newName));
            return false;
        }
        Connect source = sourceChoiceBox.getValue();
        Connect target = targetChoiceBox.getValue();
        if (source == null || target == null
                || (source.getId() == target.getId() && sameSourceTargetScope())) {
            showError(I18n.t("migration.error.same_connection",
                    "Source and target connections must be different"));
            return false;
        }
        if (Boolean.TRUE.equals(target.getReadonly())) {
            showError(I18n.t("migration.error.target_readonly",
                    "目标连接为只读，禁止执行迁移写入。"));
            return false;
        }
        if (collectObjectRefs().isEmpty() || selectedObjectCount() < 1) {
            showError(I18n.t("migration.error.no_objects",
                    "Please select at least one object"));
            return false;
        }
        if (!ddlCheckBox.isSelected() && !dataCheckBox.isSelected()) {
            showError(I18n.t("migration.error.no_mode",
                    "Please select structure (DDL) and/or data to migrate"));
            return false;
        }
        try {
            DatabasePlatform.CatalogModel model =
                    PlatformResolvers.get().requirePlatform(target).catalogModel();
            boolean needDb = model != DatabasePlatform.CatalogModel.SCHEMA;
            boolean needSchema = model != DatabasePlatform.CatalogModel.DATABASE;
            if ((needDb && isBlank(targetDbChoiceBox.getValue()))
                    || (needSchema && isBlank(targetSchemaChoiceBox.getValue()))) {
                showError(I18n.t("migration.error.no_target_catalog",
                        "Please select target database/schema"));
                return false;
            }
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            showError(I18n.t("migration.error.no_target_catalog",
                    "Please select target database/schema"));
            return false;
        }
        return true;
    }

    /** 校验通过后把表单写回任务（新建则 new），不落库，由调用方持久化。 */
    private void save(boolean startAfter) {
        if (!validateInput()) {
            return;
        }
        completeSave(startAfter, sourceTaskSqlmode, targetTaskSqlmode);
    }

    private void completeSave(boolean startAfter, String sourceSqlMode, String targetSqlMode) {
        MigrationTask task = editingTask == null ? new MigrationTask() : editingTask;
        task.setName(nameField.getText().trim());
        task.setSourceId(sourceChoiceBox.getValue().getId());
        task.setTargetId(targetChoiceBox.getValue().getId());
        task.setSourceSqlmode(sourceSqlMode);
        task.setTargetSqlmode(targetSqlMode);
        task.setSourceDatabase(currentSourceCatalog());
        task.setSourceSchema(currentSourceSchema());
        String sourceLocaleName = sourceDbChoiceBox.getValue();
        if (sourceLocaleName == null || sourceLocaleName.isBlank()) {
            sourceLocaleName = sourceSchemaChoiceBox.getValue();
        }
        String sourceLocale = sourceLocaleName == null
                ? null : sourceDatabaseLocales.get(sourceLocaleName);
        if (sourceLocale != null && !sourceLocale.isBlank()) {
            task.setSourceDbLocale(sourceLocale);
        }
        task.setSavePreviewObjects(collectSavePreviewObjects());
        task.setTargetDatabase(targetDbChoiceBox.getValue());
        task.setTargetSchema(targetSchemaChoiceBox.getValue());
        String targetLocaleName = targetDbChoiceBox.getValue();
        if (targetLocaleName == null || targetLocaleName.isBlank()) {
            targetLocaleName = targetSchemaChoiceBox.getValue();
        }
        String targetLocale = targetLocaleName == null
                ? null : targetDatabaseLocales.get(targetLocaleName);
        if (targetLocale != null && !targetLocale.isBlank()) {
            task.setTargetDbLocale(targetLocale);
        }
        task.setMigrateDdl(ddlCheckBox.isSelected());
        task.setMigrateData(dataCheckBox.isSelected());
        task.setTruncateTable(truncateCheckBox.isSelected());
        task.setMaskTables(maskTableNames);
        task.setOverwrite(overwriteCheckBox.isSelected());
        task.setVerifyRows(verifyRowsCheckBox.isSelected());
        task.setVerifyData(verifyDataCheckBox.isSelected());
        // 读/写线程数输入框：非法输入/小于 1 回退为默认值 10
        task.setReadThreadCount(parseThreadCount(readThreadCountField));
        task.setWriteThreadCount(parseThreadCount(writeThreadCountField));
        task.setCommitBatchSize(parseCommitBatchSize(commitBatchSizeField));
        task.setCharacterLengthChange(normalizeCharacterLengthChange(
                characterLengthChangeComboBox.getEditor().getText()));
        task.setCharMaxLength(normalizeCharacterMaxLength(charMaxLengthField.getText()));
        task.setCharOverflowType(normalizeCharacterOverflowType(charOverflowTypeField.getText()));
        task.setCharOverflowIncludeLength(charOverflowIncludeLengthCheckBox.isSelected());
        task.setVarcharMaxLength(normalizeCharacterMaxLength(varcharMaxLengthField.getText()));
        task.setVarcharOverflowType(normalizeCharacterOverflowType(
                varcharOverflowTypeField.getText()));
        task.setVarcharOverflowIncludeLength(
                varcharOverflowIncludeLengthCheckBox.isSelected());
        task.setObjectRefs(collectObjectRefs());
        task.setMappings(mappings);
        task.setSkipTypeMapping(skipTypeMapping);
        task.setExcludedMappingTypes(excludedMappingTypes);
        Map<MigrationObjectRef.Kind, Integer> objectTotals =
                new EnumMap<>(MigrationObjectRef.Kind.class);
        for (TypeSelection selection : typeSelections) {
            objectTotals.put(selection.kind, Math.max(0, selection.count));
        }
        task.setObjectTotals(objectTotals);
        resultTask = task;
        startRequested = startAfter;
        dialogStage.close();
    }

    /** 按当前勾选范围生成迁移详情；未刷新列表时以 SQLite 已有明细作为候选对象。 */
    private List<MigrationObjectRef> collectSavePreviewObjects() {
        List<MigrationObjectRef> candidates = currentDetailCandidates();
        List<MigrationObjectRef> details = new ArrayList<>();
        Set<String> added = new java.util.HashSet<>();
        for (MigrationObjectRef selected : collectObjectRefs()) {
            if (selected == null) {
                continue;
            }
            if (selected.name() != null) {
                addDetailIfAbsent(details, added, selected);
                continue;
            }
            for (MigrationObjectRef candidate : candidates) {
                if (candidate == null || candidate.name() == null) {
                    continue;
                }
                if (selected.kind() != MigrationObjectRef.Kind.ALL
                        && selected.kind() != candidate.kind()) {
                    continue;
                }
                if (!Objects.equals(blankToNull(selected.catalog()),
                        blankToNull(candidate.catalog()))
                        || !Objects.equals(blankToNull(selected.schema()),
                        blankToNull(candidate.schema()))) {
                    continue;
                }
                addDetailIfAbsent(details, added, candidate);
            }
        }
        return details;
    }

    /** 当前完整列表优先；未刷新时直接使用 SQLite 中已有迁移明细。 */
    private List<MigrationObjectRef> currentDetailCandidates() {
        Connect source = sourceChoiceBox.getValue();
        if (source != null && objectListsLoaded
                && objectListsMatch(source.getId(), currentSourceCatalog(), currentSourceSchema())) {
            List<MigrationObjectRef> all = new ArrayList<>();
            for (List<MigrationObjectRef> refs : objectLists.values()) {
                all.addAll(refs);
            }
            return all;
        }
        if (initialDetailScopeKey == null
                || !initialDetailScopeKey.equals(scopeKey(
                currentSourceCatalog(), currentSourceSchema()))) {
            return List.of();
        }
        List<MigrationObjectRef> persisted = persistedDetailObjects();
        return persisted == null ? List.of() : persisted;
    }

    private static String taskSourceScopeKey(MigrationTask task) {
        if (task == null) {
            return null;
        }
        String catalog = blankToNull(task.getSourceDatabase());
        String schema = blankToNull(task.getSourceSchema());
        if (catalog == null) {
            for (MigrationObjectRef ref : task.getObjectRefs()) {
                if (ref != null) {
                    catalog = firstNonBlank(catalog, ref.catalog());
                    schema = firstNonBlank(schema, ref.schema());
                    break;
                }
            }
        }
        return scopeKey(catalog, schema);
    }

    private static void addDetailIfAbsent(List<MigrationObjectRef> details,
                                          Set<String> added,
                                          MigrationObjectRef ref) {
        String key = ref.kind().name() + '\n'
                + (ref.catalog() == null ? "" : ref.catalog()) + '\n'
                + (ref.schema() == null ? "" : ref.schema()) + '\n'
                + (ref.name() == null ? "" : ref.name()) + '\n'
                + (ref.where() == null ? "" : ref.where()) + '\n'
                + (ref.parent() == null ? "" : ref.parent());
        if (added.add(key)) {
            details.add(ref);
        }
    }

    private void showError(String message) {
        AlertUtil.CustomAlert(I18n.t("common.error", "Error"), message);
    }

    private void showConnectionFailureAsync(
            boolean source, Exception error, BooleanSupplier stillCurrent) {
        String titleKey = source
                ? "migration.error.source_connection_title"
                : "migration.error.target_connection_title";
        String titleFallback = source
                ? "Source connection failed"
                : "Target connection failed";
        String detail = error == null || error.getMessage() == null || error.getMessage().isBlank()
                ? String.valueOf(error)
                : error.getMessage();
        Runnable showIfCurrent = () -> {
            if (stillCurrent.getAsBoolean()) {
                if (source) {
                    if (sourceConnectionFailureShown) {
                        return;
                    }
                    sourceConnectionFailureShown = true;
                } else {
                    if (targetConnectionFailureShown) {
                        return;
                    }
                    targetConnectionFailureShown = true;
                }
                AlertUtil.CustomAlert(I18n.t(titleKey, titleFallback), detail);
            }
        };
        if (Platform.isFxApplicationThread()) {
            showIfCurrent.run();
        } else {
            Platform.runLater(showIfCurrent);
        }
    }

    /** 解析线程数输入框：空白/非数字/小于 1 一律回退默认值 10（输入框已用 TextFormatter 限数字）。 */
    private static int parseThreadCount(TextField field) {
        try {
            return Math.max(1, Integer.parseInt(field.getText().trim()));
        } catch (NumberFormatException ignored) {
            return 10;
        }
    }

    private static int parseCommitBatchSize(TextField field) {
        try {
            return Math.max(1, Integer.parseInt(field.getText().trim()));
        } catch (NumberFormatException ignored) {
            return 500;
        }
    }

    private static String normalizeCharacterLengthChange(String value) {
        if (value == null || value.isBlank()) {
            return "N/A";
        }
        String normalized = value.trim().replace('×', '*');
        return "N/A".equalsIgnoreCase(normalized) ? "N/A" : normalized;
    }

    private void setCharacterLengthChangeValue(String value) {
        String normalized = normalizeCharacterLengthChange(value);
        characterLengthChangeComboBox.setValue(normalized);
        characterLengthChangeComboBox.getEditor().setText(normalized);
    }

    private static boolean isValidCharacterLengthChange(String value) {
        String normalized = normalizeCharacterLengthChange(value);
        if ("N/A".equals(normalized)) {
            return true;
        }
        if (!normalized.matches("[*/+\\-]?\\d+")) {
            return false;
        }
        String digits = normalized.matches("[*/+\\-].*")
                ? normalized.substring(1) : normalized;
        try {
            return Integer.parseInt(digits) > 0;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static String normalizeCharacterMaxLength(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String normalized = value.trim();
        return "N/A".equalsIgnoreCase(normalized) ? "" : normalized;
    }

    private static boolean isValidCharacterMaxLength(String value) {
        String normalized = normalizeCharacterMaxLength(value);
        if (normalized.isEmpty()) {
            return true;
        }
        if (!normalized.matches("\\d+")) {
            return false;
        }
        try {
            return Integer.parseInt(normalized) > 0;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static String normalizeCharacterOverflowType(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String normalized = value.trim();
        return "N/A".equalsIgnoreCase(normalized) ? "" : normalized;
    }

    private static void setFixedWidth(Region control, double width) {
        control.setMinWidth(width);
        control.setPrefWidth(width);
        control.setMaxWidth(width);
    }

    private static void preventButtonShrink(Button button) {
        button.setMinWidth(Region.USE_PREF_SIZE);
    }

    private static void setOptionLabelWidth(Label label) {
        setFixedWidth(label, OPTION_LABEL_WIDTH);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank() || "N/A".equalsIgnoreCase(value.trim());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() || "N/A".equalsIgnoreCase(value.trim()) ? null : value;
    }

    // ==================================================================
    // 对象挑选子对话框（嵌套静态类）
    // ==================================================================

    /** 模态对象挑选：搜索过滤 + 全选/清空 + CheckBox 列表（后台加载）+ 确定/取消。 */
    private static final class ObjectPickerDialog {
        private static final double PICKER_W = 660;
        private static final double PICKER_H = 480;

            private static CheckBox plainCheckBox() {
                CheckBox cb = new CheckBox();
                cb.setText("");
                cb.setMnemonicParsing(false);
                cb.getStyleClass().add("table-check-box");
                cb.setAlignment(Pos.CENTER);
                return cb;
            }

            private static HBox centeredHeaderBox(CheckBox cb) {
                HBox box = new HBox(cb);
                box.setAlignment(Pos.CENTER);
                return box;
            }

            private static CheckBox cellCheckBox(BooleanProperty prop) {
                CheckBox cb = plainCheckBox();
                cb.selectedProperty().bindBidirectional(prop);
                return cb;
            }

        private static final class PickItem {
            final String name;
            final BooleanProperty selected;
            final javafx.beans.property.StringProperty where;
            final BooleanProperty mask;
            /** 索引/外键的宿主表名（其余类型为 null）。 */
            final String parent;

            PickItem(String name, boolean selected, String where, String parent, boolean mask) {
                this.name = name;
                this.selected = new SimpleBooleanProperty(selected);
                this.mask = new SimpleBooleanProperty(mask);
                this.where = new javafx.beans.property.SimpleStringProperty(
                        where == null ? "" : where);
                this.parent = parent;
            }
        }

        /** 返回选中对象的 ref 列表（master 列表顺序，含 WHERE 条件）；取消返回 null。 */
        static List<MigrationObjectRef> showAndWait(Window owner, MigrationObjectRef.Kind kind,
                                        Connect source, String catalog, String schema,
                                        String databaseLocale,
                                        java.util.Map<String, String> initialWhereByName,
                                        List<MigrationObjectRef> cachedObjects,
                                        boolean defaultSelectAll,
                                        Set<String> maskNamesInOut) {
            Stage stage = new Stage();

            TextField searchField = new TextField();
            searchField.promptTextProperty().bind(
                    I18n.bind("migration.editor.pick_search", "Search object name"));
            HBox topBar = new HBox(8, searchField);
            topBar.setAlignment(Pos.CENTER_LEFT);
            HBox.setHgrow(searchField, Priority.ALWAYS);
            Label placeholder = new Label();
            placeholder.textProperty().bind(I18n.bind("migration.status.loading", "Loading..."));
            ObservableList<PickItem> master = FXCollections.observableArrayList();
            FilteredList<PickItem> filtered = new FilteredList<>(master, item -> true);
            java.util.concurrent.atomic.AtomicBoolean itemsLoaded =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            boolean isTableKind = kind == MigrationObjectRef.Kind.TABLE;
TableView<PickItem> tableView = new com.dbboys.ui.component.CustomTableView<>();
            tableView.setItems(filtered);
            tableView.setContextMenu(null);
            tableView.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
            tableView.setPlaceholder(placeholder);
            tableView.setSortPolicy(t -> false);
            VBox.setVgrow(tableView, Priority.ALWAYS);

            CheckBox selectHeader = plainCheckBox();
            selectHeader.setAllowIndeterminate(false);
            CheckBox maskHeader = isTableKind ? plainCheckBox() : null;
            if (maskHeader != null) {
                maskHeader.setAllowIndeterminate(false);
                maskHeader.setTooltip(new Tooltip(I18n.t("migration.editor.mask_all", "全部脱敏")));
            }

            TableColumn<PickItem, BooleanProperty> selectCol = new TableColumn<>();
            selectCol.textProperty().bind(I18n.bind("migration.editor.select_all", "全选"));
            selectCol.setGraphic(centeredHeaderBox(selectHeader));
            selectCol.setPrefWidth(75);
            selectCol.setCellValueFactory(cd -> new javafx.beans.property.SimpleObjectProperty<>(cd.getValue().selected));
            selectCol.setCellFactory(c -> new TableCell<>() {
                @Override protected void updateItem(BooleanProperty prop, boolean empty) {
                    super.updateItem(prop, empty);
                    setText(null);
                    if (empty || prop == null) { setGraphic(null); return; }
                    setGraphic(cellCheckBox(prop));
                }
            });

            TableColumn<PickItem, String> nameCol = new TableColumn<>();
            nameCol.textProperty().bind(I18n.bind(kindKey(kind), kindFallback(kind)));
            nameCol.setPrefWidth(210);
            nameCol.setCellValueFactory(cd -> new javafx.beans.property.SimpleStringProperty(
                    isParentedKind(kind) && cd.getValue().parent != null && !cd.getValue().parent.isBlank()
                            ? cd.getValue().name + "  (" + cd.getValue().parent + ")" : cd.getValue().name));

            java.util.List<TableColumn<PickItem, ?>> columns = new ArrayList<>();
            columns.add(selectCol);
            columns.add(nameCol);
            if (isTableKind) {
                TableColumn<PickItem, String> whereCol = new TableColumn<>();
                whereCol.textProperty().bind(I18n.bind("migration.editor.where_hint", "WHERE 条件"));
                whereCol.setPrefWidth(210);
                whereCol.setCellValueFactory(cd -> new javafx.beans.property.SimpleStringProperty(cd.getValue().where.get()));
                whereCol.setCellFactory(c -> new TableCell<>() {
                    private final TextField field = new TextField();
                    private javafx.beans.property.StringProperty boundProp;
                    {
                        field.promptTextProperty().bind(I18n.bind("migration.editor.where_hint", "WHERE 条件（可选）"));
                    }
                    @Override protected void updateItem(String text, boolean empty) {
                        super.updateItem(text, empty);
                        setText(null);
                        if (boundProp != null) {
                            field.textProperty().unbindBidirectional(boundProp);
                            boundProp = null;
                        }
                        if (empty || getTableRow() == null || !(getTableRow().getItem() instanceof PickItem pi)) {
                            setGraphic(null);
                            return;
                        }
                        boundProp = pi.where;
                        field.textProperty().bindBidirectional(boundProp);
                        setGraphic(field);
                    }
                });
                TableColumn<PickItem, BooleanProperty> maskCol = new TableColumn<>();
                maskCol.textProperty().bind(I18n.bind("migration.editor.mask_checkbox", "脱敏"));
                maskCol.setGraphic(centeredHeaderBox(maskHeader));
                maskCol.setPrefWidth(85);
                maskCol.setCellValueFactory(cd -> new javafx.beans.property.SimpleObjectProperty<>(cd.getValue().mask));
                maskCol.setCellFactory(c -> new TableCell<>() {
                    @Override protected void updateItem(BooleanProperty prop, boolean empty) {
                        super.updateItem(prop, empty);
                        setText(null);
                        if (empty || prop == null) { setGraphic(null); return; }
                        setGraphic(cellCheckBox(prop));
                    }
                });
                columns.add(whereCol);
                columns.add(maskCol);
            }
            tableView.getColumns().addAll(columns);
            tableView.getColumns().forEach(col -> {
                col.setSortable(false);
                col.setReorderable(false);
            });

            final boolean[] headerGuard = {false};
            Runnable refreshHeaders = () -> {
                if (headerGuard[0]) return;
                headerGuard[0] = true;
                try {
                    int selCount = 0, maskCount = 0;
                    for (PickItem item : filtered) {
                        if (item.selected.get()) selCount++;
                        if (item.mask.get()) maskCount++;
                    }
                    selectHeader.setSelected(!filtered.isEmpty() && selCount == filtered.size());
                    if (maskHeader != null) {
                        maskHeader.setSelected(!filtered.isEmpty() && maskCount == filtered.size());
                    }
                } finally {
                    headerGuard[0] = false;
                }
            };
            selectHeader.setOnAction(e -> {
                if (headerGuard[0]) return;
                boolean on = selectHeader.isSelected();
                headerGuard[0] = true;
                try {
                    for (PickItem item : filtered) item.selected.set(on);
                } finally {
                    headerGuard[0] = false;
                }
            });
            if (maskHeader != null) {
                maskHeader.setOnAction(e -> {
                    if (headerGuard[0]) return;
                    boolean on = maskHeader.isSelected();
                    headerGuard[0] = true;
                    try {
                        for (PickItem item : filtered) item.mask.set(on);
                    } finally {
                        headerGuard[0] = false;
                    }
                });
            }
            searchField.textProperty().addListener((obs, o, n) -> {
                String needle = n == null ? "" : n.trim().toLowerCase(Locale.ROOT);
                filtered.setPredicate(item -> needle.isEmpty()
                        || item.name.toLowerCase(Locale.ROOT).contains(needle)
                        || (item.parent != null
                                && item.parent.toLowerCase(Locale.ROOT).contains(needle)));
                if (itemsLoaded.get() && filtered.isEmpty()) {
                    placeholder.textProperty().unbind();
                    placeholder.setText("");
                }
                refreshHeaders.run();
            });
            VBox content = new VBox(8, topBar, tableView);

            List<MigrationObjectRef> result = new ArrayList<>();

            if (cachedObjects != null) {
                List<PickItem> items = new ArrayList<>(cachedObjects.size());
                for (MigrationObjectRef ref : cachedObjects) {
                    if (ref == null || ref.name() == null || ref.name().isBlank()) {
                        continue;
                    }
                    String slot = initialWhereByName == null ? null
                            : initialWhereByName.get(ref.name());
                    String parent = isParentedKind(kind)
                            ? firstNonBlank(ref.parent(), slot) : null;
                    items.add(new PickItem(ref.name(),
                            defaultSelectAll || (initialWhereByName != null
                                    && initialWhereByName.containsKey(ref.name())),
                            slot, parent, maskNamesInOut != null && maskNamesInOut.contains(ref.name())));
                }
                items.sort(Comparator
                        .comparing((PickItem item) -> item.name.trim(),
                                String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(item -> item.name.trim()));
                master.setAll(items);
                for (PickItem item : master) {
                    item.selected.addListener((obs, ov, nv) -> refreshHeaders.run());
                    if (isTableKind) item.mask.addListener((obs, ov, nv) -> refreshHeaders.run());
                }
                refreshHeaders.run();
 itemsLoaded.set(true);
                placeholder.textProperty().unbind();
                placeholder.setText(items.isEmpty() ? "(0)" : "");
            } else {
                // 当前编辑会话没有对象列表时才按需读取；刷新后直接复用内存列表。
                AppExecutor.runAsync(() -> {
                    List<String> names;
                    java.util.Map<String, String> parents = java.util.Map.of();
                    String error = null;
                    try {
                        if (isParentedKind(kind)) {
                            parents = loadObjectParents(
                                    source, catalog, schema, databaseLocale, kind);
                            names = new ArrayList<>(parents.keySet());
                        } else {
                            names = loadObjectNames(
                                    source, catalog, schema, databaseLocale, kind);
                        }
                    } catch (Exception e) {
                        log.warn("load picker objects failed", e);
                        names = List.of();
                        error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    }
                    String loadError = error;
                    List<PickItem> items = new ArrayList<>();
                    for (String name : names) {
                        String slot = initialWhereByName == null ? null
                                : initialWhereByName.get(name);
                        String parent = isParentedKind(kind)
                                ? parents.getOrDefault(name, slot == null ? "" : slot)
                                : null;
                        items.add(new PickItem(name,
                                defaultSelectAll || (initialWhereByName != null
                                        && initialWhereByName.containsKey(name)),
                                slot, parent, maskNamesInOut != null && maskNamesInOut.contains(name)));
                    }
                    items.sort(Comparator
                            .comparing((PickItem item) -> item.name.trim(),
                                    String.CASE_INSENSITIVE_ORDER)
                            .thenComparing(item -> item.name.trim()));
                    Platform.runLater(() -> {
                        master.setAll(items);
                for (PickItem item : master) {
                    item.selected.addListener((obs, ov, nv) -> refreshHeaders.run());
                    if (isTableKind) item.mask.addListener((obs, ov, nv) -> refreshHeaders.run());
                }
                refreshHeaders.run();
 itemsLoaded.set(true);
                        placeholder.textProperty().unbind();
                        if (loadError != null) {
                            placeholder.setText(loadError);
                        } else if (items.isEmpty()) {
                            placeholder.setText("(0)");
                        } else if (filtered.isEmpty()) {
                            placeholder.setText("");
                        }
                    });
                });
            }

            String kindLabel = I18n.t(kindKey(kind), kindFallback(kind));
            ButtonType okType = new ButtonType(
                    I18n.t("common.confirm", "Confirm"), ButtonBar.ButtonData.OK_DONE);
            ButtonType cancelType = new ButtonType(
                    I18n.t("common.cancel", "Cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
            AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                    String.format(I18n.t("migration.editor.pick_title", "Select %s objects"), kindLabel),
                    content,
                    PICKER_W,
                    PICKER_H,
                    okType,
                    cancelType);
            Button okButton = dialog.getButton(okType);
            okButton.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
                for (PickItem item : master) {
                    if (item.selected.get()) {
                        result.add(isParentedKind(kind)
                                ? new MigrationObjectRef(catalog, schema, kind, item.name, null, item.parent)
                                : new MigrationObjectRef(catalog, schema, kind,
                                        item.name, item.where.get()));
                    }
                }
                if (maskNamesInOut != null) {
                    Set<String> pickedMasks = new LinkedHashSet<>();
                    for (PickItem item : master) {
                        if (item.selected.get() && item.mask.get()) pickedMasks.add(item.name);
                    }
                    maskNamesInOut.clear();
                    maskNamesInOut.addAll(pickedMasks);
                }
            });
            ButtonType pickedType = dialog.showAndWait();
            return pickedType == okType ? result : null;
        }

    }
}
