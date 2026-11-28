package com.dbboys.dialect.gbase8s.onlog.dbtype;

import com.dbboys.dialect.gbase8s.onlog.func.Func;

/**
 * 包含char,nchar
 */
public class CharType implements DbType {
    public static int LENGTH = -1;

    public static int getLength(){
        return LENGTH;
    };

    /**
     * len/str来源于表结构
     * @param str
     * @return
     */
    public static int getLength(String str){
        return Integer.valueOf(str);
    }
    public static int getLength(int len){
        return len;
    }

    public static String toString(String str){
        return toString(str,"UTF-8");
    };

    public static String toString(String str, String charset){
        return Func.hexString2String(str, charset).trim();
    }
}
