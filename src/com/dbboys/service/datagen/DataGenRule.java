package com.dbboys.service.datagen;

import com.dbboys.infra.i18n.I18n;

public enum DataGenRule {
    SKIP("metadata.datagen.rule.skip", "跳过此列", ParamKind.NONE),
    NAME("metadata.datagen.rule.name", "随机姓名", ParamKind.NONE),
    ENGLISH_NAME("metadata.datagen.rule.english_name", "英文姓名", ParamKind.NONE),
    ID_CARD("metadata.datagen.rule.id_card", "身份证号", ParamKind.NONE),
    BANK_CARD("metadata.datagen.rule.bank_card", "随机银行卡号", ParamKind.NONE),
    LICENSE_PLATE("metadata.datagen.rule.license_plate", "车牌号", ParamKind.NONE),
    ADDRESS("metadata.datagen.rule.address", "随机地址", ParamKind.NONE),
    PHONE("metadata.datagen.rule.phone", "手机号", ParamKind.NONE),
    EMAIL("metadata.datagen.rule.email", "邮箱地址", ParamKind.NONE),
    USERNAME("metadata.datagen.rule.username", "随机用户名", ParamKind.NONE),
    UUID("metadata.datagen.rule.uuid", "UUID", ParamKind.NONE),
    RANDOM_STRING("metadata.datagen.rule.random_string", "随机字符串", ParamKind.LENGTH),
    PASSWORD("metadata.datagen.rule.password", "随机密码", ParamKind.LENGTH),
    DIGIT_STRING("metadata.datagen.rule.digit_string", "随机数字串", ParamKind.LENGTH),
    RANDOM_TEXT("metadata.datagen.rule.random_text", "随机中文文本", ParamKind.LENGTH),
    RANDOM_INT("metadata.datagen.rule.random_int", "随机整数", ParamKind.INT_RANGE),
    RANDOM_DECIMAL("metadata.datagen.rule.random_decimal", "随机小数", ParamKind.DECIMAL_RANGE),
    SEQUENCE("metadata.datagen.rule.sequence", "递增序号", ParamKind.SEQUENCE),
    DATE("metadata.datagen.rule.date", "随机日期", ParamKind.DATE_RANGE),
    DATETIME("metadata.datagen.rule.datetime", "随机日期时间", ParamKind.DATE_RANGE),
    TIME("metadata.datagen.rule.time", "随机时间", ParamKind.NONE),
    BOOL("metadata.datagen.rule.bool", "随机布尔值", ParamKind.NONE),
    RANDOM_BYTES("metadata.datagen.rule.random_bytes", "随机二进制", ParamKind.BYTES),
    JSON_OBJECT("metadata.datagen.rule.json_object", "随机JSON", ParamKind.NONE),
    FIXED("metadata.datagen.rule.fixed", "固定值", ParamKind.FIXED),
    NULL("metadata.datagen.rule.null", "NULL", ParamKind.NONE);

    public enum ParamKind {
        NONE("", ""),
        FIXED("metadata.datagen.param.fixed", "输入固定值"),
        INT_RANGE("metadata.datagen.param.int_range", "最小值,最大值"),
        DECIMAL_RANGE("metadata.datagen.param.decimal_range", "最小值,最大值"),
        LENGTH("metadata.datagen.param.length", "长度"),
        SEQUENCE("metadata.datagen.param.sequence", "起始整数"),
        DATE_RANGE("metadata.datagen.param.date_range", "yyyy-MM-dd,yyyy-MM-dd(可空)"),
        BYTES("metadata.datagen.param.bytes", "字节数");

        private final String promptKey;
        private final String promptFallback;

        ParamKind(String promptKey, String promptFallback) {
            this.promptKey = promptKey;
            this.promptFallback = promptFallback;
        }

        public String prompt() {
            return promptKey.isEmpty() ? "" : I18n.t(promptKey, promptFallback);
        }
    }

    private final String labelKey;
    private final String fallbackLabel;
    private final ParamKind paramKind;

    DataGenRule(String labelKey, String fallbackLabel, ParamKind paramKind) {
        this.labelKey = labelKey;
        this.fallbackLabel = fallbackLabel;
        this.paramKind = paramKind;
    }

    public ParamKind paramKind() {
        return paramKind;
    }

    public boolean takesParameter() {
        return paramKind != ParamKind.NONE;
    }

    public String label() {
        return I18n.t(labelKey, fallbackLabel);
    }

    @Override
    public String toString() {
        return label();
    }
}
