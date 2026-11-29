package com.dbboys.ui.controller.tree;

import com.dbboys.app.AppState;
import com.dbboys.app.AppExecutor;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.ForeignKeyDdlSplitter;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.Connect;
import com.dbboys.model.Index;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.Schema;
import com.dbboys.model.Sql;
import com.dbboys.model.TreeData;
import com.dbboys.service.BackgroundSqlService;
import com.dbboys.service.migration.MigrationConnectInfo;
import com.dbboys.service.migration.IndexDdlConverter;
import com.dbboys.service.migration.SequenceDdlConverter;
import com.dbboys.service.migration.SqlModeDdlSupport;
import com.dbboys.service.migration.TableMigrationService;
import com.dbboys.service.migration.TypeMapper;
import com.dbboys.ui.component.CustomInlineCssTextArea;
import com.dbboys.ui.component.CustomUserTextField;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.ui.notification.NotificationUtil;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TreeItem;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 对象复制/粘贴：树菜单在单个对象节点上执行"复制"时记录源对象
 * （表/视图/索引/序列/同义词/触发器/函数/存储过程/包/类型/队列/作业）；
 * 在库（两层模型）/模式节点上"粘贴"时弹窗显示源/目标位置（连接名、库、模式）并编辑 DDL，确认后创建对象；
 * 源对象为表时弹窗编辑转换后的建表 DDL、可勾选后台迁移数据，其他对象按原 DDL 回放（禁用迁移数据及 WHERE 条件）；
 * 弹窗 DDL 中的源模式限定词自动对齐目标：有模式的库改为目标模式名，
 * 无模式限定词的库（informix/gbase8s/mysql）直接去掉限定词；
 * 在表节点上"粘贴"（仅源为表）时弹窗输入 WHERE 条件后，把源表数据后台追加到该表。
 * 数据复制复用 {@link TableMigrationService}（migrateDdl=false，目标表名走 targetTableNames 映射）。
 */
public final class TableCopyPasteHandler {

    private static final Logger LOG = LogManager.getLogger(TableCopyPasteHandler.class);

    // ---- 复制的对象记录 ----
    private static Connect sourceConnect;   // 副本，catalog/sessionCatalog 已定位到对象所在库/模式
    private static String sourceCatalog;    // MigrationObjectRef.catalog（按源平台 catalogModel 约定）
    private static String sourceSchema;     // MigrationObjectRef.schema（仅 DATABASE_SCHEMA 模型）
    private static String sourceName;
    private static String sourceOwner;      // 源对象属主（informix 等 DDL 里的属主限定词）
    private static CopyKind sourceKind;

    /** 可复制粘贴的对象类型（独立于 MigrationObjectRef.Kind：类型/队列/作业不参与迁移任务）。 */
    private enum CopyKind { TABLE, VIEW, SEQUENCE, SYNONYM, TRIGGER, FUNCTION, PROCEDURE, PACKAGE, INDEX, TYPE, QUEUE, JOB }

    private TableCopyPasteHandler() {
    }

    /** 记录复制的对象（树菜单在单个对象节点上执行复制时调用；不支持的节点类型保持原记录不变）。 */
    public static void recordCopy(TreeItem<TreeData> item) {
        CopyKind kind = kindOf(item.getValue());
        if (kind == null) {
            return;
        }
        Connect connect = TreeObjectCrudHandler.buildObjectConnect(item, false);
        if (connect == null) {
            return;
        }
        String[] catalogSchema = catalogSchemaOf(item, platform(connect));
        sourceConnect = connect;
        sourceCatalog = catalogSchema[0];
        sourceSchema = catalogSchema[1];
        sourceOwner = ownerOf(item.getValue());
        // SQL Server 等无会话级模式切换的方言：对象名直接带模式限定（testschema.t）
        sourceName = TreeNavigator.qualifyObjectNameForDdl(item, item.getValue().getName());
        sourceKind = kind;
    }

    /** 源对象属主（DDL 属主限定词重写用；触发器/作业等无属主概念的对象返回 null）。 */
    private static String ownerOf(TreeData treeData) {
        if (treeData instanceof com.dbboys.model.Table table) {
            return table.getTableOwner();
        }
        if (treeData instanceof com.dbboys.model.View view) {
            return view.getOwner();
        }
        if (treeData instanceof Index index) {
            return index.getIndexOwner();
        }
        if (treeData instanceof com.dbboys.model.Sequence sequence) {
            return sequence.getSeqOwner();
        }
        if (treeData instanceof com.dbboys.model.Synonym synonym) {
            return synonym.getSynOwner();
        }
        if (treeData instanceof com.dbboys.model.Function function) {
            return function.getOwner();
        }
        if (treeData instanceof com.dbboys.model.Procedure procedure) {
            return procedure.getOwner();
        }
        if (treeData instanceof com.dbboys.model.DBPackage dbPackage) {
            return dbPackage.getOwner();
        }
        if (treeData instanceof com.dbboys.model.Type type) {
            return type.getOwner();
        }
        if (treeData instanceof com.dbboys.model.Queue queue) {
            return queue.getOwner();
        }
        return null;
    }

    public static boolean hasCopied() {
        return sourceConnect != null && sourceName != null && !sourceName.isBlank();
    }

    /** 当前复制的源对象是否为表（表节点粘贴=追加数据，仅源为表时可用）。 */
    public static boolean isCopiedTable() {
        return hasCopied() && sourceKind == CopyKind.TABLE;
    }

    /** 树节点类型 → 可复制对象类型；不支持的类型返回 null（回收站对象、包内函数/过程等不记录）。 */
    private static CopyKind kindOf(TreeData treeData) {
        if (treeData instanceof com.dbboys.model.Table) {
            return CopyKind.TABLE;
        }
        if (treeData instanceof com.dbboys.model.View) {
            return CopyKind.VIEW;
        }
        if (treeData instanceof com.dbboys.model.Index) {
            return CopyKind.INDEX;
        }
        if (treeData instanceof com.dbboys.model.Sequence) {
            return CopyKind.SEQUENCE;
        }
        if (treeData instanceof com.dbboys.model.Synonym) {
            return CopyKind.SYNONYM;
        }
        if (treeData instanceof com.dbboys.model.Trigger) {
            return CopyKind.TRIGGER;
        }
        if (treeData instanceof com.dbboys.model.Function) {
            return CopyKind.FUNCTION;
        }
        if (treeData instanceof com.dbboys.model.Procedure) {
            return CopyKind.PROCEDURE;
        }
        if (treeData instanceof com.dbboys.model.DBPackage) {
            return CopyKind.PACKAGE;
        }
        if (treeData instanceof com.dbboys.model.Type) {
            return CopyKind.TYPE;
        }
        if (treeData instanceof com.dbboys.model.Queue) {
            return CopyKind.QUEUE;
        }
        if (treeData instanceof com.dbboys.model.SchedulerJob) {
            return CopyKind.JOB;
        }
        return null;
    }

    /** 库/模式节点上粘贴：弹窗显示源对象位置并编辑 DDL，确认后创建对象（表可勾选后台迁移数据）。 */
    public static void pasteToCatalogNode(TreeItem<TreeData> item) {
        if (!hasCopied()) {
            return;
        }
        Connect target = TreeObjectCrudHandler.buildObjectConnect(item, false);
        if (target == null) {
            return;
        }
        DatabasePlatform targetPlatform = platform(target);
        String[] cs = catalogSchemaOf(item, targetPlatform);
        // buildTargetSessionConnect 的语义：DATABASE→targetDatabase；SCHEMA→targetSchema；DATABASE_SCHEMA→两者
        String targetDatabase = targetPlatform.catalogModel() == DatabasePlatform.CatalogModel.SCHEMA ? null : cs[0];
        String targetSchema = switch (targetPlatform.catalogModel()) {
            case SCHEMA -> cs[0];
            case DATABASE_SCHEMA -> cs[1];
            default -> null;
        };
        Connect src = sourceConnect;
        String name = sourceName;
        CopyKind kind = sourceKind;
        showDdlDialog(item, src, target, targetDatabase, targetSchema, kind, name);
    }

    /** 表节点上粘贴（仅源为表）：弹窗输入 WHERE 条件后，把复制的表数据后台追加到该表。 */
    public static void pasteToTable(TreeItem<TreeData> item) {
        if (!isCopiedTable()) {
            return;
        }
        Connect target = TreeObjectCrudHandler.buildObjectConnect(item, false);
        if (target == null) {
            return;
        }
        DatabasePlatform targetPlatform = platform(target);
        String[] cs = catalogSchemaOf(item, targetPlatform);
        String targetDatabase = targetPlatform.catalogModel() == DatabasePlatform.CatalogModel.SCHEMA ? null : cs[0];
        String targetSchema = switch (targetPlatform.catalogModel()) {
            case SCHEMA -> cs[0];
            case DATABASE_SCHEMA -> cs[1];
            default -> null;
        };
        showDataMigrationDialog(item, sourceConnect, target, targetDatabase, targetSchema,
                sourceName, TreeNavigator.qualifyObjectNameForDdl(item, item.getValue().getName()));
    }

    // ------------------------------------------------------------------
    // DDL 弹窗
    // ------------------------------------------------------------------

