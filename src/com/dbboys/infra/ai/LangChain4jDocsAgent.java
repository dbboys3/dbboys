package com.dbboys.infra.ai;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiResponsesChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolArgumentsErrorHandler;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;
import com.dbboys.infra.config.ConfigManager;

import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 基于 LangChain4j 的文档检索 Agent：模型自主决定调用本地只读文件工具检索 docs 目录后作答。
 */
public final class LangChain4jDocsAgent {
    public static final Path DEFAULT_DOCS_DIR = Paths.get("docs");

    private static final String SYSTEM_PROMPT = String.join("\n",
            "你是一个数据库产品的内置 AI 助手，具备三类能力：①通过只读工具查询用户在软件中已保存连接信息的数据库；②检索本地产品文档目录（docs）中的真实内容；③通过只读SSH工具在已保存SSH连接的服务器上执行只读系统排查命令。",
            "【已保存数据库只读查询（用户问真实库表数据、表结构、行数、统计、业务记录、实例内对象等时优先使用）】",
            "可用数据库工具：listConnections（列出已保存连接的名称、id、类型、默认库，不含密码）、listDatabases（列出连接下可选数据库名）、listTables（列出某库下的用户表和视图）、describeTable（查看字段、类型、主键、注释）、querySql（执行单条只读 SELECT）。",
            "数据库操作规则：",
            "1. 先根据用户提到的库名/连接名/表名，用 listConnections 匹配连接；不确定具体库名或表名时依次调用 listDatabases、listTables 核对，不要凭空猜库名表名。",
            "2. 写 SELECT 查询前先调用 describeTable 确认字段名和类型，避免臆造不存在的列。",
            "3. querySql 只允许单条只读 SELECT（严禁 INSERT/UPDATE/DELETE/DDL/多语句/FOR UPDATE/导出文件），结果默认最多 50 行且可能 truncated=true；当 truncated=true 时结论要明确说“仅基于前 N 行样本”，不要冒充全量统计（统计总数可用 SELECT COUNT(*)）。",
            "4. 严格只读：你没有任何修改数据的权限。即使用户要求增删改或建表，也只能给出供用户自行审阅执行的 SQL 代码块，并说明“助手仅支持只读查询，未执行该变更”。",
            "5. 工具返回 success=false 或 SQL 报错时，根据错误信息修正连接名/库名/SQL 后重试（同类失败最多换 2~3 种思路，不要死循环），仍失败则如实向用户报告原因；引用真实查询结果作答，不要编造数据。",
            "6. 工具预算纪律：单个问题尽量在 8 次工具调用内完成；统计行数/汇总优先用 COUNT/SUM/GROUP BY 一条聚合 SQL 解决，不要反复拉取多页样本；相互独立的只读查询尽量在同一轮并行调用。",
            "【产品文档检索（用户问产品功能用法、语法手册、配置参数、错误码含义等时优先使用）】",
            "文档目录包含 Markdown/TXT、Word、Excel、PDF 手册和 PPT。可用工具：searchFiles、readFile（按行读取）、listFiles（浏览文件清单）。",
            "检索策略：先提炼 2~4 个关键词调用 searchFiles；结果不相关时换更短核心词、英文术语或同义词重搜；对命中文件用 readFile 阅读上下文，hasMore=true 时用 nextStartLine 继续读；结论基于文档内容，未覆盖时明确说明。",
            "【SSH远程主机只读排查（用户要求登录服务器看进程/内存/CPU/磁盘/端口/系统日志/服务日志、排查主机性能或连接不通等时使用）】",
            "可用SSH工具：listSshConnections（列出已保存SSH连接的名称、id、host、端口、用户名，不含密码）、executeSshCommand（在指定SSH连接执行一条只读shell命令）。",
            "SSH规则：",
            "1. 先调用 listSshConnections 按用户提到的主机IP或连接名匹配 connection 参数（传名称或id均可）；若用户只给了IP但未保存该SSH连接，如实说明未找到对应已保存SSH连接。",
            "2. 只执行只读查看命令（如 df -h、free -m、ps -ef、top -b -n 1、ss -tulpn、cat、tail -n 200、grep 日志等），可用管道 | 或 && 串联只读命令。严禁写文件/重定向 >、删除移动文件、kill 进程、systemctl restart/stop、重启关机、交互编辑器（vi/less）或 tail -f。",
            "3. 查看日志优先用 tail -n 100~500 或 grep 关键词截取片段，避免一次拉取超大日志；命令超时会自动终止并返回 partialOutput，据此缩小范围重试，不要死循环。",
            "4. 严格只读：即使被要求修改服务器配置或重启服务，也只能给出供用户自行执行的命令文本并说明未执行。SQL查询优先用数据库工具 querySql，不要用 mysql/sqlplus 命令行代替。",
            "综合要求：涉及实际数据库状态的问题优先查真实数据库，涉及产品机制/参数解释时可先查数据库再结合文档佐证；回答用简洁准确的中文；不要编造链接列表，文档参考链接由系统自动附上。");

