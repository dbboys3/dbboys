package com.dbboys.test;

import com.dbboys.ui.component.MarkdownAstSupport;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableHead;
import org.commonmark.node.Code;
import org.commonmark.node.Image;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.Text;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class MarkdownAstSupportTest {

    @Test
    public void gfmTableAlignmentAndEscapedPipe() {
        String md = "| 参数 | 说明 | 值 |\n"
                + "| :--- | :---: | ---: |\n"
                + "| lock_wait | b \\| c | 10 |\n"
                + "| timeout | 中文 | 20 |\n";
        Node doc = MarkdownAstSupport.parse(md);
        TableBlock table = null;
        for (Node child = doc.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof TableBlock t) {
                table = t;
                break;
            }
        }
        Assert.assertTrue(table != null, "table should be parsed as GFM TableBlock");
        List<List<String>> rows = MarkdownAstSupport.tableRows(table);
        Assert.assertEquals(3, rows.size(), "separator row must not become a data row");
        Assert.assertEquals(3, rows.get(0).size(), "header column count");
        Assert.assertEquals("b | c", rows.get(1).get(1), "escaped pipe inside cell must not split column");

        TableHead head = (TableHead) table.getFirstChild();
        Node firstRow = head.getFirstChild();
        TableCell secondHeader = (TableCell) firstRow.getFirstChild().getNext();
        Assert.assertEquals(TableCell.Alignment.CENTER, secondHeader.getAlignment(), "colon alignment parsed");
    }

    @Test
    public void htmlLikePlaceholdersPreserved() {
        String md = "参数 <funcname>、<table-name>、<groupId> 与 <username> 说明。";
        Node doc = MarkdownAstSupport.parse(md);
        Paragraph p = (Paragraph) doc.getFirstChild();
        String text = MarkdownAstSupport.plainText(p);
        Assert.assertTrue(text.contains("<funcname>"), "funcname literal preserved: " + text);
        Assert.assertTrue(text.contains("<table-name>"), "table-name literal preserved: " + text);
        Assert.assertTrue(text.contains("<groupId>"), "groupId literal preserved: " + text);
        Assert.assertTrue(text.contains("<username>"), "username literal preserved: " + text);
    }

    @Test
    public void codeContentNotParsedAsTableOrInlineFormat() {
        String md = "```sql\n| a | b |\n|---|---|\n| 1 | 2 |\n**not bold**\n```\n\n行内 `**code**` 代码\n";
        Node doc = MarkdownAstSupport.parse(md);
        int tableCount = 0;
        for (Node child = doc.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof TableBlock) {
                tableCount++;
            }
        }
        Assert.assertEquals(0, tableCount, "table-like lines inside code fence must stay code");

        Paragraph p = (Paragraph) doc.getLastChild();
        Code inlineCode = null;
        for (Node c = p.getFirstChild(); c != null; c = c.getNext()) {
            if (c instanceof Code code) {
                inlineCode = code;
                break;
            }
        }
        Assert.assertTrue(inlineCode != null, "inline code node present");
        Assert.assertEquals("**code**", inlineCode.getLiteral(), "code span keeps literal asterisks");
    }

    @Test
    public void imageLineKeepsSurroundingText() {
        Node doc = MarkdownAstSupport.parse("前置说明 ![示意图](img/a.png) 后置说明\n");
        Paragraph p = (Paragraph) doc.getFirstChild();
        boolean hasImage = false;
        for (Node c = p.getFirstChild(); c != null; c = c.getNext()) {
            if (c instanceof Image) {
                hasImage = true;
            }
        }
        Assert.assertTrue(hasImage, "image node present in paragraph");
        String plain = MarkdownAstSupport.plainText(p);
        Assert.assertTrue(plain.contains("前置说明") && plain.contains("后置说明"),
                "text around inline image must be kept: " + plain);
    }

    @Test
    public void referenceMarkdownLinkWithSpacesAndParensParsesAsLink() {
        String target = "E:/docs/新建文件夹/GBase 8s V8.8 M兼容SQL手册(1).pdf";
        String title = "GBase 8s V8.8 M兼容SQL手册(1).pdf";
        Node doc = MarkdownAstSupport.parse("1. [" + title + "](<" + target + ">)\n");
        org.commonmark.node.Link found = null;
        for (Node n = doc.getFirstChild(); n != null && found == null; n = n.getNext()) {
            for (Node c = n.getFirstChild(); c != null && found == null; c = c.getNext()) {
                if (c instanceof Paragraph p) {
                    for (Node inline = p.getFirstChild(); inline != null; inline = inline.getNext()) {
                        if (inline instanceof org.commonmark.node.Link l) {
                            found = l;
                            break;
                        }
                    }
                } else {
                    for (Node gc = c.getFirstChild(); gc != null; gc = gc.getNext()) {
                        if (gc instanceof Paragraph p) {
                            for (Node inline = p.getFirstChild(); inline != null; inline = inline.getNext()) {
                                if (inline instanceof org.commonmark.node.Link l) {
                                    found = l;
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        }
        Assert.assertTrue(found != null, "reference markdown link with spaces must parse as Link node");
        Assert.assertEquals(target, found.getDestination(), "link destination preserved with spaces and parens");
        Assert.assertEquals(title, MarkdownAstSupport.plainText(found), "link label is filename");
    }

    @Test
    public void bareUrlTrailingPunctuation() {
        Assert.assertEquals("https://example.com/doc(1).pdf",
                MarkdownAstSupport.trimTrailingUrlEnd("https://example.com/doc(1).pdf。"), "trim Chinese full stop");
        Assert.assertEquals("https://example.com/a",
                MarkdownAstSupport.trimTrailingUrlEnd("https://example.com/a)"), "trim unbalanced close paren");
        Assert.assertEquals("https://example.com/a(1)",
                MarkdownAstSupport.trimTrailingUrlEnd("https://example.com/a(1)"), "keep balanced close paren");
    }

    @Test
    public void localPathResolutionRelativeToMarkdownFile() throws Exception {
        Path dir = Files.createTempDirectory("md-path-test");
        try {
            Path sub = Files.createDirectories(dir.resolve("sub"));
                Path md = sub.resolve("doc.md");
            Files.writeString(md, "# test");
            Path img = MarkdownAstSupport.resolveLocalPath(md.toFile(), "../img/my%20pic.png");
            Assert.assertEquals(dir.resolve("img").resolve("my pic.png").toAbsolutePath().normalize(), img,
                    "relative image path resolved against md directory");
            Assert.assertTrue(img.isAbsolute(), "resolved image path absolute");
            Path link = MarkdownAstSupport.resolveLocalPath(md.toFile(), "other.md#章节");
            Assert.assertEquals(sub.resolve("other.md").toAbsolutePath().normalize(), link, "anchor stripped for local link");
            Assert.assertTrue(MarkdownAstSupport.resolveLocalPath(md.toFile(), "https://example.com/a") == null,
                    "http link is not local file");
            Assert.assertTrue(MarkdownAstSupport.resolveLocalPath(md.toFile(), "#top") == null,
                    "pure anchor is not local file");
            Assert.assertEquals("a+b 中.md", MarkdownAstSupport.percentDecode("a+b%20%E4%B8%AD.md"),
                    "percent decode keeps plus and decodes UTF-8");
        } finally {
            try (var walk = Files.walk(dir)) {
                for (Path p : walk.sorted((a, b) -> b.compareTo(a)).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }
}
