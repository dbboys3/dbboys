package com.dbboys.service.export;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class DataMaskRuleDetector {
    private static final Logger log = LogManager.getLogger(DataMaskRuleDetector.class);
    private static final double MIN_MATCH_RATIO = 0.6;
    private static final Pattern PHONE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");
    private static final Pattern ID_18_PATTERN = Pattern.compile("^\\d{17}[\\dXx]$");
    private static final Pattern ID_15_PATTERN = Pattern.compile("^\\d{15}$");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("uuuuMMdd")
            .withResolverStyle(ResolverStyle.STRICT);

    private static final String SINGLE_SURNAMES =
            "王李张刘陈杨黄赵吴周徐孙马朱胡郭何高林罗梁谢宋唐许邓韩冯曹曾彭萧蔡潘田董袁于余叶蒋杜苏魏程吕丁任卢沈钟姜崔谭陆范汪廖金石夏韦付方白邹孟熊秦邱江尹薛闫段雷侯龙史陶黎贺顾毛郝龚邵万严覃武戴莫孔向常汤赖康庞文施聂辛翁欧易洪芦季俞章鲁葛伍苗鲍华路樊柯骆管甘祝包傅涂阮古温单";
    private static final Set<String> COMPOUND_SURNAMES = Set.of(
            "欧阳", "司马", "上官", "诸葛", "夏侯", "司徒", "司空", "皇甫",
            "令狐", "慕容", "宇文", "端木", "独孤", "南宫", "东方", "百里");

    private static final DataMaskRule[] PRIORITY = {
            DataMaskRule.ID_CARD,
            DataMaskRule.PHONE,
            DataMaskRule.EMAIL,
            DataMaskRule.ADDRESS,
            DataMaskRule.CARD,
            DataMaskRule.NAME
    };

    private DataMaskRuleDetector() {
    }

    public static DataMaskRule detect(List<String> values) {
        List<String> samples = new ArrayList<>();
        if (values != null) {
            for (String v : values) {
                if (v != null && !v.isBlank()) {
                    samples.add(v.strip());
                }
            }
        }
        if (samples.isEmpty()) {
            return DataMaskRule.NONE;
        }

        DataMaskRule best = DataMaskRule.NONE;
        int bestMatches = 0;
        for (DataMaskRule rule : PRIORITY) {
            int matches = 0;
            for (String sample : samples) {
                if (matchesRule(rule, sample)) {
                    matches++;
                }
            }
            if (matches > bestMatches && (double) matches / samples.size() >= MIN_MATCH_RATIO) {
                bestMatches = matches;
                best = rule;
            }
        }
        return best;
    }

    public static DataMaskConfig autoConfigFromSamples(Map<String, List<String>> samplesByColumn) {
        Map<String, DataMaskSpec> specs = new LinkedHashMap<>();
        if (samplesByColumn != null) {
            for (Map.Entry<String, List<String>> entry : samplesByColumn.entrySet()) {
                String columnName = entry.getKey();
                if (columnName == null || columnName.isBlank()) continue;
                DataMaskRule rule = detect(entry.getValue());
                if (rule == null || rule == DataMaskRule.NONE) continue;
                specs.put(columnName, new DataMaskSpec(rule, DataMasker.defaultParameter(rule)));
            }
        }
        return specs.isEmpty() ? DataMaskConfig.none() : new DataMaskConfig(specs);
    }

    private static boolean matchesRule(DataMaskRule rule, String value) {
        return switch (rule) {
            case ID_CARD -> isIdCard(value);
            case PHONE -> PHONE_PATTERN.matcher(value).matches();
            case EMAIL -> EMAIL_PATTERN.matcher(value).matches();
            case ADDRESS -> isAddress(value);
            case CARD -> isBankCard(value);
            case NAME -> isChineseName(value);
            default -> false;
        };
    }

    private static boolean isIdCard(String s) {
        try {
            if (ID_18_PATTERN.matcher(s).matches()) {
                int year = Integer.parseInt(s.substring(6, 10));
                return year >= 1900 && year <= 2100 && isValidBirthDate(s.substring(6, 14));
            }
            if (ID_15_PATTERN.matcher(s).matches()) {
                String birth = "19" + s.substring(6, 12);
                return isValidBirthDate(birth);
            }
            return false;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return false;
        }
    }

    private static boolean isValidBirthDate(String yyyymmdd) {
        try {
            LocalDate date = LocalDate.parse(yyyymmdd, DATE_FMT);
            return date.getYear() >= 1900 && date.getYear() <= 2100;
        } catch (Exception e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return false;
        }
    }

    private static boolean isBankCard(String s) {
        if (s.length() < 16 || s.length() > 19 || s.charAt(0) == '0') {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static boolean isAddress(String s) {
        if (s.codePointCount(0, s.length()) < 6) {
            return false;
        }
        if (containsAny(s, "街道", "大道", "单元", "小区", "号楼", "胡同")) {
            return true;
        }
        boolean hasRegion = containsAny(s, "省", "市", "县");
        boolean hasDetail = containsAny(s, "区", "县", "镇", "乡", "路", "街", "巷", "弄", "号", "村");
        if (hasRegion && hasDetail) {
            return true;
        }
        return containsAny(s, "路", "街", "巷") && s.contains("号");
    }

    private static boolean isChineseName(String s) {
        int n = s.codePointCount(0, s.length());
        if (n < 2 || n > 4) {
            return false;
        }
        if (containsAny(s, "省", "市", "区", "县", "镇", "乡", "村", "路", "街", "号")) {
            return false;
        }
        int[] cps = s.codePoints().toArray();
        for (int cp : cps) {
            if (Character.UnicodeScript.of(cp) != Character.UnicodeScript.HAN) {
                return false;
            }
        }
        if (n >= 3) {
            String firstTwo = s.substring(0, s.offsetByCodePoints(0, 2));
            if (COMPOUND_SURNAMES.contains(firstTwo)) {
                return true;
            }
        }
        return SINGLE_SURNAMES.indexOf(cps[0]) >= 0;
    }

    private static boolean containsAny(String s, String... needles) {
        for (String needle : needles) {
            if (s.contains(needle)) return true;
        }
        return false;
    }
}
