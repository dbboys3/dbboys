package com.dbboys.dialect.gbase8s.inspection;

import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRow;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * 将 {@link InspectionReport} 渲染为 Word（docx）报告，基于 Apache POI XWPF。
 * 优先加载 classpath 中的巡检报告模板（/inspection/gbase8s_report_template.docx，
 * 含封面、版权、目录及各小节表格），采用“只改巡检数据内容、不改表格格式”的填充方式：
 * 环境说明/巡检记录按项填值，总体结论和各检查表替换数据行（克隆模板行格式），
 * 内嵌数据表替换样例数据行。模板缺失时回退为空白文档生成。
 */
public final class InspectionDocxReport {
    private static final Logger log = LogManager.getLogger(InspectionDocxReport.class);

    private static final String FONT = "Microsoft YaHei";
    private static final String TEMPLATE_PATH = "/inspection/gbase8s_report_template.docx";
    /** “关注”文字颜色 rgb(247,150,70) */
    private static final String COLOR_ATTENTION = "F79646";
    /** “异常”文字颜色（红） */
    private static final String COLOR_ABNORMAL = "FF0000";

    private InspectionDocxReport() {
    }

    public static void generate(InspectionReport report, Path output) throws IOException {
        try (InputStream in = InspectionDocxReport.class.getResourceAsStream(TEMPLATE_PATH)) {
            if (in != null) {
                try (XWPFDocument doc = new XWPFDocument(in)) {
                    fillTemplate(doc, report);
                    try (OutputStream out = Files.newOutputStream(output)) {
                        doc.write(out);
                    }
                }
                return;
            }
        }
        // 模板缺失：回退为空白文档生成
        try (XWPFDocument doc = new XWPFDocument()) {
            generateScratch(doc, report);
            try (OutputStream out = Files.newOutputStream(output)) {
                doc.write(out);
            }
        }
    }

