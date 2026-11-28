package com.dbboys.dialect.gbase8s.onlog.dbtype;

import com.dbboys.dialect.gbase8s.onlog.func.Func;

public class LvarcharType implements DbType {
    public static int LENGTH = -1;

    public static int getLength(){
        return LENGTH;
    };

    public static int getLength(String str){
        return Integer.valueOf(str.substring(0,4),16) + 2;
    }

    public static String toString(String str){
        return toString(str.substring(6),"UTF-8");
    };

    public static String toString(String str,String charset){
        return Func.hexString2String(str.substring(6), charset).trim();
    }
}
