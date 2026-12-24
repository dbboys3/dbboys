package com.dbboys.ui.controller;

import com.dbboys.core.PlatformCapability;
import com.dbboys.app.AppContext;
import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.core.ConnectionService;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.service.SqlexeService;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.app.AppErrorHandler;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.infra.util.SqlErrorUtil;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.Connect;
import com.dbboys.model.Schema;
import com.dbboys.model.TreeData;
import com.dbboys.dialect.genericjdbc.GeneralJdbcDialect;
import com.dbboys.ui.component.completion.provider.SchemaObjectsFetcher;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.BooleanBinding;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TableView;
import javafx.scene.control.TreeItem;
import javafx.scene.image.Image;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;

public class SqlConnectionHandler {
    private static final Logger log = LogManager.getLogger(SqlConnectionHandler.class);

    private final SqlTabController ctrl;
    private final ConnectionService connectionService;
    private final SqlexeService sqlexeService;
    private volatile long connectionAttemptVersion;
    private volatile Future<?> connectionAttempt;

    public SqlConnectionHandler(SqlTabController ctrl, ConnectionService connectionService, SqlexeService sqlexeService) {
        this.ctrl = ctrl;
        this.connectionService = connectionService;
        this.sqlexeService = sqlexeService;
    }

    public void setupConnectionListener() {
        ctrl.sqlConnectChoiceBox.getSelectionModel().selectedItemProperty().addListener(
                (obs, oldVal, newVal) -> {
                    if (ctrl.suppressConnectChange) {
                        return;
                    }
                    if (newVal == ctrl.defaultConnect) {
                        handleDefaultConnectSelected();
                    } else {
                        handleConnectChanged(oldVal, newVal);
                    }
                });
    }

    private void handleDefaultConnectSelected() {
        supersedeConnectionAttempt();
        ctrl.sqlConnect.setConn(null);
        applyConnectIcon(null);
        applySqlHeaderIconState(false);
        ctrl.sqlConnectChoiceBoxDbIcon.setVisible(true);
        ctrl.sqlConnectChoiceBoxLoadingIcon.setVisible(false);
        try {
            ctrl.sqlDbChoiceBox.getItems().clear();
            ctrl.sqlDbChoiceBox.setValue(ctrl.defaultDatabase);
        } finally {
        }
        ctrl.sqlUserTextField.setText("N/A");
        ctrl.sqlSqlModeChoiceBox.setVisible(false);
        ctrl.sqlCommitModeChoiceBox.getSelectionModel().select(0);
        ctrl.sqlCommitModeChoiceBox.setVisible(true);
        ctrl.sqlRecordButton.setVisible(true);
        ctrl.sqlReadOnlyLabel.setVisible(false);
    }

    private void handleConnectChanged(Connect oldVal, Connect newVal) {
        long requestId = supersedeConnectionAttempt();
        ctrl.sqlConnectChoiceBoxDbIcon.setVisible(false);
        ctrl.sqlConnectChoiceBoxLoadingIcon.setVisible(true);
        ctrl.sqlSqlModeChoiceBox.setVisible(false);
        connectionAttempt = AppExecutor.submit(() -> {
            try {
                Connection conn = null;
                try {
                    conn = connectionService.createConnection(newVal);
                    connectionService.changeCommitMode(conn, ctrl.sqlCommitModeChoiceBox.getSelectionModel().getSelectedIndex());
                } catch (Exception e) {
                    closeQuietly(conn);
                    conn = null;
                    if (isCurrentConnectionAttempt(requestId)) {
                        handleConnectSelectionFailure(e);
                    }
                }
                if (conn != null) {
                    if (!isCurrentConnectionAttempt(requestId)) {
                        closeQuietly(conn);
                        return;
                    }
                    if (ctrl.sqlConnect.getConn() != null)
                        try {
                            ctrl.closeResultSet();
                            ctrl.sqlConnect.getConn().close();
                        } catch (SQLException e) {
                            log.error("Error closing connection: {}", e.getMessage());
                            AppErrorHandler.handle(e);
                        }
                    ctrl.sqlConnect = newVal;
                    ctrl.sqlConnect.setConn(conn);
                    ctrl.currentResultSetTabController.sqlConnect = ctrl.sqlConnect;
                    /* 这里会导致拖动非默认字符集数据库到右边后，sqlconnect字符集被重置为默认，这段代码看起来不需要
                    try {
                        connectionService.refreshRuntimeConnectInfo(ctrl.sqlConnect);
                    } catch (Exception e) {
                        log.debug("Refresh runtime connect info failed", e);
                    }
                    */

                    refreshMetaTreeForConnect();
                    updateConnectIcon(requestId);
                    loadDatabasesForConnect(requestId);
                } else {
                    if (!isCurrentConnectionAttempt(requestId)) {
                        return;
                    }
                    if (oldVal == ctrl.defaultConnect)
                        Platform.runLater(() -> ctrl.sqlConnectChoiceBox.setValue(ctrl.defaultConnect));
                    else
                        Platform.runLater(() -> ctrl.sqlConnectChoiceBox.setValue(ctrl.sqlConnect));
                }
            } finally {
                if (requestId == connectionAttemptVersion) {
                    connectionAttempt = null;
                }
            }
        });
    }

