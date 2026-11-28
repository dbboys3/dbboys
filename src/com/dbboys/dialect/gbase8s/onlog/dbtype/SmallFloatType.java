package com.dbboys.dialect.gbase8s.onlog.dbtype;

import java.math.BigInteger;

/**
 * IEEE754标准提供了如何在计算机内存中, 以二进制的方式存储十进制浮点数的具体标准
 */
public class SmallFloatType implements DbType{
    public static int LENGTH = 4;

    public static int getLength(){
        return LENGTH;
    };

    public static String toString(String str){
        // null
        if(str.equals("ffffffff")){
            str = "";
        }else{
            // 存储的顺序是1,2,3,4，需要转换
            String tmpstr = str.substring(6) + str.substring(4,6) + str.substring(2,4) + str.substring(0,2);
            str = String.format("%s",Float.intBitsToFloat(new BigInteger(tmpstr, 16).intValue()));
        }
        return str;
    };
}
