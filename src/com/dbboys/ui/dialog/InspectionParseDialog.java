package com.dbboys.ui.dialog;

import com.dbboys.dialect.gbase8s.inspection.InspectionAnalyzer;
import com.dbboys.dialect.gbase8s.inspection.InspectionData;
import com.dbboys.dialect.gbase8s.inspection.InspectionDataParser;
import com.dbboys.dialect.gbase8s.inspection.InspectionDocxReport;
import com.dbboys.dialect.gbase8s.inspection.InspectionHtmlReport;
import com.dbboys.dialect.gbase8s.inspection.InspectionReport;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.component.CustomUserTextField;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * GBASE 8S 巡检数据解析对话框：选择本次巡检数据目录（GBase8schk_<实例>_<时间戳>），
 * 自动在同级目录匹配同实例的上一次巡检目录用于“上次巡检/变化趋势”对比列，
 * 无上次数据时不生成对比列。解析 .unl 巡检数据并参照巡检报告模板生成
 * HTML 或 Word（docx）格式报告。窗口样式与解析逻辑日志对话框一致，非模态单例。
 */
public class InspectionParseDialog {
    private static final double DIALOG_WIDTH = 720;
    private static final double DIALOG_HEIGHT = 400;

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

        CustomUserTextField currentDirField = growField(new CustomUserTextField());
        CustomUserTextField systemNameField = growField(new CustomUserTextField());
        CustomUserTextField engineerField = growField(new CustomUserTextField());
        CustomUserTextField outputField = growField(new CustomUserTextField());

        Label currentDirLabel = boundLabel("inspection.dialog.current_dir", "巡检数据目录");
        Label systemNameLabel = boundLabel("inspection.dialog.system_name", "业务系统名称");
        Label engineerLabel = boundLabel("inspection.dialog.engineer", "巡检工程师");
        Label formatLabel = boundLabel("inspection.dialog.format", "输出格式");
        Label outputLabel = boundLabel("inspection.dialog.output", "输出文件");

        Button currentBrowse = dirBrowseButton(dialog, currentDirField);
        Button outputBrowse = saveBrowseButton(dialog, outputField);

        ComboBox<String> formatCombo = new ComboBox<>();
        formatCombo.getItems().addAll("HTML", "Word");
        formatCombo.getSelectionModel().selectFirst();

        systemNameField.textProperty().addListener((obs, old, name) ->
                updateDefaultOutput(outputField, formatCombo, systemNameField));
        formatCombo.getSelectionModel().selectedItemProperty().addListener((obs, old, fmt) ->
                updateDefaultOutput(outputField, formatCombo, systemNameField));

        GridPane form = new GridPane();
        form.setHgap(8);
        form.setVgap(8);
        form.setPadding(new Insets(4));
        form.setMaxWidth(Double.MAX_VALUE);
        ColumnConstraints c0 = new ColumnConstraints();
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        form.getColumnConstraints().addAll(c0, c1, new ColumnConstraints());
        form.addRow(0, currentDirLabel, currentDirField, currentBrowse);
        form.addRow(1, systemNameLabel, systemNameField);
        form.addRow(2, engineerLabel, engineerField);
        form.addRow(3, formatLabel, formatCombo);
        form.addRow(4, outputLabel, outputField, outputBrowse);

        updateDefaultOutput(outputField, formatCombo, systemNameField);

        ProgressBar progressBar = new ProgressBar(0);
        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressBar.setVisible(false);

        VBox content = new VBox(10, form, progressBar);
        content.setPadding(new Insets(8));
        content.setFillWidth(true);

