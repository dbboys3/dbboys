package com.dbboys.service.datagen;

import com.dbboys.infra.i18n.I18n;
import com.dbboys.model.ColumnsInfo;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


public final class RandomDataGenerator {
    private static final Logger log = LogManager.getLogger(RandomDataGenerator.class);
    public static final int MAX_ROWS = 1_000_000;
    public static final int MAX_STRING_LENGTH_PARAM = 4000;
    public static final int MAX_BYTES_PARAM = 65536;

    private static final DateTimeFormatter DATE_FORMAT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter ID_BIRTH_FORMAT =
            DateTimeFormatter.ofPattern("uuuuMMdd").withResolverStyle(ResolverStyle.STRICT);

    private static final char[] ID_WEIGHTS_CODE = "10X98765432".toCharArray();
    private static final int[] ID_WEIGHTS = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};

    private static final String[] SURNAMES = {
            "王", "李", "张", "刘", "陈", "杨", "黄", "赵", "吴", "周", "徐", "孙", "马", "朱", "胡", "郭",
            "何", "高", "林", "罗", "郑", "梁", "谢", "宋", "唐", "许", "韩", "冯", "邓", "曹", "彭", "曾",
            "田", "董", "袁", "潘", "于", "蒋", "蔡", "余", "杜", "叶", "程", "苏", "魏", "吕", "丁", "任",
            "沈", "姚", "卢", "姜", "崔", "钟", "谭", "陆", "汪", "范", "金", "石", "廖", "贾", "夏", "方",
            "白", "邹", "孟", "熊", "秦", "邱", "江", "尹", "薛", "段", "雷", "侯", "龙", "史", "陶", "黎"
    };

    private static final String[] GIVEN_CHARS = {
            "伟", "芳", "娜", "敏", "静", "丽", "强", "磊", "军", "洋", "勇", "艳", "杰", "娟", "涛", "明",
            "超", "秀", "霞", "平", "刚", "英", "华", "玉", "梅", "鑫", "宇", "浩", "凯", "欣", "怡", "涵",
            "晨", "曦", "雨", "桐", "梦", "琪", "思", "远", "文", "博", "雅", "宁", "安", "乐", "然", "佳",
            "俊", "智", "慧", "建", "国", "志", "鹏", "飞", "雪", "春", "秋", "天", "云", "风", "清", "正",
            "诚", "信", "仁", "书", "琴", "诗", "岚", "舟", "阳", "星", "月", "林", "森", "禾", "泽", "宁"
    };

    private static final String[] EN_FIRST = {
            "James", "Mary", "Robert", "Patricia", "John", "Jennifer", "Michael", "Linda", "David", "Elizabeth",
            "William", "Barbara", "Richard", "Susan", "Joseph", "Jessica", "Thomas", "Sarah", "Charles", "Karen",
            "Daniel", "Nancy", "Matthew", "Lisa", "Anthony", "Betty", "Mark", "Margaret", "Donald", "Sandra"
    };

    private static final String[] EN_LAST = {
            "Smith", "Johnson", "Williams", "Brown", "Jones", "Garcia", "Miller", "Davis", "Rodriguez", "Martinez",
            "Hernandez", "Lopez", "Gonzalez", "Wilson", "Anderson", "Thomas", "Taylor", "Moore", "Jackson", "Martin"
    };

    private static final String[] PINYIN = {
            "zhang", "wang", "li", "zhao", "chen", "liu", "yang", "huang", "zhou", "wu", "xu", "sun", "hu",
            "zhu", "gao", "lin", "he", "guo", "ma", "luo", "liang", "song", "zheng", "xie", "han", "tang",
            "deng", "cao", "peng", "tian", "dong", "pan", "yuan", "jiang", "cai", "du", "wei", "cheng", "shen",
            "yao", "lu", "cui", "tan", "fan", "jin", "shi", "qian", "yan", "qin"
    };

    private static final String[] ID_REGION_CODES = {
            "110101", "110105", "310101", "310104", "440103", "440106", "440305", "440304",
            "330102", "330106", "320102", "320105", "510104", "510107", "420102", "420106",
            "500103", "500105", "610113", "610102", "350102", "350203", "370202", "370211",
            "210102", "210202", "230102", "230103", "430102", "430104", "410105", "410103",
            "120101", "120104", "340111", "340104", "360102", "360111", "530102", "530103"
    };

    private static final String[][] ADDRESS_PLACES = {
            {"北京市海淀区", "中关村大街"}, {"北京市朝阳区", "望京街"}, {"北京市丰台区", "南四环西路"},
            {"上海市浦东新区", "世纪大道"}, {"上海市徐汇区", "漕溪北路"}, {"上海市闵行区", "莘松路"},
            {"天津市和平区", "南京路"}, {"天津市河西区", "友谊路"}, {"重庆市渝中区", "民生路"},
            {"重庆市江北区", "建新北路"},
            {"河北省石家庄市长安区", "中山东路"}, {"河北省保定市莲池区", "裕华西路"},
            {"山西省太原市小店区", "长风街"}, {"山西省大同市平城区", "御河西路"},
            {"内蒙古自治区呼和浩特市新城区", "新华东街"}, {"内蒙古自治区包头市昆都仑区", "钢铁大街"},
            {"辽宁省沈阳市和平区", "南京南街"}, {"辽宁省大连市中山区", "人民路"},
            {"辽宁省鞍山市铁东区", "园林大道"}, {"吉林省长春市朝阳区", "同志街"},
            {"吉林省吉林市船营区", "解放中路"}, {"黑龙江省哈尔滨市南岗区", "中山路"},
            {"黑龙江省大庆市萨尔图区", "世纪大道"}, {"江苏省南京市玄武区", "珠江路"},
            {"江苏省苏州市姑苏区", "干将东路"}, {"江苏省无锡市梁溪区", "中山路"},
            {"浙江省杭州市西湖区", "文三路"}, {"浙江省宁波市海曙区", "中山西路"},
            {"浙江省温州市鹿城区", "锦绣路"}, {"安徽省合肥市蜀山区", "黄山路"},
            {"安徽省芜湖市镜湖区", "北京中路"}, {"福建省福州市鼓楼区", "五四路"},
            {"福建省厦门市思明区", "湖滨南路"}, {"福建省泉州市丰泽区", "丰泽街"},
            {"江西省南昌市东湖区", "八一大道"}, {"江西省赣州市章贡区", "红旗大道"},
            {"山东省济南市历下区", "经十路"}, {"山东省青岛市市南区", "香港中路"},
            {"山东省烟台市芝罘区", "南大街"}, {"河南省郑州市金水区", "花园路"},
            {"河南省洛阳市洛龙区", "开元大道"}, {"湖北省武汉市洪山区", "光谷大道"},
            {"湖北省宜昌市西陵区", "夷陵大道"}, {"湖南省长沙市岳麓区", "麓山南路"},
            {"湖南省株洲市天元区", "长江北路"}, {"广东省广州市天河区", "体育西路"},
            {"广东省深圳市南山区", "科技园南路"}, {"广东省珠海市香洲区", "人民西路"},
            {"广东省佛山市禅城区", "季华五路"}, {"广西壮族自治区南宁市青秀区", "民族大道"},
            {"广西壮族自治区桂林市七星区", "七星路"}, {"海南省海口市龙华区", "滨海大道"},
            {"海南省三亚市吉阳区", "迎宾路"}, {"四川省成都市武侯区", "天府大道"},
            {"四川省绵阳市涪城区", "临园路"}, {"贵州省贵阳市南明区", "中华南路"},
            {"贵州省遵义市汇川区", "上海路"}, {"云南省昆明市五华区", "东风西路"},
            {"云南省大理白族自治州大理市", "苍山路"}, {"西藏自治区拉萨市城关区", "北京东路"},
            {"陕西省西安市雁塔区", "小寨西路"}, {"陕西省宝鸡市渭滨区", "经二路"},
            {"甘肃省兰州市城关区", "天水南路"}, {"甘肃省天水市秦州区", "民主西路"},
            {"青海省西宁市城西区", "五四大街"}, {"宁夏回族自治区银川市兴庆区", "解放东街"},
            {"宁夏回族自治区吴忠市利通区", "朝阳西路"},
            {"新疆维吾尔自治区乌鲁木齐市天山区", "人民路"},
            {"新疆维吾尔自治区伊犁哈萨克自治州伊宁市", "解放西路"}
    };

    static final String[] CITY_NAMES = {
            "北京", "上海", "广州", "深圳", "杭州", "南京", "成都", "武汉", "西安", "苏州", "厦门", "长沙"
    };

    private static final String[] EMAIL_DOMAINS = {
            "example.com", "test.com", "163.com", "qq.com", "126.com"
    };

    private static final Set<String> INTEGER_TYPES = Set.of(
            "INT", "INTEGER", "BIGINT", "SMALLINT", "TINYINT", "MEDIUMINT",
            "INT2", "INT4", "INT8", "SERIAL", "BIGSERIAL", "SMALLSERIAL", "SERIAL8");

    private static final String[] TEXT_WORDS = {
            "产品", "订单", "用户", "系统", "测试", "数据", "生成", "备注", "信息", "记录", "任务", "状态",
            "完成", "正常", "有效", "审核", "通过", "处理", "服务", "接口", "请求", "响应", "参数", "配置",
            "更新", "创建", "内容", "描述", "示例", "临时", "业务", "流程", "模块", "功能", "性能", "稳定"
    };

    static final char[] ALNUM =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789".toCharArray();
    private static final char[] PWD_UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ".toCharArray();
    private static final char[] PWD_LOWER = "abcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final char[] PWD_DIGITS = "0123456789".toCharArray();
    private static final char[] PWD_SPECIAL = "!@#$%^&*()-_=+".toCharArray();
    private static final char[] PWD_ALL =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789!@#$%^&*()-_=+".toCharArray();

    private static final String PLATE_PROVINCES = "京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼";
    private static final String PLATE_LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final char[] PLATE_ALNUM_CHARS =
            "ABCDEFGHJKLMNPQRSTUVWXYZ0123456789".toCharArray();
    private static final String[] PLATE_IN_STATES = {
            "MH", "DL", "KA", "TN", "GJ", "RJ", "UP", "WB", "AP", "TS", "KL", "PB", "HR", "MP"
    };
    private static final String[] PLATE_JP_CITIES = {
            "品川", "東京", "大阪", "名古屋", "横浜", "札幌", "福岡", "京都"
    };
    private static final String PLATE_JP_HIRAGANA = "あかさたなはまやらわ";
    private static final String PLATE_KR_HANGUL = "가나다라바사아자차카타파하";
    private static final String PLATE_RU_LETTERS = "АВЕКМНОРСТУХ";
    private static final char[] PLATE_RU_CHARS =
            "АВЕКМНОРСТУХ".toCharArray();

    private RandomDataGenerator() {
    }

    public static boolean isDatabaseGenerated(ColumnsInfo column) {
        if (column == null) return false;
        if (column.isIsAutoincrement()) return true;
        String expr = column.getGenerationExpression();
        return expr != null && !expr.isBlank();
    }

    public static boolean hasDefaultValue(ColumnsInfo column) {
        if (column == null) return false;
        String defType = column.getColDefType();
        if (defType != null && !defType.isBlank()) return true;
        String def = column.getColDef();
        return def != null && !def.isBlank();
    }

    public static List<DataGenRule> rulesForColumn(ColumnsInfo column) {
        if (column == null) return List.of();
        if (isDatabaseGenerated(column)) return List.of(DataGenRule.SKIP);

        LinkedHashSet<DataGenRule> rules = new LinkedHashSet<>();
        String type = column.getColType();
        if (isJsonType(type)) {
            rules.add(DataGenRule.JSON_OBJECT);
        } else if (isUuidType(type)) {
            rules.add(DataGenRule.UUID);
        } else if (isCharacterType(type)) {
            rules.add(DataGenRule.NAME);
            rules.add(DataGenRule.ID_CARD);
            rules.add(DataGenRule.BANK_CARD);
            rules.add(DataGenRule.LICENSE_PLATE);
            rules.add(DataGenRule.ADDRESS);
            rules.add(DataGenRule.PHONE);
            rules.add(DataGenRule.EMAIL);
            rules.add(DataGenRule.ENGLISH_NAME);
            rules.add(DataGenRule.USERNAME);
            rules.add(DataGenRule.UUID);
            rules.add(DataGenRule.RANDOM_STRING);
            rules.add(DataGenRule.PASSWORD);
            rules.add(DataGenRule.DIGIT_STRING);
            rules.add(DataGenRule.RANDOM_TEXT);
            rules.add(DataGenRule.JSON_OBJECT);
            rules.add(DataGenRule.SEQUENCE);
            rules.add(DataGenRule.RANDOM_INT);
            rules.add(DataGenRule.RANDOM_DECIMAL);
        } else if (isBooleanType(type)) {
            rules.add(DataGenRule.BOOL);
        } else if (isTimestampType(type)) {
            rules.add(DataGenRule.DATETIME);
            rules.add(DataGenRule.DATE);
        } else if (isDateType(type)) {
            rules.add(DataGenRule.DATE);
            rules.add(DataGenRule.DATETIME);
        } else if (isTimeOnlyType(type)) {
            rules.add(DataGenRule.TIME);
        } else if (isNumericType(type)) {
            rules.add(DataGenRule.RANDOM_INT);
            rules.add(DataGenRule.RANDOM_DECIMAL);
            rules.add(DataGenRule.SEQUENCE);
            rules.add(DataGenRule.BOOL);
        } else if ("BFILE".equals(baseType(type))) {
            rules.add(DataGenRule.FIXED);
        } else if (isBinaryType(type)) {
            rules.add(DataGenRule.RANDOM_BYTES);
        } else {
            rules.add(DataGenRule.NAME);
            rules.add(DataGenRule.ID_CARD);
            rules.add(DataGenRule.BANK_CARD);
            rules.add(DataGenRule.LICENSE_PLATE);
            rules.add(DataGenRule.ADDRESS);
            rules.add(DataGenRule.PHONE);
            rules.add(DataGenRule.EMAIL);
            rules.add(DataGenRule.RANDOM_STRING);
            rules.add(DataGenRule.PASSWORD);
        }
        if (rules.stream().noneMatch(r -> r == DataGenRule.FIXED)) {
            rules.add(DataGenRule.FIXED);
        }
        if (column.isIsNullable() || hasDefaultValue(column)) {
            rules.add(DataGenRule.SKIP);
        }
        if (column.isIsNullable()) {
            rules.add(DataGenRule.NULL);
        }
        return List.copyOf(rules);
    }

    public static DataGenRule suggestRule(ColumnsInfo column) {
        if (column == null || isDatabaseGenerated(column)) return DataGenRule.SKIP;
        String type = column.getColType();
        String rawName = cleanColumnName(column.getColName()).toLowerCase(Locale.ROOT);
        String compact = rawName.replace("_", "");
        boolean sequenceDefault = isSerialType(type) || containsNextval(column.getColDef());
        if (sequenceDefault) return DataGenRule.SKIP;

        if (isJsonType(type)) return DataGenRule.JSON_OBJECT;
        if (isUuidType(type) || rawName.equals("uuid") || rawName.endsWith("_uuid")) return DataGenRule.UUID;
        if (isBooleanType(type)) return DataGenRule.BOOL;
        if (isTimestampType(type)) return DataGenRule.DATETIME;
        if (isDateType(type)) return DataGenRule.DATE;
        if (isTimeOnlyType(type)) return DataGenRule.TIME;

        if (isCharacterType(type) || !isNumericType(type)) {
            if (!isNumericType(type) && !isBinaryType(type) && !"BFILE".equals(baseType(type))) {
                if (compact.equals("idcard") || compact.equals("idnumber") || compact.equals("certno")
                        || compact.equals("sfz") || compact.equals("sfzh") || compact.equals("identitycard")) {
                    return DataGenRule.ID_CARD;
                }
                if (looksLikeBankCardColumn(rawName, compact)) {
                    return DataGenRule.BANK_CARD;
                }
                if (looksLikeLicensePlateColumn(rawName, compact)) {
                    return DataGenRule.LICENSE_PLATE;
                }
                if (looksLikePasswordColumn(rawName, compact)) {
                    return DataGenRule.PASSWORD;
                }
                if (compact.equals("mobile") || compact.equals("mobilephone") || compact.equals("phoneno")
                        || compact.equals("telephone") || compact.equals("telno") || compact.equals("phone")
                        || compact.equals("sjh")) {
                    return DataGenRule.PHONE;
                }
                if (compact.equals("email") || compact.equals("emailaddress") || compact.equals("mailaddress")) {
                    return DataGenRule.EMAIL;
                }
                if (compact.equals("address") || compact.equals("addr") || compact.equals("address1")
                        || compact.equals("address2") || compact.equals("addr1") || compact.equals("addr2")) {
                    return DataGenRule.ADDRESS;
                }
                if (compact.equals("username") || compact.equals("loginname") || compact.equals("loginid")) {
                    return DataGenRule.USERNAME;
                }
                if (compact.equals("englishname") || compact.equals("enname")
                        || compact.equals("firstname") || compact.equals("lastname")) {
                    return DataGenRule.ENGLISH_NAME;
                }
                if (compact.equals("name") || compact.equals("realname") || compact.equals("fullname")
                        || compact.equals("xingming") || compact.equals("xm") || compact.equals("custname")
                        || compact.equals("customername") || compact.equals("personname")
                        || compact.equals("employeename") || compact.equals("empname")
                        || (rawName.endsWith("_name") && !rawName.equals("file_name") && !rawName.equals("table_name"))) {
                    return DataGenRule.NAME;
                }
                if (column.isIsPK() || rawName.equals("id")) return DataGenRule.UUID;
            }
        }
        if (isNumericType(type)) {
            if (column.isIsPK() || rawName.equals("id")) return DataGenRule.SEQUENCE;
            if (isIntegerType(type)) return DataGenRule.RANDOM_INT;
            if (isFixedDecimalType(type) && column.getTypeS() <= 0) return DataGenRule.RANDOM_INT;
            return DataGenRule.RANDOM_DECIMAL;
        }
        if (isBinaryType(type)) return DataGenRule.RANDOM_BYTES;
        return DataGenRule.FIXED;
    }

    public static String defaultParameter(DataGenRule rule, ColumnsInfo column, Random random) {
        Random r = random == null ? new Random() : random;
        if (rule == null) return "";
        return switch (rule) {
            case RANDOM_STRING -> {
                int max = maxStringLength(column);
                yield String.valueOf(Math.max(1, max > 0 ? Math.min(10, max) : 10));
            }
            case DIGIT_STRING -> {
                int max = maxStringLength(column);
                yield String.valueOf(Math.max(1, max > 0 ? Math.min(8, max) : 8));
            }
            case PASSWORD -> {
                int max = maxStringLength(column);
                yield String.valueOf(Math.max(1, max > 0 ? Math.min(12, max) : 12));
            }
            case RANDOM_TEXT -> {
                int max = maxStringLength(column);
                yield String.valueOf(Math.max(1, max > 0 ? Math.min(30, max) : 30));
            }
            case RANDOM_BYTES -> {
                int max = maxBinaryLength(column);
                yield String.valueOf(Math.max(1, max > 0 ? Math.min(16, max) : 16));
            }
            case RANDOM_INT, RANDOM_DECIMAL -> defaultNumericParameter(rule, column);
            case SEQUENCE -> {
                if (isCharacterType(column == null ? null : column.getColType())) yield "1";
                String name = column == null ? "" : cleanColumnName(column.getColName()).toLowerCase(Locale.ROOT);
                if (column != null && (column.isIsPK() || name.equals("id"))) {
                    BigInteger capacity = numericIntegerCapacity(column);
                    if (capacity.compareTo(BigInteger.valueOf(2_000_000L)) >= 0) {
                        long span = Math.min(90_000_000L, capacity.divide(BigInteger.valueOf(2)).longValue());
                        yield String.valueOf(1L + Math.floorMod(r.nextInt(), (int) span));
                    }
                }
                yield "1";
            }
            case FIXED -> defaultFixedParameter(column);
            default -> "";
        };
    }

    private static String defaultFixedParameter(ColumnsInfo column) {
        if (column == null) return "";
        String type = column.getColType();
        if (isJsonType(type)) return "{}";
        if (isBooleanType(type)) return "true";
        if (isTimestampType(type)) return "2024-01-01 12:00:00";
        if (isDateType(type)) return "2024-01-01";
        if (isTimeOnlyType(type)) return "12:00:00";
        if (isNumericType(type)) return "1";
        if (isBinaryType(type)) return "data";
        return "fixed";
    }

    static String defaultNumericParameter(DataGenRule rule, ColumnsInfo column) {
        boolean integerRule = rule == DataGenRule.RANDOM_INT;
        int scale = integerRule ? 0 : decimalRuleScale(column);
        BigDecimal min = BigDecimal.ZERO.setScale(scale);
        BigDecimal desiredCap = new BigDecimal(10000).setScale(scale, RoundingMode.DOWN);
        BigDecimal max;

        if (column != null && isIntegerType(column.getColType())) {
            String base = baseType(column.getColType());
            BigDecimal friendlyMax = base.equals("TINYINT") ? new BigDecimal(100)
                    : base.equals("SMALLINT") ? new BigDecimal(1000) : desiredCap;
            max = friendlyMax.min(desiredCap).setScale(scale, RoundingMode.DOWN);
        } else if (column != null && isFixedDecimalType(column.getColType()) && column.getTypeP() > 0) {
            int precision = Math.min(column.getTypeP(), 1000);
            int integerDigits = Math.max(0, precision - Math.max(0, column.getTypeS()));
            BigDecimal unit = BigDecimal.ONE.scaleByPowerOfTen(-scale);
            BigDecimal maxAllowed = BigDecimal.TEN.pow(integerDigits).subtract(unit);
            max = maxAllowed.min(desiredCap).setScale(scale, RoundingMode.DOWN);
        } else {
            max = desiredCap;
        }
        if (max.compareTo(min) < 0) {
            max = min;
        }
        return min.toPlainString() + "," + max.toPlainString();
    }

    static int decimalRuleScale(ColumnsInfo column) {
        if (column == null) {
            return 2;
        }
        if (isIntegerType(column.getColType())) {
            return 0;
        }
        int s = column.getTypeS();
        if (s >= 0 && s <= 18) {
            return s;
        }
        return isFixedDecimalType(column.getColType()) ? 0 : 2;
    }

    private static BigInteger numericIntegerCapacity(ColumnsInfo column) {
        if (column == null) {
            return BigInteger.valueOf(100_000_000L);
        }
        String type = column.getColType();
        if (isIntegerType(type)) {
            String base = baseType(type);
            if (base.equals("TINYINT")) return BigInteger.valueOf(120);
            if (base.equals("SMALLINT")) return BigInteger.valueOf(30_000);
            if (base.equals("MEDIUMINT")) return BigInteger.valueOf(8_000_000);
            return BigInteger.valueOf(2_000_000_000L);
        }
        if (isFixedDecimalType(type) && column.getTypeP() > 0) {
            int precision = Math.min(column.getTypeP(), 30);
            int digits = Math.max(0, precision - Math.max(0, column.getTypeS()));
            return BigInteger.TEN.pow(digits).subtract(BigInteger.ONE);
        }
        return BigInteger.valueOf(100_000_000L);
    }

    public static String validateParameter(DataGenRule rule, String parameter, ColumnsInfo column) {
        if (rule == null || rule == DataGenRule.SKIP || rule == DataGenRule.NULL
                || rule.paramKind() == DataGenRule.ParamKind.NONE) {
            return null;
        }
        String raw = parameter == null ? "" : parameter;
        String trimmed = raw.trim();
        switch (rule.paramKind()) {
            case LENGTH -> {
                if (trimmed.isEmpty()) return null;
                try {
                    int n = Integer.parseInt(trimmed);
                    if (n < 1 || n > MAX_STRING_LENGTH_PARAM) {
                        return I18n.t("metadata.datagen.validate.length",
                                "长度应为 1~%d 的整数").formatted(MAX_STRING_LENGTH_PARAM);
                    }
                    return null;
                } catch (NumberFormatException e) {
                    return I18n.t("metadata.datagen.validate.length",
                            "长度应为 1~%d 的整数").formatted(MAX_STRING_LENGTH_PARAM);
                }
            }
            case BYTES -> {
                if (trimmed.isEmpty()) return null;
                try {
                    int n = Integer.parseInt(trimmed);
                    if (n < 1 || n > MAX_BYTES_PARAM) {
                        return I18n.t("metadata.datagen.validate.bytes",
                                "字节数应为 1~%d 的整数").formatted(MAX_BYTES_PARAM);
                    }
                    return null;
                } catch (NumberFormatException e) {
                    return I18n.t("metadata.datagen.validate.bytes",
                            "字节数应为 1~%d 的整数").formatted(MAX_BYTES_PARAM);
                }
            }
            case INT_RANGE -> {
                if (trimmed.isEmpty()) return null;
                BigInteger[] range = parseIntegerRange(trimmed);
                if (range == null || range[0].compareTo(range[1]) > 0) {
                    return I18n.t("metadata.datagen.validate.int_range",
                            "整数范围应为“最小整数,最大整数”，且最小值不大于最大值");
                }
                return null;
            }
            case DECIMAL_RANGE -> {
                if (trimmed.isEmpty()) return null;
                BigDecimal[] range = parseDecimalRange(trimmed);
                if (range == null || range[0].compareTo(range[1]) > 0) {
                    return I18n.t("metadata.datagen.validate.decimal_range",
                            "小数范围应为“最小值,最大值”（数字），且最小值不大于最大值");
                }
                return null;
            }
            case SEQUENCE -> {
                if (trimmed.isEmpty()) return null;
                try {
                    new BigInteger(trimmed);
                    return null;
                } catch (NumberFormatException e) {
                    return I18n.t("metadata.datagen.validate.sequence", "起始值应为整数");
                }
            }
            case DATE_RANGE -> {
                if (trimmed.isEmpty()) return null;
                LocalDate[] range = parseDateRange(trimmed);
                if (range == null) {
                    return I18n.t("metadata.datagen.validate.date_range",
                            "日期范围应为 yyyy-MM-dd,yyyy-MM-dd，且开始日期不晚于结束日期");
                }
                return null;
            }
            case FIXED -> {
                if (trimmed.isEmpty() && (column == null || !column.isIsNullable()
                        || !isCharacterType(column.getColType()))) {
                    return I18n.t("metadata.datagen.validate.fixed_required", "该类型列的固定值不能为空");
                }
                return null;
            }
            default -> {
                return null;
            }
        }
    }

    public static Object generate(DataGenRule rule,
                                  ColumnsInfo column,
                                  long rowIndex,
                                  String parameter,
                                  Random random) {
        Random r = random == null ? new Random() : random;
        if (rule == null || rule == DataGenRule.NULL || rule == DataGenRule.SKIP) return null;
        Object value = switch (rule) {
            case NAME -> chineseName(r);
            case ENGLISH_NAME -> englishName(r);
            case ID_CARD -> idCard(r);
            case BANK_CARD -> bankCardNumber(r);
            case LICENSE_PLATE -> licensePlate(r);
            case ADDRESS -> address(r);
            case PHONE -> phone(r);
            case EMAIL -> email(r);
            case USERNAME -> username(r);
            case UUID -> new java.util.UUID(r.nextLong(), r.nextLong()).toString();
            case RANDOM_STRING -> randomChars(ALNUM, stringLengthParam(parameter, defaultLen(column, 10), MAX_STRING_LENGTH_PARAM), r);
            case PASSWORD -> password(stringLengthParam(parameter, defaultLen(column, 12), MAX_STRING_LENGTH_PARAM), r);
            case DIGIT_STRING -> digitString(stringLengthParam(parameter, defaultLen(column, 8), MAX_STRING_LENGTH_PARAM), r);
            case RANDOM_TEXT -> chineseText(stringLengthParam(parameter, defaultLen(column, 30), MAX_STRING_LENGTH_PARAM), r);
            case RANDOM_INT -> randomIntValue(column, parameter, r);
            case RANDOM_DECIMAL -> randomDecimalValue(column, parameter, r);
            case SEQUENCE -> sequenceValue(parameter, rowIndex);
            case DATE -> java.sql.Date.valueOf(randomLocalDate(parameter, r));
            case DATETIME -> {
                LocalDate[] dateRange = dateRangeOrDefault(parameter);
                LocalDate start = dateRange[0];
                LocalDate end = dateRange[1];
                long days = end.toEpochDay() - start.toEpochDay() + 1;
                LocalDate day = LocalDate.ofEpochDay(start.toEpochDay() + Math.floorMod(r.nextLong(), days));
                long seconds = Math.floorMod(r.nextLong(), 86_400L);
                yield java.sql.Timestamp.valueOf(day.atStartOfDay().plusSeconds(seconds));
            }
            case TIME -> java.sql.Time.valueOf(LocalTime.ofSecondOfDay(Math.floorMod(r.nextLong(), 86_400L)));
            case BOOL -> r.nextBoolean();
            case RANDOM_BYTES -> randomBytes(parameter, column, r);
            case JSON_OBJECT -> new JSONObject()
                    .put("name", chineseName(r))
                    .put("age", 18 + r.nextInt(50))
                    .put("city", CITY_NAMES[r.nextInt(CITY_NAMES.length)])
                    .toString();
            case FIXED -> parameter == null ? "" : parameter;
            default -> null;
        };

        String type = column == null ? "" : column.getColType();
        if (isCharacterType(type) && maxStringLength(column) > 0) {
            if (value instanceof String s) {
                String fitted = fitUtf8(s, maxStringLength(column));
                return fitted.isEmpty() && !s.isEmpty() ? "x" : fitted;
            }
            if (value instanceof Number n) return fitUtf8(numberText(n), maxStringLength(column));
        }
        return value;
    }

    public static boolean isValidIdCard(String id) {
        if (id == null || !id.matches("[0-9]{17}[0-9Xx]")) return false;
        try {
            LocalDate.parse(id.substring(6, 14), ID_BIRTH_FORMAT);
        } catch (RuntimeException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return false;
        }
        return idCardCheckChar(id.substring(0, 17)) == Character.toUpperCase(id.charAt(17));
    }

    public static String fitUtf8(String value, int maxByteLength) {
        if (value == null || maxByteLength <= 0) return value;
        int used = 0;
        int end = 0;
        while (end < value.length()) {
            int cp = value.codePointAt(end);
            int bytes = utf8Length(cp);
            if (used + bytes > maxByteLength) break;
            used += bytes;
            end += Character.charCount(cp);
        }
        return value.substring(0, end);
    }

    public static String formatColumnType(ColumnsInfo column) {
        if (column == null) {
            return "";
        }
        String type = column.getColType() == null ? "" : column.getColType().trim();
        String normalized = type.toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (normalized.matches("N?VARCHAR\\s*\\(\\s*MAX\\s*\\)")
                || normalized.matches("VARBINARY\\s*\\(\\s*MAX\\s*\\)")) {
            return type;
        }
        if (isLargeObjectType(type)) {
            return baseType(type);
        }
        if (type.isEmpty() || type.contains("(")) {
            return type;
        }
        if (isCharacterType(type)) {
            int length = column.getColLength() > 0 ? column.getColLength() : column.getTypeP();
            return length > 0 && length < 1_000_000 ? type + "(" + length + ")" : type;
        }
        String base = baseType(type);
        if (base.startsWith("DECIMAL") || base.startsWith("NUMERIC")
                || base.startsWith("NUMBER") || base.equals("DEC")) {
            int precision = column.getTypeP();
            if (precision > 0) {
                return column.getTypeS() > 0
                        ? type + "(" + precision + "," + column.getTypeS() + ")"
                        : type + "(" + precision + ")";
            }
        }
        return type;
    }

    public static String previewText(Object value) {
        if (value == null) return "NULL";
        if (value instanceof byte[] bytes) {
            StringBuilder sb = new StringBuilder("0x");
            int limit = Math.min(bytes.length, 12);
            for (int i = 0; i < limit; i++) {
                sb.append(String.format(Locale.ROOT, "%02X", bytes[i]));
            }
            if (bytes.length > limit) sb.append("…");
            return sb + " (" + bytes.length + ")";
        }
        String s = value instanceof BigDecimal bd ? bd.toPlainString() : String.valueOf(value);
        return s.length() <= 80 ? s : s.substring(0, 80) + "…";
    }

    public static boolean isCharacterType(String type) {
        String b = baseType(type);
        return b.startsWith("CHAR") || b.startsWith("NCHAR") || b.startsWith("VARCHAR")
                || b.startsWith("NVARCHAR") || b.startsWith("LVARCHAR")
                || b.equals("NATIONAL CHARACTER") || b.startsWith("NATIONAL CHARACTER ")
                || b.startsWith("CHARACTER") || b.startsWith("TEXT") || b.startsWith("NTEXT")
                || b.equals("TINYTEXT") || b.equals("MEDIUMTEXT") || b.equals("LONGTEXT")
                || b.startsWith("CLOB") || b.startsWith("NCLOB") || b.startsWith("DBCLOB")
                || b.equals("STRING") || b.equals("LONG");
    }

    /** 类型本身已经表示大对象，不能把存储层长度拼成 TEXT(n)/BYTE(n) 等列类型。 */
    public static boolean isLargeObjectType(String type) {
        String b = baseType(type);
        return switch (b) {
            case "TEXT", "NTEXT", "TINYTEXT", "MEDIUMTEXT", "LONGTEXT",
                 "CLOB", "NCLOB", "DBCLOB", "CLOB2", "LONG", "LONG VARCHAR",
                 "CHARACTER LARGE OBJECT", "NATIONAL CHARACTER LARGE OBJECT", "NCHAR LARGE OBJECT",
                 "BYTE", "BLOB", "TINYBLOB", "MEDIUMBLOB", "LONGBLOB",
                 "BYTEA", "IMAGE", "LONG RAW", "LONG VARBINARY", "BINARY LARGE OBJECT", "BFILE" -> true;
            default -> false;
        };
    }

    public static boolean isNumericType(String type) {
        if (isIntegerType(type)) return true;
        String b = baseType(type);
        return b.startsWith("NUMBER") || b.startsWith("NUMERIC") || b.startsWith("DECIMAL")
                || b.equals("DEC") || b.startsWith("FLOAT") || b.startsWith("DOUBLE")
                || b.equals("REAL") || b.equals("SMALLFLOAT") || b.equals("BINARY_FLOAT")
                || b.equals("BINARY_DOUBLE") || b.equals("MONEY") || b.equals("SMALLMONEY");
    }

    public static boolean isIntegerType(String type) {
        return INTEGER_TYPES.contains(baseType(type));
    }

    private static boolean isFixedDecimalType(String type) {
        String b = baseType(type);
        return b.startsWith("NUMBER") || b.startsWith("NUMERIC")
                || b.startsWith("DECIMAL") || b.equals("DEC");
    }

    public static boolean isBooleanType(String type) {
        String b = baseType(type);
        return b.equals("BOOLEAN") || b.equals("BOOL") || b.equals("BIT");
    }

    public static boolean isTimestampType(String type) {
        String b = baseType(type);
        return b.startsWith("TIMESTAMP") || b.startsWith("DATETIME");
    }

    public static boolean isDateType(String type) {
        String b = baseType(type);
        return b.startsWith("DATE") && !isTimestampType(type);
    }

    public static boolean isTimeOnlyType(String type) {
        String b = baseType(type);
        return b.startsWith("TIME") && !b.startsWith("TIMESTAMP");
    }

    public static boolean isBinaryType(String type) {
        String b = baseType(type);
        return b.equals("BYTE") || b.startsWith("BLOB") || b.equals("BYTEA") || b.equals("RAW")
                || b.equals("LONG RAW") || b.equals("BINARY") || b.equals("VARBINARY")
                || b.equals("IMAGE");
    }

    public static boolean isJsonType(String type) {
        String b = baseType(type);
        return b.startsWith("JSON") || b.equals("JSONB") || b.equals("BSON");
    }

    public static boolean isUuidType(String type) {
        return baseType(type).equals("UUID");
    }

    public static int maxStringLength(ColumnsInfo column) {
        if (column == null || !isCharacterType(column.getColType())
                || isLargeObjectType(column.getColType())) return 0;
        int len = column.getColLength() > 0 ? column.getColLength() : column.getTypeP();
        return len > 0 && len < 1_000_000 ? len : 0;
    }

    static int maxBinaryLength(ColumnsInfo column) {
        if (column == null || !isBinaryType(column.getColType())
                || isLargeObjectType(column.getColType())) return 0;
        int len = column.getColLength() > 0 ? column.getColLength() : column.getTypeP();
        return len > 0 && len < 1_000_000 ? len : 0;
    }

    static String baseType(String type) {
        if (type == null || type.isEmpty()) return "";
        int end = type.length();
        for (int i = 0; i < end; i++) {
            if (type.charAt(i) == '(') {
                end = i;
                break;
            }
        }
        String t = type.substring(0, end).trim().toUpperCase(Locale.ROOT);
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if ((c == ' ' && i > 0 && t.charAt(i - 1) == ' ') || (c != ' ' && Character.isWhitespace(c))) {
                StringBuilder sb = new StringBuilder(t.length());
                boolean prevSpace = false;
                for (int j = 0; j < t.length(); j++) {
                    char ch = t.charAt(j);
                    if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\f') {
                        if (!prevSpace) sb.append(' ');
                        prevSpace = true;
                    } else {
                        sb.append(ch);
                        prevSpace = false;
                    }
                }
                return sb.toString().trim();
            }
        }
        return t;
    }

    private static boolean isSerialType(String type) {
        String b = baseType(type);
        return b.equals("SERIAL") || b.equals("BIGSERIAL") || b.equals("SMALLSERIAL") || b.equals("SERIAL8");
    }

    private static boolean containsNextval(String def) {
        return def != null && def.toLowerCase(Locale.ROOT).contains("nextval(");
    }

    private static String cleanColumnName(String name) {
        if (name == null) return "";
        String t = name.trim();
        if ((t.startsWith("\"") && t.endsWith("\"") && t.length() >= 2)
                || (t.startsWith("`") && t.endsWith("`") && t.length() >= 2)
                || (t.startsWith("[") && t.endsWith("]") && t.length() >= 2)) {
            return t.substring(1, t.length() - 1);
        }
        return t;
    }

    private static boolean looksLikeBankCardColumn(String rawName, String compact) {
        return compact.contains("bankcard")
                || compact.equals("cardno") || compact.equals("cardnumber")
                || compact.equals("creditcard") || compact.equals("creditcardno")
                || rawName.contains("银行卡");
    }

    private static boolean looksLikePasswordColumn(String rawName, String compact) {
        return compact.contains("password") || compact.contains("passwd")
                || compact.equals("pwd") || compact.endsWith("pwd")
                || rawName.contains("密码");
    }

    private static boolean looksLikeLicensePlateColumn(String rawName, String compact) {
        return compact.equals("licenseplate") || compact.equals("licenseplatenumber")
                || compact.equals("platenumber") || compact.equals("plateno") || compact.equals("plate")
                || compact.equals("numberplate") || compact.equals("carplatenumber")
                || compact.contains("carplate") || compact.contains("vehicleplate")
                || compact.equals("carnumber") || compact.equals("carno")
                || compact.equals("chepai") || compact.equals("chepaihao")
                || rawName.contains("车牌");
    }

    static String chineseName(Random r) {
        String surname = SURNAMES[r.nextInt(SURNAMES.length)];
        String given1 = GIVEN_CHARS[r.nextInt(GIVEN_CHARS.length)];
        String given2 = r.nextBoolean() ? GIVEN_CHARS[r.nextInt(GIVEN_CHARS.length)] : "";
        return surname + given1 + given2;
    }

    static String englishName(Random r) {
        return EN_FIRST[r.nextInt(EN_FIRST.length)] + " " + EN_LAST[r.nextInt(EN_LAST.length)];
    }

    static String idCard(Random r) {
        String region = ID_REGION_CODES[r.nextInt(ID_REGION_CODES.length)];
        LocalDate start = LocalDate.of(1950, 1, 1);
        LocalDate end = LocalDate.of(2008, 12, 31);
        long days = end.toEpochDay() - start.toEpochDay() + 1;
        LocalDate birth = LocalDate.ofEpochDay(start.toEpochDay() + Math.floorMod(r.nextLong(), days));
        String seq = String.format(Locale.ROOT, "%03d", r.nextInt(1000));
        String first17 = region + birth.format(ID_BIRTH_FORMAT) + seq;
        return first17 + idCardCheckChar(first17);
    }

    static char idCardCheckChar(String first17) {
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            sum += (first17.charAt(i) - '0') * ID_WEIGHTS[i];
        }
        return ID_WEIGHTS_CODE[sum % 11];
    }

    static String bankCardNumber(Random r) {
        int length = 16 + r.nextInt(4);
        StringBuilder card = new StringBuilder(length);
        card.append("62");
        for (int i = 2; i < length - 1; i++) {
            card.append(r.nextInt(10));
        }
        card.append(bankCardCheckDigit(card));
        return card.toString();
    }

    private static char bankCardCheckDigit(CharSequence body) {
        int sum = 0;
        boolean doubled = true;
        for (int i = body.length() - 1; i >= 0; i--) {
            int digit = body.charAt(i) - '0';
            if (doubled) {
                digit *= 2;
                if (digit > 9) digit -= 9;
            }
            sum += digit;
            doubled = !doubled;
        }
        return (char) ('0' + (10 - sum % 10) % 10);
    }

    public static boolean isValidBankCardNumber(String number) {
        if (number == null || number.length() < 16 || number.length() > 19) return false;
        int sum = 0;
        boolean doubled = false;
        for (int i = number.length() - 1; i >= 0; i--) {
            char ch = number.charAt(i);
            if (ch < '0' || ch > '9') return false;
            int digit = ch - '0';
            if (doubled) {
                digit *= 2;
                if (digit > 9) digit -= 9;
            }
            sum += digit;
            doubled = !doubled;
        }
        return sum % 10 == 0;
    }

    static String licensePlate(Random r) {
        String letters2 = randomChars(PLATE_LETTERS.toCharArray(), 2, r);
        String letters3 = randomChars(PLATE_LETTERS.toCharArray(), 3, r);
        return switch (r.nextInt(28)) {
            case 0, 1, 2 -> {
                char prov = PLATE_PROVINCES.charAt(r.nextInt(PLATE_PROVINCES.length()));
                char city = PLATE_LETTERS.charAt(r.nextInt(PLATE_LETTERS.length()));
                String body = randomChars(PLATE_ALNUM_CHARS, 4, r)
                        + (r.nextInt(5) == 0 ? String.valueOf("挂学警".charAt(r.nextInt(3)))
                            : randomChars(PLATE_ALNUM_CHARS, 1, r));
                yield String.valueOf(prov) + city + body;
            }
            case 3, 4 -> String.valueOf(PLATE_PROVINCES.charAt(r.nextInt(PLATE_PROVINCES.length())))
                    + PLATE_LETTERS.charAt(r.nextInt(PLATE_LETTERS.length()))
                    + (r.nextBoolean() ? 'D' : 'F') + randomChars(PLATE_ALNUM_CHARS, 5, r);
            case 5 -> String.valueOf(PLATE_PROVINCES.charAt(r.nextInt(PLATE_PROVINCES.length())))
                    + PLATE_LETTERS.charAt(r.nextInt(PLATE_LETTERS.length()))
                    + randomChars(PLATE_ALNUM_CHARS, 5, r) + (r.nextBoolean() ? 'D' : 'F');
            case 6 -> letters2 + (r.nextBoolean() ? " " : "") + digitString(3 + r.nextInt(2), r);
            case 7 -> "M" + letters2.charAt(0) + "-" + digitString(2, r) + "-" + digitString(2, r);
            case 8 -> (r.nextBoolean() ? letters3 : letters2) + "-" + digitString(4, r);
            case 9 -> letters3 + (r.nextBoolean() ? "-" : "") + digitString(4, r);
            case 10 -> r.nextInt(10) + letters3 + digitString(3, r);
            case 11 -> randomChars(PLATE_LETTERS.toCharArray(), 4, r)
                    + (r.nextBoolean() ? " " : "-") + digitString(3, r);
            case 12 -> letters2 + digitString(2, r) + (r.nextBoolean() ? " " : "") + letters3;
            case 13 -> letters2.charAt(0) + digitString(3, r) + letters3;
            case 14 -> randomChars(PLATE_LETTERS.toCharArray(), 1 + r.nextInt(3), r) + "-"
                    + randomChars(PLATE_LETTERS.toCharArray(), 1 + r.nextInt(2), r)
                    + (r.nextBoolean() ? " " : "") + digitString(1 + r.nextInt(4), r);
            case 15 -> letters2 + "-" + digitString(3, r) + "-" + randomChars(PLATE_LETTERS.toCharArray(), 2, r);
            case 16 -> letters2 + digitString(3, r) + randomChars(PLATE_LETTERS.toCharArray(), 2, r);
            case 17 -> digitString(4, r) + letters3;
            case 18 -> PLATE_IN_STATES[r.nextInt(PLATE_IN_STATES.length)] + digitString(2, r)
                    + (r.nextBoolean() ? letters2 : letters2.charAt(0)) + digitString(4, r);
            case 19 -> PLATE_JP_CITIES[r.nextInt(PLATE_JP_CITIES.length)] + digitString(3, r)
                    + PLATE_JP_HIRAGANA.charAt(r.nextInt(PLATE_JP_HIRAGANA.length())) + digitString(4, r);
            case 20 -> digitString(2 + r.nextInt(2), r)
                    + PLATE_KR_HANGUL.charAt(r.nextInt(PLATE_KR_HANGUL.length())) + digitString(4, r);
            case 21 -> letters3 + r.nextInt(10) + letters2.charAt(0) + digitString(2, r);
            case 22 -> r.nextBoolean() ? letters3 + digitString(3, r)
                    : r.nextInt(10) + letters3 + digitString(2, r);
            case 23 -> PLATE_RU_LETTERS.charAt(r.nextInt(PLATE_RU_LETTERS.length())) + digitString(3, r)
                    + randomChars(PLATE_RU_CHARS, 2, r) + digitString(2, r);
            case 24 -> "S" + letters2 + digitString(4, r)
                    + PLATE_LETTERS.charAt(r.nextInt(PLATE_LETTERS.length()));
            case 25 -> letters2 + "-" + digitString(3, r) + "-" + letters2.charAt(0);
            case 26 -> digitString(2, r) + "-" + letters3 + "-" + r.nextInt(10);
            default -> letters3 + "-" + digitString(3, r);
        };
    }

    static String address(Random r) {
        String[] place = ADDRESS_PLACES[r.nextInt(ADDRESS_PLACES.length)];
        return place[0] + place[1] + (1 + r.nextInt(9999)) + "号";
    }

    static String phone(Random r) {
        char second = "3456789".charAt(r.nextInt(7));
        return "1" + second + String.format(Locale.ROOT, "%09d", r.nextInt(1_000_000_000));
    }

    static String username(Random r) {
        return PINYIN[r.nextInt(PINYIN.length)] + PINYIN[r.nextInt(PINYIN.length)]
                + String.format(Locale.ROOT, "%03d", r.nextInt(1000));
    }

    static String email(Random r) {
        return username(r) + "@" + EMAIL_DOMAINS[r.nextInt(EMAIL_DOMAINS.length)];
    }

    static String randomChars(char[] pool, int length, Random r) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) sb.append(pool[r.nextInt(pool.length)]);
        return sb.toString();
    }

    static String password(int length, Random r) {
        int n = Math.max(1, Math.min(length, MAX_STRING_LENGTH_PARAM));
        char[] out = new char[n];
        char[][] classes = {PWD_UPPER, PWD_LOWER, PWD_DIGITS, PWD_SPECIAL};
        int required = Math.min(n, classes.length);
        for (int i = 0; i < required; i++) {
            char[] pool = classes[i];
            out[i] = pool[r.nextInt(pool.length)];
        }
        for (int i = required; i < n; i++) {
            out[i] = PWD_ALL[r.nextInt(PWD_ALL.length)];
        }
        for (int i = n - 1; i > 0; i--) {
            int j = r.nextInt(i + 1);
            char tmp = out[i];
            out[i] = out[j];
            out[j] = tmp;
        }
        return new String(out);
    }

    static String digitString(int length, Random r) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) sb.append(r.nextInt(10));
        return sb.toString();
    }

    static String chineseText(int targetChars, Random r) {
        StringBuilder sb = new StringBuilder();
        while (sb.length() < targetChars) {
            sb.append(TEXT_WORDS[r.nextInt(TEXT_WORDS.length)]);
        }
        return sb.substring(0, targetChars);
    }

    static byte[] randomBytes(String parameter, ColumnsInfo column, Random r) {
        int len = positiveIntOrDefault(parameter, 16);
        len = Math.min(len, MAX_BYTES_PARAM);
        int max = maxBinaryLength(column);
        if (max > 0) len = Math.min(len, max);
        byte[] bytes = new byte[Math.max(1, len)];
        r.nextBytes(bytes);
        return bytes;
    }

    private static Object sequenceValue(String parameter, long rowIndex) {
        String p = parameter == null ? "" : parameter.trim();
        BigInteger start;
        try {
            start = p.isEmpty() ? BigInteger.ONE : new BigInteger(p);
        } catch (NumberFormatException e) {
            start = BigInteger.ONE;
        }
        return new BigDecimal(start.add(BigInteger.valueOf(Math.max(1, rowIndex) - 1)));
    }

    private static BigDecimal randomIntValue(ColumnsInfo column, String parameter, Random r) {
        BigDecimal[] range = parseDecimalRange(parameter);
        if (range == null || range[0].compareTo(range[1]) > 0) {
            range = parseDecimalRange(defaultNumericParameter(DataGenRule.RANDOM_INT, column));
        }
        if (range == null) {
            range = new BigDecimal[]{BigDecimal.ZERO, new BigDecimal(10000)};
        }
        return randomInRange(range[0], range[1], 0, r);
    }

    private static BigDecimal randomDecimalValue(ColumnsInfo column, String parameter, Random r) {
        int scale = decimalRuleScale(column);
        BigDecimal[] range = parseDecimalRange(parameter);
        if (range == null || range[0].compareTo(range[1]) > 0) {
            range = parseDecimalRange(defaultNumericParameter(DataGenRule.RANDOM_DECIMAL, column));
        }
        if (range == null) {
            range = new BigDecimal[]{BigDecimal.ZERO, new BigDecimal(10000)};
        }
        return randomInRange(range[0], range[1], scale, r);
    }

    static BigDecimal randomInRange(BigDecimal min, BigDecimal max, int scale, Random r) {
        if (min.compareTo(max) == 0) return min.setScale(scale, RoundingMode.DOWN);
        BigDecimal span = max.subtract(min);
        BigDecimal value = min.add(span.multiply(BigDecimal.valueOf(r.nextDouble()))).setScale(scale, RoundingMode.DOWN);
        if (value.compareTo(max) > 0) return max;
        if (value.compareTo(min) < 0) return min;
        return value;
    }

    private static LocalDate randomLocalDate(String parameter, Random r) {
        LocalDate[] range = dateRangeOrDefault(parameter);
        long days = range[1].toEpochDay() - range[0].toEpochDay() + 1;
        long offset = Math.floorMod(r.nextLong(), days);
        return LocalDate.ofEpochDay(range[0].toEpochDay() + offset);
    }

    static LocalDate[] dateRangeOrDefault(String parameter) {
        LocalDate[] range = parseDateRange(parameter);
        if (range != null) return range;
        LocalDate end = LocalDate.now();
        return new LocalDate[]{end.minusYears(5), end};
    }

    static String numberText(Number n) {
        return n instanceof BigDecimal bd ? bd.toPlainString() : n.toString();
    }

    static int defaultLen(ColumnsInfo column, int fallback) {
        int max = maxStringLength(column);
        return Math.max(1, max > 0 ? Math.min(fallback, max) : fallback);
    }

    static int stringLengthParam(String parameter, int defaultLen, int maxAllowed) {
        int n = positiveIntOrDefault(parameter, defaultLen);
        return Math.max(1, Math.min(n, maxAllowed));
    }

    static int positiveIntOrDefault(String parameter, int defaultValue) {
        if (parameter == null || parameter.isBlank()) return defaultValue;
        try {
            int n = Integer.parseInt(parameter.trim());
            return n > 0 ? n : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static BigInteger[] parseIntegerRange(String parameter) {
        String[] parts = splitPair(parameter);
        if (parts == null) return null;
        try {
            return new BigInteger[]{new BigInteger(parts[0]), new BigInteger(parts[1])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static BigDecimal[] parseDecimalRange(String parameter) {
        if (parameter == null || parameter.isBlank()) return null;
        String[] parts = splitPair(parameter);
        if (parts == null) return null;
        try {
            return new BigDecimal[]{new BigDecimal(parts[0]), new BigDecimal(parts[1])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static LocalDate[] parseDateRange(String parameter) {
        if (parameter == null || parameter.isBlank()) return null;
        String[] parts = splitPair(parameter);
        if (parts == null) return null;
        try {
            LocalDate start = LocalDate.parse(parts[0], DATE_FORMAT);
            LocalDate end = LocalDate.parse(parts[1], DATE_FORMAT);
            return start.isAfter(end) ? null : new LocalDate[]{start, end};
        } catch (RuntimeException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            return null;
        }
    }

    private static String[] splitPair(String value) {
        if (value == null) return null;
        String t = value.trim();
        String[] parts = t.contains("~") ? t.split("~", -1) : t.split("[,，]", -1);
        if (parts.length != 2) return null;
        String a = parts[0].trim();
        String b = parts[1].trim();
        return a.isEmpty() || b.isEmpty() ? null : new String[]{a, b};
    }

    private static int utf8Length(int codePoint) {
        if (codePoint <= 0x7F) return 1;
        if (codePoint <= 0x7FF) return 2;
        if (codePoint <= 0xFFFF) return 3;
        return 4;
    }
}
