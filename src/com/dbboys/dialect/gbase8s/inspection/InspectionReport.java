package com.dbboys.dialect.gbase8s.inspection;

import java.util.ArrayList;
import java.util.List;

/**
 * 巡检报告模型：由 {@link InspectionAnalyzer} 生成，
 * 再由 HTML / Word 报告生成器渲染。
 */
public class InspectionReport {

    public enum Conclusion {
        NORMAL("正常"),
        ATTENTION("关注"),
        ABNORMAL("异常");

        public final String label;

        Conclusion(String label) {
            this.label = label;
        }
    }

    /** 一个检查项及其结论 */
    public static class CheckItem {
        public String name = "";
        /** 小节“检查记录”内容（可为多行原始输出） */
        public String record = "";
        /** 总体结论表中使用的简短记录，为空时回退 record */
        public String summaryRecord = "";
        public Conclusion conclusion = Conclusion.NORMAL;
        /** “检查结论”列显示文本，为空时显示 conclusion.label */
        public String conclusionText = "";
        public String suggestion = "";
        /** 是否进入总体结论表（实例运行状态计数器等为 false） */
        public boolean inSummary = true;

        public CheckItem(String name, String record, Conclusion conclusion, String suggestion) {
            this.name = name;
            this.record = record;
            this.conclusion = conclusion;
            this.suggestion = suggestion;
        }

        public String summaryRecord() {
            return summaryRecord.isEmpty() ? record : summaryRecord;
        }

        public String conclusionText() {
            return conclusionText.isEmpty() ? conclusion.label : conclusionText;
        }

        /** 小节“检查结论”输出：结论内容（结论文本/简短记录）+ 结论，如 “1% 正常” */
        public String conclusionOutput() {
            String content = conclusionText.isEmpty() ? summaryRecord() : conclusionText;
            return content.isEmpty() ? conclusion.label : content + " " + conclusion.label;
        }
    }

    /** 报告小节：编号、标题、检查项和可选数据表 */
    public static class Section {
        public String number = "";
        public String title = "";
        public CheckItem check;
        public List<String> tableHeaders;
        public List<String[]> tableRows;
        /** 数据表中需标为“关注”颜色的行下标（从 0 开始） */
        public final List<Integer> attentionRows = new ArrayList<>();
        /** 补充说明（检查命令、输出文件、判定标准等） */
        public String note = "";

        public Section(String number, String title) {
            this.number = number;
            this.title = title;
        }
    }

    public String title = "";
    public String systemName = "";
    public String engineer = "";
    public String inspectTime = "";
    public String prevInspectTime = "";
    /** 概述-环境说明表（序号/配置项/配置/备注 四列） */
    public final List<String[]> envRows = new ArrayList<>();
    /** 概述-巡检记录表（序号/记录项/记录内容/备注 四列） */
    public final List<String[]> recordRows = new ArrayList<>();
    public String overallConclusion = "";
    public Conclusion overallLevel = Conclusion.NORMAL;
    public final List<Section> sections = new ArrayList<>();

    /** 汇总结论表中所有检查项（用于“巡检总体结论”） */
    public List<CheckItem> allChecks() {
        List<CheckItem> result = new ArrayList<>();
        for (Section s : sections) {
            if (s.check != null) {
                result.add(s.check);
            }
        }
        return result;
    }

    /** 总结表“建议/补充说明”列内容：现有补充信息 + 参考章节（已含章节号时不重复追加） */
    public static String supplement(String suggestion, String sectionNumber) {
        String sug = suggestion == null ? "" : suggestion.trim();
        if (sectionNumber == null || sectionNumber.isEmpty() || sug.contains(sectionNumber)) {
            return sug;
        }
        String ref = "参考" + sectionNumber + "章节";
        return sug.isEmpty() ? ref : sug + "，" + ref;
    }
}
