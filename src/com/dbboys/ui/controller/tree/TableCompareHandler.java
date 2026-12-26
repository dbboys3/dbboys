package com.dbboys.ui.controller.tree;

import com.dbboys.app.AppState;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.BackgroundSqlTask;
import com.dbboys.model.Connect;
import com.dbboys.model.Table;
import com.dbboys.model.TreeData;
import com.dbboys.service.BackgroundSqlService;
import com.dbboys.service.migration.TableCompareService;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.VBox;
import javafx.scene.control.TreeItem;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;

/** 表右键“加入比对”：凑满 2 张表自动后台比对（行数+数据摘要），弹窗出结果；成功或失败待比对数量均清零。 */
public final class TableCompareHandler {
    /** 仅在 FX 线程访问；凑满 2 张立即清空开始后台比对，失败/完成时数量也必为 0。 */
    private static final List<TableCompareService.TableRef> PENDING = new ArrayList<>();

    private TableCompareHandler() {
    }

    public static void addTable(TreeItem<TreeData> item) {
        if (item == null || !(item.getValue() instanceof Table)) {
            return;
        }
        Connect connect = TreeObjectCrudHandler.buildObjectConnect(item, false);
        if (connect == null) {
            AlertUtil.showAlert(I18n.t("common.error", "错误"),
                    I18n.t("tablecompare.no_connection", "无法获取表所在连接信息"));
            return;
        }
        String tableName = item.getValue().getName();
        String dbName = TreeNavigator.getCurrentDatabase(item) != null
                ? TreeNavigator.getCurrentDatabase(item).getName() : connect.getCatalog();
        String label = (connect.getName() == null ? "" : connect.getName())
                + " / " + (dbName == null ? "" : dbName) + "." + tableName;
        TableCompareService.TableRef ref = new TableCompareService.TableRef(connect, tableName, label);

        PENDING.add(ref);
        if (PENDING.size() < 2) {
            NotificationUtil.showMainNotification(
                    I18n.t("tablecompare.added_first", "已加入比对（1/2）：%s").formatted(label));
            return;
        }
        TableCompareService.TableRef a = PENDING.get(0);
        TableCompareService.TableRef b = PENDING.get(1);
        // 立即清零：后台执行期间、完成、失败或手动停止后数量都为 0，下一次加入互不影响
        PENDING.clear();
        startBackgroundCompare(a, b);
    }

