package com.dbboys.dialect.gbase8s.onlog.dbtype;

/**
 * 对应java中的short类型
 */
public class SmallIntType implements DbType{
    public static int LENGTH = 2;

    public static int getLength(){
        return LENGTH;
    };

    /**
     * 使用范围更大的Integer
     * @param str
     * @return
     */
    public static String toString(String str){
        if(str.equals("8000")){
            str = "";
        } else if(str.compareTo("8000") > 0){
            str = String.format("%d",Integer.valueOf(str,16) - 65536);
        } else {
            str = String.format("%d", Integer.valueOf(str,16));
        }
        return str;
    };
}
