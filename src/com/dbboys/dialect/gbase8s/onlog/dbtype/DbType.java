package com.dbboys.dialect.gbase8s.onlog.dbtype;

/**
 * 接口
 */
public interface DbType {
    public static int LENGTH = 4;

    public static int getLength(){
        return LENGTH;
    };

    public static String toString(String str){
        return str;
    };
}
