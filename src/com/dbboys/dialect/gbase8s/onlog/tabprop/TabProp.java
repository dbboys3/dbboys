package com.dbboys.dialect.gbase8s.onlog.tabprop;

public class TabProp {
    private static final long serialVersionUID = -6453694002473264841L;
    /*
     * 内部表结构：字段名，定义的字段名，字段属性（一般指括号内的值），字段最长值
     * 从配置文件中读取表属性
     */
    // 字段名称
    public String  colname;

    // 字段类型：字段名称
    public String  coltype;

    // 字段属性，如year to second, 10,5
    public String  colprop;

    // 最大长度，用于lob类型数据对齐
    public Integer colmaxlen;
}
