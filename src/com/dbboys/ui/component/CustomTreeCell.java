package com.dbboys.ui.component;

import com.dbboys.core.PlatformCapability;import com.dbboys.ui.treemodel.*;

import com.dbboys.app.AppContext;
import com.dbboys.app.AppState;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.dialog.PopupWindowUtil;
import com.dbboys.ui.util.TabpaneUtil;
import com.dbboys.ui.controller.tree.TreeDdlViewHandler;
import com.dbboys.ui.controller.tree.TreeNavigator;
import com.dbboys.ui.controller.tree.TreeObjectCrudHandler;
import com.dbboys.ui.controller.tree.TreeViewUtil;
import com.dbboys.model.*;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableValue;
import javafx.beans.value.ChangeListener;
import javafx.event.EventHandler;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.SVGPath;
import javafx.util.Duration;

import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.List;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public class CustomTreeCell extends TreeCell<TreeData> {
    private static final Logger log = LogManager.getLogger(CustomTreeCell.class);
    private static final String DRAG_PAYLOAD = "DATABASEOBJECTDRAG";
    private static final String CONNECTED_TEXT_STYLE = "tree-cell-name-connected";
    private static final String DISCONNECTED_TEXT_STYLE = "tree-cell-name-disconnected";
    private static final String CONNECTED_TREE_STYLE = "tree-cell-connection-connected";
    private static final String PRIMARY_ICON_STYLE = "icon-primary";
    private static final String WARN_ICON_STYLE = "icon-warn";
    private static final String INACTIVE_ICON_STYLE = "icon-inactive";
    private static final Pattern COUNT_INFO_PATTERN = Pattern.compile("^\\s*(\\d+)\\s*[个個](?:\\s*/\\s*(.+))?\\s*$");
    private static final double ICON_SLOT_SIZE = IconFactory.DATABASE_ICON_SLOT_SIZE;
    private final TreeCellHoverSupport hoverSupport = new TreeCellHoverSupport(this);

    private final int iconSize = 11;
    private final Label nameLabel = new Label();
    private final ImageView loadingIcon = IconFactory.loadingImageView(1);
    private final ImageView runningIcon = IconFactory.loadingImageView(1);
    private final ImageView nodeIconImage = new ImageView();
    private final SVGPath nodeIcon = new SVGPath();
    private final SVGPath lockIcon = new SVGPath();
    private final SVGPath warnIcon = new SVGPath();
    private final SVGPath defaultDbIcon = new SVGPath();
    private final Circle connectionStatusDot = new Circle(3);
    private final Group nodeIconGroup = new Group(nodeIcon, nodeIconImage);
    private final Group defaultDbIconGroup = new Group(defaultDbIcon);
    private final Group warnIconGroup = new Group(warnIcon);
    private final Group lockIconGroup = new Group(lockIcon);

    private final StackPane nodeIconStackpane = new StackPane(nodeIconGroup);
    private final HBox graphicHbox = new HBox();
    private final Region spacer = new Region();
    private final Label descripLabel = new Label();
    private final Tooltip tooltip = new Tooltip();
    private Connect observedConnect;
    private ChangeListener<Boolean> connectionStateListener;
    private final EventHandler<ContextMenuEvent> hideTooltipOnContextMenuFilter = e -> tooltip.hide();
 
    public CustomTreeCell() {
        loadingIcon.setFitWidth(iconSize);
        loadingIcon.setFitHeight(iconSize);
        runningIcon.setFitWidth(iconSize);
        runningIcon.setFitHeight(iconSize);
        nodeIconImage.setFitWidth(ICON_SLOT_SIZE);
        nodeIconImage.setFitHeight(ICON_SLOT_SIZE);
        nodeIconImage.setPreserveRatio(true);
        nodeIconImage.setSmooth(true);
        nodeIconImage.setVisible(false);
        connectionStatusDot.getStyleClass().add("tree-connection-status-dot");
        connectionStatusDot.setVisible(false);
        connectionStatusDot.setManaged(false);
        applyPrimaryIconStyle(nodeIcon);
        lockIcon.setScaleX(0.45);
        lockIcon.setScaleY(0.45);
        lockIcon.setContent(IconPaths.TREECELL_LOCK);

        graphicHbox.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(spacer, Priority.ALWAYS);
        tooltip.setShowDelay(Duration.millis(100));
        descripLabel.getStyleClass().add("tree-cell-description");

        warnIcon.setContent(IconPaths.CHECK_WARN);
        warnIcon.setScaleX(0.4);
        warnIcon.setScaleY(0.4);
        applyWarnIconStyle(warnIcon);

        defaultDbIcon.setScaleX(0.5);
        defaultDbIcon.setScaleY(0.5);
        defaultDbIcon.setContent(IconPaths.METADATA_SET_DEFAULT_DATABASE_ITEM);
        applyPrimaryIconStyle(defaultDbIcon);

        treeViewProperty().addListener((obs, oldTv, newTv) -> {
            if (oldTv != null) {
                oldTv.removeEventFilter(ContextMenuEvent.CONTEXT_MENU_REQUESTED, hideTooltipOnContextMenuFilter);
            }
            if (newTv != null) {
                newTv.addEventFilter(ContextMenuEvent.CONTEXT_MENU_REQUESTED, hideTooltipOnContextMenuFilter);
            }
        });

    }

    @Override
    protected void updateItem(TreeData item, boolean empty) {
        hoverSupport.reset();
        super.updateItem(item, empty);
        resetCellVisualState();
        if (item == null || empty) {
            return;
        }
        TreeItem<TreeData> treeItem = getTreeItem();
        if (treeItem == null) {
            return;
        }
        applyMetadataDecorationPolicy(treeItem);
        if(item instanceof Loading){
                renderLoading();
            }else if(item instanceof Connecting){
                renderConnecting();
            }
            else if(item instanceof ConnectFolder){
                renderConnectFolder(item, treeItem);
            }
            else if(item instanceof Connect connect){
                renderConnect(connect, item);
            }
            else if(item instanceof SchemaFolder){
                nodeIcon.setContent(IconPaths.TREECELL_USER_FOLDER);
                nodeIcon.setScaleX(0.65);
                nodeIcon.setScaleY(0.65);
                applyPrimaryIconStyle(nodeIcon);
                bindCellText(item);
                setGraphic(nodeIconStackpane);
            }
            else if(item instanceof DatabaseFolder){
                nodeIcon.setContent(IconPaths.TREECELL_DATABASE_FOLDER);
                nodeIcon.setScaleX(0.13);
                nodeIcon.setScaleY(0.13);
                applyPrimaryIconStyle(nodeIcon);
                bindCellText(item);
                setGraphic(nodeIconStackpane);
            }
            else if(item instanceof CatalogNode database){
                renderDatabase(database, item, treeItem);
            }
            else if(item instanceof ObjectFolder objectFolder){
                nodeIcon.setContent(IconPaths.TREECELL_OBJECT_FOLDER);
                nodeIcon.setScaleX(0.5);
                nodeIcon.setScaleY(0.5);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                bindLocalizedCountInfo(descripLabel, objectFolder.descriptionProperty());
                graphicHbox.getChildren().clear();
                graphicHbox.getChildren().addAll(nodeIconStackpane,nameLabel, spacer,descripLabel);
                setGraphic(graphicHbox);
            }
            else if(item instanceof SysTable){
                SysTable sysTable=(SysTable)item;
                nodeIcon.setContent(IconPaths.TREECELL_TABLE);
                nodeIcon.setScaleX(0.38);
                nodeIcon.setScaleY(0.38);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                warnIcon.visibleProperty().unbind();
                warnIcon.visibleProperty().bind(Bindings.createBooleanBinding(
                        () -> isDangerousTableType(sysTable.getTableTypeCode()),
                        sysTable.tableTypeCodeProperty()
                ));
                descripLabel.textProperty().unbind();
                if ("view".equals(sysTable.getTableTypeCode())) {
                    nodeIcon.setContent(IconPaths.TREECELL_VIEW);
                    nodeIcon.setScaleX(0.55);
                    nodeIcon.setScaleY(0.55);
                    descripLabel.setText("VIEW");
                }else{
                    bindRowsSizeText(descripLabel, sysTable.nrowsProperty(), sysTable.totalsizeProperty());
                }
                bindMetadataTooltip(sysTable, DatabasePlatform.MetadataObjectType.SYS_TABLE);

            }
            else if(item instanceof Table table){
                renderTable(table, item);
            }
            else if(item instanceof View view){
                renderView(view, item);
            }
            else if(item instanceof Index){
                Index index=(Index)item;
                nodeIcon.setContent(IconPaths.TREECELL_INDEX);
                nodeIcon.setScaleX(0.5);
                nodeIcon.setScaleY(0.5);
                applyPrimaryIconStyle(nodeIcon);
                warnIcon.visibleProperty().unbind();
                warnIcon.visibleProperty().bind(index.isdisabledProperty());
                nameLabel.textProperty().unbind();
                nameLabel.textProperty().bind(
                        Bindings.createStringBinding(() ->
                                (index.tabnameProperty().get()+"("+index.nameProperty().get()+")"),index.tabnameProperty(),index.nameProperty()
                        ));
                descripLabel.textProperty().unbind();
                descripLabel.textProperty().bind(
                        Bindings.when(index.isdisabledProperty())
                                .then("DISABLED")
                                .otherwise(index.totalsizeProperty())
                );
                bindMetadataTooltip(index, DatabasePlatform.MetadataObjectType.INDEX);
            }
            else if(item instanceof Sequence){
                Sequence sequence=(Sequence)item;
                nodeIcon.setContent(IconPaths.RESULTSET_ROW_NUMBER);
                nodeIcon.setScaleX(0.58);
                nodeIcon.setScaleY(0.6);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                descripLabel.textProperty().unbind();
                descripLabel.setText("SEQ");
                bindMetadataTooltip(sequence, DatabasePlatform.MetadataObjectType.SEQUENCE);
            }
            else if (item instanceof Type metaType) {
                nodeIcon.setContent(IconPaths.TREECELL_TYPE);
                nodeIcon.setScaleX(0.4);
                nodeIcon.setScaleY(0.4);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                descripLabel.textProperty().unbind();
                descripLabel.textProperty().bind(
                        Bindings.createStringBinding(() -> {
                            String k = metaType.getTypeKind();
                            return k == null || k.isBlank() ? "TYPE" : k;
                        }, metaType.typeKindProperty())
                );
                bindMetadataTooltip(metaType, DatabasePlatform.MetadataObjectType.TYPE);
            }
            else if (item instanceof Queue metaQueue) {
                nodeIcon.setContent(IconPaths.RESULTSET_ROW_NUMBER);
                nodeIcon.setScaleX(0.5);
                nodeIcon.setScaleY(0.5);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                descripLabel.textProperty().unbind();
                descripLabel.setText("QUEUE");
                bindMetadataTooltip(metaQueue, DatabasePlatform.MetadataObjectType.QUEUE);
            }
            else if (item instanceof SchedulerJob job) {
                nodeIcon.setContent(IconPaths.TREECELL_JOB);
                nodeIcon.setScaleX(0.5);
                nodeIcon.setScaleY(0.5);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                descripLabel.textProperty().unbind();
                descripLabel.setText("JOB");
                if (showMetadataTooltips(treeItem)) {
                    bindTooltip(metadataCatalogTooltipLabelTight(), "JOB: ", job.nameProperty());
                }
            }
            else if (item instanceof RecycleBinObject binObj) {
                nodeIcon.setContent(IconPaths.TREECELL_SYNONYM);
                nodeIcon.setScaleX(0.35);
                nodeIcon.setScaleY(0.35);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                descripLabel.textProperty().unbind();
                descripLabel.setText("BIN");
                if (isOracleTreeItem(treeItem)) {
                    setTooltip(null);
                } else if (showMetadataTooltips(treeItem)) {
                    bindTooltip(metadataCatalogTooltipLabelTight(), "RECYCLE: ", binObj.nameProperty());
                }
            }
            else if(item instanceof Synonym){
                Synonym synonym=(Synonym)item;
                nodeIcon.setContent(IconPaths.TREECELL_SYNONYM);
                nodeIcon.setScaleX(0.35);
                nodeIcon.setScaleY(0.35);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                bindMetadataTooltip(synonym, DatabasePlatform.MetadataObjectType.SYNONYM);
                descripLabel.textProperty().unbind();
                descripLabel.textProperty().bind(synonym.synonymTypeProperty());
            }
            else if(item instanceof Trigger){
                Trigger trigger=(Trigger)item;
                nodeIcon.setContent(IconPaths.TREECELL_TRIGGER);
                nodeIcon.setScaleX(0.5);
                nodeIcon.setScaleY(0.5);
                applyPrimaryIconStyle(nodeIcon);
                warnIcon.visibleProperty().unbind();
                warnIcon.visibleProperty().bind(trigger.isdisabledProperty());
                bindNameLabel(item);
                bindMetadataTooltip(trigger, DatabasePlatform.MetadataObjectType.TRIGGER);
                descripLabel.textProperty().unbind();
                descripLabel.textProperty().bind(
                        Bindings.when(trigger.isdisabledProperty())
                                .then("DISABLED")
                                .otherwise("ENABLED")
                );
            }
            else if(item instanceof Function){
                Function function=(Function)item;
                nodeIcon.setContent(IconPaths.TREECELL_FUNCTION);
                nodeIcon.setScaleX(0.7);
                nodeIcon.setScaleY(0.6);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                bindMetadataTooltip(function, DatabasePlatform.MetadataObjectType.FUNCTION);
                descripLabel.textProperty().unbind();
                descripLabel.setText("FUNC");
            }
            else if(item instanceof Procedure){
                Procedure procedure=(Procedure)item;
                nodeIcon.setContent(IconPaths.TREECELL_PROCEDURE);
                nodeIcon.setScaleX(0.55);
                nodeIcon.setScaleY(0.55);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                bindMetadataTooltip(procedure, DatabasePlatform.MetadataObjectType.PROCEDURE);
                descripLabel.textProperty().unbind();
                descripLabel.setText("PROC");
            }
            else if(item instanceof DBPackage){
                DBPackage dbPackage = (DBPackage)item;
                nodeIcon.setContent(IconPaths.TREECELL_PACKAGE);
                nodeIcon.setScaleX(0.45);
                nodeIcon.setScaleY(0.45);
                applyPrimaryIconStyle(nodeIcon);
                warnIcon.visibleProperty().unbind();
                warnIcon.visibleProperty().bind(dbPackage.isEmptyProperty());
                bindNameLabel(item);
                bindMetadataTooltip(dbPackage, DatabasePlatform.MetadataObjectType.PACKAGE);
                descripLabel.textProperty().unbind();
                descripLabel.setText("PACKAGE");
                graphicHbox.getChildren().clear();
                graphicHbox.getChildren().addAll(nodeIconStackpane,nameLabel, spacer,warnIconGroup,descripLabel);
                setGraphic(graphicHbox);
            }
            else if(item instanceof PackageFunction){
                PackageFunction packageFunction = (PackageFunction)item;
                nodeIcon.setContent(IconPaths.TREECELL_FUNCTION);
                nodeIcon.setScaleX(0.7);
                nodeIcon.setScaleY(0.6);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                descripLabel.textProperty().unbind();
                descripLabel.textProperty().bind(packageFunction.descriptionProperty());
            }
            else if(item instanceof PackageProcedure){
                PackageProcedure packageProcedure = (PackageProcedure)item;
                nodeIcon.setContent(IconPaths.TREECELL_PROCEDURE);
                nodeIcon.setScaleX(0.55);
                nodeIcon.setScaleY(0.55);
                applyPrimaryIconStyle(nodeIcon);
                bindNameLabel(item);
                descripLabel.textProperty().unbind();
                descripLabel.textProperty().bind(packageProcedure.descriptionProperty());
            }
            else if(item instanceof UserFolder){
                nodeIcon.setContent(IconPaths.TREECELL_USER_FOLDER);
                //鍗曚釜鐢ㄦ埛鍥炬爣
                //userIcon.setContent(IconPaths.METADATA_NAME_LABEL);
                nodeIcon.setScaleX(0.65);
                nodeIcon.setScaleY(0.65);
                applyPrimaryIconStyle(nodeIcon);
                bindCellText(item);
                setGraphic(nodeIconStackpane);
            }
            else if(item instanceof User){
                //nodeIcon.setContent(IconPaths.TREECELL_USER_FOLDER);
                //鍗曚釜鐢ㄦ埛鍥炬爣
                nodeIcon.setContent(IconPaths.METADATA_NAME_LABEL);
                nodeIcon.setScaleX(0.55);
                nodeIcon.setScaleY(0.55);
                applyPrimaryIconStyle(nodeIcon);
                bindCellText(item);
                setGraphic(nodeIconStackpane);
            }
            else if(item instanceof CheckFolder){
                nodeIcon.setContent(IconPaths.TREECELL_CHECK_FOLDER);
                nodeIcon.setScaleX(0.75);
                nodeIcon.setScaleY(0.75);
                applyPrimaryIconStyle(nodeIcon);
                bindCellText(item);
                setGraphic(nodeIconStackpane);
            }
            else if(item instanceof MonFolder){
                nodeIcon.setContent(IconPaths.TREECELL_MON_FOLDER);
                nodeIcon.setScaleX(0.6);
                nodeIcon.setScaleY(0.6);
                applyPrimaryIconStyle(nodeIcon);
                bindCellText(item);
                setGraphic(nodeIconStackpane);
            }

        configureLeafNodeActions(item);
        configureDragActions(item);
    }

    private void renderLoading() {
        setGraphic(loadingIcon);
        textProperty().unbind();
        textProperty().bind(I18n.bind("treecell.status.loading", "Loading"));
        applyDisconnectedTextStyle();
    }

    private void renderConnecting() {
        setGraphic(loadingIcon);
        textProperty().unbind();
        textProperty().bind(I18n.bind("treecell.status.connecting", "Connecting"));
        applyDisconnectedTextStyle();
    }

    private void renderConnectFolder(TreeData item, TreeItem<TreeData> treeItem) {
        if (treeItem.isExpanded()) {
            nodeIcon.setContent(IconPaths.TREECELL_CONNECT_FOLDER_OPEN);
            nodeIcon.setScaleX(0.62);
            nodeIcon.setScaleY(0.62);
        } else {
            nodeIcon.setContent(IconPaths.CREATE_CONNECT_FOLDER);
            nodeIcon.setScaleX(0.52);
            nodeIcon.setScaleY(0.52);
        }
                applyPrimaryIconStyle(nodeIcon);
        bindCellText(item);
        setGraphic(nodeIconStackpane);
    }

    private void renderConnect(Connect connect, TreeData item) {
        applyConnectIconSlot(true);
        applyDatabaseTypeIcon(connect.getDbtype());
        applyConnectedVisualStyle();
        String status = I18n.t("treecell.status.connected", "Connected");
        try {
            if (!connect.connectionActiveProperty().get()
                    || connect.getConn() == null
                    || connect.getConn().isClosed()) {
                applyDisconnectedVisualStyle();
                status = I18n.t("treecell.status.disconnected", "Disconnected");
            } else {
                applyConnectedVisualStyle();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        bindNameLabel(item);
        graphicHbox.getChildren().clear();
        if (connect.getReadonly()) {
            graphicHbox.getChildren().addAll(
                    nodeIconStackpane, nameLabel, connectionStatusDot,
                    spacer, lockIconGroup);
        } else {
            graphicHbox.getChildren().addAll(
                    nodeIconStackpane, nameLabel, connectionStatusDot);
        }
        setGraphic(graphicHbox);
        observeConnectionState(connect);
        String connectDbType = connect.getDbtype();
        if (connectDbType != null) {
            javafx.beans.binding.StringBinding sqlmodeSuffix = Bindings.createStringBinding(
                    () -> {
                        String sqlmode = connect.getSqlmode();
                        if (sqlmode == null || sqlmode.isBlank()) {
                            return "";
                        }
                        return "\nSQLMODE: " + sqlmode.replace("sqlmode=", "");
                    },
                    connect.sqlmodeProperty());
            DatabasePlatform cp = resolvePlatformResolver().getPlatform(connectDbType);
            if (cp != null && cp.connection().connectionAddressType() != com.dbboys.core.ConnectionAddressType.HOST_PORT) {
                bindTooltip("DB TYPE: ", connect.dbtypeProperty(), "\nURL    : ", connect.ipProperty(),
                        "\nUSER   : ", connect.usernameProperty(), sqlmodeSuffix, "\nSTATUS : ", status);
            } else {
                bindTooltip("DB TYPE: ", connect.dbtypeProperty(), "\nIP ADDR: ", connect.ipProperty(),
                        "\nPORT   : ", connect.portProperty(), "\nUSER   : ", connect.usernameProperty(), sqlmodeSuffix, "\nSTATUS : ", status);
            }
        }
    }

    private void renderDatabase(CatalogNode database, TreeData item, TreeItem<TreeData> treeItem) {
        applyConnectIconSlot(false);
        DatabasePlatform platform = TreeNavigator.resolvePlatform(treeItem);
        if (platform != null && item instanceof Schema) {
            nodeIcon.setContent(IconPaths.METADATA_NAME_LABEL);
            nodeIcon.setScaleX(0.55);
            nodeIcon.setScaleY(0.55);
        } else {
            nodeIcon.setContent(IconPaths.TREECELL_DATABASE);
            nodeIcon.setScaleX(0.4);
            nodeIcon.setScaleY(0.4);
        }
        applyPrimaryIconStyle(nodeIcon);
        bindNameLabel(item);
        boolean sysNode = platform != null && (item instanceof Schema
                ? platform.isSystemSchema(database.getName())
                : platform.isSystemDatabase(database.getName()));
        String sysTag = sysNode ? "(SYS)" : "";
        warnIcon.setVisible("nolog".equals(database.getDbLog()));
        descripLabel.textProperty().unbind();
        descripLabel.textProperty().bind(Bindings.createStringBinding(() -> {
            String size = database.getDbSize();
            if (sysTag.isEmpty()) {
                return size == null ? "" : size;
            }
            return size == null || size.isBlank() ? sysTag : sysTag + " " + size;
        }, database.dbSizeProperty()));
        graphicHbox.getChildren().clear();
        if (isDefaultDatabase(treeItem, database)) {
            graphicHbox.getChildren().addAll(nodeIconStackpane, nameLabel, spacer, defaultDbIconGroup, warnIconGroup, descripLabel);
        } else {
            graphicHbox.getChildren().addAll(nodeIconStackpane, nameLabel, spacer, warnIconGroup, descripLabel);
        }
        setGraphic(graphicHbox);
        bindMetadataTooltip(database, DatabasePlatform.MetadataObjectType.DATABASE);
    }

    private String resolveMetadataCatalogTooltipLabel() {
        TreeItem<TreeData> ti = getTreeItem();
        if (ti == null) {
            return "DATABASE";
        }
        try {
            DatabasePlatform p = TreeNavigator.resolvePlatform(ti);
            return p != null ? p.metadataTooltipCatalogLabel() : "DATABASE";
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return "DATABASE";
        }
    }

    /** Aligns with wide labels such as {@code TABLENAME : }. */
    private String metadataCatalogTooltipLabelWide() {
        return String.format("%-9s : ", resolveMetadataCatalogTooltipLabel());
    }

    /** Aligns with mid-width labels such as {@code TYPE     : }. */
    private String metadataCatalogTooltipLabelMid() {
        return String.format("%-8s: ", resolveMetadataCatalogTooltipLabel());
    }

    /** Aligns with tight labels such as {@code FUNCNAME: }. */
    private String metadataCatalogTooltipLabelTight() {
        return String.format("%-8s: ", resolveMetadataCatalogTooltipLabel());
    }

    /** 计算提示字段清单；模式层库/模式节点的首字段 label 跟随方言目录标签（库 DATABASE、模式 SCHEMA）。 */
    private java.util.List<DatabasePlatform.TooltipFieldDef> resolveTooltipFields(
            DatabasePlatform platform, DatabasePlatform.MetadataObjectType type, Object bean) {
        java.util.List<DatabasePlatform.TooltipFieldDef> fields = platform != null
                ? platform.tooltipFields(type)
                : List.of();
        if (type == DatabasePlatform.MetadataObjectType.DATABASE && bean instanceof Schema && !fields.isEmpty()) {
            java.util.List<DatabasePlatform.TooltipFieldDef> adjusted = new java.util.ArrayList<>(fields);
            DatabasePlatform.TooltipFieldDef first = adjusted.get(0);
            adjusted.set(0, new DatabasePlatform.TooltipFieldDef(platform.metadataTooltipCatalogLabel(), first.propertyName()));
            return adjusted;
        }
        return fields;
    }

    private void bindMetadataTooltip(Object bean, DatabasePlatform.MetadataObjectType type) {
        DatabasePlatform platform = null;
        try {
            TreeItem<TreeData> treeItem = getTreeItem();
            if (treeItem != null) {
                platform = TreeNavigator.resolvePlatform(treeItem);
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        if (platform != null && !platform.has(PlatformCapability.SHOW_METADATA_TOOLTIPS)) {
            setTooltip(null);
            return;
        }
        java.util.List<DatabasePlatform.TooltipFieldDef> fields = resolveTooltipFields(platform, type, bean);
        if (fields.isEmpty()) {
            setTooltip(null);
            return;
        }
        int maxLen = fields.stream().mapToInt(f -> f.label().length()).max().orElse(0);
        java.util.List<ObservableValue<?>> values = new java.util.ArrayList<>();
        for (DatabasePlatform.TooltipFieldDef field : fields) {
            values.add(resolveTooltipProperty(bean, field.propertyName()));
        }
        tooltip.textProperty().unbind();
        tooltip.textProperty().bind(Bindings.createStringBinding(() -> {
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < fields.size(); i++) {
                DatabasePlatform.TooltipFieldDef field = fields.get(i);
                Object rawValue = values.get(i).getValue();
                String value = rawValue == null ? "" : rawValue.toString().trim();
                if (value.isEmpty() && !"tableComm".equals(field.propertyName())) {
                    continue;
                }
                if (text.length() > 0) {
                    text.append("\n");
                }
                text.append(String.format("%-" + maxLen + "s", field.label()))
                        .append(": ")
                        .append(value);
            }
            return text.toString();
        }, values.toArray(ObservableValue[]::new)));
        setTooltip(tooltip);
    }

    private static ObservableValue<?> resolveTooltipProperty(Object bean, String propertyName) {
        if (bean == null || propertyName == null || propertyName.isBlank()) {
            return new javafx.beans.property.SimpleStringProperty("");
        }
        try {
            Method propertyMethod = bean.getClass().getMethod(propertyName + "Property");
            Object value = propertyMethod.invoke(bean);
            if (value instanceof ObservableValue<?> observableValue) {
                return observableValue;
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        String suffix = Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
        for (String methodName : new String[]{"get" + suffix, "is" + suffix}) {
            try {
                Method getter = bean.getClass().getMethod(methodName);
                Object value = getter.invoke(bean);
                return new javafx.beans.property.SimpleStringProperty(value == null ? "" : String.valueOf(value));
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        }
        return new javafx.beans.property.SimpleStringProperty("");
    }

    private void applyDatabaseTypeIcon(String dbType) {
        applyConnectIconSlot(true);
        DatabasePlatform.IconInfo info = resolveIconInfo(dbType);
        if (info != null && info.raster()) {
            nodeIcon.setVisible(false);
            nodeIconImage.setImage(new Image(info.path()));
            nodeIconImage.setVisible(true);
            IconFactory.clearDatabaseIconStyle(nodeIcon);
            return;
        }
        nodeIcon.setVisible(true);
        nodeIconImage.setVisible(false);
        nodeIconImage.setImage(null);
        if (info != null) {
            nodeIcon.setContent(info.path());
            nodeIcon.setScaleX(info.scaleX());
            nodeIcon.setScaleY(info.scaleY());
        } else {
            nodeIcon.setContent(IconPaths.CONNECTION_LINK);
            nodeIcon.setScaleX(0.55);
            nodeIcon.setScaleY(0.55);
        }
        IconFactory.applyDatabaseIconStyle(
                nodeIcon, info != null ? info.color() : "#64748B");
        applyPrimaryIconStyle(nodeIcon);
    }

    private void renderTable(Table table, TreeData item) {
        nodeIcon.setContent(IconPaths.TREECELL_TABLE);
        nodeIcon.setScaleX(0.38);
        nodeIcon.setScaleY(0.38);
        applyPrimaryIconStyle(nodeIcon);
        bindNameLabel(item);
        warnIcon.visibleProperty().unbind();
        warnIcon.visibleProperty().bind(Bindings.createBooleanBinding(
                () -> isDangerousTableType(table.getTableTypeCode()),
                table.tableTypeCodeProperty()
        ));
        bindRowsSizeText(descripLabel, table.nrowsProperty(), table.totalsizeProperty());
        bindMetadataTooltip(table, DatabasePlatform.MetadataObjectType.TABLE);
    }

    private void renderView(View view, TreeData item) {
        nodeIcon.setContent(IconPaths.TREECELL_VIEW);
        nodeIcon.setScaleX(0.55);
        nodeIcon.setScaleY(0.55);
        applyPrimaryIconStyle(nodeIcon);
        bindNameLabel(item);
        descripLabel.textProperty().unbind();
        descripLabel.setText("VIEW");
        bindMetadataTooltip(view, DatabasePlatform.MetadataObjectType.VIEW);
    }

    private void resetCellVisualState() {
        detachConnectionStateObserver();
        setOnMouseClicked(null);
        setTooltip(null); //娓呯悊鍏冪礌鎻愮ず锛岄伩鍏嶅嚭鐜伴敊璇殑鎻愮ず
        setGraphic(null);
        textProperty().unbind();
        setText(null);
        getStyleClass().removeAll(CONNECTED_TEXT_STYLE, DISCONNECTED_TEXT_STYLE);
        getStyleClass().remove(CONNECTED_TREE_STYLE);
        nameLabel.getStyleClass().removeAll(CONNECTED_TEXT_STYLE, DISCONNECTED_TEXT_STYLE);
        descripLabel.textProperty().unbind();
        nameLabel.textProperty().unbind();
        tooltip.textProperty().unbind();
        nodeIcon.setVisible(true);
        nodeIconImage.setImage(null);
        nodeIconImage.setVisible(false);
        applyPrimaryIconStyle(nodeIcon);
        IconFactory.clearDatabaseIconStyle(nodeIcon);
        applyWarnIconStyle(lockIcon);
        warnIcon.visibleProperty().unbind();
        warnIcon.setVisible(false);
        nodeIconGroup.visibleProperty().unbind();
        nodeIconGroup.setVisible(true);
        connectionStatusDot.setVisible(false);
        connectionStatusDot.setManaged(false);
        applyConnectIconSlot(false);
        nodeIconStackpane.getChildren().remove(runningIcon);
        graphicHbox.getChildren().clear();
    }

    private void applyConnectIconSlot(boolean fixed) {
        if (fixed) {
            nodeIconStackpane.setMinSize(ICON_SLOT_SIZE, ICON_SLOT_SIZE);
            nodeIconStackpane.setPrefSize(ICON_SLOT_SIZE, ICON_SLOT_SIZE);
            nodeIconStackpane.setMaxSize(ICON_SLOT_SIZE, ICON_SLOT_SIZE);
        } else {
            nodeIconStackpane.setMinSize(Region.USE_COMPUTED_SIZE, Region.USE_COMPUTED_SIZE);
            nodeIconStackpane.setPrefSize(Region.USE_COMPUTED_SIZE, Region.USE_COMPUTED_SIZE);
            nodeIconStackpane.setMaxSize(Region.USE_COMPUTED_SIZE, Region.USE_COMPUTED_SIZE);
        }
        nodeIconStackpane.setAlignment(Pos.CENTER);
    }

    private void configureLeafNodeActions(TreeData item) {
        TreeItem<TreeData> treeItem = getTreeItem();
        if (treeItem == null || !treeItem.isLeaf() || item instanceof Loading || item instanceof Connecting || item instanceof User) {
            return;
        }

        nodeIconStackpane.getChildren().remove(runningIcon);
        nodeIconStackpane.getChildren().add(runningIcon);
        runningIcon.visibleProperty().unbind();
        runningIcon.visibleProperty().bind(item.runningProperty());
        nodeIconGroup.visibleProperty().unbind();
        nodeIconGroup.visibleProperty().bind(runningIcon.visibleProperty().not());
        graphicHbox.getChildren().clear();
        graphicHbox.getChildren().addAll(nodeIconStackpane, nameLabel, spacer, warnIconGroup, descripLabel);
        setGraphic(graphicHbox);

        setOnMouseClicked(null);
        if (isGeneralJdbcMetadataItem(treeItem)) {
            return;
        }

        if (item instanceof Table) {
            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) {
                    TabpaneUtil.addCustomTableInfoTab(treeItem);
                }
            });
            return;
        }

        setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) {
                TreeDdlViewHandler.handleDdlAction(getTreeView(), (treeData, ddlText) -> {
                    PopupWindowUtil.openDDLWindow(ddlText);
                 });
            }
        });
    }

    private void configureDragActions(TreeData item) {
        setOnDragDetected(null);
        setOnDragDone(null);

        if (!(item instanceof ConnectFolder || item instanceof Connect || item instanceof Table || item instanceof View || item instanceof CatalogNode)) {
            return;
        }
        if ((item instanceof Table || item instanceof View) && isGeneralJdbcMetadataItem(getTreeItem())) {
            return;
        }

        setOnDragDetected(event -> {
            if (getItem() == null) {
                return;
            }

            SnapshotParameters params = new SnapshotParameters();
            params.setFill(Color.TRANSPARENT);
            Image dragImage = this.snapshot(params, null);

            Dragboard db = startDragAndDrop(TransferMode.COPY_OR_MOVE);
            ClipboardContent content = new ClipboardContent();
            content.putString(DRAG_PAYLOAD);
            db.setContent(content);

            db.setDragView(dragImage, event.getX(), event.getY());
            event.consume();
        });

        setOnDragDone(event -> {
            TransferMode mode = event.getTransferMode();
            if (mode != TransferMode.MOVE && mode != TransferMode.COPY) {
                return;
            }
            handleDragMoveAction(item);
        });
    }

    private static boolean isGeneralJdbcMetadataItem(TreeItem<TreeData> treeItem) {
        if (treeItem == null || treeItem.getValue() == null) {
            return false;
        }
        TreeData value = treeItem.getValue();
        if (value instanceof ConnectFolder || value instanceof Connect) {
            return false;
        }
        try {
            Connect connect = TreeNavigator.getMetaConnect(treeItem);
            if (connect == null || connect.getDbtype() == null) return false;
            com.dbboys.core.DatabasePlatform cp = resolvePlatformResolver().getPlatform(connect.getDbtype());
            return cp != null && cp.connection().connectionAddressType() == com.dbboys.core.ConnectionAddressType.JDBC_URL;
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            return false;
        }
    }


    

    private void handleDragMoveAction(TreeData item) {
        if (item instanceof ConnectFolder) {
            TreeItem<TreeData> treeItem = getTreeItem();
            if (treeItem != null && !treeItem.getChildren().isEmpty()) {
                TreeViewUtil.connectFolderInfoItem.fire();
            } else {
                NotificationUtil.showMainNotification(I18n.t("treecell.notice.no_connection", "当前分类无连接!"));
            }
            return;
        }
        if (item instanceof Connect connect) {
            String dbType = connect.getDbtype();
            Connect sqlConnect = new Connect(connect);
            if (dbType != null) {
                com.dbboys.core.DatabasePlatform platform = resolvePlatformResolver().getPlatform(dbType);
                if (platform != null
                        && platform.connection().connectionAddressType()
                        == com.dbboys.core.ConnectionAddressType.FILE_PATH) {
                    String catalog = sqlConnect.getCatalog();
                    if (catalog == null || catalog.isBlank()) {
                        sqlConnect.setCatalog("main");
                    }
                }
            }
            TabpaneUtil.addCustomSqlTab(sqlConnect);
            return;
        }
        if (item instanceof CatalogNode) {
            TreeItem<TreeData> catalogItem = getTreeItem();
            if (catalogItem != null) {
                Connect meta = TreeNavigator.getMetaConnect(catalogItem);
                if (meta != null && meta.getDbtype() != null) {
                    com.dbboys.core.DatabasePlatform md = resolvePlatformResolver().getPlatform(meta.getDbtype());
                    if (md != null && md.connection().connectionAddressType() == com.dbboys.core.ConnectionAddressType.JDBC_URL) {
                        TabpaneUtil.addCustomSqlTab(new Connect(meta));
                        return;
                    }
                }
            }
            TreeViewUtil.databaseOpenFileItem.fire();
            return;
        }

        String sql = buildSelectSql(item);
        if (!appendAndRunInCurrentSqlTab(sql)) {
            TreeViewUtil.databaseOpenFileItem.fire();
            if (AppState.getSqlTabPane().getSelectionModel().getSelectedItem() instanceof CustomSqlTab currentSqlTab) {
                currentSqlTab.sqlTabController.sqlInit = sql;
            }
        }
    }

    private String buildSelectSql(TreeData item) {
        DatabasePlatform platform = resolveDragPlatform();
        Connect connect = resolveDragConnect();
        if (item instanceof Table table) {
            String qual = qualifiedTableForDragSql(table);
            if (table.getIsfragment() == 1) {
                return platform != null
                        ? platform.metadataTreeDragFragmentTableSelectSql(connect, qual)
                        : DatabasePlatform.defaultMetadataTreeDragStarFromSql(qual);
            }
            return platform != null
                    ? platform.metadataTreeDragTableSelectSql(connect, qual)
                    : DatabasePlatform.defaultMetadataTreeDragTableSelectSql(qual);
        }
        if (item instanceof View v) {
            String qual = platform != null && platform.catalogModel() != DatabasePlatform.CatalogModel.DATABASE
                    ? qualifiedViewForDragSql(v)
                    : v.getName();
            return platform != null
                    ? platform.metadataTreeDragViewSelectSql(connect, qual)
                    : DatabasePlatform.defaultMetadataTreeDragStarFromSql(qual);
        }
        String name = item.getName();
        return platform != null
                ? platform.metadataTreeDragViewSelectSql(connect, name)
                : DatabasePlatform.defaultMetadataTreeDragStarFromSql(name);
    }

    private Connect resolveDragConnect() {
        TreeItem<TreeData> item = getTreeItem();
        return item == null ? null
                : TreeObjectCrudHandler.buildObjectConnect(item, false);
    }

    private DatabasePlatform resolveDragPlatform() {
        TreeItem<TreeData> ti = getTreeItem();
        if (ti == null) {
            return null;
        }
        try {
            return TreeNavigator.resolvePlatform(ti);
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    private static String qualifiedTableForDragSql(Table table) {
        String name = table.getName();
        if (name == null || name.isBlank()) {
            return "";
        }
        if (name.indexOf('.') >= 0) {
            return name.trim();
        }
        String owner = table.getTableOwner();
        if (owner != null && !owner.isBlank()) {
            return owner.trim() + "." + name.trim();
        }
        return name.trim();
    }

    private static String qualifiedViewForDragSql(View view) {
        String name = view.getName();
        if (name == null || name.isBlank()) {
            return "";
        }
        if (name.indexOf('.') >= 0) {
            return name.trim();
        }
        // dbname is the object's schema/catalog. owner may be the creator instead
        // (for example, DB2 SYSCAT views can be owned by SYSIBM).
        String schema = view.getDbname();
        if (schema == null || schema.isBlank()) {
            schema = view.getOwner();
        }
        if (schema != null && !schema.isBlank()) {
            return schema.trim() + "." + name.trim();
        }
        return name.trim();
    }

    private boolean appendAndRunInCurrentSqlTab(String sql) {
        if (!(AppState.getSqlTabPane().getSelectionModel().getSelectedItem() instanceof CustomSqlTab currentSqlTab)) {
            return false;
        }
        TreeItem<TreeData> treeItem = getTreeItem();
        if (treeItem == null
                || currentSqlTab.sqlTabController.sqlConnectChoiceBox.getValue() == null
                || currentSqlTab.sqlTabController.sqlDbChoiceBox.getValue() == null) {
            return false;
        }
        boolean sameConnect = currentSqlTab.sqlTabController.sqlConnectChoiceBox.getValue().getName()
                .equals(TreeViewUtil.getMetaConnect(treeItem).getName());
        CatalogNode comboDatabase = currentSqlTab.sqlTabController.sqlDbChoiceBox.getValue();
        CatalogNode nodeDatabase = TreeViewUtil.getCurrentDatabase(treeItem);
        boolean sameDatabase = comboDatabase.getName().equals(nodeDatabase.getName())
                && parentDbName(comboDatabase).equalsIgnoreCase(parentDbName(nodeDatabase));
        boolean runnable = !currentSqlTab.sqlTabController.sqlRunButton.isDisable();
        if (!(sameConnect && sameDatabase && runnable)) {
            return false;
        }

        if (!currentSqlTab.sqlTabController.sqlEditCodeArea.getText().isEmpty()) {
            sql = "\n" + sql;
        }
        int start = currentSqlTab.sqlTabController.sqlEditCodeArea.getLength();
        currentSqlTab.sqlTabController.sqlEditCodeArea.appendText(sql);
        currentSqlTab.sqlTabController.sqlEditCodeArea.moveTo(start);
        currentSqlTab.sqlTabController.sqlEditCodeArea.requestFollowCaret();
        currentSqlTab.sqlTabController.sqlEditCodeArea.selectRange(
                currentSqlTab.sqlTabController.sqlEditCodeArea.getLength() - (sql.startsWith("\n") ? (sql.length() - 1) : sql.length()),
                currentSqlTab.sqlTabController.sqlEditCodeArea.getLength()
        );
        currentSqlTab.sqlTabController.sqlRunButton.fire();
        return true;
    }

    /** 三层模型下返回模式所属库名；非模式节点返回空串，便于比较两个库/模式节点是否同属一库。 */
    private static String parentDbName(CatalogNode database) {
        if (database instanceof Schema schema && schema.getParentDb() != null) {
            return schema.getParentDb();
        }
        return "";
    }

    private static DatabasePlatform.IconInfo resolveIconInfo(String dbType) {
        if (dbType == null) return null;
        try {
            DatabasePlatformResolver resolver = AppContext.get(DatabasePlatformResolver.class);
            if (resolver == null) resolver = DatabasePlatformResolver.getInstance();
            DatabasePlatform platform = resolver.getPlatform(dbType);
            return platform != null ? platform.iconInfo() : null;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    private String formatRowsSize(Object nrows, Object totalSize) {
        String separator = I18n.t("treecell.row_size_separator", "行/");
        // 行数为负表示方言无统计信息（如 DB2 未执行 RUNSTATS 时 CARD=-1），不展示
        String rowsText = nrows instanceof Number num && num.longValue() < 0 ? "" : String.valueOf(nrows);
        String sizeText = totalSize == null ? "" : totalSize.toString();
        if (sizeText.isBlank()) {
            return rowsText.isBlank() ? "" : (rowsText + separator).replaceFirst("[/\\s]+$", "");
        }
        return rowsText.isBlank() ? sizeText : rowsText + separator + sizeText;
    }

    private void bindRowsSizeText(Label label, ObservableValue<?> nrows, ObservableValue<?> totalSize) {
        label.textProperty().unbind();
        label.textProperty().bind(Bindings.createStringBinding(
                () -> formatRowsSize(nrows.getValue(), totalSize.getValue()),
                nrows, totalSize, I18n.localeProperty()
        ));
    }

    private void bindLocalizedCountInfo(Label label, ObservableValue<String> source) {
        label.textProperty().unbind();
        label.textProperty().bind(Bindings.createStringBinding(
                () -> localizeCountInfo(source.getValue()),
                source, I18n.localeProperty()
        ));
    }

    private String localizeCountInfo(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        Matcher matcher = COUNT_INFO_PATTERN.matcher(raw);
        if (!matcher.matches()) {
            return raw;
        }
        String count = matcher.group(1);
        String size = matcher.group(2);
        String unit = I18n.t("treecell.count_unit", "个");
        String separator = I18n.t("treecell.count_size_separator", "/");
        return (size == null || size.isBlank()) ? (count + unit) : (count + unit + separator + size);
    }

    private boolean isDangerousTableType(String tableType) {
        if (tableType == null) {
            return false;
        }
        String normalized = tableType.trim();
        return "raw".equalsIgnoreCase(normalized)
                || "external".equalsIgnoreCase(normalized)
                || "nologging".equalsIgnoreCase(normalized);
    }

    private boolean isDefaultDatabase(TreeItem<TreeData> treeItem, CatalogNode database) {
        TreeItem<TreeData> parent = treeItem.getParent();
        if (parent == null || parent.getParent() == null) {
            return false;
        }
        TreeData connectData = parent.getParent().getValue();
        if (!(connectData instanceof Connect connect)) {
            return false;
        }
        return database.getName().equals(connect.getCatalog());
    }

    private void bindNameLabel(TreeData item) {
        nameLabel.textProperty().unbind();
        nameLabel.textProperty().bind(item.nameProperty());
    }

    private void bindCellText(TreeData item) {
        textProperty().unbind();
        textProperty().bind(item.nameProperty());
    }

    private void bindTooltip(Object... parts) {
        tooltip.textProperty().unbind();
        tooltip.textProperty().bind(Bindings.concat(parts));
        setTooltip(tooltip);
    }

    private void applyMetadataDecorationPolicy(TreeItem<TreeData> treeItem) {
        DatabasePlatform platform = safeResolvePlatform(treeItem);
        boolean showDescriptions = platform == null || platform.has(PlatformCapability.SHOW_METADATA_DESCRIPTIONS);
        descripLabel.setVisible(showDescriptions);
        descripLabel.setManaged(showDescriptions);

        boolean showWarnings = platform == null || platform.has(PlatformCapability.SHOW_METADATA_WARNINGS);
        warnIconGroup.setVisible(showWarnings);
        warnIconGroup.setManaged(showWarnings);
    }

    private boolean showMetadataTooltips(TreeItem<TreeData> treeItem) {
        DatabasePlatform platform = safeResolvePlatform(treeItem);
        return platform == null || platform.has(PlatformCapability.SHOW_METADATA_TOOLTIPS);
    }

    private boolean isOracleTreeItem(TreeItem<TreeData> treeItem) {
        DatabasePlatform platform = safeResolvePlatform(treeItem);
        return platform != null && "ORACLE".equalsIgnoreCase(platform.getDbType());
    }


    private static com.dbboys.core.DatabasePlatformResolver resolvePlatformResolver() {
        return com.dbboys.core.DatabasePlatformResolver.getInstance();
    }

    private DatabasePlatform safeResolvePlatform(TreeItem<TreeData> treeItem) {
        if (treeItem == null) {
            return null;
        }
        try {
            return TreeNavigator.resolvePlatform(treeItem);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            return null;
        }
    }

    private void applyPrimaryIconStyle(SVGPath icon) {
        icon.getStyleClass().removeAll(WARN_ICON_STYLE, INACTIVE_ICON_STYLE);
        if (!icon.getStyleClass().contains(PRIMARY_ICON_STYLE)) {
            icon.getStyleClass().add(PRIMARY_ICON_STYLE);
        }
    }

    private void applyWarnIconStyle(SVGPath icon) {
        icon.getStyleClass().removeAll(PRIMARY_ICON_STYLE, INACTIVE_ICON_STYLE);
        if (!icon.getStyleClass().contains(WARN_ICON_STYLE)) {
            icon.getStyleClass().add(WARN_ICON_STYLE);
        }
    }

    private void applyInactiveIconStyle(SVGPath icon) {
        icon.getStyleClass().removeAll(PRIMARY_ICON_STYLE, WARN_ICON_STYLE);
        if (!icon.getStyleClass().contains(INACTIVE_ICON_STYLE)) {
            icon.getStyleClass().add(INACTIVE_ICON_STYLE);
        }
    }

    private void applyConnectedVisualStyle() {
        nameLabel.getStyleClass().remove(DISCONNECTED_TEXT_STYLE);
        if (!getStyleClass().contains(CONNECTED_TREE_STYLE)) {
            getStyleClass().add(CONNECTED_TREE_STYLE);
        }
        if (!nameLabel.getStyleClass().contains(CONNECTED_TEXT_STYLE)) {
            nameLabel.getStyleClass().add(CONNECTED_TEXT_STYLE);
        }
        connectionStatusDot.setVisible(true);
        connectionStatusDot.setManaged(true);
        applyPrimaryIconStyle(nodeIcon);
        applyWarnIconStyle(lockIcon);
    }

    private void applyDisconnectedVisualStyle() {
        nameLabel.getStyleClass().remove(CONNECTED_TEXT_STYLE);
        getStyleClass().remove(CONNECTED_TREE_STYLE);
        if (!nameLabel.getStyleClass().contains(DISCONNECTED_TEXT_STYLE)) {
            nameLabel.getStyleClass().add(DISCONNECTED_TEXT_STYLE);
        }
        connectionStatusDot.setVisible(false);
        connectionStatusDot.setManaged(false);
        applyInactiveIconStyle(lockIcon);
    }

    private void observeConnectionState(Connect connect) {
        detachConnectionStateObserver();
        observedConnect = connect;
        connectionStateListener = (observable, oldValue, newValue) ->
                Platform.runLater(() -> {
                    if (getItem() == connect && getTreeView() != null) {
                        getTreeView().refresh();
                    }
                });
        connect.connectionActiveProperty().addListener(connectionStateListener);
    }

    private void detachConnectionStateObserver() {
        if (observedConnect != null && connectionStateListener != null) {
            observedConnect.connectionActiveProperty().removeListener(connectionStateListener);
        }
        observedConnect = null;
        connectionStateListener = null;
    }

    /** 加载/连接中文字与未连接的数据库连接名称同色系（复用 cell 级 -fx-text-fill）。 */
    private void applyDisconnectedTextStyle() {
        if (!getStyleClass().contains(DISCONNECTED_TEXT_STYLE)) {
            getStyleClass().add(DISCONNECTED_TEXT_STYLE);
        }
    }
}
