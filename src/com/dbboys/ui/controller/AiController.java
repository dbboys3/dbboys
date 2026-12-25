package com.dbboys.ui.controller;

import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.ui.util.SnapshotUtil;
import javafx.scene.paint.Color;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.config.ConfigManager;
import com.dbboys.infra.ai.AiApiClient;
import com.dbboys.infra.ai.AiAuthClient;
import com.dbboys.infra.ai.LangChain4jDocsAgent;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.component.CustomAiStyledArea;
import com.dbboys.ui.component.CustomContextMenu;
import com.dbboys.ui.component.CustomShortcutMenuItem;
import com.dbboys.ui.component.CustomUserTextarea;
import com.dbboys.ui.util.MenuItemUtil;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import javafx.animation.Animation;
import javafx.animation.FadeTransition;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.event.EventHandler;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.*;
import javafx.scene.text.Text;
import javafx.stage.DirectoryChooser;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import javafx.util.Duration;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * AI 对话面板控制器。
 * 从 MainController 中提取，负责 AI 输入、消息流式渲染、对话记忆等全部 AI UI 逻辑。
 */
public class AiController {
    private static final Logger log = LogManager.getLogger(AiController.class);
    private static final double USER_BUBBLE_MAX_WIDTH_RATIO = 0.7;
    private static final int MESSAGE_BUBBLE_RADIUS = 6;
    private static final double AI_INPUT_HEIGHT = 90;
    private static final int AI_HISTORY_TURNS = 3;
    private static final int MAX_CHAT_MESSAGE_NODES = 60;
    private static final String AI_NODE_DISPOSER_KEY = "ai.node.disposer";
    private static final String AI_STREAMING_LABEL_STYLE = "ai-streaming-label";
    private static final String AI_THINKING_LABEL_STYLE = "ai-thinking-label";
    private static final String AI_MEMORY_BTN_STYLE_OFF = "ai-memory-toggle-off";
    private static final String AI_MEMORY_BTN_STYLE_ON = "ai-memory-toggle-on";
    private static final int DOCS_AGENT_MAX_REFERENCES = 6;
    private static final List<String> AI_AVAILABLE_MODELS = List.of(
            "deepseek-v4-flash",
            "deepseek-v4-pro",
            "doubao-seed-2-2-turbo-261215",
            "doubao-seed-2-1-pro",
            "qwen4-max",
            "qwen3.8-flash",
            "kimi-k3.2-flash",
            "kimi-k3.1-pro",
            "gpt-6.3-astra",
            "gpt-6.2-sol",
            "gemini-3.8-flash",
            "gemini-3.1-pro-preview",
            "glm-5.3",
            "glm-5.3-flash",
            "hy4",
            "hy4-flash",
            AiAuthClient.LOCAL_MODEL_ID
    );

    public static List<String> getAvailableModels() {
        return AI_AVAILABLE_MODELS;
    }

    public static String modelDisplayLabel(String model) {
        return AiAuthClient.LOCAL_MODEL_ID.equals(model)
                ? I18n.t("ai.model.local_label", "本地模型 (local)") : model;
    }

    // FXML-injected fields (passed from MainController)
    private final VBox aiTabVBox;
    private final ScrollPane aiChatScrollPane;
    private final VBox aiChatMessages;
    private final CustomUserTextarea aiInputField;
    private final Button aiSendButton;
    private final ChoiceBox<String> aiModelChoiceBox;
    private final Button aiSettingsButton;
    private final Button aiMemoryToggleButton;
    private final Button aiScreenshotButton;

    // Internal state
    private Future<?> aiTaskFuture;
    private AiMessageView aiStreamingMessage;
    private volatile boolean aiCancelled = false;
    private volatile boolean aiMemoryEnabled = true;
    private final AtomicBoolean aiScrollScheduled = new AtomicBoolean(false);
    private final List<AiConversationMessage> aiConversationHistory = new ArrayList<>();

    private record AiConversationMessage(String role, String content) {}

    private static final class AiMessageView {
        private final CustomAiStyledArea area = new CustomAiStyledArea();
        private final Label streamingLabel = new Label();
        private final AtomicBoolean renderScheduled = new AtomicBoolean(false);
        private final AtomicInteger revision = new AtomicInteger();
        private final AtomicInteger renderedRevision = new AtomicInteger(-1);
        final VBox messageGroup;
        final StackPane bubble;
        final HBox buttonRow;
        private final StringBuilder rawContent = new StringBuilder();
        private FadeTransition thinkingFade;
        private Timeline thinkingDotsTimeline;

        AiMessageView(VBox messageGroup, StackPane bubble, HBox buttonRow) {
            this.messageGroup = messageGroup;
            this.bubble = bubble;
            this.buttonRow = buttonRow;
        }

        static String aiThinkingBaseText(String i18nReplying) {
            if (i18nReplying == null) {
                return "";
            }
            return i18nReplying.replaceAll("\\.+\\s*$", "").trim();
        }

        private static String thinkingDotSuffix(int stepMod4) {
            int n = Math.floorMod(stepMod4, 4);
            return n == 0 ? "" : ".".repeat(n);
        }

