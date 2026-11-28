package com.dbboys.dialect.gbase8s.onlog.dbtype;

import java.util.Calendar;

/*
 * date 数据类型
 */
public class DateType implements DbType{
    public static int LENGTH = 4;

    public static int getLength(){
        return LENGTH;
    };

    public static String toString(String str){
        String temp = IntType.toString(str);
        if ("".equals(temp)){
            str = "";
        } else {
            Calendar c = Calendar.getInstance();
            // 注：Calender set中的month是0-11,故12月应使用11
            c.set(1899, 11, 31);
            c.add(Calendar.DATE, Integer.valueOf(temp));
            str = String.format("%tF", c.getTime());
        }
        return str;
    };
}
