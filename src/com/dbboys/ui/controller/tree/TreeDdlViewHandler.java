package com.dbboys.ui.controller.tree;

import com.dbboys.app.AppErrorHandler;
import com.dbboys.core.MetaObjectService;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.*;
import com.dbboys.ui.treemodel.*;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.dialog.ExportProgressSupport;
import com.dbboys.ui.icon.IconFactory;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Supplier;


public class TreeDdlViewHandler {

    /** 模型类型 → 对应元数据服务；新对象类型在此注册即可被"查看 DDL"菜单支持。 */
    private static final Map<Class<?>, Supplier<MetaObjectService>> DDL_SERVICES = Map.ofEntries(
            Map.entry(Table.class, () -> TreeViewUtil.tableService),
            Map.entry(Index.class, () -> TreeViewUtil.indexService),
            Map.entry(View.class, () -> TreeViewUtil.viewService),
            Map.entry(Trigger.class, () -> TreeViewUtil.triggerService),
            Map.entry(Sequence.class, () -> TreeViewUtil.sequenceService),
            Map.entry(Type.class, () -> TreeViewUtil.objectTypeService),
            Map.entry(Queue.class, () -> TreeViewUtil.queueService),
            Map.entry(SchedulerJob.class, () -> TreeViewUtil.schedulerJobService),
            Map.entry(RecycleBinObject.class, () -> TreeViewUtil.recycleBinService),
            Map.entry(Synonym.class, () -> TreeViewUtil.synonymService),
            Map.entry(Function.class, () -> TreeViewUtil.functionService),
            Map.entry(Procedure.class, () -> TreeViewUtil.procedureService),
            Map.entry(DBPackage.class, () -> TreeViewUtil.packageService));

    /** 取单个对象 DDL：包函数/过程从宿主包 DDL 中截取，其余走注册表对应的服务。 */
    private static String fetchObjectDdl(TreeItem<TreeData> item, TreeData data,
                                         Connect connect, CatalogNode database) throws Exception {
        if (data instanceof PackageFunction || data instanceof PackageProcedure) {
            return TreeViewUtil.packageService.getChildrenDDL(
                    connect, ((DBPackage) item.getParent().getValue()).getDDL(), data.getName());
        }
        Supplier<MetaObjectService> supplier = DDL_SERVICES.get(data.getClass());
        MetaObjectService service = supplier == null ? null : supplier.get();
        return service == null ? "" : service.getDDL(connect, database, data.getName());
    }

    public static void handleDdlAction(TreeView<TreeData> treeView, BiConsumer<TreeData, String> onSuccess) {
        ObservableList<TreeItem<TreeData>> selectedItems = treeView.getSelectionModel().getSelectedItems();
        if (selectedItems == null || selectedItems.isEmpty()) {
            return;
        }

        List<TreeItem<TreeData>> items = new ArrayList<>(selectedItems);
        TreeItem<TreeData> firstItem = items.get(0);
        if (firstItem == null || firstItem.getValue() == null) {
            return;
        }
        TreeData firstData = firstItem.getValue();
        boolean multi = items.size() > 1;
        int totalItems = items.size();
        AtomicReference<Future<?>> ddlFuture = new AtomicReference<>();

        Task<String> ddlTask = new Task<>() {
            @Override
            protected String call() throws Exception {
                String loadingMessage = I18n.t("metadata.menu.ddl.loading.message", "正在导出DDL...");
                String loadingProgressPattern = I18n.t("metadata.menu.ddl.loading.progress", "正在导出DDL... (%d/%d)");
                StringBuilder sb = new StringBuilder();
                if (isCancelled() || Thread.currentThread().isInterrupted()) {
                    return null;
                }
                updateProgress(multi ? 0 : -1, multi ? totalItems : 1);
                updateMessage(multi ? loadingProgressPattern.formatted(0, totalItems) : loadingMessage);
                int processed = 0;
                if (isCancelled() || Thread.currentThread().isInterrupted()) {
                    return null;
                }
                for (TreeItem<TreeData> item : items) {
                    if (isCancelled() || Thread.currentThread().isInterrupted()) {
                        return null;
                    }
                    if (item == null || item.getValue() == null) {
                        continue;
                    }
                    TreeData data = item.getValue();
                    if (data.isRunning()) {
                        continue;
                    }
                    data.setRunning(true);
                    updateMessage(multi ? loadingProgressPattern.formatted(processed + 1, totalItems) : loadingMessage);
                    Connect connectParam = TreeNavigator.getMetaConnect(item);
                    CatalogNode database = TreeNavigator.getCurrentDatabase(item);
                    String ddlText = fetchObjectDdl(item, data, connectParam, database);

                    if (isCancelled() || Thread.currentThread().isInterrupted()) {
                        data.setRunning(false);
                        return null;
                    }
                    if (!multi) {
                        data.setRunning(false);
                        updateProgress(1, 1);
                        return ddlText;
                    }
                    if (ddlText != null && !ddlText.isEmpty()) {
                        sb.append("-- ").append(data.getName()).append(System.lineSeparator());
                        sb.append(ddlText).append(System.lineSeparator()).append(System.lineSeparator());
                    }
                    processed++;
                    updateProgress(processed, totalItems);
                    data.setRunning(false);
                }
                return sb.toString();
            }
        };

        AlertUtil.ContentDialog loadingDialog = createDdlLoadingDialog(ddlTask, () -> {
            ddlTask.cancel(false);
            Future<?> future = ddlFuture.get();
            if (future != null) {
                future.cancel(false);
            }
        });
        ddlTask.setOnSucceeded(event1 -> {
            closeDdlLoadingDialog(loadingDialog);
            items.forEach(it -> {
                if (it != null && it.getValue() != null) {
                    it.getValue().setRunning(false);
                }
            });
            String ddlText = ddlTask.getValue();
            onSuccess.accept(firstData, ddlText == null ? "" : ddlText);
        });
        AppErrorHandler.bindTask(ddlTask, () -> {
            closeDdlLoadingDialog(loadingDialog);
            items.forEach(it -> {
                if (it != null && it.getValue() != null) {
                    it.getValue().setRunning(false);
                }
            });
        });

        loadingDialog.getStage().show();
        ddlFuture.set(TreeNavigator.getMetaConnect(firstItem).executeSqlTask(ddlTask));
    }

