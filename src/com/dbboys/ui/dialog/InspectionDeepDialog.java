package com.dbboys.ui.dialog;

import com.dbboys.app.AppExecutor;
import com.dbboys.dialect.gbase8s.inspection.InspectionDeepRunner;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.SshConnect;
import com.dbboys.ui.component.CustomPasswordField;
import com.dbboys.ui.component.CustomUserTextField;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.util.SshConnectionPicker;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextArea;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.nio.file.Path;

/**
 * GBASE 8S 深度巡检对话框：选择或填写 SSH 登录信息连接数据库服务器，
 * 上传 scripts/GBase8schk.sh 巡检脚本，source ~/.bash_profile 后执行，
 * 将生成的 GBase8schk_<实例>_<时间戳>.tar.gz 下载到本地桌面并解压，
 * 解析巡检数据生成 Word 巡检报告（自动匹配桌面上同实例的上次巡检目录做对比）。
 * 窗口样式与巡检数据解析对话框一致，非模态单例。
 */
public class InspectionDeepDialog {
    private static final Logger log = LogManager.getLogger(InspectionDeepDialog.class);
    private static final double DIALOG_WIDTH = 640;
    private static final double DIALOG_HEIGHT = 560;

    private static Stage instance;

    public static void showDialog(Window owner) {
        if (instance != null) {
            if (instance.isIconified()) {
                instance.setIconified(false);
            }
            if (!instance.isShowing()) {
                instance.show();
            }
            instance.toFront();
            instance.requestFocus();
            return;
        }
        instance = buildStage(owner);
        instance.setOnHidden(e -> instance = null);
        instance.show();
    }

