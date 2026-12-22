package com.dbboys.ui.controller.tree;

import com.dbboys.core.PlatformCapability;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.MetaObjectService;
import com.dbboys.core.ReconnectFallbackCapability;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.ConnectionPropertyUtil;
import com.dbboys.model.*;
import com.dbboys.ui.treemodel.*;
import com.dbboys.ui.component.CustomUserTextField;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.util.TabpaneUtil;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;

import java.util.List;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;



public class TreeObjectCrudHandler {
    private static final Logger log = LogManager.getLogger(TreeObjectCrudHandler.class);
    static final String PROP_DB_LOCALE = "DB_LOCALE";
    private static final String PROP_IFX_ISOLATION_LEVEL = "IFX_ISOLATION_LEVEL";

    //重命名节点
    public static void renameTreeItem(TreeView<TreeData> treeView) {
        TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
        String title = buildRenameTitle(selectedItem.getValue());
        HBox hbox = new HBox();
        hbox.getChildren().add(new Label(I18n.t("metadata.dialog.rename.input", "请输入重命名名称  ")));
        hbox.setAlignment(Pos.CENTER_LEFT);
        CustomUserTextField textField = new CustomUserTextField();
        textField.setPrefWidth(200);
        textField.setText(selectedItem.getValue().getName());
        textField.positionCaret(textField.getText().length());
        hbox.getChildren().add(textField);

        ButtonType buttonTypeOk = new ButtonType(I18n.t("common.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType buttonTypeCancel = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(title, hbox, 430, 180, buttonTypeOk, buttonTypeCancel);
        Button button = dialog.getButton(buttonTypeOk);
        button.setDisable(true);
        textField.requestFocus();
        textField.textProperty().addListener((observable, oldValue, newValue) -> {
            textField.setText(newValue.replace(" ", ""));
            if (!textField.getText().isEmpty() && !textField.getText().equals(selectedItem.getValue().getName())) {
                Boolean exists = false;

                //如果是数据库连接，需要判断所有分类里是否重复
                if(selectedItem.getValue() instanceof Connect){
                    for (TreeItem<TreeData> treeItem : treeView.getRoot().getChildren()){
                        for (TreeItem<TreeData> treeItem1 : treeItem.getChildren()){
                            if (treeItem1.getValue().getName().equals(textField.getText())) {
                                exists = true;
                            }
                        }
                    }
                }else{
                    for (TreeItem<TreeData> treeItem : selectedItem.getParent().getChildren()) {
                        if (treeItem.getValue().getName().equals(textField.getText())) {
                            exists = true;
                        }
                    }
                }
                if (exists) {
                    button.setDisable(true);
                } else {
                    button.setDisable(false);
                }
            } else {
                button.setDisable(true);
            }
        });

        ButtonType result = dialog.showAndWait();
        if (result == buttonTypeOk) {
            String newName = textField.getText();
            TreeData treeData = selectedItem.getValue();
            if (treeData instanceof ConnectFolder) {
                treeData.setName(newName);
                if (selectedItem.getParent().getChildren().size() > 1) { //多于1个分类，重新排序
                    TreeViewBuilder.reorderTreeview(treeView, selectedItem);
                }
                LocalDbRepository.updateConnectFolder((ConnectFolder) treeData);
                NotificationUtil.showMainNotification(
                        I18n.t("metadata.notice.folder_renamed", "分类已重命名为：%s").formatted(selectedItem.getValue().getName()));
            }else if(treeData instanceof Connect){
                selectedItem.getValue().setName(newName);
                //connect_list_treeview.refresh();
                if(selectedItem.getParent().getChildren().size()>1) {//多于1个连接重新排序
                    TreeViewBuilder.reorderTreeview(treeView, selectedItem);
                }
                LocalDbRepository.updateConnect((Connect) selectedItem.getValue());
                TabpaneUtil.isRefreshConnectList();
                NotificationUtil.showMainNotification(
                        I18n.t("metadata.notice.connection_renamed", "连接已重命名为：%s").formatted(selectedItem.getValue().getName()));
            }else if(treeData instanceof CatalogNode catalog){
                DatabasePlatform renamePlatform = TreeNavigator.resolvePlatform(selectedItem);
                if (renamePlatform != null && (renamePlatform.catalogModel() == DatabasePlatform.CatalogModel.SCHEMA || treeData instanceof Schema)) {
                    // oracle/dameng 模式名习惯大写；PG 模式名保持用户输入
                    String effectiveName = renamePlatform.catalogModel() == DatabasePlatform.CatalogModel.SCHEMA
                            ? newName.toUpperCase() : newName;
                    renameDatabaseObject(TreeViewUtil.databaseService, selectedItem, effectiveName,
                            renamePlatform.schemaNodeObjectType(), false);
                } else {
                    renameDatabaseObject(TreeViewUtil.databaseService, selectedItem, newName, "database",
                            true);
                }
            }else if(treeData instanceof Table){
                renameDatabaseObject(TreeViewUtil.tableService, selectedItem, newName, "table",
                        false);
            }else if(treeData instanceof Index){
                renameDatabaseObject(TreeViewUtil.indexService, selectedItem, newName, "index",
                        false);
            }else if(treeData instanceof Sequence){
                renameDatabaseObject(TreeViewUtil.sequenceService, selectedItem, newName, "sequence",
                        false);
            }else if(treeData instanceof View){
                //不支持重命名
                renameDatabaseObject(TreeViewUtil.viewService, selectedItem, newName, "view",
                        false);
            }else if(treeData instanceof Synonym){
                //不支持重命名
                renameDatabaseObject(TreeViewUtil.synonymService, selectedItem, newName, "synonym",
                        false);
            }else if(treeData instanceof Trigger){
                //不支持重命名
                renameDatabaseObject(TreeViewUtil.triggerService, selectedItem, newName, "trigger",
                        false);
            }else if(treeData instanceof Function){
                //不支持重命名
                renameDatabaseObject(TreeViewUtil.functionService, selectedItem, newName, "function",
                        false);
            }else if(treeData instanceof Procedure){
                //不支持重命名
                renameDatabaseObject(TreeViewUtil.procedureService, selectedItem, newName, "procedure",
                        false);
            }
        }
    }

    public static String buildRenameTitle(TreeData treeData) {
        if (treeData instanceof ConnectFolder) {
            return I18n.t("metadata.dialog.rename.folder", "重命名连接分类：%s").formatted(treeData.getName());
        }
        if (treeData instanceof Connect) {
            return I18n.t("metadata.dialog.rename.connection", "重命名数据库连接：%s").formatted(treeData.getName());
        }
        if (treeData instanceof Schema) {
            return I18n.t("metadata.dialog.rename.schema", "重命名模式：%s").formatted(treeData.getName());
        }
        if (treeData instanceof Database) {
            return I18n.t("metadata.dialog.rename.database", "重命名数据库：%s").formatted(treeData.getName());
        }
        if (treeData instanceof Table) {
            return I18n.t("metadata.dialog.rename.table", "重命名表：%s").formatted(treeData.getName());
        }
        if (treeData instanceof Index) {
            return I18n.t("metadata.dialog.rename.index", "重命名索引：%s").formatted(treeData.getName());
        }
        if (treeData instanceof Sequence) {
            return I18n.t("metadata.dialog.rename.sequence", "重命名序列：%s").formatted(treeData.getName());
        }
        if (treeData instanceof Trigger) {
            return I18n.t("metadata.dialog.rename.trigger", "重命名触发器：%s").formatted(treeData.getName());
        }
        if (treeData instanceof Function) {
            return I18n.t("metadata.dialog.rename.function", "重命名函数：%s").formatted(treeData.getName());
        }
        if (treeData instanceof Procedure) {
            return I18n.t("metadata.dialog.rename.procedure", "重命名存储过程：%s").formatted(treeData.getName());
        }
        return I18n.t("metadata.dialog.rename.title", "重命名");
    }

    public static void renameDatabaseObject(MetaObjectService service,
                                             TreeItem<TreeData> selectedItem,
                                             String newName,
                                             String objectType,
                                             boolean useSysmaster) {
        String oldName = selectedItem.getValue().getName();
        String objectDisplayName = getDeleteObjectDisplayName(objectType);
        Connect connect = buildObjectConnect(selectedItem, useSysmaster);
        String sql;
        if ("user".equalsIgnoreCase(objectType) && selectedItem.getValue() instanceof CatalogNode
                && !(selectedItem.getValue() instanceof Schema)) {
            sql = "ALTER USER \"" + oldName + "\" RENAME TO \"" + newName + "\"";
        } else {
            DatabasePlatform renamePlatform = TreeNavigator.resolvePlatform(selectedItem);
            if (renamePlatform != null && selectedItem.getValue() instanceof Index index) {
                // GBase/Informix MySQL 模式索引内部名为 表名$$索引名（树显示截取名），RENAME 需要用内部名
                sql = renamePlatform.renameIndexSql(connect, index.getEffectiveInternalName(),
                        TreeNavigator.qualifyObjectNameForDdl(selectedItem, index.getTabname()), newName);
            } else if (renamePlatform != null) {
                sql = renamePlatform.renameObjectSql(connect, objectType,
                        TreeNavigator.qualifyObjectNameForDdl(selectedItem, oldName), newName);
            } else {
                sql = "rename " + objectType + " " + oldName + " to " + newName;
            }
        }
        if (sql == null) {
            NotificationUtil.showMainNotification(
                    I18n.t("metadata.notice.rename_not_supported", "%s不支持重命名")
                            .formatted(objectDisplayName));
            return;
        }
        service.renameObject(connect, sql, () -> {
            selectedItem.getValue().setName(newName);
            NotificationUtil.showMainNotification(
                    I18n.t("backsql.notice.renamed", "%s\"%s\"已重命名为\"%s\"")
                            .formatted(objectDisplayName, oldName, newName)
            );
        });
    }

    public static void deleteDatabaseObject(MetaObjectService service,
                                             TreeItem<TreeData> selectedItem,
                                             String objectType,
                                             boolean useSysmaster) {
        String objectDisplayName = getDeleteObjectDisplayName(objectType);
        String confirmTitleKey = getDeleteConfirmTitleKey(objectType);
        String confirmContentKey = getDeleteConfirmContentKey(objectType);
        String objectName = selectedItem.getValue().getName();
        DatabasePlatform dropPlatform = TreeNavigator.resolvePlatform(selectedItem);
        Connect connect = buildObjectConnect(selectedItem, useSysmaster);
        boolean switchSchemaSessionForDeletion = dropPlatform != null
                && ("schema".equalsIgnoreCase(objectType) || selectedItem.getValue() instanceof Schema);
        String confirmContent;
        if (confirmContentKey != null) {
            confirmContent = I18n.t(confirmContentKey, "确定要删除\"%s\"吗？")
                    .formatted(objectName);
        } else {
            confirmContent = I18n.t("metadata.alert.delete_object.content", "确定要删除%s\"%s\"吗？")
                    .formatted(objectDisplayName, objectName);
        }
        boolean confirm = AlertUtil.CustomAlertConfirm(
                I18n.t(confirmTitleKey, "删除对象"),
                confirmContent
        );
        if (!confirm) {
            return;
        }

        List<String> dropStatements;
        if (dropPlatform != null && selectedItem.getValue() instanceof Index index) {
            // GBase/Informix MySQL 模式索引内部名为 表名$$索引名（树显示截取名），DROP 需要用内部名
            dropStatements = List.of(dropPlatform.dropIndexSql(connect, index.getEffectiveInternalName(),
                    TreeNavigator.qualifyObjectNameForDdl(selectedItem, index.getTabname())));
        } else if (dropPlatform != null && selectedItem.getValue() instanceof Trigger trigger) {
            dropStatements = List.of(dropPlatform.dropTriggerSql(connect,
                    TreeNavigator.qualifyObjectNameForDdl(selectedItem, trigger.getName()), trigger.getTableName()));
        } else {
            String qualifiedName = TreeNavigator.qualifyObjectNameForDdl(selectedItem, selectedItem.getValue().getName());
            dropStatements = dropPlatform != null
                    ? dropPlatform.dropObjectStatements(connect, objectType, qualifiedName)
                    : List.of("drop " + objectType + " " + selectedItem.getValue().getName());
        }
        if (switchSchemaSessionForDeletion) {
            connect.setSessionCatalog(dropPlatform.schemaDeletionSessionCatalog(connect, objectName));
        }
        service.executeObjectSqls(connect, dropStatements, () -> {
            TreeItem<TreeData> parent = selectedItem.getParent();
            if (parent != null) {
                parent.getChildren().remove(selectedItem);
            }
            NotificationUtil.showMainNotification(
                    I18n.t("backsql.notice.deleted", "%s\"%s\"已删除！")
                            .formatted(objectDisplayName, selectedItem.getValue().getName())
            );
        });
    }

    //删除节点
    public static void deleteTreeItem(TreeView<TreeData> treeView) {
        TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
        TreeData treeData = selectedItem.getValue();
        if(treeData instanceof  ConnectFolder){
            if (selectedItem.getParent().getChildren().size() <= 1) {
                AlertUtil.CustomAlert(I18n.t("metadata.alert.delete_folder.title", "删除连接分类"),
                        I18n.t("metadata.alert.delete_folder.single", "当前只有一个连接分类，不可删除！"));
            } else if (selectedItem.getChildren().size() > 0) {
                Boolean confirm = AlertUtil.CustomAlertConfirm(
                        I18n.t("metadata.alert.delete_folder.title", "删除连接分类"),
                        I18n.t("metadata.alert.delete_folder.content", "删除连接分类\"%s\"将删除该分类下【%d】个连接，确定要删除该分类吗？")
                                .formatted(selectedItem.getValue().getName(), selectedItem.getChildren().size())
                );
                if (confirm) {
                    TreeNavigator.disconnectFolder(selectedItem);
                    selectedItem.getParent().getChildren().remove(selectedItem);
                    LocalDbRepository.deleteConnectFolder((ConnectFolder) selectedItem.getValue());
                    NotificationUtil.showMainNotification(
                            I18n.t("metadata.notice.folder_deleted", "数据库连接分类\"%s\"已删除！").formatted(selectedItem.getValue().getName()));
                }
            } else {
                LocalDbRepository.deleteConnectFolder((ConnectFolder)selectedItem.getValue());
                selectedItem.getParent().getChildren().remove(selectedItem);
                NotificationUtil.showMainNotification(
                        I18n.t("metadata.notice.folder_deleted", "数据库连接分类\"%s\"已删除！").formatted(selectedItem.getValue().getName()));
            }

        }else if(treeData instanceof Connect){
            if (AlertUtil.CustomAlertConfirm(
                    I18n.t("metadata.alert.delete_connection.title", "删除连接"),
                    I18n.t("metadata.alert.delete_connection.content", "确定要删除连接\"%s\"吗？").formatted(selectedItem.getValue().getName()))) {
                Connect connect = (Connect) treeData;
                try {
                    if (!selectedItem.getChildren().isEmpty()) {
                        connect.getConn().close();
                        selectedItem.getChildren().clear();
                    }
                } catch (java.sql.SQLException e) {
                    AppErrorHandler.handle(e);
                    throw new RuntimeException(e);
                }
                LocalDbRepository.deleteConnectLeaf(connect);
                selectedItem.getParent().getChildren().remove(selectedItem);
                TabpaneUtil.isRefreshConnectList();
                NotificationUtil.showMainNotification(
                        I18n.t("metadata.notice.connection_deleted", "数据库连接\"%s\"已删除！").formatted(selectedItem.getValue().getName()));
            }
        }else if(treeData instanceof CatalogNode catalog){
            DatabasePlatform platform = TreeNavigator.resolvePlatform(selectedItem);
            if (platform != null && (platform.catalogModel() == DatabasePlatform.CatalogModel.SCHEMA || treeData instanceof Schema)) {
                deleteDatabaseObject(TreeViewUtil.databaseService, selectedItem,
                        platform.schemaNodeObjectType(), false);
            } else {
                deleteDatabaseObject(TreeViewUtil.databaseService, selectedItem, "database", true);
            }
        }else if(treeData instanceof Table){
            deleteDatabaseObject(TreeViewUtil.tableService, selectedItem, "table", false);
        }else if(treeData instanceof View){
            deleteDatabaseObject(TreeViewUtil.viewService, selectedItem, "view", false);
        }else if(treeData instanceof Index){
            deleteDatabaseObject(TreeViewUtil.indexService, selectedItem, "index", false);
        }else if(treeData instanceof Sequence){
            deleteDatabaseObject(TreeViewUtil.sequenceService, selectedItem, "sequence", false);
        }else if(treeData instanceof Synonym){
            deleteDatabaseObject(TreeViewUtil.synonymService, selectedItem, "synonym", false);
        }else if(treeData instanceof Trigger){
            deleteDatabaseObject(TreeViewUtil.triggerService, selectedItem, "trigger", false);
        }else if(treeData instanceof Function){
            deleteDatabaseObject(TreeViewUtil.functionService, selectedItem, "function", false);
        }else if(treeData instanceof Procedure){
            deleteDatabaseObject(TreeViewUtil.procedureService, selectedItem, "procedure", false);
        }else if(treeData instanceof DBPackage){
            deleteDatabaseObject(TreeViewUtil.packageService, selectedItem, "package", false);
        }else if(treeData instanceof Type){
            deleteDatabaseObject(TreeViewUtil.objectTypeService, selectedItem, "type", false);
        }else if(treeData instanceof SchedulerJob){
            deleteDatabaseObject(TreeViewUtil.schedulerJobService, selectedItem, "job", false);
        }else if(treeData instanceof Queue){
            deleteDatabaseObject(TreeViewUtil.queueService, selectedItem, "queue", false);
        }else if(treeData instanceof User){
            deleteDatabaseObject(TreeViewUtil.databaseService, selectedItem, "user", false);
        }
    }

    //批量删除连接
    public static void deleteConnections(List<TreeItem<TreeData>> selectedItems) {
        if (selectedItems == null || selectedItems.isEmpty()) {
            return;
        }
        if (!AlertUtil.CustomAlertConfirm(
                I18n.t("metadata.alert.delete_connection.title", "删除连接"),
                I18n.t("metadata.alert.delete_connection.batch_content", "确定要删除选中的%d个连接吗？")
                        .formatted(selectedItems.size()))) {
            return;
        }
        int deleted = 0;
        for (TreeItem<TreeData> item : selectedItems) {
            if (item == null || !(item.getValue() instanceof Connect connect)) {
                continue;
            }
            try {
                if (!item.getChildren().isEmpty()) {
                    connect.getConn().close();
                    item.getChildren().clear();
                }
            } catch (java.sql.SQLException e) {
                AppErrorHandler.handle(e);
                throw new RuntimeException(e);
            }
            LocalDbRepository.deleteConnectLeaf(connect);
            if (item.getParent() != null) {
                item.getParent().getChildren().remove(item);
            }
            deleted++;
        }
        TabpaneUtil.isRefreshConnectList();
        NotificationUtil.showMainNotification(
                I18n.t("metadata.notice.connection_batch_deleted", "已删除%d个数据库连接！").formatted(deleted));
    }

    public static Connect buildObjectConnect(TreeItem<TreeData> selectedItem, boolean useSysmaster) {
        Connect connect = new Connect(TreeNavigator.getMetaConnect(selectedItem));
        CatalogNode currentDatabase = TreeNavigator.getCurrentDatabase(selectedItem);
        String databaseName = currentDatabase.getName();
        if (useSysmaster) {
            try {
                String fallback = resolveReconnectFallbackDatabase(connect);
                if (fallback != null && !fallback.isBlank()) {
                    databaseName = fallback;
                }
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        }
        applyDatabaseConnectionProps(connect, currentDatabase, databaseName);
        return connect;
    }

    public static void applyDatabaseConnectionProps(Connect connect, CatalogNode database, String databaseName) {
        if (connect == null || database == null) {
            return;
        }
        // 三层目录模型：模式节点 catalog 记所属库（决定 JDBC URL）、sessionCatalog 记模式（连接后 SET search_path），
        // 否则后台任务会把模式名当库名拼进连接地址。useSysmaster 回退名（databaseName 不是节点名）按库处理。
        String parentDb = (database instanceof Schema schema) ? schema.getParentDb() : null;
        if (parentDb != null && !parentDb.isBlank() && database.getName().equals(databaseName)) {
            connect.setCatalog(parentDb);
            // 模式不能作为连接目标的方言（SQL Server）：拖模式等价于拖所属库，会话目标即库本身
            boolean schemaAsParentDb = resolvePlatformResolver().requirePlatform(connect)
                    .has(PlatformCapability.SQL_PANEL_COMBO_USES_DATABASES);
            connect.setSessionCatalog(schemaAsParentDb ? parentDb : databaseName);
        } else {
            resolvePlatformResolver().requirePlatform(connect).connection().setSessionCatalog(connect, databaseName);
        }
        ConnectionPropertyUtil.applySupportedConnectionProperty(
                TreeViewUtil.connectionService,
                resolvePlatformResolver(),
                connect,
                PROP_DB_LOCALE,
                database.getDbLocale()
        );
        if (isNoLogDatabase(database)) {
            ConnectionPropertyUtil.applySupportedConnectionProperty(
                    TreeViewUtil.connectionService,
                    resolvePlatformResolver(),
                    connect,
                    PROP_IFX_ISOLATION_LEVEL,
                    ""
            );
        }
    }

    private static boolean isNoLogDatabase(CatalogNode database) {
        return database != null
                && database.getDbLog() != null
                && "nolog".equalsIgnoreCase(database.getDbLog().trim());
    }

    static DatabasePlatformResolver resolvePlatformResolver() {
        return DatabasePlatformResolver.getInstance();
    }

    private static String resolveReconnectFallbackDatabase(Connect connect) {
        if (connect == null) {
            return null;
        }
        try {
            var dialect = resolvePlatformResolver().requirePlatform(connect);
            return dialect.capability(ReconnectFallbackCapability.class)
                    .map(ReconnectFallbackCapability::reconnectFallbackDatabaseName)
                    .orElse(null);
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        return null;
    }

    public static void toggleObjectEnabled(TreeItem<TreeData> selectedItem, boolean enabled) {
        TreeData treeData = selectedItem.getValue();
        Connect connect = buildObjectConnect(selectedItem, false);
        DatabasePlatform platform = TreeNavigator.resolvePlatform(selectedItem);
        if (treeData instanceof Index) {
            toggleIndexEnabled(connect, treeData, enabled, platform);
            return;
        }
        if (treeData instanceof Trigger) {
            toggleTriggerEnabled(connect, selectedItem, enabled, platform);
        }
    }

    public static void toggleIndexEnabled(Connect connect, TreeData treeData, boolean enabled,
                                             DatabasePlatform platform) {
        String action = enabled ? "enable" : "disable";
        boolean confirm = AlertUtil.CustomAlertConfirm(
                I18n.t("metadata.alert." + action + "_index.title", enabled ? "启用索引" : "禁用索引"),
                I18n.t("metadata.alert." + action + "_index.content",
                                enabled ? "确定要启用索引\"%s\"吗？启用索引可能会较长时间锁表！" : "确定要禁用索引\"%s\"吗？索引禁用后启用需要自动重建耗费较长时间！")
                        .formatted(treeData.getName())
        );
        if (!confirm) {
            return;
        }
        // GBase/Informix MySQL 模式索引内部名为 表名$$索引名（树显示截取名），SET INDEXES 需要用内部名
        String sql = platform != null
                ? platform.toggleIndexSql(connect,
                        ((Index) treeData).getEffectiveInternalName(), enabled)
                : "set indexes " + ((Index) treeData).getEffectiveInternalName() + (enabled ? " enabled" : " disabled");
        Runnable onSucceeded = () -> {
            ((Index)treeData).setIsdisabled(!enabled);

            NotificationUtil.showMainNotification(
                I18n.t(
                        enabled ? "backsql.notice.index_enabled" : "backsql.notice.index_disabled",
                        enabled ? "索引\"%s\"已启用！" : "索引\"%s\"已禁用！"
                ).formatted(treeData.getName())
            );
        };
        if (enabled) {
            TreeViewUtil.indexService.enableIndex(connect, sql, onSucceeded);
        } else {
            TreeViewUtil.indexService.disableIndex(connect, sql, onSucceeded);
        }
    }

    public static void toggleTriggerEnabled(Connect connect, TreeItem<TreeData> selectedItem, boolean enabled,
                                               DatabasePlatform platform) {
        TreeData treeData = selectedItem.getValue();
        String action = enabled ? "enable" : "disable";
        boolean confirm = AlertUtil.CustomAlertConfirm(
                I18n.t("metadata.alert." + action + "_trigger.title", enabled ? "启用触发器" : "禁用触发器"),
                I18n.t(
                        "metadata.alert." + action + "_trigger.content",
                        enabled ? "确定要启用触发器\"%s\"吗？" : "确定要禁用触发器\"%s\"吗？"
                ).formatted(treeData.getName())
        );
        if (!confirm) {
            return;
        }
        String sql = platform != null
                ? platform.toggleTriggerSql(connect,
                        TreeNavigator.qualifyObjectNameForDdl(selectedItem, treeData.getName()),
                        ((Trigger) treeData).getTableName(), enabled)
                : "set triggers " + treeData.getName() + (enabled ? " enabled" : " disabled");
        Runnable onSucceeded = () -> {
            ((Trigger)treeData).setIsdisabled(!enabled);
            NotificationUtil.showMainNotification(
                I18n.t(
                        enabled ? "backsql.notice.trigger_enabled" : "backsql.notice.trigger_disabled",
                        enabled ? "触发器\"%s\"已启用！" : "触发器\"%s\"已禁用！"
                ).formatted(treeData.getName())
            );
        };
        if (enabled) {
            TreeViewUtil.triggerService.enableTrigger(connect, sql, onSucceeded);
        } else {
            TreeViewUtil.triggerService.disableTrigger(connect, sql, onSucceeded);
        }
    }

    public static String getDeleteObjectDisplayName(String objectType) {
        return switch (objectType == null ? "" : objectType.toLowerCase()) {
            case "database" -> I18n.t("backsql.object.database", "数据库");
            case "table" -> I18n.t("backsql.object.table", "表");
            case "view" -> I18n.t("backsql.object.view", "视图");
            case "index", "indexes" -> I18n.t("backsql.object.index", "索引");
            case "sequence" -> I18n.t("backsql.object.sequence", "序列");
            case "synonym" -> I18n.t("backsql.object.synonym", "同义词");
            case "trigger", "triggers" -> I18n.t("backsql.object.trigger", "触发器");
            case "function" -> I18n.t("backsql.object.function", "函数");
            case "procedure" -> I18n.t("backsql.object.procedure", "存储过程");
            case "package" -> I18n.t("backsql.object.package", "包");
            case "type" -> I18n.t("backsql.object.type", "类型");
            case "job" -> I18n.t("backsql.object.scheduler_job", "调度作业");
            case "queue" -> I18n.t("backsql.object.queue", "队列");
            case "user" -> I18n.t("backsql.object.user", "用户");
            default -> I18n.t("backsql.object.default", "对象");
        };
    }

    public static String getDeleteConfirmTitleKey(String objectType) {
        return switch (objectType == null ? "" : objectType.toLowerCase()) {
            case "database" -> "backsql.confirm.delete_database.title";
            case "table" -> "backsql.confirm.delete_table.title";
            case "view" -> "backsql.confirm.delete_view.title";
            case "index", "indexes" -> "backsql.confirm.delete_index.title";
            case "sequence" -> "backsql.confirm.delete_sequence.title";
            case "synonym" -> "backsql.confirm.delete_synonym.title";
            case "trigger", "triggers" -> "backsql.confirm.delete_trigger.title";
            case "function" -> "backsql.confirm.delete_function.title";
            case "procedure" -> "backsql.confirm.delete_procedure.title";
            case "type" -> "backsql.confirm.delete_type.title";
            case "job" -> "backsql.confirm.delete_job.title";
            case "queue" -> "backsql.confirm.delete_queue.title";
            case "user" -> "backsql.confirm.delete_user.title";
            default -> "backsql.error.title";
        };
    }

    public static String getDeleteConfirmContentKey(String objectType) {
        return switch (objectType == null ? "" : objectType.toLowerCase()) {
            case "database" -> "backsql.confirm.delete_database.content";
            case "table" -> "backsql.confirm.delete_table.content";
            case "view" -> "backsql.confirm.delete_view.content";
            case "index", "indexes" -> "backsql.confirm.delete_index.content";
            case "sequence" -> "backsql.confirm.delete_sequence.content";
            case "synonym" -> "backsql.confirm.delete_synonym.content";
            case "trigger", "triggers" -> "backsql.confirm.delete_trigger.content";
            case "function" -> "backsql.confirm.delete_function.content";
            case "procedure" -> "backsql.confirm.delete_procedure.content";
            case "type" -> "backsql.confirm.delete_type.content";
            case "queue" -> "backsql.confirm.delete_queue.content";
            case "user" -> "backsql.confirm.delete_user.content";
            default -> null;
        };
    }

    public static String getDeleteBatchConfirmContentKey(String objectType) {
        return "queue".equalsIgnoreCase(objectType)
                ? "backsql.confirm.delete_queue.batch_content"
                : "metadata.alert.delete_object.batch_content";
    }

    public static String getDeleteBatchConfirmContent(String objectType, int count) {
        if ("queue".equalsIgnoreCase(objectType)) {
            return I18n.t("backsql.confirm.delete_queue.batch_content",
                    "确定要删除选中的%d个队列吗？该操作会同时删除它们所属的队列表以及其中的所有队列和消息。")
                    .formatted(count);
        }
        return I18n.t("metadata.alert.delete_object.batch_content", "确定要删除选中的%d个%s吗？")
                .formatted(count, getDeleteObjectDisplayName(objectType));
    }
}
