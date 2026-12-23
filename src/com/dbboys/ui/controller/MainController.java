package com.dbboys.ui.controller;

import com.dbboys.app.AppExecutor;
import com.dbboys.service.BackgroundSqlService;
import com.dbboys.model.TreeData;
import com.dbboys.ui.treemodel.SshFolder;
import com.dbboys.ui.util.TabpaneUtil;
import com.dbboys.infra.ssh.SshTunnelUtil;
import com.dbboys.ui.util.SnapshotUtil;
import com.dbboys.ui.util.MenuItemUtil;

import com.dbboys.app.*;
import com.dbboys.infra.db.LocalDbRepository;
import com.dbboys.model.SshConnect;
import com.dbboys.ui.component.*;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.*;
import com.dbboys.search.MarkdownUtil;
import com.dbboys.search.MarkdownSearchUtil;
import com.dbboys.infra.config.UpgradeUtil;
import com.dbboys.infra.config.ConfigManager;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.dialog.PopupWindowUtil;
import com.dbboys.ui.dialog.PreferencesDialog;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.icon.DatabaseConnectionIcons;
import com.dbboys.remote.wizard.RemoteEnvCheckWizard;
import com.dbboys.app.RemoteDatabaseProviders;
import com.dbboys.ui.controller.tree.TreeViewUtil;
import com.dbboys.model.*;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;


public class MainController {
    private static final Logger log = LogManager.getLogger(MainController.class);
    private static final int MAX_RECENT_FILES = 10;

    private AiController aiController;

    @FXML
    private StackPane root;
    @FXML
    public VBox mainVBox;
    @FXML
    public TabPane treeviewTabPane;
    @FXML
    public CustomTreeviewTab connectTab;
    @FXML
    public CustomTreeviewTab sshTab;
    @FXML
    public CustomTreeviewTab migrationTab;
    @FXML
    public Button create_migration_task;
    @FXML
    public CustomUserTextField migrationSearchTextField;
    @FXML
    public Button migrationSearchButton;
    @FXML
    public TreeView<TreeData> migrationTreeView;
    @FXML
    public CustomTreeviewTab markdownTab;
    @FXML
    public CustomTreeviewTab aiTab;
    @FXML
    public VBox aiTabVBox;
    @FXML
    public ScrollPane aiChatScrollPane;
    @FXML
    public VBox aiChatMessages;
    @FXML
    public CustomUserTextarea aiInputField;
    @FXML
    public Button aiSendButton;
    @FXML
    public ChoiceBox<String> aiModelChoiceBox;
    @FXML
    public Button aiSettingsButton;
    @FXML
    public Button aiMemoryToggleButton;

    @FXML
    private Menu menuFile;
    @FXML
    private CustomShortcutMenuItem menuFileAddFolder;
    @FXML
    private CustomShortcutMenuItem menuFileAddSshFolder;
    @FXML
    private CustomShortcutMenuItem menuFileAddMigrationFolder;
    @FXML
    private CustomShortcutMenuItem menuFileNewConnection;
    @FXML
    private CustomShortcutMenuItem menuFileDisconnectAll;
    @FXML
    private CustomShortcutMenuItem menuFileOpenSql;
    @FXML
    private Menu menuFileRecent;
    @FXML
    private Menu menuConfig;
    @FXML
    private CustomShortcutMenuItem menuConfigCheckEnv;
    @FXML
    private Menu menuConfigInformix;
    @FXML
    private CustomShortcutMenuItem menuConfigInstallInformix;
    @FXML
    private CustomShortcutMenuItem menuConfigUninstallInformix;
    @FXML
    private Menu menuConfigMysql;
    @FXML
    private CustomShortcutMenuItem menuConfigInstallMysql;
    @FXML
    private CustomShortcutMenuItem menuConfigUninstallMysql;
    @FXML
    private Menu menuConfigGbase;
    @FXML
    private CustomShortcutMenuItem menuConfigInstallGbase;
    @FXML
    private CustomShortcutMenuItem menuConfigUninstallGbase;
    @FXML
    private CustomShortcutMenuItem menuConfigGbaseOnlog;
    @FXML
    private CustomShortcutMenuItem menuConfigGbaseInspection;
    @FXML
    private CustomShortcutMenuItem menuConfigGbaseExportScript;
    @FXML
    private CustomShortcutMenuItem menuConfigGbaseDeepInspection;
    @FXML
    private Menu menuConfigOracle;
    @FXML
    private CustomShortcutMenuItem menuConfigInstallOracle;
    @FXML
    private CustomShortcutMenuItem menuConfigUninstallOracle;
    @FXML
    private Menu menuConfigDameng;
    @FXML
    private CustomShortcutMenuItem menuConfigInstallDameng;
    @FXML
    private CustomShortcutMenuItem menuConfigUninstallDameng;
    @FXML
    private Menu menuConfigPostgresql;
    @FXML
    private CustomShortcutMenuItem menuConfigInstallPostgresql;
    @FXML
    private CustomShortcutMenuItem menuConfigUninstallPostgresql;
    @FXML
    private Menu menuConfigKingbase;
    @FXML
    private CustomShortcutMenuItem menuConfigInstallKingbase;
    @FXML
    private CustomShortcutMenuItem menuConfigUninstallKingbase;
    @FXML
    private Menu menuConfigGbase8c;
    @FXML
    private CustomShortcutMenuItem menuConfigInstallGbase8c;
    @FXML
    private CustomShortcutMenuItem menuConfigUninstallGbase8c;
    @FXML
    private Menu menuConfigOpengauss;
    @FXML
    private CustomShortcutMenuItem menuConfigInstallOpengauss;
    @FXML
    private CustomShortcutMenuItem menuConfigUninstallOpengauss;
    @FXML
    private Menu menuSettings;
    @FXML
    private Menu menuSettingsLanguage;
    @FXML
    private CustomShortcutMenuItem menuSettingsLanguageZh;
    @FXML
    private CustomShortcutMenuItem menuSettingsLanguageEn;
    @FXML
    private CustomShortcutMenuItem menuSettingsLanguageZhTw;
    @FXML
    private Menu menuSettingsTheme;
    @FXML
    private CustomShortcutMenuItem menuSettingsThemeDark;
    @FXML
    private CustomShortcutMenuItem menuSettingsThemeLight;
    @FXML
    private CustomShortcutMenuItem menuSettingsReset;
    @FXML
    private CustomShortcutMenuItem menuSettingsPreferences;
    @FXML
    private Menu menuHelp;
    @FXML
    private CustomShortcutMenuItem menuHelpAbout;
    @FXML
    private CustomShortcutMenuItem menuHelpCompatibilityList;
    @FXML
    private CustomShortcutMenuItem menuHelpCommunity;
    @FXML
    private CustomShortcutMenuItem menuHelpCheckUpdate;
    @FXML
    private Label appLogoLabel;
    @FXML
    public CustomUserTextField connectSearchTextField;
    @FXML
    public CustomUserTextField markdownSearchTextField;
    @FXML
    public Button create_connect;
    public Button leftPreferencesButton;
    @FXML
    public Button create_ssh;
    @FXML
    public CustomUserTextField sshSearchTextField;
    @FXML
    public TreeView<TreeData> sshTreeView;
    @FXML
    public Button sshSearchButton;
    @FXML
    public Button connectSearchButton;
    @FXML
    public Button markdownSearchButton;
    @FXML
    public TreeView<TreeData> databaseMetaTreeView;
    @FXML
    public SplitPane connectSplitPane;
    @FXML
    public TreeView<File> scriptsTreeView;
    @FXML
    public StackPane scriptsTreeStackPane;
    @FXML
    public Button scriptsRefreshButton;
    @FXML
    private Label scriptsTitleLabel;
    @FXML
    public Button scriptsToggleButton;
    @FXML
    public HBox scriptsTitleBar;
    @FXML
    public VBox markdownTreeViewVBox;
    @FXML
    public CustomShortcutMenuItem newSqlFileMenuItem;
    @FXML
    public SplitPane mainSplitPane;
    @FXML
    public TabPane sqlTabPane;
    @FXML
    public StackPane noticePane;
    @FXML
    public HBox statusHBox;
    @FXML
    public Button statusBackSqlStopButton;
    @FXML
    public Label statusBackSqlCountLabel;
    @FXML
    public Button statusBackSqlListButton;
    @FXML
    public ImageView statusBackSqlProgress;
    @FXML
    public Button snapshotRootButton;
    @FXML
    private Label doubleClickNewSqlLabel;
    @FXML
    public StackPane rebuildMarkdownIndexButton_stackpane;
    @FXML
    public Button rebuildMarkdownIndexButton;
    @FXML
    public StackPane markdownSearchIconStackPane;
    @FXML
    public StackPane downloadStackPane;
    @FXML
    public javafx.scene.layout.HBox statusRightGroupHBox;

    //public Connect sqlConnect=new Connect();

    public void initialize() {
        //UpgradeUtil.initDefaultConfig();  //初始化
        Main.loadProgressBar.setProgress(0.2);
        initMarkdownIndex(false);
        Main.loadProgressBar.setProgress(0.4);
        initI18nBindings();
        setupMainIcons();
        Main.loadProgressBar.setProgress(0.5);
        initDownloadVisibility();
        initSidebarTabs();
        initSidebarSearch();
        Main.loadProgressBar.setProgress(0.6);
        initMarkdownPanel();
        initAiPanel();
        initSqlTabInteractions();
        installMenuActions();
        Main.loadProgressBar.setProgress(0.7);
        initSplitPaneResizeBehavior();
        initTreeView();
        initScriptsTreeView();
        initSshTreeView();
        initMigrationTreeView();
        initStatusBar();
        Main.loadProgressBar.setProgress(0.8);
        initBackgroundTasks();
        Main.loadProgressBar.setProgress(1);
    }
    //初始化界面完成




    private void initMarkdownIndex(boolean isNeedNotice){
        Path dataDir = Paths.get("index");
        if (Files.notExists(dataDir)) {
            MarkdownSearchUtil.buildIndex(isNeedNotice);
        } 
    }

    private void initDownloadVisibility() {
        //如果没有下载，界面不显示
        downloadStackPane.visibleProperty().bind(
                Bindings.size(downloadStackPane.getChildren()).greaterThan(0)
        );
        downloadStackPane.managedProperty().bind(downloadStackPane.visibleProperty());
        if (statusRightGroupHBox != null) {
            statusRightGroupHBox.setMaxWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
            StackPane.setAlignment(statusRightGroupHBox, Pos.CENTER_RIGHT);
        }
    }