    private static Stage buildStage(Window owner) {
        Stage dialog = new Stage();

        // ---------- SSH 登录表单 ----------
        ChoiceBox<String> connChoice = new ChoiceBox<>();
        connChoice.getStyleClass().add("choice-box-with-border");
        connChoice.setMaxWidth(Double.MAX_VALUE);
        SshConnectionPicker picker = new SshConnectionPicker(connChoice);

        CustomUserTextField hostField = growField(new CustomUserTextField());
        CustomUserTextField portField = new CustomUserTextField();
        portField.setText("22");
        portField.setPrefWidth(70);
        CustomUserTextField userField = growField(new CustomUserTextField());
        ChoiceBox<String> authChoice = new ChoiceBox<>();
        authChoice.getStyleClass().add("choice-box-with-border");
        authChoice.getItems().addAll(
                I18n.t("ssh.label.auth_password", "密码认证"),
                I18n.t("ssh.label.auth_key", "密钥认证"));
        authChoice.getSelectionModel().select(0);
        CustomPasswordField passwordField = new CustomPasswordField();
        passwordField.setMaxWidth(Double.MAX_VALUE);
        CustomUserTextField keyPathField = growField(new CustomUserTextField());
        CustomPasswordField keyPassphraseField = new CustomPasswordField();
        keyPassphraseField.setPrefWidth(120);
        Button keyBrowseButton = new Button(I18n.t("inspection.dialog.browse", "浏览"));
        keyBrowseButton.setFocusTraversable(false);
        keyBrowseButton.setOnAction(e -> SshConnectionPicker.browseKeyFile(dialog, keyPathField));

        GridPane form = new GridPane();
        form.setHgap(8);
        form.setVgap(8);
        form.setPadding(new Insets(4));
        form.setMaxWidth(Double.MAX_VALUE);
        ColumnConstraints c0 = new ColumnConstraints();
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(c0, c1, new ColumnConstraints());

        form.addRow(0, boundLabel("inspection.deep.saved", "已有连接"), connChoice);
        HBox hostPortBox = new HBox(8, hostField, boundLabel("createconnect.label.ssh_port", "SSH 端口"), portField);
        hostPortBox.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        HBox.setHgrow(hostField, Priority.ALWAYS);
        form.addRow(1, boundLabel("createconnect.label.ssh_host", "SSH 主机"), hostPortBox);
        form.addRow(2, boundLabel("createconnect.label.ssh_user", "SSH 用户"), userField);
        form.addRow(3, boundLabel("ssh.label.auth_type", "认证方式"), authChoice);
        form.addRow(4, boundLabel("createconnect.label.ssh_password", "SSH 密码"), passwordField);
        HBox keyBox = new HBox(8, keyPathField, keyBrowseButton, keyPassphraseField);
        keyBox.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        HBox.setHgrow(keyPathField, Priority.ALWAYS);
        keyPassphraseField.setPromptText(I18n.t("ssh.prompt.key_passphrase", "私钥口令（可选）"));
        form.addRow(5, boundLabel("ssh.prompt.key_path", "选择 SSH 私钥文件"), keyBox);

        int passwordRowIndex = 4;
        int keyRowIndex = 5;
        Runnable updateAuthRows = () -> {
            boolean keyMode = authChoice.getSelectionModel().getSelectedIndex() == 1;
            for (javafx.scene.Node node : form.getChildren()) {
                Integer row = GridPane.getRowIndex(node);
                if (row == null) {
                    continue;
                }
                if (row == passwordRowIndex) {
                    node.setVisible(!keyMode);
                    node.setManaged(!keyMode);
                } else if (row == keyRowIndex) {
                    node.setVisible(keyMode);
                    node.setManaged(keyMode);
                }
            }
        };
        updateAuthRows.run();
        authChoice.getSelectionModel().selectedIndexProperty()
                .addListener((obs, o, n) -> updateAuthRows.run());

        picker.refresh();
        picker.bindFill(new SshConnectionPicker.Fields(hostField, portField, userField,
                authChoice, passwordField, keyPathField, keyPassphraseField), updateAuthRows);

        // ---------- 执行日志与进度 ----------
        TextArea logArea = new TextArea();
        logArea.setEditable(false);
        logArea.setPrefRowCount(10);
        logArea.setMaxWidth(Double.MAX_VALUE);
        VBox.setVgrow(logArea, Priority.ALWAYS);

        Label statusLabel = new Label("");
        ProgressBar progressBar = new ProgressBar(0);
        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressBar.setVisible(false);
        HBox statusBox = new HBox(8, statusLabel);
        statusBox.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        VBox content = new VBox(10, form, statusBox, progressBar,
                boundLabel("inspection.deep.log_label", "执行日志"), logArea);
        content.setPadding(new Insets(8));
        content.setFillWidth(true);

        DialogPane dialogPane = new DialogPane();
        dialogPane.setHeader(null);
        dialogPane.setContent(content);
        dialogPane.setMinSize(DIALOG_WIDTH, DIALOG_HEIGHT - 28);
        dialogPane.setPrefSize(DIALOG_WIDTH, DIALOG_HEIGHT - 28);
        ButtonType startType = new ButtonType("start", ButtonBar.ButtonData.OK_DONE);
        ButtonType closeType = new ButtonType("close", ButtonBar.ButtonData.CANCEL_CLOSE);
        dialogPane.getButtonTypes().setAll(startType, closeType);
        Button startButton = (Button) dialogPane.lookupButton(startType);
        Button closeButton = (Button) dialogPane.lookupButton(closeType);
        startButton.textProperty().bind(I18n.bind("inspection.deep.start", "开始"));
        closeButton.textProperty().bind(I18n.bind("common.close", "关闭"));
        startButton.setDefaultButton(true);

        final Task<Path>[] currentTask = new Task[1];
        closeButton.setOnAction(e -> {
            if (currentTask[0] != null && currentTask[0].isRunning()) {
                currentTask[0].cancel();
            }
            dialog.close();
        });

        startButton.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            e.consume();
            String title = I18n.t("inspection.deep.title", "深度巡检并生成报告");
            if (hostField.getText().isBlank()) {
                hostField.requestFocus();
                return;
            }
            if (userField.getText().isBlank()) {
                userField.requestFocus();
                return;
            }
            boolean keyMode = authChoice.getSelectionModel().getSelectedIndex() == 1;
            if (!keyMode && passwordField.getText().isBlank()) {
                passwordField.requestFocus();
                return;
            }
            if (keyMode && keyPathField.getText().isBlank()) {
                keyPathField.requestFocus();
                return;
            }

            SshConnect sc = new SshConnect();
            sc.setHost(hostField.getText().trim());
            sc.setPort(portField.getText().trim());
            sc.setUsername(userField.getText().trim());
            sc.setAuthType(keyMode ? SshConnect.AUTH_KEY : SshConnect.AUTH_PASSWORD);
            sc.setPassword(keyMode ? "" : passwordField.getText());
            sc.setKeyPath(keyMode ? keyPathField.getText().trim() : "");
            sc.setKeyPassphrase(keyMode ? keyPassphraseField.getText() : "");

            startButton.setDisable(true);
            progressBar.setVisible(true);
            progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);

