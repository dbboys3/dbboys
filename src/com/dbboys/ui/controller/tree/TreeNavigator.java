package com.dbboys.ui.controller.tree;

import com.dbboys.core.PlatformCapability;import com.dbboys.ui.treemodel.*;

import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.app.AppContext;
import com.dbboys.app.AppState;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.ui.controller.CreateConnectController;
import com.dbboys.ui.component.*;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.core.MetaObjectService;
import com.dbboys.infra.util.*;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.dialog.CustomWindowFrameUtil;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.model.*;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.fxml.FXMLLoader;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.SQLException;
import java.util.List;
import java.util.ResourceBundle;


public class TreeNavigator {
    private static final Logger log = LogManager.getLogger(TreeNavigator.class);

    /**
     * 对象操作（DROP/RENAME/TRUNCATE 等 DDL）中的对象名限定。
     * 无会话级模式切换的方言（SQL Server）必须显式带上模式名，
     * 否则语句会落到登录默认模式（dbo）；其余方言原样返回。
     */
    public static String qualifyObjectNameForDdl(TreeItem<TreeData> item, String objectName) {
        if (item == null || objectName == null || objectName.isBlank() || objectName.contains(".")) {
            return objectName;
        }
        try {
            DatabasePlatform platform = resolvePlatform(item);
            if (platform == null || !platform.has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA)) {
                return objectName;
            }
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return objectName;
        }
        CatalogNode node = getCurrentDatabase(item);
        if (!(node instanceof Schema)) {
            return objectName;
        }
        String schema = node.getName() == null ? "" : node.getName().trim();
        return schema.isEmpty() ? objectName : schema + "." + objectName.trim();
    }

    public static void connectionDisconnected(){
        TreeView<TreeData> treeView = AppState.getDatabaseMetaTreeView();
        if (treeView == null || treeView.getSelectionModel() == null) {
            return;
        }
        TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
        if (selectedItem == null) {
            return;
        }
        connectionDisconnected(selectedItem);
    }

    /**
     * ??????????????????????????????
     * <p>
     * ??????????????????????????????????
     * ????????????
     *
     * @param treeItem ????????????????????? Connect ???
     */
    public static void connectionDisconnected(TreeItem<TreeData> treeItem){
        if (treeItem == null) {
            return;
        }
        TreeItem<TreeData> connTreeItem = getMetaConnTreeItem(treeItem);
        if (connTreeItem == null || !(connTreeItem.getValue() instanceof Connect connect)) {
            return;
        }
        try {
            if (connect.getConn() != null) {
                connect.getConn().close();
            }
        } catch (SQLException e) {
            log.warn("Close disconnected metadata connection failed.", e);
        } finally {
            connect.setConn(null);
        }

        Platform.runLater(() -> {
            if (AlertUtil.CustomAlertConfirm(
                    I18n.t("common.error", "??"),
                    I18n.t("metadata.alert.connection_lost", "??????????????????"))) {
                connTreeItem.getChildren().clear();
                connTreeItem.setExpanded(false);
                connTreeItem.setExpanded(true);
            } else {
                connTreeItem.setExpanded(false);
                connTreeItem.getChildren().clear();
            }
        });
    }

    public static TreeItem<TreeData> getMetaConnTreeItem(TreeItem<TreeData> treeItem){
        // 沿父链向上找连接节点：兼容两层（库-表）与三层（库-模式-表）及更深的包节点树形，
        // 不再按固定层数取父级（三层模型下会错位到 DatabaseFolder 导致 ClassCastException）
        TreeItem<TreeData> current = treeItem;
        while (current != null && !(current.getValue() instanceof Connect)) {
            current = current.getParent();
        }
        return current;
    }

    public static Connect getMetaConnect(TreeItem<TreeData> treeItem){
        return (Connect)getMetaConnTreeItem(treeItem).getValue();
    }


    public static CatalogNode getCurrentDatabase(TreeItem<TreeData> treeItem){
        TreeItem<TreeData> retrunTreeItem=treeItem;
        if(retrunTreeItem.getValue() instanceof CatalogNode){
            return  (CatalogNode) retrunTreeItem.getValue();
        }else if(retrunTreeItem.getValue() instanceof ObjectFolder){
            return  (CatalogNode) retrunTreeItem.getParent().getValue();
        }else if(retrunTreeItem.getValue() instanceof UserFolder||retrunTreeItem.getValue() instanceof User){
            Connect connect = getMetaConnect(treeItem);
            String databaseName = "sysuser";
            try {
                DatabasePlatform platform = resolvePlatformResolver().requirePlatform(connect);
                String platformDatabase = platform.getUserMetadataDatabaseName(connect);
                if (platformDatabase != null && !platformDatabase.isBlank()) {
                    databaseName = platformDatabase.trim();
                }
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            Database db=new Database(databaseName);
            if ("sysuser".equalsIgnoreCase(databaseName)) {
                db.setDbLocale("en_US.819");
            }
            return db;
        }else if(
                retrunTreeItem.getValue() instanceof SysTable||
                        retrunTreeItem.getValue() instanceof Table||
                        retrunTreeItem.getValue() instanceof View||
                        retrunTreeItem.getValue() instanceof Index||
                        retrunTreeItem.getValue() instanceof Sequence||
                        retrunTreeItem.getValue() instanceof Synonym||
                        retrunTreeItem.getValue() instanceof Trigger||
                        retrunTreeItem.getValue() instanceof Function||
                        retrunTreeItem.getValue() instanceof Procedure||
                        retrunTreeItem.getValue() instanceof DBPackage||
                        retrunTreeItem.getValue() instanceof Type||
                        retrunTreeItem.getValue() instanceof Queue||
                        retrunTreeItem.getValue() instanceof SchedulerJob||
                        retrunTreeItem.getValue() instanceof RecycleBinObject
        ){
            return  (CatalogNode) retrunTreeItem.getParent().getParent().getValue();
        }else if(
                retrunTreeItem.getValue() instanceof PackageFunction|| retrunTreeItem.getValue() instanceof PackageProcedure
        ){
            return  (CatalogNode) retrunTreeItem.getParent().getParent().getParent().getValue();
        }
        return  (CatalogNode) retrunTreeItem.getValue();

    }

    public static void disconnectItem(TreeItem<TreeData> selectedItem) {
        Connect connect =(Connect)selectedItem.getValue();
        if (connect != null) {
            com.dbboys.ui.component.completion.provider.SchemaObjectsCache.evict(connect.getId());
        }
        try {
            //关闭主连接
            if(connect.getConn()!=null&&!connect.getConn().isClosed()) {
                connect.getConn().close();
                for(Tab tab :AppState.getSqlTabPane().getTabs()){
                    if(tab instanceof CustomSqlTab) {
                        if (selectedItem.getValue().getName().equals(((CustomSqlTab) tab).sqlTabController.sqlConnect.getName())) {
                            ((CustomSqlTab) tab).sqlTabController.closeConn();
                        }
                    }

                }
            }
            CustomInstanceTab needToRemove=null;
            for(Tab tab :AppState.getSqlTabPane().getTabs()) {
                if (tab instanceof CustomInstanceTab) {
                    if (("[instance check]"+selectedItem.getValue().getName()).equals( ((CustomInstanceTab) tab).getTitle())) {
                        needToRemove=(CustomInstanceTab)tab;
                    }
                }
            }
            if(needToRemove!=null)AppState.getSqlTabPane().getTabs().remove(needToRemove);
        } catch (SQLException e) {
            AppErrorHandler.handle(e);
            //new CustomAlert("错误",e.toString());
        }
        selectedItem.setExpanded(false);
        if(selectedItem.getChildren().size()>0) {
            selectedItem.getChildren().clear();
        }



    }


    public static void disconnectFolder(TreeItem<TreeData> selectedItem) {
        for (TreeItem<TreeData> t : selectedItem.getChildren()) {
            disconnectItem(t);
        }
    }

    public static void reconnectItem(TreeItem<TreeData> selectedItem) {
        TreeItem<TreeData> connTreeItem = getMetaConnTreeItem(selectedItem);
        disconnectItem(connTreeItem);
        connTreeItem.setExpanded(true);
    }

    public static void treeViewMoveConnectItem(TreeView<TreeData> treeView, TreeItem<TreeData> treeItem) {
        for (TreeItem<TreeData> ti : treeView.getRoot().getChildren()) {
            if (((ConnectFolder)ti.getValue()).getId() == ((Connect)treeItem.getValue()).getParentId()) {
                ti.getChildren().add(treeItem);
            }
        }
        treeView.getSelectionModel().clearSelection();
        treeView.getSelectionModel().select(treeItem);
        TreeViewBuilder.reorderTreeview(treeView, treeItem);
    }

    public static void searchTree(TreeView<TreeData> treeView, String searchText, Button nextButton) {
        nextButton.setOnAction(e -> findNext(treeView));
        nextButton.setDisable(true);
        //String searchText = searchField.getText().trim();
        if (searchText.isEmpty()) {
            return;
        }

        // 清空之前的搜索结果
        TreeViewUtil.searchResults.clear();
        TreeViewUtil.currentIndex = -1;

        // 执行搜索
        TreeItem<TreeData> root = treeView.getRoot();
        if (root != null) {
            traverseNode(root, searchText);
        }

        // 处理搜索结果
        if (TreeViewUtil.searchResults.isEmpty()) {
            NotificationUtil.showMainNotification(
                    I18n.t("metadata.search.no_match", "未搜索到匹配项，请确保需查找的对象已加载！"));
        } else {
            findNext(treeView);
            // 更新按钮状态
            if(TreeViewUtil.searchResults.size()>1){
                nextButton.setDisable(false);
            }
        }
    }

    public static void findNext(TreeView<TreeData> treeView) {
        if (TreeViewUtil.searchResults.isEmpty()) {
            return;
        }

        // 更新当前索引
        TreeViewUtil.currentIndex = (TreeViewUtil.currentIndex + 1) % TreeViewUtil.searchResults.size();

        // 获取当前匹配项
        TreeItem<TreeData> currentItem = TreeViewUtil.searchResults.get(TreeViewUtil.currentIndex);

        // 滚动到并选中当前项
        treeView.getSelectionModel().clearSelection();
        treeView.getSelectionModel().select(currentItem);
        treeView.scrollTo(treeView.getRow(currentItem));

        // 如果是最后一个，提示用户下一次将从头开始
        if (TreeViewUtil.currentIndex == TreeViewUtil.searchResults.size() - 1) {
            if(TreeViewUtil.currentIndex==0){
                NotificationUtil.showMainNotification(
                        I18n.t("metadata.search.only_one", "仅匹配当前一个！"));
            }else{
                NotificationUtil.showMainNotification(
                        I18n.t("metadata.search.wrap", "搜索已到最后，下一个从头开始搜索！"));
            }
        }
    }

    public static void traverseNode(TreeItem<TreeData> node, String searchText) {

        // rootitem 未设置值时可能为 null。使用 Locale.ROOT 避免不同系统区域对
        // I/i 等字符的大小写转换产生不同结果。
        String normalizedSearch = searchText == null
                ? "" : searchText.toLowerCase(java.util.Locale.ROOT);
        if (node.getValue() != null && node.getValue().getName() != null
                && node.getValue().getName()
                        .toLowerCase(java.util.Locale.ROOT)
                        .contains(normalizedSearch)) {
            TreeViewUtil.searchResults.add(node);
        }
        // 如果节点未展开，则不继续遍历其子节点
        if (!node.isExpanded()) {
            if(node.getChildren().size()>0){
                //node.setExpanded(true);
            }else{
                return;
            }
        }

        // 如果是叶子节点，检查其值

        // 不是叶子节点，则递归遍历所有子节点

        for (TreeItem<TreeData> child : node.getChildren()) {
            traverseNode(child, searchText);
        }

    }

    //弹出创建连接对话框（使用 CustomWindowFrameUtil 框架）
    public static void showCreateConnectDialog(TreeData treeDataParam, Boolean isCopy) {
        try {
            ResourceBundle bundle = ResourceBundle.getBundle("i18n.messages", I18n.getLocale());
            FXMLLoader loader = new FXMLLoader(CreateConnectController.class.getResource("/fxml/CreateConnect.fxml"), bundle);
            loader.setControllerFactory(clazz -> {
                if (clazz == CreateConnectController.class) {
                    return new CreateConnectController(AppContext.get(com.dbboys.core.ConnectionService.class));
                }
                try {
                    return clazz.getDeclaredConstructor().newInstance();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            DialogPane dialogPane = loader.load();
            CreateConnectController controller = loader.getController();

            Stage stage = new Stage();

            dialogPane.setHeader(null);
            // 不在入 Scene 前调用 prefHeight（无样式表/皮肤时会返回错误值）；
            // 不锁 maxSize，用固定首选宽高经 fitToScreen 按当前屏幕收敛，保证内容完整显示
            dialogPane.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
            CustomWindowFrameUtil.PopupSize popupSize = CustomWindowFrameUtil.fitToScreen(
                    520, 396, 480, 320, AppState.getWindow());
            dialogPane.setMinSize(
                    Math.min(480, popupSize.minWidth()),
                    Math.max(200, popupSize.minHeight() - 32));
            dialogPane.setPrefSize(
                    popupSize.width(),
                    Math.max(200, popupSize.height() - 32));

            SimpleStringProperty titleProp = new SimpleStringProperty(I18n.t("createconnect.dialog.title"));
            CustomWindowFrameUtil.Frame frame = CustomWindowFrameUtil.createModalPopup(
                    stage,
                    titleProp,
                    dialogPane,
                    popupSize.width(),
                    popupSize.height(),
                    false
            );
            stage.setResizable(false);

            controller.init(treeDataParam, isCopy, stage);
            stage.sizeToScene();
            frame.closeButton.setOnAction(e -> stage.close());

            TextField connectNameTextField = (TextField) loader.getNamespace().get("connectNameTextField");
            stage.setOnShown(event -> {
                connectNameTextField.requestFocus();
                javafx.stage.Window owner = AppState.getWindow();
                double ownerX = owner != null ? owner.getX() : 0;
                double ownerY = owner != null ? owner.getY() : 0;
                double ownerW = owner != null && owner.getWidth() > 0 ? owner.getWidth() : stage.getWidth();
                double ownerH = owner != null && owner.getHeight() > 0 ? owner.getHeight() : stage.getHeight();
                stage.setX(ownerX + (ownerW - stage.getWidth()) / 2);
                stage.setY(ownerY + (ownerH - stage.getHeight()) / 2);
            });

            stage.showAndWait();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static boolean canCopyItem(TreeItem<TreeData> selectedItem) {
        TreeData treeData = selectedItem.getValue();
        return selectedItem.isLeaf() || treeData instanceof DBPackage || treeData instanceof CatalogNode;
    }

    public static boolean canRefreshItem(TreeItem<TreeData> selectedItem) {
        TreeData treeData = selectedItem.getValue();
        if (treeData instanceof DatabaseFolder || treeData instanceof SchemaFolder || treeData instanceof UserFolder || treeData instanceof CatalogNode || treeData instanceof ObjectFolder || treeData instanceof Table || treeData instanceof Index || treeData instanceof Trigger || treeData instanceof DBPackage) {
            return true;
        }
        if (treeData instanceof SysTable) {
            return !"view".equals(((SysTable) treeData).getTableTypeCode());
        }
        return false;
    }

    public static boolean canRenameItem(TreeItem<TreeData> selectedItem) {
        TreeData treeData = selectedItem.getValue();
        if (!(treeData instanceof ConnectFolder
                || treeData instanceof Connect
                || treeData instanceof CatalogNode
                || treeData instanceof Table
                || treeData instanceof Index
                || treeData instanceof Sequence)) {
            return false;
        }
        if (treeData instanceof ConnectFolder) {
            return selectedItem.getParent() != null && selectedItem.getParent().getChildren().size() > 1;
        }
        if (treeData instanceof Connect) {
            try {
                Connect connect = (Connect) treeData;
                return connect.getConn() == null || connect.getConn().isClosed();
            } catch (SQLException e) {
                AppErrorHandler.handle(e);
                return false;
            }
        }
        if (isReadOnlyObject(selectedItem)) {
            return false;
        }
        
        if (treeData instanceof Index && !treeData.getName().isEmpty() && treeData.getName().charAt(0) == ' ') {
            return false;
        }
        return true;
    }

    public static boolean canDeleteItem(TreeItem<TreeData> selectedItem) {
        TreeData treeData = selectedItem.getValue();
        if (!(treeData instanceof ConnectFolder
                || treeData instanceof Connect
                || treeData instanceof CatalogNode
                || treeData instanceof Table
                || treeData instanceof View
                || treeData instanceof Index
                || treeData instanceof Sequence
                || treeData instanceof Synonym
                || treeData instanceof Trigger
                || treeData instanceof Function
                || treeData instanceof Procedure
                || treeData instanceof DBPackage
                || treeData instanceof Type
                || treeData instanceof SchedulerJob
                || treeData instanceof Queue
                || treeData instanceof User)) {
            return false;
        }
        if (treeData instanceof ConnectFolder) {
            return selectedItem.getParent() != null && selectedItem.getParent().getChildren().size() > 1;
        }
        if (treeData instanceof Connect) {
            try {
                Connect connect = (Connect) treeData;
                return connect.getConn() == null || connect.getConn().isClosed();
            } catch (SQLException e) {
                AppErrorHandler.handle(e);
                return false;
            }
        }
        if (isReadOnlyObject(selectedItem)) {
            return false;
        }
        if (treeData instanceof CatalogNode) {
            DatabasePlatform platform = resolvePlatform(selectedItem);
            if (platform != null && !platform.has(PlatformCapability.CAN_DROP_DATABASE)) {
                return false;
            }
        }
        if (treeData instanceof Index && !treeData.getName().isEmpty() && treeData.getName().charAt(0) == ' ') {
            return false;
        }
        return true;
    }

    public static boolean isReadOnlyObject(TreeItem<TreeData> selectedItem) {
        TreeData treeData = selectedItem.getValue();
        if (treeData instanceof ConnectFolder || treeData instanceof Connect) {
            return false;
        }
        Connect connect = getMetaConnect(selectedItem);
        return connect.getReadonly() != null && connect.getReadonly();
    }

    public static boolean isDatabaseMenuObject(TreeData treeData) {
        return treeData instanceof DatabaseFolder
                || treeData instanceof SchemaFolder
                || treeData instanceof UserFolder
                || treeData instanceof User
                || treeData instanceof CatalogNode
                || treeData instanceof ObjectFolder
                || treeData instanceof SysTable
                || treeData instanceof Table
                || treeData instanceof View
                || treeData instanceof Index
                || treeData instanceof Sequence
                || treeData instanceof Synonym
                || treeData instanceof Trigger
                || treeData instanceof Function
                || treeData instanceof Procedure
                || treeData instanceof DBPackage
                || treeData instanceof Type
                || treeData instanceof Queue
                || treeData instanceof SchedulerJob
                || treeData instanceof RecycleBinObject
                || treeData instanceof PackageFunction
                || treeData instanceof PackageProcedure;
    }

    public static boolean isMultiTableSelection(List<TreeItem<TreeData>> selectedItems) {
        if (selectedItems == null || selectedItems.size() <= 1) {
            return false;
        }
        for (TreeItem<TreeData> item : selectedItems) {
            if (item == null || !(item.getValue() instanceof Table)) {
                return false;
            }
        }
        return true;
    }

    public static boolean isMultiDeleteOnlySelection(List<TreeItem<TreeData>> selectedItems) {
        if (selectedItems == null || selectedItems.size() <= 1 || isMultiTableSelection(selectedItems)) {
            return false;
        }
        for (TreeItem<TreeData> item : selectedItems) {
            if (item == null || item.getValue() == null) {
                return false;
            }
            TreeData value = item.getValue();
            if (!(value instanceof View
                    || value instanceof Index
                    || value instanceof Sequence
                    || value instanceof Synonym
                    || value instanceof Trigger
                    || value instanceof Function
                    || value instanceof Procedure
                    || value instanceof DBPackage
                    || value instanceof Type
                    || value instanceof SchedulerJob
                    || value instanceof Queue
                    || value instanceof User)) {
                return false;
            }
        }
        return true;
    }

    public static boolean isMultiConnectionSelection(List<TreeItem<TreeData>> selectedItems) {
        if (selectedItems == null || selectedItems.size() <= 1) {
            return false;
        }
        for (TreeItem<TreeData> item : selectedItems) {
            if (item == null || !(item.getValue() instanceof Connect)) {
                return false;
            }
        }
        return true;
    }

    public static boolean isReadOnlyConnectionSelection(List<TreeItem<TreeData>> selectedItems) {
        if (selectedItems == null || selectedItems.isEmpty()) {
            return false;
        }
        for (TreeItem<TreeData> item : selectedItems) {
            if (item == null || item.getValue() == null) {
                continue;
            }
            if (item.getValue() instanceof ConnectFolder || item.getValue() instanceof Connect) {
                continue;
            }
            Connect connect = getMetaConnect(item);
            if (connect.getReadonly() != null && connect.getReadonly()) {
                return true;
            }
        }
        return false;
    }

    public static MetaObjectService getDeleteService(TreeData treeData) {
        if (treeData instanceof View) {
            return TreeViewUtil.viewService;
        }
        if (treeData instanceof Index) {
            return TreeViewUtil.indexService;
        }
        if (treeData instanceof Sequence) {
            return TreeViewUtil.sequenceService;
        }
        if (treeData instanceof Synonym) {
            return TreeViewUtil.synonymService;
        }
        if (treeData instanceof Trigger) {
            return TreeViewUtil.triggerService;
        }
        if (treeData instanceof Function) {
            return TreeViewUtil.functionService;
        }
        if (treeData instanceof Procedure) {
            return TreeViewUtil.procedureService;
        }
        if (treeData instanceof DBPackage) {
            return TreeViewUtil.packageService;
        }
        if (treeData instanceof Type) {
            return TreeViewUtil.objectTypeService;
        }
        if (treeData instanceof SchedulerJob) {
            return TreeViewUtil.schedulerJobService;
        }
        if (treeData instanceof Queue) {
            return TreeViewUtil.queueService;
        }
        if (treeData instanceof User) {
            return TreeViewUtil.databaseService;
        }
        return null;
    }

    public static String getDeleteObjectType(TreeData treeData) {
        if (treeData instanceof View) {
            return "view";
        }
        if (treeData instanceof Index) {
            return "index";
        }
        if (treeData instanceof Sequence) {
            return "sequence";
        }
        if (treeData instanceof Synonym) {
            return "synonym";
        }
        if (treeData instanceof Trigger) {
            return "trigger";
        }
        if (treeData instanceof Function) {
            return "function";
        }
        if (treeData instanceof Procedure) {
            return "procedure";
        }
        if (treeData instanceof DBPackage) {
            return "package";
        }
        if (treeData instanceof Type) {
            return "type";
        }
        if (treeData instanceof SchedulerJob) {
            return "job";
        }
        if (treeData instanceof Queue) {
            return "queue";
        }
        if (treeData instanceof User) {
            return "user";
        }
        return "object";
    }

    public static DatabasePlatform resolvePlatform(TreeItem<TreeData> treeItem) {
        try {
            TreeItem<TreeData> metaItem = getMetaConnTreeItem(treeItem);
            if (metaItem == null || !(metaItem.getValue() instanceof Connect)) {
                return null;
            }
            Connect connect = getMetaConnect(treeItem);
            if (connect == null || connect.getDbtype() == null) {
                return null;
            }
            return resolvePlatformByDbtype(connect.getDbtype());
        } catch (Exception e) {
            log.debug("Resolve platform skipped during transient tree node update", e);
            return null;
        }
    }

    public static DatabasePlatform resolvePlatformByDbtype(String dbtype) {
        try {
            DatabasePlatformResolver resolver = resolvePlatformResolver();
            return resolver != null ? resolver.getPlatform(dbtype) : null;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    private static DatabasePlatformResolver resolvePlatformResolver() {
        return DatabasePlatformResolver.getInstance();
    }
}