    private long supersedeConnectionAttempt() {
        long requestId = ++connectionAttemptVersion;
        Future<?> previousAttempt = connectionAttempt;
        connectionAttempt = null;
        if (previousAttempt != null) {
            previousAttempt.cancel(true);
        }
        return requestId;
    }

    private boolean isCurrentConnectionAttempt(long requestId) {
        return requestId == connectionAttemptVersion && !Thread.currentThread().isInterrupted();
    }

    private void handleConnectSelectionFailure(Exception e) {
        log.error("SQL editor connection selection failed.", e);
        Platform.runLater(() -> AlertUtil.CustomAlert(I18n.t("common.error"), buildConnectionErrorMessage(e)));
    }

    private String buildConnectionErrorMessage(Exception e) {
        if (e instanceof SQLException se) {
            return "[" + se.getErrorCode() + "]" + se.getMessage();
        }
        String message = e == null ? null : e.getMessage();
        return message == null || message.isBlank() ? String.valueOf(e) : message;
    }

    private void closeQuietly(Connection conn) {
        if (conn == null) {
            return;
        }
        try {
            conn.close();
        } catch (SQLException closeEx) {
            log.debug("Close failed SQL editor connection after selection failure.", closeEx);
        }
    }

    private void refreshMetaTreeForConnect() {
        for (TreeItem<TreeData> ti : AppState.getDatabaseMetaTreeView().getRoot().getChildren()) {
            for (TreeItem<TreeData> t : ti.getChildren()) {
                Connect connect = (Connect) t.getValue();
                if (t.getValue().getName().equals(ctrl.sqlConnect.getName())) {
                    try {
                        if (connect.getConn() == null || connect.getConn().isClosed()) {
                            t.setExpanded(false);
                            t.setExpanded(true);
                        } else {
                            if (!connectionService.testConn(connect)) {
                                connect.setConn(null);
                                t.setExpanded(false);
                                t.setExpanded(true);
                            }
                        }
                    } catch (SQLException e) {
                        AppErrorHandler.handle(e);
                    }
                }
            }
        }
    }

    private void updateConnectIcon(long requestId) {
        Platform.runLater(() -> {
            if (!isCurrentConnectionAttempt(requestId)) {
                return;
            }
            applyConnectIcon(ctrl.sqlConnect == null ? null : ctrl.sqlConnect.getDbtype());
            applySqlHeaderIconState(ctrl.sqlConnect != null && ctrl.sqlConnect.getConn() != null);

            if (ctrl.sqlConnect.getReadonly()) {
                ctrl.sqlRecordButton.setVisible(false);
                ctrl.sqlCommitModeChoiceBox.setVisible(false);
                ctrl.sqlReadOnlyLabel.setVisible(true);
            } else {
                ctrl.sqlRecordButton.setVisible(true);
                ctrl.sqlCommitModeChoiceBox.setVisible(true);
                ctrl.sqlReadOnlyLabel.setVisible(false);
            }
        });
    }