            Task<Path> task = new Task<>() {
                @Override
                protected Path call() throws Exception {
                    return InspectionDeepRunner.run(sc,
                            Path.of("scripts", InspectionDeepRunner.SCRIPT_NAME),
                            desktopDir().toPath(), "", "", message -> {
                                appendLog(logArea, message);
                                if (message != null && message.startsWith("正在")) {
                                    setStatus(statusLabel, message);
                                }
                            });
                }
            };
            task.setOnSucceeded(ev -> {
                resetRunState(startButton, progressBar, statusLabel);
                String message = I18n.t("inspection.deep.done", "深度巡检完成，报告已生成：%s")
                        .formatted(task.getValue().toAbsolutePath());
                appendLog(logArea, message);
                NotificationUtil.showMainNotification(message);
            });
            task.setOnFailed(ev -> {
                resetRunState(startButton, progressBar, statusLabel);
                Throwable ex = task.getException();
                log.error("深度巡检失败", ex);
                appendLog(logArea, I18n.t("inspection.deep.failed", "深度巡检失败") + ": "
                        + (ex != null ? ex.getMessage() : ""));
                AlertUtil.showAlert(title, I18n.t("inspection.deep.failed", "深度巡检失败") + ": "
                        + (ex != null ? ex.getMessage() : ""), dialog);
            });
            task.setOnCancelled(ev -> resetRunState(startButton, progressBar, statusLabel));
            currentTask[0] = task;
            AppExecutor.runTask(task);
        });

        dialog.titleProperty().bind(I18n.bind("inspection.deep.title", "深度巡检并生成报告"));
        CustomWindowFrameUtil.Frame frame = CustomWindowFrameUtil.createPopup(
                dialog, dialog.titleProperty(), dialogPane, DIALOG_WIDTH, DIALOG_HEIGHT, false, null);
        frame.closeButton.setOnAction(e -> {
            if (currentTask[0] != null && currentTask[0].isRunning()) {
                currentTask[0].cancel();
            }
            dialog.close();
        });
        if (owner != null) {
            dialog.initOwner(owner);
        }
        return dialog;
    }

    private static File desktopDir() {
        String home = System.getProperty("user.home");
        File desktop = new File(home, "Desktop");
        return desktop.isDirectory() ? desktop : new File(home);
    }

    private static void setStatus(Label statusLabel, String text) {
        if (Platform.isFxApplicationThread()) {
            statusLabel.setText(text);
        } else {
            Platform.runLater(() -> statusLabel.setText(text));
        }
    }

    private static void appendLog(TextArea logArea, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        if (Platform.isFxApplicationThread()) {
            logArea.appendText(text + "\n");
        } else {
            Platform.runLater(() -> logArea.appendText(text + "\n"));
        }
    }

    private static void resetRunState(Button startButton, ProgressBar progressBar, Label statusLabel) {
        startButton.setDisable(false);
        progressBar.setVisible(false);
        progressBar.setProgress(0);
        statusLabel.setText("");
    }

    private static CustomUserTextField growField(CustomUserTextField field) {
        field.setMaxWidth(Double.MAX_VALUE);
        return field;
    }

    private static Label boundLabel(String key, String fallback) {
        Label label = new Label();
        label.textProperty().bind(I18n.bind(key, fallback));
        return label;
    }
}
