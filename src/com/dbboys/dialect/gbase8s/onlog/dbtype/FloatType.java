package com.dbboys.dialect.gbase8s.onlog.dbtype;

import java.math.BigInteger;

/*
 * 包含 float类型
 */
public class FloatType implements DbType{
    public static int LENGTH = 8;

    public static int getLength(){
        return LENGTH;
    };

    public static String toString(String str){
        // null
        if(str.equals("ffffffffffffffff")){
            str = "";
        }else{
            // 存储的顺序是1,2,3,4,5,6,7,8，需要转换
            String tmpstr = str.substring(14) + str.substring(12,14) + str.substring(10,12) + str.substring(8,10) +
                    str.substring(6,8) + str.substring(4,6) + str.substring(2,4) + str.substring(0,2);
            str = String.format("%s",Double.longBitsToDouble(new BigInteger(tmpstr, 16).longValue()));
        }
        return str;
    };
}
