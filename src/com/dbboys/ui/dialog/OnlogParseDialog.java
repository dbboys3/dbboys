package com.dbboys.ui.dialog;

import com.dbboys.app.AppState;
import com.dbboys.dialect.gbase8s.onlog.OnlogExtractor;
import com.dbboys.dialect.gbase8s.onlog.OnlogParser;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.component.CustomUserTextField;
import com.dbboys.ui.icon.IconPaths;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextArea;
import javafx.scene.image.Image;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.util.List;

/**
 * GBASE 8S 解析逻辑日志对话框：从 onlog -l -n 输出中提取指定事务的表记录
 * （{@link OnlogExtractor}，移植自 GBaseOnlog2.sh），再按表结构解析为分隔符文本
 * （{@link OnlogParser}，移植自 GBaseOnlog2.jar）。
 * 非模态单例窗口：再次点击菜单时若窗口已存在（或被隐藏/最小化）则将其提到前台。
 */
public class OnlogParseDialog {
    private static final double DIALOG_WIDTH = 720;
    private static final double DIALOG_HEIGHT = 600;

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
        dialog.initModality(Modality.NONE);
        dialog.titleProperty().bind(I18n.bind("onlog.dialog.title", "解析逻辑日志"));
        dialog.getIcons().add(new Image(IconPaths.MAIN_LOGO));

        CustomUserTextField schemaField = new CustomUserTextField();
        CustomUserTextField onlogField = new CustomUserTextField();
        CustomUserTextField resultField = new CustomUserTextField();
        CustomUserTextField logUniqIdField = new CustomUserTextField();
        CustomUserTextField beginAddrField = new CustomUserTextField();
        CustomUserTextField partnumField = new CustomUserTextField();

        Label schemaLabel = boundLabel("onlog.dialog.schema_file", "表结构文件");
        Label onlogLabel = boundLabel("onlog.dialog.onlog_file", "onlog输出文件");
        Label resultLabel = boundLabel("onlog.dialog.result_file", "结果输出文件");
        Label logUniqIdLabel = boundLabel("onlog.dialog.loguniqid", "逻辑日志唯一ID");
        Label beginAddrLabel = boundLabel("onlog.dialog.begin_addr", "事务BEGIN地址");
        Label partnumLabel = boundLabel("onlog.dialog.partnum", "表/分片partnum");
        Label optypeLabel = boundLabel("onlog.dialog.optype", "操作类型");
        Label charsetLabel = boundLabel("onlog.dialog.charset", "字符集");
        Label delimiterLabel = boundLabel("onlog.dialog.delimiter", "分隔符");

        Button schemaBrowse = browseButton(dialog, schemaField);
        Button onlogBrowse = browseButton(dialog, onlogField);
        Button resultBrowse = new Button();
        resultBrowse.textProperty().bind(I18n.bind("onlog.dialog.browse", "浏览"));
        resultBrowse.setOnAction(e -> {
            FileChooser chooser = new FileChooser();
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Text Files", "*.txt"));
            String current = resultField.getText().trim();
            if (!current.isEmpty()) {
                File parent = new File(current).getParentFile();
                if (parent != null && parent.isDirectory()) {
                    chooser.setInitialDirectory(parent);
                }
            }
            File f = chooser.showSaveDialog(dialog);
            if (f != null) resultField.setText(f.getAbsolutePath());
        });

        ComboBox<String> optypeCombo = new ComboBox<>();
        optypeCombo.getItems().addAll("update", "delete", "insert");
        optypeCombo.getSelectionModel().selectFirst();

        ComboBox<String> charsetCombo = new ComboBox<>();
        charsetCombo.getItems().addAll("UTF-8", "GBK");
        charsetCombo.getSelectionModel().selectFirst();

        CustomUserTextField delimiterField = new CustomUserTextField();
        delimiterField.setText("|");
        delimiterField.setPrefWidth(60);

        CheckBox support32kCheck = new CheckBox();
        support32kCheck.textProperty().bind(I18n.bind("onlog.dialog.support32k", "varchar支持超过32K"));
        support32kCheck.setSelected(true);
        CheckBox debugCheck = new CheckBox();
        debugCheck.textProperty().bind(I18n.bind("onlog.dialog.debug", "输出调试信息"));

