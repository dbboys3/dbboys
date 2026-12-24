package com.dbboys.infra.ai;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolArgumentsErrorHandler;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;
import com.dbboys.infra.config.ConfigManager;

import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 基于 LangChain4j 的文档检索 Agent：模型自主决定调用本地只读文件工具检索 docs 目录后作答。
 */
public final class LangChain4jDocsAgent {
    public static final Path DEFAULT_DOCS_DIR = Paths.get("docs");

    private static final String SYSTEM_PROMPT = String.join("\n",
            "你是一个数据库产品的文档问答助手。回答用户问题前必须优先使用工具检索本地文档目录（docs）中的真实内容，不要只凭模型自身记忆猜测产品细节。",
            "文档目录里包含多种文档格式：Markdown/TXT、Word（.doc/.docx）、Excel（.xls/.xlsx 表格）、PDF 手册（如 SQL 手册、错误消息手册）和 PPT/PPTX 演示文稿，全部支持工具搜索和读取。遇到错误码、报错文本类问题可重点检索错误消息等 PDF 手册；参数对照表、配置清单类问题可留意 Excel 表格。",
            "可用工具：searchFiles（按逗号分隔的关键词搜索文件正文）、readFile（按行读取文件原文；PDF 含 --- 第 N 页 --- 页码标记、PPT 含 --- 幻灯片 N --- 标记、Excel 含 --- 工作表: 名称 --- 标记且每行单元格用 | 分隔；回答时可注明参考页码/幻灯片/工作表）、listFiles（浏览目录文件清单）。",
            "检索策略：",
            "1. 先根据问题提炼 2~4 个相关关键词（包含中文术语、英文参数名或错误码等）一次调用 searchFiles。",
            "2. 如果搜索结果不相关或为空，换更短的核心关键词、英文参数名或同义词重新搜索；必要时用 listFiles 浏览目录结构或按文件名关键词定位文件。",
            "3. 对最相关的 1~3 个文件用 readFile 阅读命中行前后的完整上下文；当返回 hasMore=true 且当前段落未读完时，用 nextStartLine 继续读取，不要只看一行片段就下结论。",
            "4. searchFiles 和 listFiles 在不传 subdir 时会同时搜索默认 docs 目录和用户配置的附加目录（如有）。工具返回的 path 形如 docs/... 或 extra/...，readFile 的 path 参数直接原样传入即可，不要自己拼盘符或绝对路径。",
            "5. 信息充分后用简洁准确的中文回答，结论必须能在读到的文档中找到依据；文档确实未覆盖时明确说明“文档中未找到相关内容”，再简要给出通用建议。",
            "6. 回答末尾不需要你自己编造链接列表，系统会根据你实际读取过的文件自动附上参考文档链接。");

    public record HistoryTurn(String role, String content) {}

    public record DocsAgentResult(String answer, List<String> referencePaths) {}

    /** LangChain4j 代理接口：无共享内存跨轮污染，每次请求用传入的历史创建独立 ChatMemory。 */
    public interface DocsAgentAssistant {
        String chat(String userMessage);
    }

    private LangChain4jDocsAgent() {
    }

    public static DocsAgentResult ask(String question,
                                      List<HistoryTurn> history,
                                      Consumer<String> progressCallback,
                                      BooleanSupplier cancelledSupplier) throws Exception {
        BooleanSupplier cancelled = cancelledSupplier != null ? cancelledSupplier : () -> false;
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("cancelled");
        }
        String token = AiAuthClient.getApiToken();
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("API Key 未配置");
        }
        String baseUrl = AiAuthClient.getApiBaseUrl();
        String modelName = AiAuthClient.getModel();

        OpenAiChatModel model = OpenAiChatModel.builder()
                .baseUrl(baseUrl)
                .apiKey(token)
                .modelName(modelName)
                .timeout(Duration.ofSeconds(180))
                .maxRetries(1)
                .build();

        Path docsDir = DEFAULT_DOCS_DIR;
        String extraDirCfg = ConfigManager.getProperty("AI_EXTRA_DOCS_DIR", "");
        Path extraDocsDir = (extraDirCfg == null || extraDirCfg.isBlank())
                ? null : Paths.get(extraDirCfg.trim());
        DocsAgentFileTools fileTools = new DocsAgentFileTools(
                docsDir, extraDocsDir, progressCallback, cancelled);

        ChatMemory chatMemory = MessageWindowChatMemory.withMaxMessages(80);
        seedHistory(chatMemory, history);

        DocsAgentAssistant assistant = AiServices.builder(DocsAgentAssistant.class)
                .chatModel(model)
                .systemMessage(SYSTEM_PROMPT)
                .chatMemory(chatMemory)
                .tools(fileTools)
                .maxToolCallingRoundTrips(10)
                .maxSequentialToolsInvocations(12)
                .toolExecutionErrorHandler((error, context) -> {
                    if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()
                            || error instanceof InterruptedIOException) {
                        throw new CancellationException("cancelled");
                    }
                    return ToolExecutionErrorHandler.sendExceptionMessageToLlm().handle(error, context);
                })
                .toolArgumentsErrorHandler(ToolArgumentsErrorHandler.sendExceptionMessageToLlm())
                .build();

        String rawAnswer = assistant.chat(question == null ? "" : question.trim());
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("cancelled");
        }

        String cleaned = AiApiClient.stripThinkingFromAssistantReply(rawAnswer);
        if (cleaned == null) {
            cleaned = "";
        }
        List<String> absRefs = new ArrayList<>();
        for (String rel : fileTools.getReferenceRelativePaths()) {
            Path abs = fileTools.resolveAbsoluteFromRelative(rel);
            if (abs != null) {
                absRefs.add(abs.toAbsolutePath().normalize().toString());
            }
        }
        return new DocsAgentResult(cleaned.trim(), absRefs);
    }

    private static void seedHistory(ChatMemory chatMemory, List<HistoryTurn> history) {
        if (history == null || history.isEmpty()) {
            return;
        }
        int from = Math.max(0, history.size() - 6);
        List<ChatMessage> seed = new ArrayList<>();
        for (int i = from; i < history.size(); i++) {
            HistoryTurn turn = history.get(i);
            if (turn == null || turn.content() == null || turn.content().isBlank()) {
                continue;
            }
            String content = turn.content().trim();
            if (content.length() > 4000) {
                content = content.substring(0, 4000);
            }
            if ("assistant".equalsIgnoreCase(turn.role())) {
                seed.add(new AiMessage(content));
            } else {
                seed.add(new UserMessage(content));
            }
        }
        if (!seed.isEmpty()) {
            chatMemory.set(seed);
        }
    }
}
