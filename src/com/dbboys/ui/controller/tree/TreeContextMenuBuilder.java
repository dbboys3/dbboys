package com.dbboys.ui.controller.tree;

import com.dbboys.core.PlatformCapability;import com.dbboys.ui.treemodel.*;
import com.dbboys.ui.util.TabpaneUtil;
import com.dbboys.ui.util.MenuItemUtil;
import com.dbboys.ui.component.CustomContextMenu;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.InstanceTabCapability;
import com.dbboys.core.ReconnectFallbackCapability;
import com.dbboys.app.AppContext;
import com.dbboys.app.AppState;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.app.Main;
import com.dbboys.ui.component.*;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.core.MetaObjectService;
import com.dbboys.core.ConnectionService;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.infra.util.*;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.dialog.PopupWindowUtil;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.util.ReadOnlyGuard;
import com.dbboys.ui.dialog.TableDataGeneratorDialog;
import com.dbboys.model.*;
import com.dbboys.service.ddl.DdlTextSupport;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.stage.FileChooser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

public class TreeContextMenuBuilder {
    private static final Logger log = LogManager.getLogger(TreeContextMenuBuilder.class);

    public static void setupContextMenu(TreeView<TreeData> treeView) {

        //右键弹出框
        ContextMenu treeview_menu = new CustomContextMenu();

        CustomShortcutMenuItem addUserItem = MenuItemUtil.createMenuItemI18n("metadata.menu.add_user",
                IconFactory.group(IconPaths.METADATA_ADD_USER, 0.55, 0.55));
        CustomShortcutMenuItem exportUsersItem = MenuItemUtil.createMenuItemI18n("metadata.menu.export_users",
                IconFactory.group(IconPaths.RESULTSET_EXPORT, 0.6, 0.6));
        CustomShortcutMenuItem importUsersItem = MenuItemUtil.createMenuItemI18n("metadata.menu.import_users",
                IconFactory.group(IconPaths.METADATA_IMPORT_DATA_ITEM, 0.6, 0.6));
        CustomShortcutMenuItem modifyUserItem = MenuItemUtil.createMenuItemI18n("metadata.menu.reset_password",
                IconFactory.group(IconPaths.METADATA_MODIFY_USER, 0.5, 0.5));
        CustomShortcutMenuItem copyItem = MenuItemUtil.createMenuItemI18n("metadata.menu.copy_name", "Ctrl+C",
                IconFactory.group(IconPaths.METADATA_COPY_ITEM, 0.65, 0.65));
        CustomShortcutMenuItem pasteItem = MenuItemUtil.createMenuItemI18n("metadata.menu.paste",
                IconFactory.group(IconPaths.PASTE, 0.6, 0.6));
        CustomShortcutMenuItem packageDDLItem = MenuItemUtil.createMenuItemI18n("metadata.menu.show_package_ddl",
                IconFactory.group(IconPaths.METADATA_PACKAGE_DDL_ITEM, 0.6, 0.6));
        CustomShortcutMenuItem modifyToRawItem = MenuItemUtil.createMenuItemI18n("metadata.menu.modify_to_raw",
                IconFactory.group(IconPaths.METADATA_MODIFY_TO_RAW_ITEM, 0.6, 0.6));
        CustomShortcutMenuItem modifyToStandardItem = MenuItemUtil.createMenuItemI18n("metadata.menu.modify_to_standard",
                IconFactory.group(IconPaths.METADATA_MODIFY_TO_STANDARD_ITEM, 0.6, 0.6));
        CustomShortcutMenuItem tableLoggingItem = MenuItemUtil.createMenuItemI18n("metadata.menu.table_logging",
                IconFactory.group(IconPaths.METADATA_MODIFY_TO_STANDARD_ITEM, 0.6, 0.6));
        CustomShortcutMenuItem tableNologgingItem = MenuItemUtil.createMenuItemI18n("metadata.menu.table_nologging",
                IconFactory.group(IconPaths.METADATA_MODIFY_TO_RAW_ITEM, 0.6, 0.6));
        CustomShortcutMenuItem sqlHisItem = MenuItemUtil.createMenuItemI18n("metadata.menu.sql_history",
                IconFactory.group(IconPaths.METADATA_SQL_HIS_ITEM, 0.85, 0.85));
        CustomShortcutMenuItem updateStatisticsItem = MenuItemUtil.createMenuItemI18n("metadata.menu.update_statistics",
                IconFactory.group(IconPaths.METADATA_UPDATE_STATISTICS_ITEM, 0.66, 0.66));
        CustomShortcutMenuItem truncateItem = MenuItemUtil.createMenuItemI18n("metadata.menu.truncate",
                IconFactory.group(IconPaths.METADATA_TRUNCATE_ITEM, 0.63, 0.63, IconFactory.dangerColor()));
        CustomShortcutMenuItem lockSessionItem = MenuItemUtil.createMenuItemI18n("metadata.menu.lock_session",
                IconFactory.group(IconPaths.METADATA_LOCK_SESSION_ITEM, 0.675, 0.675));
        CustomShortcutMenuItem enableItem = MenuItemUtil.createMenuItemI18n("metadata.menu.enable",
                IconFactory.group(IconPaths.METADATA_ENABLE_ITEM, 0.7, 0.7));
        CustomShortcutMenuItem disableItem = MenuItemUtil.createMenuItemI18n("metadata.menu.disable",
                IconFactory.group(IconPaths.METADATA_DISABLE_ITEM, 0.06, 0.06));
        TreeViewUtil.connectFolderInfoItem = MenuItemUtil.createMenuItemI18n("metadata.menu.folder_connect_info",
                IconFactory.group(IconPaths.METADATA_CONNECT_FOLDER_INFO_ITEM, 0.55, 0.55));
        CustomShortcutMenuItem createConnectItem = MenuItemUtil.createMenuItemI18n("metadata.menu.create_connection",
                IconFactory.group(IconPaths.METADATA_CREATE_CONNECT_ITEM, 0.6, 0.6));
        TreeViewUtil.databaseOpenFileItem = MenuItemUtil.createMenuItemI18n("metadata.menu.new_sql", "Ctrl+N",
                IconFactory.group(IconPaths.METADATA_DATABASE_OPEN_FILE_ITEM, 0.6, 0.55));
        //MenuItem disconnectAll = new MenuItem("断开所有连接(Disconnect ALL)",disconnectItemIcon);
        CustomShortcutMenuItem disconnectFolder = MenuItemUtil.createMenuItemI18n("metadata.menu.disconnect_folder",
                IconFactory.group(IconPaths.METADATA_DISCONNECT_FOLDER, 0.6, 0.6));
        CustomShortcutMenuItem renameItem = MenuItemUtil.createMenuItemI18n("metadata.menu.rename", "F2",
                IconFactory.group(IconPaths.METADATA_RENAME_ITEM, 0.7, 0.7));
        CustomShortcutMenuItem deleteItem = MenuItemUtil.createMenuItemI18n("metadata.menu.delete", "Delete",
                IconFactory.group(IconPaths.METADATA_DELETE_ITEM, 0.6, 0.6, IconFactory.dangerColor()));
        CustomShortcutMenuItem expandFolderItem = MenuItemUtil.createMenuItemI18n("metadata.menu.expand_default",
                IconFactory.group(IconPaths.METADATA_EXPAND_FOLDER_ITEM, 0.5, 0.5));
        CustomShortcutMenuItem foldFolderItem = MenuItemUtil.createMenuItemI18n("metadata.menu.collapse_default",
                IconFactory.group(IconPaths.METADATA_FOLD_FOLDER_ITEM, 0.75, 0.75));
        CustomShortcutMenuItem moveItem = MenuItemUtil.createMenuItemI18n("metadata.menu.move_to",
                IconFactory.group(IconPaths.METADATA_MOVE_ITEM, 0.7, 0.7));
        TreeViewUtil.refreshItem = MenuItemUtil.createMenuItemI18n("metadata.menu.refresh", "F5",
                IconFactory.group(IconPaths.METADATA_REFRESH_ITEM, 0.7, 0.7));
        TreeViewUtil.connectInfoItem = MenuItemUtil.createMenuItemI18n("metadata.menu.instance_info",
                IconFactory.group(IconPaths.METADATA_CONNECT_INFO_ITEM, 0.55, 0.55));
        CustomShortcutMenuItem connectItem = MenuItemUtil.createMenuItemI18n("metadata.menu.connect",
                IconFactory.group(IconPaths.METADATA_CONNECT_ITEM, 0.65, 0.65));
        CustomShortcutMenuItem reconnectItem = MenuItemUtil.createMenuItemI18n("metadata.menu.reconnect",
                IconFactory.group(IconPaths.METADATA_RECONNECT_ITEM, 0.7, 0.7));
        CustomShortcutMenuItem disconnectItem = MenuItemUtil.createMenuItemI18n("metadata.menu.disconnect",
                IconFactory.group(IconPaths.METADATA_DISCONNECT_ITEM, 0.6, 0.6));
        CustomShortcutMenuItem copyconnectItem = MenuItemUtil.createMenuItemI18n("metadata.menu.copy_connection",
                IconFactory.group(IconPaths.METADATA_COPY_CONNECT_ITEM, 0.7, 0.7));
        CustomShortcutMenuItem modifyconnectItem = MenuItemUtil.createMenuItemI18n("metadata.menu.modify_connection",
                IconFactory.group(IconPaths.METADATA_MODIFY_CONNECT_ITEM, 0.7, 0.7));
        CustomShortcutMenuItem createDatabaseItem = MenuItemUtil.createMenuItemI18n("metadata.menu.create_database",
                IconFactory.group(IconPaths.METADATA_CREATE_DATABASE_ITEM, 0.7, 0.7));
        CustomShortcutMenuItem createTableItem = MenuItemUtil.createMenuItemI18n("metadata.menu.create_table",
                IconFactory.group(IconPaths.METADATA_CREATE_TABLE_ITEM, 0.6, 0.6));
        CustomShortcutMenuItem setDefaultDatabaseItem = MenuItemUtil.createMenuItemI18n("metadata.menu.set_default_database",
                IconFactory.group(IconPaths.METADATA_SET_DEFAULT_DATABASE_ITEM, 0.6, 0.6));
        //setDefaultDatabaseItem.disableProperty().bind(trans_not_committed_buttons_hbox.visibleProperty());
        SeparatorMenuItem separator1 = new SeparatorMenuItem(); // 第一个分隔线
        SeparatorMenuItem separator2 = new SeparatorMenuItem();
        Menu exportMenu = new CustomMenu();
        exportMenu.textProperty().bind(I18n.bind("metadata.menu.export", "导出数据"));
        exportMenu.setGraphic(IconFactory.group(IconPaths.RESULTSET_EXPORT, 0.6, 0.6));
        CustomShortcutMenuItem importDataItem = MenuItemUtil.createMenuItemI18n("metadata.menu.import_data",
                IconFactory.group(IconPaths.METADATA_IMPORT_DATA_ITEM, 0.6, 0.6));
        CustomShortcutMenuItem generateDataItem = MenuItemUtil.createMenuItemI18n("metadata.menu.generate_data",
                IconFactory.group(IconPaths.RESULTSET_EDITABLE, 0.6, 0.6));
        SVGPath addToCompareSvg = IconFactory.create(IconPaths.MAIN_ADD_CONNECT, 0.65);
        addToCompareSvg.getStyleClass().add("sidebar-action-icon");
        CustomShortcutMenuItem addToCompareItem = MenuItemUtil.createMenuItemI18n("metadata.menu.add_to_compare",
                new Group(addToCompareSvg));
        CustomShortcutMenuItem exportCsvItem = MenuItemUtil.createMenuItemI18n("metadata.menu.export.csv",null);
        CustomShortcutMenuItem exportJsonItem = MenuItemUtil.createMenuItemI18n("metadata.menu.export.json",null);
        CustomShortcutMenuItem exportSqlItem = MenuItemUtil.createMenuItemI18n("metadata.menu.export.sql",null);
        CustomShortcutMenuItem exportXlsxItem = MenuItemUtil.createMenuItemI18n("metadata.menu.export.xlsx",null);
        exportMenu.getItems().setAll(exportCsvItem, exportJsonItem, exportSqlItem, exportXlsxItem);
 // 第一个分隔线
        CustomShortcutMenuItem healthCheckItem = MenuItemUtil.createMenuItemI18n("metadata.menu.health_check",
                IconFactory.group(IconPaths.METADATA_HEALTH_CHECK_ITEM, 0.65, 0.65));
        CustomShortcutMenuItem onlinelogItem = MenuItemUtil.createMenuItemI18n("metadata.menu.online_log",
                IconFactory.group(IconPaths.METADATA_ONLINE_LOG_ITEM, 0.5, 0.5));
        CustomShortcutMenuItem spaceManagerItem = MenuItemUtil.createMenuItemI18n("metadata.menu.space_manager",
                IconFactory.group(IconPaths.METADATA_SPACE_MANAGER_ITEM, 0.55, 0.55));
        CustomShortcutMenuItem onconfigItem = MenuItemUtil.createMenuItemI18n("metadata.menu.onconfig",
                IconFactory.group(IconPaths.METADATA_ONCONFIG_ITEM, 0.55, 0.55));
        CustomShortcutMenuItem instanceStopItem = MenuItemUtil.createMenuItemI18n("metadata.menu.instance_start_stop",
                IconFactory.groupFixedColor(IconPaths.METADATA_INSTANCE_STOP_ITEM, 0.65, 0.65, IconFactory.stopColor()));
        Menu instanceManagementMenu = new CustomMenu();
        instanceManagementMenu.setText(I18n.t("metadata.menu.instance_management", "实例管理"));
        instanceManagementMenu.setGraphic(IconFactory.group(IconPaths.METADATA_CONNECT_INFO_ITEM, 0.55, 0.55));

        Menu ddlMenu = new CustomMenu();
        ddlMenu.textProperty().bind(I18n.bind("metadata.menu.ddl.title", "查看DDL"));
        ddlMenu.setGraphic(IconFactory.group(IconPaths.METADATA_DDL_MENU, 0.65, 0.65));

        CustomShortcutMenuItem ddlToFile =
                MenuItemUtil.createMenuItemI18n("metadata.menu.ddl.to_file", null);
        CustomShortcutMenuItem ddlToClipboard  =
                MenuItemUtil.createMenuItemI18n("metadata.menu.ddl.to_clipboard", null);
        CustomShortcutMenuItem ddlToCurrentSqlEditarea =
                MenuItemUtil.createMenuItemI18n("metadata.menu.ddl.to_current_sql", null);
        CustomShortcutMenuItem ddlToNewSqlEditarea =
                MenuItemUtil.createMenuItemI18n("metadata.menu.ddl.to_new_sql", null);
        CustomShortcutMenuItem ddlToPopuWindow =
                MenuItemUtil.createMenuItemI18n("metadata.menu.ddl.to_popup_window", null);
        ddlMenu.getItems().addAll(ddlToClipboard,ddlToPopuWindow,ddlToFile,ddlToCurrentSqlEditarea,ddlToNewSqlEditarea);

        Menu importMenu = new CustomMenu();
        importMenu.textProperty().bind(I18n.bind("metadata.menu.import", "导入"));
        importMenu.setGraphic(IconFactory.group(IconPaths.METADATA_IMPORT_DATA_ITEM, 0.6, 0.6));

        CustomShortcutMenuItem importSqlScriptItem =
                MenuItemUtil.createMenuItemI18n("metadata.menu.import.sql_script",
                        IconFactory.group(IconPaths.METADATA_IMPORT_DATA_ITEM, 0.6, 0.6));
        importMenu.getItems().add(importSqlScriptItem);
        CustomShortcutMenuItem importDdlAndDataItem =
                MenuItemUtil.createMenuItemI18n("metadata.menu.import_ddl_data",
                        IconFactory.group(IconPaths.METADATA_IMPORT_DATA_ITEM, 0.6, 0.6));

        Menu exportDdlMenu = new CustomMenu();
        exportDdlMenu.textProperty().bind(I18n.bind("metadata.menu.export_ddl.title", "导出DDL"));
        exportDdlMenu.setGraphic(IconFactory.group(IconPaths.METADATA_DDL_MENU, 0.65, 0.65));

        Group exportDdlAndDataIcon = IconFactory.group(IconPaths.RESULTSET_EXPORT, 0.6, 0.6);
        CustomShortcutMenuItem exportDdlAndDataItem =
                MenuItemUtil.createMenuItemI18n("metadata.menu.export_ddl_data", exportDdlAndDataIcon);
        CustomShortcutMenuItem exportTableDdlDataItem = MenuItemUtil.createMenuItemI18n("metadata.menu.export_table_ddl_data",
                IconFactory.group(IconPaths.METADATA_DDL_MENU, 0.65, 0.65));
        CustomShortcutMenuItem exportSqlScriptItem = MenuItemUtil.createMenuItemI18n("metadata.menu.export_sql_script",
                IconFactory.group(IconPaths.METADATA_DDL_MENU, 0.65, 0.65));

        CustomShortcutMenuItem exportDdlToFile =
                MenuItemUtil.createMenuItemI18n("metadata.menu.ddl.to_file", null);
        CustomShortcutMenuItem exportDdlToClipboard =
                MenuItemUtil.createMenuItemI18n("metadata.menu.ddl.to_clipboard", null);
        CustomShortcutMenuItem exportDdlToCurrentSqlEditarea =
                MenuItemUtil.createMenuItemI18n("metadata.menu.ddl.to_current_sql", null);
        CustomShortcutMenuItem exportDdlToNewSqlEditarea =
                MenuItemUtil.createMenuItemI18n("metadata.menu.ddl.to_new_sql", null);
        CustomShortcutMenuItem exportDdlToPopupWindow =
                MenuItemUtil.createMenuItemI18n("metadata.menu.ddl.to_popup_window", null);
        exportDdlMenu.getItems().addAll(exportDdlToClipboard, exportDdlToPopupWindow, exportDdlToFile,
                exportDdlToCurrentSqlEditarea, exportDdlToNewSqlEditarea);

        exportCsvItem.setOnAction(ev -> TableDataTransferHandler.exportTableData(treeView.getSelectionModel().getSelectedItems(), TableDataTransferHandler.ExportFormat.CSV));
        exportJsonItem.setOnAction(ev -> TableDataTransferHandler.exportTableData(treeView.getSelectionModel().getSelectedItems(), TableDataTransferHandler.ExportFormat.JSON));
        exportSqlItem.setOnAction(ev -> TableDataTransferHandler.exportTableData(treeView.getSelectionModel().getSelectedItems(), TableDataTransferHandler.ExportFormat.SQL));
        exportXlsxItem.setOnAction(ev -> TableDataTransferHandler.exportTableData(treeView.getSelectionModel().getSelectedItems(), TableDataTransferHandler.ExportFormat.XLSX));
        importDataItem.setOnAction(ev -> TableDataTransferHandler.importTableData(treeView.getSelectionModel().getSelectedItem()));
        generateDataItem.setOnAction(ev -> TableDataGeneratorDialog.show(treeView.getSelectionModel().getSelectedItem()));
        addToCompareItem.setOnAction(ev -> TableCompareHandler.addTable(treeView.getSelectionModel().getSelectedItem()));
        importSqlScriptItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            if (selectedItem == null || !(selectedItem.getValue() instanceof CatalogNode database)) {
                return;
            }
            if (ReadOnlyGuard.showBlockedAlertIfReadOnly(TreeNavigator.getMetaConnect(selectedItem))) {
                return;
            }
            FileChooser fileChooser = new FileChooser();
            File desktopDir = new File(System.getProperty("user.home") + File.separator + "Desktop");
            if (desktopDir.exists()) fileChooser.setInitialDirectory(desktopDir);
            fileChooser.setTitle(I18n.t("main.filechooser.select_sql", "选择SQL文件"));
            fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("SQL Files", "*.sql"));
            fileChooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
            File file = fileChooser.showOpenDialog(AppState.getWindow());
            if (file == null) {
                return;
            }