    public static void handleDatabaseDdlAction(TreeView<TreeData> treeView, BiConsumer<TreeData, String> onSuccess) {
        TreeItem<TreeData> selectedItem = treeView.getSelectionModel().getSelectedItem();
        if (selectedItem == null || !(selectedItem.getValue() instanceof CatalogNode database)) {
            return;
        }

        Connect connect = TreeNavigator.getMetaConnect(selectedItem);
        AtomicReference<Future<?>> ddlFuture = new AtomicReference<>();

        Task<String> ddlTask = new Task<>() {
            @Override
            protected String call() throws Exception {
                String countingMessage = I18n.t("metadata.menu.ddl.loading.counting", "正在统计导出对象...");
                String loadingMessage = I18n.t("metadata.menu.ddl.loading.message", "正在导出DDL...");
                String loadingProgressPattern = I18n.t("metadata.menu.ddl.loading.progress", "正在导出DDL... (%d/%d)");
                if (isCancelled() || Thread.currentThread().isInterrupted()) {
                    return null;
                }
                updateProgress(-1, 1);
                updateMessage(countingMessage);
                return TreeViewUtil.databaseService.exportDatabaseDdl(connect, database,
                        ExportProgressSupport.bind(
                                () -> isCancelled() || Thread.currentThread().isInterrupted(),
                                (completed, total) -> updateProgress(completed, total),
                                this::updateMessage,
                                loadingProgressPattern, loadingMessage));
            }
        };

        AlertUtil.ContentDialog loadingDialog = createDdlLoadingDialog(ddlTask, () -> {
            ddlTask.cancel(false);
            Future<?> future = ddlFuture.get();
            if (future != null) {
                future.cancel(false);
            }
        });
        ddlTask.setOnSucceeded(event1 -> {
            closeDdlLoadingDialog(loadingDialog);
            onSuccess.accept(database, ddlTask.getValue() == null ? "" : ddlTask.getValue());
        });
        AppErrorHandler.bindTask(ddlTask, () -> closeDdlLoadingDialog(loadingDialog));

        loadingDialog.getStage().show();
        ddlFuture.set(connect.executeSqlTask(ddlTask));
    }

    private static AlertUtil.ContentDialog createDdlLoadingDialog(Task<?> ddlTask, Runnable cancelAction) {
        ButtonType cancelButtonType = new ButtonType(I18n.t("common.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);

        Label messageLabel = new Label(I18n.t("metadata.menu.ddl.loading.message", "正在导出DDL..."));
        messageLabel.setWrapText(true);
        messageLabel.getStyleClass().add("alert-message-label");
        ddlTask.messageProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null && !newVal.isBlank()) {
                messageLabel.setText(newVal);
            }
        });

        ProgressBar progressBar = new ProgressBar(ProgressIndicator.INDETERMINATE_PROGRESS);
        progressBar.progressProperty().bind(ddlTask.progressProperty());
        progressBar.setPrefWidth(280);
        progressBar.setMaxWidth(Double.MAX_VALUE);

        ImageView loadingIcon = IconFactory.loadingImageView(0.8);
        HBox header = new HBox(10, loadingIcon, messageLabel);
        header.setAlignment(Pos.CENTER_LEFT);

        VBox content = new VBox(14, header, progressBar);
        content.setAlignment(Pos.CENTER_LEFT);
        content.setPrefWidth(280);

        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("metadata.menu.ddl.loading.title", "导出DDL"),
                content,
                360,
                150,
                cancelButtonType
        );
        Button cancelButton = dialog.getButton(cancelButtonType);
        if (cancelButton != null) {
            cancelButton.setOnAction(event -> {
                if (cancelAction != null) {
                    cancelAction.run();
                } else {
                    ddlTask.cancel(true);
                }
            });
        }
        dialog.getFrame().closeButton.setVisible(false);
        dialog.getFrame().closeButton.setManaged(false);
        dialog.getStage().setOnCloseRequest(event -> event.consume());
        return dialog;
    }

    private static void closeDdlLoadingDialog(AlertUtil.ContentDialog dialog) {
        if (dialog == null) {
            return;
        }
        if (dialog.getStage().isShowing()) {
            dialog.getStage().close();
        }
    }
}
