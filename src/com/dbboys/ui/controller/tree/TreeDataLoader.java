package com.dbboys.ui.controller.tree;

import com.dbboys.core.PlatformCapability;import com.dbboys.ui.treemodel.*;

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
import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.ui.dialog.PopupWindowUtil;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.infra.util.SqlErrorUtil;
import com.dbboys.model.*;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.scene.control.TreeItem;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;



public class TreeDataLoader {
    private static final Logger log = LogManager.getLogger(TreeDataLoader.class);
    private static final Comparator<TreeData> METADATA_OBJECT_ORDER =
            Comparator.comparing((TreeData data) -> sortableName(data), String.CASE_INSENSITIVE_ORDER)
                    .thenComparing((TreeData data) -> sortableName(data));

    private static final Map<TreeItem<TreeData>, Integer> OBJECT_ENHANCEMENT_GENERATIONS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final AtomicInteger NEXT_OBJECT_ENHANCEMENT_GENERATION =
            new AtomicInteger();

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
                              java.sql.Connection metaConnection = TreeViewUtil.connectionService
                                      .getConnectionWithSessionInit(connect);
                              connect.setConnWithKeepAlive(metaConnection);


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
                            AppExecutor.runAsync(() -> {
                                Connect runtimeProbe = new Connect(connect);
                                try {
                                    TreeViewUtil.connectionService.refreshRuntimeConnectInfo(runtimeProbe);
                                    Platform.runLater(() -> {
                                        connect.setInfo(runtimeProbe.getInfo());
                                        connect.setDbversion(runtimeProbe.getDbversion());
                                        connect.setDrivermd5(runtimeProbe.getDrivermd5());
                                    });
                                } catch (Exception infoError) {
                                    log.warn("Refresh runtime connect info failed after tree expansion", infoError);
                                }
                            });
                        } catch (SQLException e) {
                            Platform.runLater(() -> {
                                treeItem.getChildren().clear();
                                treeItem.setExpanded(false);
                            });
                            if (connect.getConn() != null) {
                                try { connect.getConn().close(); } catch (SQLException ignored) {
                                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                                }
                                connect.setConn(null);
                            }
                            AppErrorHandler.handle(e);
                        }
                        catch (Exception e) {
                            if (connect.getConn() != null) {
                                try { connect.getConn().close(); } catch (SQLException ignored) {
                                    log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                                }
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
                              if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(TreeNavigator.getMetaConnect(treeItem), se)) {
                                  TreeNavigator.connectionDisconnected(treeItem);
                              } else {
                                  AppErrorHandler.handle(e);
                              }
                          }
                        //查询到结果后删除loading节点
                        Connect metaConnect = TreeNavigator.getMetaConnect(treeItem);
                        String dbType = metaConnect != null ? metaConnect.getDbtype() : null;
                        databases.removeIf(db -> db == null
                                || !com.dbboys.infra.config.SystemMetadataFilter.shouldInclude(dbType, db.getName()));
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
                              if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(TreeNavigator.getMetaConnect(treeItem), se)) {
                                  TreeNavigator.connectionDisconnected(treeItem);
                              } else {
                                  AppErrorHandler.handle(e);
                              }
                          }
                          sortByName(users);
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
                            if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(TreeNavigator.getMetaConnect(treeItem), se)) {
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
                            if (treeItem.getValue() instanceof ObjectFolder folder) {
                                folder.setDescription(loadedReferences.size()
                                        + I18n.t("treecell.count_unit", "个"));
                            }
                            if (loadedReferences.isEmpty()) {
                                treeItem.setExpanded(false);
                                return;
                            }
                            for (MetadataObjectRef reference : loadedReferences) {
                                SysTable table = new SysTable(reference.name());
                                table.setTableTypeCode(reference.parent());
                                treeItem.getChildren().add(TreeViewBuilder.createLeafTreeItem(table));
                            }
                            sortTreeItemsByName(treeItem.getChildren());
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
                            if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(TreeNavigator.getMetaConnect(treeItem), se)) {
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
                            if (treeItem.getValue() instanceof ObjectFolder folder) {
                                folder.setDescription(loadedReferences.size()
                                        + I18n.t("treecell.count_unit", "个"));
                            }
                            if (loadedReferences.isEmpty()) {
                                treeItem.setExpanded(false);
                                return;
                            }
                            appendReferenceChildren(treeItem, kind, loadedReferences);
                        });
                        loadObjectEnhancements(treeItem, kind, service);
                    });
        }else if(treeItem.getValue() instanceof DBPackage){
            TreeNavigator.getMetaConnect(treeItem).executeSqlTask(
                    () -> {
                        String packageDDL = "";
                        try {
                            //Object parentValue = treeItem.getParent() == null ? null : treeItem.getParent().getValue();
                            packageDDL = TreeViewUtil.packageService.getDDL(TreeNavigator.getMetaConnect(treeItem), TreeNavigator.getCurrentDatabase(treeItem),treeItem.getValue().getName());
                    
                        } catch (Exception e) {
                            if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(TreeNavigator.getMetaConnect(treeItem), se)) {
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
                            members.sort(Comparator
                                    .comparing((SqlParserUtil.PackageMember member) ->
                                                    sortableName(member.getName()),
                                            String.CASE_INSENSITIVE_ORDER)
                                    .thenComparing((SqlParserUtil.PackageMember member) ->
                                            sortableName(member.getName())));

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
        List<TreeItem<TreeData>> children = new ArrayList<>();
        List items = objectList == null ? null : objectList.getItems();
        if (items != null) {
            for (Object value : items) {
                if (!(value instanceof TreeData data)) {
                    continue;
                }
                children.add(kind == ObjectFolderKind.PACKAGES
                        ? TreeViewBuilder.createTreeItem(data)
                        : TreeViewBuilder.createLeafTreeItem(data));
            }
        }
        // 一次性替换，避免数千个 TreeItem 逐个 add 触发重复树结构事件。
        sortTreeItemsByName(children);
        treeItem.getChildren().setAll(children);
    }

    private static void appendReferenceChildren(TreeItem<TreeData> treeItem,
                                                ObjectFolderKind kind,
                                                List<MetadataObjectRef> references) {
        List<TreeItem<TreeData>> children = new ArrayList<>(references.size());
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
            children.add(child);
        }
        sortTreeItemsByName(children);
        treeItem.getChildren().setAll(children);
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
                log.error("Exception caught and handled by fallback (no rethrow)", e);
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

    private static String sortableName(TreeData data) {
        return data == null ? "" : sortableName(data.getName());
    }

    private static String sortableName(TreeItem<TreeData> item) {
        return item == null ? "" : sortableName(item.getValue());
    }

    private static String sortableName(String name) {
        return name == null ? "" : name.trim();
    }

    private static <T extends TreeData> void sortByName(List<T> items) {
        if (items == null || items.size() < 2) {
            return;
        }
        items.sort(METADATA_OBJECT_ORDER);
    }

    private static void sortTreeItemsByName(List<TreeItem<TreeData>> items) {
        if (items == null || items.size() < 2) {
            return;
        }
        items.sort(Comparator.comparing(
                        (TreeItem<TreeData> item) -> sortableName(item),
                        String.CASE_INSENSITIVE_ORDER)
                .thenComparing((TreeItem<TreeData> item) -> sortableName(item)));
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
            if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(TreeNavigator.getMetaConnect(treeItem), se)) {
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
            if (e instanceof SQLException se && SqlErrorUtil.isDisconnectError(TreeNavigator.getMetaConnect(treeItem), se)) {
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
                    if (p.has(PlatformCapability.SUPPORTS_SYSTEM_TABLES_FOLDER)) {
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
                    if (p.has(PlatformCapability.SUPPORTS_SEQUENCES_FOLDER)) {
                        objectFolder = createObjectFolder(ObjectFolderKind.SEQUENCES);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.has(PlatformCapability.SUPPORTS_SYNONYMS_FOLDER)) {
                        objectFolder = createObjectFolder(ObjectFolderKind.SYNONYMS);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    objectFolder = createObjectFolder(ObjectFolderKind.TRIGGERS);
                    objectFolder.setDescription(items.get(i++).toString());
                    treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    if (p.has(PlatformCapability.SUPPORTS_FUNCTIONS_FOLDER)) {
                        objectFolder = createObjectFolder(ObjectFolderKind.FUNCTIONS);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.has(PlatformCapability.SUPPORTS_PROCEDURES_FOLDER)) {
                        objectFolder = createObjectFolder(ObjectFolderKind.PROCEDURES);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.has(PlatformCapability.SUPPORTS_PACKAGES)) {
                        objectFolder = createObjectFolder(ObjectFolderKind.PACKAGES);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.has(PlatformCapability.SUPPORTS_OBJECT_TYPES_FOLDER)) {
                        objectFolder = createObjectFolder(ObjectFolderKind.TYPES);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.has(PlatformCapability.SUPPORTS_OBJECT_QUEUES_FOLDER)) {
                        objectFolder = createObjectFolder(ObjectFolderKind.QUEUES);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.has(PlatformCapability.SUPPORTS_SCHEDULER_JOBS_FOLDER)) {
                        objectFolder = createObjectFolder(ObjectFolderKind.JOBS);
                        objectFolder.setDescription(items.get(i++).toString());
                        treeItem.getChildren().add(TreeViewBuilder.createTreeItem(objectFolder));
                    }
                    if (p.has(PlatformCapability.SUPPORTS_RECYCLE_BIN_FOLDER)) {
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
     * 名称列表先显示；行数、大小、创建时间、注释等对象级详情独立异步补全。
     * 替换 TreeItem 的 value 而不是重建节点，保持展开状态和选择不变。
     */
    private static void loadObjectEnhancements(TreeItem<TreeData> treeItem,
                                               ObjectFolderKind kind,
                                               MetaObjectService service) {
        int generation = NEXT_OBJECT_ENHANCEMENT_GENERATION.incrementAndGet();
        synchronized (OBJECT_ENHANCEMENT_GENERATIONS) {
            OBJECT_ENHANCEMENT_GENERATIONS.put(treeItem, generation);
        }
        AppExecutor.runAsync(() -> {
            try {
                ObjectList full = withMetadataTimeout(() -> service.loadObjectItemDetails(
                        TreeNavigator.getMetaConnect(treeItem),
                        TreeNavigator.getCurrentDatabase(treeItem)));
                if (full == null || full.getItems() == null || full.getItems().isEmpty()) {
                    return;
                }
                java.util.Map<String, TreeData> byName = new java.util.HashMap<>();
                for (Object value : full.getItems()) {
                    if (value instanceof TreeData data
                            && data.getName() != null && !data.getName().isBlank()) {
                        byName.put(objectDetailKey(kind, data), data);
                    }
                }
                Platform.runLater(() -> {
                    Integer currentGeneration;
                    synchronized (OBJECT_ENHANCEMENT_GENERATIONS) {
                        currentGeneration = OBJECT_ENHANCEMENT_GENERATIONS.get(treeItem);
                    }
                    if (!Integer.valueOf(generation).equals(currentGeneration)
                            || !treeItem.isExpanded()) {
                        return;
                    }
                    for (TreeItem<TreeData> child : treeItem.getChildren()) {
                        TreeData current = child.getValue();
                        if (current == null || current.getName() == null) {
                            continue;
                        }
                        TreeData detailed = byName.get(objectDetailKey(kind, current));
                        if (detailed != null) {
                            child.setValue(detailed);
                        }
                    }
                });
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                // 对象名称和文件夹描述已经可用，详情失败不回滚列表。
            }
        });
    }

    private static String objectDetailKey(ObjectFolderKind kind, TreeData data) {
        String name = data.getName().trim().toLowerCase(Locale.ROOT);
        String parent = "";
        if (kind == ObjectFolderKind.INDEXES && data instanceof Index index) {
            parent = index.getTableName();
            if (parent == null || parent.isBlank()) {
                parent = index.getTabname();
            }
        } else if (kind == ObjectFolderKind.TRIGGERS && data instanceof Trigger trigger) {
            parent = trigger.getTableName();
        }
        return (parent == null ? "" : parent.trim().toLowerCase(Locale.ROOT))
                + '\u0000' + name;
    }

    private static void loadSystemTableFolderDescription(TreeItem<TreeData> treeItem) {
        AppExecutor.runAsync(() -> {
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
                        sortTreeItemsByName(treeItem.getChildren());
                    }
                });
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                // 列表已经可用，系统对象详情加载失败不影响树展示。
            }
        });
    }

    private static void loadDatabaseFolderDescriptions(Connect metaConnect, TreeItem<TreeData> treeItem) {
        CatalogNode database = TreeNavigator.getCurrentDatabase(treeItem);
        AppExecutor.runAsync(() -> {
            try {
                withMetadataTimeout(() -> {
                    TreeViewUtil.databaseService.loadObjectFolderCountsProgressively(
                            metaConnect, database, (folderIndex, description) -> {
                                if (description == null || description.isBlank()) {
                                    return;
                                }
                                Platform.runLater(() ->
                                        updateObjectFolderDescription(treeItem, folderIndex, description));
                            });
                    return null;
                });
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        });
    }

    private static void updateObjectFolderDescription(TreeItem<TreeData> treeItem,
                                                      int targetIndex,
                                                      String description) {
        int folderIndex = 0;
        for (TreeItem<TreeData> child : treeItem.getChildren()) {
            if (!(child.getValue() instanceof ObjectFolder folder)) {
                continue;
            }
            if (folderIndex++ == targetIndex) {
                folder.setDescription(description);
                return;
            }
        }
    }

    private static <T> T withMetadataTimeout(MetadataWork<T> work) throws Exception {
        MetadataLoadTimeout timeout = MetadataLoadTimeout.start();
        try {
            return work.run();
        } catch (Exception e) {
            if (timeout.isExpired()) {
                throw new SQLTimeoutException(
                        "metadata load exceeded " + MetadataLoadTimeout.TIMEOUT_SECONDS
                                + " seconds", "HYT00", e);
            }
            throw e;
        } finally {
            timeout.close();
        }
    }

    @FunctionalInterface
    private interface MetadataWork<T> {
        T run() throws Exception;
    }
}