    private void applyConnectIcon(String dbType) {
        DatabasePlatform.IconInfo info = resolveIconInfo(dbType);
        if (info != null && info.raster()) {
            ctrl.sqlConnectIconImage.setImage(new Image(info.path()));
            ctrl.sqlConnectIconImage.setVisible(true);
            ctrl.sqlConnectIconPath.setVisible(false);
            return;
        }
        ctrl.sqlConnectIconImage.setImage(null);
        ctrl.sqlConnectIconImage.setVisible(false);
        ctrl.sqlConnectIconPath.setVisible(true);
        if (info != null) {
            ctrl.sqlConnectIconPath.setContent(info.path());
            ctrl.sqlConnectIconPath.setScaleX(info.scaleX());
            ctrl.sqlConnectIconPath.setScaleY(info.scaleY());
        } else {
            ctrl.sqlConnectIconPath.setContent(IconPaths.CONNECTION_LINK);
            ctrl.sqlConnectIconPath.setScaleX(0.6);
            ctrl.sqlConnectIconPath.setScaleY(0.6);
        }
        IconFactory.applyDatabaseIconStyle(
                ctrl.sqlConnectIconPath, info != null ? info.color() : "#64748B");
        // Graphic is a fixed-size StackPane from SqlTabUiHelper.setupConnectIcons(); only mutate sqlConnectIconPath.
    }

    private void applySqlHeaderIconState(boolean connected) {
        SqlTabUiHelper.applySqlHeaderIconState(ctrl.sqlConnectIconPath, connected);
        SqlTabUiHelper.applySqlHeaderIconState(ctrl.sqlDbIconPath, connected);
        SqlTabUiHelper.applySqlHeaderIconState(ctrl.sqlUserIconPath, connected);
    }

    private void loadDatabasesForConnect(long requestId) {
        try {
            // Three-level catalog model: fill the combo box with schema nodes
            // (each carrying parentDb) so switching picks the correct database+schema.
            DatabasePlatform platform = DatabasePlatformResolver.getInstance()
                    .getPlatform(ctrl.sqlConnect.getDbtype());
            List<CatalogNode> dbNames;
            String initialSchemaName = null;
            if (platform != null && platform.usesCatalogSchemaLevel()
                    && !platform.has(PlatformCapability.SQL_PANEL_COMBO_USES_DATABASES)) {
                dbNames = loadCatalogSchemaComboItems();
                initialSchemaName = resolveInitialSchemaName(dbNames);
            } else {
                dbNames = new ArrayList<>(sqlexeService.getDatabases(ctrl.sqlConnect));
            }
            if (!isCurrentConnectionAttempt(requestId)) {
                return;
            }
            ctrl.databaseChoiceBoxList = FXCollections.observableArrayList(dbNames);
            String schemaToSelect = initialSchemaName;
            Platform.runLater(() -> {
                if (!isCurrentConnectionAttempt(requestId)) {
                    return;
                }
                ctrl.sqlDbChoiceBox.setValue(ctrl.defaultDatabase);
                ctrl.sqlDbChoiceBox.setItems(ctrl.databaseChoiceBoxList);
                if (schemaToSelect != null) {
                    selectSchemaByName(schemaToSelect);
                } else {
                    selectCurrentDatabase();
                }
                ctrl.sqlUserTextField.setText(ctrl.sqlConnect.getUsername());
                ctrl.sqlConnectChoiceBoxDbIcon.setVisible(true);
                ctrl.sqlConnectChoiceBoxLoadingIcon.setVisible(false);
            });
        } catch (SQLException e) {
            if (!isCurrentConnectionAttempt(requestId)) {
                return;
            }
            log.error("Load SQL editor databases failed.", e);
            if (SqlErrorUtil.isDisconnectError(ctrl.sqlConnect, e)) {
                ctrl.connectionDisconnected();
            } else {
                AppErrorHandler.handle(e);
                Platform.runLater(() -> {
                    ctrl.sqlConnectChoiceBoxDbIcon.setVisible(true);
                    ctrl.sqlConnectChoiceBoxLoadingIcon.setVisible(false);
                });
            }
        }
    }

