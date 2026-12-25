package com.dbboys.ui.controller.tree;

import com.dbboys.core.PlatformCapability;
import com.dbboys.app.AppState;
import com.dbboys.app.AppExecutor;
import com.dbboys.core.ConnectionServiceImpl;
import com.dbboys.core.DatabasePlatform;
import com.dbboys.core.DatabasePlatformResolver;
import com.dbboys.core.DdlRepository;
import com.dbboys.core.PlatformResolvers;
import com.dbboys.core.SqlParser;
import com.dbboys.core.SqlParserSelector;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.Connect;
import com.dbboys.model.Index;
import com.dbboys.model.MigrationObjectRef;
import com.dbboys.model.Schema;
import com.dbboys.model.Sql;
import com.dbboys.model.TreeData;
import com.dbboys.service.BackgroundSqlService;
import com.dbboys.service.ddl.DdlNormalizer;
import com.dbboys.service.ddl.DdlTextSupport;
import com.dbboys.service.ddl.ObjectDdlService;
import com.dbboys.service.ddl.TableDdlConverter;
import com.dbboys.service.ddl.TableDdlConverter.ConvertedDdl;
import com.dbboys.service.migration.MigrationConnectInfo;
import com.dbboys.service.migration.MigrationConnections;
import com.dbboys.service.migration.IndexDdlConverter;
import com.dbboys.service.migration.SequenceDdlConverter;
import com.dbboys.service.migration.SqlModeDdlSupport;
import com.dbboys.service.migration.TableMigrationService;
import com.dbboys.service.migration.ViewSynonymDdlConverter;
import com.dbboys.ui.component.CustomInlineCssTextArea;
import com.dbboys.ui.component.CustomUserTextField;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.icon.DatabaseConnectionIcons;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.util.ReadOnlyGuard;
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
 * 源对象为表时弹窗编辑转换后的建表 DDL、可勾选后台迁移数据；视图/序列/同义词跨库时按目标方言转换
 * （序列到真实 MySQL 原样保留），其他对象按原 DDL 回放（禁用迁移数据及 WHERE 条件）；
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
        if (ReadOnlyGuard.showBlockedAlertIfReadOnly(target)) {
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
        if (ReadOnlyGuard.showBlockedAlertIfReadOnly(target)) {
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
        HBox sourceRow = connectionInfoRow(src, sourceLabel);
        HBox targetRow = connectionInfoRow(dst, targetLabel);

        CheckBox migrateDataCheck = new CheckBox(I18n.t("tablecopy.dialog.migrate_data", "迁移数据"));
        // 仅源为表时可迁移数据；其他对象禁用迁移数据及 WHERE 条件
        migrateDataCheck.setSelected(isTable);
        migrateDataCheck.setDisable(!isTable);

        // WHERE 条件输入（可选，过滤迁移的数据）；目标表名从建表语句中提取
        CustomUserTextField whereField = new CustomUserTextField();
        whereField.setPrefWidth(360);
        whereField.setPromptText(I18n.t("tablecopy.dialog.where", "WHERE 条件（可选，例如 id > 100）"));
        whereField.disableProperty().bind(migrateDataCheck.selectedProperty().not());

        // 写入线程数：默认 1，仅允许数字，确认时解析（非法输入回退 1，上限 32）
        javafx.scene.control.TextField writeThreadsField = new javafx.scene.control.TextField("1");
        writeThreadsField.setPrefWidth(60);
        writeThreadsField.setTextFormatter(new javafx.scene.control.TextFormatter<>(change ->
                change.getControlNewText().matches("\\d{0,2}") ? change : null));
        writeThreadsField.disableProperty().bind(migrateDataCheck.selectedProperty().not());

        CheckBox maskDataCheck = new CheckBox(I18n.t("tablecopy.dialog.mask_data", "脱敏"));
        maskDataCheck.setSelected(false);
        maskDataCheck.disableProperty().bind(migrateDataCheck.selectedProperty().not());
        HBox optionsRow = new HBox(8, migrateDataCheck, whereField, maskDataCheck,
                new Label(I18n.t("tablecopy.dialog.write_threads", "数据写入线程数(1-32)")),
                writeThreadsField);
        optionsRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(whereField, Priority.ALWAYS);

        Label noteLabel = new Label(I18n.t("tablecopy.dialog.original_ddl", "源对象DDL（注释参考，不会执行）") + ":");
        Label deferredNote = new Label(I18n.t("tablecopy.dialog.fk_trigger_after_data",
                "索引、外键和触发器将在数据迁移完成后创建；主键、唯一、CHECK 等其他约束随建表执行。"));
        deferredNote.setWrapText(true);

        CustomInlineCssTextArea sqlArea = new CustomInlineCssTextArea();
        sqlArea.setEditable(true); // 粘贴弹窗的 DDL 可编辑（该类默认只读）
        sqlArea.setPrefHeight(340);
        // 默认边框（跟随主题边框色），把 DDL 编辑区与对话框背景区分开
        sqlArea.setStyle("-fx-border-color: -color-border-default;");
        Label postDataLabel = new Label(I18n.t("tablecopy.dialog.post_data_block",
                "数据迁移后执行（索引/外键/触发器）") + ":");
        CustomInlineCssTextArea postDataArea = new CustomInlineCssTextArea();
        postDataArea.setEditable(true);
        postDataArea.setPrefHeight(150);
        postDataArea.setStyle("-fx-border-color: -color-border-default;");
        VBox content = new VBox(8, sourceRow, targetRow, optionsRow,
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
            // 源端与目标端同口径：显示当前列表里连接的 sqlmode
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
            // 三个阶段（原DDL/转换/索引）共享同一个源连接：省去重复建连，字典查询也能吃到同一会话的预热
            try (Connection sourceConn = MigrationConnections.createSource(src)) {
                if (isTable) {
                    originalDdl = fetchOriginalDdl(sourceConn, src, name);
                    String targetName = resolveTargetTableName(targetSession, targetSchema, name);
                    convertedDdl = buildConvertedDdl(sourceConn, src, targetSession, name, targetName);
                    indexDdl = buildIndexDdl(
                            sourceConn, src, targetSession, name, targetName, convertedDdl.script());
                } else {
                    // 视图/序列/同义词跨库时重建目标 DDL；其余对象仍按源端 DDL 回放。
                    // 源 DDL 同时作为注释参考块显示（与表一致）。
                    originalDdl = fetchObjectDdl(sourceConn, src, kind, name);
                    String sourceEffectiveType = MigrationConnectInfo.resolveSourceEffectiveType(
                            src, sourceCatalog, sourceSchema);
                    boolean replayNative = MigrationConnectInfo.canReplayNativeObjectDdl(
                            src, targetSession, pasteTargetType, sourceEffectiveType);
                    if (kind == CopyKind.VIEW && !replayNative) {
                        convertedDdl = new ConvertedDdl(
                                ViewSynonymDdlConverter.convertView(
                                        originalDdl, name, sourceEffectiveType,
                                        pasteTargetType, targetSchema,
                                        MigrationConnectInfo.usesOracleQuotedIdentifiers(
                                                targetSession, pasteTargetType),
                                        src == null ? null : src.getDbtype(),
                                        targetSession == null ? null
                                                : targetSession.getDbtype()),
                                List.of(), name);
                    } else if (kind == CopyKind.SYNONYM && !replayNative) {
                        convertedDdl = new ConvertedDdl(
                                ViewSynonymDdlConverter.convertSynonym(
                                        originalDdl, name, sourceEffectiveType,
                                        targetSession.getDbtype() == null
                                                || targetSession.getDbtype().isBlank()
                                                ? pasteTargetType : targetSession.getDbtype(),
                                        pasteTargetType, targetSchema,
                                        MigrationConnectInfo.usesOracleQuotedIdentifiers(
                                                targetSession, pasteTargetType)),
                                List.of(), name);
                    } else if (kind == CopyKind.SEQUENCE && !replayNative) {
                        String sourceSequenceDdl =
                                SqlModeDdlSupport.removeSetEnvironmentSqlMode(originalDdl);
                        convertedDdl = new ConvertedDdl(
                                MigrationConnectInfo.isOracleCompatibilityMode(
                                        targetSession, pasteTargetType)
                                        ? SequenceDdlConverter.convertForOracleCompatibility(
                                                sourceSequenceDdl, name, targetSchema)
                                        : SequenceDdlConverter.convert(
                                                sourceSequenceDdl, name,
                                                targetSession.getDbtype() == null
                                                        || targetSession.getDbtype().isBlank()
                                                        ? pasteTargetType : targetSession.getDbtype(),
                                                targetSchema,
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
                    indexDdl = DdlNormalizer.normalizeOracleCompatibility(indexDdl);
                    convertedDdl = new ConvertedDdl(
                            DdlNormalizer.normalizeOracleCompatibility(convertedDdl.script()),
                            convertedDdl.deferredStatements().stream()
                                    .map(DdlNormalizer::normalizeOracleCompatibility)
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
            // 索引与外键/触发器一样放到数据迁移后执行（索引构建规则不变，只调整执行时机）
            String postDataSql = (indexes == null || indexes.isBlank() ? "" : indexes + "\n")
                    + String.join("\n", convertedDdl.deferredStatements());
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
                sqlArea.replaceText(commentedBlock + converted);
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
        String finalDdlText = ddlText;
        String generatedTargetName = generatedTargetNameHolder[0] == null
                ? ddlTargetName : generatedTargetNameHolder[0];
        String postDataSql = stripPasteSchemaQualifiers(
                postDataArea.getText(), targetSession, targetDatabase, targetSchema);
        // 索引在 post-data 区块中：改名后的索引名前缀和 ON 目标表在这里统一重写
        String finalPostData = rewriteIndexStatementsForTarget(postDataSql, lastSegment(name), ddlTargetName);
        List<String> finalDeferred = new ArrayList<>();
        for (String deferredSql : TableDdlConverter.executableStatements(finalPostData)) {
            finalDeferred.add(TableDdlConverter.retargetDeferredSql(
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
                        where, item, finalDeferred, parseWriteThreads(writeThreadsField.getText()),
                        migrateData && maskDataCheck.isSelected());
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
        whereField.setPrefWidth(230);
        whereField.setPromptText(I18n.t("tablecopy.dialog.where", "WHERE 条件（可选，例如 id > 100）"));
        whereField.disableProperty().bind(migrateDataCheck.selectedProperty().not());

        // 写入线程数：默认 1，仅允许数字，确认时解析（非法输入回退 1，上限 32）
        javafx.scene.control.TextField writeThreadsField = new javafx.scene.control.TextField("1");
        writeThreadsField.setPrefWidth(60);
        writeThreadsField.setTextFormatter(new javafx.scene.control.TextFormatter<>(change ->
                change.getControlNewText().matches("\\d{0,2}") ? change : null));
        writeThreadsField.disableProperty().bind(migrateDataCheck.selectedProperty().not());

        CheckBox maskDataCheck = new CheckBox(I18n.t("tablecopy.dialog.mask_data", "脱敏"));
        maskDataCheck.setSelected(false);
        maskDataCheck.disableProperty().bind(migrateDataCheck.selectedProperty().not());
        HBox optionsRow = new HBox(8, migrateDataCheck, whereField, maskDataCheck,
                new Label(I18n.t("tablecopy.dialog.write_threads_brief", "写入线程数(1-32)")),
                writeThreadsField);
        optionsRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(whereField, Priority.ALWAYS);

        // 源对象位置：连接名 / catalog.schema.表名（表）
        Label sourceLabel = new Label(sourceLocationText());
        // 目标位置：连接名 / 库[.模式]
        Label targetLabel = new Label(targetLocationText(dst, targetDatabase, targetSchema));
        HBox sourceRow = connectionInfoRow(src, sourceLabel);
        HBox targetRow = connectionInfoRow(dst, targetLabel);
        VBox content = new VBox(8, sourceRow, targetRow, optionsRow);

        ButtonType okType = new ButtonType(I18n.t("createconnect.button.confirm", "确认"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(I18n.t("createconnect.button.cancel", "取消"), ButtonBar.ButtonData.CANCEL_CLOSE);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("tablecopy.dialog.title_data", "粘贴表-迁移数据"), content, 572, 220, okType, cancelType);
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
                List.of(), parseWriteThreads(writeThreadsField.getText()), maskDataCheck.isSelected());
    }

    // ------------------------------------------------------------------
    // DDL 获取 / 转换 / 执行
    // ------------------------------------------------------------------

    /** 原表完整 DDL（与表右键导出一致，含索引/约束/触发器；连接会话已定位到表所在库/模式）。 */
    private static String fetchOriginalDdl(Connection conn, Connect src, String table) throws Exception {
        return PlatformResolvers.get().ddl(src).printTableWithDependencies(conn, table);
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
    private static String fetchObjectDdl(Connection conn, Connect src, CopyKind kind, String name) throws Exception {
        DdlRepository ddl = PlatformResolvers.get().ddl(src);
        try {
            return ObjectDdlService.requireDdl(conn, ddl, objectKindOf(kind), name);
        } catch (ObjectDdlService.DdlUnsupportedException e) {
            throw new IllegalStateException(
                    I18n.t("tablecopy.error.ddl_unsupported", "该数据库不支持导出此对象的DDL"));
        }
    }

    /** 复制类型 → 统一 DDL 分发类型；TABLE 不走这里（表有转换管线），INDEX 仅原样回放。 */
    private static ObjectDdlService.ObjectKind objectKindOf(CopyKind kind) {
        return switch (kind) {
            case VIEW -> ObjectDdlService.ObjectKind.VIEW;
            case SEQUENCE -> ObjectDdlService.ObjectKind.SEQUENCE;
            case SYNONYM -> ObjectDdlService.ObjectKind.SYNONYM;
            case TRIGGER -> ObjectDdlService.ObjectKind.TRIGGER;
            case FUNCTION -> ObjectDdlService.ObjectKind.FUNCTION;
            case PROCEDURE -> ObjectDdlService.ObjectKind.PROCEDURE;
            case PACKAGE -> ObjectDdlService.ObjectKind.PACKAGE;
            case INDEX -> ObjectDdlService.ObjectKind.INDEX;
            case TYPE -> ObjectDdlService.ObjectKind.TYPE;
            case QUEUE -> ObjectDdlService.ObjectKind.QUEUE;
            case JOB -> ObjectDdlService.ObjectKind.SCHEDULER_JOB;
            default -> throw new IllegalArgumentException("unsupported copy kind: " + kind);
        };
    }

    /** DDL 转换基准：GBase 仅 mysql sqlmode 按 MySQL 处理，oracle sqlmode 忽略、按数据库类型转换。
     *  主键、唯一、CHECK 等约束随建表执行；外键和触发器在数据完成后执行。 */
    private static ConvertedDdl buildConvertedDdl(Connection conn, Connect src, Connect dst,
                                                  String srcTable, String dstTable) throws Exception {
        DatabasePlatform sourcePlatform = platform(src);
        String sourceType = sourceMappingType(src);
        String targetType = targetMappingType(dst);
        String sourceEffectiveType = MigrationConnectInfo.resolveSourceEffectiveType(src, conn);
        boolean nativeReplay = sourceType != null && targetType != null
                && MigrationConnectInfo.canReplayNativeTableDdl(
                        src, dst, targetType, sourceEffectiveType);
        String sourceDbName = sourceSchema != null && !sourceSchema.isBlank()
                ? sourceSchema : sourceCatalog;
        try {
            return TableDdlConverter.convert(conn, sourcePlatform, sourceDbName,
                    sourceType, targetType, sourceEffectiveType, nativeReplay,
                    srcTable, dstTable,
                    MigrationConnectInfo.usesOracleQuotedIdentifiers(dst, targetType),
                    dst == null ? null : dst.getDbtype(),
                    dst == null ? null : dst.getSqlmode());
        } catch (ObjectDdlService.DdlUnsupportedException e) {
            throw new IllegalStateException(
                    I18n.t("tablecopy.error.ddl_unsupported", "该数据库不支持导出此对象的DDL"));
        }
    }

    private static String normalizePasteDdlForTarget(String ddl, Connect src, Connect target) {
        if (ddl == null || ddl.isBlank()) {
            return ddl;
        }
        String normalized = DdlNormalizer.normalizeForTarget(ddl,
                src == null ? null : src.getDbtype(),
                target == null ? null : target.getDbtype(), false);
        try {
            if (target != null && platform(target).has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA)) {
                return normalized;
            }
        } catch (Exception ignored) {
            LOG.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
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
            LOG.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        return SqlModeDdlSupport.removeOwnerQualifiers(normalized, owners);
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
        if (targetPlatform.has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA)) {
            // SQL Server 无法切换当前 schema，DDL 中保留目标模式。
            return;
        }
        try {
            conn.setSchema(schema);
            return;
        } catch (Exception ignored) {
            LOG.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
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
                LOG.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
        }
    }

    /** 执行单条 DDL：去掉普通语句末尾分号（BEGIN/DECLARE 及 END; 结尾的 PL/SQL 块保留 END 的分号）。 */
    private static void executeStatement(Statement stmt, String statement) throws Exception {
        String execSql = statement == null ? "" : statement.trim();
        String upper = execSql.toUpperCase(java.util.Locale.ROOT);
        if (!(upper.startsWith("BEGIN") || upper.startsWith("DECLARE")
                || SqlParserUtil.endsWithPlSqlEndSemicolon(execSql)) && execSql.endsWith(";")) {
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
        return DdlTextSupport.lastSegment(name);
    }

    /**
     * 生成建表 DDL 的目标表名：目标是 SQL Server 等无会话级模式切换的库时，
     * 带上粘贴位置的目标模式限定；其他目标库去掉源端可能带的模式前缀，只留裸名。
     */
    private static String resolveTargetTableName(Connect dst, String targetSchema, String srcName) {
        String bare = lastSegment(srcName == null ? "" : srcName.trim());
        try {
            if (bare.isEmpty() || !platform(dst).has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA)
                    || targetSchema == null || targetSchema.isBlank()) {
                return bare;
            }
            return targetSchema.trim() + "." + bare;
        } catch (Exception e) {
            LOG.error("Exception caught and handled by fallback (no rethrow)", e);
            return bare;
        }
    }

    /** 粘贴执行会话：按目标节点显式设置数据库/模式，配合无模式限定 DDL 执行。 */
    private static Connect buildPasteTargetSessionConnect(Connect target,
                                                          String targetDatabase,
                                                          String targetSchema) {
        Connect sessionConnect = new Connect(target);
        sessionConnect.setSqlmode(target == null ? "" : target.getSqlmode());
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

    /** 解析写入线程数输入：空/非法回退 1，限制在 1-32。 */
    private static int parseWriteThreads(String text) {
        try {
            int value = Integer.parseInt(text.trim());
            return Math.max(1, Math.min(32, value));
        } catch (Exception e) {
            LOG.error("Exception caught and handled by fallback (no rethrow)", e);
            return 1;
        }
    }

    // ------------------------------------------------------------------
    // 数据迁移
    // ------------------------------------------------------------------

    /** 提交后台数据迁移：只迁数据（表结构由调用方保证），源表名→目标表名走 targetTableNames 映射。 */
    private static void submitDataMigration(Connect src, Connect dst,
                                            String targetDatabase, String targetSchema,
                                            String srcTable, String dstTable, String where,
                                            TreeItem<TreeData> treeItem,
                                            List<String> deferredStatements,
                                            int writeThreads, boolean maskData) {
        // 库级 sqlmode（openGauss 系 DBCOMPATIBILITY）：数据迁移以粘贴目标库的属性为准，
        // 覆盖从列表连接复制的连接级 sqlmode；其余平台解析结果与连接口径一致
        String scopedSqlMode = MigrationConnectInfo.resolveSqlMode(dst, targetDatabase, targetSchema);
        dst.setSqlmode(scopedSqlMode == null ? "" : scopedSqlMode);
        // where 条件过滤源表数据（可带或不带 WHERE 关键字，由迁移引擎归一化）
        MigrationObjectRef ref = new MigrationObjectRef(sourceCatalog, sourceSchema,
                MigrationObjectRef.Kind.TABLE, srcTable, where);
        TableMigrationService.MigrationRequest request = new TableMigrationService.MigrationRequest(
                src, dst, targetDatabase, targetSchema, List.of(ref),
                false, true, false, false, 1, writeThreads, Map.of(),
                Map.of(srcTable, dstTable), maskData ? java.util.Set.of(srcTable) : java.util.Set.of());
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
    private static String buildIndexDdl(Connection conn, Connect src, Connect dst,
                                        String srcTable, String dstTable,
                                        String convertedDdl) {
        String targetType = targetMappingType(dst);
        boolean oracleQuoteIdentifiers =
                MigrationConnectInfo.usesOracleQuotedIdentifiers(dst, targetType);
        String dbName = sourceSchema != null && !sourceSchema.isBlank() ? sourceSchema : sourceCatalog;
        List<Index> indexes;
        List<String> pkColumns;
        String sourceEffectiveType;
        DatabasePlatform sourcePlatform = platform(src);
        try {
            sourceEffectiveType = MigrationConnectInfo.resolveSourceEffectiveType(src, conn);
            // 按表取索引：全模式列表在 Oracle 等库上要对整个 all_ind_columns 做聚合，很慢
            indexes = sourcePlatform.metadata().getTableIndexes(conn, dbName, srcTable);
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

    /** 粘贴转换的源端类型：以当前列表里源连接的 sqlmode 为准，无 sqlmode 时为源库类型。 */
    private static String sourceMappingType(Connect src) {
        return MigrationConnectInfo.sourceMappingType(src);
    }

    /** 粘贴目标方言：以当前列表里目标连接的 sqlmode 为准，无 sqlmode 时使用目标连接数据库类型。 */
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

    private static HBox connectionInfoRow(Connect connect, Label label) {
        HBox row = new HBox(6, label,
                DatabaseConnectionIcons.createDatabaseTypeGraphic(
                        connect == null ? null : connect.getDbtype()));
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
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
            LOG.error("Exception caught and handled by fallback (no rethrow)", e);
            return ddl;
        }
        String replacement = targetSchema == null || targetSchema.isBlank() ? null : targetSchema.trim();
        if (!strip && replacement == null) {
            return ddl;
        }
        String result = ddl;
        for (String qualifier : sourceQualifierCandidates()) {
            result = DdlTextSupport.rewriteQualifier(result, qualifier, strip ? null : replacement);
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
            stripTargetSchema = !platform(dst).has(PlatformCapability.DDL_QUALIFIES_TABLE_WITH_SCHEMA);
        } catch (Exception ignored) {
            LOG.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        if (stripTargetSchema && targetSchema != null && !targetSchema.isBlank()) {
            candidates.add(targetSchema.trim());
        }
        String result = ddl;
        for (String qualifier : candidates.stream()
                .filter(s -> s != null && !s.isBlank())
                .sorted(java.util.Comparator.comparingInt(String::length).reversed())
                .toList()) {
            result = DdlTextSupport.rewriteQualifier(result, qualifier, null);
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
            LOG.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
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
