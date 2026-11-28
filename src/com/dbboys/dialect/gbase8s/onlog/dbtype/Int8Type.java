package com.dbboys.dialect.gbase8s.onlog.dbtype;

/**
 * 包含int8 和 serial8
 */
public class Int8Type implements DbType {
    public static int LENGTH = 10;
    public static int getLength(){
        return LENGTH;
    };
    public static String toString(String str){
        // null值
        if (str.equals("00000000000000000000")){
            str = "";
        } else {
            String isnegative = str.startsWith("ffff") ? "-" : "";
            str = str.substring(12, 20) + str.substring(4, 12);
            str = isnegative + String.format("%d", Long.valueOf(str, 16));
        }
        return str;
    };
}
