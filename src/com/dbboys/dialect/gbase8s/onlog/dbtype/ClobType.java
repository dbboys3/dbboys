package com.dbboys.dialect.gbase8s.onlog.dbtype;

/**
 * 包含clob, blob
 * 看起来在某些版本中这些长度是不一样的
 */
public class ClobType implements DbType {
    public static int LENGTH = -1;

    public static int getLength(){
        return LENGTH;
    };

    /**
     * 功能，返回clob长度 （byte），需要align
     * @param rowsize 行之前长度
     * @return integer
     * @author liaosnet@gbasedbt.com 2024-08-06
     */
    public static int getLength(int rowsize){
        return 76 - rowsize % 4;
    }

    public static String toString(String str){
        return "";
    };
    public static String toString(String str, String charset){
        return "";
    }
}

