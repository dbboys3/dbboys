package com.dbboys.service.export;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
    private static final Pattern ENGLISH_NAME_WORD = Pattern.compile("^[A-Za-z]{2,20}$");
    private static final Pattern US_PHONE_PATTERN = Pattern.compile("^\\d{3}-\\d{3}-\\d{4}$");
    private static final String CN_PLATE_PROVINCES = "京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领";
    private static final Pattern CN_PLATE_STANDARD_PATTERN = Pattern.compile(
            "^[" + CN_PLATE_PROVINCES + "][A-Z][A-Z0-9]{4}[A-Z0-9挂学警港澳]$");
    private static final Pattern CN_PLATE_NEV_PATTERN = Pattern.compile(
            "^[" + CN_PLATE_PROVINCES + "][A-Z](?:[DF][A-Z0-9]{5}|[A-Z0-9]{5}[DF])$");
    private static final List<Pattern> INTL_PLATE_PATTERNS = List.of(
            Pattern.compile("^[A-Z]{2} ?\\d{1,4}$"),
            Pattern.compile("^M[A-Z]-\\d{2}-\\d{2}$"),
            Pattern.compile("^[A-Z]{2,3}-\\d{3,4}$"),
            Pattern.compile("^[A-Z]{3}-?\\d{4}$"),
            Pattern.compile("^\\d[A-Z]{3}\\d{3}$"),
            Pattern.compile("^[A-Z]{4}[ -]?\\d{3}$"),
            Pattern.compile("^[A-Z]{2}\\d{2} ?[A-Z]{3}$"),
            Pattern.compile("^[A-Z]\\d{3}[A-Z]{3}$"),
            Pattern.compile("^[A-Z]{1,3}-[A-Z]{1,2} ?\\d{1,4}$"),
            Pattern.compile("^[A-Z]{2}-\\d{3}-[A-Z]{2}$"),
            Pattern.compile("^[A-Z]{2}\\d{3}[A-Z]{2}$"),
            Pattern.compile("^\\d{4}[A-Z]{3}$"),
            Pattern.compile("^[A-Z]{2}\\d{2}[A-Z]{1,2}\\d{4}$"),
            Pattern.compile("^[\\u4e00-\\u9fa5]{2,4} ?\\d{3} ?[ぁ-ん] ?\\d{4}$"),
            Pattern.compile("^\\d{2,3}[가-힣]\\d{4}$"),
            Pattern.compile("^[A-Z]{3}\\d[A-Z]\\d{2}$"),
            Pattern.compile("^[A-Z]{3}\\d{3}$"),
            Pattern.compile("^\\d[A-Z]{3}\\d{2}$"),
            Pattern.compile("^[АВЕКМНОРСТУХ]\\d{3}[АВЕКМНОРСТУХ]{2}\\d{2}$"),
            Pattern.compile("^S[A-Z]{2}\\d{4}[A-Z]$"),
            Pattern.compile("^[A-Z]{2}-\\d{3}-[A-Z]$"),
            Pattern.compile("^\\d{2}-[A-Z]{3}-\\d$"),
            Pattern.compile("^[A-Z]{3}-\\d{3}$")
    );
    private static final Set<String> ENGLISH_FIRST_NAMES = Set.copyOf(new java.util.HashSet<>(java.util.Arrays.asList(
            "james", "john", "robert", "michael", "william", "david", "richard", "charles", "joseph", "thomas",
            "christopher", "daniel", "matthew", "anthony", "mark", "donald", "steven", "paul", "andrew", "joshua",
            "kenneth", "kevin", "brian", "george", "timothy", "ronald", "edward", "jason", "jeffrey", "ryan",
            "jacob", "gary", "nicholas", "eric", "jonathan", "stephen", "larry", "justin", "scott", "brandon",
            "benjamin", "samuel", "gregory", "alexander", "frank", "patrick", "raymond", "jack", "dennis", "jerry",
            "tyler", "henry", "jose", "adam", "nathan", "zachary", "walter", "ethan", "peter", "kyle",
            "noah", "alan", "jeremy", "keith", "roger", "terry", "harold", "lawrence", "sean", "austin",
            "victor", "martin", "leo", "oliver", "lucas", "liam", "owen", "gabriel", "isaac", "elijah",
            "aaron", "hunter", "connor", "mason", "logan", "aiden", "luke", "jackson", "landon", "eli",
            "brody", "xavier", "emmett", "chase", "gavin", "harrison", "ian", "jasper", "nolan", "oscar",
            "parker", "quinn", "reid", "silas", "tristan", "vincent", "wyatt", "xander", "zane",
            "mary", "patricia", "jennifer", "linda", "elizabeth", "barbara", "susan", "jessica", "sarah", "karen",
            "nancy", "lisa", "betty", "margaret", "sandra", "ashley", "kimberly", "emily", "donna", "michelle",
            "dorothy", "carol", "amanda", "melissa", "deborah", "stephanie", "rebecca", "sharon", "laura", "cynthia",
            "kathleen", "amy", "angela", "shirley", "anna", "brenda", "pamela", "emma", "nicole", "helen",
            "samantha", "katherine", "christine", "rachel", "carolyn", "janet", "maria", "heather", "diane", "ruth",
            "julie", "olivia", "joyce", "virginia", "victoria", "kelly", "lauren", "christina", "joan", "evelyn",
            "judith", "andrea", "hannah", "megan", "cheryl", "jacqueline", "martha", "madison", "teresa", "gloria",
            "sara", "janice", "abigail", "sophia", "frances", "alice", "judy", "isabella", "julia", "grace",
            "amber", "denise", "danielle", "marilyn", "brittany", "natalie", "diana", "ava", "jane", "lori",
            "alexis", "kelsey", "sierra", "morgan", "summer", "brooke", "paige", "alyssa", "kayla", "miranda",
            "vanessa", "chloe", "zoe", "lily", "sophie", "claire", "lucy", "ruby", "ellie", "maya",
            "iris", "eva", "ivy", "nora", "elena", "carla", "nina", "tina", "lara", "lena",
            "rita", "vera", "zara", "fiona", "bella", "dana", "erica", "holly", "jade", "kate",
            "leah", "mia", "olive", "pearl", "rose", "stella", "violet", "wendy", "ellen", "heidi",
            "joy", "linda", "monica", "paula", "queen", "renee", "sally", "tessa", "ursula", "valerie")));
    private static final Set<String> COMPOUND_SURNAMES = Set.of(

            "欧阳", "司马", "上官", "诸葛", "夏侯", "司徒", "司空", "皇甫",
            "令狐", "慕容", "宇文", "端木", "独孤", "南宫", "东方", "百里");

    private static final DataMaskRule[] PRIORITY = {
            DataMaskRule.ID_CARD,
            DataMaskRule.PHONE,
            DataMaskRule.EMAIL,
            DataMaskRule.ADDRESS,
            DataMaskRule.CARD,
            DataMaskRule.LICENSE_PLATE,
            DataMaskRule.NAME
    };

    private DataMaskRuleDetector() {
    }

    /** 结合列名语义的自动识别：默认阈值优先，识别不出时对列名强提示类型放宽到 0.4。 */
    public static DataMaskRule detect(String columnName, List<String> values) {
        DataMaskRule byValues = detect(values);
        if (byValues != DataMaskRule.NONE || columnName == null || columnName.isBlank()) return byValues;
        List<String> samples = new ArrayList<>();
        if (values != null) {
            for (String v : values) if (v != null && !v.isBlank()) samples.add(v.strip());
        }
        if (samples.isEmpty()) return DataMaskRule.NONE;
        DataMaskRule hint = hintRuleForColumn(columnName);
        if (hint == null) return DataMaskRule.NONE;
        if (hint == DataMaskRule.PASSWORD) return hint;
        int matches = 0;
        for (String sample : samples) if (matchesRule(hint, sample)) matches++;
        return (double) matches / samples.size() >= 0.4 ? hint : DataMaskRule.NONE;
    }

    private static DataMaskRule hintRuleForColumn(String columnName) {
        String n = columnName.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
        if (n.contains("idcard") || n.contains("identitycard") || n.contains("certno")) return DataMaskRule.ID_CARD;
        if (n.contains("password") || n.contains("passwd") || n.equals("pwd") || n.endsWith("pwd")
                || columnName.contains("密码")) return DataMaskRule.PASSWORD;
        if (n.contains("phone") || n.contains("mobile") || n.endsWith("tel")) return DataMaskRule.PHONE;
        if (n.contains("email") || n.contains("mail")) return DataMaskRule.EMAIL;
        if (n.contains("bankcard") || n.contains("cardno") || n.contains("acctno")) return DataMaskRule.CARD;
        if (n.contains("licenseplate") || (n.contains("plate") && !n.contains("template"))
                || n.equals("carno") || n.equals("carnumber") || n.contains("chepai")
                || columnName.contains("车牌")) return DataMaskRule.LICENSE_PLATE;
        if (n.contains("address") || n.contains("addr")) return DataMaskRule.ADDRESS;
        if (n.equals("name") || n.endsWith("username") == false && n.endsWith("name")) return DataMaskRule.NAME;
        return null;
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
            case PHONE -> PHONE_PATTERN.matcher(value.replace(" ", "").replace("-", "")).matches()
                    || isInternationalPhone(value);
            case EMAIL -> EMAIL_PATTERN.matcher(value).matches();
            case ADDRESS -> isAddress(value);
            case CARD -> isBankCard(value);
            case LICENSE_PLATE -> isLicensePlate(value);
            case PASSWORD -> false;
            case NAME -> isChineseName(value) || isEnglishName(value);
            default -> false;
        };
    }

    public static boolean isLicensePlate(String s) {
        if (s == null) return false;
        if (CN_PLATE_STANDARD_PATTERN.matcher(s).matches() || CN_PLATE_NEV_PATTERN.matcher(s).matches()) {
            return true;
        }
        for (Pattern pattern : INTL_PLATE_PATTERNS) {
            if (pattern.matcher(s).matches()) return true;
        }
        return false;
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
        return (containsAny(s, "路", "街", "巷") && s.contains("号")) || isEnglishAddress(s);
    }

    private static boolean isEnglishName(String s) {
        String[] words = s.trim().split(" +", -1);
        if (words.length < 2 || words.length > 3) return false;
        if (!ENGLISH_FIRST_NAMES.contains(words[0].toLowerCase(Locale.ROOT))) return false;
        for (String w : words) if (!ENGLISH_NAME_WORD.matcher(w).matches()) return false;
        return true;
    }

    private static boolean isInternationalPhone(String s) {
        if (US_PHONE_PATTERN.matcher(s).matches()) return true;
        if (!s.startsWith("+")) return false;
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isDigit(c) && c != ' ' && c != '-' && c != '(' && c != ')') return false;
        }
        long digits = s.chars().filter(Character::isDigit).count();
        return digits >= 8 && digits <= 15;
    }

    private static boolean isEnglishAddress(String s) {
        if (s.length() < 8) return false;
        boolean hasDigit = s.chars().anyMatch(Character::isDigit);
        if (!hasDigit) return false;
        String low = s.toLowerCase(Locale.ROOT);
        return low.contains("street") || low.contains(" st ") || low.contains("road")
                || low.contains(" ave") || low.contains("avenue") || low.contains("drive")
                || low.contains("blvd") || low.contains("boulevard") || low.contains("lane")
                || low.contains("apartment") || low.contains("suite");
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
