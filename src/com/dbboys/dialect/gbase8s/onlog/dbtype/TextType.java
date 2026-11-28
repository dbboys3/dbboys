package com.dbboys.dialect.gbase8s.onlog.dbtype;

/**
 * 包含text, byte, clob, blob
 * 看起来在某些版本中这些长度是不一样的
 * 暂时存在的问题：text/byte/clob/blob类型到底需要多少长度？
 */
public class TextType implements DbType {
    public static int LENGTH = -1;

    public static int getLength(){
        return LENGTH;
    };

    /**
     * 功能，返回text长度 （byte），固定为64
     * @param rowsize 行之前长度
     * @return integer
     * @author liaosnet@gbasedbt.com 2024-08-06
     */
    public static int getLength(int rowsize){
        return 64;
    }

    public static String toString(String str){
        return "";
    };
    public static String toString(String str, String charset){
        return "";
    }
}