    /**
     * PostgreSQL DATABASE_SCHEMA model: the connection is bound to one database,
     * so list only that database's schemas, each carrying parentDb, and the combo
     * box displays {@code schema@database}.
     */
    private List<CatalogNode> loadCatalogSchemaComboItems() throws SQLException {
        com.dbboys.core.MetadataRepository metadata =
                DatabasePlatformResolver.getInstance().metadata(ctrl.sqlConnect);
        List<Schema> schemas = metadata.getSchemas(ctrl.sqlConnect.getConn());
        String parentDb = ctrl.sqlConnect.getCatalog();
        for (Schema s : schemas) {
            s.setParentDb(parentDb);
        }
        schemas.sort((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(
                a == null ? "" : a.getName(), b == null ? "" : b.getName()));
        return new ArrayList<>(schemas);
    }

    /**
     * 三层模型初始应选中的模式名：拖入模式节点时 sessionCatalog 即模式名，直接匹配；
     * 拖入库节点时 sessionCatalog 是库名、匹配不到任何模式，回退到连接当前实际模式。
     * 在后台线程调用（可能执行 current_schema() 查询）。
     */
    private String resolveInitialSchemaName(List<CatalogNode> schemas) {
        String sessionDb = ctrl.sqlConnect.getSessionCatalog();
        if (sessionDb != null && !sessionDb.isBlank()) {
            for (CatalogNode item : schemas) {
                if (item.getName().equalsIgnoreCase(sessionDb)) {
                    return item.getName();
                }
            }
        }
        try (java.sql.Statement stmt = ctrl.sqlConnect.getConn().createStatement();
             java.sql.ResultSet rs = stmt.executeQuery("SELECT current_schema()")) {
            if (rs.next()) {
                return rs.getString(1);
            }
        } catch (SQLException ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        return null;
    }

    private void selectSchemaByName(String schemaName) {
        int i = 0;
        for (CatalogNode item : ctrl.databaseChoiceBoxList) {
            if (item.getName().equalsIgnoreCase(schemaName)) {
                ctrl.sqlDbChoiceBox.getSelectionModel().select(i);
                return;
            }
            i++;
        }
    }

    private void selectCurrentDatabase() {
        String sessionDb = ctrl.sqlConnect.getSessionCatalog();
        if (sessionDb == null || sessionDb.isBlank()) {
            sessionDb = ctrl.sqlConnect.getCatalog();
        }
        if ((sessionDb == null || sessionDb.isBlank())
                && "GENERAL JDBC".equalsIgnoreCase(ctrl.sqlConnect.getDbtype())) {
            sessionDb = GeneralJdbcDialect.suggestedDatabaseFromJdbcUrl(ctrl.sqlConnect.getIp());
        }
        if (sessionDb != null) {
            int colonIdx = sessionDb.indexOf(":GBASEDBT");
            if (colonIdx >= 0) {
                sessionDb = sessionDb.substring(0, colonIdx);
            }
        }
        if (sessionDb != null && !sessionDb.isBlank() && selectDatabaseByName(sessionDb)) {
            return;
        }
        // sessionCatalog 匹配不到列表项时（如残留的会话目标），回落到连接的库（catalog）
        String catalog = ctrl.sqlConnect.getCatalog();
        if (catalog != null && !catalog.isBlank()
                && (sessionDb == null || !catalog.equalsIgnoreCase(sessionDb))) {
            selectDatabaseByName(catalog);
        }
    }

    private boolean selectDatabaseByName(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        int i = 0;
        for (CatalogNode item : ctrl.databaseChoiceBoxList) {
            if (item.getName().equalsIgnoreCase(name)) {
                ctrl.sqlDbChoiceBox.getSelectionModel().select(i);
                return true;
            }
            i++;
        }
        return false;
    }

    public void setupDatabaseListener() {
        ctrl.sqlDbChoiceBox.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, newValue) -> {
            if (ctrl.suppressDbChange) {
                return;
            }
            if (newValue == null) {
                return;
            }

            if (!newValue.equals(oldValue) && !newValue.equals(ctrl.defaultDatabase)) {
                boolean switchedExistingDatabase = oldValue != null && !oldValue.equals(ctrl.defaultDatabase);
                boolean changedFromPlaceholderToDifferentDatabase = oldValue == ctrl.defaultDatabase
                        && !isCurrentSessionDatabase(newValue);
                ConnectionService.ChangeDefaultDatabaseResult result = null;
                if (switchedExistingDatabase || changedFromPlaceholderToDifferentDatabase) {
                    ctrl.prepareForDatabaseSwitch();
                    result = sqlexeService.activeDatabase(ctrl.sqlConnect, newValue);
                    if (result != null && result.isReconnected()) {
                        ctrl.closeResultSet();
                    }
                }
                if (result != null && !result.isSuccess() && !result.isDisconnected()) {
                    Platform.runLater(() -> {
                        ctrl.suppressDbChange = true;
                        ctrl.sqlDbChoiceBox.setValue(oldValue);
                        ctrl.suppressDbChange = false;
                    });
                } else if (result == null || result.isSuccess()) {
                    ctrl.updateSqlModeChoicebox(sqlexeService.getSqlMode(ctrl.sqlConnect, ctrl.sqlConnect.getConn()));
                    if (switchedExistingDatabase || changedFromPlaceholderToDifferentDatabase) {
                        applyCommitModeAfterDatabaseSwitch(newValue, result != null && result.isReconnected());
                    } else if (ctrl.sqlCommitModeChoiceBox.getSelectionModel().getSelectedIndex() == 1) {
                        tryApplyManualCommitMode();
                    }
                    // Trigger background fetch of schema objects for autocomplete (FROM/JOIN hints)
                    SchemaObjectsFetcher.fetchAsync(ctrl.sqlConnect, newValue);
                    if (!ctrl.sqlInit.isEmpty()) {
                        Platform.runLater(() -> {
                            ctrl.sqlEditCodeArea.appendText(ctrl.sqlInit);
                            ctrl.sqlEditCodeArea.selectRange(0, ctrl.sqlEditCodeArea.getLength());
                            ctrl.sqlRunButton.fire();
                            ctrl.sqlInit = "";
                        });
                    }
                } else if (result.isDisconnected()) {
                    ctrl.connectionDisconnected();
                }
            }
        });
    }