            Connect connect = TreeObjectCrudHandler.buildObjectConnect(selectedItem, false);
            TreeViewUtil.databaseService.importSqlScript(connect, file, () ->
                    NotificationUtil.showMainNotification(
                            I18n.t("metadata.import_sql.notice.completed", "数据库\"%s\"导入脚本完成：%s")
                                    .formatted(database.getName(), file.getName())
                    ));
            NotificationUtil.showMainNotification(
                    I18n.t("metadata.import_sql.notice.queued", "数据库\"%s\"导入脚本任务已提交：%s")
                            .formatted(database.getName(), file.getName())
            );
        });

        importDdlAndDataItem.setOnAction(event ->
                DatabaseImportHandler.importDatabaseDdlAndData(treeView.getSelectionModel().getSelectedItem()));

        //右键连接信息点击响应
        TreeViewUtil.connectInfoItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            Connect connect=new Connect((Connect) selectedItem.getValue());
            TabpaneUtil.addCustomInstanceTab(connect,0);
        });


        healthCheckItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            Connect connect=new Connect((Connect) selectedItem.getValue());
            TabpaneUtil.addCustomInstanceTab(connect,1);
        });

        onlinelogItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            Connect connect=new Connect((Connect) selectedItem.getValue());
            TabpaneUtil.addCustomInstanceTab(connect,2);
        });

        spaceManagerItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            Connect connect=new Connect((Connect) selectedItem.getValue());
            TabpaneUtil.addCustomInstanceTab(connect,3);
        });
        onconfigItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            Connect connect=new Connect((Connect) selectedItem.getValue());
            TabpaneUtil.addCustomInstanceTab(connect,4);
        });

        instanceStopItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            Connect connect=new Connect((Connect) selectedItem.getValue());
            TabpaneUtil.addCustomInstanceTab(connect,5);
        });

        //点击鼠标后右键弹出框隐藏
        treeView.addEventFilter(MouseEvent.MOUSE_CLICKED, event -> {
            if (event.getButton().equals(MouseButton.PRIMARY) && event.getClickCount() == 1) {
                treeview_menu.hide();
            }
        });

        //加载进度
        Main.loadProgressBar.setProgress(0.8);




        treeView.setOnKeyPressed((KeyEvent event) -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            if (selectedItem == null || selectedItem.getValue() == null) {
                return;
            }
            if (event.getCode() == KeyCode.C && event.isControlDown()) {
                if (TreeNavigator.canCopyItem(selectedItem)) {
                    copyItem.fire();
                    event.consume();
                }
                return;
            }
            if (event.getCode() == KeyCode.N && event.isControlDown()) {
                if (selectedItem.getValue() instanceof CatalogNode) {
                    TreeViewUtil.databaseOpenFileItem.fire();
                    event.consume();
                }
                return;
            }
            if (event.getCode() == KeyCode.F5) {
                if (TreeNavigator.canRefreshItem(selectedItem)) {
                    TreeViewUtil.refreshItem.fire();
                    event.consume();
                }
                return;
            }
            if (event.getCode() == KeyCode.F2) {
                if (TreeNavigator.canRenameItem(selectedItem)) {
                    renameItem.fire();
                    event.consume();
                }
                return;
            }
            if (event.getCode() == KeyCode.DELETE) {
                if (TreeNavigator.canDeleteItem(selectedItem)) {
                    deleteItem.fire();
                    event.consume();
                }
            }
        });

        copyItem.setOnAction(event->{
            ObservableList<TreeItem<TreeData>> selectedItems = treeView.getSelectionModel().getSelectedItems();
            if (selectedItems == null || selectedItems.isEmpty()) {
                return;
            }
            List<String> names = new ArrayList<>();
            for (TreeItem<TreeData> item : selectedItems) {
                if (item == null || item.getValue() == null) {
                    continue;
                }
                String name = item.getValue().getName();
                if (name != null && !name.isBlank()) {
                    names.add(name);
                }
            }
            if (names.isEmpty()) {
                return;
            }
            Clipboard clipboard = Clipboard.getSystemClipboard();
            ClipboardContent content = new ClipboardContent();
            content.putString(String.join(System.lineSeparator(), names));
            clipboard.setContent(content);
            // 单选对象节点：记录为粘贴源（表粘贴时建表并可迁移数据；视图/序列/存储过程等其他对象粘贴时回放 DDL）
            if (selectedItems.size() == 1) {
                TableCopyPasteHandler.recordCopy(selectedItems.get(0));
            }
        });
        pasteItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            if (selectedItem == null || selectedItem.getValue() == null) {
                return;
            }
            if (selectedItem.getValue() instanceof Table) {
                // 表节点粘贴=追加数据，仅复制的源对象为表时可用
                if (TableCopyPasteHandler.isCopiedTable()) {
                    TableCopyPasteHandler.pasteToTable(selectedItem);
                }
            } else {
                TableCopyPasteHandler.pasteToCatalogNode(selectedItem);
            }
        });
        packageDDLItem.setOnAction(event-> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeData connect = selectedItem.getValue();
            if (selectedItem.getChildren().size()==0&&!selectedItem.isExpanded()) {
                ((DBPackage)selectedItem.getValue()).setShowDDL(true);
                selectedItem.setExpanded(true);
                selectedItem.setExpanded(false);
            } else {
                PopupWindowUtil.openDDLWindow(((DBPackage)connect).getDDL());
            }
        });


        //右键弹出框及点击响应事件结束

        //改为裸表
        modifyToRawItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeData treeData = selectedItem.getValue();
            Boolean confirm = AlertUtil.CustomAlertConfirm(
                    I18n.t("metadata.alert.modify_to_raw.title", "改为裸表"),
                    I18n.t("metadata.alert.modify_to_raw.content", "确定将表\"%s\"更改为裸表吗？裸表具有更高的性能但不支持事务回滚，不建议在生产环境使用！")
                            .formatted(treeData.getName())
            );
            if(confirm){
                Connect connect = TreeObjectCrudHandler.buildObjectConnect(selectedItem, false);
                TreeViewUtil.tableService.modifyTableToRaw(connect, treeData.getName(), () -> 
                {
                    ((Table)treeData).setTableTypeCode("raw");
                    NotificationUtil.showMainNotification(
                        I18n.t("backsql.notice.table_raw", "表\"%s\"已改为裸表！").formatted(treeData.getName())
                    );
                }
            );
            }
        });

        //改为标准表
        modifyToStandardItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeData treeData = selectedItem.getValue();
            Boolean confirm = AlertUtil.CustomAlertConfirm(
                    I18n.t("metadata.alert.modify_to_standard.title", "改为标准表"),
                    I18n.t("metadata.alert.modify_to_standard.content", "确定将表\"%s\"更改为标准表吗？")
                            .formatted(treeData.getName())
            );
            if(confirm){
                Connect connect = TreeObjectCrudHandler.buildObjectConnect(selectedItem, false);
                TreeViewUtil.tableService.modifyTableToStandard(connect, treeData.getName(), () -> 
                {
                    ((Table)treeData).setTableTypeCode("standard");
                    NotificationUtil.showMainNotification(
                            I18n.t("backsql.notice.table_standard", "表\"%s\"已改为标准表！").formatted(treeData.getName())
                    );
            }
            );
            }
        });

        tableLoggingItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeData treeData = selectedItem.getValue();
            Boolean confirm = AlertUtil.CustomAlertConfirm(
                    I18n.t("metadata.alert.table_logging.title", "改为日志表"),
                    I18n.t("metadata.alert.table_logging.content", "确定将表\"%s\"改为日志表（LOGGING）吗？将记录 REDO，便于恢复。")
                            .formatted(treeData.getName())
            );
            if (confirm) {
                Connect connect = TreeObjectCrudHandler.buildObjectConnect(selectedItem, false);
                TreeViewUtil.tableService.modifyTableLogging(connect, treeData.getName(), true, () -> {
                    ((Table) treeData).setTableTypeCode("logging");
                    NotificationUtil.showMainNotification(
                            I18n.t("backsql.notice.table_logging", "表\"%s\"已改为日志表！").formatted(treeData.getName())
                    );
                });
            }
        });

        tableNologgingItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeData treeData = selectedItem.getValue();
            Boolean confirm = AlertUtil.CustomAlertConfirm(
                    I18n.t("metadata.alert.table_nologging.title", "改为非日志表"),
                    I18n.t("metadata.alert.table_nologging.content", "确定将表\"%s\"改为非日志表（NOLOGGING）吗？将减少 REDO，不适合需要完整恢复的生产表，请谨慎操作。")
                            .formatted(treeData.getName())
            );
            if (confirm) {
                Connect connect = TreeObjectCrudHandler.buildObjectConnect(selectedItem, false);
                TreeViewUtil.tableService.modifyTableLogging(connect, treeData.getName(), false, () -> {
                    ((Table) treeData).setTableTypeCode("nologging");
                    NotificationUtil.showMainNotification(
                            I18n.t("backsql.notice.table_nologging", "表\"%s\"已改为非日志表！").formatted(treeData.getName())
                    );
                });
            }
        });

        //清空表事件
        truncateItem.setOnAction(event -> {
            List<TreeItem<TreeData>> selectedItems = new ArrayList<>(treeView.getSelectionModel().getSelectedItems());
            if (TreeNavigator.isMultiTableSelection(selectedItems)) {
                boolean hasExternalTable = false;
                for (TreeItem<TreeData> item : selectedItems) {
                    if (TreeMenuCapabilities.isTableType(((Table) item.getValue()).getTableTypeCode(), "external")) {
                        hasExternalTable = true;
                        break;
                    }
                }
                if (hasExternalTable) {
                    AlertUtil.CustomAlert(
                            I18n.t("common.error", "错误"),
                            I18n.t("metadata.alert.truncate.external_not_supported", "选中项中包含外部表，无法批量清空！")
                    );
                    return;
                }
                boolean confirmBatch = AlertUtil.CustomAlertConfirm(
                        I18n.t("metadata.alert.truncate.title", "清空表"),
                        I18n.t("metadata.alert.truncate.batch_content", "确定要清空选中的%d个表吗？")
                                .formatted(selectedItems.size())
                );
                if (!confirmBatch) {
                    return;
                }
                Connect connect = TreeObjectCrudHandler.buildObjectConnect(selectedItems.get(0), false);
                DatabasePlatform truncPlatform = TreeNavigator.resolvePlatform(selectedItems.get(0));
                List<String> sqlList = new ArrayList<>();
                for (TreeItem<TreeData> item : selectedItems) {
                    String truncateName = TreeNavigator.qualifyObjectNameForDdl(item, item.getValue().getName());
                    sqlList.add(truncPlatform != null
                            ? truncPlatform.truncateTableSql(connect, truncateName)
                            : "truncate table " + truncateName);
                }
                for (TreeItem<TreeData> item : selectedItems) {
                    item.getValue().setRunning(true);
                }
                TreeViewUtil.tableService.executeObjectSqls(connect, sqlList, () -> {
                    for (TreeItem<TreeData> item : selectedItems) {
                        TreeViewUtil.tableService.refreshTableMeta(
                                TreeNavigator.getMetaConnect(item),
                                TreeNavigator.getCurrentDatabase(item),
                                item.getValue().getName(),
                                item::setValue,
                                () -> item.getValue().setRunning(false)
                        );
                    }
                    NotificationUtil.showMainNotification(
                            I18n.t("backsql.notice.batch_table_truncate_submitted", "已提交%d个表的清空任务！")
                                    .formatted(selectedItems.size())
                    );
                }, () -> {
                    for (TreeItem<TreeData> item : selectedItems) {
                        item.getValue().setRunning(false);
                    }
                });
                return;
            }
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeData treeData = selectedItem.getValue();
            Boolean confirm = AlertUtil.CustomAlertConfirm(
                    I18n.t("metadata.alert.truncate.title", "清空表"),
                    I18n.t("metadata.alert.truncate.content", "确定要清空表\"%s\"吗？")
                            .formatted(treeData.getName())
            );
            if(confirm){
                Connect connect = TreeObjectCrudHandler.buildObjectConnect(selectedItem, false);
                TreeViewUtil.tableService.truncateTable(connect,
                        TreeNavigator.qualifyObjectNameForDdl(selectedItem, treeData.getName()), () -> {
                    selectedItem.getValue().setRunning(true);
                    TreeViewUtil.tableService.refreshTableMeta(
                            TreeNavigator.getMetaConnect(selectedItem),
                            TreeNavigator.getCurrentDatabase(selectedItem),
                            selectedItem.getValue().getName(),
                            selectedItem::setValue,
                            () -> selectedItem.getValue().setRunning(false)
                    );

                    NotificationUtil.showMainNotification(
                        I18n.t("backsql.notice.table_truncated", "表\"%s\"已清空！").formatted(treeData.getName())
                );

                }
            );
            }
        });


        //禁用
        disableItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeObjectCrudHandler.toggleObjectEnabled(selectedItem, false);
        });

        //启用
        enableItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeObjectCrudHandler.toggleObjectEnabled(selectedItem, true);
        });

        sqlHisItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            PopupWindowUtil.openSqlHistoryPopupWindow(((Connect)selectedItem.getValue()).getId());
        });


        TreeViewUtil.connectFolderInfoItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TabpaneUtil.addConnectsInfoTab((ConnectFolder)selectedItem.getValue());

        });
        /*
        connectOpenFileItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = databasemeta_treeview.getSelectionModel().getSelectedItem();
            ComstomTabUtil.addCustomSqlTab(sql_tabpane,selectedItem.getValue());
        });
    */
        TreeViewUtil.databaseOpenFileItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            Connect connect=new Connect(TreeNavigator.getMetaConnect(selectedItem));
            CatalogNode database=TreeNavigator.getCurrentDatabase(selectedItem);
            TreeObjectCrudHandler.applyDatabaseConnectionProps(connect, database, database.getName());
            TabpaneUtil.addCustomSqlTab(connect);
        });




        //右键连接点击响应
        connectItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            selectedItem.getChildren().clear();
            selectedItem.setExpanded(false);
            selectedItem.setExpanded(true);
        });
        //右键重连点击响应
        reconnectItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeNavigator.reconnectItem(selectedItem);
        });
        //右键断开连接点击响应
        disconnectItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeNavigator.disconnectItem(selectedItem);
        });



        //断开分类下所有连接
        disconnectFolder.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeNavigator.disconnectFolder(selectedItem);
        });


        //右键新建连接点击响应
        createConnectItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeData connect= selectedItem.getValue();
            TreeNavigator.showCreateConnectDialog(connect,false);
        });

        //右键编辑点击响应
        modifyconnectItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            Connect connect=(Connect)selectedItem.getValue();
            TreeNavigator.showCreateConnectDialog(connect,false);
        });

        //右键复制连接点击响应
        copyconnectItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            Connect connect=new Connect((Connect) selectedItem.getValue());
            connect.setConn(null);
            connect.setName(LocalDbRepository.getCopyName(connect));
            TreeNavigator.showCreateConnectDialog(connect,true);
            //String result=LocalDbRepository.createConnect(connect);
            //--------/*

        });


        //右键重命名点击响应
        renameItem.setOnAction(event -> {
            TreeObjectCrudHandler.renameTreeItem(treeView);
        });

        //创建用户
        addUserItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            if (ReadOnlyGuard.showBlockedAlertIfReadOnly(TreeNavigator.getMetaConnect(selectedItem))) {
                return;
            }
            GridPane grid = new GridPane();
            grid.setHgap(10);
            grid.setVgap(5);
            grid.setPadding(new Insets(10));
            CustomUserTextField userName = new CustomUserTextField();
            CustomPasswordField passwordField1 = new CustomPasswordField();
            CustomPasswordField passwordField2 = new CustomPasswordField();
            userName.requestFocus();
            Label nameLabel=new Label(I18n.t("metadata.label.username", "用户名")) ;
            SVGPath nameLabelIcon = IconFactory.create(IconPaths.METADATA_NAME_LABEL, 0.55, 0.55, Color.valueOf("#888"));
            nameLabel.setGraphic(nameLabelIcon);

            Label passwordLabel=new Label(I18n.t("metadata.label.password", "密码"));

            SVGPath passwordLabelIcon = IconFactory.create(IconPaths.METADATA_PASSWORD_LABEL, 0.5, 0.5, Color.valueOf("#888"));
            passwordLabel.setGraphic(passwordLabelIcon);

            Label confirmPasswordLabel=new Label(I18n.t("metadata.label.confirm_password", "确认密码"));

            SVGPath confirmPasswordLabelIcon = IconFactory.create(IconPaths.METADATA_CONFIRM_PASSWORD_LABEL, 0.5, 0.5, Color.valueOf("#888"));
            confirmPasswordLabel.setGraphic(confirmPasswordLabelIcon);

            grid.add(nameLabel, 0, 0);
            grid.add(userName, 1, 0);
            grid.add(passwordLabel, 0, 1);
            grid.add(passwordField1, 1, 1);
            grid.add(confirmPasswordLabel, 0, 2);
            grid.add(passwordField2, 1, 2);

            ButtonType createButtonType = new ButtonType(I18n.t("metadata.button.create", "创建"), ButtonBar.ButtonData.OK_DONE);
            ButtonType cancelButtonType = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
            AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                    I18n.t("metadata.dialog.create_user.title", "创建用户"),
                    grid,
                    420,
                    Region.USE_COMPUTED_SIZE,
                    createButtonType,
                    cancelButtonType
            );
            Button commit = dialog.getButton(createButtonType);


            commit.addEventFilter(ActionEvent.ACTION, event1 -> {
                if (userName.getText().trim().isEmpty()) {
                    userName.requestFocus();
                    event1.consume();
                } else if (passwordField1.getText().trim().isEmpty()) {
                    passwordField1.requestFocus();
                    event1.consume();
                } else if (passwordField2.getText().trim().isEmpty()) {
                    passwordField2.requestFocus();
                    event1.consume();
                } else if (!passwordField1.getText().trim().equals(passwordField2.getText().trim())) {
                    AlertUtil.CustomAlert(I18n.t("common.error", "错误"), I18n.t("metadata.error.password_not_match", "两次密码输入不一致！"));
                    event1.consume();
                } else {
                    event1.consume();
                    Connect connect=TreeObjectCrudHandler.buildObjectConnect(selectedItem,true);
                    DatabasePlatform platform = TreeNavigator.resolvePlatform(selectedItem);
                    TreeViewUtil.userService.executeObjectSql(connect, platform.createUserSql(userName.getText().trim(), passwordField1.getText().trim()),
                    () -> {
                        selectedItem.getChildren().clear();
                        selectedItem.setExpanded(false);
                        selectedItem.setExpanded(true);
                        NotificationUtil.showMainNotification(
                                I18n.t("metadata.success.create_user", "用户创建成功！")
                        );
                        dialog.getStage().close();
                    }
                );
                }

            });

            dialog.showAndWait();

        });

        exportUsersItem.setOnAction(event -> UserExportHandler.exportUsers(treeView));
        importUsersItem.setOnAction(event -> UserImportHandler.importUsers(treeView));

        //创建用户
        modifyUserItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            if (ReadOnlyGuard.showBlockedAlertIfReadOnly(TreeNavigator.getMetaConnect(selectedItem))) {
                return;
            }
            GridPane grid = new GridPane();
            grid.setHgap(10);
            grid.setVgap(5);
            grid.setPadding(new Insets(10));
            CustomPasswordField passwordField1 = new CustomPasswordField();
            CustomPasswordField passwordField2 = new CustomPasswordField();


            Label passwordLabel=new Label(I18n.t("metadata.label.new_password", "新密码"));

            SVGPath passwordLabelIcon = IconFactory.create(IconPaths.METADATA_PASSWORD_LABEL, 0.5, 0.5, Color.valueOf("#888"));
            passwordLabel.setGraphic(passwordLabelIcon);

            Label confirmPasswordLabel=new Label(I18n.t("metadata.label.confirm_password", "确认密码"));

            SVGPath confirmPasswordLabelIcon = IconFactory.create(IconPaths.METADATA_CONFIRM_PASSWORD_LABEL, 0.5, 0.5, Color.valueOf("#888"));
            confirmPasswordLabel.setGraphic(confirmPasswordLabelIcon);


            grid.add(passwordLabel, 0, 0);
            grid.add(passwordField1, 1, 0);
            grid.add(confirmPasswordLabel, 0, 1);
            grid.add(passwordField2, 1, 1);

            ButtonType resetButtonType = new ButtonType(I18n.t("metadata.button.reset", "重置"), ButtonBar.ButtonData.OK_DONE);
            ButtonType cancelButtonType = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
            AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                    I18n.t("metadata.dialog.reset_password.title", "重置密码"),
                    grid,
                    420,
                    Region.USE_COMPUTED_SIZE,
                    resetButtonType,
                    cancelButtonType
            );
            Button commit = dialog.getButton(resetButtonType);


            commit.addEventFilter(ActionEvent.ACTION, event1 -> {
                if (passwordField1.getText().trim().isEmpty()) {
                    passwordField1.requestFocus();
                    event1.consume();
                } else if (passwordField2.getText().trim().isEmpty()) {
                    passwordField2.requestFocus();
                    event1.consume();
                } else if (!passwordField1.getText().trim().equals(passwordField2.getText().trim())) {
                    AlertUtil.CustomAlert(I18n.t("common.error", "错误"), I18n.t("metadata.error.password_not_match", "两次密码输入不一致！"));
                    event1.consume();
                } else {
                    event1.consume();
                    Connect connect=TreeObjectCrudHandler.buildObjectConnect(selectedItem,true);
                    DatabasePlatform platform = TreeNavigator.resolvePlatform(selectedItem);
                    TreeViewUtil.userService.executeObjectSql(
                            connect,
                            platform.resetUserPasswordSql(selectedItem.getValue().getName(), passwordField1.getText().trim()),
                            () -> {
                                NotificationUtil.showMainNotification(
                                        I18n.t("backsql.notice.user_password_reset", "用户\"%s\"密码已重置！")
                                                .formatted(selectedItem.getValue().getName())
                                );
                                dialog.getStage().close();
                            }
                    );
                }

            });

            dialog.showAndWait();

        });

        updateStatisticsItem.setOnAction(event -> {
            List<TreeItem<TreeData>> selectedItems = new ArrayList<>(treeView.getSelectionModel().getSelectedItems());
            if (TreeNavigator.isMultiTableSelection(selectedItems)) {
                boolean confirmBatch = AlertUtil.CustomAlertConfirm(
                        I18n.t("backsql.confirm.update_statistics.title", "统计更新"),
                        I18n.t("backsql.confirm.update_statistics.batch_content", "确定要对选中的%d个表执行统计更新吗？")
                                .formatted(selectedItems.size())
                );
                if (!confirmBatch) {
                    return;
                }
                Connect connect = TreeObjectCrudHandler.buildObjectConnect(selectedItems.get(0), false);
                DatabasePlatform batchPlatform = TreeNavigator.resolvePlatform(selectedItems.get(0));
                String batchSchema = TreeNavigator.getCurrentDatabase(selectedItems.get(0)).getName();
                List<String> sqlList = new ArrayList<>();
                for (TreeItem<TreeData> item : selectedItems) {
                    sqlList.add(batchPlatform != null
                            ? batchPlatform.gatherTableSql(connect, batchSchema,
                                    item.getValue().getName())
                            : "update statistics for table " + item.getValue().getName());
                }
                TreeViewUtil.tableService.executeObjectSqls(connect, sqlList, () -> NotificationUtil.showMainNotification(
                        I18n.t("backsql.notice.batch_update_statistics_submitted", "%d个表统计更新已完成！")
                                .formatted(selectedItems.size())
                ));
                return;
            }
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TreeData treeData = selectedItem.getValue();
            Connect connect = TreeObjectCrudHandler.buildObjectConnect(selectedItem, false);
            DatabasePlatform platform = TreeNavigator.resolvePlatform(selectedItem);
            String schemaName = TreeNavigator.getCurrentDatabase(selectedItem).getName();
            boolean confirm = AlertUtil.CustomAlertConfirm(
                        I18n.t("backsql.confirm.update_statistics.title", "统计更新"),
                        I18n.t("backsql.confirm.update_statistics.content", "确定要执行统计更新吗？")
                );
            if (!confirm) {
                    return;
                }
            if (treeData instanceof CatalogNode) {
                String schemaSql = platform != null ? platform.gatherSchemaSql(schemaName) : "update statistics";
                TreeViewUtil.databaseService.updateStatistics(connect, schemaSql, ()->{
                    NotificationUtil.showMainNotification(I18n.t("backsql.notice.update_statistics_done", "统计更新执行完成！"));
                });                
            }
            else if (treeData instanceof ObjectFolder) {
                TreeDataLoader.ObjectFolderKind objectFolderKind = TreeDataLoader.getObjectFolderKind(selectedItem);
                if(objectFolderKind == TreeDataLoader.ObjectFolderKind.SYSTEM_TABLE_VIEW || objectFolderKind == TreeDataLoader.ObjectFolderKind.TABLES){
                    String tableFolderSql = platform != null ? platform.gatherTableFolderSql(schemaName) : "update statistics high for table force";
                    TreeViewUtil.tableService.updateStatistics(connect, tableFolderSql, ()->{
                        NotificationUtil.showMainNotification(I18n.t("backsql.notice.update_statistics_done", "统计更新执行完成！"));
                    });    
                }
                else if(objectFolderKind == TreeDataLoader.ObjectFolderKind.PROCEDURES){
                    String procFolderSql = platform != null ? platform.gatherProcedureFolderSql(schemaName) : "update statistics for procedure";
                    if (procFolderSql != null) {
                        TreeViewUtil.procedureService.updateStatistics(connect, procFolderSql, ()->{
                            NotificationUtil.showMainNotification(I18n.t("backsql.notice.update_statistics_done", "统计更新执行完成！"));
                        });
                    }
                }
            }
            else if(treeData instanceof SysTable||treeData instanceof Table){
                    TreeViewUtil.tableService.updateStatisticsForTable(connect, treeData.getName(), platform, schemaName, ()->{
                        selectedItem.getValue().setRunning(true);
                        TreeViewUtil.tableService.refreshTableMeta(
                                TreeNavigator.getMetaConnect(selectedItem),
                                TreeNavigator.getCurrentDatabase(selectedItem),
                                selectedItem.getValue().getName(),
                                selectedItem::setValue,
                                () -> selectedItem.getValue().setRunning(false)
                        );
                        NotificationUtil.showMainNotification(I18n.t("backsql.notice.update_statistics_done", "统计更新执行完成！"));
                    });
                    
            }
            else if(treeData instanceof Procedure){
                    String procSql = platform != null
                            ? platform.gatherProcedureSql(schemaName, treeData.getName())
                            : "update statistics for procedure " + treeData.getName();
                    if (procSql != null) {
                        TreeViewUtil.procedureService.updateStatistics(connect, procSql, ()->{
                            NotificationUtil.showMainNotification(I18n.t("backsql.notice.update_statistics_done", "统计更新执行完成！"));
                        });
                    }
            }
        });

        ddlToFile.setOnAction(event -> TreeDdlViewHandler.handleDdlAction(treeView, (treeData, ddlText) -> {
            FileChooser fileChooser = new FileChooser();
            File desktopDir = new File(System.getProperty("user.home") + File.separator + "Desktop");
            if (desktopDir.exists()) fileChooser.setInitialDirectory(desktopDir);
            fileChooser.setTitle(I18n.t("metadata.menu.ddl.to_file", "保存DDL为SQL"));
            fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("SQL Files", "*.sql"));
            fileChooser.setInitialFileName(treeData.getName() + ".sql");
            fileChooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
            File file = fileChooser.showSaveDialog(AppState.getWindow());
            if (file != null) {
                try (FileWriter writer = new FileWriter(file)) {
                    writer.write(DdlTextSupport.ensureTrailingNewline(ddlText));
                    NotificationUtil.showMainNotification( I18n.t("metadata.notice.ddl_saved", "DDL已保存到文件"));
                } catch (IOException e) {
                    log.error("Exception caught and handled by fallback (no rethrow)", e);
                    AlertUtil.CustomAlert(I18n.t("common.error", "错误"), e.getMessage());
                }
            }
        }));

        ddlToClipboard.setOnAction(event -> TreeDdlViewHandler.handleDdlAction(treeView, (treeData, ddlText) -> {
            Clipboard clipboard = Clipboard.getSystemClipboard();
            ClipboardContent content = new ClipboardContent();
            content.putString(ddlText);
            clipboard.setContent(content);
            NotificationUtil.showMainNotification( "DDL已复制到剪切板");
        }));

        ddlToPopuWindow.setOnAction(event -> TreeDdlViewHandler.handleDdlAction(treeView, (treeData, ddlText) -> {
            PopupWindowUtil.openDDLWindow(ddlText);
        }));

        ddlToNewSqlEditarea.setOnAction(event -> TreeDdlViewHandler.handleDdlAction(treeView, (treeData, ddlText) -> {
            AppState.getNewSqlFileMenuItem().fire();
            if (AppState.getSqlTabPane().getSelectionModel().getSelectedItem() instanceof CustomSqlTab currentSqlTab) {
                currentSqlTab.sqlTabController.sqlEditCodeArea.replaceText(ddlText);
            }
        }));

        ddlToCurrentSqlEditarea.setOnAction(event -> TreeDdlViewHandler.handleDdlAction(treeView, (treeData, ddlText) -> {
            if (AppState.getSqlTabPane().getSelectionModel().getSelectedItem() instanceof CustomSqlTab currentSqlTab) {
                int currentPos=currentSqlTab.sqlTabController.sqlEditCodeArea.getCaretPosition();
                currentSqlTab.sqlTabController.sqlEditCodeArea.insertText(currentPos, ddlText);
            }else{
                AppState.getNewSqlFileMenuItem().fire();
                if (AppState.getSqlTabPane().getSelectionModel().getSelectedItem() instanceof CustomSqlTab currentSqlTab) {
                    currentSqlTab.sqlTabController.sqlEditCodeArea.replaceText(ddlText);
                }
            }
        }));

        exportDdlToFile.setOnAction(event -> TreeDdlViewHandler.handleDatabaseDdlAction(treeView, (treeData, ddlText) -> {
            FileChooser fileChooser = new FileChooser();
            File desktopDir = new File(System.getProperty("user.home") + File.separator + "Desktop");
            if (desktopDir.exists()) fileChooser.setInitialDirectory(desktopDir);
            fileChooser.setTitle(I18n.t("metadata.menu.ddl.to_file", "保存DDL为SQL"));
            fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("SQL Files", "*.sql"));
            fileChooser.setInitialFileName(treeData.getName() + ".sql");
            fileChooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
            File file = fileChooser.showSaveDialog(AppState.getWindow());
            if (file != null) {
                try (FileWriter writer = new FileWriter(file)) {
                    writer.write(DdlTextSupport.ensureTrailingNewline(ddlText));
                    NotificationUtil.showMainNotification(I18n.t("metadata.notice.ddl_saved", "DDL已保存到文件"));
                } catch (IOException e) {
                    log.error("Exception caught and handled by fallback (no rethrow)", e);
                    AlertUtil.CustomAlert(I18n.t("common.error", "错误"), e.getMessage());
                }
            }
        }));

        exportDdlToClipboard.setOnAction(event -> TreeDdlViewHandler.handleDatabaseDdlAction(treeView, (treeData, ddlText) -> {
            Clipboard clipboard = Clipboard.getSystemClipboard();
            ClipboardContent content = new ClipboardContent();
            content.putString(ddlText);
            clipboard.setContent(content);
            NotificationUtil.showMainNotification("DDL已复制到剪切板");
        }));

        exportDdlToPopupWindow.setOnAction(event -> TreeDdlViewHandler.handleDatabaseDdlAction(treeView, (treeData, ddlText) -> {
            PopupWindowUtil.openDDLWindow(ddlText);
        }));

        exportDdlAndDataItem.setOnAction(event -> DatabaseDdlExportHandler.exportDatabaseDdlAndData(treeView));
        exportTableDdlDataItem.setOnAction(event -> TableDdlDataExportHandler.exportTableDdlAndData(treeView));
        exportSqlScriptItem.setOnAction(event -> DatabaseSqlScriptExportHandler.exportSqlScript(treeView));

        exportDdlToNewSqlEditarea.setOnAction(event -> TreeDdlViewHandler.handleDatabaseDdlAction(treeView, (treeData, ddlText) -> {
            AppState.getNewSqlFileMenuItem().fire();
            if (AppState.getSqlTabPane().getSelectionModel().getSelectedItem() instanceof CustomSqlTab currentSqlTab) {
                currentSqlTab.sqlTabController.sqlEditCodeArea.replaceText(ddlText);
            }
        }));

        exportDdlToCurrentSqlEditarea.setOnAction(event -> TreeDdlViewHandler.handleDatabaseDdlAction(treeView, (treeData, ddlText) -> {
            if (AppState.getSqlTabPane().getSelectionModel().getSelectedItem() instanceof CustomSqlTab currentSqlTab) {
                int currentPos=currentSqlTab.sqlTabController.sqlEditCodeArea.getCaretPosition();
                currentSqlTab.sqlTabController.sqlEditCodeArea.insertText(currentPos, ddlText);
            }else{
                AppState.getNewSqlFileMenuItem().fire();
                if (AppState.getSqlTabPane().getSelectionModel().getSelectedItem() instanceof CustomSqlTab currentSqlTab) {
                    currentSqlTab.sqlTabController.sqlEditCodeArea.replaceText(ddlText);
                }
            }
        }));

        //右键删除连接点击响应
        deleteItem.setOnAction(event -> {
            List<TreeItem<TreeData>> selectedItems = new ArrayList<>(treeView.getSelectionModel().getSelectedItems());
            if (TreeNavigator.isMultiConnectionSelection(selectedItems)) {
                TreeObjectCrudHandler.deleteConnections(selectedItems);
                return;
            }
            if (TreeNavigator.isMultiTableSelection(selectedItems)) {
                boolean confirmBatch = AlertUtil.CustomAlertConfirm(
                        I18n.t("backsql.confirm.delete_table.title", "删除表"),
                        I18n.t("backsql.confirm.delete_table.batch_content", "确定要删除选中的%d个表吗？")
                                .formatted(selectedItems.size())
                );
                if (!confirmBatch) {
                    return;
                }
                Connect connect = TreeObjectCrudHandler.buildObjectConnect(selectedItems.get(0), false);
                DatabasePlatform dropPlatform = TreeNavigator.resolvePlatform(selectedItems.get(0));
                List<String> sqlList = new ArrayList<>();
                for (TreeItem<TreeData> item : selectedItems) {
                    String dropName = TreeNavigator.qualifyObjectNameForDdl(item, item.getValue().getName());
                    sqlList.addAll(dropPlatform != null
                            ? dropPlatform.dropObjectStatements(connect, "table", dropName)
                            : java.util.List.of("drop table " + dropName));
                }
                TreeViewUtil.tableService.executeObjectSqls(connect, sqlList, () -> {
                    for (TreeItem<TreeData> item : selectedItems) {
                        TreeItem<TreeData> parent = item.getParent();
                        if (parent != null) {
                            parent.getChildren().remove(item);
                        }
                    }
                    NotificationUtil.showMainNotification(
                            I18n.t("backsql.notice.batch_table_delete_submitted", "%d个表已删除！")
                                    .formatted(selectedItems.size())
                    );
                });
                return;
            }
            if (TreeNavigator.isMultiDeleteOnlySelection(selectedItems)) {
                TreeItem<TreeData> firstItem = selectedItems.get(0);
                String objectType = TreeNavigator.getDeleteObjectType(firstItem.getValue());
                String objectDisplayName = TreeObjectCrudHandler.getDeleteObjectDisplayName(objectType);
                boolean confirmBatch = AlertUtil.CustomAlertConfirm(
                        I18n.t(TreeObjectCrudHandler.getDeleteConfirmTitleKey(objectType), "删除对象"),
                        TreeObjectCrudHandler.getDeleteBatchConfirmContent(objectType, selectedItems.size())
                );
                if (!confirmBatch) {
                    return;
                }
                MetaObjectService service = TreeNavigator.getDeleteService(firstItem.getValue());
                if (service == null) {
                    return;
                }
                Connect connect = TreeObjectCrudHandler.buildObjectConnect(firstItem, false);
                DatabasePlatform batchDropPlatform = TreeNavigator.resolvePlatform(firstItem);
                List<String> sqlList = new ArrayList<>();
                for (TreeItem<TreeData> item : selectedItems) {
                    if (batchDropPlatform != null && item.getValue() instanceof Index index) {
                        // GBase/Informix MySQL 模式索引内部名为 表名$$索引名（树显示截取名），DROP 需要用内部名
                        sqlList.add(batchDropPlatform.dropIndexSql(connect, index.getEffectiveInternalName(),
                                TreeNavigator.qualifyObjectNameForDdl(item, index.getTabname())));
                    } else if (batchDropPlatform != null && item.getValue() instanceof Trigger trigger) {
                        sqlList.add(batchDropPlatform.dropTriggerSql(connect,
                                TreeNavigator.qualifyObjectNameForDdl(item, trigger.getName()), trigger.getTableName()));
                    } else {
                        String dropName = TreeNavigator.qualifyObjectNameForDdl(item, item.getValue().getName());
                        sqlList.addAll(batchDropPlatform != null
                                ? batchDropPlatform.dropObjectStatements(connect, objectType, dropName)
                                : java.util.List.of("drop " + objectType + " " + dropName));
                    }
                }
                service.executeObjectSqls(connect, sqlList, () -> {
                    for (TreeItem<TreeData> item : selectedItems) {
                        TreeItem<TreeData> parent = item.getParent();
                        if (parent != null) {
                            parent.getChildren().remove(item);
                        }
                    }
                    NotificationUtil.showMainNotification(
                            I18n.t("metadata.notice.delete_object_batch_done", "已删除%d个%s！")
                                    .formatted(selectedItems.size(), objectDisplayName)
                    );
                });
                return;
            }
            TreeObjectCrudHandler.deleteTreeItem(treeView);
        });

        //右键移动连接点击响应
        moveItem.setOnAction(event -> {
            List<TreeItem<TreeData>> moveSelected = new ArrayList<>(treeView.getSelectionModel().getSelectedItems());
            if (TreeNavigator.isMultiConnectionSelection(moveSelected)) {
                moveConnections(treeView, moveSelected);
                return;
            }
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            HBox hbox = new HBox();
            hbox.getChildren().add(new Label(I18n.t("metadata.dialog.move_connection.target", "请选择移动到  ")));
            hbox.setAlignment(Pos.CENTER_LEFT);
            ChoiceBox<TreeData> choiceBox = new ChoiceBox<>();
            List<TreeData> list = new ArrayList<>();
            for (TreeItem<TreeData> treeItem : treeView.getRoot().getChildren()) {
                if ( !treeItem.getValue().getName().equals(selectedItem.getParent().getValue().getName())) {
                    list.add(treeItem.getValue());
                }
            }
            choiceBox.setItems(FXCollections.observableArrayList(list));
            choiceBox.getSelectionModel().select(0);
            hbox.getChildren().add(choiceBox);

            ButtonType buttonTypeOk = new ButtonType(I18n.t("common.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
            ButtonType buttonTypeCancel = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
            AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                    I18n.t("metadata.dialog.move_connection.title", "移动数据库连接"),
                    hbox,
                    430,
                    180,
                    buttonTypeOk,
                    buttonTypeCancel
            );
            choiceBox.requestFocus();
            choiceBox.setPrefWidth(150);
            Connect connect = (Connect) selectedItem.getValue();
            connect.setParentId(((ConnectFolder) choiceBox.getSelectionModel().getSelectedItem()).getId());
            choiceBox.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, newValue) -> {
                connect.setParentId(((ConnectFolder) newValue).getId());
            });

            ButtonType result = dialog.showAndWait();
            if (result == buttonTypeOk) {
                selectedItem.setValue(connect);
                LocalDbRepository.updateConnect(connect);
                selectedItem.getParent().getChildren().remove(selectedItem);
                TreeNavigator.treeViewMoveConnectItem(treeView,selectedItem);
            }
        });


        //右键展开层级点击响应
        expandFolderItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            ConnectFolder connectFolder =(ConnectFolder) selectedItem.getValue();
            connectFolder.setExpand(1);
            LocalDbRepository.updateConnectFolder(connectFolder);
            selectedItem.setExpanded(true);
        });

        //右键折叠点击响应
        foldFolderItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            ConnectFolder connectFolder =(ConnectFolder) selectedItem.getValue();
            connectFolder.setExpand(0);
            LocalDbRepository.updateConnectFolder(connectFolder);
            selectedItem.setExpanded(false);
        });


        //右键新建数据库/模式点击响应
        createDatabaseItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            DatabasePlatform platform = TreeNavigator.resolvePlatform(selectedItem);
            boolean schemaDialog = platform != null && switch (platform.catalogModel()) {
                case SCHEMA -> true;
                case DATABASE_SCHEMA -> selectedItem.getValue() instanceof Database;
                default -> false;
            };
            if (schemaDialog) {
                TreeCreateDialogs.showCreateSchemaDialog(selectedItem);
            } else {
                TreeCreateDialogs.showCreateDatabaseDialog(selectedItem);
            }
        });
        TreeViewUtil.refreshItem.setOnAction(event->{
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            if(selectedItem.isLeaf()){
                if(selectedItem.getValue() instanceof Table||selectedItem.getValue() instanceof SysTable){
                    selectedItem.getValue().setRunning(true);
                    TreeViewUtil.tableService.refreshTableMeta(
                            TreeNavigator.getMetaConnect(selectedItem),
                            TreeNavigator.getCurrentDatabase(selectedItem),
                            selectedItem.getValue().getName(),
                            selectedItem::setValue,
                            () -> selectedItem.getValue().setRunning(false)
                    );
                }
                else if(selectedItem.getValue() instanceof Index){
                    selectedItem.getValue().setRunning(true);
                    TreeViewUtil.indexService.refreshIndexMeta(
                            TreeNavigator.getMetaConnect(selectedItem),
                            TreeNavigator.getCurrentDatabase(selectedItem),
                            selectedItem.getValue().getName(),
                            selectedItem::setValue,
                            () -> selectedItem.getValue().setRunning(false)
                    );
                }
                else if(selectedItem.getValue() instanceof Trigger){
                    selectedItem.getValue().setRunning(true);
                    TreeViewUtil.triggerService.refreshTriggerMeta(
                            TreeNavigator.getMetaConnect(selectedItem),
                            TreeNavigator.getCurrentDatabase(selectedItem),
                            selectedItem.getValue().getName(),
                            selectedItem::setValue,
                            () -> selectedItem.getValue().setRunning(false)
                    );
                }

            }else{
                selectedItem.getChildren().clear();
                selectedItem.setExpanded(false);
                selectedItem.setExpanded(true);
            }
        });

        createTableItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TabpaneUtil.addCustomCreateTableTab(selectedItem);
        });
        //设置默认数据库
        lockSessionItem.setOnAction(event -> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            TabpaneUtil.addCustomLockSessionTab(selectedItem);
        });
        setDefaultDatabaseItem.setOnAction(event-> {
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            ConnectionService.ChangeDefaultDatabaseResult result =
                    TreeViewUtil.connectionService.changeDefaultDatabase(TreeNavigator.getMetaConnect(selectedItem),
                            TreeNavigator.getCurrentDatabase(selectedItem));
            if (result.isDisconnected()) {
                TreeNavigator.connectionDisconnected();
            } else if (result.getErrorCode() != null) {
                AlertUtil.CustomAlert(I18n.t("common.error", "错误"), "[" + result.getErrorCode() + "]" + result.getErrorMessage());
            }
            treeView.refresh();
        });



        //自定义treecell
        treeView.setCellFactory(param -> new CustomTreeCell());

        //右键内容及处理逻辑
        treeView.setOnContextMenuRequested(event -> {
            //已显示时先隐藏再重新弹出：让皮肤的ON_SHOWN处理器重置内部焦点索引，
            //否则子菜单关闭后焦点会被恢复到同一位置的菜单项上，出现无悬停的误高亮
            if (treeview_menu.isShowing()) {
                treeview_menu.hide();
            }
            ObservableList<TreeItem<TreeData>> selectedItems = treeView.getSelectionModel().getSelectedItems();
            if (selectedItems == null || selectedItems.isEmpty()) {
                treeview_menu.hide();
                return;
            }
            TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
            if (TreeMenuCapabilities.isGeneralJdbcMetadataSelection(selectedItems)) {
                treeview_menu.getItems().clear();
                if (selectedItems.size() == 1 && TreeNavigator.canRefreshItem(selectedItem)) {
                    treeview_menu.getItems().add(TreeViewUtil.refreshItem);
                }
                if (TreeMenuCapabilities.canShowGeneralJdbcCopyItem(selectedItems)) {
                    treeview_menu.getItems().add(copyItem);
                }
                if (treeview_menu.getItems().isEmpty()) {
                    treeview_menu.hide();
                } else {
                    moveDeleteItemToEnd(treeview_menu, deleteItem);
                    treeview_menu.show(treeView, event.getScreenX(), event.getScreenY());
                }
                return;
            }
            if (selectedItems.size() > 1 && !TreeNavigator.isMultiConnectionSelection(selectedItems)) {
                TreeItem<TreeData> firstSelected = selectedItems.get(0);
                TreeItem<TreeData> anchorParent = firstSelected == null ? null : firstSelected.getParent();
                Class<?> anchorType = firstSelected == null || firstSelected.getValue() == null
                        ? null
                        : firstSelected.getValue().getClass();
                if (anchorType == Database.class || anchorType == ObjectFolder.class) {
                    treeview_menu.hide();
                    return;
                }
                boolean allDatabaseObjects = true;
                for (TreeItem<TreeData> item : selectedItems) {
                    if (item == null
                            || item.getValue() == null
                            || !TreeNavigator.isDatabaseMenuObject(item.getValue())
                            || item.getParent() != anchorParent
                            || anchorType == null
                            || item.getValue().getClass() != anchorType) {
                        allDatabaseObjects = false;
                        break;
                    }
                }
                if (!allDatabaseObjects) {
                    treeview_menu.hide();
                    return;
                }
            }
            if (selectedItem != null) {
                // Rebuild menu each time and force-close any previous sub menu popup.
                if (ddlMenu.isShowing()) {
                    ddlMenu.hide();
                }
                if (importMenu.isShowing()) {
                    importMenu.hide();
                }
                if (exportDdlMenu.isShowing()) {
                    exportDdlMenu.hide();
                }
                if (exportMenu.isShowing()) {
                    exportMenu.hide();
                }
                if (instanceManagementMenu.isShowing()) {
                    instanceManagementMenu.hide();
                }
                treeview_menu.getItems().clear();
                //设置初始值
                expandFolderItem.setDisable(false);
                foldFolderItem.setDisable(false);
                disconnectItem.setDisable(false);
                reconnectItem.setDisable(false);
                connectItem.setDisable(false);
                moveItem.setDisable(false);
                modifyconnectItem.setDisable(false);
                setDefaultDatabaseItem.setDisable(false);
                TreeViewUtil.connectFolderInfoItem.setDisable(false);
                createDatabaseItem.setDisable(false);
                deleteItem.setDisable(false);
                renameItem.setDisable(false);
                truncateItem.setDisable(false);
                disableItem.setDisable(false);
                enableItem.setDisable(false);
                updateStatisticsItem.setDisable(false);
                sqlHisItem.setDisable(false);
                modifyToRawItem.setDisable(false);
                modifyToStandardItem.setDisable(false);
                tableLoggingItem.setDisable(false);
                tableNologgingItem.setDisable(false);
                createTableItem.setDisable(false);
                importDataItem.setDisable(false);
                generateDataItem.setDisable(false);
                importSqlScriptItem.setDisable(false);
                addUserItem.setDisable(false);
                modifyUserItem.setDisable(false);
                importUsersItem.setDisable(false);
                importDdlAndDataItem.setDisable(false);

                if (TreeNavigator.isMultiConnectionSelection(selectedItems)) {
                    deleteItem.setDisable(false);
                    // 与单个移动一致：只有一个连接分类（没有可移动位置）时禁用移动
                    moveItem.setDisable(treeView.getRoot().getChildren().size() <= 1);
                    treeview_menu.getItems().add(moveItem);
                    treeview_menu.getItems().add(deleteItem);
                    moveDeleteItemToEnd(treeview_menu, deleteItem);
                    treeview_menu.show(treeView, event.getScreenX(), event.getScreenY());
                    return;
                }
                if (TreeNavigator.isMultiTableSelection(selectedItems)) {
                    boolean disableByReadOnly = TreeNavigator.isReadOnlyConnectionSelection(selectedItems);
                    boolean disableTruncateByExternal = false;
                    for (TreeItem<TreeData> item : selectedItems) {
                        if (TreeNavigator.isReadOnlyObject(item)) {
                            disableByReadOnly = true;
                        }
                        if (TreeMenuCapabilities.isTableType(((Table) item.getValue()).getTableTypeCode(), "external")) {
                            disableTruncateByExternal = true;
                        }
                    }
                    updateStatisticsItem.setDisable(disableByReadOnly);
                    truncateItem.setDisable(disableByReadOnly || disableTruncateByExternal);
                    deleteItem.setDisable(disableByReadOnly);
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(updateStatisticsItem);
                    treeview_menu.getItems().add(exportMenu);
                    treeview_menu.getItems().add(ddlMenu);
                    treeview_menu.getItems().add(exportTableDdlDataItem);
                    treeview_menu.getItems().add(truncateItem);
                    treeview_menu.getItems().add(deleteItem);
                    treeview_menu.show(treeView, event.getScreenX(), event.getScreenY());
                    return;
                }
                if (TreeNavigator.isMultiDeleteOnlySelection(selectedItems)) {
                    boolean disableDelete = TreeNavigator.isReadOnlyConnectionSelection(selectedItems);
                    for (TreeItem<TreeData> item : selectedItems) {
                        if (!TreeNavigator.canDeleteItem(item)) {
                            disableDelete = true;
                            break;
                        }
                    }
                    deleteItem.setDisable(disableDelete);
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(deleteItem);
                    // User objects do not have DDL, so do not show an empty/unusable DDL menu.
                    if (!containsUserSelection(selectedItems)) {
                        treeview_menu.getItems().add(ddlMenu);
                    }
                    moveDeleteItemToEnd(treeview_menu, deleteItem);
                    treeview_menu.show(treeView, event.getScreenX(), event.getScreenY());
                    return;
                }
                if (selectedItems.size() > 1) {
                    treeview_menu.getItems().add(copyItem);
                    moveDeleteItemToEnd(treeview_menu, deleteItem);
                    treeview_menu.show(treeView, event.getScreenX(), event.getScreenY());
                    return;
                }

                //如果是只读连接，禁用右键变更
                if(!(selectedItem.getValue() instanceof ConnectFolder)&&!(selectedItem.getValue() instanceof Connect)) {
                    Connect connectcheck = TreeNavigator.getMetaConnect(selectedItem);
                    if (connectcheck.getReadonly() != null && connectcheck.getReadonly()) {
                        deleteItem.setDisable(true);
                        renameItem.setDisable(true);
                        truncateItem.setDisable(true);
                        disableItem.setDisable(true);
                        enableItem.setDisable(true);
                        updateStatisticsItem.setDisable(true);
                        modifyToRawItem.setDisable(true);
                        modifyToStandardItem.setDisable(true);
                        tableLoggingItem.setDisable(true);
                        tableNologgingItem.setDisable(true);
                        createDatabaseItem.setDisable(true);
                        createTableItem.setDisable(true);
                        importDataItem.setDisable(true);
                        generateDataItem.setDisable(true);
                        importSqlScriptItem.setDisable(true);
                        importUsersItem.setDisable(true);
                        addUserItem.setDisable(true);
                        modifyUserItem.setDisable(true);
                        pasteItem.setDisable(true);
                        importDdlAndDataItem.setDisable(true);
                    }
                }
                if(selectedItem.getValue() instanceof Connect&&((Connect) selectedItem.getValue()).getReadonly()){
                    sqlHisItem.setDisable(true);
                }

                //连接分类
                if(selectedItem.getValue() instanceof ConnectFolder){
                    treeview_menu.getItems().add(TreeViewUtil.connectFolderInfoItem);
                    if(selectedItem.getChildren().size()==0){
                        TreeViewUtil.connectFolderInfoItem.setDisable(true);
                    }
                    treeview_menu.getItems().add(createConnectItem);
                    //treeview_menu.getItems().add(addSystemLevel);
                    treeview_menu.getItems().add(disconnectFolder);
                    if (selectedItem.getParent().getChildren().size() <= 1) {
                        deleteItem.setDisable(true);
                    }
                    treeview_menu.getItems().add(expandFolderItem);
                    treeview_menu.getItems().add(foldFolderItem);
                    //根据节点状态设置右键展开和折叠是否disable
                    if (((ConnectFolder)selectedItem.getValue()).getExpand() == 1) {
                        expandFolderItem.setDisable(true);
                        foldFolderItem.setDisable(false);
                    } else {
                        expandFolderItem.setDisable(false);
                        foldFolderItem.setDisable(true);
                    }
                    treeview_menu.getItems().add(renameItem);
                    treeview_menu.getItems().add(deleteItem);
                }
                //连接
                else if(selectedItem.getValue() instanceof Connect){
                    Connect connect =(Connect)selectedItem.getValue();
                    //treeview_menu.getItems().add(createConnectItem);
                    treeview_menu.getItems().add(sqlHisItem);
                    treeview_menu.getItems().add(separator1);
                    //treeview_menu.getItems().add(connectOpenFileItem);
                    treeview_menu.getItems().add(connectItem);
                    treeview_menu.getItems().add(reconnectItem);
                    treeview_menu.getItems().add(disconnectItem);
                    treeview_menu.getItems().add(copyconnectItem);
                    treeview_menu.getItems().add(moveItem);
                    treeview_menu.getItems().add(modifyconnectItem);
                    //treeview_menu.getItems().add(refreshItem);
                    treeview_menu.getItems().add(renameItem);
                    treeview_menu.getItems().add(deleteItem);
                    boolean instanceManagementImplemented =
                            TreeMenuCapabilities.supportsImplementedInstanceManagement(connect);
                    instanceManagementMenu.textProperty().unbind();
                    instanceManagementMenu.setText(instanceManagementImplemented
                            ? I18n.t("metadata.menu.instance_management", "实例管理")
                            : I18n.t("metadata.menu.instance_management.coding", "实例管理(coding...)"));
                    instanceManagementMenu.getItems().clear();
                    boolean instanceManagementEnabled = instanceManagementImplemented
                            && TreeMenuCapabilities.resolvePlatformResolver().admin(connect).supportsAdminFeatures(connect);
                    instanceManagementMenu.setDisable(!instanceManagementEnabled);
                    if (instanceManagementEnabled) {
                        List<MenuItem> adminItems = new ArrayList<>();
                        adminItems.add(TreeViewUtil.connectInfoItem);
                        if (TreeMenuCapabilities.supportsHealthCheck(connect)) adminItems.add(healthCheckItem);
                        if (TreeMenuCapabilities.supportsOnlineLog(connect)) adminItems.add(onlinelogItem);
                        if (TreeMenuCapabilities.supportsSpaceManager(connect)) adminItems.add(spaceManagerItem);
                        if (TreeMenuCapabilities.supportsConfigManagement(connect)) adminItems.add(onconfigItem);
                        if (TreeMenuCapabilities.supportsStartStop(connect)) adminItems.add(instanceStopItem);
                        instanceManagementMenu.getItems().setAll(adminItems);
                    }
                    treeview_menu.getItems().add(separator2);
                    treeview_menu.getItems().add(instanceManagementMenu);



                    try {
                        if (!(connect.getConn()==null || connect.getConn().isClosed())) {
                            modifyconnectItem.setDisable(true);
                            renameItem.setDisable(true);
                            deleteItem.setDisable(true);
                            connectItem.setDisable(true);
                        }else{
                            reconnectItem.setDisable(true);
                            disconnectItem.setDisable(true);
                        }
                    } catch (SQLException e) {
                        AppErrorHandler.handle(e);

                        throw new RuntimeException(e);
                    }

                    if (treeView.getRoot().getChildren().size() <= 1) {
                        moveItem.setDisable(true);
                    }
                }
                //模式文件夹
                else if(selectedItem.getValue() instanceof SchemaFolder){
                    DatabasePlatform schemaFolderPlatform = TreeNavigator.resolvePlatform(selectedItem);
                    if (schemaFolderPlatform == null || schemaFolderPlatform.canCreateSchema()) {
                        createDatabaseItem.textProperty().unbind();
                        createDatabaseItem.textProperty().bind(I18n.bind("metadata.menu.create_schema", "新建模式"));
                        createDatabaseItem.setGraphic(IconFactory.group(IconPaths.METADATA_ADD_USER, 0.5, 0.5));
                        treeview_menu.getItems().add(createDatabaseItem);
                    }
                    if (schemaFolderPlatform == null || schemaFolderPlatform.has(PlatformCapability.SUPPORTS_DATABASE_IMPORT)) {
                        importDdlAndDataItem.textProperty().unbind();
                        importDdlAndDataItem.textProperty().bind(I18n.bind("metadata.menu.import_ddl_schema", "导入模式"));
                        treeview_menu.getItems().add(importDdlAndDataItem);
                    }
                    treeview_menu.getItems().add(TreeViewUtil.refreshItem);
                }
                //数据库对象文件夹
                else if(selectedItem.getValue() instanceof DatabaseFolder){
                    DatabasePlatform dbFolderPlatform = TreeNavigator.resolvePlatform(selectedItem);
                    if (dbFolderPlatform == null || dbFolderPlatform.has(PlatformCapability.CAN_CREATE_DATABASE)) {
                        createDatabaseItem.textProperty().unbind();
                        String menuKey = dbFolderPlatform != null ? dbFolderPlatform.getCreateDatabaseMenuI18nKey() : "metadata.menu.create_database";
                        String menuDefault = dbFolderPlatform != null ? dbFolderPlatform.getCreateDatabaseMenuDefaultText() : "新建数据库";
                        createDatabaseItem.textProperty().bind(I18n.bind(menuKey, menuDefault));
                        createDatabaseItem.setGraphic(IconFactory.group(IconPaths.METADATA_CREATE_DATABASE_ITEM, 0.6, 0.6));
                        treeview_menu.getItems().add(createDatabaseItem);
                    }

                    if (dbFolderPlatform == null || dbFolderPlatform.has(PlatformCapability.SUPPORTS_DATABASE_IMPORT)) {
                        importDdlAndDataItem.textProperty().unbind();
                        importDdlAndDataItem.textProperty().bind(I18n.bind("metadata.menu.import_ddl_data", "导入数据库"));
                        treeview_menu.getItems().add(importDdlAndDataItem);
                    }
                    treeview_menu.getItems().add(TreeViewUtil.refreshItem);
                }
                else if(selectedItem.getValue() instanceof UserFolder) {
                    treeview_menu.getItems().add(addUserItem);
                    treeview_menu.getItems().add(TreeViewUtil.refreshItem);
                    treeview_menu.getItems().add(exportUsersItem);
                    treeview_menu.getItems().add(importUsersItem);
                }
                else if(selectedItem.getValue() instanceof User) {
                    treeview_menu.getItems().add(modifyUserItem);
                    treeview_menu.getItems().add(deleteItem);
                }
                //模式节点
                else if(selectedItem.getValue() instanceof Schema) {
                    DatabasePlatform schemaNodePlatform = TreeNavigator.resolvePlatform(selectedItem);

                    treeview_menu.getItems().add(TreeViewUtil.databaseOpenFileItem);

                    // ---- 统计、拷贝、刷新 ---- //
                    String schemaName = selectedItem.getValue().getName();
                    if (schemaNodePlatform == null || schemaNodePlatform.gatherSchemaSql(schemaName) != null) {
                        treeview_menu.getItems().add(updateStatisticsItem);
                    }
                    treeview_menu.getItems().add(copyItem);
                    // 模式节点：粘贴 = 弹窗显示源对象位置并编辑 DDL，确认后创建对象（源为表时可迁移数据）
                    pasteItem.setDisable(pasteDisabled(selectedItem));
                    treeview_menu.getItems().add(pasteItem);
                    treeview_menu.getItems().add(TreeViewUtil.refreshItem);

                    // ---- 重命名 ---- //
                    if (schemaNodePlatform == null || schemaNodePlatform.has(PlatformCapability.SUPPORTS_RENAME_DATABASE_NODE)) {
                        treeview_menu.getItems().add(renameItem);
                    }

                    // ---- 导入SQL脚本 ---- //
                    if (schemaNodePlatform == null || schemaNodePlatform.has(PlatformCapability.SUPPORTS_SCHEMA_IMPORT_SCRIPT)) {
                        treeview_menu.getItems().add(importSqlScriptItem);
                    }

                    // ---- 导出模式 ---- //
                    boolean exportAllowed = schemaNodePlatform == null || schemaNodePlatform.has(PlatformCapability.SUPPORTS_SCHEMA_EXPORT);
                    if (exportAllowed) {
                        exportDdlAndDataItem.textProperty().unbind();
                        String exportKey = schemaNodePlatform != null
                                ? schemaNodePlatform.getExportDdlDataMenuI18nKey()
                                : "metadata.menu.export_ddl_schema";
                        String exportDefault = schemaNodePlatform != null
                                ? schemaNodePlatform.getExportDdlDataMenuDefaultText()
                                : "导出模式";
                        exportDdlAndDataItem.textProperty().bind(I18n.bind(exportKey, exportDefault));
                        treeview_menu.getItems().add(exportDdlAndDataItem);
                        treeview_menu.getItems().add(exportDdlMenu);
                        treeview_menu.getItems().add(exportSqlScriptItem);
                    }

                    // ---- 删除（置于菜单末尾） ---- //
                    if (schemaNodePlatform == null || schemaNodePlatform.has(PlatformCapability.CAN_DROP_DATABASE)) {
                        treeview_menu.getItems().add(deleteItem);
                    }
                }
                //数据库节点
                else if(selectedItem.getValue() instanceof Database) {
                    DatabasePlatform dbNodePlatform = TreeNavigator.resolvePlatform(selectedItem);

                    treeview_menu.getItems().add(TreeViewUtil.databaseOpenFileItem);

                    // ---- 库节点专有：设为默认库 ---- //
                    if (dbNodePlatform == null || dbNodePlatform.has(PlatformCapability.SUPPORTS_SET_DEFAULT_DATABASE)) {
                        treeview_menu.getItems().add(setDefaultDatabaseItem);
                    }
                    // 三层模型：库节点下可新建模式
                    if (dbNodePlatform != null
                            && dbNodePlatform.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA) {
                        createDatabaseItem.textProperty().unbind();
                        createDatabaseItem.textProperty().bind(I18n.bind("metadata.menu.create_schema", "新建模式"));
                        createDatabaseItem.setGraphic(IconFactory.group(IconPaths.METADATA_ADD_USER, 0.55, 0.55));
                        treeview_menu.getItems().add(createDatabaseItem);
                    }

                    // ---- 统计、拷贝、刷新 ---- //
                    String catalogName = selectedItem.getValue().getName();
                    if (dbNodePlatform == null || dbNodePlatform.gatherSchemaSql(catalogName) != null) {
                        treeview_menu.getItems().add(updateStatisticsItem);
                    }
                    treeview_menu.getItems().add(copyItem);
                    // 库节点（两层模型，库下无模式）：粘贴 = 弹窗显示源对象位置并编辑 DDL，确认后创建对象（源为表时可迁移数据）
                    if (dbNodePlatform == null
                            || dbNodePlatform.catalogModel() == DatabasePlatform.CatalogModel.DATABASE) {
                        pasteItem.setDisable(pasteDisabled(selectedItem));
                        treeview_menu.getItems().add(pasteItem);
                    }
                    treeview_menu.getItems().add(TreeViewUtil.refreshItem);

                    // ---- 重命名 ---- //
                    if (dbNodePlatform == null || dbNodePlatform.has(PlatformCapability.SUPPORTS_RENAME_DATABASE_NODE)) {
                        treeview_menu.getItems().add(renameItem);
                    }

                    // ---- 导入SQL脚本（导入模式前） ---- //
                    boolean databaseSchemaModel = dbNodePlatform != null
                            && dbNodePlatform.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA;
                    if (!databaseSchemaModel || dbNodePlatform.has(PlatformCapability.SUPPORTS_DATABASE_IMPORT_SCRIPT)) {
                        treeview_menu.getItems().add(importSqlScriptItem);
                    }

                    // 三层模型：导入模式（倒数第三，导出数据库前面）
                    if (dbNodePlatform != null
                            && dbNodePlatform.catalogModel() == DatabasePlatform.CatalogModel.DATABASE_SCHEMA) {
                        importDdlAndDataItem.textProperty().unbind();
                        importDdlAndDataItem.textProperty().bind(I18n.bind("metadata.menu.import_ddl_schema", "导入模式"));
                        treeview_menu.getItems().add(importDdlAndDataItem);
                    }

                    // ---- 导出数据库 ---- //
                    boolean exportAllowed = dbNodePlatform == null || dbNodePlatform.has(PlatformCapability.SUPPORTS_DATABASE_EXPORT);
                    if (exportAllowed) {
                        exportDdlAndDataItem.textProperty().unbind();
                        exportDdlAndDataItem.textProperty().bind(I18n.bind("metadata.menu.export_ddl_data", "导出数据库"));
                        treeview_menu.getItems().add(exportDdlAndDataItem);
                        treeview_menu.getItems().add(exportDdlMenu);
                        if (DatabaseSqlScriptExportHandler.showOnDatabaseNode(dbNodePlatform)) {
                            treeview_menu.getItems().add(exportSqlScriptItem);
                        }
                    }

                    // ---- 删除（置于菜单末尾） ---- //
                    if (dbNodePlatform == null || dbNodePlatform.has(PlatformCapability.CAN_DROP_DATABASE)) {
                        treeview_menu.getItems().add(deleteItem);
                    }
                }
                //对象文件夹
                else if(selectedItem.getValue() instanceof ObjectFolder) {
                    TreeDataLoader.ObjectFolderKind objectFolderKind = TreeDataLoader.getObjectFolderKind(selectedItem);
                    if (objectFolderKind == TreeDataLoader.ObjectFolderKind.TABLES){
                        treeview_menu.getItems().add(createTableItem);
                        DatabasePlatform menuPlatform = TreeNavigator.resolvePlatform(selectedItem);
                        if (menuPlatform == null || menuPlatform.gatherTableFolderSql(null) != null) {
                            treeview_menu.getItems().add(updateStatisticsItem);
                        }

                    }else if(objectFolderKind == TreeDataLoader.ObjectFolderKind.PROCEDURES) {
                        DatabasePlatform menuPlatform = TreeNavigator.resolvePlatform(selectedItem);
                        if (menuPlatform == null || menuPlatform.gatherProcedureFolderSql(null) != null) {
                            treeview_menu.getItems().add(updateStatisticsItem);
                        }
                    }
                    treeview_menu.getItems().add(TreeViewUtil.refreshItem);

                }
                //系统表
                else if(selectedItem.getValue() instanceof SysTable) {
                    if(!TreeMenuCapabilities.isTableType(((SysTable)selectedItem.getValue()).getTableTypeCode(), "view")){
                        treeview_menu.getItems().add(updateStatisticsItem);
                        treeview_menu.getItems().add(copyItem);
                        treeview_menu.getItems().add(TreeViewUtil.refreshItem);
                    }
                }
                //表
                else if(selectedItem.getValue() instanceof Table) {
                    DatabasePlatform tablePlatform = TreeNavigator.resolvePlatform(selectedItem);
                    boolean canModifyTableType = tablePlatform == null || tablePlatform.has(PlatformCapability.SUPPORTS_TABLE_TYPE_MODIFICATION);
                    boolean canToggleLogging = tablePlatform != null && tablePlatform.has(PlatformCapability.SUPPORTS_TABLE_LOGGING_TOGGLE);
                    boolean canShowLockSession = TreeMenuCapabilities.supportsLockSession(TreeNavigator.getMetaConnect(selectedItem));
                    if(!TreeMenuCapabilities.isTableType(((Table)selectedItem.getValue()).getTableTypeCode(), "external")){
                        treeview_menu.getItems().add(updateStatisticsItem);
                        if (canModifyTableType) {
                            treeview_menu.getItems().add(modifyToRawItem);
                            treeview_menu.getItems().add(modifyToStandardItem);
                        }
                        if (canToggleLogging) {
                            treeview_menu.getItems().add(tableLoggingItem);
                            treeview_menu.getItems().add(tableNologgingItem);
                        }
                    }
                    if (canShowLockSession) {
                        treeview_menu.getItems().add(lockSessionItem);
                    }
                    if (canModifyTableType) {
                        if(TreeMenuCapabilities.isTableType(((Table)selectedItem.getValue()).getTableTypeCode(), "raw")){
                            modifyToRawItem.setDisable(true);
                        }else{
                            modifyToStandardItem.setDisable(true);
                        }
                    }
                    if (canToggleLogging) {
                        if (TreeMenuCapabilities.isTableType(((Table) selectedItem.getValue()).getTableTypeCode(), "nologging")) {
                            tableNologgingItem.setDisable(true);
                        } else {
                            tableLoggingItem.setDisable(true);
                        }
                    }
                    if(TreeMenuCapabilities.isTableType(((Table)selectedItem.getValue()).getTableTypeCode(), "external")){
                        importDataItem.setDisable(true);
                        generateDataItem.setDisable(true);
                    }
                    treeview_menu.getItems().add(copyItem);
                    // 表节点：粘贴 = 把复制的表数据后台追加到该表（仅复制的源对象为表时可用）
                    pasteItem.setDisable(pasteDisabled(selectedItem));
                    treeview_menu.getItems().add(pasteItem);
                    treeview_menu.getItems().add(TreeViewUtil.refreshItem);
                    treeview_menu.getItems().add(renameItem);
                    treeview_menu.getItems().add(generateDataItem);
                    treeview_menu.getItems().add(addToCompareItem);
                    treeview_menu.getItems().add(importDataItem);
                    treeview_menu.getItems().add(exportMenu);
                    treeview_menu.getItems().add(ddlMenu);
                    treeview_menu.getItems().add(exportTableDdlDataItem);
                    if(!TreeMenuCapabilities.isTableType(((Table)selectedItem.getValue()).getTableTypeCode(), "external")){
                        treeview_menu.getItems().add(truncateItem);
                    }
                    treeview_menu.getItems().add(deleteItem);

                }
                //视图
                else if(selectedItem.getValue() instanceof View) {
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(deleteItem);
                    treeview_menu.getItems().add(ddlMenu);
                }
                //索引
                else if(selectedItem.getValue() instanceof Index) {
                    DatabasePlatform indexPlatform = TreeNavigator.resolvePlatform(selectedItem);
                    boolean canToggleIndex = indexPlatform != null && indexPlatform.supportsToggleIndex();
                    if (canToggleIndex) {
                        treeview_menu.getItems().add(enableItem);
                        treeview_menu.getItems().add(disableItem);
                    }
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(TreeViewUtil.refreshItem);
                    treeview_menu.getItems().add(renameItem);
                    treeview_menu.getItems().add(deleteItem);
                    treeview_menu.getItems().add(ddlMenu);
                    if (canToggleIndex) {
                        if(((Index)selectedItem.getValue()).getIsdisabled()) {
                            disableItem.setDisable(true);
                        }else{
                            enableItem.setDisable(true);
                        }
                    }
                    if(selectedItem.getValue().getName().charAt(0)==' '){
                        if (canToggleIndex) {
                            enableItem.setDisable(true);
                            disableItem.setDisable(true);
                        }
                        renameItem.setDisable(true);
                        deleteItem.setDisable(true);
                    }
                }
                //序列
                else if(selectedItem.getValue() instanceof Sequence) {
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(renameItem);
                    treeview_menu.getItems().add(deleteItem);
                    treeview_menu.getItems().add(ddlMenu);
                }
                else if(selectedItem.getValue() instanceof Type) {
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(deleteItem);
                    treeview_menu.getItems().add(ddlMenu);
                }
                else if(selectedItem.getValue() instanceof Queue) {
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(deleteItem);
                    treeview_menu.getItems().add(ddlMenu);
                }
                else if(selectedItem.getValue() instanceof SchedulerJob) {
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(ddlMenu);
                    treeview_menu.getItems().add(deleteItem);
                }
                else if(selectedItem.getValue() instanceof RecycleBinObject) {
                    treeview_menu.getItems().add(copyItem);
                }
                //同义词
                else if(selectedItem.getValue() instanceof Synonym) {
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(deleteItem);
                    treeview_menu.getItems().add(ddlMenu);
                }
                //触发器
                else if(selectedItem.getValue() instanceof Trigger) {
                    DatabasePlatform triggerPlatform = TreeNavigator.resolvePlatform(selectedItem);
                    boolean canToggleTrigger = triggerPlatform == null || triggerPlatform.supportsToggleTrigger();
                    if (canToggleTrigger) {
                        treeview_menu.getItems().add(enableItem);
                        treeview_menu.getItems().add(disableItem);
                    }
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(TreeViewUtil.refreshItem);
                    treeview_menu.getItems().add(deleteItem);
                    treeview_menu.getItems().add(ddlMenu);
                    if (canToggleTrigger) {
                        if(((Trigger)selectedItem.getValue()).isIsdisabled()) {
                            disableItem.setDisable(true);
                        }else{
                            enableItem.setDisable(true);
                        }
                    }
                }
                //函数
                else if(selectedItem.getValue() instanceof Function) {
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(deleteItem);
                    treeview_menu.getItems().add(ddlMenu);
                }
                //存储过程
                else if(selectedItem.getValue() instanceof Procedure) {
                    DatabasePlatform procPlatform = TreeNavigator.resolvePlatform(selectedItem);
                    if (procPlatform == null || procPlatform.gatherProcedureSql(null, null) != null) {
                        treeview_menu.getItems().add(updateStatisticsItem);
                    }
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(deleteItem);
                    treeview_menu.getItems().add(ddlMenu);
                }
                //包
                else if(selectedItem.getValue() instanceof DBPackage) {
                    //treeview_menu.getItems().add(packageDDLItem);
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(TreeViewUtil.refreshItem);
                    treeview_menu.getItems().add(deleteItem);
                    treeview_menu.getItems().add(ddlMenu);
                }
                else if(selectedItem.getValue() instanceof PackageFunction||selectedItem.getValue() instanceof PackageProcedure) {
                    treeview_menu.getItems().add(copyItem);
                    treeview_menu.getItems().add(ddlMenu);

                }

                // 树中右键框显示
                if (!(selectedItem.getValue() instanceof Connect)) {
                    moveDeleteItemToEnd(treeview_menu, deleteItem);
                }
                treeview_menu.show(treeView, event.getScreenX(), event.getScreenY());
            }
        });
    }

    /** 批量移动多个连接：仅改变每个连接的 parentId 并持久化，树节点从原分类移除后挂到目标分类 */
    private static void moveConnections(TreeView<TreeData> treeView, List<TreeItem<TreeData>> selectedItems) {
        // 参考单个移动：若所有选中连接都在同一个分类下，候选列表排除该分类
        TreeItem<TreeData> commonParent = selectedItems.get(0).getParent();
        for (TreeItem<TreeData> item : selectedItems) {
            if (item.getParent() != commonParent) {
                commonParent = null;
                break;
            }
        }
        HBox hbox = new HBox();
        hbox.getChildren().add(new Label(I18n.t("metadata.dialog.move_connection.target", "请选择移动到  ")));
        hbox.setAlignment(Pos.CENTER_LEFT);
        ChoiceBox<TreeData> choiceBox = new ChoiceBox<>();
        List<TreeData> list = new ArrayList<>();
        for (TreeItem<TreeData> treeItem : treeView.getRoot().getChildren()) {
            if (commonParent == null || treeItem != commonParent) {
                list.add(treeItem.getValue());
            }
        }
        if (list.isEmpty()) {
            return;
        }
        choiceBox.setItems(FXCollections.observableArrayList(list));
        choiceBox.getSelectionModel().select(0);
        hbox.getChildren().add(choiceBox);

        ButtonType buttonTypeOk = new ButtonType(I18n.t("common.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType buttonTypeCancel = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("metadata.dialog.move_connection.title", "移动数据库连接"),
                hbox,
                430,
                180,
                buttonTypeOk,
                buttonTypeCancel
        );
        choiceBox.requestFocus();
        choiceBox.setPrefWidth(150);

        ButtonType result = dialog.showAndWait();
        if (result == buttonTypeOk) {
            ConnectFolder target = (ConnectFolder) choiceBox.getSelectionModel().getSelectedItem();
            for (TreeItem<TreeData> item : selectedItems) {
                Connect connect = (Connect) item.getValue();
                connect.setParentId(target.getId());
                item.setValue(connect);
                LocalDbRepository.updateConnect(connect);
                if (item.getParent() != null) {
                    item.getParent().getChildren().remove(item);
                }
                TreeNavigator.treeViewMoveConnectItem(treeView, item);
            }
        }
    }

    private static void moveDeleteItemToEnd(ContextMenu menu, MenuItem deleteItem) {
        ObservableList<MenuItem> items = menu.getItems();
        if (!items.remove(deleteItem)) {
            return;
        }
        while (!items.isEmpty() && items.get(items.size() - 1) instanceof SeparatorMenuItem) {
            items.remove(items.size() - 1);
        }
        items.add(deleteItem);
    }

    private static boolean containsUserSelection(List<TreeItem<TreeData>> selectedItems) {
        if (selectedItems == null) {
            return false;
        }
        for (TreeItem<TreeData> item : selectedItems) {
            if (item != null && item.getValue() instanceof User) {
                return true;
            }
        }
        return false;
    }

    /** 粘贴菜单禁用条件：没有复制的对象记录、表节点上粘贴非表对象（表节点仅支持表数据追加），或目标连接为只读（粘贴要写入目标库）。 */
    private static boolean pasteDisabled(TreeItem<TreeData> item) {
        Connect pasteTarget = TreeNavigator.getMetaConnect(item);
        return !TableCopyPasteHandler.hasCopied()
                || (item.getValue() instanceof Table && !TableCopyPasteHandler.isCopiedTable())
                || (pasteTarget != null && Boolean.TRUE.equals(pasteTarget.getReadonly()));
    }
}
