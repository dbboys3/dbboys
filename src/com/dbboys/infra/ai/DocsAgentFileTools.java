package com.dbboys.infra.ai;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * 供 LangChain4j 调用的本地只读文档工具：直接读取 docs 目录磁盘文件（不依赖预建索引）。
 * 所有方法内部捕获异常并返回合法 JSON 字符串，避免单次工具异常中断整个 Agent 循环。
 */
public final class DocsAgentFileTools {
    private static final long MAX_FILE_BYTES = 15L * 1024 * 1024;
    private static final int MAX_VISITED_FILES = 5000;
    private static final int MAX_TOOL_JSON_CHARS = 7000;
    private static final int MAX_READ_CHARS = 7500;
    private static final int MAX_SNIPPET_LINE_CHARS = 200;
    private static final int MAX_READ_LINE_CHARS = 1000;

    private static final Pattern HTML_BLOCK_TAGS = Pattern.compile(
            "(?i)</?(p|div|br|li|tr|h[1-6]|section|article|pre|table)[^>]*>", Pattern.DOTALL);
    private static final Pattern HTML_SCRIPT_STYLE = Pattern.compile(
            "(?is)<(script|style)[^>]*>.*?</\\1>");
    private static final Pattern HTML_ANY_TAG = Pattern.compile("<[^>]+>");

    private final Path docsRoot;
    private final Consumer<String> progressListener;
    private final BooleanSupplier cancelledSupplier;
    private final Set<String> readPaths = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Set<String> searchPaths = Collections.synchronizedSet(new LinkedHashSet<>());

    public DocsAgentFileTools(Path docsRoot,
                              Consumer<String> progressListener,
                              BooleanSupplier cancelledSupplier) {
        this.docsRoot = normalizeRoot(docsRoot);
        this.progressListener = progressListener;
        this.cancelledSupplier = cancelledSupplier != null ? cancelledSupplier : () -> false;
    }

    private static Path normalizeRoot(Path root) {
        Path abs = (root != null ? root : Paths.get("docs")).toAbsolutePath().normalize();
        try {
            return abs.toRealPath();
        } catch (IOException e) {
            return abs;
        }
    }

    /** 优先返回 Agent 实际 read_file 读过的文档，其次返回搜索命中靠前的文档。 */
    public List<String> getReferenceRelativePaths() {
        List<String> result = new ArrayList<>();
        synchronized (readPaths) {
            result.addAll(readPaths);
        }
        if (result.isEmpty()) {
            synchronized (searchPaths) {
                result.addAll(searchPaths);
            }
        }
        int max = result.size() > 8 ? 8 : result.size();
        return result.subList(0, max);
    }

