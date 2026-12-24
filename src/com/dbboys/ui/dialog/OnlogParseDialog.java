package com.dbboys.ui.dialog;

import com.dbboys.dialect.gbase8s.onlog.OnlogExtractor;
import com.dbboys.dialect.gbase8s.onlog.OnlogParser;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.component.CustomUserTextField;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * GBASE 8S 解析逻辑日志对话框：从 onlog -l -n 输出中提取指定事务的表记录
 * （{@link OnlogExtractor}，移植自 GBaseOnlog2.sh），再按表结构解析为分隔符文本
 * （{@link OnlogParser}，移植自 GBaseOnlog2.jar）。
 * 窗口样式与安装/卸载向导一致（CustomWindowFrameUtil 边框 + DialogPane 按钮栏），
 * 非模态单例：再次点击菜单时若窗口已存在（或被隐藏/最小化）则将其提到前台。
 * 解析结果自动保存到桌面，文件名带时间戳（RESULT_yyyyMMdd_HHmmss.txt）。
 */
public class OnlogParseDialog {
    private static final double DIALOG_WIDTH = 720;
    private static final double DIALOG_HEIGHT = 600;
    private static final DateTimeFormatter RESULT_NAME_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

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
        instance = buildStage();
        instance.setOnHidden(e -> instance = null);
        instance.show();
    }

    private static Stage buildStage() {
        Stage dialog = new Stage();

        CustomUserTextField schemaField = growField(new CustomUserTextField());
        CustomUserTextField onlogField = growField(new CustomUserTextField());
        CustomUserTextField logUniqIdField = growField(new CustomUserTextField());
        CustomUserTextField beginAddrField = growField(new CustomUserTextField());
        CustomUserTextField partnumField = growField(new CustomUserTextField());

        Label schemaLabel = boundLabel("onlog.dialog.schema_file", "表结构文件");
        Label onlogLabel = boundLabel("onlog.dialog.onlog_file", "onlog输出文件");
        Label logUniqIdLabel = boundLabel("onlog.dialog.loguniqid", "逻辑日志唯一ID");
        Label beginAddrLabel = boundLabel("onlog.dialog.begin_addr", "事务BEGIN地址");
        Label partnumLabel = boundLabel("onlog.dialog.partnum", "表/分片partnum");
        Label optypeLabel = boundLabel("onlog.dialog.optype", "操作类型");
        Label charsetLabel = boundLabel("onlog.dialog.charset", "字符集");
        Label delimiterLabel = boundLabel("onlog.dialog.delimiter", "分隔符");

        Button schemaBrowse = browseButton(dialog, schemaField);
        Button onlogBrowse = browseButton(dialog, onlogField);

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

        GridPane form = new GridPane();
        form.setHgap(8);
        form.setVgap(8);
        form.setPadding(new Insets(4));
        form.setMaxWidth(Double.MAX_VALUE);
        ColumnConstraints c0 = new ColumnConstraints();
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(c0, c1, new ColumnConstraints(), new ColumnConstraints());
        // 文件浏览行：输入框跨两列，占满整行宽度
        form.addRow(0, schemaLabel, schemaField, schemaBrowse);
        GridPane.setColumnSpan(schemaField, 2);
        GridPane.setConstraints(schemaBrowse, 3, 0);
        form.addRow(1, onlogLabel, onlogField, onlogBrowse);
        GridPane.setColumnSpan(onlogField, 2);
        GridPane.setConstraints(onlogBrowse, 3, 1);
        form.addRow(2, logUniqIdLabel, logUniqIdField, beginAddrLabel, beginAddrField);
        form.addRow(3, partnumLabel, partnumField, optypeLabel, optypeCombo);
        form.addRow(4, charsetLabel, charsetCombo, delimiterLabel,
                new HBox(12, delimiterField, support32kCheck));

        ProgressBar progressBar = new ProgressBar(0);
        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressBar.setVisible(false);

        TextArea logArea = new TextArea();
        logArea.setEditable(false);
        logArea.setWrapText(false);
        logArea.setMaxWidth(Double.MAX_VALUE);
        VBox.setVgrow(logArea, Priority.ALWAYS);

        VBox content = new VBox(10, form, progressBar, logArea);
        content.setPadding(new Insets(8));
        content.setFillWidth(true);

        // 与安装/卸载向导一致：DialogPane + 底部按钮栏；
        // 尺寸按当前屏幕可视区域收敛，小屏/高缩放下不会超出屏幕或无法缩放查看底部按钮
        CustomWindowFrameUtil.PopupSize popupSize = CustomWindowFrameUtil.fitToScreen(
                DIALOG_WIDTH, DIALOG_HEIGHT, Math.min(560, DIALOG_WIDTH), Math.min(320, DIALOG_HEIGHT), null);
        DialogPane dialogPane = new DialogPane();
        dialogPane.setHeader(null);
        dialogPane.setContent(content);
        dialogPane.setMinSize(popupSize.minWidth(), Math.max(180, popupSize.minHeight() - 28));
        dialogPane.setPrefSize(popupSize.width(), Math.max(180, popupSize.height() - 28));
        ButtonType runType = new ButtonType("run", ButtonBar.ButtonData.OK_DONE);
        ButtonType closeType = new ButtonType("close", ButtonBar.ButtonData.CANCEL_CLOSE);
        dialogPane.getButtonTypes().setAll(runType, closeType);
        Button runButton = (Button) dialogPane.lookupButton(runType);
        Button closeButton = (Button) dialogPane.lookupButton(closeType);
        runButton.textProperty().bind(I18n.bind("onlog.dialog.run", "开始解析"));
        closeButton.textProperty().bind(I18n.bind("common.close", "关闭"));
        runButton.setDefaultButton(true);
        closeButton.setCancelButton(true);
        closeButton.setOnAction(e -> dialog.close());

        runButton.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            // 阻止 DialogPane 默认的关闭行为
            e.consume();

            String schemaPath = schemaField.getText().trim();
            String onlogPath = onlogField.getText().trim();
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

            // 结果文件：桌面自动命名，带时间戳
            String resultPath = defaultResultFile();

            OnlogParser.Options options = new OnlogParser.Options();
            options.charset = charsetCombo.getSelectionModel().getSelectedItem();
            options.delimiter = delimiterField.getText().isEmpty() ? "|" : delimiterField.getText();
            options.tabSchemaFile = schemaPath;
            options.resultFile = resultPath;
            options.support32k = support32kCheck.isSelected();
            OnlogExtractor.OpType opType =
                    OnlogExtractor.OpType.valueOf(optypeCombo.getSelectionModel().getSelectedItem().toUpperCase());

            runButton.setDisable(true);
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
                resetRunState(runButton, progressBar);
            });
            parseTask.setOnFailed(ev -> {
                Throwable ex = parseTask.getException();
                logArea.appendText("\n" + I18n.t("onlog.dialog.failed", "解析失败") + ": "
                        + (ex != null ? ex.getMessage() : "") + "\n");
                resetRunState(runButton, progressBar);
            });
            com.dbboys.app.AppExecutor.runTask(parseTask);
        });

        dialog.titleProperty().bind(I18n.bind("onlog.dialog.title", "解析逻辑日志"));
        // 与安装/卸载向导相同的自定义边框，固定尺寸（不可缩放、无最大化按钮）；
        // 非模态（createPopup），有独立任务栏按钮，可最小化/还原
        CustomWindowFrameUtil.Frame frame = CustomWindowFrameUtil.createPopup(
                dialog, dialog.titleProperty(), dialogPane, popupSize.width(), popupSize.height(), false, null);
        frame.closeButton.setOnAction(e -> dialog.close());
        return dialog;
    }

    /** 桌面下的 RESULT_yyyyMMdd_HHmmss.txt；桌面不存在时退回用户主目录 */
    private static String defaultResultFile() {
        String home = System.getProperty("user.home");
        File desktop = new File(home, "Desktop");
        File dir = desktop.isDirectory() ? desktop : new File(home);
        return new File(dir, "RESULT_" + LocalDateTime.now().format(RESULT_NAME_FMT) + ".txt").getAbsolutePath();
    }

    private static void resetRunState(Button runButton, ProgressBar progressBar) {
        runButton.setDisable(false);
        progressBar.setVisible(false);
        progressBar.setProgress(0);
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

    private static Button browseButton(Window owner, CustomUserTextField target) {
        // 与安装/卸载向导的浏览按钮一致：文件夹图标 + 提示
        Button button = new Button("");
        button.setGraphic(IconFactory.group(IconPaths.TREECELL_CONNECT_FOLDER_OPEN, 0.6, 0.6));
        button.getStyleClass().add("small");
        button.setFocusTraversable(false);
        Tooltip tooltip = new Tooltip();
        tooltip.textProperty().bind(I18n.bind("onlog.dialog.browse", "浏览"));
        button.setTooltip(tooltip);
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
            chooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
            File f = chooser.showOpenDialog(owner);
            if (f != null) target.setText(f.getAbsolutePath());
        });
        return button;
    }
}
