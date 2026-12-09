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

/**
 * 将 {@link InspectionReport} 渲染为 Word（docx）报告，基于 Apache POI XWPF。
 * 优先加载 classpath 中的巡检报告模板（/inspection/gbase8s_report_template.docx，
 * 含封面、版权、目录及各小节表格），采用“只改巡检数据内容、不改表格格式”的填充方式：
 * 环境说明/巡检记录按项填值，总体结论和各检查表替换数据行（克隆模板行格式），
 * 内嵌数据表替换样例数据行。模板缺失时回退为空白文档生成。
 */
public final class InspectionDocxReport {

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
                    enableUpdateFieldsOnOpen(doc);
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

    /** 打开文档时自动刷新域（目录页码等） */
    private static void enableUpdateFieldsOnOpen(XWPFDocument doc) {
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSettings ct =
                doc.getSettings().getCTSettings();
        if (ct.isSetUpdateFields()) {
            ct.getUpdateFields().setVal(true);
        } else {
            ct.addNewUpdateFields().setVal(true);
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
                fillKeyValueTable(table, envValueMap(report));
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

        // 标题更名（内容级，不改格式）
        for (IBodyElement el : doc.getBodyElements()) {
            if (el instanceof XWPFParagraph p) {
                String text = p.getText() == null ? "" : p.getText().trim();
                if ("事务数及成功率检查".equals(text)) {
                    setParagraphText(p, "事务提交数检查");
                } else if ("表IO".equals(text)) {
                    setParagraphText(p, "热点表");
                }
            }
        }
    }

    /** 环境说明/巡检记录：按“配置项/记录项”名称匹配填充“配置/记录内容”列 */
    private static void fillKeyValueTable(XWPFTable table, Map<String, String> values) {
        for (int r = 1; r < table.getNumberOfRows(); r++) {
            XWPFTableRow row = table.getRow(r);
            if (row.getTableCells().size() < 3) {
                continue;
            }
            String name = cellText(row.getCell(1));
            String value = values.get(name);
            if (value != null) {
                setCellText(row.getCell(2), value);
            }
        }
    }

    private static Map<String, String> envValueMap(InspectionReport report) {
        Map<String, String> map = new HashMap<>();
        for (String[] row : report.envRows) {
            if (row.length >= 3) {
                map.put(row[1], row[2]);
            }
        }
        String cluster = map.get("集群环境");
        if (cluster != null) {
            map.put("集群环境说明", cluster);
        }
        return map;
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

    /** 总体结论表：r0 写总体结论，保留表头行，替换全部数据行；关注/异常行文字着色 */
    private static void fillSummaryTable(XWPFTable table, InspectionReport report) {
        setCellText(table.getRow(0).getCell(0), "总体结论：" + report.overallConclusion);
        CTRow prototype = table.getNumberOfRows() > 2
                ? (CTRow) table.getRow(2).getCtRow().copy() : null;
        while (table.getNumberOfRows() > 2) {
            table.removeRow(2);
        }
        for (InspectionReport.CheckItem c : report.allChecks()) {
            if (!c.inSummary) {
                continue;
            }
            // 检查结论列只放 正常/关注/异常，具体结论文本并入检查记录列
            String record = c.summaryRecord();
            if (!c.conclusionText.isEmpty()) {
                record = record.isEmpty() ? c.conclusionText : record + "，" + c.conclusionText;
            }
            String[] values = {c.name, record, c.conclusion.label, c.suggestion};
            addClonedRow(table, prototype, values, conclusionColor(c.conclusion));
        }
    }

    private static String conclusionColor(InspectionReport.Conclusion conclusion) {
        return switch (conclusion) {
            case ATTENTION -> COLOR_ATTENTION;
            case ABNORMAL -> COLOR_ABNORMAL;
            default -> null;
        };
    }

    /** 填充单个检查表：同步检查项名、检查记录（或内嵌数据表）、检查结论 */
    private static void fillCheckTable(XWPFTable table, InspectionReport.Section section) {
        if (table.getNumberOfRows() < 3 || table.getRow(0).getTableCells().size() < 2
                || section.check == null) {
            return;
        }
        // 检查项名称同步（内容级，如 事务提交数、热点表、实例内存虚拟段）
        setCellText(table.getRow(0).getCell(1), section.check.name);
        XWPFTableCell recordCell = table.getRow(1).getCell(1);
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
            setCellText(recordCell, section.check.record);
        }
        setCellText(table.getRow(2).getCell(1), section.check.conclusionText());
    }

    /** 填充内嵌数据表：保留表头行与行格式，替换全部数据行 */
    private static void fillDataTable(XWPFTable table, InspectionReport.Section section) {
        // 表头内容级更名：上次使用大小 → 上次总大小
        for (XWPFTableCell cell : table.getRow(0).getTableCells()) {
            if ("上次使用大小".equals(cellText(cell))) {
                setCellText(cell, "上次总大小");
            }
        }
        int templateCols = table.getRow(0).getTableCells().size();
        int dataCols = section.tableHeaders.size();
        if (dataCols < templateCols) {
            // 无上次巡检数据时移除“上次/变化趋势”对比列
            removeColumnsAfter(table, dataCols);
        }
        CTRow prototype = table.getNumberOfRows() > 1
                ? (CTRow) table.getRow(1).getCtRow().copy() : null;
        while (table.getNumberOfRows() > 1) {
            table.removeRow(1);
        }
        for (int i = 0; i < section.tableRows.size(); i++) {
            addClonedRow(table, prototype, section.tableRows.get(i),
                    section.attentionRows.contains(i) ? COLOR_ATTENTION : null);
        }
    }

    /**
     * 克隆模板行格式追加一行并填入值；无原型行时新建普通行。
     * 注意必须先填充再 addRow：XWPFTable.addRow 将行 XML 拷贝进文档，
     * 挂接后再修改的只是游离副本，保存时会丢失。
     */
    private static XWPFTableRow addClonedRow(XWPFTable table, CTRow prototype, String[] values, String colorHex) {
        XWPFTableRow row;
        if (prototype != null) {
            row = new XWPFTableRow((CTRow) prototype.copy(), table);
            fillRowCells(row, values, colorHex);
            table.addRow(row);
        } else {
            row = table.createRow();
            fillRowCells(row, values, colorHex);
        }
        return row;
    }

    private static void fillRowCells(XWPFTableRow row, String[] values, String colorHex) {
        List<XWPFTableCell> cells = row.getTableCells();
        for (int c = 0; c < cells.size(); c++) {
            setCellText(cells.get(c), c < values.length ? values[c] : "", colorHex);
        }
    }

    /** 删除 keepCount 之后的所有列（含表格网格定义） */
    private static void removeColumnsAfter(XWPFTable table, int keepCount) {
        for (XWPFTableRow row : table.getRows()) {
            int toRemove = row.getCtRow().sizeOfTcArray() - keepCount;
            for (int k = 0; k < toRemove; k++) {
                row.getCtRow().removeTc(row.getCtRow().sizeOfTcArray() - 1);
            }
        }
        if (table.getCTTbl().getTblGrid() != null) {
            while (table.getCTTbl().getTblGrid().sizeOfGridColArray() > keepCount) {
                table.getCTTbl().getTblGrid().removeGridCol(
                        table.getCTTbl().getTblGrid().sizeOfGridColArray() - 1);
            }
        }
    }

    /** 设置单元格文本（支持 \n 多行，逐行生成段落），保留第一个段落/第一个 run 的格式 */
    private static void setCellText(XWPFTableCell cell, String text) {
        setCellText(cell, text, null);
    }

    private static void setCellText(XWPFTableCell cell, String text, String colorHex) {
        String[] lines = (text == null ? "" : text).split("\n", -1);
        XWPFParagraph first = cell.getParagraphs().isEmpty()
                ? cell.addParagraph() : cell.getParagraphs().get(0);
        // 保留段落/run 格式作为后续行的格式样板
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr pprDonor =
                first.getCTP().isSetPPr() ? first.getCTP().getPPr() : null;
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr rprDonor =
                !first.getRuns().isEmpty() && first.getRuns().get(0).getCTR().isSetRPr()
                        ? first.getRuns().get(0).getCTR().getRPr() : null;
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
        for (InspectionReport.CheckItem c : report.allChecks()) {
            summaryRows.add(new String[]{c.name, c.record, c.conclusion.label, c.suggestion});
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
                                new String[]{s.check.name, s.check.record, s.check.conclusion.label}));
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
