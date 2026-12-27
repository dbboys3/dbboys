package com.dbboys.service.export;

import com.dbboys.infra.i18n.I18n;

public enum DataMaskRule {
    NONE("export.mask.rule.none", "不脱敏", ParamKind.NONE),
    PARTIAL("export.mask.rule.partial", "保留首尾掩码", ParamKind.PARTIAL),
    NAME("export.mask.rule.name", "姓名掩码", ParamKind.NONE),
    PHONE("export.mask.rule.phone", "手机号掩码", ParamKind.NONE),
    ID_CARD("export.mask.rule.id_card", "身份证掩码", ParamKind.NONE),
    EMAIL("export.mask.rule.email", "邮箱掩码", ParamKind.NONE),
    ADDRESS("export.mask.rule.address", "地址掩码", ParamKind.NONE),
    CARD("export.mask.rule.card", "银行卡掩码", ParamKind.NONE),
    LICENSE_PLATE("export.mask.rule.license_plate", "车牌号掩码", ParamKind.NONE),
    PASSWORD("export.mask.rule.password", "密码掩码", ParamKind.NONE),
    RANDOM_NUMBER("export.mask.rule.random_number", "随机数", ParamKind.NUMBER_RANGE),
    RANDOM_DATE("export.mask.rule.random_date", "随机日期", ParamKind.DATE_RANGE),
    NULL("export.mask.rule.null", "置空", ParamKind.NONE);

    public enum ParamKind {NONE, PARTIAL, NUMBER_RANGE, DATE_RANGE}

    private final String labelKey;
    private final String fallbackLabel;
    private final ParamKind paramKind;

    DataMaskRule(String labelKey, String fallbackLabel, ParamKind paramKind) {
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
