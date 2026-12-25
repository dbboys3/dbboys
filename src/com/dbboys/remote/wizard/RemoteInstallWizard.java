package com.dbboys.remote.wizard;
import com.dbboys.remote.RemoteDatabaseProvider;
import com.dbboys.app.RemoteDatabaseProviders;
import com.dbboys.remote.RemoteHostProfile;
import com.dbboys.remote.RemoteInstallExecutionContext;
import com.dbboys.remote.RemoteInstallField;
import com.dbboys.remote.RemoteInstallStepSpec;
import com.dbboys.remote.RemoteSessionClient;
import com.dbboys.remote.RemoteStepException;
import com.dbboys.remote.RemoteSystemInfoCollector;
import com.dbboys.remote.RemoteSystemInfoSnapshot;

import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.ui.component.*;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.dialog.CustomWindowFrameUtil;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.dialog.SqlExportManager;
import com.dbboys.ui.util.MenuItemUtil;
import com.dbboys.ui.util.SshConnectionPicker;
import com.dbboys.model.Connect;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.swing.filechooser.FileSystemView;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.text.SimpleDateFormat;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

public class RemoteInstallWizard {
    private static final Logger log = LogManager.getLogger(RemoteInstallWizard.class);
    private static final int TOTAL_STEPS = 5;
    /** 步骤失败原因短于该长度时直接在弹窗中展示，否则提示检查日志。 */
    private static final int ERROR_DETAIL_MAX_LENGTH = 100;
    private static final double DIALOG_WIDTH = 600;
    private static final double DIALOG_HEIGHT = 430;
    private static final DoubleProperty progress = new SimpleDoubleProperty(0);
    private static final IntegerProperty currentStep = new SimpleIntegerProperty(1);
    private static final String BROWSE_ICON_PATH = "M9.8438 1.7184 Q12.0469 1.7184 13.9219 2.7965 Q15.7969 3.8746 16.8906 5.7496 Q18 7.609 18 9.8278 Q18 12.4684 16.4688 14.6246 L21.8906 20.0934 Q22.2656 20.4371 22.2812 20.9684 Q22.3125 21.484 21.9531 21.8746 Q21.5938 22.2496 21.0938 22.2809 Q20.5938 22.2965 20.2031 21.9684 L14.6406 16.4528 Q12.4844 17.984 9.8438 17.984 Q7.625 17.984 5.75 16.8903 Q3.8906 15.7809 2.8125 13.9059 Q1.7344 12.0309 1.7344 9.8278 Q1.7344 7.609 2.8125 5.7496 Q3.8906 3.8746 5.75 2.7965 Q7.625 1.7184 9.8438 1.7184 ZM9.8438 4.2496 Q8.3594 4.2496 7.0625 4.9996 Q5.7656 5.7496 5.0156 7.0465 Q4.2656 8.3434 4.2656 9.8278 Q4.2656 11.3121 5.0156 12.609 Q5.7656 13.9059 7.0625 14.6559 Q8.3594 15.3903 9.8594 15.3903 Q11.375 15.3903 12.6406 14.6559 Q13.9219 13.9059 14.6562 12.6403 Q15.4062 11.359 15.4062 9.859 Q15.4062 8.3434 14.6562 7.0778 Q13.9219 5.7965 12.6406 5.0309 Q11.375 4.2496 9.8438 4.2496 Z";
    private static final String DOWNLOAD_ICON_PATH = "M19.0156 9 L15 9 L15 3 L9 3 L9 9 L5 9 L12 16.9844 L19.0156 9 ZM4.0156 19 L20 19 L20 21 L4.0156 21 L4.0156 19 Z";

    // 存储用户输入信息
    private static String hostname;
    private static int port = 22;
    private static String username = "root";
    private static String password;
    private static File selectedFile;
    private static String remoteFilePath;
    private static Double freeDiskSize;

    //系统信息
    private static String machineInfo;
    private static String osInfo;
    private static String kernelInfo;
    private static String cpuInfo;
    private static String memInfo;
    private static String diskInfo;
    private static String fileSystemInfo;
    private static final RemoteSessionClient remoteClient = new RemoteSessionClient();

    //安装面板
    private static final List<CustomInstallStepHbox> installStepBoxes = new ArrayList<>();


    // 步骤管理
    private static StackPane contentStack; // 用于切换步骤内容
    private static Stage mainDialog; // 主对话框
    private static DialogPane mainDialogPane;
    private static SimpleStringProperty mainDialogTitle;

    // 步骤内容面板（保存引用，用于状态保持）
    private static Node step1Pane, step2Pane, step3Pane, step4Pane, step5Pane;

    // 输入组件引用（用于跨步骤获取数据）
    private static CustomUserTextField hostField;
    private static CustomUserTextField portField;
    private static CustomPasswordField passField;
    private static CustomUserTextField userField;
    /** Auth type dropdown: index 0 = password, 1 = key. */
    private static ChoiceBox<String> authTypeChoiceBox;
    private static CustomUserTextField keyPathField;
    private static CustomPasswordField keyPassphraseField;
    /** "Use existing SSH connection" dropdown; index 0 is manual entry. */
    private static ChoiceBox<String> sshConnectionChoiceBox;
    /** Shared dropdown content/selection logic (saved SSH connections). */
    private static SshConnectionPicker sshConnectionPicker;
    private static CustomUserTextField remotePathField;
    private static CustomUserTextField installFilePathField;
    private static CustomInlineCssTextArea systemInfoArea;
    private static CustomInlineCssTextArea databaseInfoArea;
    private static HBox backgroundHBox;
    private static Button stopButton;
    private static Label runningLabel;
    private static ToggleGroup uploadToggleGroup = new ToggleGroup();
    private static RadioButton notUploadedRadioButton = new RadioButton();
    private static RadioButton uploadedRadioButton = new RadioButton();
    private static final ObservableList<InstallConfigItem> installConfigItems = FXCollections.observableArrayList();
    private static RemoteDatabaseProvider activeProvider = RemoteDatabaseProviders.gbase8s();

    private static final class InstallConfigItem {
        private final String id;
        private String name;
        private String value;
        private String description;
        private final List<String> options;

        private InstallConfigItem(String id, String name, String value, String description) {
            this(id, name, value, description, List.of());
        }

        private InstallConfigItem(String id, String name, String value, String description,
                                  List<String> options) {
            this.id = id;
            this.name = name;
            this.value = value;
            this.description = description;
            this.options = options == null ? List.of() : List.copyOf(options);
        }

        private InstallConfigItem(InstallConfigItem other) {
            this(other.id, other.name, other.value, other.description, other.options);
        }
    }

    /** Lightweight SFTP entry used by the remote browse popup. */
    private static final class FileEntry {
        final String name;
        final long bytes;
        final boolean isDir;
        final boolean isLink;
        final String modified;
        FileEntry(String n, long b, boolean d, boolean l, String m) { name = n; bytes = b; isDir = d; isLink = l; modified = m; }
    }


    // 入口方法：启动向导
    public static void startWizard(Stage parent) {
        startWizard(parent, RemoteDatabaseProviders.gbase8s());
    }

