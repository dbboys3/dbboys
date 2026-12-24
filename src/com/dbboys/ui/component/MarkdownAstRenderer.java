package com.dbboys.ui.component;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.Emphasis;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;
import org.reactfx.util.Either;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * CommonMark AST -> RichTextFX GenericStyledArea 渲染器。
 * 文档预览与 AI 对话共用同一实现，通过 {@link Options} 控制文件名标题、标题编号和行距差异。
 * 约束：每个嵌入 Node（图片/表格/代码块）独占一个段落，不与其他 Node 或文字混排在同一段，保证布局稳定。
 */
public final class MarkdownAstRenderer {
    private static final Logger log = LogManager.getLogger(MarkdownAstRenderer.class);
    private static final Pattern BARE_URL_PATTERN = Pattern.compile(
            MarkdownAstSupport.bareUrlPatternSource(), Pattern.CASE_INSENSITIVE);

    public record Options(boolean showDocumentTitle, boolean numberHeadings, int lineSpacingPx) {
    }

    private record Piece(String text, String style, String imageUrl) {
        static Piece ofText(String text, String style) {
            return new Piece(text, style == null ? "" : style, null);
        }

        static Piece ofImage(String imageUrl) {
            return new Piece(null, "", imageUrl);
        }
    }

    private MarkdownAstRenderer() {
    }

    private static final class Session {
        final CustomGenericStyledArea area;
        final Options opts;
        boolean paragraphHasContent;

        Session(CustomGenericStyledArea area, Options opts) {
            this.area = area;
            this.opts = opts;
        }

        /** 懒分隔：仅在后面还有内容要写时才补段落换行，末尾自然不留空段，也无需 replaceText。 */
        void breakParagraph() {
            if (paragraphHasContent) {
                area.appendText("\n");
                paragraphHasContent = false;
            }
        }

        void writeSegment(String text, String style) {
            if (text == null || text.isEmpty()) {
                return;
            }
            area.append(Either.left(text), style == null ? "" : style);
            paragraphHasContent = true;
        }

        void writeNode(javafx.scene.Node node) {
            // 每个嵌入节点单独占一段，不与其它文字或节点共享段落
            breakParagraph();
            area.append(Either.right(node), "");
            paragraphHasContent = true;
            breakParagraph();
        }
    }

    public static void render(CustomGenericStyledArea area, String markdown, Options options) {
        Options opts = options != null ? options : new Options(true, true, 10);
        org.commonmark.node.Document doc = MarkdownAstSupport.parse(markdown);
        Session session = new Session(area, opts);

        if (opts.showDocumentTitle()) {
            File file = area.markdownFile;
            String fileName = file != null ? file.getName() : "";
            int dotIndex = fileName.lastIndexOf('.');
            String title = dotIndex > 0 ? fileName.substring(0, dotIndex) : fileName;
            if (!title.isEmpty()) {
                area.append(Either.left(title), "title");
                area.appendText("\n");
            }
        }

        for (Node child = doc.getFirstChild(); child != null; child = child.getNext()) {
            renderBlock(session, child, 0, false);
        }
        session.breakParagraph();

        int spacing = opts.lineSpacingPx();
        if (spacing > 0) {
            int paragraphCount = area.getParagraphs().size();
            for (int i = 0; i < paragraphCount; i++) {
                area.setParagraphStyle(i, "-fx-line-spacing: " + spacing + "px");
            }
        }
    }