        GridPane form = new GridPane();
        form.setHgap(8);
        form.setVgap(8);
        form.setPadding(new Insets(4));
        ColumnConstraints c0 = new ColumnConstraints();
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        ColumnConstraints c2 = new ColumnConstraints();
        form.getColumnConstraints().addAll(c0, c1, c2, c0, new ColumnConstraints(), new ColumnConstraints());
        form.addRow(0, schemaLabel, schemaField, schemaBrowse);
        form.addRow(1, onlogLabel, onlogField, onlogBrowse);
        form.addRow(2, resultLabel, resultField, resultBrowse);
        form.addRow(3, logUniqIdLabel, logUniqIdField, new Label(), beginAddrLabel, beginAddrField);
        form.addRow(4, partnumLabel, partnumField, new Label(), optypeLabel, optypeCombo);
        form.addRow(5, charsetLabel, charsetCombo, new Label(), delimiterLabel,
                new HBox(12, delimiterField, support32kCheck, debugCheck));

        TextArea logArea = new TextArea();
        logArea.setEditable(false);
        logArea.setWrapText(false);
        VBox.setVgrow(logArea, Priority.ALWAYS);

        ProgressBar progressBar = new ProgressBar(0);
        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressBar.setVisible(false);

        Button runButton = new Button();
        runButton.textProperty().bind(I18n.bind("onlog.dialog.run", "开始解析"));
        runButton.setDefaultButton(true);

        Button closeButton = new Button();
        closeButton.textProperty().bind(I18n.bind("common.close", "关闭"));
        closeButton.setCancelButton(true);
        closeButton.setOnAction(e -> dialog.close());

        HBox bottomBar = new HBox(8, runButton, closeButton, progressBar);
        bottomBar.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(progressBar, Priority.ALWAYS);

        VBox content = new VBox(10, form, logArea, bottomBar);
        content.setPadding(new Insets(10));