        void startThinkingAnimation(String baseText) {
            stopThinkingAnimation();
            streamingLabel.getStyleClass().remove(AI_STREAMING_LABEL_STYLE);
            if (!streamingLabel.getStyleClass().contains(AI_THINKING_LABEL_STYLE)) {
                streamingLabel.getStyleClass().add(AI_THINKING_LABEL_STYLE);
            }
            thinkingFade = new FadeTransition(Duration.millis(950), streamingLabel);
            thinkingFade.setFromValue(0.52);
            thinkingFade.setToValue(1.0);
            thinkingFade.setCycleCount(Animation.INDEFINITE);
            thinkingFade.setAutoReverse(true);
            thinkingFade.play();

            thinkingDotsTimeline = new Timeline(
                    new KeyFrame(Duration.ZERO, e -> streamingLabel.setText(baseText + thinkingDotSuffix(0))),
                    new KeyFrame(Duration.millis(400), e -> streamingLabel.setText(baseText + thinkingDotSuffix(1))),
                    new KeyFrame(Duration.millis(800), e -> streamingLabel.setText(baseText + thinkingDotSuffix(2))),
                    new KeyFrame(Duration.millis(1200), e -> streamingLabel.setText(baseText + thinkingDotSuffix(3)))
            );
            thinkingDotsTimeline.setCycleCount(Timeline.INDEFINITE);
            thinkingDotsTimeline.play();
        }

        void stopThinkingAnimation() {
            if (thinkingFade != null) {
                thinkingFade.stop();
                thinkingFade = null;
            }
            if (thinkingDotsTimeline != null) {
                thinkingDotsTimeline.stop();
                thinkingDotsTimeline = null;
            }
            streamingLabel.setOpacity(1.0);
            streamingLabel.getStyleClass().remove(AI_THINKING_LABEL_STYLE);
            if (!streamingLabel.getStyleClass().contains(AI_STREAMING_LABEL_STYLE)) {
                streamingLabel.getStyleClass().add(AI_STREAMING_LABEL_STYLE);
            }
        }

        synchronized void appendRaw(String delta) {
            rawContent.append(delta);
            revision.incrementAndGet();
        }

        synchronized void setRaw(String text) {
            rawContent.setLength(0);
            rawContent.append(text == null ? "" : text);
            revision.incrementAndGet();
        }

        synchronized String getRaw() {
            return rawContent.toString();
        }
    }

    public AiController(VBox aiTabVBox, ScrollPane aiChatScrollPane, VBox aiChatMessages,
                        CustomUserTextarea aiInputField, Button aiSendButton,
                        ChoiceBox<String> aiModelChoiceBox, Button aiSettingsButton,
                        Button aiMemoryToggleButton, Button aiScreenshotButton) {
        this.aiTabVBox = aiTabVBox;
        this.aiChatScrollPane = aiChatScrollPane;
        this.aiChatMessages = aiChatMessages;
        this.aiInputField = aiInputField;
        this.aiSendButton = aiSendButton;
        this.aiModelChoiceBox = aiModelChoiceBox;
        this.aiSettingsButton = aiSettingsButton;
        this.aiMemoryToggleButton = aiMemoryToggleButton;
        this.aiScreenshotButton = aiScreenshotButton;
    }

