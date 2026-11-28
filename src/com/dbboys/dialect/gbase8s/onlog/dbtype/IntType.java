package com.dbboys.dialect.gbase8s.onlog.dbtype;

/**
 * IntType包含：int,serial
 */
public class IntType implements DbType{
    static int LENGTH = 4;

    public static int getLength(){
        return LENGTH;
    }

    /**
     * 使用更大值范围的Long
     * @param str
     * @return
     */
    public static String toString(String str){
        // null 值
        if("80000000".equals(str)) {
            str = "";
        } else if (str.compareTo("80000000") > 0){
            str = String.format("%d",Long.valueOf(str,16) - 4294967296L);
        } else {
            str = String.format("%d", Long.valueOf(str,16));
        }
        return str;
    }
}