    private static void renderBlock(Session session, Node node, int listDepth, boolean inQuote) {
        if (node instanceof Paragraph paragraph) {
            String prefix = inQuote ? "│ " : "";
            renderParagraphWithImages(session, paragraph, prefix, inQuote ? "blockquote" : "");
            return;
        }
        if (node instanceof Heading heading) {
            session.breakParagraph();
            int level = Math.max(1, Math.min(6, heading.getLevel()));
            String text = MarkdownAstSupport.plainText(heading).strip();
            if (session.opts.numberHeadings()) {
                text = nextHeadingNumber(session.area.headingCounters, level) + " " + text;
            }
            session.writeSegment(text, "heading-" + level);
            session.breakParagraph();
            return;
        }
        if (node instanceof FencedCodeBlock fenced) {
            appendCodeBlock(session, MarkdownAstSupport.stripTrailingNewline(fenced.getLiteral()));
            return;
        }
        if (node instanceof IndentedCodeBlock indented) {
            appendCodeBlock(session, MarkdownAstSupport.stripTrailingNewline(indented.getLiteral()));
            return;
        }
        if (node instanceof TableBlock table) {
            List<List<String>> rows = MarkdownAstSupport.tableRows(table);
            if (!rows.isEmpty()) {
                session.breakParagraph();
                try {
                    session.writeNode(session.area.createTableView(rows));
                } catch (Exception e) {
                    log.error("Render markdown table failed", e);
                    for (List<String> row : rows) {
                        session.writeSegment(String.join(" | ", row), "");
                        session.breakParagraph();
                    }
                }
            }
            return;
        }
        if (node instanceof BulletList || node instanceof OrderedList) {
            renderList(session, node, listDepth, inQuote);
            return;
        }
        if (node instanceof BlockQuote) {
            for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
                renderBlock(session, child, listDepth, true);
            }
            return;
        }
        if (node instanceof ThematicBreak) {
            session.breakParagraph();
            session.writeSegment("────────────────────────────", "blockquote");
            session.breakParagraph();
            return;
        }
        if (node instanceof HtmlBlock html) {
            String literal = MarkdownAstSupport.stripTrailingNewline(html.getLiteral()).strip();
            if (!literal.isEmpty()) {
                session.breakParagraph();
                session.writeSegment(literal, "");
                session.breakParagraph();
            }
            return;
        }