    public void init() {
        updateAiSendButtonText(false);

        if (aiInputField != null) {
            aiInputField.setMinHeight(AI_INPUT_HEIGHT);
            aiInputField.setPrefHeight(AI_INPUT_HEIGHT);
            aiInputField.setMaxHeight(AI_INPUT_HEIGHT);
            clearSelectionOnFocusLost(aiInputField, aiInputField::deselect);
            aiInputField.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
                if (event.isShiftDown() && event.getCode() == javafx.scene.input.KeyCode.ENTER) {
                    aiInputField.replaceSelection(System.lineSeparator());
                    event.consume();
                } else if (event.getCode() == javafx.scene.input.KeyCode.ENTER) {
                    sendAiMessage();
                    event.consume();
                }
            });
            if (aiInputField.getParent() instanceof Region inputContainer) {
                inputContainer.setMinHeight(AI_INPUT_HEIGHT);
                inputContainer.setPrefHeight(AI_INPUT_HEIGHT);
                inputContainer.setMaxHeight(AI_INPUT_HEIGHT);
                VBox.setVgrow(inputContainer, Priority.NEVER);
            }
        }

        if (aiModelChoiceBox != null) {
            var modelOptions = new ArrayList<>(AI_AVAILABLE_MODELS);
            String currentModel = AiAuthClient.getSelectedModelId();
            if (currentModel != null && !currentModel.isBlank() && !modelOptions.contains(currentModel)) {
                modelOptions.add(0, currentModel);
            }
            aiModelChoiceBox.getItems().setAll(modelOptions);
            aiModelChoiceBox.setConverter(new javafx.util.StringConverter<String>() {
                @Override
                public String toString(String object) {
                    return object == null ? "" : modelDisplayLabel(object);
                }

                @Override
                public String fromString(String string) {
                    return string;
                }
            });
            if (currentModel != null && !currentModel.isBlank()) {
                aiModelChoiceBox.getSelectionModel().select(currentModel);
            } else if (!modelOptions.isEmpty()) {
                aiModelChoiceBox.getSelectionModel().selectFirst();
            }
            aiModelChoiceBox.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> {
                if (newVal != null && !newVal.isBlank()) {
                    AiAuthClient.setModel(newVal);
                }
            });
            MenuItem modelApiKeyItem = new MenuItem(I18n.t("ai.button.api_key", "设置 API Key"));
            modelApiKeyItem.setOnAction(e -> showAiApiKeyDialog());
            aiModelChoiceBox.setContextMenu(new ContextMenu(modelApiKeyItem));
        }

        if (aiSettingsButton != null) {
            aiSettingsButton.setText("");
            aiSettingsButton.setGraphic(IconFactory.group(IconPaths.TREECELL_CONNECT_FOLDER_OPEN, 0.416));
            aiSettingsButton.setOnAction(event -> browseExtraDocsDirectory());

            MenuItem chooseItem = new MenuItem(I18n.t("ai.folder.menu.choose", "浏览选择附加检索目录…"));
            chooseItem.setOnAction(e -> browseExtraDocsDirectory());
            MenuItem clearItem = new MenuItem(I18n.t("ai.folder.menu.clear", "清除附加目录（仅搜索默认 docs）"));
            clearItem.setOnAction(e -> {
                ConfigManager.setProperty("AI_EXTRA_DOCS_DIR", "");
                updateAiFolderButtonTooltip();
                NotificationUtil.showMainNotification(
                        I18n.t("ai.folder.notice.cleared", "已清除附加目录，仅检索默认 docs 目录"));
            });
            aiSettingsButton.setContextMenu(new ContextMenu(chooseItem, clearItem));

            I18n.localeProperty().addListener((obs, oldVal, newVal) -> updateAiFolderButtonTooltip());
            updateAiFolderButtonTooltip();
        }
        if (aiMemoryToggleButton != null) {
            aiMemoryToggleButton.setOnAction(event -> {
                aiMemoryEnabled = !aiMemoryEnabled;
                updateAiMemoryToggleButton();
            });
            I18n.localeProperty().addListener((obs, oldVal, newVal) -> updateAiMemoryToggleButton());
            updateAiMemoryToggleButton();
        }

        if (aiScreenshotButton != null) {
            aiScreenshotButton.setId("codearea-camera-button");
            aiScreenshotButton.setGraphic(IconFactory.group(IconPaths.MAIN_SNAPSHOT, 0.4));
            aiScreenshotButton.setFocusTraversable(false);
            Tooltip screenshotTooltip = new Tooltip();
            screenshotTooltip.textProperty().bind(
                    I18n.bind("ai.tooltip.screenshot", "截取对话内容到剪贴板"));
            aiScreenshotButton.setTooltip(screenshotTooltip);
            aiScreenshotButton.setOnAction(event -> takeAiChatSnapshot());
        }

        if (aiChatScrollPane != null) {
            aiChatScrollPane.setFitToWidth(true);
            aiChatScrollPane.setFitToHeight(false);
        }
        if (aiChatMessages != null) {
            aiChatMessages.heightProperty().addListener((obs, oldVal, newVal) -> scrollAiChatToBottom());
        }
    }

    private void browseExtraDocsDirectory() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle(I18n.t("ai.folder.chooser.title", "选择额外文档检索目录"));
        String savedExtra = ConfigManager.getProperty("AI_EXTRA_DOCS_DIR", "");
        java.io.File initialDir = null;
        if (savedExtra != null && !savedExtra.isBlank()) {
            java.io.File savedFile = new java.io.File(savedExtra.trim());
            if (savedFile.isDirectory()) {
                initialDir = savedFile;
            }
        }
        if (initialDir == null) {
            java.io.File docsDir = Paths.get("docs").toAbsolutePath().normalize().toFile();
            if (docsDir.isDirectory()) {
                initialDir = docsDir;
            }
        }
        if (initialDir != null) {
            chooser.setInitialDirectory(initialDir);
        }
        Window owner = aiSettingsButton != null && aiSettingsButton.getScene() != null
                ? aiSettingsButton.getScene().getWindow() : null;
        java.io.File selected = chooser.showDialog(owner);
        if (selected == null || !selected.isDirectory()) {
            return;
        }
        String path = selected.getAbsolutePath();
        ConfigManager.setProperty("AI_EXTRA_DOCS_DIR", path);
        updateAiFolderButtonTooltip();
        NotificationUtil.showMainNotification(
                I18n.t("ai.folder.notice.saved", "已保存附加检索目录：") + path);
    }

    private void updateAiFolderButtonTooltip() {
        if (aiSettingsButton == null) {
            return;
        }
        Tooltip tooltip = aiSettingsButton.getTooltip();
        if (tooltip == null) {
            tooltip = new Tooltip();
            aiSettingsButton.setTooltip(tooltip);
        }
        tooltip.textProperty().unbind();
        String extra = ConfigManager.getProperty("AI_EXTRA_DOCS_DIR", "");
        String docsPath = Paths.get("docs").toAbsolutePath().normalize().toString();
        String extraLine = I18n.t("ai.folder.tooltip.extra_label", "附加检索目录：")
                + (extra == null || extra.isBlank()
                        ? I18n.t("ai.folder.tooltip.none", "未设置") : extra.trim());
        String docsLine = I18n.t("ai.folder.tooltip.default_label", "默认检索目录：") + docsPath;
        String hint = I18n.t("ai.folder.tooltip.hint",
                "左键浏览选择附加检索目录；右键菜单可清除附加目录或设置 API Key");
        tooltip.setText(extraLine + "\n" + docsLine + "\n" + hint);
    }

    private void showAiApiKeyDialog() {
        ButtonType confirmType = new ButtonType(I18n.t("common.confirm"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType(I18n.t("common.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);

        String promptText = I18n.t("ai.dialog.api_key.prompt").formatted(AiAuthClient.getModel());
        Label promptLabel = new Label(promptText);
        com.dbboys.ui.component.CustomPasswordField keyField = new com.dbboys.ui.component.CustomPasswordField();
        keyField.setPromptText(promptText);
        keyField.setText(AiAuthClient.getApiToken());

        Label hintLabel = new Label();
        hintLabel.setWrapText(true);
        hintLabel.getStyleClass().add("ai-api-key-hint");

        Label localModelLabel = new Label(I18n.t("ai.dialog.local_model", "本地模型名（如 qwen2.5:7b）："));
        javafx.scene.control.TextField localModelField = new javafx.scene.control.TextField(AiAuthClient.getLocalModelName());
        Label localUrlLabel = new Label(I18n.t("ai.dialog.local_base_url", "本地服务地址（OpenAI 兼容）："));
        javafx.scene.control.TextField localUrlField = new javafx.scene.control.TextField(AiAuthClient.getLocalBaseUrl());
        VBox localBox = new VBox(6, localModelLabel, localModelField, localUrlLabel, localUrlField);
        boolean local = AiAuthClient.isLocalModel();
        localBox.setVisible(local);
        localBox.setManaged(local);
        hintLabel.setText(local
                ? I18n.t("ai.dialog.local_hint", "默认连接本地 Ollama；LM Studio 填 http://127.0.0.1:1234/v1。本地 API Key 可留空。")
                : I18n.t("ai.dialog.api_key.hint"));

        VBox content = new VBox(8, promptLabel, keyField, localBox, hintLabel);
        AlertUtil.ContentDialog dialog = AlertUtil.createContentDialog(
                I18n.t("ai.dialog.api_key.title"),
                content,
                420,
                Region.USE_COMPUTED_SIZE,
                confirmType,
                cancelType
        );
        EventHandler<WindowEvent> originalOnShown = dialog.getStage().getOnShown();
        dialog.getStage().setOnShown(event -> {
            if (originalOnShown != null) {
                originalOnShown.handle(event);
            }
            Platform.runLater(() -> {
                keyField.requestFocus();
                keyField.positionCaret(keyField.getText().length());
            });
        });

        Button okButton = dialog.getButton(confirmType);
        if (local) {
            okButton.addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
                if (localModelField.getText() == null || localModelField.getText().trim().isEmpty()) {
                    event.consume();
                    AlertUtil.CustomAlert(I18n.t("common.error", "错误"),
                            I18n.t("preferences.error.local_model_empty", "本地模型名不能为空"));
                }
            });
        }

        ButtonType result = dialog.showAndWait();
        if (result != confirmType) {
            return;
        }

        try {
            String token = keyField.getText() == null ? "" : keyField.getText().trim();
            AiAuthClient.setApiToken(token);
            if (local) {
                AiAuthClient.setLocalModelName(localModelField.getText());
                AiAuthClient.setLocalBaseUrl(localUrlField.getText());
            }
            NotificationUtil.showMainNotification(
                    token.isEmpty() && !local ? I18n.t("ai.notice.api_key_cleared") : I18n.t("ai.notice.api_key_saved")
            );
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            AlertUtil.CustomAlert(I18n.t("common.error"), e.getMessage());
        }
    }

    public void sendAiMessage() {
        if (aiInputField == null || aiChatMessages == null) return;

        if (aiTaskFuture != null && !aiTaskFuture.isDone()) {
            cancelAiRequest();
            return;
        }

        String text = aiInputField.getText();
        if (text == null || text.isBlank()) return;

        aiInputField.clear();
        startAiQuestion(text);
    }

    /** 从侧栏 AI 提问框等外部入口跳转到 AI 对话后提问；正在生成时先取消旧任务再提问。 */
    public void sendAiQuestion(String question) {
        if (question == null || question.isBlank() || aiChatMessages == null) {
            return;
        }
        if (aiTaskFuture != null && !aiTaskFuture.isDone()) {
            cancelAiRequest();
        }
        startAiQuestion(question.trim());
    }

    private void startAiQuestion(String text) {
        addUserMarkdownMessage(text);
        scrollAiChatToBottom();

        if (!AiAuthClient.hasConfiguredApi()) {
            addAiMarkdownMessage(buildApiKeyGuideMessage());
            return;
        }
        sendDocsAgentMessage(text);
    }

    private void sendDocsAgentMessage(String question) {
        AiMessageView messageView = addStreamingAiMessage(I18n.t("ai.replying"));
        aiStreamingMessage = messageView;
        updateAiSendButtonText(true);
        aiCancelled = false;

        List<LangChain4jDocsAgent.HistoryTurn> history = aiMemoryEnabled
                ? snapshotAiConversationHistory().stream()
                        .map(m -> new LangChain4jDocsAgent.HistoryTurn(m.role(), m.content()))
                        .toList()
                : List.of();

        aiTaskFuture = AppExecutor.submit(() -> {
            try {
                LangChain4jDocsAgent.DocsAgentResult result = LangChain4jDocsAgent.ask(
                        question,
                        history,
                        progress -> {
                            if (!aiCancelled && progress != null) {
                                Platform.runLater(() -> {
                                    if (!aiCancelled) {
                                        messageView.stopThinkingAnimation();
                                        messageView.streamingLabel.setText(progress);
                                    }
                                });
                            }
                        },
                        () -> aiCancelled);

                Platform.runLater(() -> {
                    if (aiCancelled) {
                        aiStreamingMessage = null;
                        aiTaskFuture = null;
                        updateAiSendButtonText(false);
                        return;
                    }
                    String answer = result.answer() == null || result.answer().isBlank()
                            ? I18n.t("ai.notice.api_error")
                            : result.answer();
                    String cleanAnswer = sanitizeAiReplyForDisplay(answer);
                    rememberAiConversationTurn(question, cleanAnswer);
                    renderAiMessage(messageView,
                            appendDocsAgentReferences(cleanAnswer, result.referencePaths()), true);
                    scrollAiChatToBottom();
                    aiStreamingMessage = null;
                    aiTaskFuture = null;
                    updateAiSendButtonText(false);
                });
            } catch (java.util.concurrent.CancellationException cancelledEx) {
                Platform.runLater(() -> {
                    aiStreamingMessage = null;
                    aiTaskFuture = null;
                    updateAiSendButtonText(false);
                });
            } catch (Exception ex) {
                log.error("LangChain4j docs agent request failed", ex);
                Platform.runLater(() -> {
                    if (aiCancelled) {
                        aiStreamingMessage = null;
                        aiTaskFuture = null;
                        updateAiSendButtonText(false);
                        return;
                    }
                    String content = I18n.t("ai.notice.api_error") + "\n\n" + extractAgentErrorMessage(ex);
                    renderAiMessage(messageView, content, true);
                    scrollAiChatToBottom();
                    aiStreamingMessage = null;
                    aiTaskFuture = null;
                    updateAiSendButtonText(false);
                });
            }
        });
    }

    private static String extractAgentErrorMessage(Throwable throwable) {
        Throwable current = throwable;
        String message = "";
        while (current != null) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                message = current.getMessage().replaceAll("\\s+", " ").trim();
            }
            current = current.getCause();
        }
        return message.length() > 600 ? message.substring(0, 600) + "…" : message;
    }

    private String appendDocsAgentReferences(String answer, List<String> referencePaths) {
        String clean = answer == null ? "" : answer.trim();
        if (referencePaths == null || referencePaths.isEmpty()) {
            return clean;
        }
        StringBuilder builder = new StringBuilder(clean);
        if (!clean.isEmpty()) {
            builder.append("\n\n");
        }
        builder.append("参考文档：\n");
        java.util.LinkedHashSet<String> shown = new java.util.LinkedHashSet<>();
        int index = 1;
        for (String rawPath : referencePaths) {
            if (rawPath == null || rawPath.isBlank()) {
                continue;
            }
            try {
                java.nio.file.Path normalized = Paths.get(rawPath).toAbsolutePath().normalize();
                String target = normalized.toString().replace('\\', '/');
                if (!shown.add(target) || index > DOCS_AGENT_MAX_REFERENCES) {
                    continue;
                }
                String title = normalized.getFileName() != null
                        ? normalized.getFileName().toString() : target;
                String safeTitle = title.replace("\\", "\\\\").replace("[", "\\[").replace("]", "\\]");
                builder.append(index++).append(". [").append(safeTitle)
                        .append("](<").append(target).append(">)\n");
            } catch (Exception ignored) {
                // 无效路径跳过
            }
        }
        return shown.isEmpty() ? clean : builder.toString().trim();
    }

    private List<AiConversationMessage> snapshotAiConversationHistory() {
        synchronized (aiConversationHistory) {
            return new ArrayList<>(aiConversationHistory);
        }
    }

    private void rememberAiConversationTurn(String userText, String assistantText) {
        if (!aiMemoryEnabled) {
            return;
        }
        String safeUser = userText == null ? "" : userText.trim();
        String safeAssistant = assistantText == null ? "" : assistantText.trim();
        if (safeUser.isEmpty() || safeAssistant.isEmpty()) {
            return;
        }
        synchronized (aiConversationHistory) {
            aiConversationHistory.add(new AiConversationMessage("user", safeUser));
            aiConversationHistory.add(new AiConversationMessage("assistant", safeAssistant));
            int maxMessages = AI_HISTORY_TURNS * 2;
            while (aiConversationHistory.size() > maxMessages) {
                aiConversationHistory.remove(0);
            }
        }
    }

    private String sanitizeAiReplyForDisplay(String content) {
        if (content == null || content.isEmpty()) {
            return "";
        }
        return AiApiClient.stripThinkingFromAssistantReply(content);
    }

    private String buildApiKeyGuideMessage() {
        String provider = AiAuthClient.getCurrentProviderKey();
        return String.join("\n",
                I18n.t("ai.reply.api_key_guide.title"),
                "",
                I18n.t("ai.reply.api_key_guide.step1"),
                I18n.t("ai.reply.api_key_guide." + provider + ".link", I18n.t("ai.reply.api_key_guide.link")),
                I18n.t("ai.reply.api_key_guide." + provider + ".step2", I18n.t("ai.reply.api_key_guide.step2")),
                I18n.t("ai.reply.api_key_guide.step3"),
                I18n.t("ai.reply.api_key_guide.step4"),
                "",
                I18n.t("ai.reply.api_key_guide." + provider + ".model_reason", I18n.t("ai.reply.api_key_guide.model_reason"))
        );
    }

    private void cancelAiRequest() {
        aiCancelled = true;
        AiMessageView streaming = aiStreamingMessage;
        if (streaming != null) {
            streaming.stopThinkingAnimation();
            String aborted = I18n.t("ai.aborted");
            streaming.setRaw(aborted);
            renderStreamingAiMessage(streaming, aborted);
            setAiMessageActionsVisible(streaming, true);
        }
        if (aiTaskFuture != null && !aiTaskFuture.isDone()) {
            aiTaskFuture.cancel(true);
        }
        aiTaskFuture = null;
        aiStreamingMessage = null;
        updateAiSendButtonText(false);
    }

    private void takeAiChatSnapshot() {
        if (aiChatMessages == null || aiChatMessages.getChildren().isEmpty()) {
            NotificationUtil.showMainNotification(I18n.t("ai.notice.screenshot.empty", "当前没有可截图的对话内容"));
            return;
        }

        List<Node> actionRows = new ArrayList<>();
        List<Double> previousOpacities = new ArrayList<>();
        for (Node groupNode : aiChatMessages.getChildren()) {
            if (groupNode instanceof VBox group && group.getChildren().size() >= 2) {
                Node lastChild = group.getChildren().get(group.getChildren().size() - 1);
                if (lastChild instanceof HBox) {
                    actionRows.add(lastChild);
                    previousOpacities.add(lastChild.getOpacity());
                    lastChild.setOpacity(0.0);
                }
            }
        }

        try {
            double width = aiChatMessages.getWidth();
            double height = aiChatMessages.getHeight();
            if (width <= 0 || height <= 0) {
                NotificationUtil.showMainNotification(I18n.t("ai.notice.screenshot.empty", "当前没有可截图的对话内容"));
                return;
            }
            SnapshotUtil.snapshotNode(aiChatMessages, AppState.getNoticePane(), resolveChatBackgroundColor());
        } catch (Exception e) {
            log.error("Failed to capture AI chat snapshot", e);
            NotificationUtil.showMainNotification(
                    I18n.t("snapshot.error.write_failed", "截图写入临时文件失败：%s").formatted(e.getMessage()));
        } finally {
            for (int i = 0; i < actionRows.size(); i++) {
                actionRows.get(i).setOpacity(previousOpacities.get(i));
            }
        }
    }

    private Color resolveChatBackgroundColor() {
        for (Region region : new Region[]{aiChatMessages, aiChatScrollPane, aiTabVBox}) {
            if (region == null || region.getBackground() == null) {
                continue;
            }
            for (javafx.scene.layout.BackgroundFill fill : region.getBackground().getFills()) {
                if (fill.getFill() instanceof Color color && color.getOpacity() > 0) {
                    return color;
                }
            }
        }
        return AppState.THEME_LIGHT.equals(AppState.getCurrentTheme()) ? Color.WHITE : Color.rgb(30, 30, 30);
    }

    private void updateAiMemoryToggleButton() {
        if (aiMemoryToggleButton == null) {
            return;
        }
        aiMemoryToggleButton.setText(aiMemoryEnabled
                ? I18n.t("ai.memory.enabled")
                : I18n.t("ai.memory.disabled"));
        String tooltipKey = aiMemoryEnabled
                ? "ai.memory.toggle.disable.tooltip"
                : "ai.memory.toggle.enable.tooltip";
        Tooltip tooltip = aiMemoryToggleButton.getTooltip();
        if (tooltip == null) {
            tooltip = new Tooltip();
            aiMemoryToggleButton.setTooltip(tooltip);
        }
        tooltip.setText(I18n.t(tooltipKey));
        aiMemoryToggleButton.getStyleClass().removeAll(AI_MEMORY_BTN_STYLE_ON, AI_MEMORY_BTN_STYLE_OFF);
        aiMemoryToggleButton.getStyleClass().add(aiMemoryEnabled ? AI_MEMORY_BTN_STYLE_ON : AI_MEMORY_BTN_STYLE_OFF);
    }

    private void updateAiSendButtonText(boolean thinking) {
        if (aiSendButton == null) {
            return;
        }
        aiSendButton.setText("");
        if (thinking) {
            aiSendButton.setGraphic(
                    IconFactory.groupFixedColor(IconPaths.AI_STOP, 0.72, IconFactory.stopColor())
            );
        } else {
            aiSendButton.setGraphic(
                    IconFactory.group(IconPaths.AI_SEND, 0.7)
            );
        }
    }

    private void addAiMarkdownMessage(String content) {
        AiMessageView view = createAiMessageView(() -> content == null ? "" : content);
        aiChatMessages.getChildren().add(view.messageGroup);
        trimAiChatMessagesIfNeeded();
        renderAiMessage(view, content, true);
        scrollAiChatToBottom();
    }

    private AiMessageView addStreamingAiMessage(String initialContent) {
        AiMessageView[] ref = new AiMessageView[1];
        AiMessageView view = createAiMessageView(() ->
                sanitizeAiReplyForDisplay(ref[0].getRaw() == null ? "" : ref[0].getRaw()));
        ref[0] = view;
        setAiMessageActionsVisible(view, false);
        aiChatMessages.getChildren().add(view.messageGroup);
        renderStreamingAiMessage(view, initialContent);
        scrollAiChatToBottom();
        return view;
    }

    private AiMessageView createAiMessageView(Supplier<String> textSupplier) {
        VBox messageGroup = new VBox();
        StackPane bubble = new StackPane();
        HBox buttonRow = createMessageButtonRow(textSupplier, Pos.CENTER_LEFT);
        AiMessageView view = new AiMessageView(messageGroup, bubble, buttonRow);
        configureAiMessageArea(view.area);
        configureAiStreamingLabel(view.streamingLabel, bubble);
        bubble.getChildren().addAll(view.streamingLabel, view.area);
        bubble.getStyleClass().add("ai-message-bubble");
        bubble.prefWidthProperty().bind(aiChatMessages.widthProperty().subtract(24));
        bubble.maxWidthProperty().bind(aiChatMessages.widthProperty().subtract(24));
        view.area.prefWidthProperty().bind(bubble.widthProperty());
        view.area.maxWidthProperty().bind(bubble.widthProperty());
        messageGroup.getChildren().setAll(bubble, buttonRow);
        messageGroup.setSpacing(4);
        messageGroup.setAlignment(Pos.CENTER_LEFT);
        messageGroup.setFillWidth(true);
        messageGroup.getProperties().put(AI_NODE_DISPOSER_KEY, (Runnable) () -> {
            view.stopThinkingAnimation();
            view.area.clear();
            view.area.releaseRenderResources();
            view.bubble.prefWidthProperty().unbind();
            view.bubble.maxWidthProperty().unbind();
            view.area.prefWidthProperty().unbind();
            view.area.maxWidthProperty().unbind();
            view.streamingLabel.maxWidthProperty().unbind();
            view.streamingLabel.setText("");
        });
        return view;
    }

    private void configureAiMessageArea(CustomAiStyledArea area) {
        area.setEditable(false);
        area.getStyleClass().add("ai-message-area");
    }

    private static void clearSelectionOnFocusLost(Node node, Runnable clearSelection) {
        node.focusedProperty().addListener((obs, wasFocused, isFocused) -> {
            if (!isFocused) {
                clearSelection.run();
            }
        });
    }

    private void configureAiStreamingLabel(Label label, StackPane bubble) {
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        if (!label.getStyleClass().contains(AI_STREAMING_LABEL_STYLE)) {
            label.getStyleClass().add(AI_STREAMING_LABEL_STYLE);
        }
        label.maxWidthProperty().bind(bubble.widthProperty().subtract(20));
        StackPane.setAlignment(label, Pos.CENTER_LEFT);
    }

    private void scheduleAiMessageRender(AiMessageView view) {
        if (view == null || !view.renderScheduled.compareAndSet(false, true)) {
            return;
        }
        Platform.runLater(() -> {
            try {
                int revision = view.revision.get();
                String displayContent = sanitizeAiReplyForDisplay(
                        view.getRaw() == null ? "" : view.getRaw());
                renderStreamingAiMessage(view, displayContent);
                view.renderedRevision.set(revision);
            } finally {
                view.renderScheduled.set(false);
                if (view.revision.get() != view.renderedRevision.get()) {
                    scheduleAiMessageRender(view);
                }
            }
        });
    }

    private void renderAiMessage(AiMessageView view, String content, boolean updateRaw) {
        if (view == null) {
            return;
        }
        view.stopThinkingAnimation();
        if (updateRaw) {
            view.setRaw(content);
        }
        showFinalAiContent(view);
        view.streamingLabel.setText("");
        view.area.clear();
        view.area.parseMarkdownWithStyles(sanitizeAiReplyForDisplay(content == null ? "" : content));
        setAiMessageActionsVisible(view, updateRaw);
    }

    private void renderStreamingAiMessage(AiMessageView view, String content) {
        if (view == null) {
            return;
        }
        showStreamingAiContent(view);
        String raw = view.getRaw();
        if (raw.isEmpty() && isAiReplyingPlaceholder(content)) {
            view.startThinkingAnimation(AiMessageView.aiThinkingBaseText(I18n.t("ai.replying")));
        } else {
            view.stopThinkingAnimation();
            view.streamingLabel.setText(content == null ? "" : content);
        }
    }

    private static boolean isAiReplyingPlaceholder(String content) {
        if (content == null) {
            return true;
        }
        return content.trim().equals(I18n.t("ai.replying").trim());
    }

    private void showStreamingAiContent(AiMessageView view) {
        if (view == null) {
            return;
        }
        view.streamingLabel.setManaged(true);
        view.streamingLabel.setVisible(true);
        view.area.setManaged(false);
        view.area.setVisible(false);
    }

    private void showFinalAiContent(AiMessageView view) {
        if (view == null) {
            return;
        }
        view.area.setManaged(true);
        view.area.setVisible(true);
        view.streamingLabel.setManaged(false);
        view.streamingLabel.setVisible(false);
    }

    private void setAiMessageActionsVisible(AiMessageView view, boolean visible) {
        if (view == null || view.buttonRow == null) {
            return;
        }
        view.buttonRow.setVisible(visible);
        view.buttonRow.setManaged(visible);
    }

    private void addUserMarkdownMessage(String content) {
        String text = content == null ? "" : content;

        TextArea messageArea = createUserMessageArea(text);
        StackPane bubble = new StackPane(messageArea);
        bubble.getStyleClass().add("ai-user-message-bubble");
        bubble.maxWidthProperty().bind(aiChatMessages.widthProperty().multiply(USER_BUBBLE_MAX_WIDTH_RATIO));
        messageArea.maxWidthProperty().bind(bubble.maxWidthProperty().subtract(20));
        HBox messageRow = createMessageRow(bubble, () -> text, Pos.CENTER_RIGHT, Pos.CENTER_RIGHT);
        messageRow.getProperties().put(AI_NODE_DISPOSER_KEY, (Runnable) () -> {
            bubble.maxWidthProperty().unbind();
            messageArea.maxWidthProperty().unbind();
            messageArea.prefWidthProperty().unbind();
            messageArea.prefHeightProperty().unbind();
        });
        aiChatMessages.getChildren().add(messageRow);
        trimAiChatMessagesIfNeeded();
        scrollAiChatToBottom();
    }

    private TextArea createUserMessageArea(String text) {
        TextArea area = new TextArea(text);
        area.setEditable(false);
        area.setWrapText(true);
        area.setFocusTraversable(false);
        area.getStyleClass().add("ai-user-message-area");

        CustomShortcutMenuItem copyMenuItem = MenuItemUtil.createMenuItemI18n(
                "menu.copy", "Ctrl+C", IconFactory.group(IconPaths.COPY, 0.7));
        copyMenuItem.setOnAction(event -> {
            if (!area.getSelectedText().isEmpty()) {
                area.copy();
            }
        });
        CustomContextMenu contextMenu = new CustomContextMenu(copyMenuItem);
        IndexRange[] rightClickSelection = {null};
        area.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            if (event.getButton() == MouseButton.SECONDARY) {
                IndexRange sel = area.getSelection();
                rightClickSelection[0] = sel != null && sel.getLength() > 0 ? sel : null;
            }
        });
        contextMenu.setOnShowing(event -> {
            if (area.getSelectedText().isEmpty() && rightClickSelection[0] != null) {
                IndexRange saved = rightClickSelection[0];
                area.selectRange(saved.getStart(), saved.getEnd());
            }
            copyMenuItem.setDisable(area.getSelectedText().isEmpty());
        });
        contextMenu.setOnHidden(event -> rightClickSelection[0] = null);
        area.setContextMenu(contextMenu);

        area.setMinWidth(Region.USE_PREF_SIZE);
        area.setMinHeight(Region.USE_PREF_SIZE);
        area.setMaxHeight(Region.USE_PREF_SIZE);

        area.addEventFilter(ScrollEvent.SCROLL, event -> {
            Parent parent = area.getParent();
            if (parent != null) {
                parent.fireEvent(event.copyFor(parent, parent));
            }
            event.consume();
        });

        Text measuringText = new Text(text);
        area.prefWidthProperty().bind(Bindings.createDoubleBinding(() -> {
            double maxContentWidth = Math.max(1, aiChatMessages.getWidth() * USER_BUBBLE_MAX_WIDTH_RATIO - 20);
            measuringText.setFont(area.getFont());
            measuringText.setWrappingWidth(0);
            double naturalWidth = Math.ceil(measuringText.getLayoutBounds().getWidth()) + 1;
            return Math.max(1, Math.min(naturalWidth, maxContentWidth));
        }, area.fontProperty(), aiChatMessages.widthProperty()));
        area.skinProperty().addListener((obs, oldSkin, newSkin) -> {
            if (newSkin == null) {
                return;
            }
            area.applyCss();
            Node contentNode = area.lookup(".content");
            if (!(contentNode instanceof Region content)) {
                return;
            }
            area.prefHeightProperty().unbind();
            area.prefHeightProperty().bind(Bindings.createDoubleBinding(() -> {
                double contentWidth = area.getWidth() > 0 ? area.getWidth() : area.getPrefWidth();
                return Math.max(1, content.prefHeight(Math.max(1, contentWidth)));
            }, area.widthProperty(), area.prefWidthProperty(), area.fontProperty(),
                    content.paddingProperty(), content.insetsProperty()));
        });
        return area;
    }

    private HBox createMessageRow(Node messageNode, Supplier<String> textSupplier, Pos rowAlignment, Pos buttonAlignment) {
        VBox messageGroup = new VBox(4, messageNode, createMessageButtonRow(textSupplier, buttonAlignment));
        messageGroup.setAlignment(buttonAlignment);
        messageGroup.setFillWidth(true);
        HBox messageRow = new HBox(messageGroup);
        messageRow.setAlignment(rowAlignment);
        messageRow.setFillHeight(false);
        return messageRow;
    }

    private HBox createMessageButtonRow(Supplier<String> textSupplier, Pos buttonAlignment) {
        HBox buttonRow = new HBox(createMessageCopyButton(textSupplier));
        buttonRow.setAlignment(buttonAlignment);
        buttonRow.setFillHeight(false);
        return buttonRow;
    }

    private Button createMessageCopyButton(Supplier<String> textSupplier) {
        Button copyButton = new Button();
        copyButton.setText("");
        copyButton.setGraphic(IconFactory.group(IconPaths.COPY, 0.62));
        copyButton.getStyleClass().add("small");
        copyButton.setFocusTraversable(false);
        copyButton.setTooltip(new Tooltip(I18n.t("genericstyled.menu.copy")));
        copyButton.setOnAction(event -> copyMessageText(textSupplier == null ? "" : textSupplier.get()));
        return copyButton;
    }

    private void copyMessageText(String text) {
        Clipboard clipboard = Clipboard.getSystemClipboard();
        ClipboardContent content = new ClipboardContent();
        content.putString(text == null ? "" : text);
        clipboard.setContent(content);
        NotificationUtil.showMainNotification(I18n.t("resultset.notice.copied"));
    }

    private void trimAiChatMessagesIfNeeded() {
        if (aiChatMessages == null) {
            return;
        }
        while (aiChatMessages.getChildren().size() > MAX_CHAT_MESSAGE_NODES) {
            Node oldest = aiChatMessages.getChildren().remove(0);
            if (oldest == null) {
                continue;
            }
            Object disposer = oldest.getProperties().remove(AI_NODE_DISPOSER_KEY);
            if (disposer instanceof Runnable runnable) {
                try {
                    runnable.run();
                } catch (Exception ignored) {
                }
            }
            oldest.getProperties().clear();
        }
    }

    private void scrollAiChatToBottom() {
        if (aiChatScrollPane == null || !aiScrollScheduled.compareAndSet(false, true)) {
            return;
        }
        Platform.runLater(() -> {
            try {
                if (aiChatScrollPane != null) {
                    aiChatScrollPane.setVvalue(1.0);
                }
            } finally {
                aiScrollScheduled.set(false);
            }
        });
    }
}