        DialogPane dialogPane = new DialogPane();
        dialogPane.setHeader(null);
        dialogPane.setContent(content);
        dialogPane.setMinSize(DIALOG_WIDTH, DIALOG_HEIGHT - 28);
        dialogPane.setPrefSize(DIALOG_WIDTH, DIALOG_HEIGHT - 28);
        ButtonType runType = new ButtonType("run", ButtonBar.ButtonData.OK_DONE);
        ButtonType closeType = new ButtonType("close", ButtonBar.ButtonData.CANCEL_CLOSE);
        dialogPane.getButtonTypes().setAll(runType, closeType);
        Button runButton = (Button) dialogPane.lookupButton(runType);
        Button closeButton = (Button) dialogPane.lookupButton(closeType);
        runButton.textProperty().bind(I18n.bind("inspection.dialog.run", "生成报告"));
        closeButton.textProperty().bind(I18n.bind("common.close", "关闭"));
        runButton.setDefaultButton(true);
        closeButton.setCancelButton(true);
        closeButton.setOnAction(e -> dialog.close());

        runButton.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            e.consume();
            String currentDir = currentDirField.getText().trim();
            String outputPath = outputField.getText().trim();
            String title = I18n.t("inspection.dialog.title", "巡检数据解析");

            if (currentDir.isEmpty() || !new File(currentDir).isDirectory()) {
                AlertUtil.showAlert(title, I18n.t("inspection.dialog.validate.current_dir",
                        "请选择有效的巡检数据目录"), dialog);
                currentDirField.requestFocus();
                return;
            }
            if (outputPath.isEmpty()) {
                AlertUtil.showAlert(title, I18n.t("inspection.dialog.validate.output",
                        "请选择输出文件"), dialog);
                outputField.requestFocus();
                return;
            }