    private boolean isCurrentSessionDatabase(CatalogNode database) {
        if (database == null || database.getName() == null || database.getName().isBlank()) {
            return false;
        }
        // 三层模型的模式项不算“已是当前”：编辑器新建连接只到了库、未 SET search_path，
        // 必须走一次切换（幂等），否则拖模式节点打开后实际落在默认模式
        if (database instanceof Schema) {
            return false;
        }
        // 两层模型（oracle/dameng/db2）的模式项同理：连接只到了库，模式是会话级目标，
        // 新建连接尚未 SET CURRENT SCHEMA，必须走一次切换（幂等）。
        try {
            DatabasePlatform platform = DatabasePlatformResolver.getInstance()
                    .getPlatform(ctrl.sqlConnect.getDbtype());
            if (platform != null && platform.catalogModel() == DatabasePlatform.CatalogModel.SCHEMA) {
                return false;
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        String sessionDb = ctrl.sqlConnect == null ? null : ctrl.sqlConnect.getSessionCatalog();
        return sessionDb != null && !sessionDb.isBlank() && database.getName().equalsIgnoreCase(sessionDb);
    }

    private void applyCommitModeAfterDatabaseSwitch(CatalogNode database, boolean reconnected) {
        if (isNoLogDatabase(database)) {
            tryApplyAutoCommitModeAndSelectAuto();
            return;
        }
        if (reconnected) {
            tryApplySelectedCommitMode();
        }
    }

    private void tryApplyAutoCommitModeAndSelectAuto() {
        if (ctrl.sqlConnect.getConn() == null) {
            return;
        }
        try {
            ctrl.sqlConnect.getConn().setAutoCommit(true);
            Platform.runLater(() -> {
                ctrl.sqlTransactionText.set("");
                ctrl.suppressCommitModeChange = true;
                try {
                    ctrl.sqlCommitModeChoiceBox.getSelectionModel().select(0);
                } finally {
                    ctrl.suppressCommitModeChange = false;
                }
            });
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            handleCommitModeApplyFailure(e);
        }
    }

    private void tryApplyManualCommitMode() {
        if (ctrl.sqlConnect.getConn() == null || ctrl.sqlCommitModeChoiceBox.getSelectionModel().getSelectedIndex() != 1) {
            return;
        }
        try {
            ctrl.sqlConnect.getConn().setAutoCommit(false);
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            handleCommitModeApplyFailure(e);
        }
    }

    private void tryApplySelectedCommitMode() {
        if (ctrl.sqlConnect.getConn() == null) {
            return;
        }
        try {
            boolean autoCommit = ctrl.sqlCommitModeChoiceBox.getSelectionModel().getSelectedIndex() == 0;
            ctrl.sqlConnect.getConn().setAutoCommit(autoCommit);
            if (autoCommit) {
                ctrl.sqlTransactionText.set("");
            }
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            handleCommitModeApplyFailure(e);
        }
    }

    private void handleCommitModeApplyFailure(SQLException e) {
        log.error(e.getMessage(), e);
        if (SqlErrorUtil.isDisconnectError(ctrl.sqlConnect, e)) {
            ctrl.connectionDisconnected();
        } else {
            AppErrorHandler.handle(e);
        }
    }

    private boolean isNoLogDatabase(CatalogNode database) {
        return database != null
                && database.getDbLog() != null
                && "nolog".equalsIgnoreCase(database.getDbLog().trim());
    }

    public void setupCommitModeListener() {
        ctrl.sqlCommitModeChoiceBox.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, newValue) -> {
            if (ctrl.suppressCommitModeChange || newValue == null) {
                return;
            }
            int selectedIndex = ctrl.sqlCommitModeChoiceBox.getSelectionModel().getSelectedIndex();
            if (selectedIndex < 0 || ctrl.sqlConnect == null || ctrl.sqlConnect.getConn() == null) {
                return;
            }
            boolean autoCommit = selectedIndex == 0;
            try {
                if (ctrl.sqlConnect.getConn().getAutoCommit() != autoCommit) {
                    ctrl.sqlConnect.getConn().setAutoCommit(autoCommit);
                }
                if (autoCommit) {
                    ctrl.sqlTransactionText.set("");
                }
            } catch (SQLException e) {
                log.error(e.getMessage(), e);
                if (SqlErrorUtil.isDisconnectError(ctrl.sqlConnect, e)) {
                    ctrl.connectionDisconnected();
                } else {
                    AppErrorHandler.handle(e);
                    Platform.runLater(() -> {
                        ctrl.suppressCommitModeChange = true;
                        try {
                            ctrl.sqlCommitModeChoiceBox.getSelectionModel().select(oldValue);
                        } finally {
                            ctrl.suppressCommitModeChange = false;
                        }
                    });
                }
            }
        });
    }