        runButton.setOnAction(e -> {
            String schemaPath = schemaField.getText().trim();
            String onlogPath = onlogField.getText().trim();
            String resultPath = resultField.getText().trim();
            String logUniqId = logUniqIdField.getText().trim();
            String beginAddr = beginAddrField.getText().trim();
            String partnum = partnumField.getText().trim();

            if (schemaPath.isEmpty() || !new File(schemaPath).isFile()) {
                AlertUtil.showAlert(I18n.t("onlog.dialog.title", "解析逻辑日志"), I18n.t("onlog.dialog.validate.schema", "请选择有效的表结构文件"), dialog);
                schemaField.requestFocus();
                return;
            }
            if (onlogPath.isEmpty() || !new File(onlogPath).isFile()) {
                AlertUtil.showAlert(I18n.t("onlog.dialog.title", "解析逻辑日志"), I18n.t("onlog.dialog.validate.onlog", "请选择有效的onlog输出文件"), dialog);
                onlogField.requestFocus();
                return;
            }
            if (resultPath.isEmpty()) {
                AlertUtil.showAlert(I18n.t("onlog.dialog.title", "解析逻辑日志"), I18n.t("onlog.dialog.validate.result", "请选择结果输出文件"), dialog);
                resultField.requestFocus();
                return;
            }
            if (logUniqId.isEmpty()) {
                AlertUtil.showAlert(I18n.t("onlog.dialog.title", "解析逻辑日志"), I18n.t("onlog.dialog.validate.loguniqid", "请输入逻辑日志唯一ID"), dialog);
                logUniqIdField.requestFocus();
                return;
            }
            if (beginAddr.isEmpty()) {
                AlertUtil.showAlert(I18n.t("onlog.dialog.title", "解析逻辑日志"), I18n.t("onlog.dialog.validate.begin_addr", "请输入事务BEGIN地址"), dialog);
                beginAddrField.requestFocus();
                return;
            }
            if (partnum.isEmpty()) {
                AlertUtil.showAlert(I18n.t("onlog.dialog.title", "解析逻辑日志"), I18n.t("onlog.dialog.validate.partnum", "请输入表/分片partnum"), dialog);
                partnumField.requestFocus();
                return;
            }

            OnlogParser.Options options = new OnlogParser.Options();
            options.charset = charsetCombo.getSelectionModel().getSelectedItem();
            options.delimiter = delimiterField.getText().isEmpty() ? "|" : delimiterField.getText();
            options.tabSchemaFile = schemaPath;
            options.resultFile = resultPath;
            options.support32k = support32kCheck.isSelected();
            options.debug = debugCheck.isSelected();
            OnlogExtractor.OpType opType =
                    OnlogExtractor.OpType.valueOf(optypeCombo.getSelectionModel().getSelectedItem().toUpperCase());

            runButton.setDisable(true);
            closeButton.setDisable(true);
            progressBar.setVisible(true);
            progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
            logArea.clear();

            Task<OnlogParser.Result> parseTask = new Task<>() {
                @Override
                protected OnlogParser.Result call() throws Exception {
                    java.util.function.Consumer<String> logger =
                            line -> Platform.runLater(() -> logArea.appendText(line + "\n"));
                    List<String> hexRows = OnlogExtractor.extract(
                            onlogPath, logUniqId, beginAddr, partnum, opType, logger);
                    if (hexRows.isEmpty()) {
                        Platform.runLater(() -> logArea.appendText(
                                I18n.t("onlog.dialog.no_rows", "未提取到匹配的记录，请检查日志唯一ID、BEGIN地址、partnum和操作类型。") + "\n"));
                    }
                    return OnlogParser.parse(options, hexRows, logger);
                }
            };
            parseTask.setOnSucceeded(ev -> {
                OnlogParser.Result result = parseTask.getValue();
                String summary = I18n.t("onlog.dialog.summary", "处理行数：%d，错误行数：%d")
                        .formatted(result.totalRows, result.errorRows);
                logArea.appendText("\n=======================\n" + summary + "\n");
                logArea.appendText(I18n.t("onlog.dialog.result_saved", "结果已保存到：%s").formatted(resultPath) + "\n");
                runButton.setDisable(false);
                closeButton.setDisable(false);
                progressBar.setVisible(false);
                progressBar.setProgress(0);
            });
            parseTask.setOnFailed(ev -> {
                Throwable ex = parseTask.getException();
                logArea.appendText("\n" + I18n.t("onlog.dialog.failed", "解析失败") + ": "
                        + (ex != null ? ex.getMessage() : "") + "\n");
                runButton.setDisable(false);
                closeButton.setDisable(false);
                progressBar.setVisible(false);
                progressBar.setProgress(0);
            });
            Thread thread = new Thread(parseTask);
            thread.setDaemon(true);
            thread.start();
        });

        Scene scene = new Scene(content, DIALOG_WIDTH, DIALOG_HEIGHT);
        AppState.applyAppStylesheet(scene);
        dialog.setScene(scene);
        dialog.setMinWidth(560);
        dialog.setMinHeight(420);
        if (owner != null) {
            dialog.initOwner(owner);
        }
        return dialog;
    }

    private static Label boundLabel(String key, String fallback) {
        Label label = new Label();
        label.textProperty().bind(I18n.bind(key, fallback));
        return label;
    }

    private static Button browseButton(Window owner, CustomUserTextField target) {
        Button button = new Button();
        button.textProperty().bind(I18n.bind("onlog.dialog.browse", "浏览"));
        button.setOnAction(e -> {
            FileChooser chooser = new FileChooser();
            chooser.getExtensionFilters().add(
                    new FileChooser.ExtensionFilter("Text/Log Files", "*.txt", "*.log", "*.bin", "*.*"));
            String current = target.getText().trim();
            if (!current.isEmpty()) {
                File cur = new File(current);
                File dir = cur.isDirectory() ? cur : cur.getParentFile();
                if (dir != null && dir.isDirectory()) {
                    chooser.setInitialDirectory(dir);
                }
            }
            File f = chooser.showOpenDialog(owner);
            if (f != null) target.setText(f.getAbsolutePath());
        });
        return button;
    }
}
