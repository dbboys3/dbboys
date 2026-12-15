package com.dbboys.ui.controller.tree;
import com.dbboys.ui.treemodel.*;

import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.dialect.common.OracleFamilySqlParser;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.db.MetadataLoadTimeout;
import com.dbboys.core.MetaObjectService;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.app.AppContext;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.ui.dialog.PopupWindowUtil;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.infra.util.SqlErrorUtil;
import com.dbboys.model.*;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.scene.control.TreeItem;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;


public class TreeDataLoader {

    public enum ObjectFolderKind {
        SYSTEM_TABLE_VIEW,
        TABLES,
        VIEWS,
        INDEXES,
        SEQUENCES,
        SYNONYMS,
        TRIGGERS,
        FUNCTIONS,
        PROCEDURES,
        PACKAGES,
        TYPES,
        QUEUES,
        JOBS,
        RECYCLE_BIN,
        UNKNOWN
    }

    //增加子节点
    public static void  treeItemAddChildrens(TreeItem<TreeData> treeItem){
        if(treeItem.getValue() instanceof Connect){
            treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(new Connecting("Connecting")));
        }else{
            treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(new Loading("Loading")));
        }
        if(treeItem.getValue() instanceof Connect){
            Connect connect =(Connect)treeItem.getValue();
            TreeNavigator.getMetaConnect(treeItem).executeSqlTask(
                    () -> {
                        try{
                              // 获取已经按当前数据库类型初始化过会话的连接
                              connect.setConnWithKeepAlive(TreeViewUtil.metadataService.getConnectionWithSessionInit(connect));
                              AppContext.get(ConnectionService.class).refreshRuntimeConnectInfo(connect);


                            //TreeItem<TreeData> scanItem=createTreeItem(checkTreeData);
                            //TreeItem<TreeData> monItem=createTreeItem(monTreeData);

                            //查询到结果后删除loading节点
                            Platform.runLater(() -> {
                                DatabasePlatformResolver resolver = resolvePlatformResolver();
                                var platform = resolver.requirePlatform(connect);
                                TreeData folderTreeData;
                                if (platform.catalogModel() == DatabasePlatform.CatalogModel.SCHEMA) {
                                    SchemaFolder schemaFolder = new SchemaFolder();
                                    bindFolderName(schemaFolder,
                                            platform.getDatabaseFolderI18nKey(),
                                            platform.getDatabaseFolderDefaultText());
                                    folderTreeData = schemaFolder;
                                } else {
                                    DatabaseFolder databaseTreeData = new DatabaseFolder();
                                    bindFolderName(databaseTreeData,
                                            platform.getDatabaseFolderI18nKey(),
                                            platform.getDatabaseFolderDefaultText());
                                    folderTreeData = databaseTreeData;
                                }
                                TreeItem<TreeData> databaseItem = TreeViewBuilder.createTreeItem(folderTreeData);
                                UserFolder userTreeData = new UserFolder();
                                bindFolderName(userTreeData, "metadata.folder.users", "用户");
                                TreeItem<TreeData> userItem = TreeViewBuilder.createTreeItem(userTreeData);
                                treeItem.getChildren().clear();
                                //查询到的结果添加到数据库条目下
                                treeItem.getChildren().add(databaseItem);
                                if (TreeViewUtil.userService.supportsUsers(connect)) {
                                    treeItem.getChildren().add(userItem);
                                }
                                // treeItem.getChildren().add(scanItem);
                                //treeItem.getChildren().add(monItem);
                                //addExpandedPropertyListen(treeItem);
                            });
                        } catch (SQLException e) {
                            Platform.runLater(() -> {
                                treeItem.getChildren().clear();
                                treeItem.setExpanded(false);
                            });
                            if (connect.getConn() != null) {
                                try { connect.getConn().close(); } catch (SQLException ignored) {}
                                connect.setConn(null);
                            }
                            AppErrorHandler.handle(e);
                        }
                        catch (Exception e) {
                            if (connect.getConn() != null) {
                                try { connect.getConn().close(); } catch (SQLException ignored) {}
                                connect.setConn(null);
                            }
                            Platform.runLater(() -> {
                                treeItem.getChildren().clear();
                                treeItem.setExpanded(false);
                            });
                            AppErrorHandler.handle(e);
                        }
                    });
        }else if(treeItem.getValue() instanceof DatabaseFolder || treeItem.getValue() instanceof SchemaFolder){
            //创建子线程加载数据库/模式
            TreeNavigator.getMetaConnect(treeItem).executeSqlTask(
                    () -> {
                          final List<CatalogNode> databases = new ArrayList<>();
                          try {
                              Connect connect = TreeNavigator.getMetaConnect(treeItem);
                              databases.addAll(withMetadataTimeout(() ->
                                      resolvePlatformResolver().metadata(connect)
                                              .getMetadataDatabases(connect.getConn())));
                          } catch (Exception e) {
                              if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(se)) {
                                  TreeNavigator.connectionDisconnected(treeItem);
                              } else {
                                  AppErrorHandler.handle(e);
                              }
                          }
                        //查询到结果后删除loading节点
                        if(databases.size()>0){
                            Platform.runLater(() -> {
                                treeItem.getChildren().clear();
                                //查询到的结果添加到数据库条目下
                                for (CatalogNode database : databases) {
                                    TreeItem<TreeData> item = TreeViewBuilder.createTreeItem(database);
                                    treeItem.getChildren().add(item);
                                }
                            });
                        }else{
                            Platform.runLater(() -> {
                                treeItem.getChildren().clear();
                                treeItem.setExpanded(false);
                            });
                        }
                    });
        }else if(treeItem.getValue() instanceof UserFolder){
            //创建子线程加载数据库
            TreeNavigator.getMetaConnect(treeItem).executeSqlTask(
                    () -> {
                          final List<User> users = new ArrayList<>();
                          try {
                              Connect metaConnect = TreeNavigator.getMetaConnect(treeItem);
                              users.addAll(withMetadataTimeout(() ->
                                      TreeViewUtil.userService.getUsers(metaConnect, metaConnect.getConn())));
                          } catch (Exception e) {
                              if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(se)) {
                                  TreeNavigator.connectionDisconnected(treeItem);
                              } else {
                                  AppErrorHandler.handle(e);
                              }
                          }
                        //查询到结果后删除loading节点
                        if(users.size()>0){
                            Platform.runLater(() -> {
                                treeItem.getChildren().clear();
                                //查询到的结果添加到数据库条目下
                                for (User user : users) {
                                    TreeItem<TreeData> item = TreeViewBuilder.createLeafTreeItem(user);
                                    treeItem.getChildren().add(item);
                                }
                            });
                        }else{
                            Platform.runLater(() -> {
                                treeItem.getChildren().clear();
                                treeItem.setExpanded(false);
                            });
                        }
                    });
        }
        else if(treeItem.getValue() instanceof CatalogNode){
            Connect metaConnect = TreeNavigator.getMetaConnect(treeItem);
            CatalogNode catalogValue = (CatalogNode) treeItem.getValue();
            DatabasePlatform platform = resolvePlatformResolver().requirePlatform(metaConnect);
            boolean isSchemaNode = catalogValue instanceof Schema s && s.getParentDb() != null && !s.getParentDb().isBlank();

            // Fetch object folder descriptions under the current node right away.
            // Only DATABASE_SCHEMA database nodes (not schema nodes) first load schemas
            // as a separate layer; all other Database nodes go straight to object folders.
            TreeNavigator.getMetaConnect(treeItem).executeSqlTask(
                    () -> {
                        if (platform.usesCatalogSchemaLevel() && !isSchemaNode) {
                            // Three-level model, database node: load child schemas.
                            loadSchemaChildren(metaConnect, treeItem, catalogValue);
                        } else {
                            // Schema / flat-model node: load object folders.
                            loadObjectFolders(metaConnect, treeItem);
                        }
                    });
        } else if (isObjectFolder(treeItem, ObjectFolderKind.SYSTEM_TABLE_VIEW)) {
            TreeNavigator.getMetaConnect(treeItem).executeSqlTask(
                    () -> {
                        List<MetadataObjectRef> references;
                        try {
                            Connect metaConnect = TreeNavigator.getMetaConnect(treeItem);
                            CatalogNode database = TreeNavigator.getCurrentDatabase(treeItem);
                            references = withMetadataTimeout(() ->
                                    TreeViewUtil.tableService.loadSystemTableReferences(
                                            metaConnect, database));
                        } catch (Exception e) {
                            if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(se)) {
                                TreeNavigator.connectionDisconnected(treeItem);
                            } else {
                                AppErrorHandler.handle(e);
                                Platform.runLater(() -> {
                                    treeItem.getChildren().clear();
                                    treeItem.setExpanded(false);
                                });
                            }
                            return;
                        }
                        List<MetadataObjectRef> loadedReferences =
                                references == null ? List.of() : references;
                        Platform.runLater(() -> {
                            treeItem.getChildren().clear();
                            if (loadedReferences.isEmpty()) {
                                treeItem.setExpanded(false);
                                return;
                            }
                            for (MetadataObjectRef reference : loadedReferences) {
                                SysTable table = new SysTable(reference.name());
                                table.setTableTypeCode(reference.parent());
                                treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(table));
                            }
                        });
                        loadSystemTableFolderDescription(treeItem);
                    });
        }else if (isLoadableObjectFolder(treeItem)) {
            TreeNavigator.getMetaConnect(treeItem).executeSqlTask(
                    () -> {
                        ObjectFolderKind kind = getObjectFolderKind(treeItem);
                        MetaObjectService service = getMetaObjectService(kind);
                        if (service == null) {
                            return;
                        }
                        List<MetadataObjectRef> references;
                        try {
                            references = withMetadataTimeout(() ->
                                    service.loadObjectReferences(
                                            TreeNavigator.getMetaConnect(treeItem),
                                            TreeNavigator.getCurrentDatabase(treeItem)));
                        } catch (Exception e) {
                            if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(se)) {
                                TreeNavigator.connectionDisconnected(treeItem);
                            } else {
                                AppErrorHandler.handle(e);
                                Platform.runLater(() -> {
                                    treeItem.getChildren().clear();
                                    treeItem.setExpanded(false);
                                });
                            }
                            return;
                        }
                        List<MetadataObjectRef> loadedReferences = references == null ? List.of() : references;
                        Platform.runLater(() -> {
                            treeItem.getChildren().clear();
                            if (loadedReferences.isEmpty()) {
                                treeItem.setExpanded(false);
                                return;
                            }
                            appendReferenceChildren(treeItem, kind, loadedReferences);
                        });
                        loadObjectFolderDescription(treeItem, kind, service);
                    });
        }else if(treeItem.getValue() instanceof DBPackage){
            TreeNavigator.getMetaConnect(treeItem).executeSqlTask(
                    () -> {
                        String packageDDL = "";
                        try {
                            //Object parentValue = treeItem.getParent() == null ? null : treeItem.getParent().getValue();
                            packageDDL = TreeViewUtil.packageService.getDDL(TreeNavigator.getMetaConnect(treeItem), TreeNavigator.getCurrentDatabase(treeItem),treeItem.getValue().getName());
                    
                        } catch (Exception e) {
                            if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(se)) {
                                TreeNavigator.connectionDisconnected(treeItem);
                            } else {
                                AppErrorHandler.handle(e);
                            }
                        }
                        if (!packageDDL.isEmpty()) {
                            ((DBPackage) treeItem.getValue()).setDDL(packageDDL);

                            SqlParser parser = SqlParserSelector.resolve(
                                    TreeMenuCapabilities.resolvePlatformResolver(),
                                    TreeNavigator.getMetaConnect(treeItem),
                                    null);
                            List<SqlParserUtil.PackageMember> members;
                            if (parser instanceof OracleFamilySqlParser oracleParser) {
                                members = oracleParser.parsePackageMembers(packageDDL);
                            } else {
                                throw new IllegalStateException(
                                        "Package parsing requires an Oracle-compatible SQLMODE");
                            }

                            Platform.runLater(() -> {
                                treeItem.getChildren().clear();
                            });

                            for (SqlParserUtil.PackageMember member : members) {
                                if ("FUNC".equals(member.getType())) {
                                    String functionname = member.getName();
                                    PackageFunction packageFunction = new PackageFunction(functionname);
                                    packageFunction.setDescription("FUNC");
                                    TreeItem<TreeData> item = TreeViewBuilder.createLeafTreeItem(packageFunction);
                                    Platform.runLater(() -> {
                                        treeItem.getChildren().add(item);
                                    });
                                }
                                if ("PROC".equals(member.getType())) {
                                    String functionname = member.getName();
                                    PackageProcedure packageProcedure = new PackageProcedure(functionname);
                                    packageProcedure.setDescription("PROC");
                                    TreeItem<TreeData> item = TreeViewBuilder.createLeafTreeItem(packageProcedure);
                                    Platform.runLater(() -> {
                                        treeItem.getChildren().add(item);
                                    });
                                }
                            }

                            if (((DBPackage) treeItem.getValue()).getShowDDL()) {
                                String finalPackageDDL = packageDDL;
                                Platform.runLater(() -> {
                                    PopupWindowUtil.openDDLWindow(finalPackageDDL);
                                    Platform.runLater(() -> {
                                        ((DBPackage) treeItem.getValue()).setShowDDL(false);
                                    });
                                });
                            }
                        } else {
                            Platform.runLater(() -> {
                                treeItem.getChildren().clear();
                                treeItem.setExpanded(false);
                            });
                        }

                    });

        }



    }

    @SuppressWarnings("unchecked")
    public static void appendObjectFolderChildren(TreeItem<TreeData> treeItem, ObjectFolderKind kind, ObjectList objectList) {
        switch (kind) {
            case TABLES -> {
                List<Table> tables = objectList.getItems();
                for (Table tab : tables) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(tab));
                }
            }
            case VIEWS -> {
                List<View> views = objectList.getItems();
                for (View view : views) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(view));
                }
            }
            case INDEXES -> {
                List<Index> indexes = objectList.getItems();
                for (Index index : indexes) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(index));
                }
            }
            case SEQUENCES -> {
                List<Sequence> sequences = objectList.getItems();
                for (Sequence sequence : sequences) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(sequence));
                }
            }
            case SYNONYMS -> {
                List<Synonym> synonyms = objectList.getItems();
                for (Synonym synonym : synonyms) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(synonym));
                }
            }
            case TRIGGERS -> {
                List<Trigger> triggers = objectList.getItems();
                for (Trigger trigger : triggers) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(trigger));
                }
            }
            case FUNCTIONS -> {
                List<Function> functions = objectList.getItems();
                for (Function function : functions) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(function));
                }
            }
            case PROCEDURES -> {
                List<Procedure> procedures = objectList.getItems();
                for (Procedure procedure : procedures) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(procedure));
                }
            }
            case PACKAGES -> {
                List<DBPackage> packages = objectList.getItems();
                for (DBPackage pkg : packages) {
                    treeItem.getChildren().add(TreeViewBuilder.createTreeItem(pkg));
                }
            }
            case TYPES -> {
                List<Type> types = objectList.getItems();
                for (Type row : types) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(row));
                }
            }
            case QUEUES -> {
                List<Queue> queues = objectList.getItems();
                for (Queue row : queues) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(row));
                }
            }
            case JOBS -> {
                List<SchedulerJob> jobs = objectList.getItems();
                for (SchedulerJob row : jobs) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(row));
                }
            }
            case RECYCLE_BIN -> {
                List<RecycleBinObject> rows = objectList.getItems();
                for (RecycleBinObject row : rows) {
                    treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(row));
                }
            }
            default -> {
            }
        }
    }

    private static void appendReferenceChildren(TreeItem<TreeData> treeItem,
                                                ObjectFolderKind kind,
                                                List<MetadataObjectRef> references) {
        for (MetadataObjectRef reference : references) {
            if (reference == null || reference.name() == null || reference.name().isBlank()) {
                continue;
            }
            TreeData item = switch (kind) {
                case TABLES -> new Table(reference.name());
                case VIEWS -> new View(reference.name());
                case INDEXES -> {
                    Index index = new Index(reference.name());
                    index.setTabname(reference.parent());
                    yield index;
                }
                case SEQUENCES -> new Sequence(reference.name());
                case SYNONYMS -> new Synonym(reference.name());
                case TRIGGERS -> {
                    Trigger trigger = new Trigger(reference.name());
                    trigger.setTableName(reference.parent());
                    yield trigger;
                }
                case FUNCTIONS -> new Function(reference.name());
                case PROCEDURES -> new Procedure(reference.name());
                case PACKAGES -> new DBPackage(reference.name());
                case TYPES -> new Type(reference.name());
                case QUEUES -> new Queue(reference.name());
                case JOBS -> new SchedulerJob(reference.name());
                case RECYCLE_BIN -> new RecycleBinObject(reference.name());
                default -> null;
            };
            if (item == null) {
                continue;
            }
            TreeItem<TreeData> child = item instanceof DBPackage
                    ? TreeViewBuilder.createTreeItem(item)
                    : TreeViewBuilder.createLeafTreeItem(item);
            treeItem.getChildren().add(child);
        }
    }

    private static MetadataObjectKind toMetadataObjectKind(ObjectFolderKind kind) {
        return switch (kind) {
            case TABLES -> MetadataObjectKind.TABLE;
            case VIEWS -> MetadataObjectKind.VIEW;
            case INDEXES -> MetadataObjectKind.INDEX;
            case SEQUENCES -> MetadataObjectKind.SEQUENCE;
            case SYNONYMS -> MetadataObjectKind.SYNONYM;
            case TRIGGERS -> MetadataObjectKind.TRIGGER;
            case FUNCTIONS -> MetadataObjectKind.FUNCTION;
            case PROCEDURES -> MetadataObjectKind.PROCEDURE;
            case PACKAGES -> MetadataObjectKind.PACKAGE;
            case TYPES -> MetadataObjectKind.TYPE;
            case QUEUES -> MetadataObjectKind.QUEUE;
            case JOBS -> MetadataObjectKind.JOB;
            case RECYCLE_BIN -> MetadataObjectKind.RECYCLE_BIN;
            default -> null;
        };
    }

    public static ObjectFolder createObjectFolder(ObjectFolderKind kind, DatabasePlatform platform) {
        ObjectFolder objectFolder = createObjectFolder(kind);
        if (kind == ObjectFolderKind.SYSTEM_TABLE_VIEW && platform != null) {
            bindFolderName(objectFolder, platform.getSystemTableFolderI18nKey(), platform.getSystemTableFolderDefaultText());
        }
        return objectFolder;
    }

    public static ObjectFolder createObjectFolder(ObjectFolderKind kind) {
        ObjectFolder objectFolder = new ObjectFolder();
        if (kind != null && kind != ObjectFolderKind.UNKNOWN) {
            objectFolder.setKindTag(kind.name());
        }
        switch (kind) {
            case SYSTEM_TABLE_VIEW -> bindFolderName(objectFolder, "metadata.folder.system_table_view", "系统表/视图");
            case TABLES -> bindFolderName(objectFolder, "metadata.folder.tables", "表");
            case VIEWS -> bindFolderName(objectFolder, "metadata.folder.views", "视图");
            case INDEXES -> bindFolderName(objectFolder, "metadata.folder.indexes", "索引");
            case SEQUENCES -> bindFolderName(objectFolder, "metadata.folder.sequences", "序列");
            case SYNONYMS -> bindFolderName(objectFolder, "metadata.folder.synonyms", "同义词");
            case TRIGGERS -> bindFolderName(objectFolder, "metadata.folder.triggers", "触发器");
            case FUNCTIONS -> bindFolderName(objectFolder, "metadata.folder.functions", "函数");
            case PROCEDURES -> bindFolderName(objectFolder, "metadata.folder.procedures", "存储过程");
            case PACKAGES -> bindFolderName(objectFolder, "metadata.folder.packages", "包");
            case TYPES -> bindFolderName(objectFolder, "metadata.folder.types", "类型");
            case QUEUES -> bindFolderName(objectFolder, "metadata.folder.queues", "队列");
            case JOBS -> bindFolderName(objectFolder, "metadata.folder.jobs", "作业");
            case RECYCLE_BIN -> bindFolderName(objectFolder, "metadata.folder.recycle_bin", "回收站");
            default -> objectFolder.setName("");
        }
        return objectFolder;
    }

    public static void bindFolderName(TreeData treeData, String key, String defaultText) {
        treeData.nameProperty().unbind();
        treeData.nameProperty().bind(Bindings.createStringBinding(
                () -> I18n.t(key, defaultText),
                I18n.localeProperty()
        ));
    }

    public static MetaObjectService getMetaObjectService(ObjectFolderKind kind) {
        return switch (kind) {
            case TABLES -> TreeViewUtil.tableService;
            case VIEWS -> TreeViewUtil.viewService;
            case INDEXES -> TreeViewUtil.indexService;
            case SEQUENCES -> TreeViewUtil.sequenceService;
            case SYNONYMS -> TreeViewUtil.synonymService;
            case TRIGGERS -> TreeViewUtil.triggerService;
            case FUNCTIONS -> TreeViewUtil.functionService;
            case PROCEDURES -> TreeViewUtil.procedureService;
            case PACKAGES -> TreeViewUtil.packageService;
            case TYPES -> TreeViewUtil.objectTypeService;
            case QUEUES -> TreeViewUtil.queueService;
            case JOBS -> TreeViewUtil.schedulerJobService;
            case RECYCLE_BIN -> TreeViewUtil.recycleBinService;
            default -> null;
        };
    }

    public static ObjectFolderKind getObjectFolderKind(TreeItem<TreeData> treeItem) {
        if (treeItem == null || !(treeItem.getValue() instanceof ObjectFolder)) {
            return ObjectFolderKind.UNKNOWN;
        }
        ObjectFolder folder = (ObjectFolder) treeItem.getValue();
        String key = folder.getKindTag();
        if (key != null && !key.isBlank()) {
            try {
                return ObjectFolderKind.valueOf(key);
            } catch (IllegalArgumentException e) {
                return ObjectFolderKind.UNKNOWN;
            }
        }
        TreeItem<TreeData> parent = treeItem.getParent();
        if (parent == null) {
            return ObjectFolderKind.UNKNOWN;
        }
        int index = parent.getChildren().indexOf(treeItem);
        return switch (index) {
            case 0 -> ObjectFolderKind.SYSTEM_TABLE_VIEW;
            case 1 -> ObjectFolderKind.TABLES;
            case 2 -> ObjectFolderKind.VIEWS;
            case 3 -> ObjectFolderKind.INDEXES;
            case 4 -> ObjectFolderKind.SEQUENCES;
            case 5 -> ObjectFolderKind.SYNONYMS;
            case 6 -> ObjectFolderKind.TRIGGERS;
            case 7 -> ObjectFolderKind.FUNCTIONS;
            case 8 -> ObjectFolderKind.PROCEDURES;
            case 9 -> ObjectFolderKind.PACKAGES;
            default -> ObjectFolderKind.UNKNOWN;
        };
    }

    public static boolean isObjectFolder(TreeItem<TreeData> treeItem, ObjectFolderKind kind) {
        return treeItem != null
                && treeItem.getValue() instanceof ObjectFolder
                && getObjectFolderKind(treeItem) == kind;
    }

    public static boolean isLoadableObjectFolder(TreeItem<TreeData> treeItem) {
        ObjectFolderKind kind = getObjectFolderKind(treeItem);
        return kind == ObjectFolderKind.TABLES
                || kind == ObjectFolderKind.VIEWS
                || kind == ObjectFolderKind.INDEXES
                || kind == ObjectFolderKind.SEQUENCES
                || kind == ObjectFolderKind.SYNONYMS
                || kind == ObjectFolderKind.TRIGGERS
                || kind == ObjectFolderKind.FUNCTIONS
                || kind == ObjectFolderKind.PROCEDURES
                || kind == ObjectFolderKind.PACKAGES
                || kind == ObjectFolderKind.TYPES
                || kind == ObjectFolderKind.QUEUES
                || kind == ObjectFolderKind.JOBS
                || kind == ObjectFolderKind.RECYCLE_BIN;
    }

    private static DatabasePlatformResolver resolvePlatformResolver() {
        return DatabasePlatformResolver.getInstance();
    }

    // ---- helpers for the Database branch above ----

    private static void loadSchemaChildren(Connect metaConnect, TreeItem<TreeData> treeItem, CatalogNode catalogValue) {
        final List<Schema> schemas = new ArrayList<>();
        try {
            for (Schema s : withMetadataTimeout(() ->
                    TreeViewUtil.databaseService.getSchemas(metaConnect, catalogValue))) {
                s.setParentDb(catalogValue.getName());
                schemas.add(s);
            }
        } catch (Exception e) {
            if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(se)) {
                TreeNavigator.connectionDisconnected(treeItem);
            } else {
                AppErrorHandler.handle(e);
            }
        }
        Platform.runLater(() -> {
            treeItem.getChildren().clear();
            if (schemas.isEmpty()) {
                treeItem.setExpanded(false);
                return;
            }
            for (Schema schema : schemas) {
                treeItem.getChildren().add(TreeViewBuilder.createTreeItem(schema));
            }
        });
    }

    private static void loadObjectFolders(Connect metaConnect, TreeItem<TreeData> treeItem) {
        ObjectList objectList;
        try {
            CatalogNode database = TreeNavigator.getCurrentDatabase(treeItem);
            objectList = withMetadataTimeout(
                    () -> TreeViewUtil.databaseService.loadObjects(metaConnect, database));
        } catch (Exception e) {
            if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(se)) {
                TreeNavigator.connectionDisconnected(treeItem);
            } else {
                AppErrorHandler.handle(e);
                Platform.runLater(() -> {
                    treeItem.getChildren().clear();
                    treeItem.setExpanded(false);
                });
            }
            return;
        }

        if (objectList.getSuccess()) {
            if (objectList.getInfo() == null) {
                Platform.runLater(() -> {
                    NotificationUtil.showMainNotification(
                            I18n.t("metadata.notice.database_not_found", "未找到当前数据库，数据库已被删除！"));
                    treeItem.getParent().getChildren().remove(treeItem);
                });
            } else {
                Platform.runLater(() -> {
                    CatalogNode refreshedCatalog = (CatalogNode) objectList.getInfo();
                    if (refreshedCatalog instanceof Schema rs
                            && treeItem.getValue() instanceof Schema ts) {
                        rs.setParentDb(ts.getParentDb());
                    }
                    treeItem.setValue(refreshedCatalog);
                    treeItem.getChildren().clear();
                    DatabasePlatform p = TreeNavigator.resolvePlatform(treeItem);
                    List<String> items = objectList.getItems();
                    int i = 0;
                    if (p.supportsSystemTablesFolder()) {
                        ObjectFolder objectFolder = createObjectFolder(ObjectFolderKind.SYSTEM_TABLE_VIEW, p);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    ObjectFolder objectFolder = createObjectFolder(ObjectFolderKind.TABLES);
                    objectFolder.setDescription(items.get(i++).toString());
                    treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    objectFolder = createObjectFolder(ObjectFolderKind.VIEWS);
                    objectFolder.setDescription(items.get(i++).toString());
                    treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    objectFolder = createObjectFolder(ObjectFolderKind.INDEXES);
                    objectFolder.setDescription(items.get(i++).toString());
                    treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    if (p.supportsSequencesFolder()) {
                        objectFolder = createObjectFolder(ObjectFolderKind.SEQUENCES);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.supportsSynonymsFolder()) {
                        objectFolder = createObjectFolder(ObjectFolderKind.SYNONYMS);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    objectFolder = createObjectFolder(ObjectFolderKind.TRIGGERS);
                    objectFolder.setDescription(items.get(i++).toString());
                    treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    if (p.supportsFunctionsFolder()) {
                        objectFolder = createObjectFolder(ObjectFolderKind.FUNCTIONS);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.supportsProceduresFolder()) {
                        objectFolder = createObjectFolder(ObjectFolderKind.PROCEDURES);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.supportsPackages()) {
                        objectFolder = createObjectFolder(ObjectFolderKind.PACKAGES);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.supportsObjectTypesFolder()) {
                        objectFolder = createObjectFolder(ObjectFolderKind.TYPES);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.supportsObjectQueuesFolder()) {
                        objectFolder = createObjectFolder(ObjectFolderKind.QUEUES);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.supportsSchedulerJobsFolder()) {
                        objectFolder = createObjectFolder(ObjectFolderKind.JOBS);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.supportsRecycleBinFolder()) {
                        objectFolder = createObjectFolder(ObjectFolderKind.RECYCLE_BIN);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    loadDatabaseFolderDescriptions(metaConnect, treeItem);
                });
            }
        } else {
            Platform.runLater(() -> {
                treeItem.getChildren().clear();
                treeItem.setExpanded(false);
            });
        }
    }

    /**
     * 对象清单已经显示后再加载文件夹描述。详情失败或超时只保留未补全状态，
     * 不回滚已经显示的对象列表。
     */
    private static void loadObjectFolderDescription(TreeItem<TreeData> treeItem,
                                                    ObjectFolderKind kind,
                                                    MetaObjectService service) {
        TreeNavigator.getMetaConnect(treeItem).executeSqlTask(() -> {
            try {
                ObjectList details = withMetadataTimeout(() -> service.loadObjectDetails(
                        TreeNavigator.getMetaConnect(treeItem),
                        TreeNavigator.getCurrentDatabase(treeItem)));
                if (details == null) {
                    return;
                }
                String description = details.getInfo() == null ? null : String.valueOf(details.getInfo());
                Platform.runLater(() -> {
                    if (treeItem.getValue() instanceof ObjectFolder folder) {
                        if (description != null) {
                            folder.setDescription(description);
                        }
                    }
                    if (details.getItems() != null && !details.getItems().isEmpty()) {
                        treeItem.getChildren().clear();
                        appendObjectFolderChildren(treeItem, kind, details);
                    }
                });
            } catch (Exception ignored) {
                // 描述是渐进增强信息，不能覆盖或清空已经加载的列表。
            }
        });
    }

    private static void loadSystemTableFolderDescription(TreeItem<TreeData> treeItem) {
        TreeNavigator.getMetaConnect(treeItem).executeSqlTask(() -> {
            try {
                ObjectList details = withMetadataTimeout(() ->
                        TreeViewUtil.tableService.loadSystemTables(
                                TreeNavigator.getMetaConnect(treeItem),
                                TreeNavigator.getCurrentDatabase(treeItem)));
                if (details == null) {
                    return;
                }
                String description = details.getInfo() == null
                        ? null : String.valueOf(details.getInfo());
                Platform.runLater(() -> {
                    if (description != null && treeItem.getValue() instanceof ObjectFolder folder) {
                        folder.setDescription(description);
                    }
                    if (details.getItems() != null && !details.getItems().isEmpty()) {
                        treeItem.getChildren().clear();
                        for (Object item : details.getItems()) {
                            if (item instanceof TreeData data) {
                                treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(data));
                            }
                        }
                    }
                });
            } catch (Exception ignored) {
                // 列表已经可用，系统对象详情加载失败不影响树展示。
            }
        });
    }

    private static void loadDatabaseFolderDescriptions(Connect metaConnect, TreeItem<TreeData> treeItem) {
        TreeNavigator.getMetaConnect(treeItem).executeSqlTask(() -> {
            try {
                ObjectList details = withMetadataTimeout(() ->
                        TreeViewUtil.databaseService.loadObjectDetails(
                                metaConnect, TreeNavigator.getCurrentDatabase(treeItem)));
                List items = details == null ? null : details.getItems();
                if (items == null || items.isEmpty()) {
                    return;
                }
                List<String> descriptions = new ArrayList<>();
                for (Object item : items) {
                    descriptions.add(item == null ? "" : item.toString());
                }
                Platform.runLater(() -> {
                    int index = 0;
                    for (TreeItem<TreeData> child : treeItem.getChildren()) {
                        if (!(child.getValue() instanceof ObjectFolder folder)
                                || index >= descriptions.size()) {
                            continue;
                        }
                        folder.setDescription(descriptions.get(index++));
                    }
                });
            } catch (Exception ignored) {
                // 数据库库/模式节点和各文件夹名称已经可见，描述超时无需阻塞树。
            }
        });
    }

    private static <T> T withMetadataTimeout(MetadataWork<T> work) throws Exception {
        try (MetadataLoadTimeout ignored = MetadataLoadTimeout.start()) {
            return work.run();
        }
    }

    @FunctionalInterface
    private interface MetadataWork<T> {
        T run() throws Exception;
    }
}
