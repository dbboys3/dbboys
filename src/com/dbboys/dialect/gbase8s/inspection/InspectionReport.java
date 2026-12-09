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
        public String record = "";
        public Conclusion conclusion = Conclusion.NORMAL;
        public String suggestion = "";

        public CheckItem(String name, String record, Conclusion conclusion, String suggestion) {
            this.name = name;
            this.record = record;
            this.conclusion = conclusion;
            this.suggestion = suggestion;
        }
    }

    /** 报告小节：编号、标题、检查项和可选数据表 */
    public static class Section {
        public String number = "";
        public String title = "";
        public CheckItem check;
        public List<String> tableHeaders;
        public List<String[]> tableRows;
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
}