    public void setupDefaultConnectionState() {
        ctrl.defaultConnect.setName(I18n.t("sql.connect.select_prompt"));
        ctrl.defaultDatabase.setName(I18n.t("common.na"));
        ctrl.sqlConnectChoiceBox.setValue(ctrl.defaultConnect);
        ctrl.sqlDbChoiceBox.setValue(ctrl.defaultDatabase);
        ctrl.sqlUserTextField.setText(I18n.t("common.na"));
        ctrl.sqlCommitModeChoiceBox.getSelectionModel().selectFirst();

        ctrl.sqlEditCodeArea.setOnExecuteRequest(() -> ctrl.sqlRunButton.fire());
        ctrl.sqlEditCodeArea.setExecuteDisabledSupplier(ctrl.sqlRunButton::isDisable);
        ctrl.sqlConnect = ctrl.defaultConnect;
    }

    public void loadConnectChoices() {
        List<Connect> connect_list = new ArrayList<>();
        for (TreeItem<TreeData> ti : AppState.getDatabaseMetaTreeView().getRoot().getChildren()) {
            for (TreeItem<TreeData> t : ti.getChildren()) {
                Connect newConnect = new Connect((Connect) t.getValue());
                newConnect.setConn(null);
                connect_list.add(newConnect);
            }
        }
        ObservableList<Connect> dbtypelist = FXCollections.observableArrayList(connect_list);
        ctrl.sqlConnectChoiceBox.setItems(dbtypelist);
        if (ctrl.sqlConnectChoiceBox.getValue() == null) {
            ctrl.sqlConnectChoiceBox.setValue(ctrl.defaultConnect);
        }
    }