    private static void startBackgroundCompare(TableCompareService.TableRef a,
                                               TableCompareService.TableRef b) {
        String summary = I18n.t("tablecompare.task.summary", "数据比对：%s vs %s")
                .formatted(a.label(), b.label());
        java.sql.Statement[] sideStatements = new java.sql.Statement[2];
        BackgroundSqlTask backgroundTask = new BackgroundSqlTask();
        backgroundTask.setConnect(a.connect());
        backgroundTask.setBeginTime(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        backgroundTask.setConnectName(a.connect().getName());
        backgroundTask.setDatabaseName(a.connect().getEffectiveCatalog());
        backgroundTask.setSql(summary);
        backgroundTask.setProgress(I18n.t("tablecompare.stage.data", "数据比对中"));

        Task<TableCompareService.PairResult> bgTask = new Task<>() {
            @Override
            protected TableCompareService.PairResult call() throws Exception {
                try {
                    return TableCompareService.compare(a, b, backgroundTask, sideStatements);
                } finally {
                    backgroundTask.setStmt(null);
                    backgroundTask.setConnection(null);
                    BackgroundSqlService.backSqlTaskList.remove(backgroundTask);
                    BackgroundSqlService.updateBackSqlUIOnFinish();
                }
            }
        };
        // 注册进左下角后台任务列表；不构造 UpdateResult、不调用 saveSqlHistory，不写连接变更记录
        BackgroundSqlService.backSqlTaskList.add(backgroundTask);
        BackgroundSqlService.updateBackSqlUIOnStart();

        bgTask.setOnSucceeded(e -> {
            if (bgTask.isCancelled() || backgroundTask.isCancelled()) {
                showCancelledNotice();
            } else {
                showResultDialog(a, b, bgTask.getValue(), null);
            }
        });
        bgTask.setOnCancelled(e -> showCancelledNotice());
        bgTask.setOnFailed(e -> {
            Throwable ex = bgTask.getException();
            if (bgTask.isCancelled() || backgroundTask.isCancelled()) {
                showCancelledNotice();
            } else {
                String msg = ex == null ? "" : (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
                showResultDialog(a, b, null, msg);
            }
        });
        backgroundTask.setCancelAction(() -> {
            bgTask.cancel(true);
            // 源槽 0、目标槽 1 各自的 Statement 异步取消，避免 UI 阻塞
            java.sql.Statement[] snapshot = sideStatements.clone();
            com.dbboys.app.AppExecutor.runAsync(() -> {
                for (java.sql.Statement s : snapshot) {
                    if (s != null) {
                        try { s.cancel(); } catch (Exception ignored) {}
                    }
                }
            });
        });
        backgroundTask.setFuture(BackgroundSqlService.backSqlExecutor.submit(bgTask));
    }

    private static void showCancelledNotice() {
        NotificationUtil.showMainNotification(I18n.t("tablecompare.cancelled", "数据比对已取消"));
    }

    private static void showResultDialog(TableCompareService.TableRef a,
                                         TableCompareService.TableRef b,
                                         TableCompareService.PairResult result,
                                         String errorMessage) {
        boolean failed = errorMessage != null;
        boolean matched = !failed && result.overallMatched();

        Label statusLabel = new Label();
        if (failed) {
            statusLabel.setText(I18n.t("tablecompare.status_failed", "比对失败"));
            statusLabel.setStyle("-fx-text-fill: -color-danger-fg; -fx-font-weight: bold; -fx-font-size: 14px;");
        } else if (matched) {
            statusLabel.setText(I18n.t("tablecompare.status_match", "比对一致"));
            statusLabel.setStyle("-fx-text-fill: -color-success-fg; -fx-font-weight: bold; -fx-font-size: 14px;");
        } else {
            statusLabel.setText(I18n.t("tablecompare.status_mismatch", "比对不一致"));
            statusLabel.setStyle("-fx-text-fill: -color-danger-fg; -fx-font-weight: bold; -fx-font-size: 14px;");
        }

        TextArea detailArea = new TextArea();
        detailArea.setEditable(false);
        detailArea.setWrapText(true);
        detailArea.setStyle("-fx-border-color: -color-border-default;");

        StringBuilder sb = new StringBuilder();
        sb.append(I18n.t("tablecompare.detail.table1", "表 1：")).append(a.label()).append('\n');
        sb.append(I18n.t("tablecompare.detail.table2", "表 2：")).append(b.label()).append("\n\n");
        if (failed) {
            sb.append(I18n.t("tablecompare.detail.reason", "失败原因：")).append(errorMessage).append('\n');
        } else {
            sb.append(I18n.t("tablecompare.detail.row_count",
                    "行数：表1 = %d，表2 = %d（%s）")
                    .formatted(result.rowsA(), result.rowsB(),
                            result.rowsEqual() ? I18n.t("tablecompare.equal", "一致")
                                    : I18n.t("tablecompare.not_equal", "不一致")));
            if (result.dataCompared()) {
                sb.append('\n').append(I18n.t("tablecompare.detail.data", "数据摘要（count/sum/xor）："))
                        .append("\n  表1：").append(result.countA()).append(" / ")
                        .append(result.sumA()).append(" / ").append(result.xorA())
                        .append("\n  表2：").append(result.countB()).append(" / ")
                        .append(result.sumB()).append(" / ").append(result.xorB());
            } else {
                sb.append('\n').append(I18n.t("tablecompare.detail.skip_data",
                        "行数不一致，未执行数据摘要比对（与数据校验规则一致）"));
            }
            sb.append("\n\n").append(I18n.t("tablecompare.detail.elapsed", "耗时：%d ms")
                    .formatted(result.elapsedMillis()));
        }
        detailArea.setText(sb.toString());
        detailArea.positionCaret(0);
        detailArea.setPrefRowCount(9);

        Label explainTitle = new Label(I18n.t("tablecompare.explain.title", "比对说明"));
        explainTitle.setStyle("-fx-font-weight: bold;");
        Label explainBody = new Label(I18n.t("tablecompare.explain.content",
                "1. 行数比对：分别在两表各自的连接上执行 SELECT COUNT(*) 比较全表行数；若行数不同则判不一致并立即终止两侧比对（不再查询列元数据，也不做数据摘要）。\n"
                        + "2. 数据摘要比对（行数相同时）：两边各执行一次 SELECT * 查出全部列，但只取元数据中标记的非生成列参与摘要（按列名忽略大小写对位下标，生成列即使在 SELECT * 结果中也不会被读取或计入哈希）。\n"
                        + "3. 规范化规则（与迁移数据校验一致）：数值去尾零（100.0 与 100 等价）、CHAR 忽略尾部补空格（VARCHAR 保留尾空格）、时间戳小数尾零对齐（.1 与 .100000 等价）、布尔统一为 1/0、NULL 与空串区分。\n"
                        + "4. 汇总比对：每行算 MD5 后用与顺序无关的累加汇总为 (count, sum, xor) 三元组，两边三元组完全一致即判数据一致。无需主键、不受行写入顺序影响；存在理论上的极小哈希碰撞概率。\n"
                        + "5. 执行方式：在左下角后台任务列表可见、可停止；仅执行只读 SELECT / COUNT(*) 查询，不写入当前连接的 SQL 变更记录。"));
        explainBody.setWrapText(true);

        VBox content = new VBox(10, statusLabel, detailArea, explainTitle, explainBody);
        content.setPadding(new Insets(12));
        VBox.setVgrow(detailArea, javafx.scene.layout.Priority.ALWAYS);

        ButtonType okType = new ButtonType(I18n.t("createconnect.button.confirm", "确定"),
                ButtonBar.ButtonData.OK_DONE);
        String title = I18n.t("tablecompare.result.title", "数据比对结果");
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                title, content, 680, 520, AppState.getWindow(), okType);
        dialog.getStage().show();
    }
}