    /**
     * 用本机安装的 Microsoft Word（COM 自动化）后台打开文档刷新目录等域并保存，
     * 避免打开文档时弹出“是否更新域”提示。Word 不可用或执行失败返回 false。
     * Word 保存时会按内容重算各表 tblGrid 列宽（单元格 tcW 不变），
     * 导致总体结论等表格列宽偏离模板，故刷新前快照 tblGrid，刷新后恢复。
     */
    public static boolean refreshFieldsWithWord(Path docxPath) {
        List<List<Long>> gridSnapshot = snapshotTableGrids(docxPath);
        String path = docxPath.toAbsolutePath().toString().replace("'", "''");
        String script = "$word = New-Object -ComObject Word.Application; "
                + "$word.Visible = $false; "
                + "$doc = $word.Documents.Open('" + path + "'); "
                + "foreach ($toc in $doc.TablesOfContents) { $toc.Update() }; "
                + "$doc.Save(); "
                + "$doc.Close(); "
                + "$word.Quit()";
        try {
            Process process = new ProcessBuilder(
                    "powershell", "-NoProfile", "-NonInteractive", "-Command", script)
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(120, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            if (process.exitValue() != 0) {
                return false;
            }
            restoreTableGrids(docxPath, gridSnapshot);
            return true;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return false;
        }
    }

    /** 快照文档所有顶层表格的 tblGrid 列宽（dxa） */
    private static List<List<Long>> snapshotTableGrids(Path docxPath) {
        try (InputStream in = Files.newInputStream(docxPath);
             XWPFDocument doc = new XWPFDocument(in)) {
            List<List<Long>> grids = new ArrayList<>();
            for (XWPFTable table : doc.getTables()) {
                List<Long> cols = new ArrayList<>();
                if (table.getCTTbl().getTblGrid() != null) {
                    for (org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblGridCol col
                            : table.getCTTbl().getTblGrid().getGridColList()) {
                        cols.add(col.getW() == null ? -1L
                                : new java.math.BigInteger(col.getW().toString()).longValue());
                    }
                }
                grids.add(cols);
            }
            return grids;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    /** 把快照的 tblGrid 列宽写回文档，撤销 Word 保存时的列宽重算 */
    private static void restoreTableGrids(Path docxPath, List<List<Long>> snapshot) {
        if (snapshot == null) {
            return;
        }
        try (InputStream in = Files.newInputStream(docxPath);
             XWPFDocument doc = new XWPFDocument(in)) {
            List<XWPFTable> tables = doc.getTables();
            boolean changed = false;
            for (int i = 0; i < tables.size() && i < snapshot.size(); i++) {
                List<Long> cols = snapshot.get(i);
                org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblGrid grid =
                        tables.get(i).getCTTbl().getTblGrid();
                if (grid == null || cols.isEmpty() || grid.sizeOfGridColArray() != cols.size()) {
                    continue;
                }
                for (int c = 0; c < cols.size(); c++) {
                    if (cols.get(c) < 0) {
                        continue;
                    }
                    long current = grid.getGridColArray(c).getW() == null ? -1L
                            : new java.math.BigInteger(
                                    grid.getGridColArray(c).getW().toString()).longValue();
                    if (current != cols.get(c)) {
                        grid.getGridColArray(c).setW(java.math.BigInteger.valueOf(cols.get(c)));
                        changed = true;
                    }
                }
            }
            if (changed) {
                try (OutputStream out = Files.newOutputStream(docxPath)) {
                    doc.write(out);
                }
            }
        } catch (Exception e) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
            // 恢复列宽失败不影响目录刷新结果
        }
    }

    // ==================== 模板填充模式 ====================

    private static void fillTemplate(XWPFDocument doc, InspectionReport report) {
        List<IBodyElement> elements = doc.getBodyElements();
        List<Integer> checkTableIndexes = new ArrayList<>();

        for (int i = 0; i < elements.size(); i++) {
            if (!(elements.get(i) instanceof XWPFTable table) || table.getNumberOfRows() == 0) {
                continue;
            }
            String firstCell = cellText(table.getRow(0).getCell(0));
            String secondCell = table.getRow(0).getTableCells().size() > 1
                    ? cellText(table.getRow(0).getCell(1)) : "";
            if ("检查项".equals(firstCell)) {
                checkTableIndexes.add(i);
            } else if ("序号".equals(firstCell) && "配置项".equals(secondCell)) {
                // 环境说明表按分析结果整表重建（行序与 HTML 一致，含实例名行）
                rebuildEnvTable(table, report.envRows);
            } else if ("序号".equals(firstCell) && "记录项".equals(secondCell)) {
                fillKeyValueTable(table, recordValueMap(report));
            } else if (firstCell.startsWith("总体结论")) {
                fillSummaryTable(table, report);
            }
        }

        // 检查表与报告小节按顺序一一配对
        List<InspectionReport.Section> sections = report.sections;
        for (int i = 0; i < checkTableIndexes.size() && i < sections.size(); i++) {
            XWPFTable table = (XWPFTable) doc.getBodyElements().get(checkTableIndexes.get(i));
            fillCheckTable(table, sections.get(i));
        }
    }

    /** 环境说明表：保留表头行，数据行按 report.envRows 整表重建（克隆模板行格式） */
    private static void rebuildEnvTable(XWPFTable table, List<String[]> envRows) {
        CTRow prototype = table.getNumberOfRows() > 1
                ? (CTRow) table.getRow(1).getCtRow().copy() : null;
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr donor = findRprDonor(table);
        while (table.getNumberOfRows() > 1) {
            table.removeRow(1);
        }
        for (String[] values : envRows) {
            addClonedRow(table, prototype, values, null, donor);
        }
    }

    /** 环境说明/巡检记录：按“配置项/记录项”名称匹配填充“配置/记录内容”列 */
    private static void fillKeyValueTable(XWPFTable table, Map<String, String> values) {
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr donor = findRprDonor(table);
        for (int r = 1; r < table.getNumberOfRows(); r++) {
            XWPFTableRow row = table.getRow(r);
            if (row.getTableCells().size() < 3) {
                continue;
            }
            String name = cellText(row.getCell(1));
            String value = values.get(name);
            if (value != null) {
                setCellText(row.getCell(2), value, null, donor);
            }
        }
    }

    private static Map<String, String> recordValueMap(InspectionReport report) {
        Map<String, String> map = new HashMap<>();
        for (String[] row : report.recordRows) {
            if (row.length >= 3) {
                map.put(row[1], row[2]);
            }
        }
        return map;
    }

    /**
     * 总体结论表：r0 写总体结论；数据行的检查项以模板中的描述为准，
     * 按名称匹配填充检查记录/检查结论/建议，模板中没有匹配项的行删除；
     * 检查结论列只放 正常/关注/异常，具体结论文本并入检查记录列；关注/异常行文字着色。
     */
    private static void fillSummaryTable(XWPFTable table, InspectionReport report) {
        setCellText(table.getRow(0).getCell(0), "总体结论：" + report.overallConclusion);
        Map<String, InspectionReport.CheckItem> byName = new HashMap<>();
        Map<String, String> refByName = new HashMap<>();
        for (InspectionReport.Section s : report.sections) {
            if (s.check != null && s.check.inSummary) {
                byName.put(normalizeCheckName(s.check.name), s.check);
                refByName.put(normalizeCheckName(s.check.name), s.number);
            }
        }
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr donor = findRprDonor(table);
        for (int r = table.getNumberOfRows() - 1; r >= 2; r--) {
            XWPFTableRow row = table.getRow(r);
            String rowName = normalizeCheckName(cellText(row.getCell(0)));
            InspectionReport.CheckItem c = byName.get(rowName);
            if (c == null) {
                table.removeRow(r);
                continue;
            }
            // 有具体结论文本时检查记录只显示结论文本（如事务提交数），否则显示简短记录
            String record = c.conclusionText.isEmpty() ? c.summaryRecord() : c.conclusionText;
            String color = conclusionColor(c.conclusion);
            setCellText(row.getCell(1), record, color, donor);
            setCellText(row.getCell(2), c.conclusion.label, color, donor);
            if (row.getTableCells().size() > 3) {
                // 结论正常只写现有补充信息，关注/异常才追加参考章节
                setCellText(row.getCell(3),
                        c.conclusion == InspectionReport.Conclusion.NORMAL ? c.suggestion
                                : InspectionReport.supplement(c.suggestion, refByName.get(rowName)),
                        color, donor);
            }
            if (color != null) {
                setCellText(row.getCell(0), cellText(row.getCell(0)), color, donor);
            }
            unboldRow(row);
        }
    }

    /** 总体结论表填充内容不加粗 */
    private static void unboldRow(XWPFTableRow row) {
        for (XWPFTableCell cell : row.getTableCells()) {
            for (XWPFParagraph p : cell.getParagraphs()) {
                for (XWPFRun run : p.getRuns()) {
                    run.setBold(false);
                }
            }
        }
    }

    /** 检查项名称归一化：忽略“数据库/实例”前缀、空白和大小写差异 */
    private static String normalizeCheckName(String name) {
        return name == null ? "" : name.replace("数据库", "").replace("实例", "")
                .replaceAll("\\s+", "").toLowerCase();
    }

    private static String conclusionColor(InspectionReport.Conclusion conclusion) {
        return switch (conclusion) {
            case ATTENTION -> COLOR_ATTENTION;
            case ABNORMAL -> COLOR_ABNORMAL;
            default -> null;
        };
    }

    /** 填充单个检查表：检查项名称以模板为准，仅填检查记录（或内嵌数据表）和检查结论 */
    private static void fillCheckTable(XWPFTable table, InspectionReport.Section section) {
        if (table.getNumberOfRows() < 3 || table.getRow(0).getTableCells().size() < 2
                || section.check == null) {
            return;
        }
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr donor = findRprDonor(table);
        XWPFTableCell recordCell = table.getRow(1).getCell(1);
        // 移除检查记录行的固定行高，使单元格高度随内嵌表格内容自适应
        XWPFTableRow recordRow = table.getRow(1);
        if (recordRow.getCtRow().isSetTrPr()) {
            while (recordRow.getCtRow().getTrPr().sizeOfTrHeightArray() > 0) {
                recordRow.getCtRow().getTrPr().removeTrHeight(0);
            }
        }
        if (!recordCell.getTables().isEmpty()) {
            XWPFTable nested = recordCell.getTables().get(0);
            if (section.tableRows != null && !section.tableRows.isEmpty()) {
                fillDataTable(nested, section);
            } else {
                // 无数据：清空内嵌表的样例数据行，仅保留表头
                while (nested.getNumberOfRows() > 1) {
                    nested.removeRow(1);
                }
            }
        } else {
            setCellText(recordCell, section.check.record, null, donor);
        }
        setCellText(table.getRow(2).getCell(1), section.check.conclusionOutput(), null, donor);
    }

    /** 填充内嵌数据表：保留表头行与行格式，替换全部数据行 */
    private static void fillDataTable(XWPFTable table, InspectionReport.Section section) {
        // 浮动表格无法跨页断行，移除浮动定位使数据行可延续到下一页
        if (table.getCTTbl().getTblPr() != null && table.getCTTbl().getTblPr().isSetTblpPr()) {
            table.getCTTbl().getTblPr().unsetTblpPr();
        }
        // 表头内容级更名：上次使用大小 → 上次总大小
        for (XWPFTableCell cell : table.getRow(0).getTableCells()) {
            if ("上次使用大小".equals(cellText(cell))) {
                setCellText(cell, "上次总大小");
            }
        }
        CTRow prototype = table.getNumberOfRows() > 1
                ? (CTRow) table.getRow(1).getCtRow().copy() : null;
        while (table.getNumberOfRows() > 1) {
            table.removeRow(1);
        }
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr donor = findRprDonor(table);
        for (int i = 0; i < section.tableRows.size(); i++) {
            addClonedRow(table, prototype, section.tableRows.get(i),
                    section.attentionRows.contains(i) ? COLOR_ATTENTION : null, donor);
        }
    }

    /**
     * 克隆模板行格式追加一行并填入值；无原型行时新建普通行。
     * 注意必须先填充再 addRow：XWPFTable.addRow 将行 XML 拷贝进文档，
     * 挂接后再修改的只是游离副本，保存时会丢失。
     */
    private static XWPFTableRow addClonedRow(XWPFTable table, CTRow prototype, String[] values,
                                             String colorHex,
                                             org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr fallbackRpr) {
        XWPFTableRow row;
        if (prototype != null) {
            row = new XWPFTableRow((CTRow) prototype.copy(), table);
            fillRowCells(row, values, colorHex, fallbackRpr);
            table.addRow(row);
        } else {
            row = table.createRow();
            fillRowCells(row, values, colorHex, fallbackRpr);
        }
        return row;
    }

    private static void fillRowCells(XWPFTableRow row, String[] values, String colorHex,
                                     org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr fallbackRpr) {
        List<XWPFTableCell> cells = row.getTableCells();
        for (int c = 0; c < cells.size(); c++) {
            setCellText(cells.get(c), c < values.length ? values[c] : "", colorHex, fallbackRpr);
        }
    }

    /** 设置单元格文本（支持 \n 多行，逐行生成段落），保留第一个段落/第一个 run 的格式 */
    private static void setCellText(XWPFTableCell cell, String text) {
        setCellText(cell, text, null, null);
    }

    private static void setCellText(XWPFTableCell cell, String text, String colorHex) {
        setCellText(cell, text, colorHex, null);
    }

    private static void setCellText(XWPFTableCell cell, String text, String colorHex,
                                    org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr fallbackRpr) {
        String[] lines = (text == null ? "" : text).split("\n", -1);
        XWPFParagraph first = cell.getParagraphs().isEmpty()
                ? cell.addParagraph() : cell.getParagraphs().get(0);
        // 保留段落/run 格式作为后续行的格式样板
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr pprDonor =
                first.getCTP().isSetPPr() ? first.getCTP().getPPr() : null;
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr rprDonor =
                !first.getRuns().isEmpty() && first.getRuns().get(0).getCTR().isSetRPr()
                        ? first.getRuns().get(0).getCTR().getRPr() : fallbackRpr;
        while (cell.getParagraphs().size() > 1) {
            cell.removeParagraph(cell.getParagraphs().size() - 1);
        }
        writeLine(first, lines[0], rprDonor, colorHex);
        for (int i = 1; i < lines.length; i++) {
            XWPFParagraph np = cell.addParagraph();
            if (pprDonor != null) {
                np.getCTP().setPPr((org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr) pprDonor.copy());
            }
            writeLine(np, lines[i], rprDonor, colorHex);
        }
    }

    /** 在段落中写入一行文本：清空原有 run，复用第一个 run 的格式 */
    private static void writeLine(XWPFParagraph p, String line,
                                  org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr rprDonor,
                                  String colorHex) {
        for (int i = p.getRuns().size() - 1; i >= 1; i--) {
            p.removeRun(i);
        }
        XWPFRun run = p.getRuns().isEmpty() ? p.createRun() : p.getRuns().get(0);
        while (run.getCTR().sizeOfTArray() > 0) {
            run.getCTR().removeT(0);
        }
        if (rprDonor != null && !run.getCTR().isSetRPr()) {
            run.getCTR().setRPr((org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr) rprDonor.copy());
        }
        run.setText(line);
        if (colorHex != null) {
            run.setColor(colorHex);
        }
    }

    /** 表格默认字体样板：优先取数据行第一个带格式的 run，其次表头行 */
    private static org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr findRprDonor(XWPFTable table) {
        for (int pass = 0; pass < 2; pass++) {
            for (int r = 0; r < table.getNumberOfRows(); r++) {
                if (pass == 0 && r == 0) {
                    continue; // 先跳过表头行
                }
                for (XWPFTableCell cell : table.getRow(r).getTableCells()) {
                    for (XWPFParagraph p : cell.getParagraphs()) {
                        for (XWPFRun run : p.getRuns()) {
                            if (run.getCTR().isSetRPr()) {
                                // 立即复制，避免后续删除数据行后样板被游离
                                return (org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr)
                                        run.getCTR().getRPr().copy();
                            }
                        }
                    }
                }
            }
        }
        return null;
    }

    /** 设置段落文本，保留第一个 run 的格式 */
    private static void setParagraphText(XWPFParagraph p, String text) {
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr rprDonor =
                !p.getRuns().isEmpty() && p.getRuns().get(0).getCTR().isSetRPr()
                        ? p.getRuns().get(0).getCTR().getRPr() : null;
        writeLine(p, text, rprDonor, null);
    }

    private static String cellText(XWPFTableCell cell) {
        return cell == null || cell.getText() == null ? "" : cell.getText().trim();
    }

    // ==================== 无模板时的空白文档生成 ====================

    private static void generateScratch(XWPFDocument doc, InspectionReport report) {
        XWPFParagraph title = doc.createParagraph();
        title.setAlignment(ParagraphAlignment.CENTER);
        addRun(title, report.title, 22, true, "000000");

        if (!report.inspectTime.isEmpty() || !report.prevInspectTime.isEmpty()) {
            XWPFParagraph meta = doc.createParagraph();
            meta.setAlignment(ParagraphAlignment.CENTER);
            StringBuilder sb = new StringBuilder();
            if (!report.inspectTime.isEmpty()) {
                sb.append("本次巡检时间：").append(report.inspectTime);
            }
            if (!report.prevInspectTime.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("    ");
                }
                sb.append("上次巡检时间：").append(report.prevInspectTime);
            }
            addRun(meta, sb.toString(), 10, false, "666666");
        }

        addHeading(doc, "1. 概述", 1);
        addHeading(doc, "1.1 环境说明", 2);
        addTable(doc, List.of("序号", "配置项", "配置", "备注"), report.envRows);
        addHeading(doc, "1.2 巡检记录", 2);
        addTable(doc, List.of("序号", "记录项", "记录内容", "备注"), report.recordRows);

        addHeading(doc, "2. 巡检", 1);
        addHeading(doc, "2.1 巡检总体结论", 2);
        XWPFParagraph overall = doc.createParagraph();
        addRun(overall, "总体结论：" + report.overallConclusion, 11, true, levelColor(report.overallLevel));
        List<String[]> summaryRows = new ArrayList<>();
        for (InspectionReport.Section s : report.sections) {
            InspectionReport.CheckItem c = s.check;
            if (c == null || !c.inSummary) {
                continue;
            }
            String record = c.conclusionText.isEmpty() ? c.summaryRecord() : c.conclusionText;
            summaryRows.add(new String[]{c.name, record, c.conclusion.label,
                    c.conclusion == InspectionReport.Conclusion.NORMAL ? c.suggestion
                            : InspectionReport.supplement(c.suggestion, s.number)});
        }
        addTable(doc, List.of("检查项", "检查记录", "检查结论", "建议/补充说明"), summaryRows);

        String lastGroup = "";
        for (InspectionReport.Section s : report.sections) {
            String group = s.number.contains(".")
                    ? s.number.substring(0, s.number.indexOf('.', s.number.indexOf('.') + 1)) : s.number;
            if (!group.equals(lastGroup)) {
                addHeading(doc, group + " " + groupTitle(group), 1);
                lastGroup = group;
            }
            addHeading(doc, s.number + " " + s.title, 2);
            if (s.check != null) {
                addTable(doc, List.of("检查项", "检查记录", "检查结论"),
                        java.util.Collections.singletonList(
                                new String[]{s.check.name, s.check.record, s.check.conclusionOutput()}));
            }
            if (s.tableHeaders != null && !s.tableHeaders.isEmpty()) {
                addTable(doc, s.tableHeaders, s.tableRows);
            }
            if (!s.note.isEmpty()) {
                XWPFParagraph note = doc.createParagraph();
                addRun(note, "补充说明：" + s.note, 9, false, "666666");
            }
        }
    }

    private static String groupTitle(String group) {
        return switch (group) {
            case "2.2" -> "操作系统资源使用";
            case "2.3" -> "实例运行概况";
            case "2.4" -> "空间与磁盘IO";
            case "2.5" -> "库与表检查";
            default -> "";
        };
    }

    private static String levelColor(InspectionReport.Conclusion c) {
        return switch (c) {
            case NORMAL -> "1A7F37";
            case ATTENTION -> "B26A00";
            case ABNORMAL -> "C00000";
        };
    }

    private static void addHeading(XWPFDocument doc, String text, int level) {
        XWPFParagraph p = doc.createParagraph();
        addRun(p, text, level == 1 ? 16 : 13, true, "2B579A");
    }

    private static void addRun(XWPFParagraph p, String text, int fontSize, boolean bold, String color) {
        XWPFRun run = p.createRun();
        run.setText(text);
        run.setFontSize(fontSize);
        run.setBold(bold);
        run.setColor(color);
        run.setFontFamily(FONT);
    }

    private static void addTable(XWPFDocument doc, List<String> headers, List<String[]> rows) {
        XWPFTable table = doc.createTable(rows.size() + 1, headers.size());
        table.setWidth("100%");
        XWPFTableRow headerRow = table.getRow(0);
        for (int i = 0; i < headers.size(); i++) {
            setCell(headerRow.getCell(i), headers.get(i), true);
        }
        for (int r = 0; r < rows.size(); r++) {
            XWPFTableRow row = table.getRow(r + 1);
            String[] cells = rows.get(r);
            for (int c = 0; c < headers.size(); c++) {
                setCell(row.getCell(c), c < cells.length ? cells[c] : "", false);
            }
        }
    }

    private static void setCell(XWPFTableCell cell, String text, boolean bold) {
        cell.removeParagraph(0);
        XWPFParagraph p = cell.addParagraph();
        XWPFRun run = p.createRun();
        run.setText(text == null ? "" : text);
        run.setFontSize(9);
        run.setBold(bold);
        run.setFontFamily(FONT);
        if (bold) {
            cell.setColor("DCE6F1");
        }
    }
}
