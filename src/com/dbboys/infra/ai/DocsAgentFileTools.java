package com.dbboys.infra.ai;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.hslf.usermodel.HSLFSlide;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.sl.usermodel.GroupShape;
import org.apache.poi.sl.usermodel.Shape;
import org.apache.poi.sl.usermodel.TableShape;
import org.apache.poi.sl.usermodel.TextShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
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
    private static final long MAX_PDF_FILE_BYTES = 100L * 1024 * 1024;
    private static final long MAX_PPT_FILE_BYTES = 80L * 1024 * 1024;
    private static final long MAX_EXCEL_FILE_BYTES = 50L * 1024 * 1024;
    private static final int MAX_EXCEL_ROWS_PER_SHEET = 50_000;
    private static final int MAX_EXCEL_TOTAL_TEXT_CHARS = 5_000_000;
    private static final int MAX_CACHED_BINARY_DOCS = 8;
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
    private final Path extraRoot;
    private final Consumer<String> progressListener;
    private final BooleanSupplier cancelledSupplier;
    private final Set<String> readPaths = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Set<String> searchPaths = Collections.synchronizedSet(new LinkedHashSet<>());
    /** 单次问答内缓存已解析的大文件（PDF/PPT/Excel）行文本；小文本不缓存避免全目录扫描挤掉缓存。 */
    private final Map<String, CachedDoc> binaryDocCache = new HashMap<>();

    public DocsAgentFileTools(Path docsRoot,
                              Consumer<String> progressListener,
                              BooleanSupplier cancelledSupplier) {
        this(docsRoot, null, progressListener, cancelledSupplier);
    }

    public DocsAgentFileTools(Path docsRoot,
                              Path extraDocsDir,
                              Consumer<String> progressListener,
                              BooleanSupplier cancelledSupplier) {
        this.docsRoot = normalizeRoot(docsRoot);
        Path extra = (extraDocsDir == null || extraDocsDir.toString().isBlank())
                ? null : normalizeRoot(extraDocsDir);
        if (extra != null && (!Files.isDirectory(extra) || extra.equals(this.docsRoot))) {
            extra = null;
        }
        this.extraRoot = extra;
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
        try {
            String p = relativePath.trim().replace('\\', '/');
            while (p.startsWith("./")) {
                p = p.substring(2);
            }
            Path resolved = resolveForRead(p);
            return resolved != null && resolved.startsWith(docsRoot)
                    || resolved != null && extraRoot != null && resolved.startsWith(extraRoot)
                    ? resolved : null;
        } catch (Exception e) {
            return null;
        }
    }

    @Tool("在文档目录中搜索文件正文（支持 Markdown、TXT、Word（doc/docx）、PPT（ppt/pptx）、Excel（xls/xlsx）、HTML 和 PDF 手册/错误码手册），返回命中文件的相对路径、命中行数及带行号的片段。")
    public String searchFiles(
            @P(name = "keywords", value = "搜索关键词，多个关键词用逗号分隔，如 \"锁超时,DEADLOCK_TIMEOUT\"；字面量匹配，不区分大小写") String keywords,
            @P(name = "subdir", value = "可选的子目录路径；不传或传 . 表示同时搜索默认 docs 目录和附加目录（如有）。可用 docs/ 或 extra/ 前缀限定某个目录", required = false) String subdir,
            @P(name = "maxFiles", value = "最多返回多少个文件，默认 8，范围 1~20", required = false) Integer maxFiles) {
        try {
            if (isCancelled()) {
                return cancelledJson();
            }
            List<String> terms = parseKeywords(keywords);
            if (terms.isEmpty()) {
                return errorJson("关键词不能为空，请传入 1~6 个关键词（用逗号分隔）");
            }
            List<Path> dirs = resolveSearchDirs(subdir);
            if (dirs.isEmpty()) {
                return errorJson("子目录不存在或超出检索目录范围: " + (subdir == null ? "" : subdir));
            }
            int limit = maxFiles == null ? 8 : Math.max(1, Math.min(20, maxFiles));
            notifyProgress("正在搜索文档关键词：" + String.join("、", terms));

            List<FileHits> hits = new ArrayList<>();
            int[] scanned = {0};
            Set<String> visitedFileKeys = new HashSet<>();
            List<String> keywordsLower = new ArrayList<>();
            for (String t : terms) {
                keywordsLower.add(t.toLowerCase(Locale.ROOT));
            }
            for (Path dir : dirs) {
                collectHitsForDir(dir, keywordsLower, hits, visitedFileKeys, scanned);
            }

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

    @Tool("按行读取文档原文（支持 .md/.txt/.doc/.docx/.ppt/.pptx/.xls/.xlsx/.html/.pdf；PDF 带 --- 第 N 页 ---、PPT 带 --- 幻灯片 N ---、Excel 带 --- 工作表: 名称 --- 标记，Excel 每行按单元格用 | 分隔），返回带行号的文本和总行数。若 hasMore=true 可用 nextStartLine 继续读取后续内容。")
    public String readFile(
            @P(name = "path", value = "文件路径，直接原样传入 searchFiles 或 listFiles 返回的 path（形如 docs/... 或 extra/...）") String path,
            @P(name = "startLine", value = "起始行号（从 1 开始），默认 1", required = false) Integer startLine,
            @P(name = "maxLines", value = "最多读取行数，默认 120，最大 200", required = false) Integer maxLines) {
        try {
            if (isCancelled()) {
                return cancelledJson();
            }
            if (path == null || path.isBlank()) {
                return errorJson("path 参数不能为空");
            }
            Path file = resolveForRead(path);
            if (file == null || !Files.isRegularFile(file) || !isSupportedTextFile(file)) {
                return errorJson("文件不存在或不在支持的文档类型内（支持 .md/.txt/.doc/.docx/.ppt/.pptx/.xls/.xlsx/.html/.pdf）: " + path);
            }
            int from = startLine == null ? 1 : Math.max(1, startLine);
            int maxL = maxLines == null ? 120 : Math.max(10, Math.min(200, maxLines));

            String fileName = file.getFileName() != null ? file.getFileName().toString() : path;
            notifyProgress("正在阅读文档：" + fileName + (from > 1 ? "（从第 " + from + " 行）" : ""));

            CachedDoc cached = loadDoc(file);
            String[] lines = cached.lines();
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
            if (cached.pageCount() > 0) {
                String fnLower = fileName.toLowerCase(Locale.ROOT);
                boolean isPpt = fnLower.endsWith(".ppt") || fnLower.endsWith(".pptx");
                boolean isExcel = fnLower.endsWith(".xls") || fnLower.endsWith(".xlsx");
                obj.put(isPpt ? "totalSlides" : (isExcel ? "totalSheets" : "totalPages"), cached.pageCount());
            }
            if (!cached.hasContent()) {
                obj.put("note", cached.pageCount() > 0
                        ? "该文档页/幻灯片未提取到文字内容（可能内容主要为图片或纯图形）"
                        : "文件内容为空");
            }
            obj.put("content", sb.toString().trim());
            return obj.toString();
        } catch (Exception e) {
            return errorJson("读取文件失败 (" + path + "): " + safeMessage(e));
        }
    }

    @Tool("列出可检索目录下的文件相对路径清单（默认 docs 目录和附加目录都会列出），可按子目录和文件名关键词过滤。用于不知道文档确切名称时浏览目录定位文件。")
    public String listFiles(
            @P(name = "subdir", value = "可选的子目录路径，不传或传 . 列出全部可检索目录；可加 docs/ 或 extra/ 前缀限定", required = false) String subdir,
            @P(name = "nameFilter", value = "可选的文件名或路径过滤词（不区分大小写），不需要过滤则不传", required = false) String nameFilter) {
        try {
            if (isCancelled()) {
                return cancelledJson();
            }
            List<Path> dirs = resolveSearchDirs(subdir);
            if (dirs.isEmpty()) {
                return errorJson("子目录不存在或超出检索目录范围: " + (subdir == null ? "" : subdir));
            }
            String filterLower = nameFilter == null ? "" : nameFilter.trim().toLowerCase(Locale.ROOT);
            notifyProgress("正在浏览文档目录" + (filterLower.isEmpty() ? "" : "（筛选：" + nameFilter.trim() + "）"));

            java.util.TreeSet<String> allSet = new java.util.TreeSet<>();
            int[] scanned = {0};
            for (Path dir : dirs) {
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
                                allSet.add(rel);
                            }
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) {
                        return FileVisitResult.CONTINUE;
                    }
                });
            }
            List<String> all = new ArrayList<>(allSet);
            String dirLabel = (subdir == null || subdir.isBlank() || ".".equals(subdir.trim()))
                    ? (extraRoot != null ? "docs + extra" : "docs") : subdir;

            JSONArray files = new JSONArray(all.size() > 250 ? 250 : all.size());
            for (int i = 0; i < all.size() && i < 250; i++) {
                files.put(all.get(i));
            }
            JSONObject obj = new JSONObject()
                    .put("directory", dirLabel)
                    .put("totalMatchedFiles", all.size())
                    .put("truncated", all.size() > files.length())
                    .put("files", files);
            trimJsonArrayToFit(obj, files, MAX_TOOL_JSON_CHARS);
            return obj.toString();
        } catch (Exception e) {
            return errorJson("列出文件失败: " + safeMessage(e));
        }
    }

    private void collectHitsForDir(Path dir, List<String> keywordsLower, List<FileHits> hits,
                                   Set<String> visitedFileKeys, int[] scanned) throws IOException {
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
                if (isCancelled() || scanned[0] >= MAX_VISITED_FILES) {
                    return FileVisitResult.TERMINATE;
                }
                if (!isSupportedTextFile(file)) {
                    return FileVisitResult.CONTINUE;
                }
                String fileKey = file.toAbsolutePath().normalize().toString();
                if (!visitedFileKeys.add(fileKey)) {
                    return FileVisitResult.CONTINUE;
                }
                scanned[0]++;
                try {
                    CachedDoc doc = loadDoc(file);
                    if (doc.lines().length == 0) {
                        return FileVisitResult.CONTINUE;
                    }
                    String[] lines = doc.lines();
                    String[] lowerLines = doc.lowerLines();
                    JSONArray snippets = new JSONArray();
                    int hitLines = 0;
                    for (int i = 0; i < lines.length; i++) {
                        String lower = lowerLines[i];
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
                        hits.add(new FileHits(relativeToRoot(file), hitLines, snippets));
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
    }

    private List<Path> resolveSearchDirs(String subdir) {
        Set<Path> result = new LinkedHashSet<>();
        String p = subdir == null ? "" : subdir.trim().replace('\\', '/');
        if (p.isEmpty() || ".".equals(p)) {
            result.add(docsRoot);
            if (extraRoot != null) {
                result.add(extraRoot);
            }
            return new ArrayList<>(result);
        }
        if (p.equals("docs")) {
            addIfDirectory(result, docsRoot);
            return new ArrayList<>(result);
        }
        if (p.startsWith("docs/")) {
            addIfDirectory(result, resolveUnderRoot(docsRoot, p.substring(5)));
            return new ArrayList<>(result);
        }
        if (p.equals("extra")) {
            if (extraRoot != null) {
                addIfDirectory(result, extraRoot);
            }
            return new ArrayList<>(result);
        }
        if (p.startsWith("extra/")) {
            if (extraRoot != null) {
                addIfDirectory(result, resolveUnderRoot(extraRoot, p.substring(6)));
            }
            return new ArrayList<>(result);
        }
        // 不带根前缀的子目录名：尝试在各根下查找同名子目录
        addIfDirectory(result, resolveUnderRoot(docsRoot, p));
        if (extraRoot != null) {
            addIfDirectory(result, resolveUnderRoot(extraRoot, p));
        }
        return new ArrayList<>(result);
    }

    private static void addIfDirectory(Set<Path> target, Path candidate) {
        if (candidate != null && Files.isDirectory(candidate)) {
            target.add(candidate);
        }
    }

    private Path resolveForRead(String relativePath) throws IOException {
        String p = relativePath == null ? "" : relativePath.trim();
        if (p.startsWith("docs/")) {
            return resolveUnderRoot(docsRoot, p.substring(5));
        }
        if (p.startsWith("extra/")) {
            return extraRoot != null ? resolveUnderRoot(extraRoot, p.substring(6)) : null;
        }
        Path inDocs = resolveUnderRoot(docsRoot, p);
        if (inDocs != null && Files.isRegularFile(inDocs)) {
            return inDocs;
        }
        Path inExtra = extraRoot != null ? resolveUnderRoot(extraRoot, p) : null;
        if (inExtra != null && Files.isRegularFile(inExtra)) {
            return inExtra;
        }
        return inDocs != null ? inDocs : inExtra;
    }

    private Path resolveUnderRoot(Path root, String subPath) {
        if (root == null) {
            return null;
        }
        String p = subPath == null ? "" : subPath.trim();
        if (p.startsWith("/") || p.startsWith("\\") || p.contains(":") || p.startsWith("~")) {
            return null;
        }
        Path resolved = root.resolve(p).normalize().toAbsolutePath();
        if (!resolved.startsWith(root)) {
            return null;
        }
        try {
            Path real = resolved.toRealPath();
            return real.startsWith(root) ? real : null;
        } catch (IOException notExists) {
            return resolved;
        }
    }

    /** 返回带根前缀的展示路径：默认 docs 目录为 docs/...，附加目录为 extra/...（模型原样回传给 readFile 即可）。 */
    private String relativeToRoot(Path file) {
        Path abs = file.toAbsolutePath().normalize();
        if (abs.startsWith(docsRoot)) {
            return "docs/" + docsRoot.relativize(abs).toString().replace('\\', '/');
        }
        if (extraRoot != null && abs.startsWith(extraRoot)) {
            return "extra/" + extraRoot.relativize(abs).toString().replace('\\', '/');
        }
        return abs.toString().replace('\\', '/');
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
                || name.endsWith(".txt") || name.endsWith(".doc") || name.endsWith(".docx")
                || name.endsWith(".xls") || name.endsWith(".xlsx")
                || name.endsWith(".html") || name.endsWith(".htm")
                || name.endsWith(".pdf")
                || name.endsWith(".ppt") || name.endsWith(".pptx");
    }

    private CachedDoc loadDoc(Path file) throws Exception {
        String lowerName = file.getFileName().toString().toLowerCase(Locale.ROOT);
        boolean isPdf = lowerName.endsWith(".pdf");
        boolean isPpt = lowerName.endsWith(".ppt") || lowerName.endsWith(".pptx");
        boolean isExcel = lowerName.endsWith(".xls") || lowerName.endsWith(".xlsx");
        if (!isPdf && !isPpt && !isExcel) {
            return CachedDoc.of(splitLines(readText(file)), 0);
        }
        String key = file.toAbsolutePath().normalize().toString();
        synchronized (binaryDocCache) {
            CachedDoc cached = binaryDocCache.get(key);
            if (cached != null) {
                return cached;
            }
        }
        String docName = file.getFileName() != null ? file.getFileName().toString() : key;
        if (isPdf) {
            notifyProgress("正在解析 PDF 手册（首次提取文本需数秒）：" + docName);
        } else if (isPpt) {
            notifyProgress("正在解析 PPT 演示文稿：" + docName);
        } else {
            notifyProgress("正在解析 Excel 表格：" + docName);
        }
        DocumentLines docLines;
        if (isPdf) {
            docLines = extractPdf(file);
        } else if (isPpt) {
            docLines = extractPptLines(file);
        } else {
            docLines = extractExcelLines(file);
        }
        CachedDoc created = CachedDoc.of(docLines.lines(), docLines.pageCount());
        synchronized (binaryDocCache) {
            if (binaryDocCache.size() < MAX_CACHED_BINARY_DOCS) {
                binaryDocCache.put(key, created);
            }
        }
        return created;
    }

    private static DocumentLines extractExcelLines(Path file) throws Exception {
        long size = Files.size(file);
        if (size > MAX_EXCEL_FILE_BYTES) {
            throw new IOException("Excel 文件过大（" + (size / 1024 / 1024) + "MB），超出读取上限");
        }
        List<String> lines = new ArrayList<>();
        int sheetCount;
        boolean truncated = false;
        int totalChars = 0;

        try (InputStream in = Files.newInputStream(file); Workbook workbook = WorkbookFactory.create(in)) {
            sheetCount = workbook.getNumberOfSheets();
            DataFormatter formatter = new DataFormatter();
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();

            outer:
            for (int s = 0; s < sheetCount; s++) {
                Sheet sheet = workbook.getSheetAt(s);
                if (sheet == null) {
                    continue;
                }
                String sheetName = sheet.getSheetName() == null ? String.valueOf(s + 1) : sheet.getSheetName().trim();
                lines.add("--- 工作表: " + sheetName + " ---");
                totalChars += sheetName.length() + 30;

                int sheetRowCount = 0;
                for (Row row : sheet) {
                    if (row == null || ++sheetRowCount > MAX_EXCEL_ROWS_PER_SHEET) {
                        truncated = true;
                        break;
                    }
                    int first = row.getFirstCellNum();
                    int last = row.getLastCellNum();
                    if (first < 0 || last <= first) {
                        continue;
                    }
                    // 避免被格式化到很右侧的空列（如 16384 列）拖慢：每行最多扫描前 100 列
                    int endCol = Math.min(last, first + 100);
                    StringBuilder rowText = new StringBuilder();
                    for (int c = first; c < endCol; c++) {
                        Cell cell = row.getCell(c);
                        if (cell == null) {
                            continue;
                        }
                        String value = formatCellText(cell, formatter, evaluator);
                        if (value.isEmpty()) {
                            continue;
                        }
                        if (rowText.length() > 0) {
                            rowText.append(" | ");
                        }
                        rowText.append(value);
                    }
                    String rowStr = rowText.toString();
                    if (!rowStr.isBlank()) {
                        lines.add(rowStr);
                        totalChars += rowStr.length();
                        if (totalChars > MAX_EXCEL_TOTAL_TEXT_CHARS) {
                            truncated = true;
                            break outer;
                        }
                    }
                }
            }
        }
        if (truncated) {
            lines.add("--- 注意：Excel 内容超出单次提取行数或长度上限，超出部分未包含 ---");
        }
        return new DocumentLines(lines.toArray(new String[0]), sheetCount);
    }

    private static String formatCellText(Cell cell, DataFormatter formatter, FormulaEvaluator evaluator) {
        String raw;
        try {
            raw = formatter.formatCellValue(cell, evaluator);
        } catch (Exception evalError) {
            try {
                raw = formatter.formatCellValue(cell);
            } catch (Exception ignored) {
                raw = cell.toString();
            }
        }
        return raw == null ? "" : raw.replaceAll("\\s+", " ").trim();
    }

    private static DocumentLines extractPptLines(Path file) throws Exception {
        long size = Files.size(file);
        if (size > MAX_PPT_FILE_BYTES) {
            throw new IOException("PPT 文件过大（" + (size / 1024 / 1024) + "MB），超出读取上限");
        }
        List<String> lines = new ArrayList<>();
        String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
        int slideCount = 0;
        if (lower.endsWith(".pptx")) {
            try (InputStream in = Files.newInputStream(file); XMLSlideShow ppt = new XMLSlideShow(in)) {
                List<XSLFSlide> slides = ppt.getSlides();
                slideCount = slides.size();
                for (int i = 0; i < slides.size(); i++) {
                    lines.add("--- 幻灯片 " + (i + 1) + " ---");
                    List<String> slideLines = new ArrayList<>();
                    collectShapeTexts(slides.get(i).getShapes(), slideLines);
                    addNonBlankLines(lines, slideLines);
                }
            }
        } else {
            try (InputStream in = Files.newInputStream(file); HSLFSlideShow ppt = new HSLFSlideShow(in)) {
                List<HSLFSlide> slides = ppt.getSlides();
                slideCount = slides.size();
                for (int i = 0; i < slides.size(); i++) {
                    lines.add("--- 幻灯片 " + (i + 1) + " ---");
                    List<String> slideLines = new ArrayList<>();
                    collectShapeTexts(slides.get(i).getShapes(), slideLines);
                    addNonBlankLines(lines, slideLines);
                }
            }
        }
        return new DocumentLines(lines.toArray(new String[0]), slideCount);
    }

    private static void collectShapeTexts(List<? extends Shape<?, ?>> shapes, List<String> out) {
        if (shapes == null) {
            return;
        }
        for (Shape<?, ?> shape : shapes) {
            if (shape instanceof GroupShape<?, ?> group) {
                collectShapeTexts(group.getShapes(), out);
            } else if (shape instanceof TableShape<?, ?> table) {
                int rows = table.getNumberOfRows();
                int cols = table.getNumberOfColumns();
                for (int r = 0; r < rows; r++) {
                    StringBuilder rowText = new StringBuilder();
                    for (int c = 0; c < cols; c++) {
                        String cell = "";
                        try {
                            String cellText = table.getCell(r, c).getText();
                            cell = cellText == null ? "" : cellText.replaceAll("\\s+", " ").trim();
                        } catch (Exception ignored) {
                            // 空单元格
                        }
                        if (rowText.length() > 0) {
                            rowText.append(" | ");
                        }
                        rowText.append(cell);
                    }
                    if (!rowText.toString().isBlank()) {
                        out.add(rowText.toString());
                    }
                }
            } else if (shape instanceof TextShape<?, ?> textShape) {
                String text = textShape.getText();
                if (text != null && !text.isBlank()) {
                    for (String line : text.split("\\r?\\n")) {
                        if (!line.isBlank()) {
                            out.add(line.strip());
                        }
                    }
                }
            }
        }
    }

    private static void addNonBlankLines(List<String> target, List<String> lines) {
        for (String line : lines) {
            if (line != null && !line.isBlank()) {
                target.add(line);
            }
        }
    }

    private static DocumentLines extractPdf(Path file) throws Exception {
        long size = Files.size(file);
        if (size > MAX_PDF_FILE_BYTES) {
            throw new IOException("PDF 文件过大（" + (size / 1024 / 1024) + "MB），超出读取上限");
        }
        List<String> lines = new ArrayList<>();
        int pageCount;
        try (PDDocument doc = Loader.loadPDF(Files.readAllBytes(file))) {
            pageCount = doc.getNumberOfPages();
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            stripper.setPageEnd("\f");
            String full = stripper.getText(doc);
            String[] pages = full.split("\f", -1);
            for (int p = 1; p <= pageCount; p++) {
                lines.add("--- 第 " + p + " 页 ---");
                if (p - 1 < pages.length) {
                    for (String rawLine : pages[p - 1].split("\\r?\\n")) {
                        String clean = rawLine.strip();
                        if (!clean.isEmpty()) {
                            lines.add(clean);
                        }
                    }
                }
            }
        }
        return new DocumentLines(lines.toArray(new String[0]), pageCount);
    }

    private static String readText(Path file) throws Exception {
        long size = Files.size(file);
        if (size > MAX_FILE_BYTES) {
            throw new IOException("文件过大（" + (size / 1024 / 1024) + "MB），超出读取上限");
        }
        String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".doc")) {
            try (InputStream in = Files.newInputStream(file); WordExtractor extractor = new WordExtractor(in)) {
                return extractor.getText();
            }
        }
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

    private record DocumentLines(String[] lines, int pageCount) {}

    private record CachedDoc(String[] lines, String[] lowerLines, int pageCount, boolean hasContent) {
        static CachedDoc of(String[] lines, int pageCount) {
            String[] lower = new String[lines.length];
            boolean content = false;
            for (int i = 0; i < lines.length; i++) {
                lower[i] = lines[i].toLowerCase(Locale.ROOT);
                if (!lines[i].startsWith("--- ") && !lines[i].isBlank()) {
                    content = true;
                }
            }
            return new CachedDoc(lines, lower, pageCount, pageCount == 0 ? lines.length > 0 : content);
        }
    }
}