            boolean word = "Word".equals(formatCombo.getSelectionModel().getSelectedItem());
            String systemName = systemNameField.getText().trim();
            String engineer = engineerField.getText().trim();
            runButton.setDisable(true);
            progressBar.setVisible(true);
            progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);

            boolean[] tocRefreshFailed = {false};
            Task<Path> reportTask = new Task<>() {
                @Override
                protected Path call() throws Exception {
                    InspectionData current = InspectionDataParser.parse(Path.of(currentDir));
                    // 自动在同级目录匹配同实例的上一次巡检目录，无上次数据则不生成对比列
                    String previousDir = suggestPreviousDir(currentDir);
                    InspectionData previous = previousDir.isEmpty()
                            ? null : InspectionDataParser.parse(Path.of(previousDir));
                    InspectionReport report = InspectionAnalyzer.analyze(
                            current, previous, systemName, engineer);
                    Path output = Path.of(outputPath);
                    if (word) {
                        InspectionDocxReport.generate(report, output);
                        // 生成后用本机 Word 后台刷新目录页码，避免打开时弹出更新域提示
                        tocRefreshFailed[0] = !InspectionDocxReport.refreshFieldsWithWord(output);
                    } else {
                        InspectionHtmlReport.generate(report, output);
                    }
                    return output;
                }
            };
            reportTask.setOnSucceeded(ev -> {
                resetRunState(runButton, progressBar);
                String message = I18n.t("inspection.dialog.done", "报告已生成：%s")
                        .formatted(reportTask.getValue().toAbsolutePath());
                if (tocRefreshFailed[0]) {
                    message += "\n" + I18n.t("inspection.dialog.toc_failed",
                            "目录页码刷新失败，请在 Word 中 Ctrl+A 后按 F9 手动更新");
                }
                AlertUtil.showAlert(title, message, dialog);
            });
            reportTask.setOnFailed(ev -> {
                Throwable ex = reportTask.getException();
                resetRunState(runButton, progressBar);
                AlertUtil.showAlert(title, I18n.t("inspection.dialog.failed", "生成失败") + ": "
                        + (ex != null ? ex.getMessage() : ""), dialog);
            });
            Thread thread = new Thread(reportTask);
            thread.setDaemon(true);
            thread.start();
        });

        dialog.titleProperty().bind(I18n.bind("inspection.dialog.title", "巡检数据解析"));
        CustomWindowFrameUtil.Frame frame = CustomWindowFrameUtil.createPopup(
                dialog, dialog.titleProperty(), dialogPane, DIALOG_WIDTH, DIALOG_HEIGHT, false, null);
        frame.closeButton.setOnAction(e -> dialog.close());
        if (owner != null) {
            dialog.initOwner(owner);
        }
        return dialog;
    }

    /** 在同级目录中寻找同实例、时间早于本次的最新一个 GBase8schk_<实例>_<时间戳> 目录 */
    private static String suggestPreviousDir(String currentDir) {
        File dir = new File(currentDir.trim());
        if (!dir.isDirectory()) {
            return "";
        }
        String name = dir.getName();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^GBase8schk_(.+?)_(\\d{14})$").matcher(name);
        if (!m.matches()) {
            return "";
        }
        String instance = m.group(1);
        String timestamp = m.group(2);
        File parent = dir.getParentFile();
        if (parent == null) {
            return "";
        }
        File[] siblings = parent.listFiles((d, n) -> n.startsWith("GBase8schk_" + instance + "_"));
        if (siblings == null) {
            return "";
        }
        List<File> candidates = new ArrayList<>();
        for (File sibling : siblings) {
            if (!sibling.isDirectory() || sibling.equals(dir)) {
                continue;
            }
            java.util.regex.Matcher sm = java.util.regex.Pattern
                    .compile("^GBase8schk_.+?_(\\d{14})$").matcher(sibling.getName());
            if (sm.matches() && sm.group(1).compareTo(timestamp) < 0) {
                candidates.add(sibling);
            }
        }
        return candidates.stream()
                .max(Comparator.comparing(File::getName))
                .map(File::getAbsolutePath)
                .orElse("");
    }

    /** 默认输出文件：桌面 T_<系统名>GBase 8s数据库巡检报告_yyyyMMdd.<html|docx> */
    private static void updateDefaultOutput(CustomUserTextField outputField,
                                            ComboBox<String> formatCombo,
                                            CustomUserTextField systemNameField) {
        String home = System.getProperty("user.home");
        File desktop = new File(home, "Desktop");
        File dir = desktop.isDirectory() ? desktop : new File(home);
        String systemName = systemNameField.getText().trim();
        if (systemName.isEmpty()) {
            systemName = "XXX";
        }
        boolean word = "Word".equals(formatCombo.getSelectionModel().getSelectedItem());
        String date = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        outputField.setText(new File(dir,
                "T_" + systemName + "_GBase 8s数据库巡检报告_" + date + (word ? ".docx" : ".html"))
                .getAbsolutePath());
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

    private static Button dirBrowseButton(Window owner, CustomUserTextField target) {
        Button button = browseButtonBase();
        button.setOnAction(e -> {
            DirectoryChooser chooser = new DirectoryChooser();
            String current = target.getText().trim();
            if (!current.isEmpty()) {
                File cur = new File(current);
                File dir = cur.isDirectory() ? cur : cur.getParentFile();
                if (dir != null && dir.isDirectory()) {
                    chooser.setInitialDirectory(dir);
                }
            }
            File f = chooser.showDialog(owner);
            if (f != null) {
                target.setText(f.getAbsolutePath());
            }
        });
        return button;
    }

    private static Button saveBrowseButton(Window owner, CustomUserTextField target) {
        Button button = browseButtonBase();
        button.setOnAction(e -> {
            FileChooser chooser = new FileChooser();
            String current = target.getText().trim();
            if (!current.isEmpty()) {
                File cur = new File(current);
                File dir = cur.isDirectory() ? cur : cur.getParentFile();
                if (dir != null && dir.isDirectory()) {
                    chooser.setInitialDirectory(dir);
                }
                if (!cur.isDirectory()) {
                    chooser.setInitialFileName(cur.getName());
                }
            }
            File f = chooser.showSaveDialog(owner);
            if (f != null) {
                target.setText(f.getAbsolutePath());
            }
        });
        return button;
    }

    private static Button browseButtonBase() {
        Button button = new Button("");
        button.setGraphic(IconFactory.group(IconPaths.TREECELL_CONNECT_FOLDER_OPEN, 0.6, 0.6));
        button.getStyleClass().add("small");
        button.setFocusTraversable(false);
        Tooltip tooltip = new Tooltip();
        tooltip.textProperty().bind(I18n.bind("inspection.dialog.browse", "浏览"));
        button.setTooltip(tooltip);
        return button;
    }
}
