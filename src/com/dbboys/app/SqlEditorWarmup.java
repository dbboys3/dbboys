package com.dbboys.app;

import com.dbboys.infra.util.SqlFormatter;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.ui.component.CustomInfoCodeArea;
import com.dbboys.ui.component.CustomInfoStackPane;
import com.dbboys.ui.component.CustomSearchReplaceVbox;
import com.dbboys.ui.component.CustomSqlEditCodeArea;
import com.dbboys.ui.component.CustomTableView;
import javafx.fxml.FXMLLoader;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 启动后预热 SQL 编辑面板：首次双击打开时需初始化 RichTextFX、补全、格式化器及多个控制器，
 * 实测首次构造 CustomSqlTab 约 1.1s，其中约 0.85s 是一次性类初始化与控件构建成本。
 * 这里在后台线程完成这些一次性初始化（控件仅构造、不挂入正在显示的 Scene、不注册全局监听），
 * 避免首次打开时在 FX 线程卡顿。非一次性成本（FXML 解析、控制器实例化）仍在每次打开时发生。
 */
public final class SqlEditorWarmup {
    private static final Logger log = LogManager.getLogger(SqlEditorWarmup.class);
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);

    /** 无 FX 控件静态初始化的类，可安全在后台线程完成加载与静态初始化。 */
    private static final String[] BACKGROUND_CLASSES = {
            "javafx.fxml.FXMLLoader",
            "com.dbboys.ui.controller.SqlTabController",
            "com.dbboys.ui.controller.ResultSetTabController",
            "com.dbboys.ui.controller.SqlConnectionHandler",
            "com.dbboys.ui.controller.SqlExecutionHelper",
            "com.dbboys.ui.controller.SqlResultHandler",
            "com.dbboys.ui.controller.SqlTabUiHelper",
            "com.dbboys.ui.controller.SqlTabI18nHelper",
            "com.dbboys.ui.controller.ResultSetColumnBuilder",
            "com.dbboys.ui.controller.ResultSetFetchHelper",
            "com.dbboys.ui.controller.ResultSetEditHelper",
            "com.dbboys.ui.component.completion.CompletionEngine",
            "com.dbboys.ui.component.completion.SqlContextAnalyzer",
            "com.dbboys.ui.component.completion.CompletionItem",
            "com.dbboys.ui.component.completion.CandidateProvider",
            "com.dbboys.ui.util.KeywordsHighlightUtil",
            "com.dbboys.ui.util.MenuItemUtil",
            "com.dbboys.ui.util.TabpaneUtil",
            "com.dbboys.infra.util.SqlIdentifierUtil",
            "com.dbboys.core.DefaultSqlParser",
            "com.dbboys.core.SqlParserSelector",
            "com.dbboys.infra.ai.AiAuthClient",
            "com.dbboys.infra.ai.AiApiClient"
    };

    private SqlEditorWarmup() {
    }

    public static void warmupAsync() {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        AppExecutor.runAsync(() -> {
            long start = System.nanoTime();
            for (String className : BACKGROUND_CLASSES) {
                try {
                    Class.forName(className);
                } catch (Throwable t) {
                    log.debug("SQL warmup class skipped: {} ({})", className, t.toString());
                }
            }
            runStep("CustomSqlEditCodeArea", CustomSqlEditCodeArea::new);
            runStep("CustomInfoCodeArea", CustomInfoCodeArea::new);
            runStep("CustomTableView", CustomTableView<Object>::new);
            runStep("CustomSearchReplaceVbox", () -> new CustomSearchReplaceVbox(null));
            runStep("CustomInfoStackPane", () -> new CustomInfoStackPane(new CustomInfoCodeArea()));
            runStep("SqlFormatter", () -> SqlFormatter.formatSql("select 1"));
            runStep("SqlParserUtil", () -> SqlParserUtil.upperSql("select 1"));
            runStep("FXML parser", SqlEditorWarmup::parseTinyFxml);
            log.info("SQL editor warmup finished in {} ms (background thread)",
                    (System.nanoTime() - start) / 1_000_000);
        });
    }

    private static void runStep(String label, WarmupStep step) {
        long t0 = System.nanoTime();
        try {
            step.run();
            log.debug("SQL warmup {} done in {} ms", label, (System.nanoTime() - t0) / 1_000_000);
        } catch (Throwable t) {
            log.debug("SQL warmup {} skipped: {}", label, t.toString());
        }
    }

    private static Object parseTinyFxml() throws Exception {
        String fxml = "<?import javafx.scene.layout.*?><VBox/>";
        return new FXMLLoader().load(new ByteArrayInputStream(fxml.getBytes(StandardCharsets.UTF_8)));
    }

    @FunctionalInterface
    private interface WarmupStep {
        Object run() throws Exception;
    }
}
