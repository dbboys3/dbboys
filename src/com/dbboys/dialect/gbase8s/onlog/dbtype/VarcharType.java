package com.dbboys.dialect.gbase8s.onlog.dbtype;

import com.dbboys.dialect.gbase8s.onlog.func.Func;

/**
 * 包含varchar和nvarchar
 */
public class VarcharType implements DbType{
    public static int LENGTH = -1;

    public static int getLength(){
        return LENGTH;
    };

    /**
     * len/str来源于数据的前1或者前2字节（支持32K）表示的字节长度，需要再上len,
     * 这个表示的是这个字段的实际字节长度。
     * @param str
     * @return
     */
    public static int getLength(String str,boolean sp32k){
        int len = sp32k ? 2 : 1;
        return Integer.valueOf(str.substring(0,len*2),16) + len;
    }

    public static String toString(String str){
        return toString(str.substring(4),true,"UTF-8");
    };

    public static String toString(String str, boolean sp32k, String charset){
        int len = sp32k ? 2 : 1;
        return Func.hexString2String(str.substring(len*2), charset).trim();
    }
}