    private void setupMainIcons() {
        appLogoLabel.setGraphic(IconFactory.imageView(IconPaths.MAIN_LOGO, 18, 18, false));
        menuFileAddFolder.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_ADD_FOLDER, 0.65));
        menuFileAddSshFolder.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_ADD_FOLDER, 0.65));
        menuFileAddMigrationFolder.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_ADD_FOLDER, 0.65));
        menuFileNewConnection.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_NEW_CONNECTION, 0.65));
        menuFileDisconnectAll.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_DISCONNECT_ALL, 0.6));
        newSqlFileMenuItem.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_NEW_SQL, 0.55));
        menuFileOpenSql.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_OPEN_SQL, 0.62));
        menuConfigCheckEnv.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_CHECK_ENV, 0.5));
        menuConfigInformix.setGraphic(DatabaseConnectionIcons.createDatabaseTypeGraphic("INFORMIX"));

        menuConfigInstallInformix.setGraphic(null);
        menuConfigUninstallInformix.setGraphic(null);
        menuConfigMysql.setGraphic(DatabaseConnectionIcons.createDatabaseTypeGraphic("MYSQL"));
        menuConfigInstallMysql.setGraphic(null);
        menuConfigUninstallMysql.setGraphic(null);
        menuConfigGbase.setGraphic(DatabaseConnectionIcons.createDatabaseTypeGraphic("GBASE 8S"));
        menuConfigInstallGbase.setGraphic(null);
        menuConfigUninstallGbase.setGraphic(null);
        menuConfigGbaseOnlog.setGraphic(null);
        menuConfigGbaseInspection.setGraphic(null);
        menuConfigGbaseExportScript.setGraphic(null);
        menuConfigGbaseDeepInspection.setGraphic(null);
        menuConfigOracle.setGraphic(DatabaseConnectionIcons.createDatabaseTypeGraphic("ORACLE"));
        menuConfigInstallOracle.setGraphic(null);
        menuConfigUninstallOracle.setGraphic(null);
        menuConfigDameng.setGraphic(DatabaseConnectionIcons.createDatabaseTypeGraphic("DAMENG"));
        menuConfigInstallDameng.setGraphic(null);
        menuConfigUninstallDameng.setGraphic(null);
        menuConfigPostgresql.setGraphic(DatabaseConnectionIcons.createDatabaseTypeGraphic("POSTGRESQL"));
        menuConfigInstallPostgresql.setGraphic(null);
        menuConfigUninstallPostgresql.setGraphic(null);
        menuConfigKingbase.setGraphic(DatabaseConnectionIcons.createDatabaseTypeGraphic("KINGBASE"));
        menuConfigInstallKingbase.setGraphic(null);
        menuConfigUninstallKingbase.setGraphic(null);
        menuConfigGbase8c.setGraphic(DatabaseConnectionIcons.createDatabaseTypeGraphic("GBASE 8C"));
        menuConfigInstallGbase8c.setGraphic(null);
        menuConfigUninstallGbase8c.setGraphic(null);
        menuConfigOpengauss.setGraphic(DatabaseConnectionIcons.createDatabaseTypeGraphic("OPENGAUSS"));
        menuConfigInstallOpengauss.setGraphic(null);
        menuConfigUninstallOpengauss.setGraphic(null);
        menuSettingsLanguage.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_LANGUAGE, 0.68));
        menuSettingsTheme.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_THEME, 0.68));
        menuSettingsReset.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_RESET, 0.6));
        menuSettingsPreferences.setGraphic(IconFactory.group(IconPaths.METADATA_ONCONFIG_ITEM, 0.496));
        if (leftPreferencesButton != null) {
            SVGPath prefIcon = new SVGPath();
            prefIcon.setContent(IconPaths.METADATA_ONCONFIG_ITEM);
            prefIcon.setScaleX(0.52);
            prefIcon.setScaleY(0.52);
            prefIcon.getStyleClass().add("preferences-nav-icon");
            leftPreferencesButton.setGraphic(new Group(prefIcon));
            leftPreferencesButton.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
            leftPreferencesButton.setText("");
        }
        menuHelpAbout.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_HELP, 0.6));
        menuHelpCompatibilityList.setGraphic(IconFactory.group(IconPaths.MAIN_STATUS_LIST, 0.45));
        menuHelpCommunity.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_COMMUNITY, 0.5));
        menuHelpCheckUpdate.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_HOME, 0.5));

        create_connect.setGraphic(sidebarActionGroup(IconPaths.MAIN_ADD_CONNECT));
        create_ssh.setGraphic(sidebarActionGroup(IconPaths.MAIN_ADD_CONNECT));
        create_migration_task.setGraphic(sidebarActionGroup(IconPaths.MAIN_ADD_CONNECT));
        connectSearchButton.setGraphic(sidebarActionGroup(IconPaths.MAIN_SEARCH));
        sshSearchButton.setGraphic(sidebarActionGroup(IconPaths.MAIN_SEARCH));
        migrationSearchButton.setGraphic(sidebarActionGroup(IconPaths.MAIN_SEARCH));
        rebuildMarkdownIndexButton.setGraphic(sidebarActionGroup(IconPaths.MAIN_REBUILD));
        markdownSearchButton.setGraphic(sidebarActionGroup(IconPaths.MAIN_SEARCH));
        statusBackSqlStopButton.setGraphic(IconFactory.groupFixedColor(IconPaths.SQL_STOP, 0.55, IconFactory.stopColor()));
        statusBackSqlListButton.setGraphic(IconFactory.group(IconPaths.MAIN_STATUS_LIST, 0.45));
        statusBackSqlProgress.setImage(new Image(IconPaths.LOADING_GIF));
        statusBackSqlProgress.setFitWidth(10);
        statusBackSqlProgress.setFitHeight(10);
        statusBackSqlProgress.setPreserveRatio(true);
        snapshotRootButton.setGraphic(IconFactory.group(IconPaths.MAIN_SNAPSHOT, 0.35));
        if (aiSettingsButton != null) {
            aiSettingsButton.setText("");
            aiSettingsButton.setGraphic(IconFactory.group(IconPaths.METADATA_ONCONFIG_ITEM, 0.416));
        }
    }

    private static Group sidebarActionGroup(String path) {
        return sidebarActionGroup(path, 0.65);
    }

    private static Group sidebarActionGroup(String path, double scale) {
        SVGPath icon = IconFactory.create(path, scale);
        icon.getStyleClass().add("sidebar-action-icon");
        return new Group(icon);
    }

    private void initSqlTabInteractions() {
        //拖动表或视图响应
        sqlTabPane.setOnDragOver(event -> {
            if (event.getGestureSource() != sqlTabPane && event.getDragboard().hasString()) {
                Dragboard db = event.getDragboard();
                String payload = db.getString();
                if (("DATABASEOBJECTDRAG".equals(payload))
                        || payload.startsWith("MIGRATIONTASKDRAG;")
                        || MarkdownUtil.sourceTreeItems == null
                        || (MarkdownUtil.sourceTreeItems.size() == 1
                            && !new File(payload.replace(";", "")).isDirectory())) {
                    event.acceptTransferModes(TransferMode.COPY_OR_MOVE);
                }
            }
            event.consume();
        });

        sqlTabPane.setOnDragDropped(event -> {
            Dragboard db = event.getDragboard();
            if (db.hasString()) {  //拖入表或库
                event.setDropCompleted(true);
                if(db.getString().startsWith("MIGRATIONTASKDRAG;")){
                    //拖入迁移任务：打开任务明细 tab
                    openMigrationTaskTabById(db.getString().substring("MIGRATIONTASKDRAG;".length()));
                }else if(!db.getString().equals("DATABASEOBJECTDRAG")){
                    if(db.getString().endsWith(".md")){
                        TabpaneUtil.addCustomMarkdownTab(new File(db.getString()),false);
                    }else{
                        NotificationUtil.showMainNotification(I18n.t("main.notice.unsupported_markdown_file"));
                    }
                }

            }else{
                event.setDropCompleted(false);
            }
            event.consume();
        });
        //拖动表或视图响应结束

        //切换tab时，sql编辑器获取焦点，以确保响应各类鼠标事件
        sqlTabPane.getSelectionModel().selectedItemProperty().addListener((observable, oldTab, newTab) -> {
            if (newTab != null) {
                if(newTab instanceof CustomSqlTab){
                    Platform.runLater(() -> {
                        ((CustomSqlTab)newTab).sqlTabController.sqlEditCodeArea.requestFocus();                        // 可选：将光标移动到文本末尾
                    });
                } else if (newTab instanceof CustomSshTab) {
                    Platform.runLater(() -> {
                        ((CustomSshTab)newTab).controller.requestFocus();
                    });
                }
            }
        });

        sqlTabPane.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY &&event.getClickCount() == 2) {
                TabpaneUtil.addCustomSqlTab(null);
            }
        });

        /*tab溢出下拉菜单项默认解析助记符，会把标题中的"_"吞掉，在菜单弹出时统一关闭*/
        Window.getWindows().addListener((ListChangeListener<Window>) change -> {
            while (change.next()) {
                for (Window window : change.getAddedSubList()) {
                    if (window instanceof ContextMenu contextMenu) {
                        Node ownerNode = contextMenu.getOwnerNode();
                        if (ownerNode != null && ownerNode.getStyleClass().contains("tab-down-button")) {
                            //关闭菜单项的助记符解析，之后新建的菜单标签会继承该值
                            contextMenu.getItems().forEach(item -> item.setMnemonicParsing(false));
                            //已生成的菜单标签在构造时拷贝了旧值，需要同步关闭（会立即重算显示文本）
                            contextMenu.getScene().getRoot().lookupAll(".label").forEach(node -> {
                                if (node instanceof Labeled labeled) {
                                    labeled.setMnemonicParsing(false);
                                }
                            });
                        }
                    }
                }
            }
        });
    }

    private void initSidebarTabs() {
        //左侧连接面板与知识库面板
        // 标题文本与提示由国际化绑定管理

        markdownTab.titleToggle.setOnContextMenuRequested(event -> {
            if(markdownTab.titleToggle.isSelected()){
                MarkdownUtil.treeView.getSelectionModel().clearSelection();
                MarkdownUtil.contextMenu.show(markdownTab.titleToggle, event.getScreenX(), event.getScreenY());
            }
        });
        // tooltip is bound in initI18nBindings
        markdownTab.titleToggleIcon.setContent(IconPaths.MARKDOWN_TAB_TOGGLE);

        sshTab.titleToggleIcon.setContent(IconPaths.SSH_TAB_TOGGLE);
        sshTab.titleToggleIcon.setScaleX(0.66);
        sshTab.titleToggleIcon.setScaleY(0.66);

        aiTab.titleToggleIcon.setContent(IconPaths.AI_TAB_TOGGLE);

        migrationTab.titleToggleIcon.setContent(IconPaths.MIGRATION_TAB_TOGGLE);
        migrationTab.titleToggleIcon.setScaleX(0.82);
        migrationTab.titleToggleIcon.setScaleY(0.82);



        //左侧tabpane默认选中上次关闭前tab，没有配置则默认第一个tab
        int defaultIndex = 0;
        int preferredIndex = defaultIndex;
        String preferredIndexStr = ConfigManager.getProperty("DEFAULT_LISTVIEW_TAB", String.valueOf(defaultIndex));
        if (preferredIndexStr != null) {
            try {
                preferredIndex = Integer.parseInt(preferredIndexStr);
            } catch (NumberFormatException e) {
                preferredIndex = defaultIndex;
            }
        }
        if (!treeviewTabPane.getTabs().isEmpty()) {
            if (preferredIndex < 0 || preferredIndex >= treeviewTabPane.getTabs().size()) {
                preferredIndex = defaultIndex;
            }
            Tab tab = treeviewTabPane.getTabs().get(preferredIndex);
            treeviewTabPane.getSelectionModel().select(tab);
            ((CustomTreeviewTab) tab).titleToggle.setSelected(true);
            Platform.runLater(() -> mainSplitPane.setDividerPositions(AppState.getSplit1Pos()));
        }
    }

    private void initSidebarSearch() {
        //搜索事件
        HBox.setHgrow(connectSearchTextField, Priority.ALWAYS);
        HBox.setHgrow(sshSearchTextField, Priority.ALWAYS);
        HBox.setHgrow(migrationSearchTextField, Priority.ALWAYS);

        connectSearchTextField.textProperty().addListener((observable, oldValue, newValue) -> {
            connectSearchTextField.setText(newValue.replace(" ", ""));
            if(!connectSearchTextField.getText().equals(oldValue.replace(" ", ""))){
                String searchText=connectSearchTextField.getText();
                if (!searchText.isEmpty()&&searchText.length()>=2) {
                    TreeViewUtil.searchTree(databaseMetaTreeView,searchText,connectSearchButton);
                }else{
                    connectSearchButton.setDisable(true);
                }
            }

        });

        sshSearchTextField.textProperty().addListener((observable, oldValue, newValue) -> {
            sshSearchTextField.setText(newValue.replace(" ", ""));
            if(!sshSearchTextField.getText().equals(oldValue.replace(" ", ""))){
                String searchText=sshSearchTextField.getText();
                if (!searchText.isEmpty()&&searchText.length()>=2) {
                    TreeViewUtil.searchTree(sshTreeView,searchText,sshSearchButton);
                }else{
                    sshSearchButton.setDisable(true);
                }
            }
        });

        migrationSearchTextField.textProperty().addListener((observable, oldValue, newValue) -> {
            migrationSearchTextField.setText(newValue.replace(" ", ""));
            if(!migrationSearchTextField.getText().equals(oldValue.replace(" ", ""))){
                String searchText=migrationSearchTextField.getText();
                if (!searchText.isEmpty()&&searchText.length()>=2) {
                    TreeViewUtil.searchTree(migrationTreeView,searchText,migrationSearchButton);
                }else{
                    migrationSearchButton.setDisable(true);
                }
            }
        });
    }

    private void initMarkdownPanel() {
        markdownTreeViewVBox.getChildren().add(MarkdownUtil.treeView);

        Label rebuild_index_running_icon=new Label();
        ImageView loading_icon = IconFactory.loadingImageView(0.7);
        rebuild_index_running_icon.setGraphic(loading_icon);
        Tooltip tooltip=new Tooltip();
        tooltip.textProperty().bind(I18n.bind("main.tooltip.rebuild_index_running"));
        tooltip.setShowDelay(Duration.millis(100));
        rebuild_index_running_icon.setTooltip(tooltip);
        rebuildMarkdownIndexButton_stackpane.getChildren().add(rebuild_index_running_icon);
        rebuild_index_running_icon.visibleProperty().bind(rebuildMarkdownIndexButton.visibleProperty().not());

        Label sreach_running_label=new Label();
        ImageView sreach_running_icon = IconFactory.loadingImageView(0.7);
        sreach_running_label.setGraphic(sreach_running_icon);
        Tooltip sreach_running_tooltip=new Tooltip();
        sreach_running_tooltip.textProperty().bind(I18n.bind("main.tooltip.searching"));
        sreach_running_tooltip.setShowDelay(Duration.millis(100));
        sreach_running_label.setTooltip(sreach_running_tooltip);
        markdownSearchIconStackPane.getChildren().add(sreach_running_label);
        sreach_running_label.visibleProperty().bind(markdownSearchButton.visibleProperty().not());

        markdownSearchButton.setOnAction(event -> {
            MarkdownSearchUtil.performSearch(markdownSearchTextField.getText());
        });

        markdownSearchTextField.textProperty().addListener((observable, oldValue, newValue) -> {
            if(markdownSearchTextField.getText().isEmpty()){
                markdownSearchButton.setDisable(true);
            }else{
                markdownSearchButton.setDisable(false);
            }
        });

        markdownSearchTextField.setOnKeyPressed(event -> {
            // 判断按下的是否为 Enter 键（包含普通 Enter 和小键盘 Enter）
            if (event.getCode() == javafx.scene.input.KeyCode.ENTER) {
                if(!markdownSearchButton.isDisable()&&markdownSearchButton.isVisible()){
                    markdownSearchButton.fire();
                }
            }
        });
    }

    private void initAiPanel() {
        aiController = new AiController(aiTabVBox, aiChatScrollPane, aiChatMessages,
                aiInputField, aiSendButton, aiModelChoiceBox, aiSettingsButton, aiMemoryToggleButton);
        aiController.init();
    }

    private void installMenuActions() {
        newSqlFileMenuItem.setOnAction(event -> {
            TabpaneUtil.addCustomSqlTab(null);});
    }

    // --- Recent files persistence (user temp dir) ---

    private static File sessionStoreFile() {
        String tmpDir = System.getProperty("java.io.tmpdir");
        Path dir = Path.of(tmpDir, "dbboys");
        log.info("Session store at: {}", dir.resolve("session.json").toAbsolutePath());
        return dir.resolve("session.json").toFile();
    }

    private static void persistRecentFilePaths(LinkedHashSet<String> paths) {
        try {
            File file = sessionStoreFile();
            log.warn("DBBOYS-RECENT: persistRecentFilePaths to {}", file.getAbsolutePath());
            file.getParentFile().mkdirs();
            // Read existing JSON, update recentFiles, write back
            JSONObject root = readSessionJson();
            JSONArray arr = new JSONArray();
            for (String p : paths) {
                arr.put(p);
            }
            root.put("recentFiles", arr);
            Files.writeString(file.toPath(), root.toString());
        } catch (IOException e) {
            log.error("Failed to persist recent file paths.", e);
        }
    }

    private static JSONObject readSessionJson() {
        File file = sessionStoreFile();
        if (file.isFile()) {
            try {
                String content = Files.readString(file.toPath());
                if (content != null && !content.isBlank()) {
                    return new JSONObject(content);
                }
            } catch (IOException ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                // 文件不可读时按空会话处理
            } catch (JSONException parseError) {
                // 内容损坏（如截断写入）：删除损坏文件，避免影响关闭等后续流程
                log.warn("Session store corrupted, deleting: {}", file.getAbsolutePath());
                try {
                    Files.deleteIfExists(file.toPath());
                } catch (Exception deleteError) {
                    log.warn("Failed to delete corrupted session store: {}", file.getAbsolutePath(), deleteError);
                }
            }
        }
        return new JSONObject();
    }

    // --- Recent files menu ---

    private void refreshRecentFilesMenu() {
        if (menuFileRecent == null) {
            log.warn("menuFileRecent is null, cannot refresh");
            return;
        }
        menuFileRecent.getItems().clear();
        LinkedHashSet<String> recentPaths = loadRecentFilePaths();
        log.warn("DBBOYS-RECENT: refreshRecentFilesMenu, {} paths loaded", recentPaths.size());
        if (recentPaths.isEmpty()) {
            MenuItem emptyItem = new MenuItem();
            emptyItem.textProperty().bind(I18n.bind("main.menu.file.recent.empty"));
            emptyItem.setDisable(true);
            menuFileRecent.getItems().add(emptyItem);
            return;
        }
        for (String path : recentPaths) {
            MenuItem item = new MenuItem(path);
            item.setOnAction(e -> openRecentFile(path));
            menuFileRecent.getItems().add(item);
        }
    }

    private void openRecentFile(String filePath) {
        File file = new File(filePath);
        if (!file.isFile()) {
            AlertUtil.CustomAlert(
                    I18n.t("common.error", "错误"),
                    I18n.t("main.notice.file_not_found", "文件不存在：%s").formatted(filePath)
            );
            removeRecentFilePath(filePath);
            refreshRecentFilesMenu();
            return;
        }
        // Check if already open
        for (Tab tab : sqlTabPane.getTabs()) {
            if (tab instanceof CustomSqlTab customSqlTab
                    && customSqlTab.filePath.equals(filePath)) {
                sqlTabPane.getSelectionModel().select(tab);
                return;
            }
        }
        CustomSqlTab newtab = new CustomSqlTab(file.getName());
        newtab.filePath = filePath;
        newtab.openSqlFile();
        sqlTabPane.getTabs().add(newtab);
        sqlTabPane.getSelectionModel().select(newtab);
    }

    public static void addRecentFilePath(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            return;
        }
        LinkedHashSet<String> paths = loadRecentFilePaths();
        paths.remove(filePath); // move to front if already present
        LinkedHashSet<String> reordered = new LinkedHashSet<>();
        reordered.add(filePath);
        reordered.addAll(paths);

        // Trim to MAX_RECENT_FILES
        List<String> trimmed = new ArrayList<>();
        for (String p : reordered) {
            trimmed.add(p);
            if (trimmed.size() >= MAX_RECENT_FILES) break;
        }
        persistRecentFilePaths(new LinkedHashSet<>(trimmed));
        Platform.runLater(() -> {
            MainController ctrl = AppState.getMainController();
            if (ctrl != null) {
                ctrl.refreshRecentFilesMenu();
            }
        });
    }

    private static void removeRecentFilePath(String filePath) {
        LinkedHashSet<String> paths = loadRecentFilePaths();
        paths.remove(filePath);
        persistRecentFilePaths(paths);
    }

    private static LinkedHashSet<String> loadRecentFilePaths() {
        try {
            JSONObject root = readSessionJson();
            JSONArray arr = root.optJSONArray("recentFiles");
            LinkedHashSet<String> paths = new LinkedHashSet<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String p = arr.optString(i, "");
                    if (p != null && !p.isBlank()) {
                        paths.add(p);
                    }
                }
            }
            log.info("Loaded {} recent files from session", paths.size());
            return paths;
        } catch (Exception e) {
            log.error("Failed to load recent file paths.", e);
            return new LinkedHashSet<>();
        }
    }

    private void initI18nBindings() {
        bindText(menuFile, "main.menu.file");
        bindText(menuFileAddFolder, "main.menu.file.add_database_folder");
        bindText(menuFileAddSshFolder, "main.menu.file.add_ssh_folder");
        bindText(menuFileAddMigrationFolder, "main.menu.file.add_migration_folder");
        bindText(menuFileNewConnection, "main.menu.file.new_connection");
        bindText(menuFileDisconnectAll, "main.menu.file.disconnect_all");
        bindText(newSqlFileMenuItem, "main.menu.file.new_sql");
        bindText(menuFileOpenSql, "main.menu.file.open_sql");
        if (menuFileRecent != null) {
            menuFileRecent.setGraphic(IconFactory.group(IconPaths.MAIN_MENU_OPEN_SQL, 0.62));
            bindText(menuFileRecent, "main.menu.file.recent");
            menuFileRecent.setOnShowing(e -> refreshRecentFilesMenu());
            // Pre-populate so the submenu has items before first showing,
            // otherwise empty Menu won't trigger onShowing at all.
            refreshRecentFilesMenu();
        }

        bindText(menuConfig, "main.menu.config");
        bindText(menuConfigCheckEnv, "main.menu.config.check_env");
        bindText(menuConfigInformix, "main.menu.config.informix");
        bindText(menuConfigInstallInformix, "main.menu.config.install_informix");
        bindText(menuConfigUninstallInformix, "main.menu.config.uninstall_informix");
        bindText(menuConfigMysql, "main.menu.config.mysql");
        bindText(menuConfigInstallMysql, "main.menu.config.install_mysql");
        bindText(menuConfigUninstallMysql, "main.menu.config.uninstall_mysql");
        bindText(menuConfigGbase, "main.menu.config.gbase");
        bindText(menuConfigInstallGbase, "main.menu.config.install_gbase");
        bindText(menuConfigUninstallGbase, "main.menu.config.uninstall_gbase");
        bindText(menuConfigGbaseOnlog, "main.menu.config.onlog_gbase");
        bindText(menuConfigGbaseInspection, "main.menu.config.inspection_gbase");
        bindText(menuConfigGbaseExportScript, "main.menu.config.export_inspection_script_gbase");
        bindText(menuConfigGbaseDeepInspection, "main.menu.config.deep_inspection_gbase");
        bindText(menuConfigOracle, "main.menu.config.oracle");
        bindText(menuConfigInstallOracle, "main.menu.config.install_oracle");
        bindText(menuConfigUninstallOracle, "main.menu.config.uninstall_oracle");
        bindText(menuConfigDameng, "main.menu.config.dameng");
        bindText(menuConfigInstallDameng, "main.menu.config.install_dameng");
        bindText(menuConfigUninstallDameng, "main.menu.config.uninstall_dameng");
        bindText(menuConfigPostgresql, "main.menu.config.postgresql");
        bindText(menuConfigInstallPostgresql, "main.menu.config.install_postgresql");
        bindText(menuConfigUninstallPostgresql, "main.menu.config.uninstall_postgresql");
        bindText(menuConfigKingbase, "main.menu.config.kingbase");
        bindText(menuConfigInstallKingbase, "main.menu.config.install_kingbase");
        bindText(menuConfigUninstallKingbase, "main.menu.config.uninstall_kingbase");
        bindText(menuConfigGbase8c, "main.menu.config.gbase8c");
        bindText(menuConfigInstallGbase8c, "main.menu.config.install_gbase8c");
        bindText(menuConfigUninstallGbase8c, "main.menu.config.uninstall_gbase8c");
        bindText(menuConfigOpengauss, "main.menu.config.opengauss");
        bindText(menuConfigInstallOpengauss, "main.menu.config.install_opengauss");
        bindText(menuConfigUninstallOpengauss, "main.menu.config.uninstall_opengauss");

        bindText(menuSettings, "main.menu.settings");
        bindText(menuSettingsLanguage, "main.menu.settings.language");
        bindText(menuSettingsLanguageZh, "main.menu.settings.language.zh");
        bindText(menuSettingsLanguageEn, "main.menu.settings.language.en");
        bindText(menuSettingsLanguageZhTw, "main.menu.settings.language.zh_tw");
        bindText(menuSettingsTheme, "main.menu.settings.theme");
        bindText(menuSettingsThemeDark, "main.menu.settings.theme.dark");
        bindText(menuSettingsThemeLight, "main.menu.settings.theme.light");
        bindText(menuSettingsReset, "main.menu.settings.reset");
        bindText(menuSettingsPreferences, "main.menu.settings.preferences");
        bindTooltip(leftPreferencesButton, "preferences.title");

        bindText(menuHelp, "main.menu.help");
        bindText(menuHelpAbout, "main.menu.help.about");
        bindText(menuHelpCompatibilityList, "main.menu.help.compatibility_list");
        bindText(menuHelpCommunity, "main.menu.help.community");
        bindText(menuHelpCheckUpdate, "main.menu.help.check_update");

        bindText(doubleClickNewSqlLabel, "main.center.double_click_new_sql");
        bindText(statusBackSqlCountLabel, "main.status.no_background_tasks");

        if (connectTab != null && connectTab.titleToggle != null) {
            connectTab.titleToggle.textProperty().bind(I18n.bind("main.sidebar.connections"));
            bindTooltip(connectTab.titleToggle, "main.sidebar.connections");
        }
        if (markdownTab != null && markdownTab.titleToggle != null) {
            markdownTab.titleToggle.textProperty().bind(I18n.bind("main.sidebar.knowledge"));
            bindTooltip(markdownTab.titleToggle, "main.tooltip.knowledge_base");
        }
        if (sshTab != null && sshTab.titleToggle != null) {
            sshTab.titleToggle.textProperty().bind(I18n.bind("main.sidebar.ssh"));
            bindTooltip(sshTab.titleToggle, "main.tooltip.ssh");
        }
        if (migrationTab != null && migrationTab.titleToggle != null) {
            migrationTab.titleToggle.textProperty().bind(I18n.bind("main.sidebar.migration"));
            bindTooltip(migrationTab.titleToggle, "main.tooltip.migration");
        }
        if (aiTab != null && aiTab.titleToggle != null) {
            aiTab.titleToggle.textProperty().bind(I18n.bind("main.sidebar.ai"));
            bindTooltip(aiTab.titleToggle, "main.tooltip.ai");
        }
        bindTabText(connectTab, "main.sidebar.connections");
        bindTabText(sshTab, "main.sidebar.ssh");
        bindTabText(migrationTab, "main.sidebar.migration");
        bindTabText(markdownTab, "main.sidebar.knowledge");
        bindTabText(aiTab, "main.sidebar.ai");

        bindPrompt(connectSearchTextField, "main.prompt.search_objects");
        bindPrompt(sshSearchTextField, "main.prompt.search_ssh");
        bindPrompt(migrationSearchTextField, "migration.prompt.search");
        bindPrompt(markdownSearchTextField, "main.prompt.search_knowledge");

        bindTooltip(create_connect, "main.tooltip.new_connection");
        bindTooltip(create_ssh, "main.tooltip.new_connection");
        bindTooltip(create_migration_task, "migration.menu.new_task");
        bindTooltip(connectSearchTextField, "main.tooltip.search_objects_hint");
        bindTooltip(connectSearchButton, "main.tooltip.search_next");
        bindTooltip(sshSearchTextField, "main.tooltip.search_objects_hint");
        bindTooltip(sshSearchButton, "main.tooltip.search_next");
        bindTooltip(migrationSearchTextField, "main.tooltip.search_objects_hint");
        bindTooltip(migrationSearchButton, "main.tooltip.search_next");
        bindTooltip(rebuildMarkdownIndexButton, "main.tooltip.rebuild_index");
        bindTooltip(markdownSearchTextField, "main.tooltip.case_insensitive");
        bindTooltip(markdownSearchButton, "main.tooltip.start_search");
        bindTooltip(statusBackSqlStopButton, "main.tooltip.stop_all_tasks");
        bindTooltip(statusBackSqlListButton, "main.tooltip.view_task_list");
        bindTooltip(snapshotRootButton, "main.tooltip.snapshot_to_clipboard");
        bindPrompt(aiInputField, "main.prompt.ai_input");
        bindTooltip(aiSettingsButton, "ai.button.api_key");
        bindText(scriptsTitleLabel, "scripts.title");
        bindTooltip(scriptsRefreshButton, "scripts.tooltip.refresh");
    }

    private void bindText(Labeled labeled, String key) {
        if (labeled != null) {
            labeled.textProperty().bind(I18n.bind(key));
        }
    }

    private void bindText(MenuItem item, String key) {
        if (item != null) {
            item.textProperty().bind(I18n.bind(key));
        }
    }

    private void bindTabText(Tab tab, String key) {
        if (tab != null) {
            tab.textProperty().bind(I18n.bind(key));
        }
    }

    private void bindPrompt(TextInputControl input, String key) {
        if (input != null) {
            input.promptTextProperty().bind(I18n.bind(key));
        }
    }

    private void bindTooltip(Control control, String key) {
        if (control == null) {
            return;
        }
        Tooltip tooltip = control.getTooltip();
        if (tooltip == null) {
            tooltip = new Tooltip();
            control.setTooltip(tooltip);
        }
        tooltip.textProperty().bind(I18n.bind(key));
    }

    private void initSplitPaneResizeBehavior() {
        mainSplitPane.widthProperty().addListener((obs, oldVal, newVal) -> {
            log.info("mainSplitPane.widthProperty() newVal: " + newVal);
            if(AppState.getSqlEditCodeAreaIsMax()==0) {
                //保留两位小数设置，否则可能因为小数过多而设置不准
                Platform.runLater(() -> {
                    mainSplitPane.setDividerPositions(AppState.getSplit1Pos());
                });
            }else{
                Platform.runLater(() -> {
                    mainSplitPane.setDividerPositions(0);
                });
            }

        });
    }

    /** Returns true if the window can close (e.g. user confirmed when there are unsaved SQL tabs). */
    public boolean requestClose() {
        for (Tab tab : sqlTabPane.getTabs()) {
            if (tab.getText().startsWith("*")) {
                return AlertUtil.CustomAlertConfirm(I18n.t("common.hint"), I18n.t("main.confirm.unsaved_sql_close"));
            }
        }
        return true;
    }

    /** Saves split positions, closes the stage, and exits. Call after requestClose() returns true. */
    public void performCloseAndExit() {
        String split1Content = String.valueOf(AppState.getSplit1Pos());
        String split2Content = String.valueOf(AppState.getSplit2Pos());
        ConfigManager.setProperty("SPLIT_DRIVER_MAIN", split1Content);
        ConfigManager.setProperty("SPLIT_DRIVER_SQL", split2Content);
        Stage stage = (Stage) root.getScene().getWindow();
        stage.close();
        AppExecutor.shutdown();
        System.exit(0);
        log.info("dbboys已关闭。");
    }

    private void initTreeView() {
        //连接列表上面的连接管理面板结束

        //设置树根节点
        // 初始化显示连接树
        try {
            TreeViewUtil.initDatabaseObjectsTreeview(databaseMetaTreeView);
        }catch (Exception e){
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
        }
    }

    /** 展开/收起脚本面板：展开恢复分隔符到0.7，收起拉到最下1.0（仅保留标题栏）。 */
    private void toggleScriptsPanel() {
        if (scriptsTreeStackPane.isVisible()) {
            scriptsTreeStackPane.setVisible(false);
            scriptsTreeStackPane.setManaged(false);
            connectSplitPane.setDividerPositions(1.0);
            scriptsToggleButton.setGraphic(
                    sidebarActionGroup(IconPaths.SEARCH_REPLACE_TOGGLE_UP, 0.5));
        } else {
            scriptsTreeStackPane.setVisible(true);
            scriptsTreeStackPane.setManaged(true);
            connectSplitPane.setDividerPositions(0.7);
            scriptsToggleButton.setGraphic(
                    sidebarActionGroup(IconPaths.SEARCH_REPLACE_TOGGLE_DOWN, 0.5));
        }
    }

    /**
     * 分隔符位置联动脚本面板显隐：收起状态下向上拖动分隔符时自动展开并刷新列表，
     * 拖到最下时收起。幂等：程序化 setDividerPositions 触发时状态已一致则不动。
     */
    private void syncScriptsPanelToDivider(double position) {
        if (position >= 0.95) {
            if (scriptsTreeStackPane.isVisible()) {
                scriptsTreeStackPane.setVisible(false);
                scriptsTreeStackPane.setManaged(false);
                scriptsToggleButton.setGraphic(
                        sidebarActionGroup(
                                IconPaths.SEARCH_REPLACE_TOGGLE_UP, 0.5));
            }
        } else if (!scriptsTreeStackPane.isVisible()) {
            scriptsTreeStackPane.setVisible(true);
            scriptsTreeStackPane.setManaged(true);
            scriptsToggleButton.setGraphic(
                    sidebarActionGroup(
                            IconPaths.SEARCH_REPLACE_TOGGLE_DOWN, 0.5));
            refreshScriptsTreeViewIfChanged();
        }
    }

    /** 数据库列表下方的脚本分区：显示scripts目录下所有脚本，双击打开，右键删除。 */
    private void initScriptsTreeView() {
        scriptsTreeView.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        scriptsTreeView.setRoot(new TreeItem<>());
        scriptsTreeView.setShowRoot(false);
        scriptsTreeView.setCellFactory(treeView -> new CustomScriptTreeCell());
        refreshScriptsTreeView();
        //右下角悬浮刷新按钮
        scriptsRefreshButton.setGraphic(
                sidebarActionGroup(IconPaths.METADATA_REFRESH_ITEM, 0.5));
        scriptsRefreshButton.setOnAction(event -> refreshScriptsTreeView());
        //标题栏按钮：展开面板到0.7，收起面板拉到最下1.0（仅保留标题栏）
        //分隔符位置接近底部说明上次退出时是收起状态，按收起初始化
        boolean scriptsCollapsed = AppState.getSplit3Pos() >= 0.95;
        scriptsTreeStackPane.setVisible(!scriptsCollapsed);
        scriptsTreeStackPane.setManaged(!scriptsCollapsed);
        scriptsToggleButton.setGraphic(sidebarActionGroup(scriptsCollapsed
                ? IconPaths.SEARCH_REPLACE_TOGGLE_UP
                : IconPaths.SEARCH_REPLACE_TOGGLE_DOWN, 0.5));
        scriptsToggleButton.setOnAction(event -> toggleScriptsPanel());
        //标题整行点击等效于点击切换按钮（按钮自身消费鼠标事件，不会冒泡重复触发）
        scriptsTitleBar.setCursor(Cursor.HAND);
        scriptsTitleBar.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY) {
                toggleScriptsPanel();
            }
        });
        //分隔符拖动联动脚本面板显隐：拉到最下收起，向上拉自动展开并刷新列表
        connectSplitPane.getDividers().get(0).positionProperty().addListener((obs, oldPos, newPos) ->
                syncScriptsPanelToDivider(newPos.doubleValue()));
        //鼠标移入时若scripts目录有变化则刷新（新建/保存/外部修改）
        scriptsTreeView.setOnMouseEntered(event -> refreshScriptsTreeViewIfChanged());
        //双击在新sql界面打开脚本
        scriptsTreeView.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) {
                TreeItem<File> selected = scriptsTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() != null) {
                    openScriptFile(selected.getValue());
                }
            }
        });

        CustomShortcutMenuItem openItem = MenuItemUtil.createMenuItemI18n("scripts.menu.open",
                IconFactory.group(IconPaths.MAIN_MENU_OPEN_SQL, 0.62));
        openItem.setOnAction(event -> {
            //多选时打开所有选中的脚本
            for (TreeItem<File> item : new ArrayList<>(scriptsTreeView.getSelectionModel().getSelectedItems())) {
                if (item.getValue() != null) {
                    openScriptFile(item.getValue());
                }
            }
        });
        CustomShortcutMenuItem renameItem = MenuItemUtil.createMenuItemI18n("scripts.menu.rename",
                IconFactory.group(IconPaths.METADATA_RENAME_ITEM, 0.7, 0.7));
        //多选时重命名不可用
        renameItem.disableProperty().bind(
                Bindings.size(scriptsTreeView.getSelectionModel().getSelectedItems()).isNotEqualTo(1));
        renameItem.setOnAction(event -> {
            TreeItem<File> selected = scriptsTreeView.getSelectionModel().getSelectedItem();
            if (selected != null && selected.getValue() != null) {
                renameScriptFile(selected.getValue());
            }
        });
        CustomShortcutMenuItem deleteItem = MenuItemUtil.createMenuItemI18n("scripts.menu.delete", "Delete",
                IconFactory.group(IconPaths.METADATA_DELETE_ITEM, 0.7, 0.7, IconFactory.dangerColor()));
        deleteItem.setOnAction(event -> deleteSelectedScripts());

        ContextMenu contextMenu = new ContextMenu(openItem, renameItem, deleteItem);
        scriptsTreeView.setOnContextMenuRequested(event -> {
            if (scriptsTreeView.getSelectionModel().getSelectedItems().isEmpty()) {
                contextMenu.hide();
            } else {
                contextMenu.show(scriptsTreeView, event.getScreenX(), event.getScreenY());
            }
        });
    }

    private List<File> listScriptFiles() {
        File[] files = new File("scripts").listFiles(File::isFile);
        if (files == null) {
            return List.of();
        }
        List<File> sorted = new ArrayList<>(List.of(files));
        sorted.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return sorted;
    }

    private void refreshScriptsTreeView() {
        List<TreeItem<File>> items = new ArrayList<>();
        for (File file : listScriptFiles()) {
            items.add(new TreeItem<>(file));
        }
        scriptsTreeView.getRoot().getChildren().setAll(items);
    }

    private void refreshScriptsTreeViewIfChanged() {
        List<File> files = listScriptFiles();
        List<TreeItem<File>> current = scriptsTreeView.getRoot().getChildren();
        if (files.size() == current.size()) {
            boolean same = true;
            for (int i = 0; i < files.size(); i++) {
                if (!files.get(i).getName().equals(current.get(i).getValue().getName())
                        || files.get(i).lastModified() != current.get(i).getValue().lastModified()) {
                    same = false;
                    break;
                }
            }
            if (same) {
                return;
            }
        }
        refreshScriptsTreeView();
    }

    /** 在新sql界面打开脚本文件；已经打开过的直接选中对应tab。 */
    public void openScriptFile(File file) {
        String filePath = file.getPath();
        for (Tab tab : sqlTabPane.getTabs()) {
            if (tab instanceof CustomSqlTab customSqlTab
                    && customSqlTab.filePath.equals(filePath)) {
                sqlTabPane.getSelectionModel().select(tab);
                return;
            }
        }
        CustomSqlTab newtab = new CustomSqlTab(file.getName());
        newtab.filePath = filePath;
        newtab.openSqlFile();
        sqlTabPane.getTabs().add(newtab);
        sqlTabPane.getSelectionModel().select(newtab);
    }

    /** 重命名脚本文件；文件已在sql页签中打开时不允许重命名，避免tab内路径失效。 */
    private void renameScriptFile(File file) {
        for (Tab tab : sqlTabPane.getTabs()) {
            if (tab instanceof CustomSqlTab customSqlTab
                    && customSqlTab.filePath.equals(file.getPath())) {
                AlertUtil.CustomAlert(
                        I18n.t("common.error", "错误"),
                        String.format(I18n.t("scripts.rename.error.file_opened", "文件【%s】正在被打开，请关闭文件后重试!"), file.getName())
                );
                return;
            }
        }
        HBox hbox = new HBox();
        hbox.getChildren().add(new Label(I18n.t("scripts.rename.input_label", "请输入重命名名称  ")));
        hbox.setAlignment(Pos.CENTER_LEFT);
        CustomUserTextField textField = new CustomUserTextField();
        textField.setPrefWidth(200);
        textField.setText(file.getName());
        textField.positionCaret(textField.getText().length());
        hbox.getChildren().add(textField);

        ButtonType buttonTypeOk = new ButtonType(I18n.t("common.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType buttonTypeCancel = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("scripts.rename.title", "重命名"),
                hbox,
                430,
                180,
                buttonTypeOk,
                buttonTypeCancel
        );
        Button button = dialog.getButton(buttonTypeOk);
        button.requestFocus();
        textField.requestFocus();
        ButtonType result = dialog.showAndWait();
        if (result != buttonTypeOk) {
            return;
        }
        String newName = textField.getText();
        if (newName.equals(file.getName()) || newName.isBlank()) {
            return;
        }
        Path newPath = file.toPath().resolveSibling(newName);
        if (Files.exists(newPath)) {
            AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                    I18n.t("scripts.rename.error.same_name_exists", "已存在同名文件!"));
            return;
        }
        try {
            Files.move(file.toPath(), newPath);
            refreshScriptsTreeView();
        } catch (IOException e) {
            log.error("重命名脚本失败: " + file, e);
            AlertUtil.CustomAlert(I18n.t("common.error", "错误"), e.getMessage());
        }
    }

    private void deleteSelectedScripts() {
        List<File> selected = new ArrayList<>();
        for (TreeItem<File> item : scriptsTreeView.getSelectionModel().getSelectedItems()) {
            if (item.getValue() != null) {
                selected.add(item.getValue());
            }
        }
        if (selected.isEmpty()) {
            return;
        }
        String message = selected.size() == 1
                ? String.format(I18n.t("scripts.confirm.delete.single", "确定要删除脚本【%s】吗？"), selected.get(0).getName())
                : String.format(I18n.t("scripts.confirm.delete.multi", "确定要删除选中的【%d】个脚本吗？"), selected.size());
        if (!AlertUtil.CustomAlertConfirm(I18n.t("scripts.confirm.delete.title", "删除脚本"), message)) {
            return;
        }
        for (File file : selected) {
            try {
                Files.deleteIfExists(file.toPath());
            } catch (IOException e) {
                log.error("删除脚本失败: " + file, e);
                AlertUtil.CustomAlert(I18n.t("common.error", "错误"), e.getMessage());
            }
        }
        refreshScriptsTreeView();
    }

    private void initSshTreeView() {
        try {
            TreeItem<TreeData> rootItem = new TreeItem<>();
            rootItem.setExpanded(true);
            sshTreeView.setRoot(rootItem);
            sshTreeView.setShowRoot(false);
            sshTreeView.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);

            // Load folders and connections (same pattern as database tree)
            java.util.List<com.dbboys.ui.treemodel.SshFolder> folders = com.dbboys.infra.db.LocalDbRepository.getSshFolders();
            java.util.List<com.dbboys.model.SshConnect> connections = com.dbboys.infra.db.LocalDbRepository.getAllSsh();

            for (com.dbboys.ui.treemodel.SshFolder folder : folders) {
                TreeItem<TreeData> folderItem = new TreeItem<>(folder) {
                    @Override
                    public boolean isLeaf() {
                        return false;
                    }
                };
                folderItem.setExpanded(folder.getExpand() == 1);
                rootItem.getChildren().add(folderItem);
                for (com.dbboys.model.SshConnect sc : connections) {
                    if (sc.getParentId() == folder.getId()) {
                        folderItem.getChildren().add(new TreeItem<>(sc));
                    }
                }
            }

            // Apply CustomSshTreeCell for SSH-specific rendering
            sshTreeView.setCellFactory(param -> new com.dbboys.ui.component.CustomSshTreeCell());

            // Double-click (left button only) to open SSH terminal tab
            sshTreeView.setOnMouseClicked(event -> {
                if (event.getButton().equals(javafx.scene.input.MouseButton.PRIMARY) && event.getClickCount() == 2) {
                    TreeItem<TreeData> selected = sshTreeView.getSelectionModel().getSelectedItem();
                    if (selected != null && selected.getValue() instanceof com.dbboys.model.SshConnect sshConnect) {
                        TabpaneUtil.addCustomSshTab(sshConnect);
                    }
                }
            });

            // Context menu (use CustomContextMenu for consistent width)
            javafx.scene.control.ContextMenu sshCtxMenu = new com.dbboys.ui.component.CustomContextMenu();

            // --- Always-visible item ---
            javafx.scene.control.MenuItem newSshFolderItem = MenuItemUtil.createMenuItemI18n(
                    "main.menu.file.add_ssh_folder",
                    IconFactory.group(IconPaths.MAIN_MENU_ADD_FOLDER, 0.65, 0.65));
            newSshFolderItem.setOnAction(e -> createSshFolder());

            // --- Connection menu items ---
            javafx.scene.control.MenuItem openSshItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.connect",
                    IconFactory.group(IconPaths.METADATA_CONNECT_ITEM, 0.65, 0.65));
            openSshItem.setOnAction(e -> {
                TreeItem<TreeData> selected = sshTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.model.SshConnect sshConnect) {
                    TabpaneUtil.addCustomSshTab(sshConnect);
                }
            });

            javafx.scene.control.MenuItem editSshItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.modify_connection",
                    IconFactory.group(IconPaths.METADATA_MODIFY_CONNECT_ITEM, 0.7, 0.7));
            editSshItem.setOnAction(e -> {
                TreeItem<TreeData> selected = sshTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.model.SshConnect sshConnect) {
                    showSshConnectDialog(sshConnect, false);
                }
            });

            javafx.scene.control.MenuItem copySshItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.copy_connection",
                    IconFactory.group(IconPaths.METADATA_COPY_CONNECT_ITEM, 0.7, 0.7));
            copySshItem.setOnAction(e -> {
                TreeItem<TreeData> selected = sshTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.model.SshConnect orig) {
                    com.dbboys.model.SshConnect copy = new com.dbboys.model.SshConnect();
                    // Generate unique copy name
                    String baseName = orig.getName();
                    String copyName = baseName + "_1";
                    int suffix = 2;
                    java.util.List<com.dbboys.model.SshConnect> allSshInDb = com.dbboys.infra.db.LocalDbRepository.getAllSsh();
                    while (true) {
                        boolean nameExists = false;
                        for (com.dbboys.model.SshConnect existing : allSshInDb) {
                            if (existing.getName().equals(copyName)) {
                                nameExists = true;
                                break;
                            }
                        }
                        if (!nameExists) break;
                        copyName = baseName + "_" + suffix;
                        suffix++;
                    }
                    copy.setName(copyName);
                    copy.setParentId(orig.getParentId());
                    copy.setHost(orig.getHost());
                    copy.setPort(orig.getPort());
                    copy.setUsername(orig.getUsername());
                    copy.setPassword(orig.getPassword());
                    copy.setAuthType(orig.getAuthType());
                    copy.setKeyPath(orig.getKeyPath());
                    copy.setKeyPassphrase(orig.getKeyPassphrase());
                    showSshConnectDialog(copy, true);
                }
            });


            javafx.scene.control.MenuItem moveSshItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.move_to",
                    IconFactory.group(IconPaths.METADATA_MOVE_ITEM, 0.7, 0.7));
            moveSshItem.setOnAction(e -> sshMoveConnection());

            javafx.scene.control.MenuItem renameSshItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.rename",
                    IconFactory.group(IconPaths.METADATA_RENAME_ITEM, 0.7, 0.7));
            renameSshItem.setOnAction(e -> sshRenameItem());

            javafx.scene.control.MenuItem deleteSshItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.delete",
                    IconFactory.group(IconPaths.METADATA_DELETE_ITEM, 0.7, 0.7, IconFactory.dangerColor()));
            deleteSshItem.setOnAction(e -> {
                // 单选/多选统一：收集所有选中的连接节点，一次确认后全部删除
                java.util.List<TreeItem<TreeData>> targets = new java.util.ArrayList<>();
                for (TreeItem<TreeData> item : sshTreeView.getSelectionModel().getSelectedItems()) {
                    if (item != null && item.getValue() instanceof com.dbboys.model.SshConnect) {
                        targets.add(item);
                    }
                }
                if (targets.isEmpty()) {
                    return;
                }
                boolean confirm = targets.size() == 1
                        ? AlertUtil.CustomAlertConfirm(
                                I18n.t("metadata.alert.delete_connection.title", "删除连接"),
                                I18n.t("metadata.alert.delete_connection.content", "确定要删除连接\"%s\"吗？")
                                        .formatted(targets.get(0).getValue().getName()))
                        : AlertUtil.CustomAlertConfirm(
                                I18n.t("metadata.alert.delete_connection.title", "删除连接"),
                                I18n.t("metadata.alert.delete_connections.content", "确定要删除选中的【%d】个连接吗？")
                                        .formatted(targets.size()));
                if (!confirm) {
                    return;
                }
                for (TreeItem<TreeData> item : targets) {
                    if (com.dbboys.infra.db.LocalDbRepository.deleteSsh(
                            (com.dbboys.model.SshConnect) item.getValue()) && item.getParent() != null) {
                        item.getParent().getChildren().remove(item);
                    }
                }
            });

            // --- Folder menu items ---
            javafx.scene.control.MenuItem createSshConnectItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.create_connection",
                    IconFactory.group(IconPaths.METADATA_CREATE_CONNECT_ITEM, 0.6, 0.6));
            createSshConnectItem.setOnAction(e -> {
                TreeItem<TreeData> selected = sshTreeView.getSelectionModel().getSelectedItem();
                com.dbboys.model.SshConnect newConn = new com.dbboys.model.SshConnect();
                if (selected != null && selected.getValue() instanceof com.dbboys.ui.treemodel.SshFolder folder) {
                    newConn.setParentId(folder.getId());
                }
                showSshConnectDialog(newConn, true);
            });

            javafx.scene.control.MenuItem expandSshFolderItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.expand_default",
                    IconFactory.group(IconPaths.METADATA_EXPAND_FOLDER_ITEM, 0.5, 0.5));
            expandSshFolderItem.setOnAction(e -> {
                TreeItem<TreeData> selected = sshTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.ui.treemodel.SshFolder folder) {
                    folder.setExpand(1);
                    com.dbboys.infra.db.LocalDbRepository.updateSshFolder(folder);
                    selected.setExpanded(true);
                }
            });

            javafx.scene.control.MenuItem collapseSshFolderItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.collapse_default",
                    IconFactory.group(IconPaths.METADATA_FOLD_FOLDER_ITEM, 0.75, 0.75));
            collapseSshFolderItem.setOnAction(e -> {
                TreeItem<TreeData> selected = sshTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.ui.treemodel.SshFolder folder) {
                    folder.setExpand(0);
                    com.dbboys.infra.db.LocalDbRepository.updateSshFolder(folder);
                    selected.setExpanded(false);
                }
            });

            javafx.scene.control.MenuItem renameSshFolderItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.rename",
                    IconFactory.group(IconPaths.METADATA_RENAME_ITEM, 0.7, 0.7));
            renameSshFolderItem.setOnAction(e -> sshRenameItem());

            javafx.scene.control.MenuItem deleteSshFolderItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.delete",
                    IconFactory.group(IconPaths.METADATA_DELETE_ITEM, 0.7, 0.7, IconFactory.dangerColor()));
            deleteSshFolderItem.setOnAction(e -> {
                TreeItem<TreeData> selected = sshTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.ui.treemodel.SshFolder folder) {
                    if (selected.getChildren().size() > 0) {
                        if (AlertUtil.CustomAlertConfirm(
                                I18n.t("metadata.alert.delete_folder.title", "删除连接分类"),
                                I18n.t("metadata.alert.delete_folder.content",
                                        "删除连接分类\"%s\"将删除该分类下【%d】个连接，确定要删除该分类吗？")
                                        .formatted(folder.getName(), selected.getChildren().size()))) {
                            if (com.dbboys.infra.db.LocalDbRepository.deleteSshFolder(folder)) {
                                selected.getParent().getChildren().remove(selected);
                            }
                        }
                    } else {
                        if (com.dbboys.infra.db.LocalDbRepository.deleteSshFolder(folder)) {
                            selected.getParent().getChildren().remove(selected);
                        }
                    }
                }
            });



            // Hide context menu on single left click (same pattern as database tree)
            sshTreeView.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_CLICKED, event -> {
                if (event.getButton().equals(javafx.scene.input.MouseButton.PRIMARY) && event.getClickCount() == 1) {
                    sshCtxMenu.hide();
                }
            });

            // Right-click: walk up from event target to find the TreeItem, select it,
            // then manually show the context menu (same pattern as database tree).
            sshTreeView.setOnContextMenuRequested(event -> {
                // Walk up from event target to find TreeCell's TreeItem
                javafx.scene.Node node = null;
                if (event.getTarget() instanceof javafx.scene.Node) {
                    node = (javafx.scene.Node) event.getTarget();
                }
                // Climb up the scene graph to find a TreeCell
                javafx.scene.Node current = node;
                while (current != null) {
                    if (current instanceof javafx.scene.control.TreeCell) {
                        break;
                    }
                    current = current.getParent();
                }
                // If we found a TreeCell, extract its TreeItem and select it;
                // 已在多选集合里的节点不重置选择，保留多选状态
                if (current instanceof javafx.scene.control.TreeCell) {
                    javafx.scene.control.TreeCell<?> cell = (javafx.scene.control.TreeCell<?>) current;
                    Object treeItemObj = cell.getTreeItem();
                    if (treeItemObj != null
                            && !sshTreeView.getSelectionModel().getSelectedItems().contains(treeItemObj)) {
                        sshTreeView.getSelectionModel().clearSelection();
                        sshTreeView.getSelectionModel().select((TreeItem<TreeData>) treeItemObj);
                    }
                }

                // Build menu based on the current selection
                sshCtxMenu.getItems().clear();
                javafx.collections.ObservableList<TreeItem<TreeData>> selectedItems =
                        sshTreeView.getSelectionModel().getSelectedItems();

                // 多选：只有全是连接节点才弹菜单，且除"删除"外全部禁用；跨类型多选不弹
                if (selectedItems.size() > 1) {
                    boolean allConnections = true;
                    for (TreeItem<TreeData> item : selectedItems) {
                        if (item == null || !(item.getValue() instanceof com.dbboys.model.SshConnect)) {
                            allConnections = false;
                            break;
                        }
                    }
                    if (!allConnections) {
                        return;
                    }
                    openSshItem.setDisable(true);
                    editSshItem.setDisable(true);
                    copySshItem.setDisable(true);
                    moveSshItem.setDisable(true);
                    renameSshItem.setDisable(true);
                    deleteSshItem.setDisable(false);
                    sshCtxMenu.getItems().addAll(openSshItem, editSshItem, copySshItem,
                            moveSshItem, renameSshItem,
                            new javafx.scene.control.SeparatorMenuItem(),
                            deleteSshItem);
                    sshCtxMenu.show(sshTreeView, event.getScreenX(), event.getScreenY());
                    return;
                }

                TreeItem<TreeData> sel = sshTreeView.getSelectionModel().getSelectedItem();
                boolean isConnection = sel != null && sel.getValue() instanceof com.dbboys.model.SshConnect;
                boolean isFolder = sel != null && sel.getValue() instanceof com.dbboys.ui.treemodel.SshFolder;

                // 单选：重置多选分支可能留下的禁用状态
                openSshItem.setDisable(false);
                editSshItem.setDisable(false);
                copySshItem.setDisable(false);
                renameSshItem.setDisable(false);
                deleteSshItem.setDisable(false);

                if (isConnection) {
                    sshCtxMenu.getItems().addAll(openSshItem, editSshItem, copySshItem,
                            moveSshItem, renameSshItem,
                            new javafx.scene.control.SeparatorMenuItem(),
                            deleteSshItem);
                    moveSshItem.setDisable(sshTreeView.getRoot().getChildren().size() <= 1);
                } else if (isFolder) {
                    com.dbboys.ui.treemodel.SshFolder folder = (com.dbboys.ui.treemodel.SshFolder) sel.getValue();
                    sshCtxMenu.getItems().addAll(createSshConnectItem, renameSshFolderItem);
                    expandSshFolderItem.setDisable(folder.getExpand() == 1);
                    collapseSshFolderItem.setDisable(folder.getExpand() != 1);
                    sshCtxMenu.getItems().addAll(expandSshFolderItem, collapseSshFolderItem);
                    deleteSshFolderItem.setDisable(sshTreeView.getRoot().getChildren().size() <= 1);
                    sshCtxMenu.getItems().add(new javafx.scene.control.SeparatorMenuItem());
                    sshCtxMenu.getItems().add(deleteSshFolderItem);
                } else {
                    // Right-click on empty area: only show New Folder
                    sshCtxMenu.getItems().add(newSshFolderItem);
                }

                if (!sshCtxMenu.getItems().isEmpty()) {
                    sshCtxMenu.show(sshTreeView, event.getScreenX(), event.getScreenY());
                }
            });

        } catch (Exception ex) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ex);
        }
    }



    // ==================================================================
    // 数据迁移任务树（结构参照 SSH 树）
    // ==================================================================

    private void initMigrationTreeView() {
        try {
            TreeItem<TreeData> rootItem = new TreeItem<>();
            rootItem.setExpanded(true);
            migrationTreeView.setRoot(rootItem);
            migrationTreeView.setShowRoot(false);
            migrationTreeView.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);

            java.util.List<com.dbboys.ui.treemodel.MigrationFolder> folders =
                    com.dbboys.infra.db.LocalDbRepository.getMigrationFolders();
            java.util.List<com.dbboys.model.MigrationTask> tasks =
                    com.dbboys.infra.db.LocalDbRepository.getAllMigrationTasks();

            for (com.dbboys.ui.treemodel.MigrationFolder folder : folders) {
                TreeItem<TreeData> folderItem = new TreeItem<>(folder) {
                    @Override
                    public boolean isLeaf() {
                        return false;
                    }
                };
                folderItem.setExpanded(folder.getExpand() == 1);
                rootItem.getChildren().add(folderItem);
                for (com.dbboys.model.MigrationTask task : tasks) {
                    if (task.getParentId() == folder.getId()) {
                        folderItem.getChildren().add(new TreeItem<>(task));
                    }
                }
            }

            migrationTreeView.setCellFactory(param -> new com.dbboys.ui.component.CustomMigrationTreeCell());

            // 双击打开任务明细中央 tab
            migrationTreeView.setOnMouseClicked(event -> {
                if (event.getButton().equals(javafx.scene.input.MouseButton.PRIMARY) && event.getClickCount() == 2) {
                    TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
                    if (selected != null && selected.getValue() instanceof com.dbboys.model.MigrationTask task) {
                        com.dbboys.ui.util.TabpaneUtil.addCustomMigrationTaskTab(task);
                    }
                }
            });

            javafx.scene.control.ContextMenu migrationCtxMenu = new com.dbboys.ui.component.CustomContextMenu();

            // --- 通用项 ---
            javafx.scene.control.MenuItem newMigrationFolderItem = MenuItemUtil.createMenuItemI18n(
                    "migration.menu.new_folder",
                    IconFactory.group(IconPaths.MAIN_MENU_ADD_FOLDER, 0.65, 0.65));
            newMigrationFolderItem.setOnAction(e -> createMigrationFolder());

            javafx.scene.control.MenuItem newMigrationTaskItem = MenuItemUtil.createMenuItemI18n(
                    "migration.menu.new_task",
                    IconFactory.group(IconPaths.MAIN_ADD_CONNECT, 0.65, 0.65));
            newMigrationTaskItem.setOnAction(e -> createMigrationTask());

            // --- 任务菜单项 ---
            javafx.scene.control.MenuItem startTaskItem = MenuItemUtil.createMenuItemI18n(
                    "migration.menu.start",
                    IconFactory.group(IconPaths.SQL_RUN, 0.78, javafx.scene.paint.Color.valueOf("#51dd66")));
            startTaskItem.setOnAction(e -> {
                TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.model.MigrationTask task) {
                    com.dbboys.service.migration.MigrationTaskRunner.start(task);
                }
            });

            javafx.scene.control.MenuItem stopTaskItem = MenuItemUtil.createMenuItemI18n(
                    "migration.menu.stop",
                    IconFactory.groupFixedColor(IconPaths.SQL_STOP, 0.65, IconFactory.stopColor()));
            stopTaskItem.setOnAction(e -> {
                TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.model.MigrationTask task) {
                    com.dbboys.service.migration.MigrationTaskRunner.stop(task);
                }
            });

            javafx.scene.control.MenuItem openTaskItem = MenuItemUtil.createMenuItemI18n(
                    "migration.menu.open",
                    IconFactory.group(IconPaths.TREECELL_CONNECT_FOLDER_OPEN, 0.6));
            openTaskItem.setOnAction(e -> {
                TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.model.MigrationTask task) {
                    com.dbboys.ui.util.TabpaneUtil.addCustomMigrationTaskTab(task);
                }
            });

            javafx.scene.control.MenuItem migrationResultItem = MenuItemUtil.createMenuItemI18n(
                    "migration.menu.results",
                    IconFactory.group(IconPaths.MAIN_STATUS_LIST, 0.54));
            migrationResultItem.setOnAction(e -> {
                TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.model.MigrationTask task) {
                    com.dbboys.ui.component.CustomMigrationTaskTab.showMigrationStatistics(task);
                }
            });

            javafx.scene.control.MenuItem editTaskItem = MenuItemUtil.createMenuItemI18n(
                    "migration.menu.edit",
                    IconFactory.group(IconPaths.METADATA_RENAME_ITEM, 0.7, 0.7));
            editTaskItem.setOnAction(e -> editMigrationTask());

            javafx.scene.control.MenuItem copyTaskItem = MenuItemUtil.createMenuItemI18n(
                    "migration.menu.copy",
                    IconFactory.group(IconPaths.METADATA_COPY_CONNECT_ITEM, 0.7, 0.7));
            copyTaskItem.setOnAction(e -> copyMigrationTask());

            javafx.scene.control.MenuItem moveTaskItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.move_to",
                    IconFactory.group(IconPaths.METADATA_MOVE_ITEM, 0.7, 0.7));
            moveTaskItem.setOnAction(e -> migrationMoveTask());

            javafx.scene.control.MenuItem renameTaskItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.rename",
                    IconFactory.group(IconPaths.METADATA_RENAME_ITEM, 0.7, 0.7));
            renameTaskItem.setOnAction(e -> migrationRenameItem());

            javafx.scene.control.MenuItem deleteTaskItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.delete",
                    IconFactory.group(IconPaths.METADATA_DELETE_ITEM, 0.7, 0.7, IconFactory.dangerColor()));
            deleteTaskItem.setOnAction(e -> {
                // 单选/多选统一：收集所有选中的任务节点，一次确认后全部删除
                java.util.List<TreeItem<TreeData>> targets = new java.util.ArrayList<>();
                boolean anyRunning = false;
                for (TreeItem<TreeData> item : migrationTreeView.getSelectionModel().getSelectedItems()) {
                    if (item != null && item.getValue() instanceof com.dbboys.model.MigrationTask t) {
                        targets.add(item);
                        if (t.isRunning()) {
                            anyRunning = true;
                        }
                    }
                }
                if (targets.isEmpty()) {
                    return;
                }
                if (anyRunning) {
                    AlertUtil.CustomAlert(I18n.t("common.hint"),
                            I18n.t("migration.error.task_running", "Task is running, stop it first"));
                    return;
                }
                boolean confirm = targets.size() == 1
                        ? AlertUtil.CustomAlertConfirm(
                                I18n.t("metadata.menu.delete", "删除"),
                                I18n.t("migration.confirm.delete_task", "确定要删除任务\"%s\"吗？")
                                        .formatted(targets.get(0).getValue().getName()))
                        : AlertUtil.CustomAlertConfirm(
                                I18n.t("metadata.menu.delete", "删除"),
                                I18n.t("migration.confirm.delete_tasks", "确定要删除选中的【%d】个任务吗？")
                                        .formatted(targets.size()));
                if (!confirm) {
                    return;
                }
                for (TreeItem<TreeData> item : targets) {
                    com.dbboys.model.MigrationTask task = (com.dbboys.model.MigrationTask) item.getValue();
                    if (com.dbboys.infra.db.LocalDbRepository.deleteMigrationTask(task)) {
                        // 详情 tab 打开着则同步关闭
                        com.dbboys.ui.util.TabpaneUtil.closeMigrationTaskTabIfOpen(task.getId());
                        if (item.getParent() != null) {
                            item.getParent().getChildren().remove(item);
                        }
                    }
                }
            });

            // --- 文件夹菜单项 ---
            javafx.scene.control.MenuItem expandMigrationFolderItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.expand_default",
                    IconFactory.group(IconPaths.METADATA_EXPAND_FOLDER_ITEM, 0.5, 0.5));
            expandMigrationFolderItem.setOnAction(e -> {
                TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.ui.treemodel.MigrationFolder folder) {
                    folder.setExpand(1);
                    com.dbboys.infra.db.LocalDbRepository.updateMigrationFolder(folder);
                    selected.setExpanded(true);
                }
            });

            javafx.scene.control.MenuItem collapseMigrationFolderItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.collapse_default",
                    IconFactory.group(IconPaths.METADATA_FOLD_FOLDER_ITEM, 0.75, 0.75));
            collapseMigrationFolderItem.setOnAction(e -> {
                TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.ui.treemodel.MigrationFolder folder) {
                    folder.setExpand(0);
                    com.dbboys.infra.db.LocalDbRepository.updateMigrationFolder(folder);
                    selected.setExpanded(false);
                }
            });

            javafx.scene.control.MenuItem renameMigrationFolderItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.rename",
                    IconFactory.group(IconPaths.METADATA_RENAME_ITEM, 0.7, 0.7));
            renameMigrationFolderItem.setOnAction(e -> migrationRenameItem());

            javafx.scene.control.MenuItem deleteMigrationFolderItem = MenuItemUtil.createMenuItemI18n(
                    "metadata.menu.delete",
                    IconFactory.group(IconPaths.METADATA_DELETE_ITEM, 0.7, 0.7, IconFactory.dangerColor()));
            deleteMigrationFolderItem.setOnAction(e -> {
                TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
                if (selected != null && selected.getValue() instanceof com.dbboys.ui.treemodel.MigrationFolder folder) {
                    boolean hasRunning = false;
                    for (TreeItem<TreeData> child : selected.getChildren()) {
                        if (child.getValue() instanceof com.dbboys.model.MigrationTask t && t.isRunning()) {
                            hasRunning = true;
                            break;
                        }
                    }
                    if (hasRunning) {
                        AlertUtil.CustomAlert(I18n.t("common.hint"),
                                I18n.t("migration.error.task_running", "Task is running, stop it first"));
                        return;
                    }
                    if (selected.getChildren().size() > 0) {
                        if (AlertUtil.CustomAlertConfirm(
                                I18n.t("metadata.menu.delete", "删除"),
                                I18n.t("migration.confirm.delete_folder",
                                        "删除任务分类\"%s\"将删除该分类下【%d】个任务，确定要删除该分类吗？")
                                        .formatted(folder.getName(), selected.getChildren().size()))) {
                            // 分类下任务的详情 tab 打开着则同步关闭
                            for (TreeItem<TreeData> child : selected.getChildren()) {
                                if (child.getValue() instanceof com.dbboys.model.MigrationTask childTask) {
                                    com.dbboys.ui.util.TabpaneUtil.closeMigrationTaskTabIfOpen(childTask.getId());
                                }
                            }
                            com.dbboys.infra.db.LocalDbRepository.deleteMigrationTasksByParent(folder.getId());
                            if (com.dbboys.infra.db.LocalDbRepository.deleteMigrationFolder(folder)) {
                                selected.getParent().getChildren().remove(selected);
                            }
                        }
                    } else {
                        if (com.dbboys.infra.db.LocalDbRepository.deleteMigrationFolder(folder)) {
                            selected.getParent().getChildren().remove(selected);
                        }
                    }
                }
            });

            // 左键单击隐藏菜单
            migrationTreeView.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_CLICKED, event -> {
                if (event.getButton().equals(javafx.scene.input.MouseButton.PRIMARY) && event.getClickCount() == 1) {
                    migrationCtxMenu.hide();
                }
            });

            migrationTreeView.setOnContextMenuRequested(event -> {
                javafx.scene.Node current = event.getTarget() instanceof javafx.scene.Node
                        ? (javafx.scene.Node) event.getTarget() : null;
                while (current != null && !(current instanceof javafx.scene.control.TreeCell)) {
                    current = current.getParent();
                }
                if (current instanceof javafx.scene.control.TreeCell) {
                    javafx.scene.control.TreeCell<?> cell = (javafx.scene.control.TreeCell<?>) current;
                    Object treeItemObj = cell.getTreeItem();
                    // 已在多选集合里的节点不再 clear+select，保留多选状态（也避免单元格重渲染闪烁）
                    if (treeItemObj != null
                            && !migrationTreeView.getSelectionModel().getSelectedItems().contains(treeItemObj)) {
                        migrationTreeView.getSelectionModel().clearSelection();
                        migrationTreeView.getSelectionModel().select((TreeItem<TreeData>) treeItemObj);
                    }
                }

                migrationCtxMenu.getItems().clear();
                javafx.collections.ObservableList<TreeItem<TreeData>> selectedItems =
                        migrationTreeView.getSelectionModel().getSelectedItems();

                // 多选：只有全是任务节点才弹菜单，且除"删除"外全部禁用；跨类型多选不弹
                if (selectedItems.size() > 1) {
                    boolean allTasks = true;
                    boolean anyRunning = false;
                    for (TreeItem<TreeData> item : selectedItems) {
                        if (item == null || !(item.getValue() instanceof com.dbboys.model.MigrationTask t)) {
                            allTasks = false;
                            break;
                        }
                        if (t.isRunning()) {
                            anyRunning = true;
                        }
                    }
                    if (!allTasks) {
                        return;
                    }
                    startTaskItem.setDisable(true);
                    stopTaskItem.setDisable(true);
                    openTaskItem.setDisable(true);
                    migrationResultItem.setDisable(true);
                    editTaskItem.setDisable(true);
                    copyTaskItem.setDisable(true);
                    moveTaskItem.setDisable(true);
                    renameTaskItem.setDisable(true);
                    // 有任务在运行时不允许删（与单选语义一致）
                    deleteTaskItem.setDisable(anyRunning);
                    migrationCtxMenu.getItems().addAll(startTaskItem, stopTaskItem,
                            openTaskItem, migrationResultItem, editTaskItem,
                            copyTaskItem, moveTaskItem, renameTaskItem,
                            new javafx.scene.control.SeparatorMenuItem(), deleteTaskItem);
                    migrationCtxMenu.show(migrationTreeView, event.getScreenX(), event.getScreenY());
                    return;
                }

                TreeItem<TreeData> sel = migrationTreeView.getSelectionModel().getSelectedItem();
                boolean isTask = sel != null && sel.getValue() instanceof com.dbboys.model.MigrationTask;
                boolean isFolder = sel != null && sel.getValue() instanceof com.dbboys.ui.treemodel.MigrationFolder;

                if (isTask) {
                    com.dbboys.model.MigrationTask task = (com.dbboys.model.MigrationTask) sel.getValue();
                    boolean running = task.isRunning();
                    // 运行中仍允许打开详情和查看迁移结果
                    startTaskItem.setDisable(running);
                    stopTaskItem.setDisable(!running);
                    openTaskItem.setDisable(false);
                    migrationResultItem.setDisable(false);
                    editTaskItem.setDisable(running);
                    copyTaskItem.setDisable(running);
                    moveTaskItem.setDisable(running || migrationTreeView.getRoot().getChildren().size() <= 1);
                    renameTaskItem.setDisable(running);
                    deleteTaskItem.setDisable(running);
                    migrationCtxMenu.getItems().addAll(startTaskItem, stopTaskItem,
                            openTaskItem, migrationResultItem, editTaskItem,
                            copyTaskItem, moveTaskItem, renameTaskItem,
                            new javafx.scene.control.SeparatorMenuItem(), deleteTaskItem);
                } else if (isFolder) {
                    com.dbboys.ui.treemodel.MigrationFolder folder =
                            (com.dbboys.ui.treemodel.MigrationFolder) sel.getValue();
                    migrationCtxMenu.getItems().addAll(newMigrationTaskItem, renameMigrationFolderItem);
                    expandMigrationFolderItem.setDisable(folder.getExpand() == 1);
                    collapseMigrationFolderItem.setDisable(folder.getExpand() != 1);
                    migrationCtxMenu.getItems().addAll(expandMigrationFolderItem, collapseMigrationFolderItem);
                    deleteMigrationFolderItem.setDisable(migrationTreeView.getRoot().getChildren().size() <= 1);
                    migrationCtxMenu.getItems().add(new javafx.scene.control.SeparatorMenuItem());
                    migrationCtxMenu.getItems().add(deleteMigrationFolderItem);
                } else {
                    migrationCtxMenu.getItems().addAll(newMigrationTaskItem, newMigrationFolderItem);
                }

                if (!migrationCtxMenu.getItems().isEmpty()) {
                    migrationCtxMenu.show(migrationTreeView, event.getScreenX(), event.getScreenY());
                }
            });

        } catch (Exception ex) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ex);
        }
    }

    /** 新建迁移任务（FXML 按钮 action / 右键菜单共用）。 */
    public void createMigrationTask() {
        com.dbboys.model.MigrationTask task = new com.dbboys.model.MigrationTask();
        // 默认挂到当前选中的文件夹，否则第一个文件夹
        TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
        if (selected != null && selected.getValue() instanceof com.dbboys.ui.treemodel.MigrationFolder folder) {
            task.setParentId(folder.getId());
        } else if (selected != null && selected.getValue() instanceof com.dbboys.model.MigrationTask
                && selected.getParent() != null
                && selected.getParent().getValue() instanceof com.dbboys.ui.treemodel.MigrationFolder parentFolder) {
            task.setParentId(parentFolder.getId());
        } else {
            java.util.List<com.dbboys.ui.treemodel.MigrationFolder> folders =
                    com.dbboys.infra.db.LocalDbRepository.getMigrationFolders();
            if (!folders.isEmpty()) {
                task.setParentId(folders.get(0).getId());
            }
        }
        MigrationDialogController dlg = new MigrationDialogController();
        com.dbboys.model.MigrationTask result =
                dlg.showAndWait(task, com.dbboys.infra.db.LocalDbRepository.getConnectLeafs());
        if (result != null) {
            if (result != task) {
                result.setParentId(task.getParentId());
            }
            persistNewMigrationTaskAsync(result, dlg.isStartRequested());
        }
    }

    /** 编辑选中的迁移任务。 */
    private void editMigrationTask() {
        long editStarted = System.nanoTime();
        log.info("Migration tree edit clicked: thread={}", Thread.currentThread().getName());
        TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
        if (selected == null || !(selected.getValue() instanceof com.dbboys.model.MigrationTask task)) {
            return;
        }
        if (task.isRunning()) {
            AlertUtil.CustomAlert(I18n.t("common.hint"),
                    I18n.t("migration.error.task_running", "Task is running, stop it first"));
            return;
        }
        log.info("Migration tree edit loading connections: taskId={}, thread={}",
                task.getId(), Thread.currentThread().getName());
        AppExecutor.runAsync(() -> {
            long connectsStarted = System.nanoTime();
            List<com.dbboys.model.Connect> connects =
                    com.dbboys.infra.db.LocalDbRepository.getConnectLeafs();
            log.info("Migration tree edit connections loaded: taskId={}, connects={}, elapsedMs={}",
                    task.getId(), connects.size(), elapsedMillis(connectsStarted));
            Platform.runLater(() -> {
                log.info("Migration tree edit opening dialog on FX: taskId={}, sinceClickMs={}",
                        task.getId(), elapsedMillis(editStarted));
                editMigrationTaskWithConnects(task, connects);
            });
        });
    }

    private void editMigrationTaskWithConnects(
            com.dbboys.model.MigrationTask task,
            List<com.dbboys.model.Connect> connects) {
        long dialogStarted = System.nanoTime();
        MigrationDialogController dlg = new MigrationDialogController();
        com.dbboys.model.MigrationTask result =
                dlg.showAndWait(task, connects);
        log.info("Migration tree edit dialog returned: taskId={}, saved={}, elapsedMs={}",
                task.getId(), result != null, elapsedMillis(dialogStarted));
        if (result != null) {
            if (result != task) {
                result.setId(task.getId());
                result.setParentId(task.getParentId());
            }
            persistUpdatedMigrationTaskAsync(result, dlg.isStartRequested(), true);
            // 编辑后运行状态重置为与新建任务一致（未开始、无运行记录）
            // 明细 tab 已打开则同步刷新
        }
    }

    private void addMigrationTaskToTree(com.dbboys.model.MigrationTask task) {
        TreeItem<TreeData> newItem = new TreeItem<>(task);
        for (TreeItem<TreeData> child : migrationTreeView.getRoot().getChildren()) {
            if (child.getValue() instanceof com.dbboys.ui.treemodel.MigrationFolder f
                    && f.getId() == task.getParentId()) {
                child.getChildren().add(newItem);
                if (!child.isExpanded()) {
                    child.setExpanded(true);
                }
                child.getChildren().sort((a, b) ->
                        a.getValue().getName().compareToIgnoreCase(b.getValue().getName()));
                migrationTreeView.getSelectionModel().clearSelection();
                migrationTreeView.getSelectionModel().select(newItem);
                migrationTreeView.scrollTo(migrationTreeView.getSelectionModel().getSelectedIndex());
                return;
            }
        }
        migrationTreeView.getRoot().getChildren().add(newItem);
        migrationTreeView.getSelectionModel().clearSelection();
        migrationTreeView.getSelectionModel().select(newItem);
    }

    /** 新建迁移任务分类（文件菜单 / 迁移任务树右键菜单共用）。 */
    public void createMigrationFolder() {
        HBox hbox = new HBox();
        hbox.getChildren().add(new Label(I18n.t("metadata.dialog.create_folder.name", "Enter folder name")));
        hbox.setAlignment(Pos.CENTER_LEFT);
        TextField textField = new TextField();
        textField.setPrefWidth(200);
        hbox.getChildren().add(textField);

        ButtonType btnOk = new ButtonType(I18n.t("common.confirm", "Confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType btnCancel = new ButtonType(I18n.t("common.cancel", "Cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dlg = AlertUtil.createContentDialog(
                I18n.t("migration.menu.new_folder", "新建任务分类"),
                hbox, 420, 180, btnOk, btnCancel);
        Button okBtn = dlg.getButton(btnOk);
        okBtn.setDisable(true);
        textField.textProperty().addListener((obs, o, n) -> {
            textField.setText(n.replace(" ", ""));
            if (n.isBlank()) {
                okBtn.setDisable(true);
            } else {
                boolean exists = false;
                for (TreeItem<TreeData> treeItem : migrationTreeView.getRoot().getChildren()) {
                    if (treeItem.getValue() instanceof com.dbboys.ui.treemodel.MigrationFolder existing
                            && existing.getName().equals(n)) {
                        exists = true;
                        break;
                    }
                }
                okBtn.setDisable(exists);
            }
        });

        if (dlg.showAndWait() == btnOk) {
            com.dbboys.ui.treemodel.MigrationFolder folder = new com.dbboys.ui.treemodel.MigrationFolder();
            folder.setName(textField.getText());
            folder.setExpand(1);
            com.dbboys.infra.db.LocalDbRepository.createMigrationFolder(folder);
            TreeItem<TreeData> item = new TreeItem<>(folder) {
                @Override
                public boolean isLeaf() {
                    return false;
                }
            };
            item.setExpanded(true);
            migrationTreeView.getRoot().getChildren().add(item);
        }
    }

    /** 移动任务到其他任务分类。 */
    private void migrationMoveTask() {
        TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
        if (selected == null || !(selected.getValue() instanceof com.dbboys.model.MigrationTask task)) {
            return;
        }

        HBox hbox = new HBox();
        hbox.getChildren().add(new Label(I18n.t("metadata.dialog.move_connection.target", "请选择移动到  ")));
        hbox.setAlignment(Pos.CENTER_LEFT);
        ChoiceBox<com.dbboys.ui.treemodel.MigrationFolder> choiceBox = new ChoiceBox<>();
        ObservableList<com.dbboys.ui.treemodel.MigrationFolder> folderList = FXCollections.observableArrayList();
        for (TreeItem<TreeData> treeItem : migrationTreeView.getRoot().getChildren()) {
            if (treeItem.getValue() instanceof com.dbboys.ui.treemodel.MigrationFolder f
                    && f.getId() != task.getParentId()) {
                folderList.add(f);
            }
        }
        if (folderList.isEmpty()) {
            AlertUtil.CustomAlert(I18n.t("common.hint"),
                    I18n.t("metadata.notice.no_target_folder", "No other folder available."));
            return;
        }
        choiceBox.setItems(folderList);
        choiceBox.getSelectionModel().select(0);
        choiceBox.setPrefWidth(150);
        hbox.getChildren().add(choiceBox);

        choiceBox.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            if (n != null) {
                task.setParentId(n.getId());
            }
        });
        task.setParentId(choiceBox.getSelectionModel().getSelectedItem().getId());

        ButtonType buttonTypeOk = new ButtonType(I18n.t("common.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType buttonTypeCancel = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("metadata.dialog.move_connection.title", "移动连接"),
                hbox, 430, 180, buttonTypeOk, buttonTypeCancel);

        if (dialog.showAndWait() == buttonTypeOk) {
            com.dbboys.infra.db.LocalDbRepository.updateMigrationTask(task);
            selected.getParent().getChildren().remove(selected);
            for (TreeItem<TreeData> child : migrationTreeView.getRoot().getChildren()) {
                if (child.getValue() instanceof com.dbboys.ui.treemodel.MigrationFolder f
                        && f.getId() == task.getParentId()) {
                    child.getChildren().add(selected);
                    if (!child.isExpanded()) {
                        child.setExpanded(true);
                    }
                    break;
                }
            }
        }
    }

    /** 重命名选中的迁移任务或任务分类。 */
    private void migrationRenameItem() {
        TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
        if (selected == null || selected.getValue() == null) {
            return;
        }
        TreeData data = selected.getValue();
        HBox hbox = new HBox();
        hbox.getChildren().add(new Label(I18n.t("metadata.dialog.rename.title", "Enter new name") + "  "));
        hbox.setAlignment(Pos.CENTER_LEFT);
        TextField textField = new TextField(data.getName());
        textField.setPrefWidth(200);
        hbox.getChildren().add(textField);

        ButtonType btnOk = new ButtonType(I18n.t("common.confirm", "Confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType btnCancel = new ButtonType(I18n.t("common.cancel", "Cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dlg = AlertUtil.createContentDialog(
                I18n.t("metadata.menu.rename", "Rename"),
                hbox, 420, 180, btnOk, btnCancel);
        Button okBtn = dlg.getButton(btnOk);
        okBtn.setDisable(true);
        textField.textProperty().addListener((obs, o, n) -> {
            if (!n.equals(textField.getText())) {
                return;
            }
            textField.setText(n.replace(" ", ""));
            String candidate = textField.getText();
            okBtn.setDisable(candidate.isBlank() || candidate.equals(data.getName()));
        });

        if (dlg.showAndWait() == btnOk) {
            String newName = textField.getText().trim();
            if (newName.isBlank() || newName.equals(data.getName())) {
                return;
            }
            if (data instanceof com.dbboys.model.MigrationTask task) {
                if (com.dbboys.infra.db.LocalDbRepository.checkMigrationTaskNameExists(newName, task.getId())) {
                    AlertUtil.CustomAlert(
                            I18n.t("common.error", "错误"),
                            String.format(I18n.t("migration.error.name_exists", "任务名称\"%s\"已被使用"), newName));
                    return;
                }
            } else {
                for (TreeItem<TreeData> treeItem : migrationTreeView.getRoot().getChildren()) {
                    if (treeItem.getValue() != data
                            && treeItem.getValue() instanceof com.dbboys.ui.treemodel.MigrationFolder existing
                            && existing.getName() != null
                            && existing.getName().equalsIgnoreCase(newName)) {
                        AlertUtil.CustomAlert(
                                I18n.t("common.error", "错误"),
                                String.format(I18n.t("markdown.tree.error.same_name_exists", "已存在同名文件/文件夹!")));
                        return;
                    }
                }
            }
            data.setName(newName);
            if (data instanceof com.dbboys.model.MigrationTask task) {
                com.dbboys.infra.db.LocalDbRepository.updateMigrationTask(task);
            } else if (data instanceof com.dbboys.ui.treemodel.MigrationFolder folder) {
                com.dbboys.infra.db.LocalDbRepository.updateMigrationFolder(folder);
            }
            migrationTreeView.refresh();
        }
    }

    /** 复制选中的迁移任务：生成唯一副本名并打开编辑器，保存后落库。 */
    private void copyMigrationTask() {
        TreeItem<TreeData> selected = migrationTreeView.getSelectionModel().getSelectedItem();
        if (selected == null || !(selected.getValue() instanceof com.dbboys.model.MigrationTask orig)) {
            return;
        }
        com.dbboys.model.MigrationTask copy = new com.dbboys.model.MigrationTask();
        String baseName = orig.getName();
        String copyName = baseName + "_1";
        int suffix = 2;
        java.util.List<com.dbboys.model.MigrationTask> allTasks =
                com.dbboys.infra.db.LocalDbRepository.getAllMigrationTasks();
        while (true) {
            boolean nameExists = false;
            for (com.dbboys.model.MigrationTask existing : allTasks) {
                if (existing.getName().equals(copyName)) {
                    nameExists = true;
                    break;
                }
            }
            if (!nameExists) break;
            copyName = baseName + "_" + suffix;
            suffix++;
        }
        copy.setName(copyName);
        copy.setParentId(orig.getParentId());
        copy.setSourceId(orig.getSourceId());
        copy.setTargetId(orig.getTargetId());
        copy.setSourceSqlmode(orig.getSourceSqlmode());
        copy.setTargetSqlmode(orig.getTargetSqlmode());
        copy.setSourceDatabase(orig.getSourceDatabase());
        copy.setSourceSchema(orig.getSourceSchema());
        copy.setTargetDatabase(orig.getTargetDatabase());
        copy.setTargetSchema(orig.getTargetSchema());
        copy.setMigrateDdl(orig.isMigrateDdl());
        copy.setMigrateData(orig.isMigrateData());
        copy.setOverwrite(orig.isOverwrite());
        copy.setTruncateTable(orig.isTruncateTable());
        copy.setReadThreadCount(orig.getReadThreadCount());
        copy.setWriteThreadCount(orig.getWriteThreadCount());
        copy.setObjectsJson(orig.getObjectsJson());
        copy.setMaskTables(orig.getMaskTables());
        copy.setMappingsJson(orig.getMappingsJson());
        copy.setInfo(orig.getInfo());

        MigrationDialogController dlg = new MigrationDialogController();
        com.dbboys.model.MigrationTask result =
                dlg.showAndWait(copy, com.dbboys.infra.db.LocalDbRepository.getConnectLeafs());
        if (result != null) {
            if (result != copy) {
                result.setParentId(copy.getParentId());
            }
            persistNewMigrationTaskAsync(result, dlg.isStartRequested());
        }
    }

    /** 按任务 id 在迁移任务树中查找并打开其明细 tab（拖拽落点用）。 */
    private static double elapsedMillis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000.0;
    }

    /** SQLite 迁移明细写入放到 IO 线程，保存后立即释放 JavaFX 线程。 */
    private void persistNewMigrationTaskAsync(com.dbboys.model.MigrationTask task,
                                              boolean startAfterSave) {
        List<com.dbboys.model.MigrationObjectRef> preview =
                task.getSavePreviewObjects() == null
                        ? List.of()
                        : List.copyOf(task.getSavePreviewObjects());
        com.dbboys.model.MigrationTask persistTask = task.copyForPersistence();
        com.dbboys.infra.db.LocalDbRepository.submitMigrationWrite(() -> {
            boolean saved = com.dbboys.infra.db.LocalDbRepository.createMigrationTask(persistTask);
            Platform.runLater(() -> {
                if (!saved) {
                    AlertUtil.CustomAlert(I18n.t("common.error", "Error"),
                            I18n.t("migration.error.save_failed", "Failed to save migration task"));
                    return;
                }
                task.setId(persistTask.getId());
                addMigrationTaskToTree(task);
                if (startAfterSave) {
                    com.dbboys.service.migration.MigrationTaskRunner.start(task);
                }
            });
        });
    }

    private void persistUpdatedMigrationTaskAsync(com.dbboys.model.MigrationTask task,
                                                  boolean startAfterSave,
                                                  boolean refreshMainTree) {
        List<com.dbboys.model.MigrationObjectRef> savedPreview =
                task.getSavePreviewObjects() == null
                        ? List.of()
                        : List.copyOf(task.getSavePreviewObjects());
        com.dbboys.model.MigrationTask persistTask = task.copyForPersistence();
        boolean previewReady = !savedPreview.isEmpty();
        if (previewReady) {
            long previewStarted = System.nanoTime();
            com.dbboys.service.migration.MigrationTaskRunner.resetRunStateUi(task, false);
            com.dbboys.ui.util.TabpaneUtil.refreshMigrationTaskTabIfOpen(
                    task.getId(), savedPreview);
            log.info("Migration preview refreshed: taskId={}, rows={}, elapsedMs={}",
                    task.getId(), savedPreview.size(), elapsedMillis(previewStarted));
        }
        com.dbboys.infra.db.LocalDbRepository.submitMigrationWrite(() -> {
            long saveStarted = System.nanoTime();
            log.info("Migration task save started: taskId={}, rows={}, thread={}",
                    persistTask.getId(), savedPreview.size(), Thread.currentThread().getName());
            boolean saved = com.dbboys.infra.db.LocalDbRepository.updateMigrationTask(persistTask);
            if (saved && previewReady) {
                com.dbboys.infra.db.LocalDbRepository.deleteMigrationTaskRunItemsByTask(persistTask.getId());
                com.dbboys.infra.db.LocalDbRepository.updateMigrationTaskRunInfo(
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
                if (refreshMainTree) {
                    migrationTreeView.refresh();
                }
                if (!previewReady) {
                    com.dbboys.service.migration.MigrationTaskRunner.resetRunState(task);
                    com.dbboys.ui.util.TabpaneUtil.refreshMigrationTaskTabIfOpen(task.getId());
                }
                if (startAfterSave) {
                    com.dbboys.service.migration.MigrationTaskRunner.start(task);
                }
            });
        });
    }

    private void openMigrationTaskTabById(String idText) {
        try {
            int taskId = Integer.parseInt(idText.trim());
            for (TreeItem<TreeData> folderItem : migrationTreeView.getRoot().getChildren()) {
                for (TreeItem<TreeData> taskItem : folderItem.getChildren()) {
                    if (taskItem.getValue() instanceof com.dbboys.model.MigrationTask task
                            && task.getId() == taskId) {
                        com.dbboys.ui.util.TabpaneUtil.addCustomMigrationTaskTab(task);
                        return;
                    }
                }
            }
        } catch (NumberFormatException ignored) {
        }
    }


    public void createSshLeaf() {
        // Default to first folder, like database connections do
        SshConnect newConn = new SshConnect();
        java.util.List<com.dbboys.ui.treemodel.SshFolder> folders = com.dbboys.infra.db.LocalDbRepository.getSshFolders();

        if (!folders.isEmpty()) {
            newConn.setParentId(folders.get(0).getId());
        }
        showSshConnectDialog(newConn, true);
    }

    private void createSshFolder() {

        HBox hbox = new HBox();
        hbox.getChildren().add(new Label(I18n.t("metadata.dialog.create_folder.name", "Enter folder name")));
        hbox.setAlignment(Pos.CENTER_LEFT);
        TextField textField = new TextField();
        textField.setPrefWidth(200);
        hbox.getChildren().add(textField);

        ButtonType btnOk = new ButtonType(I18n.t("common.confirm", "Confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType btnCancel = new ButtonType(I18n.t("common.cancel", "Cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dlg = AlertUtil.createContentDialog(
                I18n.t("main.menu.file.add_ssh_folder", "新建SSH连接分类"),
                hbox, 420, 180, btnOk, btnCancel);
        Button okBtn = dlg.getButton(btnOk);
        okBtn.setDisable(true);
        textField.textProperty().addListener((obs, o, n) -> {
            textField.setText(n.replace(" ", ""));
            if (n.isBlank()) {
                okBtn.setDisable(true);
            } else {
                // Check for duplicate folder name
                boolean exists = false;
                for (TreeItem<TreeData> treeItem : sshTreeView.getRoot().getChildren()) {
                    if (treeItem.getValue() instanceof com.dbboys.ui.treemodel.SshFolder existing
                            && existing.getName().equals(n)) {
                        exists = true;
                        break;
                    }
                }
                okBtn.setDisable(exists);
            }
        });


        if (dlg.showAndWait() == btnOk) {
            com.dbboys.ui.treemodel.SshFolder folder = new com.dbboys.ui.treemodel.SshFolder();
            folder.setName(textField.getText());
            folder.setExpand(1);
            com.dbboys.infra.db.LocalDbRepository.createSshFolder(folder);
            TreeItem<TreeData> item = new TreeItem<>(folder) {
                @Override
                public boolean isLeaf() {
                    return false;
                }
            };
            item.setExpanded(true);
            sshTreeView.getRoot().getChildren().add(item);
        }
    }

    private void testSshConnection(com.dbboys.model.SshConnect sc) {
        AppExecutor.runAsync(() -> {
            long start = System.currentTimeMillis();
            try {
                var tunnel = SshTunnelUtil.createTunnel(sc);
                tunnel.close();
                long elapsed = System.currentTimeMillis() - start;
                Platform.runLater(() ->
                    AlertUtil.CustomAlert(I18n.t("common.hint"),
                            String.format(I18n.t("createconnect.notice.test_success"), elapsed)));
            } catch (Exception ex) {
                log.error("SSH test failed", ex);
                Platform.runLater(() ->
                    AlertUtil.CustomAlert(I18n.t("common.error"),
                            String.format(I18n.t("createconnect.error.ssh_tunnel_failed"), ex.getMessage())));
            }
        });
    }

    private void showSshConnectDialog(com.dbboys.model.SshConnect sshConnect, boolean isNew) {
        int oldParentId = sshConnect.getParentId();
        SshConnectDialogController dlgCtrl = new SshConnectDialogController(sshConnect, isNew);
        if (dlgCtrl.showAndWait()) {
            // Re-parent the tree item if the folder changed (edit case)
            if (!isNew && sshConnect.getParentId() != oldParentId) {
                for (TreeItem<TreeData> child : sshTreeView.getRoot().getChildren()) {
                    if (child.getValue() instanceof com.dbboys.ui.treemodel.SshFolder f
                            && f.getId() == oldParentId) {
                        // Find and remove the item from old folder
                        TreeItem<TreeData> toRemove = null;
                        for (TreeItem<TreeData> conn : child.getChildren()) {
                            if (conn.getValue() instanceof com.dbboys.model.SshConnect sc
                                    && sc.getId() == sshConnect.getId()) {
                                toRemove = conn;
                                break;
                            }
                        }
                        if (toRemove != null) {
                            child.getChildren().remove(toRemove);
                            // Add to new folder
                            for (TreeItem<TreeData> target : sshTreeView.getRoot().getChildren()) {
                                if (target.getValue() instanceof com.dbboys.ui.treemodel.SshFolder tf
                                        && tf.getId() == sshConnect.getParentId()) {
                                    target.getChildren().add(toRemove);
                                    if (!target.isExpanded()) {
                                        target.setExpanded(true);
                                    }
                                    break;
                                }
                            }
                        }
                        break;
                    }
                }
            }
            if (isNew) {
                addSshToTree(sshConnect);
            }
        }
        sshTreeView.refresh();
    }

    private void addSshToTree(com.dbboys.model.SshConnect sc) {
        TreeItem<TreeData> newItem = new TreeItem<>(sc);
        // Find parent folder and add
        for (TreeItem<TreeData> child : sshTreeView.getRoot().getChildren()) {
            if (child.getValue() instanceof com.dbboys.ui.treemodel.SshFolder f
                    && f.getId() == sc.getParentId()) {
                child.getChildren().add(newItem);
                if (!child.isExpanded()) {
                    child.setExpanded(true);
                }
                // Sort by name and select the new item (matching createConnectLeaf)
                child.getChildren().sort((a, b) ->
                        a.getValue().getName().compareToIgnoreCase(b.getValue().getName()));
                sshTreeView.getSelectionModel().clearSelection();
                sshTreeView.getSelectionModel().select(newItem);
                sshTreeView.scrollTo(sshTreeView.getSelectionModel().getSelectedIndex());
                return;
            }
        }
        // No matching folder — add at root level
        sshTreeView.getRoot().getChildren().add(newItem);
        sshTreeView.getRoot().getChildren().sort((a, b) ->
                a.getValue().getName().compareToIgnoreCase(b.getValue().getName()));
        sshTreeView.getSelectionModel().clearSelection();
        sshTreeView.getSelectionModel().select(newItem);
        sshTreeView.scrollTo(sshTreeView.getSelectionModel().getSelectedIndex());
    }

    /** Move SSH connection to a different folder (matching database connection "Move To"). */
    private void sshMoveConnection() {
        TreeItem<TreeData> selected = sshTreeView.getSelectionModel().getSelectedItem();
        if (selected == null || !(selected.getValue() instanceof com.dbboys.model.SshConnect sc)) {
            return;
        }

        HBox hbox = new HBox();
        hbox.getChildren().add(new Label(I18n.t("metadata.dialog.move_connection.target", "请选择移动到  ")));
        hbox.setAlignment(Pos.CENTER_LEFT);
        ChoiceBox<com.dbboys.ui.treemodel.SshFolder> choiceBox = new ChoiceBox<>();
        ObservableList<com.dbboys.ui.treemodel.SshFolder> folderList = FXCollections.observableArrayList();
        for (TreeItem<TreeData> treeItem : sshTreeView.getRoot().getChildren()) {
            if (treeItem.getValue() instanceof com.dbboys.ui.treemodel.SshFolder f
                    && f.getId() != sc.getParentId()) {
                folderList.add(f);
            }
        }
        if (folderList.isEmpty()) {
            AlertUtil.CustomAlert(I18n.t("common.hint"), I18n.t("metadata.notice.no_target_folder", "No other folder available."));
            return;
        }
        choiceBox.setItems(folderList);
        choiceBox.getSelectionModel().select(0);
        choiceBox.setPrefWidth(150);
        hbox.getChildren().add(choiceBox);

        // Set the target folder id into the SshConnect on selection change
        choiceBox.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> {
            if (n != null) {
                sc.setParentId(n.getId());
            }
        });
        // Also set it immediately for the default selection
        sc.setParentId(choiceBox.getSelectionModel().getSelectedItem().getId());

        ButtonType buttonTypeOk = new ButtonType(I18n.t("common.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType buttonTypeCancel = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("metadata.dialog.move_connection.title", "移动连接"),
                hbox, 430, 180, buttonTypeOk, buttonTypeCancel);

        if (dialog.showAndWait() == buttonTypeOk) {
            com.dbboys.infra.db.LocalDbRepository.updateSsh(sc);
            selected.getParent().getChildren().remove(selected);
            // Add to target folder
            for (TreeItem<TreeData> child : sshTreeView.getRoot().getChildren()) {
                if (child.getValue() instanceof com.dbboys.ui.treemodel.SshFolder f
                        && f.getId() == sc.getParentId()) {
                    child.getChildren().add(selected);
                    if (!child.isExpanded()) {
                        child.setExpanded(true);
                    }
                    break;
                }
            }
        }
    }

    /** Rename the selected SSH connect or folder. */
    private void sshRenameItem() {
        TreeItem<TreeData> selected = sshTreeView.getSelectionModel().getSelectedItem();
        if (selected == null) {
            return;
        }
        TreeData data = selected.getValue();
        if (data == null) {
            return;
        }
        if (data instanceof com.dbboys.model.SshConnect sc) {
            HBox hbox = new HBox();
            hbox.getChildren().add(new Label(I18n.t("metadata.dialog.rename.title", "Enter new name") + "  "));
            hbox.setAlignment(Pos.CENTER_LEFT);
            TextField textField = new TextField(sc.getName());
            textField.setPrefWidth(200);
            hbox.getChildren().add(textField);

            ButtonType btnOk = new ButtonType(I18n.t("common.confirm", "Confirm"), ButtonBar.ButtonData.OK_DONE);
            ButtonType btnCancel = new ButtonType(I18n.t("common.cancel", "Cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
            AlertUtil.ContentDialog dlg = AlertUtil.createContentDialog(
                    I18n.t("metadata.menu.rename", "Rename"),
                    hbox, 420, 180, btnOk, btnCancel);
            Button okBtn = dlg.getButton(btnOk);
            okBtn.setDisable(true);
            textField.textProperty().addListener((obs, o, n) -> {
                textField.setText(n.replace(" ", ""));
                if (n.isBlank() || n.equals(sc.getName())) {
                    okBtn.setDisable(true);
                } else {
                    // Check for duplicate name across all SSH connections
                    boolean exists = false;
                    for (TreeItem<TreeData> folderChild : sshTreeView.getRoot().getChildren()) {
                        for (TreeItem<TreeData> connChild : folderChild.getChildren()) {
                            if (connChild.getValue() instanceof com.dbboys.model.SshConnect existing
                                    && existing.getName().equals(n)) {
                                exists = true;
                                break;
                            }
                        }
                        if (exists) break;
                    }
                    okBtn.setDisable(exists);
                }
            });

            if (dlg.showAndWait() == btnOk) {
                sc.setName(textField.getText());
                com.dbboys.infra.db.LocalDbRepository.updateSsh(sc);
                sshTreeView.refresh();
            }
        } else if (data instanceof com.dbboys.ui.treemodel.SshFolder folder) {
            HBox hbox = new HBox();
            hbox.getChildren().add(new Label(I18n.t("metadata.dialog.rename.title", "Enter new name") + "  "));
            hbox.setAlignment(Pos.CENTER_LEFT);
            TextField textField = new TextField(folder.getName());
            textField.setPrefWidth(200);
            hbox.getChildren().add(textField);

            ButtonType btnOk = new ButtonType(I18n.t("common.confirm", "Confirm"), ButtonBar.ButtonData.OK_DONE);
            ButtonType btnCancel = new ButtonType(I18n.t("common.cancel", "Cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
            AlertUtil.ContentDialog dlg = AlertUtil.createContentDialog(
                    I18n.t("metadata.menu.rename", "Rename"),
                    hbox, 420, 180, btnOk, btnCancel);
            Button okBtn = dlg.getButton(btnOk);
            okBtn.setDisable(true);
            textField.textProperty().addListener((obs, o, n) -> {
                textField.setText(n.replace(" ", ""));
                if (n.isBlank() || n.equals(folder.getName())) {
                    okBtn.setDisable(true);
                } else {
                    // Check for duplicate folder name
                    boolean exists = false;
                    for (TreeItem<TreeData> treeItem : sshTreeView.getRoot().getChildren()) {
                        if (treeItem.getValue() instanceof com.dbboys.ui.treemodel.SshFolder existing
                                && existing.getName().equals(n)) {
                            exists = true;
                            break;
                        }
                    }
                    okBtn.setDisable(exists);
                }
            });

            if (dlg.showAndWait() == btnOk) {
                folder.setName(textField.getText());
                com.dbboys.infra.db.LocalDbRepository.updateSshFolder(folder);
                sshTreeView.refresh();
            }
        }
    }

    /** Check if an SSH connection name already exists (excluding the one being edited). */
    private boolean sshNameExists(com.dbboys.model.SshConnect sc) {
        for (TreeItem<TreeData> folderChild : sshTreeView.getRoot().getChildren()) {
            for (TreeItem<TreeData> connChild : folderChild.getChildren()) {
                if (connChild.getValue() instanceof com.dbboys.model.SshConnect existing
                        && existing.getName().equals(sc.getName())
                        && existing.getId() != sc.getId()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Check if an SSH folder name already exists (excluding the one being edited). */
    private boolean sshFolderNameExists(com.dbboys.ui.treemodel.SshFolder folder) {
        for (TreeItem<TreeData> treeItem : sshTreeView.getRoot().getChildren()) {
            if (treeItem.getValue() instanceof com.dbboys.ui.treemodel.SshFolder existing
                    && existing.getName().equals(folder.getName())
                    && existing.getId() != folder.getId()) {
                return true;
            }
        }
        return false;
    }

    private void initStatusBar() {
        //状态栏
        snapshotRootButton.setOnAction(event->{
            SnapshotUtil.snapshotRoot();

        });

        statusBackSqlStopButton.setOnAction(event->{
            BackgroundSqlService.cancelAllTasks();

            NotificationUtil.showNotification(noticePane, I18n.t("main.notice.cancelled_all_tasks"));

        });

        statusBackSqlListButton.setOnAction(event->{
            PopupWindowUtil.openSqlTaskPopupWindow();
        });
        statusBackSqlListButton.disableProperty().bind(statusBackSqlStopButton.disableProperty());

        statusBackSqlProgress.visibleProperty().bind(statusBackSqlStopButton.disableProperty().not());
    }

    private void initBackgroundTasks() {
        //清理sql历史记录保留1000行
        AppExecutor.runAsync(() -> { LocalDbRepository.deleteSqlHistory();  });
        //运行一次搜索，避免首次搜索慢
        AppExecutor.runAsync(() -> MarkdownSearchUtil.warmUpIndex());
    }

    //初始化数据库，响应恢复出厂设置
    public void initDB() {
        UpgradeUtil.initDB();
    }

    public void openPreferences() {
        PreferencesDialog.showAndWait();
    }
    public void community()  {
        CustomGenericStyledArea.openUrl("https://www.dbboys.com/comm/");
    }
    public void checkVersion()  {
        UpgradeUtil.checkVersion();
    }




    public void aboutdbboys() {
        PopupWindowUtil.openAboutWindow();
    }

    public void showCompatibilityList() {
        PopupWindowUtil.openCompatibilityListWindow();
    }

    //文件-新建连接响应函数

    public void createConnectLeaf(){
        TreeViewUtil.showCreateConnectDialog(null,false);
    }


    public void rebuildMarkdownIndex(){
        MarkdownSearchUtil.buildIndex();
    }

    @FXML
    public void sendAiMessage() {
        if (aiController != null) {
            aiController.sendAiMessage();
        }
    }

    //文件-新建数据库连接分类响应函数

    public void createConnectFolder() {
        TreeViewUtil.createConnectFolder(databaseMetaTreeView);
    }

    //文件-新建SSH连接分类响应函数

    public void createSshConnectFolder() {
        createSshFolder();
    }


    //文件-断开所有连接响应函数
    public void disconnectAll() {
        for (TreeItem<TreeData> ti : AppState.getDatabaseMetaTreeView().getRoot().getChildren()) {
            TreeViewUtil.disconnectFolder(ti);
        }
    };


    public void openSqlFile(){
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle(I18n.t("main.filechooser.select_sql"));
        File scriptsDir = new File("scripts");
        if (scriptsDir.isDirectory()) {
            File desktopDir = new File(System.getProperty("user.home") + File.separator + "Desktop");
            if (desktopDir.exists()) fileChooser.setInitialDirectory(desktopDir);
        }
        fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("SQL Files", "*.sql"));
        fileChooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
        List<File> selectedFiles = fileChooser.showOpenMultipleDialog(AppState.getWindow());
        if (selectedFiles != null && !selectedFiles.isEmpty()) {
            for (File selectedFile : selectedFiles) {
                String tabName = selectedFile.getName();
                Boolean isOpened = false;
                for (Tab tab : sqlTabPane.getTabs()) {
                    if (tab instanceof CustomSqlTab customSqlTab
                            && customSqlTab.filePath.equals(selectedFile.getAbsolutePath())) {
                        isOpened = true;
                        sqlTabPane.getSelectionModel().select(tab);
                        break;
                    }
                }
                if (!isOpened) {
                    CustomSqlTab newtab = new CustomSqlTab(tabName);
                    newtab.filePath = selectedFile.getAbsolutePath();
                    newtab.openSqlFile();
                    sqlTabPane.getTabs().add(newtab);
                    sqlTabPane.getSelectionModel().select(newtab);
                    addRecentFilePath(selectedFile.getAbsolutePath());
                }
            }
        }
    }


    public void checkInstallEnv(){
        RemoteEnvCheckWizard.startWizard((Stage) AppState.getWindow());
    }
    public void installGBase8S(){
        RemoteDatabaseProviders.gbase8s().startInstallWizard((Stage) AppState.getWindow());
    }

    public void unInstallGBase8S(){
        RemoteDatabaseProviders.gbase8s().startUninstallWizard((Stage) AppState.getWindow());
    }

    public void parseGbaseLogicalLog(){
        com.dbboys.ui.dialog.OnlogParseDialog.showDialog(AppState.getWindow());
    }

    public void parseGbaseInspectionData(){
        com.dbboys.ui.dialog.InspectionParseDialog.showDialog(AppState.getWindow());
    }

    public void exportGbaseInspectionScript(){
        String scriptName = "GBase8schk.sh";
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle(I18n.t("main.menu.config.export_inspection_script_gbase"));
        fileChooser.setInitialFileName(scriptName);
        File desktopDir = new File(System.getProperty("user.home") + File.separator + "Desktop");
        if (desktopDir.exists()) fileChooser.setInitialDirectory(desktopDir);
        fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Shell Script", "*.sh"));
        fileChooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
        File target = fileChooser.showSaveDialog(AppState.getWindow());
        if (target == null) {
            return;
        }
        try {
            // 发布版脚本打包在 jar 内（/scripts/GBase8schk.sh），开发环境回退到 scripts/ 目录
            try (InputStream in = MainController.class.getResourceAsStream("/scripts/" + scriptName)) {
                if (in != null) {
                    Files.copy(in, target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.copy(Path.of("scripts", scriptName).toAbsolutePath().normalize(), target.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
            NotificationUtil.showMainNotification(
                    I18n.t("inspection.export.script_done", "巡检脚本已导出到%s")
                            .formatted(target.getAbsolutePath()));
        } catch (IOException e) {
            log.error("导出巡检脚本失败", e);
            AlertUtil.CustomAlert(I18n.t("common.error"), e.getMessage());
        }
    }

    public void deepGbaseInspection(){
        com.dbboys.ui.dialog.InspectionDeepDialog.showDialog(AppState.getWindow());
    }

    public void installInformix(){
        RemoteDatabaseProviders.informix().startInstallWizard((Stage) AppState.getWindow());
    }

    public void unInstallInformix(){
        RemoteDatabaseProviders.informix().startUninstallWizard((Stage) AppState.getWindow());
    }

    public void installMysql(){
        RemoteDatabaseProviders.mysql().startInstallWizard((Stage) AppState.getWindow());
    }

    public void unInstallMysql(){
        RemoteDatabaseProviders.mysql().startUninstallWizard((Stage) AppState.getWindow());
    }

    public void installOracle(){
        RemoteDatabaseProviders.oracle().startInstallWizard((Stage) AppState.getWindow());
    }

    public void unInstallOracle(){
        RemoteDatabaseProviders.oracle().startUninstallWizard((Stage) AppState.getWindow());
    }

    public void installDameng(){
        RemoteDatabaseProviders.dameng().startInstallWizard((Stage) AppState.getWindow());
    }

    public void unInstallDameng(){
        RemoteDatabaseProviders.dameng().startUninstallWizard((Stage) AppState.getWindow());
    }

    public void installPostgresql(){
        RemoteDatabaseProviders.postgresql().startInstallWizard((Stage) AppState.getWindow());
    }

    public void unInstallPostgresql(){
        RemoteDatabaseProviders.postgresql().startUninstallWizard((Stage) AppState.getWindow());
    }

    public void installKingbase(){
        RemoteDatabaseProviders.kingbase().startInstallWizard((Stage) AppState.getWindow());
    }

    public void unInstallKingbase(){
        RemoteDatabaseProviders.kingbase().startUninstallWizard((Stage) AppState.getWindow());
    }

    public void installGbase8c(){
        RemoteDatabaseProviders.gbase8c().startInstallWizard((Stage) AppState.getWindow());
    }

    public void unInstallGbase8c(){
        RemoteDatabaseProviders.gbase8c().startUninstallWizard((Stage) AppState.getWindow());
    }

    public void installOpengauss(){
        RemoteDatabaseProviders.opengauss().startInstallWizard((Stage) AppState.getWindow());
    }

    public void unInstallOpengauss(){
        RemoteDatabaseProviders.opengauss().startUninstallWizard((Stage) AppState.getWindow());
    }

    public void setLanguageZh() {
        applyLanguage(Locale.SIMPLIFIED_CHINESE, "main.notice.language_switched.zh");
    }

    public void setLanguageEn() {
        applyLanguage(Locale.ENGLISH, "main.notice.language_switched.en");
    }

    public void setLanguageZhHant() {
        applyLanguage(Locale.TRADITIONAL_CHINESE, "main.notice.language_switched.zh_tw");
    }

    private void applyLanguage(Locale locale, String noticeKey) {
        I18n.setLocale(locale);
        ConfigManager.setProperty("UI_LANG", locale.toLanguageTag());
        NotificationUtil.showMainNotification(I18n.t(noticeKey));
    }

    public void setThemeDark() {
        applyTheme(AppState.THEME_DARK, "main.notice.theme_switched.dark");
    }

    public void setThemeLight() {
        applyTheme(AppState.THEME_LIGHT, "main.notice.theme_switched.light");
    }

    private void applyTheme(String theme, String noticeKey) {
        AppState.setCurrentTheme(theme);
        NotificationUtil.showMainNotification(I18n.t(noticeKey));
    }
}