    public Path resolveAbsoluteFromRelative(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return null;
        }
        return docsRoot.resolve(relativePath).normalize();
    }

    @Tool("在文档目录中搜索文件正文，返回命中文件的相对路径、命中行数及带行号的片段。适用于先找到相关文档和行号。")
    public String searchFiles(
            @P(name = "keywords", value = "搜索关键词，多个关键词用逗号分隔，如 \"锁超时,DEADLOCK_TIMEOUT\"；字面量匹配，不区分大小写") String keywords,
            @P(name = "subdir", value = "可选的子目录相对路径，不传或传 . 表示整个文档目录", required = false) String subdir,
            @P(name = "maxFiles", value = "最多返回多少个文件，默认 8，范围 1~20", required = false) Integer maxFiles) {
        try {
            if (isCancelled()) {
                return cancelledJson();
            }
            List<String> terms = parseKeywords(keywords);
            if (terms.isEmpty()) {
                return errorJson("关键词不能为空，请传入 1~6 个关键词（用逗号分隔）");
            }
            Path dir = resolveSafe(subdir);
            if (dir == null || !Files.isDirectory(dir)) {
                return errorJson("子目录不存在或超出文档目录范围: " + (subdir == null ? "" : subdir));
            }
            int limit = maxFiles == null ? 8 : Math.max(1, Math.min(20, maxFiles));
            notifyProgress("正在搜索文档关键词：" + String.join("、", terms));

            List<FileHits> hits = new ArrayList<>();
            int[] scanned = {0};
            List<String> keywordsLower = new ArrayList<>();
            for (String t : terms) {
                keywordsLower.add(t.toLowerCase(Locale.ROOT));
            }

            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                    if (isCancelled()) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (!d.equals(dir) && d.getFileName() != null
                            && d.getFileName().toString().startsWith(".")) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (isCancelled()) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (scanned[0] >= MAX_VISITED_FILES) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (!isSupportedTextFile(file)) {
                        return FileVisitResult.CONTINUE;
                    }
                    scanned[0]++;
                    try {
                        String content = readText(file);
                        if (content == null || content.isEmpty()) {
                            return FileVisitResult.CONTINUE;
                        }
                        String[] lines = splitLines(content);
                        JSONArray snippets = new JSONArray();
                        int hitLines = 0;
                        for (int i = 0; i < lines.length; i++) {
                            String lower = lines[i].toLowerCase(Locale.ROOT);
                            boolean matched = false;
                            for (String kw : keywordsLower) {
                                if (lower.contains(kw)) {
                                    matched = true;
                                    break;
                                }
                            }
                            if (matched) {
                                hitLines++;
                                if (snippets.length() < 4) {
                                    snippets.put(new JSONObject()
                                            .put("line", i + 1)
                                            .put("text", truncate(lines[i].trim(), MAX_SNIPPET_LINE_CHARS)));
                                }
                            }
                        }
                        if (hitLines > 0) {
                            String rel = relativeToRoot(file);
                            hits.add(new FileHits(rel, hitLines, snippets));
                        }
                    } catch (Exception ignored) {
                        // 单个文件读取失败不影响其他文件
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });

            hits.sort(Comparator.comparingInt(FileHits::hitCount).reversed()
                    .thenComparing(FileHits::path));

            JSONArray results = new JSONArray();
            int limitCount = Math.min(limit, hits.size());
            for (int i = 0; i < limitCount; i++) {
                FileHits h = hits.get(i);
                searchPaths.add(h.path);
                results.put(new JSONObject()
                        .put("path", h.path)
                        .put("hitCount", h.hitCount)
                        .put("snippets", h.snippets));
            }
            boolean truncated = hits.size() > results.length();

            JSONObject obj = new JSONObject()
                    .put("totalMatchedFiles", hits.size())
                    .put("returnedFiles", results.length())
                    .put("truncated", truncated)
                    .put("results", results);
            trimJsonArrayToFit(obj, results, MAX_TOOL_JSON_CHARS);
            return obj.toString();
        } catch (Exception e) {
            return errorJson("搜索文档失败: " + safeMessage(e));
        }
    }

    @Tool("按行读取文档原文（支持 .md/.txt/.docx/.html），返回带行号的文本和总行数。若 hasMore=true 可增大 startLine 继续读取后续内容。")
    public String readFile(
            @P(name = "path", value = "文档文件相对路径，必须来自 searchFiles 或 listFiles 的返回结果") String path,
            @P(name = "startLine", value = "起始行号（从 1 开始），默认 1", required = false) Integer startLine,
            @P(name = "maxLines", value = "最多读取行数，默认 120，最大 200", required = false) Integer maxLines) {
        try {
            if (isCancelled()) {
                return cancelledJson();
            }
            if (path == null || path.isBlank()) {
                return errorJson("path 参数不能为空");
            }
            Path file = resolveSafe(path);
            if (file == null || !Files.isRegularFile(file) || !isSupportedTextFile(file)) {
                return errorJson("文件不存在或不在支持的文档类型内（支持 .md/.txt/.docx/.html）: " + path);
            }
            int from = startLine == null ? 1 : Math.max(1, startLine);
            int maxL = maxLines == null ? 120 : Math.max(10, Math.min(200, maxLines));

            String fileName = file.getFileName() != null ? file.getFileName().toString() : path;
            notifyProgress("正在阅读文档：" + fileName + (from > 1 ? "（从第 " + from + " 行）" : ""));

            String[] lines = splitLines(readText(file));
            int totalLines = lines.length;
            if (totalLines == 0 || from > totalLines) {
                return new JSONObject()
                        .put("path", relativeToRoot(file))
                        .put("startLine", from)
                        .put("endLine", Math.max(0, from - 1))
                        .put("totalLines", totalLines)
                        .put("hasMore", false)
                        .put("content", "")
                        .toString();
            }

            StringBuilder sb = new StringBuilder();
            int endLine = from - 1;
            int lastToRead = Math.min(totalLines, from + maxL - 1);
            for (int i = from; i <= lastToRead; i++) {
                String row = i + ": " + truncate(lines[i - 1], MAX_READ_LINE_CHARS) + "\n";
                if (sb.length() + row.length() > MAX_READ_CHARS && endLine >= from) {
                    break;
                }
                sb.append(row);
                endLine = i;
            }
            boolean hasMore = endLine < totalLines;
            String rel = relativeToRoot(file);
            if (!hasMore || endLine >= from) {
                readPaths.add(rel);
            }
            JSONObject obj = new JSONObject()
                    .put("path", rel)
                    .put("startLine", from)
                    .put("endLine", endLine)
                    .put("totalLines", totalLines)
                    .put("hasMore", hasMore);
            if (hasMore) {
                obj.put("nextStartLine", endLine + 1);
            }
            obj.put("content", sb.toString().trim());
            return obj.toString();
        } catch (Exception e) {
            return errorJson("读取文件失败 (" + path + "): " + safeMessage(e));
        }
    }

    @Tool("列出文档目录下的文件相对路径清单，可按子目录和文件名关键词过滤。用于不知道文档确切名称时浏览目录定位文件。")
    public String listFiles(
            @P(name = "subdir", value = "可选的子目录相对路径，默认列出整个文档目录", required = false) String subdir,
            @P(name = "nameFilter", value = "可选的文件名或路径过滤词（不区分大小写），不需要过滤则不传", required = false) String nameFilter) {
        try {
            if (isCancelled()) {
                return cancelledJson();
            }
            Path dir = resolveSafe(subdir);
            if (dir == null || !Files.isDirectory(dir)) {
                return errorJson("子目录不存在或超出文档目录范围: " + (subdir == null ? "" : subdir));
            }
            String filterLower = nameFilter == null ? "" : nameFilter.trim().toLowerCase(Locale.ROOT);
            notifyProgress("正在浏览文档目录" + (filterLower.isEmpty() ? "" : "（筛选：" + nameFilter.trim() + "）"));

            List<String> all = new ArrayList<>();
            int[] scanned = {0};
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                    if (!d.equals(dir) && d.getFileName() != null
                            && d.getFileName().toString().startsWith(".")) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (scanned[0]++ >= MAX_VISITED_FILES * 2) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (isSupportedTextFile(file)) {
                        String rel = relativeToRoot(file);
                        if (filterLower.isEmpty() || rel.toLowerCase(Locale.ROOT).contains(filterLower)) {
                            all.add(rel);
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
            all.sort(String::compareTo);

            JSONArray files = new JSONArray(all.size() > 250 ? 250 : all.size());
            for (int i = 0; i < all.size() && i < 250; i++) {
                files.put(all.get(i));
            }
            JSONObject obj = new JSONObject()
                    .put("directory", relativeDirLabel(dir))
                    .put("totalMatchedFiles", all.size())
                    .put("truncated", all.size() > files.length())
                    .put("files", files);
            trimJsonArrayToFit(obj, files, MAX_TOOL_JSON_CHARS);
            return obj.toString();
        } catch (Exception e) {
            return errorJson("列出文件失败: " + safeMessage(e));
        }
    }

    private Path resolveSafe(String relativePath) throws IOException {
        String p = relativePath == null ? "" : relativePath.trim();
        if (p.isEmpty() || ".".equals(p)) {
            return docsRoot;
        }
        if (p.startsWith("/") || p.startsWith("\\") || p.contains(":") || p.startsWith("~")) {
            return null;
        }
        Path resolved = docsRoot.resolve(p).normalize().toAbsolutePath();
        if (!resolved.startsWith(docsRoot)) {
            return null;
        }
        try {
            Path real = resolved.toRealPath();
            return real.startsWith(docsRoot) ? real : null;
        } catch (IOException notExists) {
            return resolved.startsWith(docsRoot) ? resolved : null;
        }
    }

    private String relativeToRoot(Path file) {
        Path abs = file.toAbsolutePath().normalize();
        return docsRoot.relativize(abs).toString().replace('\\', '/');
    }

    private String relativeDirLabel(Path dir) {
        String rel = relativeToRoot(dir);
        return rel.isEmpty() ? "." : rel;
    }

    private static List<String> parseKeywords(String keywords) {
        List<String> result = new ArrayList<>();
        if (keywords == null || keywords.isBlank()) {
            return result;
        }
        for (String part : keywords.split("[,，;；\\n]+")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                result.add(truncate(t, 80));
            }
            if (result.size() >= 6) {
                break;
            }
        }
        return result;
    }

    static boolean isSupportedTextFile(Path file) {
        String name = file.getFileName() == null ? "" : file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".md") || name.endsWith(".markdown")
                || name.endsWith(".txt") || name.endsWith(".docx")
                || name.endsWith(".html") || name.endsWith(".htm");
    }

    private static String readText(Path file) throws Exception {
        long size = Files.size(file);
        if (size > MAX_FILE_BYTES) {
            throw new IOException("文件过大（" + (size / 1024 / 1024) + "MB），超出读取上限");
        }
        String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".docx")) {
            try (InputStream in = Files.newInputStream(file);
                 OPCPackage pkg = OPCPackage.open(in);
                 XWPFDocument doc = new XWPFDocument(pkg);
                 XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
                return extractor.getText();
            }
        }
        String raw = readTextWithEncodingFallback(file);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            return htmlToPlainText(raw);
        }
        return raw;
    }

    private static String readTextWithEncodingFallback(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, Charset.forName("GBK"));
        }
    }

    private static String htmlToPlainText(String html) {
        String s = HTML_SCRIPT_STYLE.matcher(html).replaceAll(" ");
        s = HTML_BLOCK_TAGS.matcher(s).replaceAll("\n");
        s = HTML_ANY_TAG.matcher(s).replaceAll("");
        s = s.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&amp;", "&");
        return s.replaceAll("\n[ \\t]*\n+", "\n");
    }

    private static String[] splitLines(String content) {
        if (content == null || content.isEmpty()) {
            return new String[0];
        }
        return content.split("\\r?\\n", -1);
    }

    private static void trimJsonArrayToFit(JSONObject obj, JSONArray arr, int maxChars) {
        while (obj.toString().length() > maxChars && arr.length() > 0) {
            arr.remove(arr.length() - 1);
            obj.put("truncated", true);
        }
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "…";
    }

    private static String safeMessage(Exception e) {
        return e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : e.getClass().getSimpleName();
    }

    private boolean isCancelled() {
        return cancelledSupplier.getAsBoolean() || Thread.currentThread().isInterrupted();
    }

    private void notifyProgress(String message) {
        if (progressListener != null && !isCancelled()) {
            try {
                progressListener.accept(message);
            } catch (Exception ignored) {
                // UI 状态回调异常不影响工具执行
            }
        }
    }

    private static String errorJson(String message) {
        return new JSONObject().put("error", message).toString();
    }

    private static String cancelledJson() {
        return new JSONObject().put("cancelled", true).toString();
    }

    private record FileHits(String path, int hitCount, JSONArray snippets) {}
}