    public static void startWizard(Stage parent, RemoteDatabaseProvider provider) {
        if (!RemoteWizardGuard.tryAcquire()) {
            AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                    I18n.t("remote.wizard.error.task_running", "已有安装/卸载任务正在进行，请先完成或关闭该面板后再试。"), wizardOwner());
            return;
        }
        try {
            activeProvider = provider == null ? RemoteDatabaseProviders.gbase8s() : provider;
            initMainDialog(parent);
            currentStep.set(1);
            updateWizardState();
            RemoteWizardGuard.activate(mainDialog);
            mainDialog.setOnHidden(e -> {
                saveInstallResultToDesktop();
                RemoteWizardGuard.release(mainDialog);
            });
            mainDialog.show();
        } catch (RuntimeException e) {
            RemoteWizardGuard.release();
            throw e;
        }
    }

    // 初始化主对话框
    private static void initMainDialog(Stage parent) {
        mainDialog = new Stage();
        mainDialogTitle = new SimpleStringProperty();
        mainDialogTitle.bind(Bindings.createStringBinding(
                () -> I18n.t("remote.install.title.product.format", "%s 远程安装向导 - 步骤 %d/%d")
                        .formatted(activeProviderName(), currentStep.get(), TOTAL_STEPS),
                I18n.localeProperty(),
                currentStep
        ));
        mainDialogPane = new DialogPane();
        mainDialogPane.getButtonTypes().setAll(ButtonType.PREVIOUS, ButtonType.NEXT, ButtonType.FINISH, ButtonType.CANCEL);
        mainDialogPane.setHeader(null);
        CustomWindowFrameUtil.PopupSize popupSize =
                CustomWindowFrameUtil.fitToScreen(
                        DIALOG_WIDTH, DIALOG_HEIGHT, 540, 380, parent);
        mainDialogPane.setMinSize(
                popupSize.minWidth(), popupSize.minHeight() - 28);
        mainDialogPane.setPrefSize(
                popupSize.width(), popupSize.height() - 28);
        mainDialogPane.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        // 创建按钮
        // 获取按钮实例
        Button previousBtn = (Button) mainDialogPane.lookupButton(ButtonType.PREVIOUS);
        Button nextBtn = (Button) mainDialogPane.lookupButton(ButtonType.NEXT);
        Button finishBtn = (Button) mainDialogPane.lookupButton(ButtonType.FINISH);
        Button cancelBtn = (Button) mainDialogPane.lookupButton(ButtonType.CANCEL);
        previousBtn.textProperty().bind(I18n.bind("common.previous", "上一步"));
        nextBtn.textProperty().bind(I18n.bind("common.next", "下一步"));
        finishBtn.textProperty().bind(I18n.bind("common.finish", "完成"));
        cancelBtn.textProperty().bind(I18n.bind("common.cancel", "取消"));



        // 加载指示器
        ImageView imageView = IconFactory.imageView(IconPaths.LOADING_GIF, 12, 12, true);
        imageView.setFitWidth(12);
        imageView.setFitHeight(12);
        stopButton = new Button("");
        stopButton.setGraphic(IconFactory.group(IconPaths.SQL_STOP, 0.7, IconFactory.stopColor()));
        Tooltip stopTooltip = new Tooltip();
        stopTooltip.textProperty().bind(I18n.bind("remote.install.tooltip.stop", "停止当前任务"));
        stopButton.setTooltip(stopTooltip);
        runningLabel=new Label("");
        HBox imageHBox = new HBox(imageView, runningLabel, stopButton);
        imageHBox.getStyleClass().add("modal-progress-card");
        imageHBox.setAlignment(Pos.CENTER);
        imageHBox.setMaxHeight(15);
        //imageHBox.setMaxWidth(100);
        stopButton.setFocusTraversable(false);
        stopButton.getStyleClass().add("small");
        backgroundHBox = new HBox(imageHBox);
        backgroundHBox.setAlignment(Pos.CENTER);
        backgroundHBox.getStyleClass().add("modal-progress-overlay");
        backgroundHBox.setVisible(false);


        //绑定属性
        previousBtn.disableProperty().bind(backgroundHBox.visibleProperty());
        nextBtn.disableProperty().bind(backgroundHBox.visibleProperty());
        finishBtn.disableProperty().bind(backgroundHBox.visibleProperty());


        // 初始化步骤内容
        initStepPanes(parent);

        // 初始化StackPane
        contentStack = new StackPane();
        contentStack.getChildren().addAll(step1Pane, step2Pane, step3Pane, step4Pane, step5Pane, backgroundHBox);
        // 步骤内容可能超出 contentStack 区域（StackPane 不裁剪子节点，超出部分居中溢出），
        // 导致执行中的覆盖面板遮不住底下的文字；按 contentStack 边界裁剪子内容
        javafx.scene.shape.Rectangle contentClip = new javafx.scene.shape.Rectangle();
        contentClip.widthProperty().bind(contentStack.widthProperty());
        contentClip.heightProperty().bind(contentStack.heightProperty());
        contentStack.setClip(contentClip);


        // 显示初始步骤
        showCurrentStep();



        // 设置对话框内容
        mainDialogPane.setContent(contentStack);
        CustomWindowFrameUtil.Frame frame = CustomWindowFrameUtil.createPopup(
                mainDialog,
                mainDialogTitle,
                mainDialogPane,
                popupSize.width(),
                popupSize.height(),
                false,
                parent
        );
        centerDialogToParent(mainDialog, parent);

        // 按钮事件
        previousBtn.addEventFilter(ActionEvent.ACTION, event -> {
            if (currentStep.get() > 1) {
                currentStep.set(currentStep.get() - 1);
                updateWizardState(); // 触发按钮状态更新
            }
            event.consume();
        });
        cancelBtn.setOnAction(event -> mainDialog.close());

        progress.addListener((obs, old, val) -> {
            int percentage = (int) (val.doubleValue() * 100);
            runningLabel.setText(" " + I18n.t("remote.install.status.uploading", "正在上传安装包... %d%%").formatted(percentage));
        });
        nextBtn.addEventFilter(ActionEvent.ACTION, event -> {
            switch (currentStep.get()){
                case 1:
                    if(hostField.getText().trim().isEmpty()){
                        event.consume();
                        hostField.requestFocus();
                    }
                    else if(portField.getText().trim().isEmpty()){
                        event.consume();
                        portField.requestFocus();
                    }
                    else if(userField.getText().trim().isEmpty()){
                        event.consume();
                        userField.requestFocus();
                    }
                    else if(authTypeChoiceBox.getSelectionModel().getSelectedIndex() == 0
                            && passField.getText().trim().isEmpty()){
                        event.consume();
                        passField.requestFocus();
                    }
                    else if(authTypeChoiceBox.getSelectionModel().getSelectedIndex() == 1
                            && keyPathField.getText().trim().isEmpty()){
                        event.consume();
                        keyPathField.requestFocus();
                    }else {
                        backgroundHBox.setVisible(true);
                        hostname = hostField.getText().trim();
                        username = userField.getText().trim();
                        try {
                            port = Integer.parseInt(portField.getText().trim());
                        } catch (NumberFormatException e) {
                            port = 22;
                        }
                        password = passField.getText();

                        // 连接测试任务
                        Task<Void> runningTask = new Task<>() {
                            @Override
                            protected Void call() throws Exception {
                                try {
                                    remoteClient.connect(username, hostname, port, password,
                                            authTypeChoiceBox.getSelectionModel().getSelectedIndex() == 1,
                                            keyPathField.getText().trim(), keyPassphraseField.getText(), 20000);
                                    return null;
                                } catch (Exception e) {
                                    throw new Exception(I18n.t("remote.install.error.connect_failed", "连接失败: %s").formatted(e.getMessage()));
                                }
                            }
                        };

                        // 任务完成处理
                        runningTask.setOnSucceeded(e -> {
                            //backgroundHBox.setVisible(false);
                            runningLabel.setText(" " + I18n.t("remote.install.status.loading_system_info", "正在获取系统信息..."));
                            systemInfoArea.setStyle(0,systemInfoArea.getLength(),"");
                            systemInfoArea.replaceText("");
                            // 自动进入下一步
                            currentStep.set(currentStep.get() + 1);
                            updateWizardState();

                            //第二步自动执行，并显示执行结果
                            Task<Void> systeminfoTask = new Task<>() {
                                @Override
                                protected Void call() throws Exception {
                                    try {
                                        RemoteSystemInfoSnapshot snapshot = RemoteSystemInfoCollector.collect(remoteClient);
                                        machineInfo = snapshot.machineInfo();
                                        osInfo = snapshot.osInfo();
                                        cpuInfo = snapshot.cpuInfo();
                                        memInfo = snapshot.memoryInfo();
                                        fileSystemInfo = snapshot.fileSystemInfo();
                                        diskInfo = snapshot.diskInfo();
                                        kernelInfo = snapshot.kernelInfo();
                                        // 显示信息
                                        Platform.runLater(() -> {
                                            systemInfoArea.replaceText("");
                                            RemoteSystemInfoCollector.appendSystemInfo(systemInfoArea, snapshot);
                                            systemInfoArea.showParagraphAtTop(0);
                                        });
                                    } catch (Exception e) {
                                        throw new Exception(I18n.t("remote.install.error.system_info_failed", "获取系统信息失败: %s").formatted(e.getMessage()));
                                        //String errorMsg = "获取系统信息失败: " + e.getMessage();
                                        //Platform.runLater(() -> {
                                        //    systemInfoArea.replaceText(errorMsg + "\n");
                                        //   showErrorDialog(null, "信息获取失败", errorMsg);
                                        // });
                                    }
                                    return null;
                                }

                            };
                            // 任务完成处理
                            systeminfoTask.setOnSucceeded(e1 -> {
                                backgroundHBox.setVisible(false);

                            });

                            systeminfoTask.setOnFailed(e1 -> {
                                backgroundHBox.setVisible(false);
                                log.error("Remote install system info failed", systeminfoTask.getException());
                                String error = systeminfoTask.getException().getMessage();
                                AlertUtil.CustomAlert(I18n.t("common.error", "错误"), error, wizardOwner());
                            });

                            AppExecutor.runTask(systeminfoTask);
                            stopButton.setOnAction(event1->{
                                systeminfoTask.cancel();
                                backgroundHBox.setVisible(false);
                            });
                            mainDialog.setOnCloseRequest(event1 -> {
                                systeminfoTask.cancel();
                                remoteClient.disconnect();
                            });
                            cancelBtn.setOnAction(event1->{
                                systeminfoTask.cancel();
                                remoteClient.disconnect();
                                mainDialog.close();
                            });

                        });

                        runningTask.setOnFailed(e -> {
                            backgroundHBox.setVisible(false);
                            log.error("Remote install connect failed", runningTask.getException());
                            String error = runningTask.getException().getMessage();
                            AlertUtil.CustomAlert(I18n.t("common.error", "错误"), error, wizardOwner());
                        });


                        AppExecutor.runTask(runningTask);
                        stopButton.setOnAction(event1->{
                            runningTask.cancel();
                            backgroundHBox.setVisible(false);
                        });

                        mainDialog.setOnCloseRequest(event1 -> {
                            runningTask.cancel();
                            remoteClient.disconnect();
                        });
                        cancelBtn.setOnAction(event1->{
                            runningTask.cancel();
                            remoteClient.disconnect();
                            mainDialog.close();
                        });
                    }
                    runningLabel.setText(" " + I18n.t("remote.install.status.connecting", "正在连接..."));
                    break;
                case 2:
                    currentStep.set(currentStep.get() + 1);
                    updateWizardState();
                    break;
                case 3:
                    if(notUploadedRadioButton.isSelected()) {
                        if(installFilePathField.getText().isEmpty()){
                            AlertUtil.CustomAlert(I18n.t("common.error", "错误"), I18n.t("remote.install.error.local_package_empty", "需上传的安装包文件路径不能为空！"), wizardOwner());
                        }else if(!new File(installFilePathField.getText()).exists()){
                            AlertUtil.CustomAlert(I18n.t("common.error", "错误"), I18n.t("remote.install.error.local_package_missing", "需上传的安装包文件不存在！"), wizardOwner());
                        }else if(!activeProvider.isPackageCompatible(systemInfoArea.getText(), installFilePathField.getText())){
                            AlertUtil.CustomAlert(I18n.t("common.error", "错误"), I18n.t("remote.install.error.cpu_mismatch_local", "需上传的安装包文件与远程服务器CPU不匹配！"), wizardOwner());
                        }else{
                            selectedFile=new File(installFilePathField.getText());
                            remoteFilePath=remotePathField.getText().trim();
                            if(remoteFilePath.isEmpty()){
                                remoteFilePath="/tmp/"+selectedFile.getName();
                            }
                            Task<Void> runningTask = new Task<>() {
                                @Override
                                protected Void call() throws Exception {
                                    SftpClient sftpClient = null;
                                    try {
                                        sftpClient = remoteClient.openSftpClient();

                                        Platform.runLater(() -> {
                                            runningLabel.setText(" " + I18n.t("remote.install.status.uploading_package", "正在上传安装包..."));
                                            backgroundHBox.setVisible(true);
                                        });

                                        try (FileInputStream fis = new FileInputStream(selectedFile)) {
                                            ProgressMonitorInputStream monitor = new ProgressMonitorInputStream(
                                                    fis, selectedFile.length(), progress);
                                            sftpClient.put(monitor, remoteFilePath+".upload");
                                        }

                                    } catch (Exception e) {
                                        throw new Exception(I18n.t("remote.install.error.upload_failed", "上传安装包失败: %s").formatted(e.getMessage()));
                                    } finally {
                                        if (sftpClient != null && sftpClient.isOpen()) {
                                            sftpClient.close();
                                        }
                                    }
                                    return null;

                                }
                            };
                            runningTask.setOnSucceeded(e->{
                                try {
                                    executeCommandWithExitStatus("mv " + shellQuote(remoteFilePath + ".upload") + " " + shellQuote(remoteFilePath));
                                } catch (Exception ex) {
                                    throw new RuntimeException(ex);
                                }
                                initConfigList();
                                backgroundHBox.setVisible(false);
                                currentStep.set(currentStep.get() + 1);
                                updateWizardState();
                            });
                            runningTask.setOnFailed(e -> {
                                try {
                                    executeCommandWithExitStatus("rm -f "+remoteFilePath+".upload");
                                } catch (Exception ex) {
                                    throw new RuntimeException(ex);
                                }
                                backgroundHBox.setVisible(false);
                                log.error("Remote install upload failed", runningTask.getException());
                                String error = runningTask.getException().getMessage();
                                AlertUtil.CustomAlert(I18n.t("common.error", "错误"), error, wizardOwner());
                            });
                            stopButton.setOnAction(event1->{
                                runningTask.cancel();
                                backgroundHBox.setVisible(false);
                                try {
                                    executeCommandWithExitStatus("rm -f "+remoteFilePath+".upload");
                                } catch (Exception ex) {
                                    throw new RuntimeException(ex);
                                }
                            });
                            mainDialog.setOnCloseRequest(event1 -> {
                                runningTask.cancel();
                                remoteClient.disconnect();
                            });
                            cancelBtn.setOnAction(event1->{
                                runningTask.cancel();
                                remoteClient.disconnect();
                                mainDialog.close();
                            });



                            try {
                                if(remoteFileExists(remoteFilePath)) {
                                    /* 如果存在不执行任何操作
                                    if( AlertUtil.CustomAlertConfirm("文件已存在","安装包在服务器/tmp目录已存在，确定要上传覆盖吗？")){
                                        executeCommandWithExitStatus("cd /tmp");
                                        executeCommandWithExitStatus("rm -rf " + shellQuote(remoteFilePath));
                                        new Thread(runningTask).start();
                                    }
                                     */
                                    initConfigList();
                                    currentStep.set(currentStep.get() + 1);
                                    updateWizardState();
                                }else{
                                    AppExecutor.runTask(runningTask);
                                }
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        }
                    }else{
                        if(remotePathField.getText().isEmpty()){
                            AlertUtil.CustomAlert(I18n.t("common.error", "错误"), I18n.t("remote.install.error.remote_path_empty", "远程服务器上安装包路径不能为空！"), wizardOwner());
                        }else {
                            remoteFilePath=remotePathField.getText().trim();
                            try {
                                if(!remoteFileExists(remoteFilePath)) {
                                    AlertUtil.CustomAlert(I18n.t("common.error", "错误"), I18n.t("remote.install.error.remote_package_missing", "远程服务器上安装包文件不存在！"), wizardOwner());
                                }else if(!activeProvider.isPackageCompatible(systemInfoArea.getText(), remoteFilePath)){
                                    AlertUtil.CustomAlert(I18n.t("common.error", "错误"), I18n.t("remote.install.error.cpu_mismatch_remote", "服务器上的安装包文件与CPU不匹配！"), wizardOwner());
                                }else{
                                    initConfigList();
                                    currentStep.set(currentStep.get() + 1);
                                    updateWizardState();
                                }
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        }
                    }

                    break;
                case 4:
                    Task<Void> installTask = new Task<>() {
                        @Override
                        protected Void call() throws Exception {
                            Platform.runLater(() -> setAllInstallStepsDisabled(true));
                            RemoteInstallExecutionContext installContext = buildInstallExecutionContext();
                            for (int stepNo = 1; stepNo <= installStepBoxes.size(); stepNo++) {
                                if (!isInstallStepSelected(stepNo)) {
                                    continue;
                                }
                                if (isCancelled()) {
                                    return null;
                                }
                                final int currentStepNo = stepNo;
                                final String stepName = installStepBox(stepNo).nameLabel.getText();
                                Platform.runLater(() -> {
                                    setInstallStepIconVisible(currentStepNo, true);
                                    runningLabel.setText(" " + I18n.t("remote.install.status.installing", "正在安装..."));
                                });
                                log.info("Remote install step {} ({}) started", stepNo, stepName);
                                try {
                                    activeProvider.executeInstallStep(stepNo, installContext);
                                } catch (Exception e) {
                                    throw new RemoteStepException(stepNo, stepName, e);
                                }
                                Platform.runLater(() -> setInstallStepIconVisible(currentStepNo, false));
                            }
                            activeProvider.afterInstallSteps(installContext);
                            return null;
                        }
                    };
                    installTask.setOnSucceeded(event1 -> {
                        backgroundHBox.setVisible(false);
                        hideAllInstallStepIcons();
                        currentStep.set(currentStep.get() + 1);
                        updateWizardState();

                        try {
                            activeProvider.populateInstallResult(buildInstallExecutionContext(), databaseInfoArea);
                        } catch (Exception e) {
                            log.error("Load install result failed", e);
                            AlertUtil.CustomAlert(I18n.t("common.error", "错误"), e.getMessage(), wizardOwner());
                        }

                    });
                    installTask.setOnFailed(event1 -> {
                        backgroundHBox.setVisible(false);
                        hideAllInstallStepIcons();
                        restoreInstallStepDisabledState();

                        log.error("Remote install failed", installTask.getException());
                        Throwable exception = installTask.getException();
                        String error;
                        if (exception instanceof RemoteStepException stepError) {
                            String causeMessage = stepError.shortCauseMessage(ERROR_DETAIL_MAX_LENGTH);
                            if (causeMessage != null) {
                                error = I18n.t("remote.install.error.step_failed_detail",
                                        "安装步骤【%s】执行失败：%s").formatted(stepError.stepName(), causeMessage);
                            } else {
                                error = I18n.t("remote.install.error.step_failed",
                                        "安装步骤【%s】执行失败，详细信息请检查运行日志 logs/dbboys.log").formatted(stepError.stepName());
                            }
                        } else {
                            error = exception.getMessage();
                        }
                        AlertUtil.CustomAlert(I18n.t("common.error", "错误"), error, wizardOwner());
                    });
                    installTask.setOnCancelled(event1 -> {
                        backgroundHBox.setVisible(false);
                        hideAllInstallStepIcons();
                        restoreInstallStepDisabledState();
                    });

                    try {
                        AppExecutor.runTask(installTask);
                    }catch (Exception e){
                        log.error("Operation failed", e);
                    }
                    backgroundHBox.setVisible(true);
                    stopButton.setOnAction(event1->{
                        installTask.cancel();
                        backgroundHBox.setVisible(false);
                        hideAllInstallStepIcons();
                        restoreInstallStepDisabledState();

                    });
                    mainDialog.setOnCloseRequest(event1 -> {
                        installTask.cancel();
                        remoteClient.disconnect();

                    });
                    cancelBtn.setOnAction(event1->{
                        installTask.cancel();
                        remoteClient.disconnect();
                        mainDialog.close();
                    });
                    break;
                default:
                    break;
            }
            //currentStep++;
            //updateWizardState(); // 触发按钮状态更新
            event.consume();
        });


        finishBtn.setOnAction(e -> {
            remoteClient.disconnect();
            mainDialog.close();
            Connect installedConnect = activeProvider.buildInstalledConnect(buildInstallExecutionContext());
            if (installedConnect != null) {
                AppState.setLastInstallConnect(installedConnect);
                Platform.runLater(AppState::createConnectLeaf);
            }
        });

        // 更新按钮状态
        updateButtonStates(previousBtn, nextBtn, finishBtn,cancelBtn);

    }

    // 初始化所有步骤面板
    private static void initStepPanes(Stage parent) {
        step1Pane = createStep1Content(parent);
        step2Pane = createStep2Content(parent);
        step3Pane = createStep3Content(parent);
        step4Pane = createStep4Content(parent);
        step5Pane = createStep5Content(parent);
    }

    static {
        // 认证方式下拉随语言切换实时刷新（组件为静态字段，向导重开会重建，判空即可）
        I18n.localeProperty().addListener((obs, oldLocale, newLocale) -> refreshAuthTypeItems());
    }

    /** 刷新认证方式选项文本，保持选中下标不变（SshConnectionPicker 按下标选择认证方式）。 */
    private static void refreshAuthTypeItems() {
        if (authTypeChoiceBox == null) {
            return;
        }
        int selected = Math.max(0, authTypeChoiceBox.getSelectionModel().getSelectedIndex());
        authTypeChoiceBox.getItems().setAll(
                I18n.t("ssh.label.auth_password", "密码认证"),
                I18n.t("ssh.label.auth_key", "密钥认证"));
        authTypeChoiceBox.getSelectionModel().select(selected);
    }

    // 步骤1：连接设置面板
    private static Node createStep1Content(Stage parent) {
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20));

        // 输入组件（保存引用）——布局参考新建连接面板的SSH区域（主机和端口同一行，支持密钥认证）
        hostField = new CustomUserTextField();
        hostField.setPrefWidth(280);

        portField = new CustomUserTextField();
        portField.setText("22");
        portField.setPrefWidth(65);

        userField = new CustomUserTextField();
        userField.setText("root");
        userField.setPrefWidth(280);

        passField = new CustomPasswordField();
        passField.setPrefWidth(280);

        // 认证方式：密码 / 密钥（选项文本随语言切换刷新）
        authTypeChoiceBox = new ChoiceBox<>();
        refreshAuthTypeItems();
        authTypeChoiceBox.setPrefWidth(280);

        keyPathField = new CustomUserTextField();
        keyPathField.setPrefWidth(190);
        keyPassphraseField = new CustomPasswordField();
        keyPassphraseField.setPrefWidth(130);
        Button keyBrowseButton = new Button();
        keyBrowseButton.setGraphic(IconFactory.group(IconPaths.MAIN_SEARCH, 0.65));
        keyBrowseButton.setFocusTraversable(false);
        keyBrowseButton.getStyleClass().addAll("custom-button-with-radius", "small");
        keyBrowseButton.setMaxSize(14, 14);
        // 文件选择框以向导窗口为 owner：若以主窗口为 owner，对话框关闭后焦点回到
        // 主窗口，无 owner 的向导会被挡到主窗口后面（看起来像被最小化）
        keyBrowseButton.setOnAction(e -> SshConnectionPicker.browseKeyFile(mainDialog, keyPathField));

        // 已有SSH连接下拉框：选中后填充主机/端口/用户名/认证信息
        sshConnectionChoiceBox = new ChoiceBox<>();
        sshConnectionChoiceBox.setPrefWidth(280);
        sshConnectionPicker = new SshConnectionPicker(sshConnectionChoiceBox);
        sshConnectionPicker.refresh();
        sshConnectionPicker.bindFill(new SshConnectionPicker.Fields(
                hostField, portField, userField, authTypeChoiceBox, passField, keyPathField, keyPassphraseField), null);

        Label sshConnLabel = new Label();
        sshConnLabel.textProperty().bind(I18n.bind("createconnect.label.ssh_connection", "已有连接"));

        Label ipLabel = new Label();
        ipLabel.textProperty().bind(I18n.bind("remote.install.field.host", "主机名/IP"));

        Label portLabel = new Label();
        portLabel.textProperty().bind(I18n.bind("remote.install.field.port", "端口"));

        Label userLabel = new Label();
        userLabel.textProperty().bind(I18n.bind("createconnect.label.ssh_user", "SSH 用户名"));

        Label authTypeLabel = new Label();
        authTypeLabel.textProperty().bind(I18n.bind("ssh.label.auth_type", "认证方式"));

        Label passwdLabel = new Label();
        passwdLabel.textProperty().bind(I18n.bind("createconnect.label.ssh_password", "SSH 密码"));

        Label keyLabel = new Label();
        keyLabel.textProperty().bind(I18n.bind("ssh.label.key_path", "密钥路径"));

        // 密钥行：路径 + 浏览 + 私钥密码（同一行）
        HBox keyFieldsBox = new HBox(6);
        keyFieldsBox.setAlignment(Pos.CENTER_LEFT);
        keyPassphraseField.promptTextProperty().bind(I18n.bind("ssh.prompt.key_passphrase", "私钥密码（可选）"));
        keyFieldsBox.getChildren().addAll(keyPathField, keyBrowseButton, keyPassphraseField);

        // 密码行 / 密钥行按认证方式切换显示
        Runnable updateAuthRows = () -> {
            boolean keyAuth = authTypeChoiceBox.getSelectionModel().getSelectedIndex() == 1;
            passwdLabel.setVisible(!keyAuth);
            passwdLabel.setManaged(!keyAuth);
            passField.setVisible(!keyAuth);
            passField.setManaged(!keyAuth);
            keyLabel.setVisible(keyAuth);
            keyLabel.setManaged(keyAuth);
            keyFieldsBox.setVisible(keyAuth);
            keyFieldsBox.setManaged(keyAuth);
        };
        authTypeChoiceBox.getSelectionModel().selectedIndexProperty()
                .addListener((obs, o, n) -> updateAuthRows.run());
        updateAuthRows.run();

        // 主机 + 端口同一行
        HBox hostPortBox = new HBox(10);
        hostPortBox.setAlignment(Pos.CENTER_LEFT);
        hostPortBox.getChildren().addAll(hostField, portLabel, portField);

        // 布局（密码行与密钥行共用同一网格行：切换认证方式时行距不变，避免隐藏行产生双倍行距）
        grid.add(sshConnLabel, 0, 0);
        grid.add(sshConnectionChoiceBox, 1, 0);
        grid.add(ipLabel, 0, 1);
        grid.add(hostPortBox, 1, 1);
        grid.add(userLabel, 0, 2);
        grid.add(userField, 1, 2);
        grid.add(authTypeLabel, 0, 3);
        grid.add(authTypeChoiceBox, 1, 3);
        grid.add(passwdLabel, 0, 4);
        grid.add(passField, 1, 4);
        grid.add(keyLabel, 0, 4);
        grid.add(keyFieldsBox, 1, 4);
        Label descbefore = new Label();
        descbefore.textProperty().bind(I18n.bind("remote.install.desc.fill_server_info", "请填写需要远程安装数据库的服务器信息："));
        Label desc = new Label();
        desc.textProperty().bind(I18n.bind("remote.install.desc.title", "说明："));
        VBox vBox=new VBox(10);
        vBox.getStyleClass().add("remote-dialog-root");
        grid.getStyleClass().add("remote-dialog-grid");
        vBox.getChildren().addAll(descbefore,grid,desc);
        int descIndex = 0;
        for (String ignored : activeProvider.installWizardDescriptionLines()) {
            Label lineLabel = new Label();
            final int currentDescIndex = descIndex++;
            lineLabel.textProperty().bind(Bindings.createStringBinding(
                    () -> {
                        List<String> lines = activeProvider.installWizardDescriptionLines();
                        return currentDescIndex < lines.size() ? lines.get(currentDescIndex) : "";
                    },
                    I18n.localeProperty()
            ));
            vBox.getChildren().add(lineLabel);
        }
        StackPane stackPane = new StackPane(vBox);

        // 保存连接任务引用，用于验证步骤1
        //step1ConnectTask = connectTask;

        return stackPane;
    }



    // 步骤2：系统信息面板
    private static Node createStep2Content(Stage parent) {
        systemInfoArea = new CustomInlineCssTextArea();
        //codeArea.appendText("正在获取系统信息...\n");
        CustomInfoStackPane stackPane = new CustomInfoStackPane(systemInfoArea);
        stackPane.showNoticeInMain=false;
        // 进入步骤2时自动加载信息
        //loadSystemInfo();

        return stackPane;
    }



    // 步骤3：文件选择面板
    private static Node createStep3Content(Stage parent) {
        VBox content = new VBox(10);
        content.setPadding(new Insets(10,20,10,20));

        Button browseButton = new Button("");
        browseButton.setGraphic(IconFactory.group(IconPaths.TREECELL_CONNECT_FOLDER_OPEN, 0.6, 0.6));
        browseButton.getStyleClass().add("small");
        browseButton.setFocusTraversable(false);
        Tooltip browseTooltip = new Tooltip();
        browseTooltip.textProperty().bind(I18n.bind("remote.install.tooltip.browse_package", "浏览安装包"));
        browseButton.setTooltip(browseTooltip);

        Button downloadButton = new Button("");
        downloadButton.setGraphic(IconFactory.group(DOWNLOAD_ICON_PATH, 0.6, 0.6));
        downloadButton.getStyleClass().add("small");
        downloadButton.setFocusTraversable(false);
        Tooltip downloadTooltip = new Tooltip();
        downloadTooltip.textProperty().bind(I18n.bind("remote.install.tooltip.download_package", "下载安装包"));
        downloadButton.setTooltip(downloadTooltip);



        //selectedFileLabel = new Label("选择已下载的安装包，或点击下载图标自动下载与CPU型号匹配的最新版本。");
        remotePathField = new CustomUserTextField();
        //remotePathField.setText("/tmp");
        installFilePathField= new CustomUserTextField();
        installFilePathField.setMinWidth(450);
        installFilePathField.setMaxWidth(450);
        Label localPackageHintLabel = new Label();
        localPackageHintLabel.textProperty().bind(Bindings.createStringBinding(
                activeProvider::localPackageHintText,
                I18n.localeProperty()
        ));
        Label downloadPrefixLabel = new Label();
        downloadPrefixLabel.textProperty().bind(Bindings.createStringBinding(
                activeProvider::downloadHintPrefixText,
                I18n.localeProperty()
        ));
        Label downloadSuffixLabel = new Label();
        downloadSuffixLabel.textProperty().bind(Bindings.createStringBinding(
                activeProvider::downloadHintSuffixText,
                I18n.localeProperty()
        ));
        HBox downloadHBox = new HBox(downloadPrefixLabel, downloadButton, downloadSuffixLabel);
        HBox hBox = new HBox(10);
        hBox.setAlignment(Pos.CENTER_LEFT);
        hBox.getChildren().addAll(installFilePathField,browseButton);
        // 浏览文件事件
        browseButton.setOnAction(e -> {
            FileChooser fileChooser = new FileChooser();
            fileChooser.setTitle(I18n.t("remote.install.step3.select_package", "选择安装包"));
            File desktopDir = FileSystemView.getFileSystemView().getHomeDirectory();
            if (desktopDir != null && desktopDir.isDirectory()) {
                fileChooser.setInitialDirectory(desktopDir);
            }
            fileChooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
            selectedFile = fileChooser.showOpenDialog(mainDialog);
            if (selectedFile != null) {
                String localPath = selectedFile.getAbsolutePath();
                installFilePathField.setText(localPath);
                remoteFilePath = "/tmp/" + selectedFile.getName();
                remotePathField.setText(remoteFilePath);
            }
        });
        StackPane downloadStackPane=new StackPane();
        downloadButton.setOnAction(event -> {
            if (!activeProvider.supportsPackageDownload()) {
                AlertUtil.CustomAlert(I18n.t("common.error", "错误"), activeProvider.unsupportedPlatformMessage(), wizardOwner());
                return;
            }
            File desktopDir = FileSystemView.getFileSystemView().getHomeDirectory();
            String fileName="";
            String url = activeProvider.resolveDownloadUrl(systemInfoArea.getText());
            if(url == null || url.isEmpty()){
                AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                        activeProvider.unsupportedPlatformMessage(), wizardOwner());
                return;
            }
            try {
                /*
                HttpClient client = HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .GET()
                        .build();

                HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
                Optional<String> location = response.headers().firstValue("Location");
                String realUrl=location.orElse("");
                fileName=realUrl.substring(realUrl.lastIndexOf("/")+1);

                 */
                fileName=SqlExportManager.getRealFileNameFromRedirect(url);
            } catch (Exception e) {
                log.error(e.getMessage(), e);
                AlertUtil.CustomAlert(I18n.t("common.download_failed", "下载失败"), e.getMessage(), wizardOwner());
                return;
            }

            File saveFile = new File(desktopDir, fileName);
            SqlExportManager.addInstallDownload(
                    url,
                    saveFile,
                    true,
                    null,
                    downloadStackPane,
                    remotePathField,
                    installFilePathField
            );

        });
        downloadStackPane.setMinHeight(50);
        notUploadedRadioButton.setToggleGroup(uploadToggleGroup);
        notUploadedRadioButton.textProperty().bind(I18n.bind("remote.install.step3.not_uploaded", "我没有上传数据库安装包"));
        notUploadedRadioButton.setSelected(true);
        downloadButton.disableProperty().bind(notUploadedRadioButton.selectedProperty().not().or(Bindings.createBooleanBinding(
                () -> !activeProvider.supportsPackageDownload(),
                I18n.localeProperty()
        )));
        installFilePathField.disableProperty().bind(notUploadedRadioButton.selectedProperty().not());
        browseButton.disableProperty().bind(notUploadedRadioButton.selectedProperty().not());
        uploadedRadioButton.setToggleGroup(uploadToggleGroup);
        uploadedRadioButton.textProperty().bind(I18n.bind("remote.install.step3.uploaded", "我已经上传了数据库安装包"));
        remotePathField.disableProperty().bind(uploadedRadioButton.selectedProperty().not());
        VBox.setMargin(uploadedRadioButton, new Insets(12, 0, 0, 0));

        // Remote browse button
        Button remoteBrowseButton = new Button("");
        remoteBrowseButton.setGraphic(IconFactory.group(IconPaths.TREECELL_CONNECT_FOLDER_OPEN, 0.6, 0.6));
        remoteBrowseButton.getStyleClass().add("small");
        remoteBrowseButton.setFocusTraversable(false);
        Tooltip remoteBrowseTooltip = new Tooltip();
        remoteBrowseTooltip.textProperty().bind(I18n.bind("remote.install.tooltip.browse_remote", "浏览远程目录"));
        remoteBrowseButton.setTooltip(remoteBrowseTooltip);
        remoteBrowseButton.disableProperty().bind(uploadedRadioButton.selectedProperty().not());
        remoteBrowseButton.setOnAction(e -> {
            String defaultPath = "/";
            try {
                String home = remoteClient.executeCommand("echo $HOME").trim();
                if (!home.isEmpty()) {
                    defaultPath = home;
                }
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            showRemoteBrowseDialog(parent, defaultPath);
        });

        HBox remotePathBox = new HBox(10);
        remotePathBox.setAlignment(Pos.CENTER_LEFT);
        remotePathBox.getChildren().addAll(remotePathField, remoteBrowseButton);
        HBox.setHgrow(remotePathField, Priority.ALWAYS);

        Label uploadTitleLabel = new Label();
        uploadTitleLabel.textProperty().bind(I18n.bind("remote.install.step3.upload_title", "上传安装包到远程服务器："));
        Label uploadPathLabel = new Label();
        uploadPathLabel.textProperty().bind(I18n.bind("remote.install.step3.upload_path", "远程服务器上安装包路径，如安装包已上传，请在下框填入安装包绝对路径："));
        content.getChildren().add(uploadTitleLabel);
        content.getChildren().add(notUploadedRadioButton);
        content.getChildren().add(activeProvider.supportsPackageDownload() ? downloadHBox : localPackageHintLabel);
        content.getChildren().add(hBox);
        if (activeProvider.supportsPackageDownload()) {
            content.getChildren().add(downloadStackPane);
        }
        Label remotePathHint = new Label();
        remotePathHint.textProperty().bind(I18n.bind("remote.install.step3.remote_path_hint", "如果包含多个压缩文件，以空格分隔"));
        remotePathHint.getStyleClass().add("text-muted");
        content.getChildren().addAll(
                uploadedRadioButton,
                uploadPathLabel,
                remotePathBox,
                remotePathHint
        );

        return content;
    }



    // 步骤2：系统信息面板
    private static Node createStep4Content(Stage parent) {
        installStepBoxes.clear();
        List<RemoteInstallStepSpec> stepSpecs = activeProvider.buildInstallStepSpecs();
        for (RemoteInstallStepSpec stepSpec : stepSpecs) {
            CustomInstallStepHbox stepBox = new CustomInstallStepHbox("", "");
            stepBox.checkBox.setSelected(stepSpec.selected());
            stepBox.checkBox.setDisable(stepSpec.disabled());
            stepBox.nameLabel.textProperty().bind(I18n.bind(stepSpec.nameKey(), stepSpec.defaultName()));
            stepBox.descLabel.textProperty().bind(I18n.bind(stepSpec.descKey(), stepSpec.defaultDesc()));
            installStepBoxes.add(stepBox);
        }

        Label titlePrefixLabel = new Label();
        titlePrefixLabel.textProperty().bind(I18n.bind("remote.install.step4.title_prefix", "点击【下一步】开始安装，如需自定义设置，点击【"));
        HBox titleHBox=new HBox(titlePrefixLabel);
        Button envButton=MenuItemUtil.createModifyButton(I18n.t("remote.install.step4.custom_settings", "自定义设置"));
        envButton.textProperty().bind(I18n.bind("remote.install.step4.custom_settings", "自定义设置"));
        if (envButton.getTooltip() != null) {
            envButton.getTooltip().textProperty().bind(I18n.bind("remote.install.step4.custom_settings", "自定义设置"));
        }
        titleHBox.getChildren().add(envButton);
        Label titleSuffixLabel = new Label();
        titleSuffixLabel.textProperty().bind(I18n.bind("remote.install.step4.title_suffix", "】编辑"));
        titleHBox.getChildren().add(titleSuffixLabel);

        envButton.setOnAction(event -> {
            modifyEnv();
        });
        titleHBox.setAlignment(Pos.CENTER);
        VBox vBox = new VBox(4);
        vBox.getChildren().add(titleHBox);
        vBox.getChildren().addAll(installStepBoxes);
        vBox.setAlignment(Pos.TOP_CENTER);
        StackPane stackPane = new StackPane(vBox);


        // 进入步骤2时自动加载信息
        //loadSystemInfo();

        return stackPane;
    }

    // 步骤5：安装结果面板
    private static Node createStep5Content(Stage parent) {
        //codeArea.appendText("正在获取系统信息...\n");
        databaseInfoArea=new CustomInlineCssTextArea();
        CustomInfoStackPane stackPane = new CustomInfoStackPane(databaseInfoArea);
        stackPane.showNoticeInMain=false;

        // 进入步骤2时自动加载信息
        //loadSystemInfo();

        return stackPane;
    }



    // 更新向导状态（标题显示步骤）
    private static void updateWizardState() {
        showCurrentStep();
        updateButtonStates(
                (Button) mainDialogPane.lookupButton(ButtonType.PREVIOUS),
                (Button) mainDialogPane.lookupButton(ButtonType.NEXT),
                (Button) mainDialogPane.lookupButton(ButtonType.FINISH),
                (Button) mainDialogPane.lookupButton(ButtonType.CANCEL)
        );
    }

    // 显示当前步骤的面板
    private static void showCurrentStep() {
        step1Pane.setVisible(currentStep.get() == 1);
        step2Pane.setVisible(currentStep.get() == 2);
        step3Pane.setVisible(currentStep.get() == 3);
        step4Pane.setVisible(currentStep.get() == 4);
        step5Pane.setVisible(currentStep.get() == 5);
    }

    // 更新按钮状态（显示/隐藏及布局占用）
    private static void updateButtonStates(Button previous, Button next, Button finish,Button cancel) {

        // 上一步：当前步骤>1时显示并参与布局，否则隐藏且不占空间

        boolean showPrevious = currentStep.get() > 1 && currentStep.get() < 5;
        previous.setVisible(showPrevious);
        previous.setManaged(showPrevious);

        // 下一步：当前步骤<5时显示并参与布局，否则隐藏且不占空间
        boolean showNext = currentStep.get() < 5;
        next.setVisible(showNext);
        next.setManaged(showNext);
        if(!next.isDisable()&&next.isVisible())next.requestFocus();

        // 完成：当前步骤=5时显示并参与布局，否则隐藏且不占空间
        boolean showFinish = currentStep.get() == 5;
        finish.setVisible(showFinish);
        finish.setManaged(showFinish);
        cancel.setVisible(!showFinish);
        cancel.setManaged(!showFinish);
    }

    // 以下为原有工具方法（保持不变）
    private static String executeCommand(String command) throws IOException {
        return remoteClient.executeCommand(command);
    }

    private static class ProgressMonitorInputStream extends FilterInputStream {
        private final long totalSize;
        private long bytesRead = 0;
        private final DoubleProperty progress;

        public ProgressMonitorInputStream(InputStream in, long totalSize, DoubleProperty progress) {
            super(in);
            this.totalSize = totalSize;
            this.progress = progress;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int bytes = super.read(b, off, len);
            if (bytes > 0) {
                bytesRead += bytes;
                double currentProgress = (double) bytesRead / totalSize;
                Platform.runLater(() -> progress.set(currentProgress));
            }
            return bytes;
        }
    }

    private static void centerDialogToParent(Stage dialog, Stage parent) {
        Platform.runLater(() -> {
            if (parent == null || !parent.isShowing()) {
                return;
            }

            if (dialog.getScene() == null || dialog.getScene().getRoot() == null) {
                return;
            }
            dialog.getScene().getRoot().applyCss();
            dialog.getScene().getRoot().layout();

            double parentX = parent.getX();
            double parentY = parent.getY();
            double parentWidth = parent.getWidth();
            double parentHeight = parent.getHeight();

            double dialogWidth = dialog.getWidth() > 0 ? dialog.getWidth() : DIALOG_WIDTH;
            double dialogHeight = dialog.getHeight() > 0 ? dialog.getHeight() : DIALOG_HEIGHT;

            double dialogX = parentX + (parentWidth - dialogWidth) / 2;
            double dialogY = parentY + (parentHeight - dialogHeight) / 2;

            dialog.setX(dialogX);
            dialog.setY(dialogY);
        });
    }

    private static int executeCommandWithExitStatus(String command) throws IOException {
        return remoteClient.executeCommandWithExitStatus(command);
    }

    private static boolean isCommandExists(String command) throws IOException {
        int exitStatus = executeCommandWithExitStatus("command -v " + command);
        return exitStatus == 0;
    }

    private static String shellQuote(String value) {
        if (value == null) {
            return "''";
        }
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    private static String activeProviderName() {
        return activeProvider == null ? I18n.t("remote.provider.default.name", "数据库") : activeProvider.displayName();
    }

    /** 向导内所有弹窗的 owner：向导面板显示中时归向导所有，否则回落（AlertUtil 内部按聚焦窗口/主窗口处理）。 */
    private static Stage wizardOwner() {
        return mainDialog != null && mainDialog.isShowing() ? mainDialog : null;
    }

    private static CustomInstallStepHbox installStepBox(int stepNo) {
        return installStepBoxes.get(stepNo - 1);
    }

    private static boolean isInstallStepSelected(int stepNo) {
        return stepNo <= installStepBoxes.size() && installStepBox(stepNo).checkBox.isSelected();
    }

    private static void setAllInstallStepsDisabled(boolean disabled) {
        for (CustomInstallStepHbox stepBox : installStepBoxes) {
            stepBox.checkBox.setDisable(disabled);
        }
    }

    private static void restoreInstallStepDisabledState() {
        if (activeProvider == null || installStepBoxes.isEmpty()) {
            return;
        }
        List<RemoteInstallStepSpec> stepSpecs = activeProvider.buildInstallStepSpecs();
        int count = Math.min(installStepBoxes.size(), stepSpecs.size());
        for (int index = 0; index < count; index++) {
            installStepBoxes.get(index).checkBox.setDisable(stepSpecs.get(index).disabled());
        }
    }

    private static void setInstallStepIconVisible(int stepNo, boolean visible) {
        if (stepNo <= installStepBoxes.size()) {
            installStepBox(stepNo).iconLabel.setVisible(visible);
        }
    }

    private static void hideAllInstallStepIcons() {
        for (CustomInstallStepHbox stepBox : installStepBoxes) {
            stepBox.iconLabel.setVisible(false);
        }
    }

    private static void setInstallStepDisabledRange(int fromStep, int toStep, boolean disabled) {
        if (installStepBoxes.isEmpty()) {
            return;
        }
        int start = Math.max(1, fromStep);
        int end = Math.min(toStep, installStepBoxes.size());
        for (int stepNo = start; stepNo <= end; stepNo++) {
            installStepBox(stepNo).checkBox.setDisable(disabled);
        }
    }

    private static boolean remoteFileExists(String filePath) throws IOException {
        // Handle space-separated paths (e.g. Oracle 11g two-zip packages).
        // Every file in the list must exist.
        if (filePath == null || filePath.isBlank()) return false;
        for (String p : filePath.split("\\s+")) {
            if (p.isEmpty()) continue;
            if (executeCommandWithExitStatus("test -f " + shellQuote(p)) != 0) return false;
        }
        return true;
    }

    private static RemoteInstallExecutionContext buildInstallExecutionContext() {
        return new RemoteInstallExecutionContext(
                remoteClient,
                toRemoteInstallFields(installConfigItems),
                remoteFilePath,
                hostname == null ? hostField.getText() : hostname,
                machineInfo,
                osInfo,
                kernelInfo,
                cpuInfo,
                memInfo,
                diskInfo,
                fileSystemInfo,
                collectSelectedInstallSteps()
        );
    }

    private static Set<Integer> collectSelectedInstallSteps() {
        Set<Integer> selectedSteps = new LinkedHashSet<>();
        for (int stepNo = 1; stepNo <= installStepBoxes.size(); stepNo++) {
            if (isInstallStepSelected(stepNo)) {
                selectedSteps.add(stepNo);
            }
        }
        return selectedSteps;
    }

    private static void commitInstallConfigValue(InstallConfigItem rowData,
                                                 String oldValue,
                                                 ObservableList<InstallConfigItem> datalist,
                                                 CustomTableView<InstallConfigItem> tableView) {
        if (rowData == null || !"data_file_path".equals(rowData.id)) {
            return;
        }
        try {
            String remoteScript =
                    "path=" + shellQuote(rowData.value) + ";" +
                            "while [ ! -e \"$path\" ]; do " +
                            "  path=$(dirname \"$path\"); " +
                            "  [ \"$path\" = \"/\" ] && break; " +
                            "done;" +
                            "df -m \"$path\" |tail -1 |awk '{print $4/1000}'";
            freeDiskSize = Double.valueOf(executeCommand(remoteScript));
        } catch (Exception e) {
            rowData.value = oldValue == null ? null : oldValue;
            tableView.refresh();
            log.error("Operation failed", e);
            throw new RuntimeException(e);
        }
        applyDiskSizeDefaults(datalist, freeDiskSize);
        tableView.refresh();
    }
    private static void applyDiskSizeDefaults(ObservableList<InstallConfigItem> source, double availableDiskSize) {
        List<RemoteInstallField> fields = toRemoteInstallFields(source);
        activeProvider.applyDiskSizeDefaults(fields, availableDiskSize);
        Map<String, RemoteInstallField> fieldMap = fields.stream()
                .collect(Collectors.toMap(RemoteInstallField::getId, field -> field, (left, right) -> left));
        for (InstallConfigItem item : source) {
            RemoteInstallField field = fieldMap.get(item.id);
            if (field != null) {
                item.value = field.getValue();
            }
        }
    }

    private static ObservableList<InstallConfigItem> buildDefaultInstallConfigItems() {
        double totalMem;
        int numCpu = 1;
        try {
            freeDiskSize = Double.parseDouble(executeCommand("df -m /opt |tail -1 |awk '{print $4/1000}'"));
            totalMem = Double.parseDouble(executeCommand("free -m |sed -n 2p |awk '{print $2/1024}'"));
            numCpu = Integer.parseInt(executeCommand("cat /proc/cpuinfo |grep -c processor"));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        List<RemoteInstallField> fields = activeProvider.buildDefaultInstallFields(
                new RemoteHostProfile(freeDiskSize, totalMem, numCpu)
        );
        if (fields == null || fields.isEmpty()) {
            throw new IllegalStateException("No install fields defined for provider: " + activeProviderName());
        }
        return toInstallConfigItems(fields);
    }

    public static void modifyEnv(){

        ObservableList<InstallConfigItem> datalist = installConfigItems.stream()
                .map(InstallConfigItem::new)
                .collect(Collectors.toCollection(FXCollections::observableArrayList));

        CustomTableView<InstallConfigItem> tableView = new CustomTableView<>();
        tableView.setEditable(true);
        tableView.setSortPolicy((param) -> false);//禁用排序

        TableColumn<InstallConfigItem, Object> nameColumn = new TableColumn<>();
        nameColumn.textProperty().bind(I18n.bind("remote.install.modifyenv.column.name", "配置项"));
        nameColumn.setCellFactory(col -> new CustomLostFocusCommitTableCell<InstallConfigItem, Object>());
        nameColumn.setCellValueFactory(data -> Bindings.createObjectBinding(() -> data.getValue().name));
        nameColumn.setReorderable(false); // 禁用拖动
        nameColumn.setEditable(false);
        nameColumn.setReorderable(false);
        nameColumn.setPrefWidth(150);
        TableColumn<InstallConfigItem, Object> valueColumn = new TableColumn<>();
        valueColumn.textProperty().bind(I18n.bind("remote.install.modifyenv.column.value", "值（可修改）"));
        valueColumn.setCellFactory(col -> new InlineEditFieldTableCell<>(
                item -> item.value,
                (item, value) -> item.value = value == null ? "" : value,
                item -> item.options,
                (rowData, oldValue) -> commitInstallConfigValue(rowData, oldValue, datalist, tableView)
        ));
        valueColumn.setCellValueFactory(data -> Bindings.createObjectBinding(() -> data.getValue().value));
        valueColumn.setReorderable(false);
        valueColumn.setEditable(true);
        valueColumn.setPrefWidth(120);
        TableColumn<InstallConfigItem, Object> labelColumn = new TableColumn<>();
        labelColumn.textProperty().bind(I18n.bind("remote.install.modifyenv.column.desc", "说明"));
        labelColumn.setCellFactory(col -> new CustomLostFocusCommitTableCell<InstallConfigItem, Object>());
        labelColumn.setCellValueFactory(data -> Bindings.createObjectBinding(() -> data.getValue().description));
        labelColumn.setReorderable(false); // 禁用拖动
        labelColumn.setEditable(false);
        labelColumn.setReorderable(false);
        labelColumn.setPrefWidth(420);

        tableView.getColumns().addAll(nameColumn, valueColumn,labelColumn);
        tableView.setItems(datalist);
        tableView.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);

        VBox contentBox = new VBox();
        contentBox.setAlignment(Pos.TOP_LEFT);
        contentBox.getChildren().add(tableView);
        VBox.setVgrow(tableView, Priority.ALWAYS);
        tableView.setMaxHeight(Double.MAX_VALUE);

        ButtonType buttonTypeReset = new ButtonType(I18n.t("remote.install.modifyenv.button.reset", "重置"), ButtonBar.ButtonData.LEFT);
        ButtonType buttonTypeOk = new ButtonType(I18n.t("common.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType buttonTypeCancel = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("remote.install.modifyenv.title", "自定义配置"),
                contentBox,
                760,
                600,
                wizardOwner(),
                buttonTypeReset,
                buttonTypeOk,
                buttonTypeCancel
        );
        Button resetButton = dialog.getButton(buttonTypeReset);
        Button button = dialog.getButton(buttonTypeOk);
        Button cancelButton = dialog.getButton(buttonTypeCancel);
        resetButton.textProperty().bind(I18n.bind("remote.install.modifyenv.button.reset", "重置"));
        button.textProperty().bind(I18n.bind("common.confirm", "确认"));
        cancelButton.textProperty().bind(I18n.bind("common.cancel", "取消"));
        resetButton.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            tableView.edit(-1, null);
            try {
                datalist.setAll(buildDefaultInstallConfigItems());
                tableView.getSelectionModel().clearSelection();
                tableView.refresh();
            } catch (RuntimeException e) {
                log.error("Reset install config failed", e);
                AlertUtil.showAlert(
                        I18n.t("remote.install.modifyenv.title", "自定义配置"),
                        I18n.t("remote.install.modifyenv.reset.failed", "恢复默认值失败，请检查远程环境后重试"),
                        wizardOwner()
                );
            }
        });
        ButtonType result = dialog.showAndWait();
        if (result == buttonTypeOk) {
            installConfigItems.setAll(datalist.stream().map(InstallConfigItem::new).toList());
        }

    }

    public static void initConfigList(){
        installConfigItems.setAll(buildDefaultInstallConfigItems());
    }

    private static ObservableList<InstallConfigItem> toInstallConfigItems(List<RemoteInstallField> fields) {
        ObservableList<InstallConfigItem> items = FXCollections.observableArrayList();
        if (fields == null) {
            return items;
        }
        for (RemoteInstallField field : fields) {
            if (field != null) {
                items.add(new InstallConfigItem(
                        field.getId(), field.getLabel(), field.getValue(),
                        field.getDescription(), field.getOptions()));
            }
        }
        return items;
    }

    private static List<RemoteInstallField> toRemoteInstallFields(ObservableList<InstallConfigItem> source) {
        List<RemoteInstallField> fields = new ArrayList<>();
        if (source == null) {
            return fields;
        }
        for (InstallConfigItem item : source) {
            fields.add(new RemoteInstallField(
                    item.id, item.name, item.value, item.description, item.options));
        }
        return fields;
    }


    private static void saveInstallResultToDesktop() {
        if (databaseInfoArea == null) return;
        String text = databaseInfoArea.getText();
        if (text == null || text.isBlank()) return;

        String desktopPath = System.getProperty("user.home") + File.separator + "Desktop";
        File desktopDir = new File(desktopPath);
        if (!desktopDir.exists()) {
            desktopPath = FileSystemView.getFileSystemView().getHomeDirectory().getAbsolutePath();
        }

        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        String fileName = activeProviderName() + "_" + I18n.t("remote.install.result.file_suffix", "install_info")
                + "_" + timestamp + ".txt";
        File saveFile = new File(desktopPath, fileName);

        try {
            Files.writeString(Paths.get(saveFile.getAbsolutePath()), text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.error("Failed to save install result to desktop", e);
            Platform.runLater(() -> AlertUtil.showAlert(
                    I18n.t("common.error", "Error"),
                    I18n.t("remote.install.result.save_failed", "Failed to save install info to desktop: %s").formatted(e.getMessage()),
                    wizardOwner()
            ));
            return;
        }

        File savedFileRef = saveFile;
        Platform.runLater(() -> {
            String msg = I18n.t("remote.install.result.saved_to_desktop",
                    "Install info saved to desktop: %s").formatted(savedFileRef.getName());
            NotificationUtil.showMainNotification(msg);
        });
    }

    /** Show a remote-directory browse popup, mirroring the SFTP transfer browse dialog. */
    private static void showRemoteBrowseDialog(Stage parent, String defaultPath) {
        TableView<FileEntry> browseTbl = new TableView<>();
        browseTbl.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        browseTbl.getStyleClass().add("sftp-table");

        // Name column
        TableColumn<FileEntry, FileEntry> nameCol = new TableColumn<>(I18n.t("sftp.col.name", "Name"));
        nameCol.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue()));
        nameCol.setPrefWidth(280);
        nameCol.setReorderable(false);
        nameCol.setStyle("-fx-font-size:11px;");
        nameCol.setCellFactory(col -> new TableCell<>() {
            @Override
            protected void updateItem(FileEntry item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setGraphic(null); setText(null); return; }
                String iconPath = item.isDir ? IconPaths.CREATE_CONNECT_FOLDER : IconPaths.INSTANCE_SPACE_FILE_PATH_LABEL;
                SVGPath svg = new SVGPath();
                svg.setContent(iconPath);
                svg.setScaleX(0.5); svg.setScaleY(0.5);
                svg.getStyleClass().add("icon-button-default");
                StackPane iconWrap = new StackPane(svg);
                iconWrap.setPrefWidth(20); iconWrap.setMinWidth(20); iconWrap.setMaxWidth(20);
                HBox box = new HBox(5, iconWrap, new Label(item.name));
                box.setAlignment(Pos.CENTER_LEFT);
                setGraphic(box);
                setText(null);
            }
        });
        // Size column
        TableColumn<FileEntry, String> sizeCol = new TableColumn<>(I18n.t("sftp.col.size", "Size"));
        sizeCol.setCellValueFactory(c -> new SimpleStringProperty(
                c.getValue().isDir ? "" : formatFileSize(c.getValue().bytes)));
        sizeCol.setPrefWidth(80);
        sizeCol.setReorderable(false);
        sizeCol.setStyle("-fx-font-size:11px;");
        // Modified column
        TableColumn<FileEntry, String> modCol = new TableColumn<>(I18n.t("sftp.col.modified", "Modified"));
        modCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().modified));
        modCol.setPrefWidth(140);
        modCol.setReorderable(false);
        modCol.setStyle("-fx-font-size:11px;");
        //noinspection unchecked
        browseTbl.getColumns().addAll(nameCol, sizeCol, modCol);
        browseTbl.setPrefHeight(280);
        ObservableList<FileEntry> browseItems = FXCollections.observableArrayList();
        browseTbl.setItems(browseItems);

        TextField browsePath = new TextField(defaultPath);
        browsePath.setStyle("-fx-font-family:monospace;-fx-font-size:13px;");
        browsePath.setPrefWidth(350);

        Button upBtn = new Button("");
        upBtn.setGraphic(IconFactory.group(IconPaths.SEARCH_REPLACE_PREVIOUS, 0.6, 0.6));
        upBtn.getStyleClass().add("small");
        upBtn.setFocusTraversable(false);
        upBtn.setTooltip(new Tooltip(I18n.t("sftp.btn.up", "Up")));

        Button goBtn = new Button("");
        goBtn.setGraphic(IconFactory.group(IconPaths.METADATA_REFRESH_ITEM, 0.6, 0.6));
        goBtn.getStyleClass().add("small");
        goBtn.setFocusTraversable(false);
        goBtn.setTooltip(new Tooltip(I18n.t("sftp.btn.refresh", "Refresh")));

        Runnable loadBrowsePath = () -> {
            String p = browsePath.getText().trim();
            if (p.isEmpty()) return;
            AppExecutor.runAsync(() -> {
                List<FileEntry> entries = new ArrayList<>();
                SftpClient sftpClient = null;
                try {
                    sftpClient = remoteClient.openSftpClient();
                    SftpClient.CloseableHandle h = sftpClient.openDir(p);
                    try {
                        for (SftpClient.DirEntry de : sftpClient.listDir(h)) {
                            String n = de.getFilename();
                            if (".".equals(n) || "..".equals(n)) continue;
                            String modTime = "";
                            try {
                                FileTime ft = de.getAttributes().getModifyTime();
                                if (ft != null) {
                                    modTime = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(ft.toMillis()));
                                }
                            } catch (Exception ignored) {
                                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                            }
                            entries.add(new FileEntry(n, de.getAttributes().getSize(),
                                    de.getAttributes().isDirectory(), de.getAttributes().isSymbolicLink(), modTime));
                        }
                    } finally { sftpClient.close(h); }
                    entries.sort((a, b) -> a.isDir != b.isDir ? (a.isDir ? -1 : 1) : a.name.compareToIgnoreCase(b.name));
                    List<FileEntry> finalEntries = entries;
                    Platform.runLater(() -> { browseItems.setAll(finalEntries); setBrowsePathText(browsePath, p); });
                } catch (Exception ex) {
                    log.error("Exception caught and handled by fallback (no rethrow)", ex);
                    Platform.runLater(() -> AlertUtil.showAlert(I18n.t("sftp.error.title", "Error"),
                            I18n.t("sftp.error.dir_not_exist", "Directory does not exist") + ": " + p, wizardOwner()));
                } finally {
                    if (sftpClient != null && sftpClient.isOpen()) {
                        try { sftpClient.close(); } catch (Exception ignored) {
                            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                        }
                    }
                }
            });
        };
        upBtn.setOnAction(ev -> {
            String cur = browsePath.getText().trim();
            int i = cur.lastIndexOf('/');
            browsePath.setText(i <= 0 ? "/" : cur.substring(0, i));
            loadBrowsePath.run();
        });
        goBtn.setOnAction(ev -> loadBrowsePath.run());

        HBox browseTop = new HBox(5, upBtn, browsePath, goBtn);
        browseTop.setPadding(new Insets(4, 6, 2, 6));
        HBox.setHgrow(browsePath, Priority.ALWAYS);
        browsePath.setOnAction(ev -> goBtn.fire());

        VBox browseBox = new VBox(browseTop, browseTbl);
        VBox.setVgrow(browseTbl, Priority.ALWAYS);

        ButtonType okBtnType = ButtonType.OK;
        ButtonType cancelBtnType = ButtonType.CANCEL;
        final AlertUtil.ContentDialog[] browseDialogHolder = new AlertUtil.ContentDialog[1];
        AlertUtil.ContentDialog browseDialog = AlertUtil.createContentDialog(
                I18n.t("remote.install.browse_remote.title", "浏览远程目录"), browseBox, 560, 450, wizardOwner(), okBtnType, cancelBtnType);
        browseDialogHolder[0] = browseDialog;

        browseTbl.setOnMouseClicked(ev -> {
            if (ev.getClickCount() == 2) {
                FileEntry sel = browseTbl.getSelectionModel().getSelectedItem();
                if (sel != null) {
                    if (sel.isDir) {
                        browsePath.setText(
                                ("/".equals(browsePath.getText().trim()) ? "" : browsePath.getText().trim()) + "/" + sel.name);
                        loadBrowsePath.run();
                    } else {
                        // Double-click file: fill absolute path and close
                        remotePathField.setText(buildRemoteSelectedPackagePath(browsePath.getText(), sel, browseItems));
                        browseDialogHolder[0].getStage().close();
                    }
                }
            }
        });

        Button okBrowseBtn = browseDialog.getButton(okBtnType);
        okBrowseBtn.textProperty().bind(I18n.bind("common.confirm", "确认"));
        okBrowseBtn.setOnAction(ev -> {
            FileEntry sel = browseTbl.getSelectionModel().getSelectedItem();
            if (sel != null && !sel.isDir) {
                // File selected: fill absolute file path
                remotePathField.setText(buildRemoteSelectedPackagePath(browsePath.getText(), sel, browseItems));
            } else {
                String np = browsePath.getText().trim();
                if (!np.isEmpty()) {
                    remotePathField.setText(np);
                }
            }
            browseDialog.getStage().close();
        });
        browseDialog.getButton(cancelBtnType).textProperty().bind(I18n.bind("common.cancel", "取消"));
        browseDialog.getButton(cancelBtnType).setOnAction(ev -> browseDialog.getStage().close());
        browsePath.requestFocus();
        Platform.runLater(() -> { browsePath.selectEnd(); browsePath.deselect(); });
        Platform.runLater(loadBrowsePath::run);
        browseDialog.showAndWait();
    }

    private static String buildRemoteSelectedPackagePath(String rawDir, FileEntry selected, List<FileEntry> entries) {
        String dir = rawDir == null ? "" : rawDir.trim();
        String absPath = ("/".equals(dir) || dir.isEmpty() ? "" : dir.replaceAll("/+$", "")) + "/" + selected.name;
        if (!"oracle".equals(activeProvider.id())) {
            return absPath;
        }
        List<String> siblingNames = new ArrayList<>();
        if (entries != null) {
            for (FileEntry entry : entries) {
                if (entry != null && !entry.isDir) {
                    siblingNames.add(entry.name);
                }
            }
        }
        List<String> names = com.dbboys.dialect.oracle.OracleRemoteProvider
                .expandCompanionPackageNames(selected.name, siblingNames);
        StringBuilder sb = new StringBuilder();
        for (String name : names) {
            String full = ("/".equals(dir) || dir.isEmpty() ? "" : dir.replaceAll("/+$", "")) + "/" + name;
            if (sb.length() > 0) sb.append(' ');
            sb.append(full);
        }
        return sb.toString();
    }

    private static void setBrowsePathText(TextField f, String text) {
        Platform.runLater(() -> {
            f.setText(text);
            f.positionCaret(text.length());
        });
    }

    private static String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format("%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format("%.1f MB", mb);
        return String.format("%.1f GB", mb / 1024.0);
    }

}