    public void bindHeaderControls() {
        ctrl.sqlConnectChoiceBox.disableProperty().bind(Bindings.or(
                ctrl.transactionBox.visibleProperty(),
                ctrl.sqlExecuteProcessStackPane.visibleProperty()
        ));
        ctrl.transactionBox.visibleProperty().bind(
                Bindings.createBooleanBinding(
                        () -> ctrl.sqlTransactionText.get() != null && !ctrl.sqlTransactionText.get().isEmpty(),
                        ctrl.sqlTransactionText)
        );
        ctrl.transactionBox.managedProperty().bind(ctrl.transactionBox.visibleProperty());
        ctrl.transactionCommitButton.disableProperty().bind(ctrl.sqlExecuteProcessStackPane.visibleProperty());
        ctrl.transactionRollbackButton.disableProperty().bind(ctrl.sqlExecuteProcessStackPane.visibleProperty());
        ctrl.sqlConnectChoiceBoxIconStackPane.disableProperty().bind(ctrl.sqlConnectChoiceBox.disableProperty());
        /*这两个disable绑定无效，改用透明度设置，删除绑定 
        ctrl.sqlDbIconPane.disableProperty().bind(ctrl.sqlConnectChoiceBox.disableProperty());
        ctrl.sqlUserIconPane.disableProperty().bind(ctrl.sqlConnectChoiceBox.disableProperty());
        */
        BooleanBinding generalJdbcToolbar = Bindings.createBooleanBinding(
                ctrl::isGeneralJdbcToolbarSelection,
                ctrl.sqlConnectChoiceBox.valueProperty());
        BooleanBinding dbUserDisabled = Bindings.or(ctrl.sqlConnectChoiceBox.disableProperty(), generalJdbcToolbar);
        BooleanBinding dbSelectionDisabled = dbUserDisabled.or(
                ctrl.sqlConnectChoiceBoxLoadingIcon.visibleProperty());
        ctrl.sqlDbChoiceBox.disableProperty().bind(dbSelectionDisabled);
        ctrl.sqlSqlModeChoiceBox.disableProperty().bind(ctrl.sqlConnectChoiceBox.disableProperty());
        ctrl.sqlCommitModeChoiceBox.disableProperty().bind(ctrl.sqlConnectChoiceBox.disableProperty());
        ctrl.sqlUserTextField.disableProperty().bind(dbUserDisabled);

        ctrl.sqlStopButton.disableProperty().bind(ctrl.sqlExecuteProcessStackPane.visibleProperty().not());
        ctrl.sqlRunButton.disableProperty().bind(Bindings.or(
                ctrl.sqlExecuteProcessStackPane.visibleProperty(),
                ctrl.sqlConnectChoiceBoxLoadingIcon.visibleProperty()
        ));
        ctrl.sqlExplainButton.disableProperty().bind(
                Bindings.or(
                        Bindings.or(ctrl.sqlExecuteProcessStackPane.visibleProperty(),
                                ctrl.sqlConnectChoiceBoxLoadingIcon.visibleProperty()),
                        generalJdbcToolbar
                ));

        ctrl.resultsetTabPane.prefWidthProperty().bind(ctrl.bottomPane.widthProperty());
        ctrl.resultsetTabPane.prefHeightProperty().bind(ctrl.bottomPane.heightProperty());
        ctrl.resultsetTotalTableView.prefWidthProperty().bind(ctrl.bottomPane.widthProperty());
        ctrl.resultsetTotalTableView.prefHeightProperty().bind(ctrl.bottomPane.heightProperty());
        ctrl.resultsetTotalTableView.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        ctrl.resultsetTotalTableView.getSelectionModel().setCellSelectionEnabled(true);
        ctrl.resultsetTotalTableView.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
    }

    public void initializeConnectList() {
        List<Connect> connect_list = new ArrayList<>();
        for (TreeItem<TreeData> ti : AppState.getDatabaseMetaTreeView().getRoot().getChildren()) {
            for (TreeItem<TreeData> t : ti.getChildren()) {
                if (t.getValue().getName().equals(ctrl.sqlConnectChoiceBox.getSelectionModel().getSelectedItem().getName())) {
                } else {
                    Connect newConnect = new Connect((Connect) t.getValue());
                    newConnect.setConn(null);
                    connect_list.add(newConnect);
                }
            }
        }
        ObservableList<Connect> dbtypelist = FXCollections.observableArrayList(connect_list);
        ctrl.sqlConnectChoiceBox.getItems().retainAll(ctrl.sqlConnectChoiceBox.getSelectionModel().getSelectedItem());
        ctrl.sqlConnectChoiceBox.getItems().addAll(dbtypelist);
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
}
