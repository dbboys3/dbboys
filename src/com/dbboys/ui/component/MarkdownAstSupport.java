package com.dbboys.ui.component;

import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableHead;
import org.commonmark.ext.gfm.tables.TableBody;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Node;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Markdown AST 解析与纯文本/路径工具：不含 JavaFX 依赖，解析结果交给 {@link MarkdownAstRenderer} 渲染。
 */
public final class MarkdownAstSupport {
    public static final List<org.commonmark.Extension> EXTENSIONS = List.of(TablesExtension.create());
    private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();
    private static final Pattern BARE_URL_PATTERN = Pattern.compile("https?://[^\\s<>\\[\\]\"]+", Pattern.CASE_INSENSITIVE);

    private MarkdownAstSupport() {
    }

    public static org.commonmark.node.Document parse(String markdown) {
        return (org.commonmark.node.Document) PARSER.parse(markdown == null ? "" : markdown);
    }

    /** 行内节点提取纯文本：代码取原文，软换行变空格，HtmlInline（如 &lt;funcname&gt;）保留字面文本。 */
    public static String plainText(Node node) {
        if (node == null) {
            return "";
        }
        if (node instanceof Text text) {
            return text.getLiteral();
        }
        if (node instanceof Code code) {
            return code.getLiteral();
        }
        if (node instanceof SoftLineBreak) {
            return " ";
        }
        if (node instanceof HardLineBreak) {
            return "\n";
        }
        if (node instanceof HtmlInline html) {
            return html.getLiteral();
        }
        if (node instanceof HtmlBlock html) {
            return html.getLiteral();
        }
        if (node instanceof FencedCodeBlock code) {
            return stripTrailingNewline(code.getLiteral());
        }
        if (node instanceof IndentedCodeBlock code) {
            return stripTrailingNewline(code.getLiteral());
        }
        StringBuilder sb = new StringBuilder();
        appendChildPlainText(node, sb);
        return sb.toString();
    }

    private static void appendChildPlainText(Node parent, StringBuilder sb) {
        for (Node child = parent.getFirstChild(); child != null; child = child.getNext()) {
            sb.append(plainText(child));
        }
    }

    public static List<List<String>> tableRows(TableBlock table) {
        List<List<String>> rows = new ArrayList<>();
        if (table == null) {
            return rows;
        }
        for (Node child = table.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof TableHead || child instanceof TableBody) {
                collectRowsFromContainer(child, rows);
            }
        }
        int maxCols = 0;
        for (List<String> row : rows) {
            maxCols = Math.max(maxCols, row.size());
        }
        for (List<String> row : rows) {
            while (row.size() < maxCols) {
                row.add("");
            }
        }
        return rows;
    }

    private static void collectRowsFromContainer(Node container, List<List<String>> rows) {
        for (Node rowNode = container.getFirstChild(); rowNode != null; rowNode = rowNode.getNext()) {
            if (!(rowNode instanceof TableRow)) {
                continue;
            }
            List<String> row = new ArrayList<>();
            for (Node cellNode = rowNode.getFirstChild(); cellNode != null; cellNode = cellNode.getNext()) {
                if (cellNode instanceof TableCell cell) {
                    row.add(plainText(cell).trim());
                }
            }
            rows.add(row);
        }
    }

    public static String stripTrailingNewline(String s) {
        if (s == null) {
            return "";
        }
        int end = s.length();
        if (end > 0 && s.charAt(end - 1) == '\n') {
            end--;
            if (end > 0 && s.charAt(end - 1) == '\r') {
                end--;
            }
        }
        return s.substring(0, end);
    }

    public static boolean isHttpUrl(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    public static String bareUrlPatternSource() {
        return BARE_URL_PATTERN.pattern();
    }

    public static Pattern bareUrlPattern() {
        return BARE_URL_PATTERN;
    }

    /** 去掉裸 URL 末尾误吞的标点与未配对右括号（如中文句号、逗号，或正文括号闭合符）。 */
    public static String trimTrailingUrlEnd(String candidate) {
        if (candidate == null || candidate.isEmpty()) {
            return candidate == null ? "" : candidate;
        }
        int end = candidate.length();
        while (end > 0) {
            char c = candidate.charAt(end - 1);
            if (isTrailingPunctuation(c)) {
                end--;
                continue;
            }
            if (c == ')' && countChar(candidate, '(', end) < countChar(candidate, ')', end)) {
                end--;
                continue;
            }
            break;
        }
        return candidate.substring(0, end);
    }

    private static boolean isTrailingPunctuation(char c) {
        return ".,;:!?，。；：！？、…'\"*_】》」』".indexOf(c) >= 0;
    }

    private static int countChar(String s, char c, int length) {
        int n = 0;
        for (int i = 0; i < length; i++) {
            if (s.charAt(i) == c) {
                n++;
            }
        }
        return n;
    }

    /**
     * 将 Markdown 链接/图片目标解析为绝对本地路径（相对路径按 md 所在目录解析，而不是按进程工作目录）。
     * 网络链接、mailto 或纯页内锚点返回 null。
     */
    public static Path resolveLocalPath(File markdownFile, String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String url = rawUrl.trim();
        if (url.length() >= 2 && url.startsWith("<") && url.endsWith(">")) {
            url = url.substring(1, url.length() - 1).trim();
        }
        if (url.isEmpty() || isHttpUrl(url)) {
            return null;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("mailto:") || url.startsWith("#")) {
            return null;
        }
        String decoded = percentDecode(url);
        try {
            if (lower.startsWith("file:")) {
                try {
                    return Paths.get(URI.create(decoded)).toAbsolutePath().normalize();
                } catch (Exception ignored) {
                    decoded = decoded.substring("file:".length()).replaceFirst("^//+", "/");
                }
            }
            int hashIdx = decoded.indexOf('#');
            if (hashIdx >= 0) {
                decoded = decoded.substring(0, hashIdx);
            }
            if (decoded.isBlank()) {
                return null;
            }
            Path p = Paths.get(decoded);
            if (p.isAbsolute()) {
                return p.normalize();
            }
            Path baseDir = null;
            if (markdownFile != null) {
                baseDir = markdownFile.getAbsoluteFile().toPath().getParent();
            }
            if (baseDir == null) {
                baseDir = Paths.get("").toAbsolutePath().normalize();
            }
            return baseDir.resolve(p).normalize().toAbsolutePath();
        } catch (Exception e) {
            return null;
        }
    }

    public static String percentDecode(String value) {
        if (value == null || value.indexOf('%') < 0) {
            return value;
        }
        StringBuilder out = new StringBuilder(value.length());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%' && i + 2 < value.length()) {
                int hi = Character.digit(value.charAt(i + 1), 16);
                int lo = Character.digit(value.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    bytes.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            flushPercentBytes(out, bytes);
            out.append(c);
        }
        flushPercentBytes(out, bytes);
        return out.toString();
    }

    private static void flushPercentBytes(StringBuilder out, ByteArrayOutputStream bytes) {
        if (bytes.size() > 0) {
            out.append(bytes.toString(StandardCharsets.UTF_8));
            bytes.reset();
        }
    }
}