        String fallback = MarkdownAstSupport.plainText(node).strip();
        if (!fallback.isEmpty()) {
            session.breakParagraph();
            session.writeSegment(fallback, inQuote ? "blockquote" : "");
            session.breakParagraph();
        }
    }

    private static void renderList(Session session, Node listNode, int listDepth, boolean inQuote) {
        session.breakParagraph();
        boolean ordered = listNode instanceof OrderedList;
        int number = ordered ? ((OrderedList) listNode).getStartNumber() : 1;
        String indent = "  ".repeat(Math.min(listDepth, 12));
        String baseStyle = inQuote ? "blockquote" : "";
        for (Node child = listNode.getFirstChild(); child != null; child = child.getNext()) {
            if (!(child instanceof ListItem)) {
                continue;
            }
            String marker = ordered ? (number++ + ". ") : "• ";
            boolean firstBlockInItem = true;
            for (Node itemChild = child.getFirstChild(); itemChild != null; itemChild = itemChild.getNext()) {
                if (itemChild instanceof Paragraph paragraph) {
                    String prefix = indent + (firstBlockInItem ? marker : "  ") + (inQuote ? "│ " : "");
                    renderParagraphWithImages(session, paragraph, prefix, baseStyle);
                    firstBlockInItem = false;
                } else if (itemChild instanceof BulletList || itemChild instanceof OrderedList) {
                    renderList(session, itemChild, listDepth + 1, inQuote);
                    firstBlockInItem = false;
                } else {
                    renderBlock(session, itemChild, listDepth, inQuote);
                    firstBlockInItem = false;
                }
            }
        }
    }

    /** 把含图片的段落拆成若干纯文本段与“每段一张图”的独立段，图片前后文字均保留且不共用段落。 */
    private static void renderParagraphWithImages(Session session, Paragraph paragraph,
                                                   String prefixText, String baseStyle) {
        session.breakParagraph();
        List<Piece> pieces = new ArrayList<>();
        for (Node child = paragraph.getFirstChild(); child != null; child = child.getNext()) {
            collectInline(child, baseStyle, pieces);
        }

        List<Piece> textRun = new ArrayList<>();
        boolean prefixUsed = false;
        for (Piece piece : pieces) {
            if (piece.imageUrl() != null) {
                flushTextRun(session, textRun, prefixUsed ? "" : prefixText, baseStyle);
                prefixUsed = true;
                session.writeNode(session.area.createImageNode(piece.imageUrl()));
            } else {
                textRun.add(piece);
            }
        }
        flushTextRun(session, textRun, prefixUsed ? "" : prefixText, baseStyle);
    }

    private static void flushTextRun(Session session, List<Piece> run, String prefixText, String prefixStyle) {
        boolean hasNonBlankText = false;
        for (Piece p : run) {
            if (p.text() != null && !p.text().isBlank()) {
                hasNonBlankText = true;
                break;
            }
        }
        if (hasNonBlankText || !prefixText.isEmpty()) {
            if (!prefixText.isEmpty()) {
                session.writeSegment(prefixText, prefixStyle);
            }
            for (Piece p : run) {
                session.writeSegment(p.text(), p.style());
            }
            session.breakParagraph();
        }
        run.clear();
    }

    private static void collectInline(Node node, String style, List<Piece> out) {
        if (node instanceof Text text) {
            collectTextWithBareLinks(text.getLiteral(), style, out);
            return;
        }
        if (node instanceof Link link) {
            String dest = link.getDestination() == null ? "" : link.getDestination().trim();
            String label = MarkdownAstSupport.plainText(link).replace('\n', ' ').strip();
            if (label.isEmpty()) {
                label = dest;
            }
            if (!label.isEmpty()) {
                out.add(Piece.ofText(label, dest.isEmpty() ? style : linkTag(dest)));
            }
            return;
        }
        if (node instanceof Image image) {
            String dest = image.getDestination() == null ? "" : image.getDestination().trim();
            if (!dest.isEmpty()) {
                out.add(Piece.ofImage(dest));
            }
            return;
        }
        if (node instanceof Code code) {
            out.add(Piece.ofText(code.getLiteral(), mergeStyle(style, "code-inline")));
            return;
        }
        if (node instanceof StrongEmphasis strong) {
            for (Node c = strong.getFirstChild(); c != null; c = c.getNext()) {
                collectInline(c, mergeStyle(style, "bold"), out);
            }
            return;
        }
        if (node instanceof Emphasis emphasis) {
            for (Node c = emphasis.getFirstChild(); c != null; c = c.getNext()) {
                collectInline(c, mergeStyle(style, "italic"), out);
            }
            return;
        }
        if (node instanceof SoftLineBreak) {
            out.add(Piece.ofText(" ", style));
            return;
        }
        if (node instanceof HardLineBreak) {
            out.add(Piece.ofText("\n", style));
            return;
        }
        if (node instanceof HtmlInline html) {
            out.add(Piece.ofText(html.getLiteral(), style));
            return;
        }
        if (node instanceof FencedCodeBlock || node instanceof IndentedCodeBlock || node instanceof Paragraph) {
            return;
        }
        for (Node c = node.getFirstChild(); c != null; c = c.getNext()) {
            collectInline(c, style, out);
        }
    }

    private static void collectTextWithBareLinks(String literal, String style, List<Piece> out) {
        if (literal == null || literal.isEmpty()) {
            return;
        }
        Matcher matcher = BARE_URL_PATTERN.matcher(literal);
        int lastEnd = 0;
        while (matcher.find()) {
            String rawMatch = matcher.group();
            String url = MarkdownAstSupport.trimTrailingUrlEnd(rawMatch);
            if (url.length() < "http://".length() + 1) {
                continue;
            }
            if (matcher.start() > lastEnd) {
                out.add(Piece.ofText(literal.substring(lastEnd, matcher.start()), style));
            }
            out.add(Piece.ofText(url, linkTag(url)));
            if (rawMatch.length() > url.length()) {
                out.add(Piece.ofText(rawMatch.substring(url.length()), style));
            }
            lastEnd = matcher.end();
        }
        if (lastEnd < literal.length()) {
            out.add(Piece.ofText(literal.substring(lastEnd), style));
        }
    }

    private static void appendCodeBlock(Session session, String code) {
        if (code == null || code.isBlank()) {
            return;
        }
        CustomInfoCodeArea codeArea = session.area.createCodeBlockArea(code);
        session.writeNode(codeArea);
    }

    private static String nextHeadingNumber(int[] counters, int level) {
        int index = Math.max(0, Math.min(5, level - 1));
        counters[index]++;
        for (int i = index + 1; i < counters.length; i++) {
            counters[i] = 0;
        }
        StringBuilder number = new StringBuilder();
        for (int i = 0; i <= index; i++) {
            if (counters[i] > 0) {
                if (number.length() > 0) {
                    number.append('.');
                }
                number.append(counters[i]);
            }
        }
        return number.append('.').toString();
    }

    private static String mergeStyle(String base, String extra) {
        if (base == null || base.isEmpty()) {
            return extra;
        }
        if (base.contains(extra)) {
            return base;
        }
        return base + " " + extra;
    }

    private static String linkTag(String url) {
        return "link:" + url;
    }
}