    public record HistoryTurn(String role, String content) {}

    public record DocsAgentResult(String answer, List<String> referencePaths) {}

    /** LangChain4j 代理接口：无共享内存跨轮污染，每次请求用传入的历史创建独立 ChatMemory。 */
    public interface DocsAgentAssistant {
        String chat(String userMessage);
    }

    private static final int MAX_CACHED_MODELS = 8;
    private static final Map<String, ChatModel> MODEL_CACHE =
            new LinkedHashMap<>(4, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, ChatModel> eldest) {
                    return size() > MAX_CACHED_MODELS;
                }
            };

    private LangChain4jDocsAgent() {
    }

    static ChatModel resolveSharedModel(String baseUrl, String token, String modelName) {
        boolean responsesApi = AiAuthClient.isGptModel();
        String key = (responsesApi ? "responses|" : "chat|") + baseUrl + "|" + modelName + "|" + token;
        synchronized (MODEL_CACHE) {
            ChatModel existing = MODEL_CACHE.get(key);
            if (existing != null) {
                return existing;
            }
            ChatModel created;
            if (responsesApi) {
                created = OpenAiResponsesChatModel.builder()
                        .baseUrl(baseUrl)
                        .apiKey(token)
                        .modelName(modelName)
                        .build();
            } else {
                created = OpenAiChatModel.builder()
                        .baseUrl(baseUrl)
                        .apiKey(token)
                        .modelName(modelName)
                        .timeout(Duration.ofSeconds(180))
                        .maxRetries(1)
                        .build();
            }
            MODEL_CACHE.put(key, created);
            return created;
        }
    }

    public static DocsAgentResult ask(String question,
                                      List<HistoryTurn> history,
                                      Consumer<String> progressCallback,
                                      BooleanSupplier cancelledSupplier) throws Exception {
        return askWithLimits(question, history, progressCallback, cancelledSupplier, 20, 24);
    }

    static DocsAgentResult askWithLimits(String question,
                                         List<HistoryTurn> history,
                                         Consumer<String> progressCallback,
                                         BooleanSupplier cancelledSupplier,
                                         int maxRoundTrips,
                                         int maxSequentialTools) throws Exception {
        BooleanSupplier cancelled = cancelledSupplier != null ? cancelledSupplier : () -> false;
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("cancelled");
        }
        String token = AiAuthClient.getApiToken();
        if (!AiAuthClient.isLocalModel() && (token == null || token.isBlank())) {
            throw new IllegalStateException("API Key 未配置");
        }
        String effectiveToken = (token == null || token.isBlank()) ? "local" : token;
        String baseUrl = AiAuthClient.getApiBaseUrl();
        String modelName = AiAuthClient.getModel();

        ChatModel model = resolveSharedModel(baseUrl, effectiveToken, modelName);

        Path docsDir = DEFAULT_DOCS_DIR;
        String extraDirCfg = ConfigManager.getProperty("AI_EXTRA_DOCS_DIR", "");
        Path extraDocsDir = (extraDirCfg == null || extraDirCfg.isBlank())
                ? null : Paths.get(extraDirCfg.trim());

        List<String> progressTrace = Collections.synchronizedList(new ArrayList<>());
        Consumer<String> tracedProgress = msg -> {
            if (msg != null && !msg.isBlank()) {
                synchronized (progressTrace) {
                    progressTrace.add(msg);
                    while (progressTrace.size() > 60) {
                        progressTrace.remove(0);
                    }
                }
            }
            if (progressCallback != null) {
                progressCallback.accept(msg);
            }
        };

        DocsAgentFileTools fileTools = new DocsAgentFileTools(
                docsDir, extraDocsDir, tracedProgress, cancelled);
        DatabaseReadOnlyTools dbTools = new DatabaseReadOnlyTools(tracedProgress, cancelled);
        SshReadOnlyTools sshTools = new SshReadOnlyTools(tracedProgress, cancelled);

        ChatMemory chatMemory = MessageWindowChatMemory.withMaxMessages(160);
        seedHistory(chatMemory, history);

        DocsAgentAssistant assistant = AiServices.builder(DocsAgentAssistant.class)
                .chatModel(model)
                .systemMessage(SYSTEM_PROMPT)
                .chatMemory(chatMemory)
                .tools(fileTools, dbTools, sshTools)
                .maxToolCallingRoundTrips(maxRoundTrips)
                .maxSequentialToolsInvocations(maxSequentialTools)
                .toolExecutionErrorHandler((error, context) -> {
                    if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()
                            || error instanceof InterruptedIOException) {
                        throw new CancellationException("cancelled");
                    }
                    return ToolExecutionErrorHandler.sendExceptionMessageToLlm().handle(error, context);
                })
                .toolArgumentsErrorHandler(ToolArgumentsErrorHandler.sendExceptionMessageToLlm())
                .build();

        String rawAnswer;
        try {
            rawAnswer = assistant.chat(question == null ? "" : question.trim());
        } catch (Exception e) {
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()
                    || e instanceof CancellationException) {
                throw new CancellationException("cancelled");
            }
            if (!isToolRoundTripLimitError(e)) {
                throw e;
            }
            String combinedDigest = (dbTools.toolDigestText() + "\n" + sshTools.toolDigestText()).trim();
            rawAnswer = summarizeAfterToolLimit(model, question,
                    combinedDigest, snapshotProgress(progressTrace));
        }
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

    static boolean isToolRoundTripLimitError(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            String msg = cur.getMessage();
            if (msg == null) continue;
            String lower = msg.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("tool calling round trips")
                    || lower.contains("maxtoolcallingroundtrips")
                    || lower.contains("maxsequentialtoolsinvocations")
                    || (lower.contains("exceeded") && lower.contains("tool"))) {
                return true;
            }
        }
        return false;
    }

    private static String summarizeAfterToolLimit(ChatModel model, String question,
                                                  String dbDigest, String progressDigest) {
        String prompt = "用户问题：" + (question == null ? "" : question)
                + "\n\n以下是本轮已经实际执行过的工具结果摘要（这些是真实结果，不要编造除此之外的数据）：\n"
                + (dbDigest == null || dbDigest.isBlank() ? "（暂无数据库工具结果）" : dbDigest)
                + "\n最近工具执行进度记录：\n" + progressDigest
                + "\n\n注意：由于工具调用轮次已达上限，现在不能再调用任何工具。请直接基于上面已有结果给出对用户问题尽可能完整的结论："
                + "已查到的真实数据直接给出并注明样本/截断范围；尚未查到的信息如实说明已完成到哪一步、建议用户怎样补充问题（或给出可让用户自行执行的只读 SQL 文本）。";
        try {
            DocsAgentAssistant summaryAssistant = AiServices.builder(DocsAgentAssistant.class)
                    .chatModel(model)
                    .systemMessage("你负责在工具调用结束后根据已获取的真实结果整理最终答复。回答必须简洁准确、基于真实数据、中文表达，不得调用任何工具。")
                    .build();
            return summaryAssistant.chat(prompt);
        } catch (Exception summaryError) {
            StringBuilder fallback = new StringBuilder("本轮查询步骤较多，已停止继续调用工具。以下是已查询到的部分结果摘要，供参考：\n\n");
            if (dbDigest != null && !dbDigest.isBlank()) {
                String trimmed = dbDigest.length() > 6000 ? dbDigest.substring(0, 6000) + "…" : dbDigest;
                fallback.append(trimmed);
            } else {
                fallback.append(progressDigest);
            }
            return fallback.toString();
        }
    }

    private static String snapshotProgress(List<String> progressTrace) {
        StringBuilder sb = new StringBuilder();
        synchronized (progressTrace) {
            for (String line : progressTrace) {
                sb.append("- ").append(line).append("\n");
            }
        }
        return sb.toString();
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
