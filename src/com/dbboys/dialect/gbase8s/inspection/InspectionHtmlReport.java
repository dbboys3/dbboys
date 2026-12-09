package com.dbboys.dialect.gbase8s.inspection;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 将 {@link InspectionReport} 渲染为单文件 HTML 报告（内联样式，可直接用浏览器或 Word 打开）。
 */
public final class InspectionHtmlReport {

    private InspectionHtmlReport() {
    }

    public static void generate(InspectionReport report, Path output) throws IOException {
        StringBuilder html = new StringBuilder(64 * 1024);
        html.append("<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n<meta charset=\"UTF-8\">\n");
        html.append("<title>").append(esc(report.title)).append("</title>\n<style>\n");
        html.append("body{font-family:'Microsoft YaHei','SimSun',sans-serif;margin:40px;color:#222;}\n");
        html.append("h1{text-align:center;font-size:26px;}\n");
        html.append(".meta{text-align:center;color:#666;margin-bottom:30px;}\n");
        html.append("h2{font-size:18px;border-left:4px solid #2b579a;padding-left:8px;margin-top:28px;}\n");
        html.append("h3{font-size:15px;margin-top:20px;}\n");
        html.append("table{border-collapse:collapse;width:100%;margin:10px 0;font-size:13px;}\n");
        html.append("th,td{border:1px solid #999;padding:5px 8px;text-align:left;word-break:break-all;}\n");
        html.append("th{background:#dce6f1;}\n");
        html.append(".normal{color:#1a7f37;font-weight:bold;}\n");
        html.append(".attention{color:#b26a00;font-weight:bold;}\n");
        html.append(".abnormal{color:#c00000;font-weight:bold;}\n");
        html.append(".note{color:#666;font-size:12px;margin:6px 0;}\n");
        html.append("</style>\n</head>\n<body>\n");

        html.append("<h1>").append(esc(report.title)).append("</h1>\n");
        StringBuilder meta = new StringBuilder();
        if (!report.inspectTime.isEmpty()) {
            meta.append("本次巡检时间：").append(esc(report.inspectTime));
        }
        if (!report.prevInspectTime.isEmpty()) {
            if (meta.length() > 0) {
                meta.append("　|　");
            }
            meta.append("上次巡检时间：").append(esc(report.prevInspectTime));
        }
        if (meta.length() > 0) {
            html.append("<div class=\"meta\">").append(meta).append("</div>\n");
        }

        // 1. 概述
        html.append("<h2>1. 概述</h2>\n");
        html.append("<h3>1.1 环境说明</h3>\n");
        html.append("<table><tr><th>序号</th><th>配置项</th><th>配置</th><th>备注</th></tr>\n");
        for (String[] row : report.envRows) {
            html.append(rowHtml(row));
        }
        html.append("</table>\n");
        html.append("<h3>1.2 巡检记录</h3>\n");
        html.append("<table><tr><th>序号</th><th>记录项</th><th>记录内容</th><th>备注</th></tr>\n");
        for (String[] row : report.recordRows) {
            html.append(rowHtml(row));
        }
        html.append("</table>\n");

        // 2. 巡检
        html.append("<h2>2. 巡检</h2>\n");
        html.append("<h3>2.1 巡检总体结论</h3>\n");
        html.append("<p>总体结论：<span class=\"").append(cssClass(report.overallLevel)).append("\">")
                .append(esc(report.overallConclusion)).append("</span></p>\n");
        html.append("<table><tr><th>检查项</th><th>检查记录</th><th>检查结论</th><th>建议/补充说明</th></tr>\n");
        for (InspectionReport.CheckItem c : report.allChecks()) {
            if (!c.inSummary) {
                continue;
            }
            String record = c.summaryRecord();
            if (!c.conclusionText.isEmpty()) {
                record = record.isEmpty() ? c.conclusionText : record + "，" + c.conclusionText;
            }
            html.append("<tr class=\"").append(cssClass(c.conclusion)).append("\"><td>")
                    .append(esc(c.name)).append("</td><td>").append(esc(record))
                    .append("</td><td>").append(esc(c.conclusion.label))
                    .append("</td><td>").append(esc(c.suggestion)).append("</td></tr>\n");
        }
        html.append("</table>\n");

        // 各小节
        String lastGroup = "";
        for (InspectionReport.Section s : report.sections) {
            String group = s.number.contains(".") ? s.number.substring(0, s.number.indexOf('.', s.number.indexOf('.') + 1)) : s.number;
            // group 形如 2.2 / 2.3 / 2.4 / 2.5
            if (!group.equals(lastGroup)) {
                html.append("<h2>").append(esc(group)).append(" ").append(esc(groupTitle(group))).append("</h2>\n");
                lastGroup = group;
            }
            html.append("<h3>").append(esc(s.number)).append(" ").append(esc(s.title)).append("</h3>\n");
            if (s.check != null) {
                html.append("<table><tr><th>检查项</th><th>检查记录</th><th>检查结论</th></tr>\n");
                html.append("<tr><td>").append(esc(s.check.name)).append("</td><td>")
                        .append(esc(s.check.record).replace("\n", "<br>"))
                        .append("</td><td class=\"").append(cssClass(s.check.conclusion)).append("\">")
                        .append(esc(s.check.conclusionText())).append("</td></tr></table>\n");
            }
            if (s.tableHeaders != null && !s.tableHeaders.isEmpty()) {
                html.append("<table><tr>");
                for (String h : s.tableHeaders) {
                    html.append("<th>").append(esc(h)).append("</th>");
                }
                html.append("</tr>\n");
                for (int i = 0; i < s.tableRows.size(); i++) {
                    html.append(rowHtml(s.tableRows.get(i),
                            s.attentionRows.contains(i) ? "attention" : null));
                }
                html.append("</table>\n");
            }
            if (!s.note.isEmpty()) {
                html.append("<p class=\"note\">补充说明：").append(esc(s.note)).append("</p>\n");
            }
        }

        html.append("</body>\n</html>\n");
        Files.writeString(output, html.toString(), StandardCharsets.UTF_8);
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

    private static String cssClass(InspectionReport.Conclusion c) {
        return switch (c) {
            case NORMAL -> "normal";
            case ATTENTION -> "attention";
            case ABNORMAL -> "abnormal";
        };
    }

    private static String rowHtml(String[] row) {
        return rowHtml(row, null);
    }

    private static String rowHtml(String[] row, String cssClass) {
        StringBuilder sb = new StringBuilder(cssClass == null ? "<tr>" : "<tr class=\"" + cssClass + "\">");
        for (String cell : row) {
            sb.append("<td>").append(esc(cell)).append("</td>");
        }
        return sb.append("</tr>\n").toString();
    }

    private static String esc(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