    private static void showDdlDialog(TreeItem<TreeData> item, Connect src, Connect dst,
                                      String targetDatabase, String targetSchema,
                                      CopyKind kind, String name) {
        Connect targetSession = buildPasteTargetSessionConnect(
                dst, targetDatabase, targetSchema);
        boolean isTable = kind == CopyKind.TABLE;
        ImageView loadingIcon = IconFactory.imageView(IconPaths.LOADING_GIF, 12, 12, true);

        // 源对象位置：连接名 / catalog.schema.对象名（类型）
        Label sourceLabel = new Label(sourceLocationText());
        // 目标位置：连接名 / 库[.模式]
        Label targetLabel = new Label(targetLocationText(dst, targetDatabase, targetSchema));

        CheckBox migrateDataCheck = new CheckBox(I18n.t("tablecopy.dialog.migrate_data", "迁移数据"));
        // 仅源为表时可迁移数据；其他对象禁用迁移数据及 WHERE 条件
        migrateDataCheck.setSelected(isTable);
        migrateDataCheck.setDisable(!isTable);

        // WHERE 条件输入（可选，过滤迁移的数据）；目标表名从建表语句中提取
        CustomUserTextField whereField = new CustomUserTextField();
        whereField.setPrefWidth(360);
        whereField.setPromptText(I18n.t("tablecopy.dialog.where", "WHERE 条件（可选，例如 id > 100）"));
        whereField.disableProperty().bind(migrateDataCheck.selectedProperty().not());

        HBox optionsRow = new HBox(8, migrateDataCheck, whereField);
        HBox.setHgrow(whereField, Priority.ALWAYS);

        Label noteLabel = new Label(I18n.t("tablecopy.dialog.original_ddl", "源对象DDL（注释参考，不会执行）") + ":");
        Label deferredNote = new Label(I18n.t("tablecopy.dialog.fk_trigger_after_data",
                "外键和触发器将在数据迁移完成后创建；主键、唯一、CHECK 等其他约束随建表执行。"));
        deferredNote.setWrapText(true);

        CustomInlineCssTextArea sqlArea = new CustomInlineCssTextArea();
        sqlArea.setEditable(true); // 粘贴弹窗的 DDL 可编辑（该类默认只读）
        sqlArea.setPrefHeight(340);
        // 默认边框（跟随主题边框色），把 DDL 编辑区与对话框背景区分开
        sqlArea.setStyle("-fx-border-color: -color-border-default;");
        Label postDataLabel = new Label(I18n.t("tablecopy.dialog.post_data_block",
                "数据迁移后执行（外键/触发器）") + ":");
        CustomInlineCssTextArea postDataArea = new CustomInlineCssTextArea();
        postDataArea.setEditable(true);
        postDataArea.setPrefHeight(150);
        postDataArea.setStyle("-fx-border-color: -color-border-default;");
        VBox content = new VBox(8, sourceLabel, targetLabel, optionsRow,
                isTable ? deferredNote : new Label(), noteLabel, sqlArea);
        if (isTable) {
            content.getChildren().addAll(postDataLabel, postDataArea);
        }
        VBox.setVgrow(sqlArea, Priority.ALWAYS);
        VBox.setVgrow(postDataArea, Priority.ALWAYS);
        StackPane contentStack = new StackPane(content, loadingIcon);
        contentStack.setAlignment(Pos.CENTER);

        ButtonType okType = new ButtonType(I18n.t("createconnect.button.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(I18n.t("createconnect.button.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        String dialogTitle = isTable
                ? I18n.t("tablecopy.dialog.title", "粘贴表-建表DDL")
                : I18n.t("tablecopy.dialog.title_object", "粘贴%s-DDL").formatted(kindDisplayName(kind));
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                dialogTitle, contentStack, 860, 560, okType, cancelType);
        Button okButton = dialog.getButton(okType);
        okButton.setDisable(true);

        AppExecutor.runAsync(() -> {
            String sourceConnectionInfo = MigrationConnectInfo.dbTypeWithLiveSqlMode(
                    src, sourceCatalog, sourceSchema);
            String targetConnectionInfo = MigrationConnectInfo.dbTypeWithLiveSqlMode(
                    targetSession, targetDatabase, targetSchema);
            Platform.runLater(() -> {
                if (!dialog.getStage().isShowing()) {
                    return;
                }
                if (!sourceConnectionInfo.isBlank()) {
                    sourceLabel.setText(sourceLocationText() + " · " + sourceConnectionInfo);
                }
                if (!targetConnectionInfo.isBlank()) {
                    targetLabel.setText(targetLocationText(dst, targetDatabase, targetSchema)
                            + " · " + targetConnectionInfo);
                }
            });
        });

        // 源 DDL 注释参考块：确认执行时按前缀原样剔除（非表对象不能用整行注释剔除，过程体可能含 "--" 注释）
        final String[] commentedBlockHolder = new String[1];
        final String[] generatedTargetNameHolder = new String[1];

        AppExecutor.runAsync(() -> {
            String originalDdl;
            ConvertedDdl convertedDdl;
            String indexDdl = null;
            String pasteTargetType = targetMappingType(targetSession);
            boolean oracleCompatibilityMode = MigrationConnectInfo.isOracleCompatibilityMode(
                    targetSession, pasteTargetType);
            try {
                if (isTable) {
                    originalDdl = fetchOriginalDdl(src, name);
                    String targetName = resolveTargetTableName(targetSession, targetSchema, name);
                    convertedDdl = buildConvertedDdl(src, targetSession, name, targetName);
                    indexDdl = buildIndexDdl(
                            src, targetSession, name, targetName, convertedDdl.script());
                } else {
                    // 其他对象：按源端 DDL 原样回放，不做类型转换（不兼容由目标库执行时报错）；
                    // 源 DDL 同时作为注释参考块显示（与表一致）
                    originalDdl = fetchObjectDdl(src, kind, name);
                    if (kind == CopyKind.SEQUENCE && !MigrationConnectInfo.canReplayNativeObjectDdl(
                            src, targetSession, pasteTargetType,
                            MigrationConnectInfo.resolveSourceEffectiveType(
                                    src, sourceCatalog, sourceSchema))) {
                        String sourceSequenceDdl =
                                SqlModeDdlSupport.removeSetEnvironmentSqlMode(originalDdl);
                        convertedDdl = new ConvertedDdl(
                                MigrationConnectInfo.isOracleCompatibilityMode(
                                        targetSession, pasteTargetType)
                                        ? SequenceDdlConverter.convertForOracleCompatibility(
                                                sourceSequenceDdl, name)
                                        : SequenceDdlConverter.convert(
                                                sourceSequenceDdl, name, pasteTargetType,
                                                MigrationConnectInfo.usesOracleQuotedIdentifiers(
                                                        targetSession, pasteTargetType)),
                                List.of(), name);
                    } else {
                        convertedDdl = new ConvertedDdl(originalDdl, List.of(), name);
                    }
                }
                indexDdl = normalizePasteDdlForTarget(indexDdl, src, targetSession);
                convertedDdl = new ConvertedDdl(
                        normalizePasteDdlForTarget(convertedDdl.script(), src, targetSession),
                        convertedDdl.deferredStatements().stream()
                                .map(sql -> normalizePasteDdlForTarget(sql, src, targetSession))
                                .toList(),
                        convertedDdl.targetTableName());
                // 模式限定词对齐目标：有模式的库改为目标模式名；informix/gbase8s/mysql 等无模式库直接去掉限定
                List<String> rewrittenDeferred = new ArrayList<>();
                for (String deferredSql : convertedDdl.deferredStatements()) {
                    rewrittenDeferred.add(rewriteSchemaQualifiers(
                            deferredSql, targetSession, targetSchema));
                }
                convertedDdl = new ConvertedDdl(
                        rewriteSchemaQualifiers(
                                convertedDdl.script(), targetSession, targetSchema),
                        rewrittenDeferred,
                        convertedDdl.targetTableName());
                if (isTable) {
                    indexDdl = stripPasteSchemaQualifiers(
                            indexDdl, targetSession, targetDatabase, targetSchema);
                    convertedDdl = new ConvertedDdl(
                            stripPasteSchemaQualifiers(
                                    convertedDdl.script(), targetSession,
                                    targetDatabase, targetSchema),
                            convertedDdl.deferredStatements().stream()
                                    .map(sql -> stripPasteSchemaQualifiers(
                                            sql, targetSession, targetDatabase, targetSchema))
                                    .toList(),
                            convertedDdl.targetTableName());
                }
                if (oracleCompatibilityMode) {
                    indexDdl = normalizeOracleCompatibilityDdl(indexDdl);
                    convertedDdl = new ConvertedDdl(
                            normalizeOracleCompatibilityDdl(convertedDdl.script()),
                            convertedDdl.deferredStatements().stream()
                                    .map(TableCopyPasteHandler::normalizeOracleCompatibilityDdl)
                                    .toList(),
                            convertedDdl.targetTableName());
                }
            } catch (Exception e) {
                String msg = e.getMessage();
                LOG.error("加载对象DDL失败: {}", msg, e);
                Platform.runLater(() -> {
                    if (!dialog.getStage().isShowing()) {
                        return;
                    }
                    AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                            I18n.t("tablecopy.error.load_ddl_failed", "加载DDL失败：%s").formatted(msg));
                    dialog.getStage().close();
                });
                return;
            }
            String original = originalDdl;
            String converted = commentSqlModeLine(convertedDdl.script());
            String indexes = indexDdl;
            String postDataSql = String.join("\n", convertedDdl.deferredStatements());
            String generatedTargetName = parseCreateTableName(convertedDdl.script());
            if (generatedTargetName.isBlank()) {
                generatedTargetName = convertedDdl.targetTableName();
            }
            generatedTargetNameHolder[0] = generatedTargetName;
            String commentedBlock = commented(original) + "\n";
            commentedBlockHolder[0] = commentedBlock;
            Platform.runLater(() -> {
                if (!dialog.getStage().isShowing()) {
                    return;
                }
                sqlArea.replaceText(commentedBlock + converted
                        + (indexes == null || indexes.isBlank() ? "" : "\n" + indexes));
                if (isTable) {
                    postDataArea.replaceText(postDataSql);
                }
                loadingIcon.setVisible(false);
                loadingIcon.setManaged(false);
                okButton.setDisable(false);
            });
        });

        if (dialog.showAndWait() != okType) {
            return;
        }
        if (!isTable) {
            executeObjectDdl(item, targetSession, kind, name,
                    stripLeadingCommentedBlock(sqlArea.getText(), commentedBlockHolder[0]));
            return;
        }
        String ddlText = stripCommentLines(sqlArea.getText());
        if (isTable) {
            ddlText = stripPasteSchemaQualifiers(
                    ddlText, targetSession, targetDatabase, targetSchema);
        }
        // 目标表名从（可能被用户修改过的）建表语句中提取：保留模式限定，与实际执行的 DDL 一致
        String ddlTargetName = parseCreateTableName(ddlText);
        // 展示/树刷新用裸名
        String newName = lastSegment(ddlTargetName);
        boolean migrateData = migrateDataCheck.isSelected();
        String where = migrateData && whereField.getText() != null ? whereField.getText().trim() : "";
        if (newName.isEmpty()) {
            AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                    I18n.t("tablecopy.error.no_create_table", "未从建表语句中解析到目标表名"));
            return;
        }
        if (ddlText.isBlank()) {
            return;
        }
        String finalDdlText = rewriteIndexStatementsForTarget(ddlText, lastSegment(name), ddlTargetName);
        String generatedTargetName = generatedTargetNameHolder[0] == null
                ? ddlTargetName : generatedTargetNameHolder[0];
        String postDataSql = stripPasteSchemaQualifiers(
                postDataArea.getText(), targetSession, targetDatabase, targetSchema);
        List<String> finalDeferred = new ArrayList<>();
        for (String deferredSql : executableStatements(postDataSql)) {
            finalDeferred.add(retargetDeferredSql(
                    deferredSql, generatedTargetName, ddlTargetName));
        }
        AppExecutor.runAsync(() -> {
            try {
                executeDdl(targetSession, finalDdlText);
                if (!migrateData) {
                    executeDdl(targetSession, String.join("\n", finalDeferred));
                }
            } catch (Exception e) {
                // 建表失败：弹出错误信息（不用系统通知）
                String msg = e.getMessage();
                LOG.error("建表失败: {}", msg, e);
                Platform.runLater(() -> AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                        I18n.t("tablecopy.error.create_failed", "建表失败：%s").formatted(msg)));
                return;
            }
            Platform.runLater(() -> {
                if (migrateData) {
                    NotificationUtil.showMainNotification(
                            I18n.t("tablecopy.notice.created", "表\"%s\"已创建，开始后台迁移数据").formatted(newName));
                } else {
                    NotificationUtil.showMainNotification(
                            I18n.t("tablecopy.notice.created_no_migrate", "表\"%s\"已创建（未迁移数据）").formatted(newName));
                }
                refreshTableList(item, newName);
            });
            if (migrateData) {
                submitDataMigration(src, targetSession, targetDatabase, targetSchema, name, ddlTargetName,
                        where, item, finalDeferred);
            }
        });
    }

    /** 非表对象粘贴确认：剔除源 DDL 注释参考块后执行弹窗中的 DDL（其余注释行保留，存储过程/函数体可能含 "--" 注释），成功后刷新对应对象文件夹。 */
    private static void executeObjectDdl(TreeItem<TreeData> item, Connect dst,
                                         CopyKind kind, String name, String ddlText) {
        if (ddlText == null || ddlText.isBlank()) {
            return;
        }
        AppExecutor.runAsync(() -> {
            try {
                executeDdl(dst, ddlText);
            } catch (Exception e) {
                // 创建失败：弹出错误信息（不用系统通知）
                String msg = e.getMessage();
                LOG.error("创建对象失败: {}", msg, e);
                Platform.runLater(() -> AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                        I18n.t("tablecopy.error.create_object_failed", "创建对象失败：%s").formatted(msg)));
                return;
            }
            Platform.runLater(() -> {
                NotificationUtil.showMainNotification(
                        I18n.t("tablecopy.notice.object_created", "%s\"%s\"已创建")
                                .formatted(kindDisplayName(kind), name));
                refreshObjectFolder(item, folderKindOf(kind));
            });
        });
    }

    /** 表节点粘贴：弹窗选择是否迁移数据并输入 WHERE 条件。 */
    private static void showDataMigrationDialog(TreeItem<TreeData> item, Connect src, Connect dst,
                                                String targetDatabase, String targetSchema,
                                                String srcTable, String dstTable) {
        CheckBox migrateDataCheck = new CheckBox(I18n.t("tablecopy.dialog.migrate_data", "迁移数据"));
        migrateDataCheck.setSelected(true);
        migrateDataCheck.setDisable(true);

        CustomUserTextField whereField = new CustomUserTextField();
        whereField.setPrefWidth(360);
        whereField.setPromptText(I18n.t("tablecopy.dialog.where", "WHERE 条件（可选，例如 id > 100）"));
        whereField.disableProperty().bind(migrateDataCheck.selectedProperty().not());

        HBox optionsRow = new HBox(8, migrateDataCheck, whereField);
        HBox.setHgrow(whereField, Priority.ALWAYS);

        // 源对象位置：连接名 / catalog.schema.表名（表）
        Label sourceLabel = new Label(sourceLocationText());
        // 目标位置：连接名 / 库[.模式]
        Label targetLabel = new Label(targetLocationText(dst, targetDatabase, targetSchema));
        VBox content = new VBox(8, sourceLabel, targetLabel, optionsRow);

        ButtonType okType = new ButtonType(I18n.t("createconnect.button.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(I18n.t("createconnect.button.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("tablecopy.dialog.title_data", "粘贴表-迁移数据"), content, 520, 220, okType, cancelType);
        if (dialog.showAndWait() != okType) {
            return;
        }
        if (!migrateDataCheck.isSelected()) {
            NotificationUtil.showMainNotification(
                    I18n.t("tablecopy.notice.migrate_skipped", "未勾选迁移数据，跳过数据迁移"));
            return;
        }
        String where = whereField.getText() == null ? "" : whereField.getText().trim();
        submitDataMigration(src, dst, targetDatabase, targetSchema, srcTable, dstTable, where, item,
                List.of());
    }

    // ------------------------------------------------------------------
    // DDL 获取 / 转换 / 执行
    // ------------------------------------------------------------------

    /** 原表完整 DDL（与表右键导出一致，含索引/约束/触发器；连接会话已定位到表所在库/模式）。 */
    private static String fetchOriginalDdl(Connect src, String table) throws Exception {
        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(src)) {
            return PlatformResolvers.get().ddl(src).printTableWithDependencies(conn, table);
        }
    }

    /** 剔除弹窗内容前部的源 DDL 注释参考块（仅精确匹配前缀；用户改过注释块时不剔除，注释行由 SQL 解析器跳过）。 */
    private static String stripLeadingCommentedBlock(String text, String commentedBlock) {
        if (text != null && commentedBlock != null && !commentedBlock.isEmpty()
                && text.startsWith(commentedBlock)) {
            return text.substring(commentedBlock.length());
        }
        return text;
    }

    /** 非表对象源端 DDL（原样回放，不做类型转换；连接会话已定位到对象所在库/模式）。 */
    private static String fetchObjectDdl(Connect src, CopyKind kind, String name) throws Exception {
        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(src)) {
            DdlRepository ddl = PlatformResolvers.get().ddl(src);
            String ddlText = switch (kind) {
                case VIEW -> ddl.printView(conn, name);
                case SEQUENCE -> ddl.printSequence(conn, name);
                case SYNONYM -> ddl.printSynonym(conn, name);
                case TRIGGER -> ddl.printTrigger(conn, name);
                case FUNCTION -> ddl.printFunction(conn, name);
                case PROCEDURE -> ddl.printProcedure(conn, name);
                case PACKAGE -> ddl.printPackage(conn, name);
                case INDEX -> ddl.printIndex(conn, name);
                case TYPE -> ddl.printType(conn, name);
                case QUEUE -> ddl.printQueue(conn, name);
                case JOB -> ddl.printSchedulerJob(conn, name);
                default -> throw new IllegalArgumentException("unsupported copy kind: " + kind);
            };
            // 不支持导出该对象 DDL 的方言返回 "--" 占位（如 SQLite 的序列），按加载失败处理
            if (ddlText == null || ddlText.isBlank() || ddlText.trim().equals("--")) {
                throw new IllegalStateException(
                        I18n.t("tablecopy.error.ddl_unsupported", "该数据库不支持导出此对象的DDL"));
            }
            return ddlText;
        }
    }

    /** 建表脚本 + 数据完成后执行的外键/触发器。 */
    private record ConvertedDdl(String script, List<String> deferredStatements,
                                String targetTableName) {}

    /** DDL 转换基准：GBase 仅 mysql sqlmode 按 MySQL 处理，oracle sqlmode 忽略、按数据库类型转换。
     *  主键、唯一、CHECK 等约束随建表执行；外键和触发器在数据完成后执行。 */
    private static ConvertedDdl buildConvertedDdl(Connect src, Connect dst,
                                                  String srcTable, String dstTable) throws Exception {
        DatabasePlatform sourcePlatform = platform(src);
        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(src)) {
            String sourceType = sourceMappingType(src);
            String targetType = targetMappingType(dst);
            String sourceEffectiveType = MigrationConnectInfo.resolveSourceEffectiveType(src, conn);
            boolean oracleQuoteIdentifiers =
                    MigrationConnectInfo.usesOracleQuotedIdentifiers(dst, targetType);
            String sourceDbName = sourceSchema != null && !sourceSchema.isBlank()
                    ? sourceSchema : sourceCatalog;
            List<String> triggerStatements = fetchTableTriggerDdl(
                    conn, sourcePlatform, sourceDbName, srcTable);
            List<com.dbboys.model.ForeignKey> sourceForeignKeys;
            try {
                sourceForeignKeys = sourcePlatform.metadata().getTableForeignKeys(conn, srcTable);
            } catch (Exception e) {
                LOG.debug("获取外键约束失败: {}", e.getMessage(), e);
                sourceForeignKeys = List.of();
            }
            if (sourceType != null && targetType != null
                    && MigrationConnectInfo.canReplayNativeTableDdl(
                            src, dst, targetType, sourceEffectiveType)) {
                String baseDdl = sourcePlatform.ddl().printTableForMigration(conn, srcTable);
                if (baseDdl == null || baseDdl.isBlank() || baseDdl.trim().equals("--")) {
                    throw new IllegalStateException(
                            I18n.t("tablecopy.error.ddl_unsupported", "该数据库不支持导出此对象的DDL"));
                }
                if (!ForeignKeyDdlSplitter.supportsSeparatedForeignKeys(targetType)) {
                    return new ConvertedDdl(
                            baseDdl, prepareDeferredStatements(triggerStatements), dstTable);
                }
                ForeignKeyDdlSplitter.Parts parts = ForeignKeyDdlSplitter.split(baseDdl);
                List<String> deferred = new ArrayList<>(
                        executableStatements(parts.postDataSql()));
                java.util.Set<String> deferredForeignKeyNames = new java.util.HashSet<>();
                for (String statement : deferred) {
                    String name = extractForeignConstraintName(statement);
                    if (!name.isBlank()) {
                        deferredForeignKeyNames.add(normalizeDdlName(name));
                    }
                }
                for (com.dbboys.model.ForeignKey foreignKey : sourceForeignKeys) {
                    String name = normalizeDdlName(foreignKey.getName());
                    if (foreignKey.getName() == null || foreignKey.getName().isBlank()
                            || deferredForeignKeyNames.contains(name)) {
                        continue;
                    }
                    String foreignKeySql = TableMigrationService.buildAddForeignKeySql(
                            foreignKey, targetType, oracleQuoteIdentifiers);
                    deferred.add(retargetDdlTable(
                            foreignKeySql, foreignKey.getTableName(), dstTable));
                    deferredForeignKeyNames.add(name);
                }
                deferred.addAll(triggerStatements);
                return new ConvertedDdl(
                        parts.preDataSql(), prepareDeferredStatements(deferred), dstTable);
            }
            ArrayList<ColumnsInfo> columns = sourcePlatform.metadata().getColumns(conn, srcTable);
            List<String> primaryKeyColumns = sourcePlatform.metadata().getPrimaryKeyColumns(conn, srcTable);
            String tableComment = null;
            try {
                tableComment = sourcePlatform.metadata().getTableComment(conn, srcTable);
            } catch (Exception ignored) {
                LOG.debug("获取表注释失败: {}", ignored.getMessage(), ignored);
            }
            List<String> warnings = new ArrayList<>();
            String script = TypeMapper.buildCreateTableScript(
                    sourceType, targetType, dstTable, columns, primaryKeyColumns, tableComment,
                    warnings, null, null, "MYSQL".equalsIgnoreCase(targetType),
                    oracleQuoteIdentifiers);
            if (!warnings.isEmpty()) {
                // 类型回退说明作为注释行放在最前，确认执行时会被剔除
                StringBuilder sb = new StringBuilder();
                for (String warning : warnings) {
                    sb.append("-- ").append(warning).append('\n');
                }
                script = sb + script;
            }
            List<String> deferred = new ArrayList<>();
            for (com.dbboys.model.ForeignKey foreignKey : sourceForeignKeys) {
                String foreignKeySql = TableMigrationService.buildAddForeignKeySql(
                        foreignKey, targetType, oracleQuoteIdentifiers);
                deferred.add(retargetDdlTable(foreignKeySql,
                        foreignKey.getTableName(), dstTable));
            }
            deferred.addAll(triggerStatements);
            return new ConvertedDdl(
                    script, prepareDeferredStatements(deferred), dstTable);
        }
    }

    /**
     * 后置 SQL 统一移除会话 SQLMODE 设置，并保证每个外键/触发器语句以分号结尾。
     */
    private static List<String> prepareDeferredStatements(List<String> statements) {
        List<String> result = new ArrayList<>();
        if (statements == null) {
            return result;
        }
        for (String statement : statements) {
            String cleaned = removeSqlModeLines(statement);
            if (cleaned == null || cleaned.isBlank()) {
                continue;
            }
            result.add(terminateDeferredStatement(cleaned.trim()));
        }
        return result;
    }

    private static String terminateDeferredStatement(String statement) {
        if (statement.endsWith(";")) {
            return statement;
        }
        if (statement.endsWith("/")) {
            int slash = statement.lastIndexOf('/');
            String beforeSlash = statement.substring(0, slash).stripTrailing();
            return beforeSlash.endsWith(";")
                    ? statement
                    : beforeSlash + ";\n/";
        }
        return statement + ";";
    }

    private static String normalizeOracleCompatibilityDdl(String ddl) {
        return SqlModeDdlSupport.removeOracleDoubleQuotedIdentifiers(
                SqlModeDdlSupport.removeOracleEditionModifiers(ddl));
    }

    private static String normalizePasteDdlForTarget(String ddl, Connect src, Connect target) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        String normalized = SqlModeDdlSupport.removeSetEnvironmentSqlMode(ddl);
        if (SqlModeDdlSupport.shouldRemoveOracleEdition(
                src == null ? null : src.getDbtype(),
                target == null ? null : target.getDbtype())) {
            normalized = SqlModeDdlSupport.removeOracleEditionModifiers(normalized);
        }
        try {
            if (target != null && platform(target).ddlQualifiesTableWithSchema()) {
                return normalized;
            }
        } catch (Exception ignored) {
        }
        java.util.LinkedHashSet<String> owners = new java.util.LinkedHashSet<>();
        if (sourceOwner != null && !sourceOwner.isBlank()) {
            owners.add(sourceOwner);
        }
        if (src != null) {
            owners.add(src.getUsername());
        }
        try {
            if (src != null
                    && platform(src).catalogModel() == DatabasePlatform.CatalogModel.SCHEMA
                    && sourceCatalog != null && !sourceCatalog.isBlank()) {
                owners.add(sourceCatalog);
            }
        } catch (Exception ignored) {
        }
        return SqlModeDdlSupport.removeOwnerQualifiers(normalized, owners);
    }

    private static String extractForeignConstraintName(String statement) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
                "(?is)\\bADD\\s+CONSTRAINT\\s+"
                        + "(\"(?:[^\"]|\"\")*\"|`(?:[^`]|``)*`|\\[[^\\]]*\\]|\\S+)"
                        + "\\s+FOREIGN\\s+KEY\\b")
                .matcher(statement);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static String normalizeDdlName(String name) {
        return unquoteIdentifier(name).toLowerCase(java.util.Locale.ROOT);
    }

    private static List<String> fetchTableTriggerDdl(Connection conn,
                                                     DatabasePlatform sourcePlatform,
                                                     String databaseName,
                                                     String tableName) {
        List<String> result = new ArrayList<>();
        String tableBare = lastSegment(tableName);
        try {
            for (com.dbboys.model.Trigger trigger
                    : sourcePlatform.metadata().getTriggers(conn, databaseName)) {
                if (trigger == null || trigger.getName() == null || trigger.getName().isBlank()) {
                    continue;
                }
                String triggerTable = trigger.getTableName();
                if (triggerTable == null || triggerTable.isBlank()
                        || !lastSegment(triggerTable).equalsIgnoreCase(tableBare)) {
                    continue;
                }
                String triggerDdl = sourcePlatform.ddl().printTrigger(conn, trigger.getName());
                if (triggerDdl != null && !triggerDdl.isBlank() && !triggerDdl.trim().equals("--")) {
                    result.add(triggerDdl);
                }
            }
        } catch (Exception e) {
            LOG.debug("获取表触发器失败: {}", e.getMessage(), e);
        }
        return result;
    }

    private static List<String> executableStatements(String script) {
        List<String> statements = new ArrayList<>();
        for (SqlParserUtil.Segment segment : SqlParserUtil.split(script)) {
            String sql = segment.getText().trim();
            if (SqlParserUtil.isExecutableStatement(sql)) {
                statements.add(sql);
            }
        }
        return statements;
    }

    private static String retargetDeferredSql(String sql, String oldTable, String newTable) {
        String retargeted = retargetDdlTable(sql, oldTable, newTable);
        java.util.regex.Matcher onMatcher = java.util.regex.Pattern.compile(
                "(?i)\\bON\\s+").matcher(retargeted);
        while (onMatcher.find()) {
            int nameStart = onMatcher.end();
            int nameEnd = scanDdlIdentifierEnd(retargeted, nameStart);
            String actual = unquoteIdentifier(retargeted.substring(nameStart, nameEnd));
            if (actual.equalsIgnoreCase(unquoteIdentifier(oldTable))) {
                return retargeted.substring(0, nameStart) + newTable
                        + retargeted.substring(nameEnd);
            }
        }
        return retargeted;
    }

    private static String retargetDdlTable(String sql, String oldTable, String newTable) {
        if (sql == null || oldTable == null || newTable == null || oldTable.equals(newTable)) {
            return sql;
        }
        String prefix = "ALTER TABLE ";
        if (!sql.regionMatches(true, 0, prefix, 0, prefix.length())) {
            return sql;
        }
        int nameStart = prefix.length();
        int nameEnd = scanDdlIdentifierEnd(sql, nameStart);
        String actual = unquoteIdentifier(sql.substring(nameStart, nameEnd));
        if (!actual.equalsIgnoreCase(unquoteIdentifier(oldTable))) {
            return sql;
        }
        return sql.substring(0, nameStart) + newTable + sql.substring(nameEnd);
    }

    private static int scanDdlIdentifierEnd(String sql, int start) {
        int i = start;
        while (i < sql.length()) {
            char first = sql.charAt(i);
            if (first == '"' || first == '`') {
                i++;
                while (i < sql.length()) {
                    if (sql.charAt(i) == first) {
                        if (i + 1 < sql.length() && sql.charAt(i + 1) == first) {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
            } else if (first == '[') {
                int end = sql.indexOf(']', i + 1);
                i = end < 0 ? sql.length() : end + 1;
            } else {
                while (i < sql.length()
                        && !Character.isWhitespace(sql.charAt(i))
                        && sql.charAt(i) != '.') {
                    i++;
                }
            }
            if (i < sql.length() && sql.charAt(i) == '.') {
                i++;
                continue;
            }
            break;
        }
        return i;
    }

    private static String unquoteIdentifier(String identifier) {
        String value = identifier == null ? "" : identifier.trim();
        String[] parts = value.split("\\.", -1);
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.length() >= 2
                    && ((part.startsWith("\"") && part.endsWith("\""))
                    || (part.startsWith("`") && part.endsWith("`"))
                    || (part.startsWith("[") && part.endsWith("]")))) {
                part = part.substring(1, part.length() - 1);
            }
            parts[i] = part.replace("\"\"", "\"")
                    .replace("``", "`")
                    .replace("]]", "]");
        }
        return String.join(".", parts);
    }

    /** 按目标有效 SQLMODE 解析并执行；SQLMODE 不可用时回退目标库类型。 */
    private static void executeDdl(Connect dst, String ddlText) throws Exception {
        SqlParser parser = targetPasteParser(dst);
        try (Connection conn = new ConnectionServiceImpl().createConnection(dst);
             Statement stmt = conn.createStatement()) {
            switchPasteSchema(conn, dst);
            Sql currentSql = new Sql();
            for (SqlParserUtil.Segment segment : SqlParserUtil.split(ddlText)) {
                String remainingChunk = segment.getText();
                while (remainingChunk != null && !remainingChunk.isBlank()) {
                    currentSql = parser.modifySql(currentSql, remainingChunk);
                    if (!currentSql.getSqlEnd()) {
                        break;
                    }
                    String statement = currentSql.getSqlstr();
                    if (SqlParserUtil.isExecutableStatement(statement)) {
                        executeStatement(stmt, statement);
                    }
                    remainingChunk = currentSql.getSqlRemainder();
                    currentSql = new Sql();
                }
            }
            if (SqlParserUtil.isExecutableStatement(currentSql.getSqlstr())) {
                executeStatement(stmt, currentSql.getSqlstr());
            }
        }
    }

    /**
     * 粘贴 SQL 的语法解析以目标 SQLMODE 优先，其次目标库类型。
     * 例如 Kingbase Oracle 模式使用 Oracle 解析规则，不影响实际连接仍由 Kingbase 驱动执行。
     */
    private static SqlParser targetPasteParser(Connect dst) {
        String syntaxType = targetMappingType(dst);
        if (syntaxType != null && !syntaxType.isBlank()) {
            return SqlParserSelector.resolve(resolver(), dst, syntaxType);
        }
        return SqlParserSelector.resolve(resolver(), dst, null);
    }

    /**
     * 粘贴执行不做方言 sessionInit，只切换到目标 schema。
     * GBase 8s/MySQL 的目标库已在连接 URL 中定位，无需额外切换。
     */
    private static void switchPasteSchema(Connection conn, Connect dst) {
        String schema = dst == null ? null : dst.getSessionCatalog();
        if (schema == null || schema.isBlank()) {
            return;
        }
        DatabasePlatform targetPlatform = platform(dst);
        if (targetPlatform.ddlQualifiesTableWithSchema()) {
            // SQL Server 无法切换当前 schema，DDL 中保留目标模式。
            return;
        }
        try {
            conn.setSchema(schema);
            return;
        } catch (Exception ignored) {
        }
        String dbtype = dst.getDbtype() == null ? "" : dst.getDbtype().toUpperCase(java.util.Locale.ROOT);
        String quoted = "\"" + schema.replace("\"", "\"\"") + "\"";
        String sql = switch (dbtype) {
            case "ORACLE", "DAMENG" -> "ALTER SESSION SET CURRENT_SCHEMA = " + quoted;
            case "POSTGRESQL", "OPENGAUSS", "KINGBASE", "GBASE 8C" ->
                    "SET search_path TO " + quoted;
            case "DB2" -> "SET CURRENT SCHEMA " + quoted;
            default -> null;
        };
        if (sql != null) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute(sql);
            } catch (Exception ignored) {
            }
        }
    }

    /** 执行单条 DDL：去掉末尾分号（Oracle 等驱动拒绝语句尾的分号；BEGIN/DECLARE 块保留）。 */
    private static void executeStatement(Statement stmt, String statement) throws Exception {
        String execSql = statement == null ? "" : statement.trim();
        String upper = execSql.toUpperCase(java.util.Locale.ROOT);
        if (!(upper.startsWith("BEGIN") || upper.startsWith("DECLARE")) && execSql.endsWith(";")) {
            execSql = execSql.substring(0, execSql.length() - 1).trim();
        }
        if (!execSql.isEmpty()) {
            stmt.execute(execSql);
        }
    }

    /**
     * 从建表语句文本提取目标表名：第一个 CREATE TABLE 后的名字，去引号/反引号/方括号，
     * 保留模式限定（迁移插入目标必须与实际执行的 DDL 一致）。裸名用 {@link #lastSegment} 取。
     */
    private static String parseCreateTableName(String ddlText) {
        if (ddlText == null) {
            return "";
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)\\bCREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?([\"'`\\[\\]\\w.]+)")
                .matcher(ddlText);
        if (!m.find()) {
            return "";
        }
        return m.group(1).replaceAll("[\"'`\\[\\]]", "");
    }

    /** 限定名的最后一段（去模式/库前缀）；无点时原样返回。 */
    private static String lastSegment(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }

    /**
     * 生成建表 DDL 的目标表名：目标是 SQL Server 等无会话级模式切换的库时，
     * 带上粘贴位置的目标模式限定；其他目标库去掉源端可能带的模式前缀，只留裸名。
     */
    private static String resolveTargetTableName(Connect dst, String targetSchema, String srcName) {
        String bare = lastSegment(srcName == null ? "" : srcName.trim());
        try {
            if (bare.isEmpty() || !platform(dst).ddlQualifiesTableWithSchema()
                    || targetSchema == null || targetSchema.isBlank()) {
                return bare;
            }
            return targetSchema.trim() + "." + bare;
        } catch (Exception e) {
            return bare;
        }
    }

    /** 粘贴执行会话：按目标节点显式设置数据库/模式，配合无模式限定 DDL 执行。 */
    private static Connect buildPasteTargetSessionConnect(Connect target,
                                                          String targetDatabase,
                                                          String targetSchema) {
        Connect sessionConnect = new Connect(target);
        DatabasePlatform platform = platform(target);
        switch (platform.catalogModel()) {
            case DATABASE -> {
                if (targetDatabase != null && !targetDatabase.isBlank()) {
                    platform.connection().setSessionCatalog(sessionConnect, targetDatabase);
                }
            }
            case SCHEMA -> {
                if (targetSchema != null && !targetSchema.isBlank()) {
                    platform.connection().setSessionCatalog(sessionConnect, targetSchema);
                }
            }
            case DATABASE_SCHEMA -> {
                if (targetDatabase != null && !targetDatabase.isBlank()) {
                    sessionConnect.setCatalog(targetDatabase);
                }
                if (targetSchema != null && !targetSchema.isBlank()) {
                    sessionConnect.setSessionCatalog(targetSchema);
                }
            }
        }
        return sessionConnect;
    }

    // ------------------------------------------------------------------
    // 数据迁移
    // ------------------------------------------------------------------

    /** 提交后台数据迁移：只迁数据（表结构由调用方保证），源表名→目标表名走 targetTableNames 映射。 */
    private static void submitDataMigration(Connect src, Connect dst,
                                            String targetDatabase, String targetSchema,
                                            String srcTable, String dstTable, String where,
                                            TreeItem<TreeData> treeItem,
                                            List<String> deferredStatements) {
        // where 条件过滤源表数据（可带或不带 WHERE 关键字，由迁移引擎归一化）
        MigrationObjectRef ref = new MigrationObjectRef(sourceCatalog, sourceSchema,
                MigrationObjectRef.Kind.TABLE, srcTable, where);
        TableMigrationService.MigrationRequest request = new TableMigrationService.MigrationRequest(
                src, dst, targetDatabase, targetSchema, List.of(ref),
                false, true, false, false, 1, 1, Map.of(),
                Map.of(srcTable, dstTable));
        var task = new TableMigrationService().createTask(request, null);
        task.setOnSucceeded(e -> {
            TableMigrationService.MigrationSummary summary = task.getValue();
            if (summary == null) {
                return;
            }
            if (summary.cancelled()) {
                NotificationUtil.showMainNotification(I18n.t("migration.log.cancelled", "迁移已取消"));
                return;
            }
            // 条目级失败（插入报错等）不抛异常而是收进结果集：必须检查并弹出错误信息
            List<TableMigrationService.ItemResult> failed = summary.results().stream()
                    .filter(r -> r.status() == TableMigrationService.ItemStatus.FAILED)
                    .toList();
            if (!failed.isEmpty()) {
                TableMigrationService.ItemResult r = failed.get(0);
                String detail = r.message() + (r.errorSql() == null ? "" : "\n" + r.errorSql());
                LOG.error("表数据迁移失败: {}", detail);
                AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                        I18n.t("tablecopy.error.paste_failed", "表数据迁移失败：%s").formatted(detail));
                return;
            }
            long rows = summary.results().isEmpty() ? 0 : summary.results().get(0).rowsCopied();
            // 数据全部写入后才创建外键和触发器。
            AppExecutor.runAsync(() -> {
                try {
                    if (deferredStatements != null && !deferredStatements.isEmpty()) {
                        executeDdl(dst, String.join("\n", deferredStatements));
                    }
                } catch (Exception ex) {
                    LOG.error("表数据迁移后创建外键/触发器失败", ex);
                    Platform.runLater(() -> AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                            I18n.t("tablecopy.error.deferred_ddl_failed",
                                    "表数据迁移完成，但外键或触发器创建失败：%s")
                                    .formatted(ex.getMessage())));
                    return;
                }
                String schemaName = treeItem == null
                        ? targetSchema : TreeNavigator.getCurrentDatabase(treeItem).getName();
                String doneMessage = I18n.t("tablecopy.notice.paste_done", "表数据迁移完成：%s（%d 行）")
                        .formatted(dstTable, rows);
                Platform.runLater(() -> {
                    NotificationUtil.showMainNotification(doneMessage);
                    TreeViewUtil.tableService.updateStatisticsForTable(
                            dst, dstTable, platform(dst), schemaName,
                            () -> refreshTableAfterMigration(treeItem, lastSegment(dstTable)));
                });
            });
        });
        task.setOnFailed(e -> {
            Throwable ex = task.getException();
            LOG.error("表数据迁移任务失败", ex);
            NotificationUtil.showMainNotification(
                    I18n.t("tablecopy.error.paste_failed", "表数据迁移失败：%s")
                            .formatted(ex == null ? "" : ex.getMessage()));
        });
        BackgroundSqlService.backSqlExecutor.submit(task);
    }

    /** 统计更新完成后选中目标表，并复用右键刷新的刷新逻辑，不整体刷新表列表。 */
    private static void refreshTableAfterMigration(TreeItem<TreeData> treeItem, String tableName) {
        TreeItem<TreeData> tableItem = findTableItem(treeItem, tableName);
        if (tableItem == null) {
            return;
        }
        AppState.getDatabaseMetaTreeView().getSelectionModel().select(tableItem);
        if (TreeViewUtil.refreshItem == null) {
            // 与右键刷新一致的兜底逻辑
            tableItem.getValue().setRunning(true);
            TreeViewUtil.tableService.refreshTableMeta(
                    TreeNavigator.getMetaConnect(tableItem),
                    TreeNavigator.getCurrentDatabase(tableItem),
                    tableName,
                    tableItem::setValue,
                    () -> tableItem.getValue().setRunning(false));
            return;
        }
        TreeViewUtil.refreshItem.fire();
    }

    private static TreeItem<TreeData> findTableItem(TreeItem<TreeData> node, String tableName) {
        if (node == null || tableName == null || tableName.isBlank()) {
            return null;
        }
        if (node.getValue() instanceof com.dbboys.model.Table table
                && tableName.equalsIgnoreCase(table.getName())) {
            return node;
        }
        TreeItem<TreeData> catalogItem = node;
        while (catalogItem != null && !(catalogItem.getValue() instanceof CatalogNode)) {
            catalogItem = catalogItem.getParent();
        }
        if (catalogItem == null) {
            return null;
        }
        for (TreeItem<TreeData> child : catalogItem.getChildren()) {
            if (child.getValue() instanceof com.dbboys.ui.treemodel.ObjectFolder
                    && TreeDataLoader.getObjectFolderKind(child) == TreeDataLoader.ObjectFolderKind.TABLES) {
                for (TreeItem<TreeData> tableItem : child.getChildren()) {
                    if (tableItem.getValue() instanceof com.dbboys.model.Table table
                            && tableName.equalsIgnoreCase(table.getName())) {
                        return tableItem;
                    }
                }
            }
        }
        return null;
    }

    /** 生成源表索引 DDL，供建表弹窗编辑并在建表时一并执行；跳过主键支撑索引（已在建表 DDL 内联创建）。
     *  改名粘贴时索引名改为 <目标表名>_<原索引名> 避免同模式冲突。 */
    private static String buildIndexDdl(Connect src, Connect dst, String srcTable, String dstTable,
                                        String convertedDdl) {
        String targetType = targetMappingType(dst);
        boolean oracleQuoteIdentifiers =
                MigrationConnectInfo.usesOracleQuotedIdentifiers(dst, targetType);
        String dbName = sourceSchema != null && !sourceSchema.isBlank() ? sourceSchema : sourceCatalog;
        List<Index> indexes;
        List<String> pkColumns;
        String sourceEffectiveType;
        DatabasePlatform sourcePlatform = platform(src);
        try (Connection conn = new ConnectionServiceImpl().getConnectionWithSessionInit(src)) {
            sourceEffectiveType = MigrationConnectInfo.resolveSourceEffectiveType(src, conn);
            indexes = sourcePlatform.metadata().getIndexes(conn, dbName);
            pkColumns = sourcePlatform.metadata().getPrimaryKeyColumns(conn, srcTable);
        } catch (Exception e) {
            LOG.error("索引DDL生成失败: {}", e.getMessage(), e);
            return "-- " + I18n.t("tablecopy.error.index_generate_failed", "索引DDL生成失败：%s")
                    .formatted(e.getMessage()) + "\n";
        }
        boolean nativeDdl = MigrationConnectInfo.canReplayNativeTableDdl(
                src, dst, targetType, sourceEffectiveType);
        if (convertedDdl != null && tableDdlAlreadyHasIndexes(convertedDdl, targetType, nativeDdl)) {
            return "";
        }
        if (indexes == null || indexes.isEmpty()) {
            return "";
        }
        // srcTable 可能带模式限定（testschema.t），索引元数据中的表名是裸名，按最后一段匹配
        String srcTableBare = srcTable != null && srcTable.contains(".")
                ? srcTable.substring(srcTable.lastIndexOf('.') + 1) : srcTable;
        StringBuilder sb = new StringBuilder();
        for (Index index : indexes) {
            if (index == null) {
                continue;
            }
            String idxTable = index.getTableName() != null && !index.getTableName().isBlank()
                    ? index.getTableName() : index.getTabname();
            if (idxTable == null || !idxTable.equalsIgnoreCase(srcTableBare)) {
                continue; // 只处理源表的索引
            }
            String indexName = index.getName();
            String columns = index.getCols() != null && !index.getCols().isBlank()
                    ? index.getCols()
                    : (index.getIndexCols() == null ? "" : index.getIndexCols());
            if (indexName == null || indexName.isBlank() || columns.isBlank()) {
                continue;
            }
            if ("PRIMARY".equalsIgnoreCase(indexName)
                    || sameColumns(columns, pkColumns)) {
                continue; // 主键及其支撑唯一索引已在建表 DDL 中内联创建
            }
            // 源/目标裸名一致不算改名；改名时索引用目标裸名做前缀（索引名不能带模式点）
            String dstTableBare = lastSegment(dstTable);
            String targetIndexName = srcTableBare.equalsIgnoreCase(dstTableBare)
                    ? indexName
                    : dstTableBare + "_" + indexName;
            sb.append(IndexDdlConverter.convert(
                            index, targetIndexName, dstTable, columns, targetType,
                            oracleQuoteIdentifiers))
                    .append('\n');
        }
        return sb.toString();
    }

    /** 粘贴转换的源端类型只取源连接的数据库类型，不使用源表 SQLMODE。 */
    private static String sourceMappingType(Connect src) {
        return MigrationConnectInfo.sourceMappingType(src);
    }

    /** 粘贴目标方言：显式或探测到的 SQLMODE 优先，否则使用目标连接数据库类型。 */
    private static String targetMappingType(Connect dst) {
        return MigrationConnectInfo.resolveTargetMappingType(
                dst, dst.getCatalog(), dst.getSessionCatalog());
    }

    /** 用户在弹窗中改名建表语句时，同步修正生成索引语句里的目标表名/索引名。
     *  oldTable/newTable 均为裸名可能不同；newTable 可带模式限定（与实际执行的 DDL 一致）。 */
    private static String rewriteIndexStatementsForTarget(String ddlText, String oldTable, String newTable) {
        String newBare = lastSegment(newTable);
        if (ddlText == null || ddlText.isBlank()
                || oldTable == null || newTable == null || oldTable.equalsIgnoreCase(newBare)) {
            return ddlText;
        }
        StringBuilder sb = new StringBuilder();
        for (String line : ddlText.split("\n", -1)) {
            String upper = line.toUpperCase(java.util.Locale.ROOT);
            if (upper.contains("CREATE") && upper.contains("INDEX")) {
                line = line.replaceAll("(?i)\\bON\\s+(?:[\"'`\\[\\]\\w.]+\\.)?[\"'`\\[\\]]*"
                                + java.util.regex.Pattern.quote(oldTable) + "[\"'`\\[\\]]*\\b",
                        " ON " + java.util.regex.Matcher.quoteReplacement(newTable));
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("(?i)^\\s*CREATE\\s+(?:UNIQUE\\s+|CLUSTER\\s+|CLUSTERED\\s+|NONCLUSTERED\\s+)*INDEX\\s+([^\\s(]+)")
                        .matcher(line);
                if (m.find()) {
                    String indexName = m.group(1);
                    String bare = indexName.replaceAll("[\"'`\\[\\]]", "");
                    // 索引名不能带模式点，改名前缀用目标裸名
                    if (!bare.regionMatches(true, 0, newBare + "_", 0, newBare.length() + 1)) {
                        line = line.substring(0, m.start(1)) + newBare + "_" + indexName
                                + line.substring(m.end(1));
                    }
                }
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** 建表 DDL 已含索引定义时不再追加索引语句（例如 MySQL 的 SHOW CREATE TABLE、Informix 系 printTable）。 */
    private static boolean tableDdlAlreadyHasIndexes(String ddl, String dbType, boolean nativeDdl) {
        if (ddl == null || ddl.isBlank()) {
            return false;
        }
        if (java.util.regex.Pattern.compile("(?is)\\bCREATE\\s+(?:UNIQUE\\s+|CLUSTER\\s+)?INDEX\\b")
                    .matcher(ddl).find()) {
            return true;
        }
        return nativeDdl && "MYSQL".equalsIgnoreCase(dbType)
                && java.util.regex.Pattern.compile("(?is)\\b(?:KEY|INDEX)\\b").matcher(ddl).find();
    }

    /** 索引列与主键列是否为同一组（大小写/顺序/引号不敏感）：是则说明该唯一索引是主键支撑索引。 */
    private static boolean sameColumns(String indexColumns, List<String> pkColumns) {
        if (pkColumns == null || pkColumns.isEmpty()) {
            return false;
        }
        String[] idxCols = indexColumns.split(",");
        if (idxCols.length != pkColumns.size()) {
            return false;
        }
        java.util.Set<String> idxSet = new java.util.HashSet<>();
        for (String c : idxCols) {
            idxSet.add(c.trim().replaceAll("[\"'`\\[\\]]", "").toLowerCase(java.util.Locale.ROOT));
        }
        for (String pk : pkColumns) {
            if (!idxSet.contains(pk == null ? "" : pk.trim().toLowerCase(java.util.Locale.ROOT))) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    /** 源对象位置展示：连接名 / catalog.schema.对象名（类型）。 */
    private static String sourceLocationText() {
        StringBuilder path = new StringBuilder();
        if (sourceCatalog != null) {
            path.append(sourceCatalog);
        }
        // sourceName 已带模式限定（如 testschema.t）时不再重复拼接模式名
        if (sourceSchema != null && (sourceName == null || !sourceName.contains("."))) {
            if (path.length() > 0) {
                path.append('.');
            }
            path.append(sourceSchema);
        }
        if (path.length() > 0) {
            path.append('.');
        }
        path.append(sourceName);
        String connName = sourceConnect == null || sourceConnect.getName() == null ? "" : sourceConnect.getName();
        return I18n.t("tablecopy.dialog.source", "源对象：%s")
                .formatted(connName + " / " + path + "（" + kindDisplayName(sourceKind) + "）");
    }

    /** 目标位置展示：连接名 / 库[.模式]。 */
    private static String targetLocationText(Connect dst, String targetDatabase, String targetSchema) {
        StringBuilder path = new StringBuilder();
        if (targetDatabase != null && !targetDatabase.isBlank()) {
            path.append(targetDatabase);
        }
        if (targetSchema != null && !targetSchema.isBlank()) {
            if (path.length() > 0) {
                path.append('.');
            }
            path.append(targetSchema);
        }
        String connName = dst == null || dst.getName() == null ? "" : dst.getName();
        return I18n.t("tablecopy.dialog.target", "目标位置：%s")
                .formatted(connName + " / " + path);
    }

    /**
     * 把 DDL 里的源模式限定词对齐到粘贴目标：
     * 目标是有模式的库（oracle/dameng/db2/sqlserver/postgresql）时改为目标模式名；
     * 目标是无模式限定词的库（informix/gbase8s/mysql）时直接去掉限定词。
     * 限定词候选：源模式名（含 SCHEMA 模型的 catalog、限定名首段）与源对象属主。
     */
    private static String rewriteSchemaQualifiers(String ddl, Connect dst, String targetSchema) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        boolean strip;
        try {
            strip = platform(dst).catalogModel() == DatabasePlatform.CatalogModel.DATABASE;
        } catch (Exception e) {
            return ddl;
        }
        String replacement = targetSchema == null || targetSchema.isBlank() ? null : targetSchema.trim();
        if (!strip && replacement == null) {
            return ddl;
        }
        String result = ddl;
        for (String qualifier : sourceQualifierCandidates()) {
            result = rewriteQualifier(result, qualifier, strip ? null : replacement);
        }
        return result;
    }

    /**
     * 表粘贴统一去掉源库、源模式、目标库、目标模式限定词，依赖目标会话当前位置执行。
     * 只匹配已知限定词，避免误删普通表达式中的点号。
     */
    private static String stripPasteSchemaQualifiers(String ddl,
                                                     Connect dst,
                                                     String targetDatabase,
                                                     String targetSchema) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        java.util.LinkedHashSet<String> candidates =
                new java.util.LinkedHashSet<>(sourceQualifierCandidates());
        if (targetDatabase != null && !targetDatabase.isBlank()) {
            candidates.add(targetDatabase.trim());
        }
        boolean stripTargetSchema = true;
        try {
            // SQL Server 没有会话级 schema 切换，非默认模式必须保留目标模式限定。
            stripTargetSchema = !platform(dst).ddlQualifiesTableWithSchema();
        } catch (Exception ignored) {
        }
        if (stripTargetSchema && targetSchema != null && !targetSchema.isBlank()) {
            candidates.add(targetSchema.trim());
        }
        String result = ddl;
        for (String qualifier : candidates.stream()
                .filter(s -> s != null && !s.isBlank())
                .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                .toList()) {
            result = rewriteQualifier(result, qualifier, null);
        }
        return result;
    }

    /** 源端可能出现的限定词候选：源模式、SCHEMA 模型的 catalog（即模式名）、限定名首段、对象属主。 */
    private static java.util.Set<String> sourceQualifierCandidates() {
        java.util.Set<String> candidates = new java.util.LinkedHashSet<>();
        if (sourceSchema != null && !sourceSchema.isBlank()) {
            candidates.add(sourceSchema.trim());
        }
        try {
            if (sourceConnect != null
                    && platform(sourceConnect).catalogModel() == DatabasePlatform.CatalogModel.SCHEMA
                    && sourceCatalog != null && !sourceCatalog.isBlank()) {
                candidates.add(sourceCatalog.trim());
            }
        } catch (Exception ignored) {
        }
        if (sourceName != null && sourceName.contains(".")) {
            String qualifier = sourceName.substring(0, sourceName.indexOf('.')).trim();
            if (!qualifier.isEmpty()) {
                candidates.add(qualifier);
            }
        }
        if (sourceOwner != null && !sourceOwner.isBlank()) {
            candidates.add(sourceOwner.trim());
        }
        return candidates;
    }

    /**
     * 替换/剥离 DDL 中的限定词（大小写不敏感，保留原引号风格，替换时大小写跟随源文本）。
     * replacement 为 null 时剥离 {@code qualifier.} 前缀。
     */
    private static String rewriteQualifier(String ddl, String qualifier, String replacement) {
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                "(?i)(?<![\\w$#\"'`\\[])([\"'`\\[]?)(" + java.util.regex.Pattern.quote(qualifier)
                        + ")([\"'`\\]]?)\\.");
        java.util.regex.Matcher matcher = pattern.matcher(ddl);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String text = replacement == null
                    ? ""
                    : matcher.group(1) + adjustCase(matcher.group(2), replacement) + matcher.group(3) + ".";
            matcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(text));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /** 大小写跟随源文本：源全大写则目标大写、源全小写则目标小写，否则原样。 */
    private static String adjustCase(String matched, String target) {
        boolean hasUpper = false;
        boolean hasLower = false;
        for (int i = 0; i < matched.length(); i++) {
            char c = matched.charAt(i);
            hasUpper |= Character.isUpperCase(c);
            hasLower |= Character.isLowerCase(c);
        }
        if (hasUpper && !hasLower) {
            return target.toUpperCase(java.util.Locale.ROOT);
        }
        if (hasLower && !hasUpper) {
            return target.toLowerCase(java.util.Locale.ROOT);
        }
        return target;
    }

    /** 对象类型展示名（弹窗标题/源位置/通知用）。 */
    private static String kindDisplayName(CopyKind kind) {
        if (kind == null) {
            return "";
        }
        return switch (kind) {
            case TABLE -> I18n.t("tablecopy.kind.table", "表");
            case VIEW -> I18n.t("tablecopy.kind.view", "视图");
            case SEQUENCE -> I18n.t("tablecopy.kind.sequence", "序列");
            case SYNONYM -> I18n.t("tablecopy.kind.synonym", "同义词");
            case TRIGGER -> I18n.t("tablecopy.kind.trigger", "触发器");
            case FUNCTION -> I18n.t("tablecopy.kind.function", "函数");
            case PROCEDURE -> I18n.t("tablecopy.kind.procedure", "存储过程");
            case PACKAGE -> I18n.t("tablecopy.kind.package", "包");
            case INDEX -> I18n.t("tablecopy.kind.index", "索引");
            case TYPE -> I18n.t("tablecopy.kind.type", "类型");
            case QUEUE -> I18n.t("tablecopy.kind.queue", "队列");
            case JOB -> I18n.t("tablecopy.kind.job", "作业");
        };
    }

    /** 对象类型 → 树上的对象文件夹类型（粘贴成功后刷新用）。 */
    private static TreeDataLoader.ObjectFolderKind folderKindOf(CopyKind kind) {
        return switch (kind) {
            case VIEW -> TreeDataLoader.ObjectFolderKind.VIEWS;
            case SEQUENCE -> TreeDataLoader.ObjectFolderKind.SEQUENCES;
            case SYNONYM -> TreeDataLoader.ObjectFolderKind.SYNONYMS;
            case TRIGGER -> TreeDataLoader.ObjectFolderKind.TRIGGERS;
            case FUNCTION -> TreeDataLoader.ObjectFolderKind.FUNCTIONS;
            case PROCEDURE -> TreeDataLoader.ObjectFolderKind.PROCEDURES;
            case PACKAGE -> TreeDataLoader.ObjectFolderKind.PACKAGES;
            case INDEX -> TreeDataLoader.ObjectFolderKind.INDEXES;
            case TYPE -> TreeDataLoader.ObjectFolderKind.TYPES;
            case QUEUE -> TreeDataLoader.ObjectFolderKind.QUEUES;
            case JOB -> TreeDataLoader.ObjectFolderKind.JOBS;
            default -> TreeDataLoader.ObjectFolderKind.TABLES;
        };
    }

    private static DatabasePlatform platform(Connect connect) {
        return resolver().requirePlatform(connect);
    }

    private static DatabasePlatformResolver resolver() {
        return PlatformResolvers.get();
    }

    /** [catalog, schema]：DATABASE→[库名,null]；SCHEMA→[模式名,null]；DATABASE_SCHEMA→[库名,模式名]。 */
    private static String[] catalogSchemaOf(TreeItem<TreeData> item, DatabasePlatform platform) {
        CatalogNode node = TreeNavigator.getCurrentDatabase(item);
        String name = node == null ? null : node.getName();
        String parentDb = node instanceof Schema schema ? schema.getParentDb() : null;
        return switch (platform.catalogModel()) {
            case DATABASE, SCHEMA -> new String[]{name, null};
            case DATABASE_SCHEMA -> parentDb != null && !parentDb.isBlank()
                    ? new String[]{parentDb, name}
                    : new String[]{name, null};
        };
    }

    /** 刷新目标库/模式下指定类型的对象文件夹（不折叠目标节点本身；文件夹未加载时不动，展开时会新加载）。 */
    private static void refreshObjectFolder(TreeItem<TreeData> node, TreeDataLoader.ObjectFolderKind kind) {
        TreeItem<TreeData> catalogItem = node;
        while (catalogItem != null && !(catalogItem.getValue() instanceof CatalogNode)) {
            catalogItem = catalogItem.getParent();
        }
        if (catalogItem == null) {
            return;
        }
        for (TreeItem<TreeData> child : catalogItem.getChildren()) {
            if (child.getValue() instanceof com.dbboys.ui.treemodel.ObjectFolder
                    && TreeDataLoader.getObjectFolderKind(child) == kind) {
                child.getChildren().clear();
                child.setExpanded(false);
                child.setExpanded(true);
                return;
            }
        }
    }

    /** 刷新目标库/模式下的"表"文件夹（不折叠目标节点本身；表文件夹未加载时不动，展开时会新加载），并等待选中新表。 */
    private static void refreshTableList(TreeItem<TreeData> node, String selectTableName) {
        TreeItem<TreeData> catalogItem = node;
        while (catalogItem != null && !(catalogItem.getValue() instanceof CatalogNode)) {
            catalogItem = catalogItem.getParent();
        }
        if (catalogItem == null) {
            return;
        }
        for (TreeItem<TreeData> child : catalogItem.getChildren()) {
            if (child.getValue() instanceof com.dbboys.ui.treemodel.ObjectFolder
                    && TreeDataLoader.getObjectFolderKind(child) == TreeDataLoader.ObjectFolderKind.TABLES) {
                child.getChildren().clear();
                child.setExpanded(false);
                child.setExpanded(true);
                if (selectTableName != null && !selectTableName.isBlank()) {
                    waitAndSelectCreatedTableNode(catalogItem, selectTableName);
                }
                return;
            }
        }
    }

    /** 等待"表"文件夹异步加载完成后，在树中选中刚粘贴创建的表。 */
    private static void waitAndSelectCreatedTableNode(TreeItem<TreeData> catalogItem, String tableName) {
        TreeItem<TreeData> tableFolder = findTableFolder(catalogItem);
        if (tableFolder == null) {
            return;
        }
        final int[] retries = {100};
        final ListChangeListener<TreeItem<TreeData>>[] listenerRef = new ListChangeListener[1];
        final Runnable[] trySelectRef = new Runnable[1];
        trySelectRef[0] = () -> {
            TreeItem<TreeData> found = findTableItem(catalogItem, tableName);
            if (found != null) {
                if (listenerRef[0] != null) {
                    tableFolder.getChildren().removeListener(listenerRef[0]);
                }
                AppState.getDatabaseMetaTreeView().getSelectionModel().clearSelection();
                AppState.getDatabaseMetaTreeView().getSelectionModel().select(found);
                return;
            }
            if (retries[0]-- > 0) {
                javafx.animation.PauseTransition delay =
                        new javafx.animation.PauseTransition(javafx.util.Duration.millis(100));
                delay.setOnFinished(e -> trySelectRef[0].run());
                delay.play();
            } else if (listenerRef[0] != null) {
                tableFolder.getChildren().removeListener(listenerRef[0]);
            }
        };
        listenerRef[0] = change -> Platform.runLater(trySelectRef[0]);
        tableFolder.getChildren().addListener(listenerRef[0]);
        Platform.runLater(trySelectRef[0]);
    }

    private static TreeItem<TreeData> findTableFolder(TreeItem<TreeData> catalogItem) {
        for (TreeItem<TreeData> child : catalogItem.getChildren()) {
            if (child.getValue() instanceof com.dbboys.ui.treemodel.ObjectFolder
                    && TreeDataLoader.getObjectFolderKind(child) == TreeDataLoader.ObjectFolderKind.TABLES) {
                return child;
            }
        }
        return null;
    }

    /** 每行加 "-- " 前缀，把原 DDL 变成注释参考块。 */
    private static String commented(String ddl) {
        StringBuilder sb = new StringBuilder();
        for (String line : (ddl == null ? "" : ddl).split("\n", -1)) {
            sb.append("-- ").append(line).append('\n');
        }
        return sb.toString();
    }

    /** 把 SET ENVIRONMENT SQLMODE 'xxx'; 这类会话设置行注释掉，避免执行时切换目标会话模式。 */
    private static String commentSqlModeLine(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        String[] lines = ddl.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (line.trim().matches("(?i)SET\\s+ENVIRONMENT\\s+SQLMODE\\s+.*")) {
                sb.append("-- ").append(line);
            } else {
                sb.append(line);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /** 从后置 DDL 中直接删除 SET ENVIRONMENT SQLMODE 行，触发器也不应切换目标会话模式。 */
    private static String removeSqlModeLines(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        java.util.regex.Pattern sqlModePrefix = java.util.regex.Pattern.compile(
                "(?i)^\\s*SET\\s+ENVIRONMENT\\s+SQLMODE\\b");
        StringBuilder sb = new StringBuilder();
        for (String line : ddl.split("\n", -1)) {
            java.util.regex.Matcher matcher = sqlModePrefix.matcher(line);
            if (!matcher.find()) {
                sb.append(line).append('\n');
                continue;
            }
            int semicolon = line.indexOf(';', matcher.end());
            if (semicolon >= 0 && semicolon + 1 < line.length()) {
                String remainder = line.substring(semicolon + 1).trim();
                if (!remainder.isEmpty()) {
                    sb.append(remainder).append('\n');
                }
            }
        }
        return sb.toString().trim();
    }

    /** 剔除注释行（弹窗确认后只执行非注释内容）。 */
    private static String stripCommentLines(String text) {
        StringBuilder sb = new StringBuilder();
        for (String line : (text == null ? "" : text).split("\n", -1)) {
            if (!line.trim().startsWith("--")) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }
}
